package com.fzl.gallery.web.dto;

import java.time.Instant;
import java.util.List;

/**
 * 统一错误响应体。
 *
 * <p>字段设计：code 给机器（稳定，可被前端 switch），message 给人（中文，可以随时改），
 * path 和时间戳给排查用。details 只在参数校验失败时出现，列出每个字段的问题。</p>
 */
public record ErrorResponse(
        String code,
        String message,
        int status,
        String path,
        Instant timestamp,
        List<FieldError> details
) {
    /** 单字段校验错误。 */
    public record FieldError(String field, String message) {
    }
}