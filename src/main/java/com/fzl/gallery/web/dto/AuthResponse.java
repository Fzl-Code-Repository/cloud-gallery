package com.fzl.gallery.web.dto;

/** 登录/注册成功后的响应。expiresIn 是秒，前端据此决定什么时候静默刷新。 */
public record AuthResponse(
        String token,
        String tokenType,
        long expiresIn,
        UserResponse user
) {
}