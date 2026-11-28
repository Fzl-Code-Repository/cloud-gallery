package com.fzl.gallery;

import com.fzl.gallery.config.GalleryProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/**
 * 云图库服务入口。
 *
 * <p>用 {@link EnableConfigurationProperties} 手动登记配置类，而不是在配置类上加
 * {@code @Component}：配置对象是「结构化的配置」，它的生命周期应该由 Spring Boot
 * 的配置绑定机制管，这样 IDE / 配置元数据都能识别出 gallery.* 下的全部键。</p>
 */
@SpringBootApplication
@EnableConfigurationProperties(GalleryProperties.class)
public class CloudGalleryApplication {

    public static void main(String[] args) {
        SpringApplication.run(CloudGalleryApplication.class, args);
    }
}