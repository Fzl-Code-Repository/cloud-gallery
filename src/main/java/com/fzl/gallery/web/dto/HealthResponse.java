package com.fzl.gallery.web.dto;

/**
 * 健康检查响应。storageBytes 报的是磁盘真实占用（三份文件之和），不是逻辑上的原图字节数。
 *
 * @param storage      存储层描述：本地=绝对路径，COS=cos://bucket (region)
 * @param storageIssue 存储层异常诊断（如 headBucket 失败原因）；null = 正常
 */
public record HealthResponse(
        String status,
        long images,
        long storageBytes,
        String storage,
        String storageIssue
) {
}