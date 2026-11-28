package com.fzl.gallery.security;

/**
 * 当前请求的登录身份。由 {@link AuthInterceptor} 放进 request attribute，
 * controller 通过 {@link CurrentUser} 参数解析器拿到。
 *
 * <p>只放 token 里已有的字段，不放实体：实体会被 JPA 会话绑定，塞进 request attribute
 * 容易踩懒加载/游离状态的坑，而鉴权只需要 id 和 role。</p>
 */
public record AuthPrincipal(Long userId, String username, String displayName, String role) {
}