package com.fzl.gallery.web.dto;

import java.util.List;

/**
 * 分页响应。不直接用 Spring 的 Page：Page 的 JSON 结构（content/numberOfElements/
 * pageable 里那坨 sort）随版本变过，且对前端来说噪音太多。自己包一层只留四个字段。
 */
public record PageResponse<T>(
        List<T> items,
        int page,
        int size,
        long total,
        int totalPages
) {
    public static <T> PageResponse<T> of(List<T> items, int page, int size, long total) {
        int totalPages = size <= 0 ? 0 : (int) ((total + size - 1) / size);
        return new PageResponse<>(items, page, size, total, totalPages);
    }
}