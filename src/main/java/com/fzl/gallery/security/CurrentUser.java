package com.fzl.gallery.security;

/**
 * 拦截器放进来之后，controller 用它作为方法参数类型来取当前用户。
 *
 * <p>不用注解（{@code @AuthenticationPrincipal} 那种）而用类型：
 * 参数解析器按类型匹配，不会被误标到别的参数上，IDE 也直接能跳转。</p>
 */
public final class CurrentUser {

    public static final String REQUEST_ATTRIBUTE = "gallery.principal";

    private CurrentUser() {
    }
}