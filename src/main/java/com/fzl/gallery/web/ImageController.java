package com.fzl.gallery.web;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import com.fzl.gallery.domain.ImageSize;
import com.fzl.gallery.security.AuthPrincipal;
import com.fzl.gallery.service.ImageService;
import com.fzl.gallery.service.ShareService;
import com.fzl.gallery.web.dto.ImageResponse;
import com.fzl.gallery.web.dto.PageResponse;
import com.fzl.gallery.web.dto.ShareResponse;

/**
 * 图片接口。全部需要登录（拦截器覆盖 /api/** 且未排除）。
 *
 * <p>注意 controller 里没有任何权限判断代码：owner 校验在 service。
 * 这样「谁能做什么」只有一处定义，不会出现某个 controller 忘了校验。</p>
 */
@RestController
@RequestMapping("/api/images")
public class ImageController {

    private final ImageService imageService;
    private final ShareService shareService;

    public ImageController(ImageService imageService, ShareService shareService) {
        this.imageService = imageService;
        this.shareService = shareService;
    }

    /**
     * 上传。
     *
     * <p>返回码区分 201 / 200：新建用 201（REST 语义），命中去重时用 200 并带
     * {@code duplicate=true}。前端据此可以提示「该图片已存在」而不是「上传成功」。</p>
     *
     * <p>参数 title / tags 是 @RequestParam(required=false)：multipart 表单里它们和
     * file 在同一个 part 集合里，Spring 能直接绑到方法参数上。</p>
     */
    @PostMapping
    public ResponseEntity<ImageResponse> upload(
            AuthPrincipal principal,
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "title", required = false) String title,
            @RequestParam(value = "tags", required = false) List<String> tags) {
        ImageService.UploadResult result = imageService.upload(principal, file, title, tags);
        HttpStatus status = result.duplicate() ? HttpStatus.OK : HttpStatus.CREATED;
        return ResponseEntity.status(status)
                // 让调用方（含 curl -I）能一眼看出这次是不是命中去重。
                .header("X-Upload-Duplicate", String.valueOf(result.duplicate()))
                .body(result.image());
    }

    /** 列表。tag 为空/不传则不过滤。 */
    @GetMapping
    public PageResponse<ImageResponse> list(
            AuthPrincipal principal,
            @RequestParam(value = "page", defaultValue = "0") int page,
            @RequestParam(value = "size", defaultValue = "20") int size,
            @RequestParam(value = "tag", required = false) String tag) {
        return imageService.list(principal, page, size, tag);
    }

    /** 详情。owner 或 public。 */
    @GetMapping("/{id}")
    public ImageResponse detail(AuthPrincipal principal, @PathVariable Long id) {
        return imageService.detail(principal, id);
    }

    /**
     * 下载某个尺寸的原始字节（带鉴权）。
     *
     * <p>为什么要这个接口，明明已经有 /files/**：/files/** 是无鉴权的静态服务，
     * 适合 <img src>；而「把图存到本地」这类操作需要鉴权，否则任何知道路径的人都能下载原图。</p>
     */
    @GetMapping("/{id}/content")
    public ResponseEntity<byte[]> content(
            AuthPrincipal principal,
            @PathVariable Long id,
            @RequestParam(value = "size", defaultValue = "original") String size) {
        ImageSize imageSize = ImageSize.fromCode(size);
        byte[] bytes = imageService.readBytes(principal, id, imageSize);
        return ResponseEntity.ok()
                .contentType(org.springframework.http.MediaType.IMAGE_JPEG)
                // 鉴权接口不走公共缓存，避免中间代理把 A 的图缓存给 B。
                .header("Cache-Control", "private, max-age=60")
                .body(bytes);
    }

    /** 公开/私有开关。 */
    @PatchMapping("/{id}/visibility")
    public ImageResponse setVisibility(AuthPrincipal principal, @PathVariable Long id,
                                       @RequestParam("public") boolean isPublic) {
        return imageService.setPublic(principal, id, isPublic);
    }

    /** 删除（含磁盘上三种尺寸）。再取详情应当是 404。 */
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(AuthPrincipal principal, @PathVariable Long id) {
        imageService.delete(principal, id);
        return ResponseEntity.noContent().build();
    }

    /**
     * 创建分享短链。
     *
     * <p>这个方法**永远不会因为短链服务挂了而失败**：ShareService 内部已经把外部调用
     * 全包在降级逻辑里，最差情况返回 degraded=true 的本地短链。</p>
     */
    @PostMapping("/{id}/share")
    public ShareResponse share(AuthPrincipal principal, @PathVariable Long id) {
        return shareService.create(principal, id);
    }
}