package com.fzl.gallery.web;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.fzl.gallery.service.AlbumService;
import com.fzl.gallery.web.dto.AlbumResponse;

/**
 * 公开浏览：**不需要登录**（拦截器排除了 /api/public/**）。
 *
 * <p>单独一个 controller 而不是给 /api/albums/{slug} 加匿名分支：
 * 「公开」和「私有」的路径前缀分开，一眼就能看出哪些接口对外，
 * 也方便在网关层按前缀做限流（公开浏览的 QPS 通常远高于写接口）。</p>
 */
@RestController
@RequestMapping("/api/public/albums")
public class PublicAlbumController {

    private final AlbumService albumService;

    public PublicAlbumController(AlbumService albumService) {
        this.albumService = albumService;
    }

    /** 按 slug 访问公开相册。未公开/不存在都是 404（不区分，避免枚举出哪些 slug 真实存在）。 */
    @GetMapping("/{slug}")
    public AlbumResponse detail(@PathVariable String slug) {
        return albumService.publicDetail(slug);
    }
}