package com.fzl.gallery.domain;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

/**
 * 分享短链记录。
 *
 * <p>为什么要落库：外部短链服务（127.0.0.1:8082）随时可能没启动。降级时我们自己生成短码，
 * 这个短码必须能被 {@code GET /s/{code}} 查回来，所以不落库就等于发了一条死链。</p>
 *
 * <p>{@code provider} 记录这条链是外部服务给的（EXTERNAL）还是本地兜底的（LOCAL），
 * 这样以后外部服务恢复了，可以按 provider 批量迁移/回填，而不是一刀切。</p>
 */
@Entity
@Table(name = "gallery_share_link", indexes = {
        @Index(name = "idx_share_code", columnList = "code", unique = true),
        @Index(name = "idx_share_image", columnList = "image_id")
})
public class ShareLink {

    /** 短链来源。 */
    public enum Provider {
        /** 外部短链服务返回的。 */
        EXTERNAL,
        /** 外部不可用，本地生成的（降级）。 */
        LOCAL
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "image_id", nullable = false)
    private Long imageId;

    @Column(nullable = false, length = 32, unique = true)
    private String code;

    /**
     * 给用户看的**短链本身**：外部服务返回的 shortUrl，本地降级时是我们自己的 /s/{code}。
     *
     * <p>这个字段是「展示用」的，不是跳转目标 —— 两者必须分开，否则降级时会写出
     * 「/s/{code} 302 到 /s/{code}」的自环（浏览器转圈到超时）。跳转目标见 {@link #targetUrl}。</p>
     */
    @Column(nullable = false, length = 500)
    private String url;

    /**
     * 短链**跳转目标**：图片的能力 URL（{@code /files/<yyyymm>/<uuid>_original.jpg?size=original}）。
     *
     * <p>为什么可以匿名直连：路径里带 32 位随机 stem，不可枚举，本身就是凭证
     * （见 {@code FileController} 类注释）。用 {@code /api/images/{id}} 那种带鉴权的地址会
     * 让分享出去的人只看到 401。</p>
     *
     * <p>允许为空是为了兼容加这个字段之前落库的老数据（ddl-auto=update 只能加列，不会回填）。</p>
     */
    @Column(name = "target_url", length = 500)
    private String targetUrl;

    @Column(nullable = false, length = 16)
    private String provider;

    /** 是否走了降级路径。冗余存一份而不是从 provider 推导，方便接口直接回给前端。 */
    @Column(nullable = false)
    private boolean degraded;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    protected ShareLink() {
    }

    public ShareLink(Long imageId, String code, String url, String targetUrl, Provider provider) {
        this.imageId = imageId;
        this.code = code;
        this.url = url;
        this.targetUrl = targetUrl;
        this.provider = provider.name();
        this.degraded = provider == Provider.LOCAL;
        this.createdAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public Long getImageId() {
        return imageId;
    }

    public String getCode() {
        return code;
    }

    public String getUrl() {
        return url;
    }

    /** 跳转目标。老数据没有这个字段，退回 url。 */
    public String getTargetUrl() {
        return targetUrl != null ? targetUrl : url;
    }

    /** 这条记录自己知道跳转目标吗（还是加 target_url 列之前的老数据）。 */
    public boolean hasExplicitTarget() {
        return targetUrl != null && !targetUrl.isBlank();
    }

    public String getProvider() {
        return provider;
    }

    public boolean isDegraded() {
        return degraded;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}