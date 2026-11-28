package com.fzl.gallery.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 全部可调参数集中在一个类型化配置类里。
 *
 * <p>为什么不散落 {@code @Value}：配置项有嵌套结构（jwt / share / upload），散着写很容易
 * 出现「改了 yml 里的键名但代码里还是旧的默认值」这种只在运行时才炸的问题；类型化绑定
 * 会在启动时直接失败，早暴露。</p>
 */
@ConfigurationProperties(prefix = "gallery")
public class GalleryProperties {

    /** 图片落盘根目录。默认跟 data/ 放一起，方便整个 data/ 一起备份或一起删。 */
    private String storageRoot = "./data/storage";

    private final Jwt jwt = new Jwt();
    private final Share share = new Share();
    private final Upload upload = new Upload();

    public String getStorageRoot() {
        return storageRoot;
    }

    public void setStorageRoot(String storageRoot) {
        this.storageRoot = storageRoot;
    }

    public Jwt getJwt() {
        return jwt;
    }

    public Share getShare() {
        return share;
    }

    public Upload getUpload() {
        return upload;
    }

    public static class Jwt {
        /**
         * HS256 要求密钥至少 256 bit（32 字节），短了 jjwt 会直接抛 WeakKeyException。
         * 这里给一个开发用默认值；生产必须用环境变量覆盖（见 README）。
         */
        private String secret = "cloud-gallery-dev-secret-please-override-in-production-2026";
        private Duration ttl = Duration.ofHours(12);

        public String getSecret() {
            return secret;
        }

        public void setSecret(String secret) {
            this.secret = secret;
        }

        public Duration getTtl() {
            return ttl;
        }

        public void setTtl(Duration ttl) {
            this.ttl = ttl;
        }
    }

    public static class Share {
        /** 外部短链服务地址（另一个项目，可能没启动）。 */
        private String endpoint = "http://127.0.0.1:8082/api/links";
        /**
         * 超时必须短。分享接口是同步调用，外部服务挂了不能把用户的上传/分享请求也拖住，
         * 1s 连接 + 2s 读取已经足够本地 HTTP 服务响应。
         */
        private int connectTimeoutMs = 1000;
        private int readTimeoutMs = 2000;
        /** 生成本地短链时用的对外基地址。 */
        private String publicBaseUrl = "http://127.0.0.1:8083";

        public String getEndpoint() {
            return endpoint;
        }

        public void setEndpoint(String endpoint) {
            this.endpoint = endpoint;
        }

        public int getConnectTimeoutMs() {
            return connectTimeoutMs;
        }

        public void setConnectTimeoutMs(int connectTimeoutMs) {
            this.connectTimeoutMs = connectTimeoutMs;
        }

        public int getReadTimeoutMs() {
            return readTimeoutMs;
        }

        public void setReadTimeoutMs(int readTimeoutMs) {
            this.readTimeoutMs = readTimeoutMs;
        }

        public String getPublicBaseUrl() {
            return publicBaseUrl;
        }

        public void setPublicBaseUrl(String publicBaseUrl) {
            this.publicBaseUrl = publicBaseUrl;
        }
    }

    public static class Upload {
        /** 业务上限 10MB。容器层 multipart 上限配得略大，好让超限时由我们自己给出可读错误。 */
        private long maxBytes = 10L * 1024 * 1024;

        public long getMaxBytes() {
            return maxBytes;
        }

        public void setMaxBytes(long maxBytes) {
            this.maxBytes = maxBytes;
        }
    }
}