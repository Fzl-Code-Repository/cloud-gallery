package com.fzl.gallery.web;

import java.net.URI;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import com.fzl.gallery.domain.ShareLink;
import com.fzl.gallery.service.ImageService;
import com.fzl.gallery.service.ShareService;
import com.fzl.gallery.web.dto.HealthResponse;

/**
 * 无需登录的杂项接口：健康检查、短链跳转。
 */
@RestController
public class MiscController {

    private final ImageService imageService;
    private final ShareService shareService;

    public MiscController(ImageService imageService, ShareService shareService) {
        this.imageService = imageService;
        this.shareService = shareService;
    }

    /**
     * 健康检查。
     *
     * <p>images 是全站图片数（不分用户），storageBytes 是**磁盘真实占用**
     * （三份文件之和 = 原图 bytes × 约 1.2），而不是逻辑上的 sum(bytes)。
     * 排查「磁盘为什么满了」时要的是前者。</p>
     */
    @GetMapping("/api/health")
    public HealthResponse health() {
        long images = imageService.countAll();
        // 这里故意用 sum(bytes)*3 的近似值之外的精确值：直接数存储层。
        long storageBytes = imageService.storageBytes();
        return new HealthResponse("ok", images, storageBytes);
    }

    /**
     * 短链跳转。302 到实际地址，而不是返回 JSON：
     * 分享链接是要贴给人点的，点开应该直接看到图。
     */
    @GetMapping("/s/{code}")
    public ResponseEntity<Void> resolve(@PathVariable String code) {
        ShareLink link = shareService.resolve(code);
        return ResponseEntity.status(HttpStatus.FOUND)
                .location(URI.create(link.getUrl()))
                .build();
    }
}