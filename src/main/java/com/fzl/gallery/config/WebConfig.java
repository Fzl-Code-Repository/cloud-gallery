package com.fzl.gallery.config;

import java.util.List;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import com.fzl.gallery.security.AuthInterceptor;
import com.fzl.gallery.security.AuthPrincipalResolver;

/**
 * Web 层装配：拦截器、参数解析器、CORS。
 *
 * <p>路径白名单这里用**排除法**（addPathPatterns("/**") + excludePathPatterns(...)）而不是
 * 一个个列需保护的路径。原因：以后加接口时，忘记加进白名单的默认行为是「要登录」（安全），
 * 而白名单式（只列要保护的）忘记加就等于接口裸奔（危险）。默认拒绝才是对的方向。</p>
 */
@Configuration
public class WebConfig implements WebMvcConfigurer {

    private final AuthInterceptor authInterceptor;
    private final AuthPrincipalResolver authPrincipalResolver;

    public WebConfig(AuthInterceptor authInterceptor, AuthPrincipalResolver authPrincipalResolver) {
        this.authInterceptor = authInterceptor;
        this.authPrincipalResolver = authPrincipalResolver;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(authInterceptor)
                .addPathPatterns("/api/**")
                .excludePathPatterns(
                        "/api/auth/register",
                        "/api/auth/login",
                        "/api/health",
                        // 公开浏览：相册与分享跳转。这两个路径下没有任何写操作。
                        "/api/public/**",
                        "/s/**");
    }

    /**
     * 前端单页的静态资源。
     *
     * <p>拦截器只挂在 /api/** 上，所以 /index.html、/app.js、/style.css 本来就不经过鉴权；
     * 这里额外做的是「根路径直接给首页」——否则用户打开 http://host:8083/ 会看到 404，
     * 得自己猜后面要加 /index.html。</p>
     */
    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        registry.addViewController("/").setViewName("forward:/index.html");
    }

    @Override
    public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
        resolvers.add(authPrincipalResolver);
    }

    /**
     * CORS：开发期放开所有来源。
     *
     * <p>生产环境必须收窄成具体域名（见 README 的「上线前必改」）。
     * 之所以现在放开：本项目没有 cookie 鉴权，token 走 Authorization 头，
     * 不存在「浏览器自动携带凭证」的 CSRF 风险，通配来源的暴露面有限。</p>
     */
    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/**")
                .allowedOriginPatterns("*")
                .allowedMethods("GET", "POST", "PATCH", "PUT", "DELETE", "OPTIONS")
                .allowedHeaders("*")
                // 让前端能读到 Content-Type（图片服务用），否则跨域下前端拿不到头。
                .exposedHeaders("Content-Type", "Cache-Control")
                .maxAge(3600);
    }
}