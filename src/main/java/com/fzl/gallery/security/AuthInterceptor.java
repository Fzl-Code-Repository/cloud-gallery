package com.fzl.gallery.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import com.fzl.gallery.error.UnauthorizedException;

/**
 * 鉴权拦截器：给受保护的路径统一校验 Bearer token。
 *
 * <p>为什么用 HandlerInterceptor 而不是 Spring Security 过滤器链：
 * 本项目只有「需要登录」和「完全公开」两类路径，一个拦截器 + 一份路径清单就表达完了。
 * 引 Spring Security 要额外配 SecurityFilterChain、CSRF 关闭、匿名放行 /files/**，
 * 配置量更大而且容易配错（比如忘关 CSRF 导致 POST 全 403）。</p>
 *
 * <p>注意：这里只做**认证**（你是谁）。**授权**（这张图是不是你的）在各 service 里做，
 * 因为那需要查库，放在拦截器里等于每个请求都多一次查询。</p>
 */
@Component
public class AuthInterceptor implements HandlerInterceptor {

    private final JwtService jwtService;

    public AuthInterceptor(JwtService jwtService) {
        this.jwtService = jwtService;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        // 预检请求直接放行：浏览器的 OPTIONS 不带 Authorization 头，
        // 在这里拦掉会让所有跨域 POST 死在预检上。
        if (HttpMethod.OPTIONS.matches(request.getMethod())) {
            return true;
        }

        String token = JwtService.extractBearer(request.getHeader("Authorization"));
        // parse 失败会抛 UnauthorizedException，由 ApiExceptionHandler 统一翻成 401 JSON。
        AuthPrincipal principal = jwtService.parse(token);
        request.setAttribute(CurrentUser.REQUEST_ATTRIBUTE, principal);
        return true;
    }
}