package com.fzl.gallery.web.dto;

/** 健康检查响应。storageBytes 报的是磁盘真实占用（三份文件之和），不是逻辑上的原图字节数。 */
public record HealthResponse(
        String status,
        long images,
        long storageBytes
) {
}