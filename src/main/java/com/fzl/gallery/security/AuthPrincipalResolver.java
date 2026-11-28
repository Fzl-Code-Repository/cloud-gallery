package com.fzl.gallery.security;

import org.springframework.core.MethodParameter;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;

import com.fzl.gallery.error.UnauthorizedException;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 让 controller 直接写 {@code @RequestParam}-free 的 {@code AuthPrincipal principal} 形参。
 *
 * <p>没有它的话每个 controller 方法都要 {@code request.getAttribute(...)} + 强转，
 * 类型安全丢了，而且"忘了取"时是 NPE 而不是 401。</p>
 */
@Component
public class AuthPrincipalResolver implements HandlerMethodArgumentResolver {

    @Override
    public boolean supportsParameter(MethodParameter parameter) {
        return AuthPrincipal.class.isAssignableFrom(parameter.getParameterType());
    }

    @Override
    public Object resolveArgument(MethodParameter parameter, ModelAndViewContainer mavContainer,
                                  NativeWebRequest webRequest, WebDataBinderFactory binderFactory) {
        HttpServletRequest request = webRequest.getNativeRequest(HttpServletRequest.class);
        Object principal = request == null ? null : request.getAttribute(CurrentUser.REQUEST_ATTRIBUTE);
        if (principal == null) {
            // 走到这里说明某个受保护接口的路由配置漏了拦截器。宁可 401 也不能放行成匿名访问。
            throw new UnauthorizedException("缺少访问令牌");
        }
        return principal;
    }
}