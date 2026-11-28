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

    /** 完整可访问 URL：外部服务给我们什么就存什么；本地降级时是自己拼的 /s/{code}。 */
    @Column(nullable = false, length = 500)
    private String url;

    @Column(nullable = false, length = 16)
    private String provider;

    /** 是否走了降级路径。冗余存一份而不是从 provider 推导，方便接口直接回给前端。 */
    @Column(nullable = false)
    private boolean degraded;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    protected ShareLink() {
    }

    public ShareLink(Long imageId, String code, String url, Provider provider) {
        this.imageId = imageId;
        this.code = code;
        this.url = url;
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