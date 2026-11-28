package com.fzl.gallery.web.dto;

import java.time.Instant;

/** 对外暴露的用户视图。**绝不包含 passwordHash**——所以用单独的 DTO 而不是直接序列化实体。 */
public record UserResponse(
        Long id,
        String username,
        String email,
        String displayName,
        String role,
        Instant createdAt
) {
}