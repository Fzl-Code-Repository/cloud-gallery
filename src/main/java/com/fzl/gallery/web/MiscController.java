package com.fzl.gallery.web;

import java.net.URI;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import com.fzl.gallery.service.ImageService;
import com.fzl.gallery.service.ShareService;
import com.fzl.gallery.storage.StorageService;
import com.fzl.gallery.web.dto.HealthResponse;

/**
 * 无需登录的杂项接口：健康检查、短链跳转。
 */
@RestController
public class MiscController {

    private final ImageService imageService;
    private final ShareService shareService;
    private final StorageService storageService;

    public MiscController(ImageService imageService, ShareService shareService,
                          StorageService storageService) {
        this.imageService = imageService;
        this.shareService = shareService;
        this.storageService = storageService;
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
        // storageIssue 非空 = 存储层初始化/探测失败（例如 COS 桶不可达），必须在这里暴露而不是沉默。
        return new HealthResponse("ok", images, storageBytes,
                storageService.describeRoot(), storageService.storageIssue());
    }

    /**
     * 短链跳转。302 到实际地址，而不是返回 JSON：
     * 分享链接是要贴给人点的，点开应该直接看到图。
     *
     * <p>目标由 {@code shareService.resolveTargetUrl(code)} 算，不是直接读库里的 url ——
     * url 是「给用户看的短链」，降级时它就是我自己的 /s/{code}，拿它去跳等于原地打转。
     * 那个解析方法还会给老数据（加 target_url 列之前落库的）现算能力 URL，
     * 让已经分享出去的链接重新可用。</p>
     */
    @GetMapping("/s/{code}")
    public ResponseEntity<Void> resolve(@PathVariable String code) {
        return ResponseEntity.status(HttpStatus.FOUND)
                .location(URI.create(shareService.resolveTargetUrl(code)))
                .build();
    }
}