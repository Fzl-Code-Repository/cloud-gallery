package com.fzl.gallery.service;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import com.fzl.gallery.config.GalleryProperties;
import com.fzl.gallery.domain.Image;
import com.fzl.gallery.domain.ImageSize;
import com.fzl.gallery.error.ForbiddenException;
import com.fzl.gallery.error.NotFoundException;
import com.fzl.gallery.error.PayloadTooLargeException;
import com.fzl.gallery.repo.AlbumImageRepository;
import com.fzl.gallery.repo.ImageRepository;
import com.fzl.gallery.security.AuthPrincipal;
import com.fzl.gallery.storage.StorageKeys;
import com.fzl.gallery.storage.StorageService;
import com.fzl.gallery.web.dto.ImageResponse;
import com.fzl.gallery.web.dto.PageResponse;

/**
 * 图片核心服务：上传（含去重）、列表、详情、删除、取字节。
 */
@Service
public class ImageService {

    private static final Logger log = LoggerFactory.getLogger(ImageService.class);

    /**
     * 声明的白名单。
     *
     * <p>注意这只是**第一道筛子**：Content-Type 由客户端随意填写，真正的判据是
     * {@link ImageProcessingService#decode} 能不能读出像素。白名单的作用是尽早拒掉
     * 明显不对的请求（比如上传 PDF），省一次全文件解码。</p>
     */
    private static final Set<String> ALLOWED_MIME = Set.of(
            "image/jpeg", "image/png", "image/webp", "image/gif");

    private final ImageRepository imageRepository;
    private final AlbumImageRepository albumImageRepository;
    private final StorageService storageService;
    private final ImageProcessingService imageProcessingService;
    private final HashService hashService;
    private final GalleryProperties properties;

    public ImageService(ImageRepository imageRepository,
                        AlbumImageRepository albumImageRepository,
                        StorageService storageService,
                        ImageProcessingService imageProcessingService,
                        HashService hashService,
                        GalleryProperties properties) {
        this.imageRepository = imageRepository;
        this.albumImageRepository = albumImageRepository;
        this.storageService = storageService;
        this.imageProcessingService = imageProcessingService;
        this.hashService = hashService;
        this.properties = properties;
    }

    /**
     * 上传。返回的 record 带 duplicate 标记，让 controller 能决定返回 200 还是 201。
     *
     * @param file   multipart 文件
     * @param title  可选标题
     * @param tags   选标签（可传多个，也可传逗号分隔的一个）
     */
    @Transactional
    public UploadResult upload(AuthPrincipal principal, MultipartFile file, String title, List<String> tags) {
        if (file == null || file.isEmpty()) {
            throw new com.fzl.gallery.error.BadRequestException("文件不能为空");
        }
        long maxBytes = properties.getUpload().getMaxBytes();
        if (file.getSize() > maxBytes) {
            throw new PayloadTooLargeException(
                    "文件超过大小上限 " + (maxBytes / 1024 / 1024) + "MB");
        }

        // 拿不到 Content-Type 时按 octet-stream 处理，会直接被白名单拒掉——这是期望行为。
        String declaredMime = file.getContentType() == null ? "" : file.getContentType().toLowerCase();
        if (!ALLOWED_MIME.contains(declaredMime)) {
            throw new com.fzl.gallery.error.BadRequestException(
                    "不支持的文件类型: " + declaredMime + "，仅支持 jpeg/png/webp/gif");
        }

        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException e) {
            throw new com.fzl.gallery.error.BadRequestException("读取上传文件失败");
        }
        if (bytes.length == 0) {
            throw new com.fzl.gallery.error.BadRequestException("文件为空");
        }
        if (bytes.length > maxBytes) {
            // 二次校验：MultipartFile.getSize() 在少数配置下可能不可靠，
            // 而真正决定会不会写爆磁盘的是实际字节数。
            throw new PayloadTooLargeException("文件超过大小上限 " + (maxBytes / 1024 / 1024) + "MB");
        }

        // 关键：真的解一次。不是图片就在这一步被拒，绝不会落到磁盘上。
        java.awt.image.BufferedImage decoded = imageProcessingService.decode(bytes);

        String checksum = hashService.sha256(bytes);

        // 去重：同一用户 + 同一内容 → 直接返回旧记录，一个字节都不写。
        // 这在"批量拖拽上传时误选两次"、"刷新页面重传"时非常常见。
        Optional<Image> existing = imageRepository.findByOwnerIdAndChecksum(principal.userId(), checksum);
        if (existing.isPresent()) {
            log.debug("命中重复上传，返回已有记录 id={}", existing.get().getId());
            return new UploadResult(toResponse(existing.get()), true);
        }

        String stem = StorageKeys.stem(hashService.yearMonth(), hashService.randomStem());

        // 三种尺寸一次性生成完再落盘：先全部转好，任何一步失败都不会留下半套文件。
        byte[] thumbBytes = imageProcessingService.resizeToJpeg(decoded, ImageSize.THUMB.maxEdge());
        byte[] mediumBytes = imageProcessingService.resizeToJpeg(decoded, ImageSize.MEDIUM.maxEdge());
        byte[] originalBytes = imageProcessingService.resizeToJpeg(decoded, ImageSize.ORIGINAL.maxEdge());

        storageService.write(StorageKeys.of(stem, ImageSize.THUMB), thumbBytes);
        storageService.write(StorageKeys.of(stem, ImageSize.MEDIUM), mediumBytes);
        storageService.write(StorageKeys.of(stem, ImageSize.ORIGINAL), originalBytes);

        Image image = new Image(principal.userId(), stem, checksum, normalizeMime(declaredMime),
                decoded.getWidth(), decoded.getHeight(), bytes.length);
        image.setOriginalFilename(safeFilename(file.getOriginalFilename()));
        image.setTitle(title == null || title.isBlank() ? null : title.trim());
        image.setTags(hashService.normalizeTags(tags));

        try {
            image = imageRepository.saveAndFlush(image);
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            // 并发上传同一张图的竞态：另一个线程刚插进去。清理掉自己写的文件后返回已有记录。
            deleteFilesQuietly(stem);
            Image winner = imageRepository.findByOwnerIdAndChecksum(principal.userId(), checksum)
                    .orElseThrow(() -> e);
            return new UploadResult(toResponse(winner), true);
        }

        return new UploadResult(toResponse(image), false);
    }

    /** 列表：只返回当前用户的图，按创建时间倒序。 */
    @Transactional(readOnly = true)
    public PageResponse<ImageResponse> list(AuthPrincipal principal, int page, int size, String tag) {
        int safePage = Math.max(0, page);
        // 上限 100：不限的话 ?size=100000 一次能把内存打满。
        int safeSize = Math.min(Math.max(1, size), 100);
        PageRequest pageable = PageRequest.of(safePage, safeSize, Sort.by(Sort.Direction.DESC, "createdAt"));

        Page<Image> result = (tag == null || tag.isBlank())
                ? imageRepository.findByOwnerId(principal.userId(), pageable)
                : imageRepository.findByOwnerIdAndTag(principal.userId(), tag.trim(), pageable);

        List<ImageResponse> items = result.getContent().stream().map(this::toResponse).toList();
        return PageResponse.of(items, safePage, safeSize, result.getTotalElements());
    }

    /**
     * 详情。
     *
     * <p>权限规则：owner 能看全部；非 owner 只能看 public 的。两条不满足时：
     * 图不存在 → 404；图存在但既不是你的也不公开 → 403。
     * （不把 403 藏成 404 是因为 id 是自增的、本来就可枚举，藏了也挡不住什么，
     *  反而让调试时搞不清是"没有"还是"无权"。）</p>
     */
    @Transactional(readOnly = true)
    public ImageResponse detail(AuthPrincipal principal, Long id) {
        Image image = imageRepository.findById(id)
                .orElseThrow(() -> new NotFoundException("图片不存在"));
        if (!image.getOwnerId().equals(principal.userId()) && !image.isPublic()) {
            throw new ForbiddenException("无权访问该图片");
        }
        return toResponse(image);
    }

    /** 改可见性（详情页的"公开/私有"开关）。只有 owner 能改。 */
    @Transactional
    public ImageResponse setPublic(AuthPrincipal principal, Long id, boolean isPublic) {
        Image image = requireOwned(principal, id);
        image.setPublic(isPublic);
        imageRepository.save(image);
        return toResponse(image);
    }

    /**
     * 删除：先删库再删文件，还是反过来？
     *
     * <p>选「先删库」：删库失败时文件还在（只是成为孤儿文件，可以后续清理），
     * 而先删文件再删库失败的话，库里会留下一条指向不存在的文件的记录——用户每次刷新
     * 都看到一张裂图，且无法通过重试修好。两害相权，孤儿文件更可接受。</p>
     */
    @Transactional
    public void delete(AuthPrincipal principal, Long id) {
        Image image = requireOwned(principal, id);
        String stem = image.getStoragePath();

        // 先清相册关联：否则连接表会留下指向已删图片的悬空行（外键约束不是必须的，
        // 但悬空行会让"相册里有 5 张图但只显示 4 张"这种 bug 非常难查）。
        albumImageRepository.deleteByImageIdBulk(id);
        imageRepository.delete(image);

        deleteFilesQuietly(stem);
    }

    /** 取某个尺寸的字节。owner 或 public 才给。 */
    @Transactional(readOnly = true)
    public byte[] readBytes(AuthPrincipal principal, Long id, ImageSize size) {
        Image image = imageRepository.findById(id)
                .orElseThrow(() -> new NotFoundException("图片不存在"));
        boolean isOwner = image.getOwnerId().equals(principal.userId());
        if (!isOwner && !image.isPublic()) {
            throw new ForbiddenException("无权访问该图片");
        }
        return storageService.read(StorageKeys.of(image.getStoragePath(), size))
                .orElseThrow(() -> new NotFoundException("图片文件不存在或已被清理"));
    }

    /** 公开读取（不需要登录），只认 public。相册公开浏览时走这条。 */
    @Transactional(readOnly = true)
    public Optional<byte[]> readPublicBytes(Long imageId, ImageSize size) {
        return imageRepository.findByIdAndIsPublicTrue(imageId)
                .flatMap(img -> storageService.read(StorageKeys.of(img.getStoragePath(), size)));
    }

    /** 健康统计：图片总数。 */
    @Transactional(readOnly = true)
    public long countAll() {
        return imageRepository.count();
    }

    /**
     * 健康统计：磁盘真实占用。
     *
     * <p>用存储层实际字节数（三种尺寸之和），而不是库里记录的 sum(bytes)（那只是原图大小）。
     * 排查「磁盘为什么满了」时，两者能差 20%~200%（取决于压缩比），前者才是答案。
     * 代价是多 N 次 stat 调用——本项目量级下可接受；如果图数上到百万级，
     * 应该改成定期任务把总量算好存起来，而不是让健康检查去遍历。</p>
     */
    @Transactional(readOnly = true)
    public long storageBytes() {
        long total = 0L;
        for (Image image : imageRepository.findAll()) {
            for (ImageSize size : ImageSize.values()) {
                total += storageService.size(StorageKeys.of(image.getStoragePath(), size));
            }
        }
        return total;
    }

    private Image requireOwned(AuthPrincipal principal, Long id) {
        Image image = imageRepository.findById(id)
                .orElseThrow(() -> new NotFoundException("图片不存在"));
        if (!image.getOwnerId().equals(principal.userId())) {
            throw new ForbiddenException("无权操作该图片");
        }
        return image;
    }

    /**
     * 删除三个尺寸的文件。失败只记日志不抛：数据库记录已经删了，
     * 再抛异常只会给用户一个无法恢复的"删除失败"。
     */
    private void deleteFilesQuietly(String stem) {
        for (ImageSize size : ImageSize.values()) {
            try {
                storageService.delete(StorageKeys.of(stem, size));
            } catch (RuntimeException e) {
                log.warn("删除存储文件失败 stem={} size={}: {}", stem, size.code(), e.toString());
            }
        }
    }

    /**
     * 原始文件名只保留最后一段并去掉控制字符。
     *
     * <p>它不参与磁盘路径（磁盘路径是 UUID），但会回显到 API / 下载对话框里，
     * 从 Windows 上传的 {@code C:\Users\me\a.jpg} 直接展示很难看，也泄露本地目录结构。</p>
     */
    private String safeFilename(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String normalized = raw.replace('\\', '/');
        int slash = normalized.lastIndexOf('/');
        String name = slash >= 0 ? normalized.substring(slash + 1) : normalized;
        name = name.replaceAll("[\\p{Cntrl}]", "").trim();
        return name.length() > 255 ? name.substring(name.length() - 255) : name;
    }

    /** 统一 mime：webp 在 ImageIO 里读得出来，但输出一律是 jpeg，记录里保留来源声明更有用。 */
    private String normalizeMime(String declared) {
        return ALLOWED_MIME.contains(declared) ? declared : "image/jpeg";
    }

    /** 转 DTO。URL 用相对路径，让前端/反向代理自己决定主机名。 */
    public ImageResponse toResponse(Image image) {
        String base = "/files/" + image.getStoragePath();
        ImageResponse.Urls urls = new ImageResponse.Urls(
                base + "_thumb.jpg?size=thumb",
                base + "_medium.jpg?size=medium",
                base + "_original.jpg?size=original");
        return new ImageResponse(
                image.getId(),
                image.getTitle(),
                List.copyOf(image.getTags()),
                image.getOriginalFilename(),
                image.getMimeType(),
                image.getWidth(),
                image.getHeight(),
                image.getBytes(),
                image.isPublic(),
                image.getCreatedAt(),
                urls);
    }

    /** 上传结果的包装：duplicate=true 时 controller 返回 200 而不是 201。 */
    public record UploadResult(ImageResponse image, boolean duplicate) {
    }
}