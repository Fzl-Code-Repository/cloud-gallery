package com.fzl.gallery.web.dto;

import java.time.Instant;
import java.util.List;

/**
 * 图片视图。
 *
 * <p>urls 直接给出三种尺寸的**可直接访问**路径，而不是让前端自己拼：
 * 拼 URL 的规则（/files/{path}?size=xxx）属于服务端契约，前端重复实现一遍
 * 一旦规则变了就是两边同时改。这里一次给全。</p>
 */
public record ImageResponse(
        Long id,
        String title,
        List<String> tags,
        String originalFilename,
        String mimeType,
        int width,
        int height,
        long bytes,
        boolean isPublic,
        Instant createdAt,
        Urls urls
) {
    /** 三种尺寸的地址。 */
    public record Urls(String thumb, String medium, String original) {
    }
}