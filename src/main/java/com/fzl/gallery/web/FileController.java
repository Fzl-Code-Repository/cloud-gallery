package com.fzl.gallery.web;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.fzl.gallery.domain.ImageSize;
import com.fzl.gallery.error.BadRequestException;
import com.fzl.gallery.error.NotFoundException;
import com.fzl.gallery.storage.StorageService;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 静态图片服务：{@code GET /files/<yyyymm>/<uuid>_<size>.jpg?size=thumb}。
 *
 * <p><b>为什么不做成 WebMvc 的静态资源映射：</b> 因为要精确控制 Content-Type、
 * Cache-Control 和「路径穿越必须 400 而不是 404」这三件事，而 ResourceHttpRequestHandler
 * 的默认行为（尤其是穿越时返回 404）不好改。</p>
 *
 * <p><b>为什么不鉴权：</b> 图片 URL 里带 32 位随机 UUID，不可枚举，本身就是「能力 URL」。
 * 真正的私有访问走 {@code /api/images/{id}/content}（带 token）。这样 {@code <img src>}
 * 可以直连，不用为每张图额外发一次带 token 的 fetch。</p>
 *
 * <p><b>目录穿越：</b> 字符串层面拒绝 {@code ..}（在 LocalDiskStorage 里做路径归一化兜底），
 * 这里额外把 URL 里的可疑编码先拦一道，返回 400 而非 404——这是刻意暴露攻击行为，
 * 便于日志告警（见 README 的安全说明）。</p>
 */
@RestController
public class FileController {

    private final StorageService storageService;

    public FileController(StorageService storageService) {
        this.storageService = storageService;
    }

    /**
     * @param request 用来拿到 {@code /**} 形式的原始路径。用 {@code request.getRequestURI()}
     *                而不是 {@code @PathVariable String path}，因为带点号/斜杠的路径变量
     *                在不同 Spring 版本里匹配行为不一致（后缀模式匹配的坑）。
     */
    @GetMapping("/files/**")
    public ResponseEntity<Resource> serve(HttpServletRequest request,
                                          @RequestParam(value = "size", required = false) String size) {
        String uri = request.getRequestURI();
        String prefix = "/files/";
        int idx = uri.indexOf(prefix);
        String rawPath = idx >= 0 ? uri.substring(idx + prefix.length()) : "";

        // 先解一次百分号编码再检查：否则 %2e%2e%2f 能绕过字符串黑名单。
        String decoded;
        try {
            decoded = java.net.URLDecoder.decode(rawPath, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw new BadRequestException("非法的文件路径");
        }
        // 显式拒绝穿越片段。注意要同时查原始串和编码串：有些客户端会二次编码。
        if (decoded.contains("..") || rawPath.contains("..")
                || decoded.contains("\\") || decoded.startsWith("/")) {
            throw new BadRequestException("非法的文件路径");
        }
        if (decoded.isBlank()) {
            throw new NotFoundException("文件不存在");
        }

        // ?size= 只是给前端语义化用的；真正的文件由路径里的 _thumb/_medium/_original 后缀决定。
        // 但为了「?size=thumb 指向 original 文件名」这种明显不一致也给出正确结果，
        // 这里按 size 重写后缀（前提是路径里确实带已知后缀）。
        ImageSize requested = ImageSize.fromCode(size);
        String key = rewriteSizeSuffix(decoded, requested);

        // COS 这类对象存储可以给出带签名的临时直链：302 过去，让流量走 CDN/桶侧，
        // 应用只负责「认路」。签名有效期由 gallery.cos.presign-ttl-seconds 控制（默认 24h），
        // 跳转本身必须 no-store——否则签名过期后缓存还在带人跳死链。
        Optional<String> presigned = storageService.presignedGetUrl(key);
        if (presigned.isPresent()) {
            if (!storageService.exists(key)) {
                throw new NotFoundException("文件不存在");
            }
            return ResponseEntity.status(HttpStatus.FOUND)
                    .location(URI.create(presigned.get()))
                    .cacheControl(CacheControl.noStore())
                    .build();
        }

        Optional<byte[]> content = storageService.read(key);
        if (content.isEmpty()) {
            throw new NotFoundException("文件不存在");
        }

        // 三份文件统一编码成 JPEG，所以 Content-Type 固定（不用猜、不用嗅探）。
        MediaType mediaType = MediaType.IMAGE_JPEG;
        return ResponseEntity.ok()
                .contentType(mediaType)
                // 文件名含 UUID，内容永不改变 → 长缓存 + immutable，减少重复请求。
                // 删图后 URL 也随记录消失，不存在"缓存里还有已删图"的问题。
                .cacheControl(CacheControl.maxAge(java.time.Duration.ofDays(365)).cachePublic().immutable())
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline")
                .body(new ByteArrayResource(content.get()));
    }

    /**
     * 按 ?size 重写后缀。路径里没有已知后缀时原样返回（让存储层去判断存在与否）。
     */
    private String rewriteSizeSuffix(String path, ImageSize size) {
        for (ImageSize candidate : ImageSize.values()) {
            String suffix = "_" + candidate.code() + ".jpg";
            if (path.endsWith(suffix)) {
                return path.substring(0, path.length() - suffix.length()) + "_" + size.code() + ".jpg";
            }
        }
        return path;
    }
}