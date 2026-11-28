package com.fzl.gallery.service;

import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fzl.gallery.domain.Album;
import com.fzl.gallery.domain.AlbumImage;
import com.fzl.gallery.domain.Image;
import com.fzl.gallery.error.BadRequestException;
import com.fzl.gallery.error.ForbiddenException;
import com.fzl.gallery.error.NotFoundException;
import com.fzl.gallery.repo.AlbumImageRepository;
import com.fzl.gallery.repo.AlbumRepository;
import com.fzl.gallery.repo.ImageRepository;
import com.fzl.gallery.security.AuthPrincipal;
import com.fzl.gallery.web.dto.AlbumResponse;
import com.fzl.gallery.web.dto.CreateAlbumRequest;
import com.fzl.gallery.web.dto.ImageResponse;
import com.fzl.gallery.web.dto.UpdateAlbumRequest;

/**
 * 相册服务：CRUD + 图片加减 + 公开浏览。
 */
@Service
public class AlbumService {

    private final AlbumRepository albumRepository;
    private final AlbumImageRepository albumImageRepository;
    private final ImageRepository imageRepository;
    private final ImageService imageService;
    private final HashService hashService;

    public AlbumService(AlbumRepository albumRepository,
                        AlbumImageRepository albumImageRepository,
                        ImageRepository imageRepository,
                        ImageService imageService,
                        HashService hashService) {
        this.albumRepository = albumRepository;
        this.albumImageRepository = albumImageRepository;
        this.imageRepository = imageRepository;
        this.imageService = imageService;
        this.hashService = hashService;
    }

    @Transactional
    public AlbumResponse create(AuthPrincipal principal, CreateAlbumRequest request) {
        Album album = new Album(principal.userId(), request.name().trim(), uniqueSlug());
        album.setDescription(trimToNull(request.description()));
        // Boolean 而不是 boolean：没传就是 false，但传了 false 要能跟"没传"区分开（这里效果一样，留作语义清晰）。
        album.setPublic(Boolean.TRUE.equals(request.isPublic()));
        album = albumRepository.save(album);
        return toResponse(album, 0L, null);
    }

    /** 列表：只要 count，不加载图片。 */
    @Transactional(readOnly = true)
    public List<AlbumResponse> list(AuthPrincipal principal) {
        return albumRepository.findByOwnerIdOrderByUpdatedAtDesc(principal.userId()).stream()
                .map(album -> toResponse(album, albumImageRepository.countByAlbumId(album.getId()), null))
                .toList();
    }

    /** 详情：带图片列表。 */
    @Transactional(readOnly = true)
    public AlbumResponse detail(AuthPrincipal principal, Long id) {
        Album album = requireOwned(principal, id);
        return toResponse(album, null, loadImages(album.getId()));
    }

    /**
     * PATCH 语义：只更新传了的字段。
     *
     * <p>要注意 isPublic 用 Boolean（包装类型）而不是 boolean：
     * 用原生 boolean 时 JSON 里没传这个键会被反序列化成 false，
     * 于是「只改名字」的请求会顺手把已公开的相册变回私有——这种 bug 极难在测试里发现。</p>
     */
    @Transactional
    public AlbumResponse update(AuthPrincipal principal, Long id, UpdateAlbumRequest request) {
        Album album = requireOwned(principal, id);
        if (request.name() != null) {
            String name = request.name().trim();
            if (name.isEmpty()) {
                throw new BadRequestException("相册名不能为空");
            }
            album.setName(name);
        }
        if (request.description() != null) {
            album.setDescription(trimToNull(request.description()));
        }
        if (request.isPublic() != null) {
            album.setPublic(request.isPublic());
        }
        album = albumRepository.save(album);
        return toResponse(album, null, loadImages(album.getId()));
    }

    /** 删除相册：先清连接表，再删相册。图片本身不受影响（这是相册与图库的语义区别）。 */
    @Transactional
    public void delete(AuthPrincipal principal, Long id) {
        Album album = requireOwned(principal, id);
        albumImageRepository.deleteByAlbumIdBulk(album.getId());
        albumRepository.delete(album);
    }

    /**
     * 批量加图。
     *
     * <p>先逐张校验 owner：如果先插入再校验，失败回滚虽然也能保证一致性，
     * 但会白白写一遍再回滚，而且错误信息只能给一个笼统的"失败"。</p>
     *
     * <p>已存在的关联跳过而不是报错（幂等）：前端多选后重试不该 409。</p>
     */
    @Transactional
    public AlbumResponse addImages(AuthPrincipal principal, Long albumId, List<Long> imageIds) {
        Album album = requireOwned(principal, albumId);
        for (Long imageId : imageIds) {
            if (imageId == null) {
                continue;
            }
            Image image = imageRepository.findById(imageId)
                    .orElseThrow(() -> new NotFoundException("图片不存在: " + imageId));
            if (!image.getOwnerId().equals(principal.userId())) {
                throw new ForbiddenException("不能把别人的图片加入自己的相册: " + imageId);
            }
            if (albumImageRepository.findByAlbumIdAndImageId(albumId, imageId).isPresent()) {
                continue;
            }
            albumImageRepository.save(new AlbumImage(albumId, imageId));
        }
        album.touch();
        albumRepository.save(album);
        return toResponse(album, null, loadImages(albumId));
    }

    /** 批量移图。不存在的关联直接忽略（幂等）。 */
    @Transactional
    public AlbumResponse removeImages(AuthPrincipal principal, Long albumId, List<Long> imageIds) {
        Album album = requireOwned(principal, albumId);
        for (Long imageId : imageIds) {
            if (imageId == null) {
                continue;
            }
            albumImageRepository.findByAlbumIdAndImageId(albumId, imageId)
                    .ifPresent(albumImageRepository::delete);
        }
        album.touch();
        albumRepository.save(album);
        return toResponse(album, null, loadImages(albumId));
    }

    /**
     * 公开浏览（无需登录）。
     *
     * <p>相册里的图片可能不是 public 的。这里**不拒绝**，而是把非 public 的图过滤掉：
     * 相册作者公开相册的意图就是给别人看，逐个把图设成 public 太反人类；
     * 反过来把私有图也展示出去则是越权。折中：公开相册 = 只展示其中已公开的图，
     * 并在响应里保留 imageCount（真实数量），前端能看出有隐藏。</p>
     */
    @Transactional(readOnly = true)
    public AlbumResponse publicDetail(String slug) {
        Album album = albumRepository.findBySlugAndIsPublicTrue(slug)
                .orElseThrow(() -> new NotFoundException("相册不存在或未公开"));
        List<Image> all = loadImages(album.getId());
        List<ImageResponse> visible = all.stream()
                .filter(Image::isPublic)
                .map(imageService::toResponse)
                .toList();
        return new AlbumResponse(album.getId(), album.getName(), album.getDescription(), album.getSlug(),
                true, all.size(), album.getCreatedAt(), album.getUpdatedAt(), visible);
    }

    /** 按连接表的添加顺序加载图片，保持用户排的顺序。 */
    private List<Image> loadImages(Long albumId) {
        List<Long> ids = albumImageRepository.findImageIdsByAlbumId(albumId);
        if (ids.isEmpty()) {
            return List.of();
        }
        // findAllById 不保证顺序，所以自己按 ids 重排一次。
        List<Image> ordered = new ArrayList<>(ids.size());
        java.util.Map<Long, Image> byId = new java.util.HashMap<>();
        imageRepository.findAllById(ids).forEach(img -> byId.put(img.getId(), img));
        for (Long id : ids) {
            Image img = byId.get(id);
            if (img != null) {
                ordered.add(img);
            }
        }
        return ordered;
    }

    private Album requireOwned(AuthPrincipal principal, Long id) {
        Album album = albumRepository.findById(id)
                .orElseThrow(() -> new NotFoundException("相册不存在"));
        if (!album.getOwnerId().equals(principal.userId())) {
            throw new ForbiddenException("无权操作该相册");
        }
        return album;
    }

    private String uniqueSlug() {
        for (int i = 0; i < 5; i++) {
            String slug = hashService.randomSlug();
            if (!albumRepository.existsBySlug(slug)) {
                return slug;
            }
        }
        return hashService.randomCode(16);
    }

    private String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private AlbumResponse toResponse(Album album, Long imageCount, List<Image> images) {
        long count = imageCount != null ? imageCount : (images == null ? 0 : images.size());
        List<ImageResponse> imageResponses = images == null
                ? null
                : images.stream().map(imageService::toResponse).toList();
        return new AlbumResponse(album.getId(), album.getName(), album.getDescription(), album.getSlug(),
                album.isPublic(), count, album.getCreatedAt(), album.getUpdatedAt(), imageResponses);
    }
}