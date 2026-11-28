package com.fzl.gallery.web.dto;

import java.time.Instant;
import java.util.List;

/**
 * 相册视图。
 *
 * <p>imageCount 和 images 分开：列表接口只给 count（不加载图片，省一次 join），
 * 详情接口才带 images。想在列表页显示封面时用 count > 0 判断，够用。</p>
 */
public record AlbumResponse(
        Long id,
        String name,
        String description,
        String slug,
        boolean isPublic,
        long imageCount,
        Instant createdAt,
        Instant updatedAt,
        List<ImageResponse> images
) {
}