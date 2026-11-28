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
 * 相册。图片与相册是多对多，但这里**不用 JPA 的 @ManyToMany**，而是用一个显式连接实体
 * {@link AlbumImage}。原因：
 * <ul>
 *   <li>@ManyToMany 的「移除关联」必须把实体装进集合再 remove，中间要 fetch 整张表，
 *       删除图片时还得反向查「这张图在哪些相册里」；显式连接表一句 delete 就完事。</li>
 *   <li>连接表可以带 addedAt / 排序字段，以后做拖拽排序不用改结构。</li>
 * </ul>
 *
 * <p>slug 是对外公开访问用的稳定标识（{@code GET /api/public/albums/{slug}}）。
 * 它不等于 id、也不等于名字，这样改名不会让已分享的链接失效。</p>
 */
@Entity
@Table(name = "gallery_album", indexes = {
        @Index(name = "idx_album_owner", columnList = "owner_id"),
        @Index(name = "idx_album_slug", columnList = "slug", unique = true)
})
public class Album {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "owner_id", nullable = false)
    private Long ownerId;

    @Column(nullable = false, length = 120)
    private String name;

    @Column(length = 500)
    private String description;

    /** 对外短标识，随机生成，不可预测（避免相册被枚举）。 */
    @Column(nullable = false, length = 24, unique = true)
    private String slug;

    @Column(nullable = false)
    private boolean isPublic = false;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    @Column(nullable = false)
    private Instant updatedAt = Instant.now();

    protected Album() {
    }

    public Album(Long ownerId, String name, String slug) {
        this.ownerId = ownerId;
        this.name = name;
        this.slug = slug;
        this.createdAt = Instant.now();
        this.updatedAt = this.createdAt;
    }

    public Long getId() {
        return id;
    }

    public Long getOwnerId() {
        return ownerId;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
        touch();
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
        touch();
    }

    public String getSlug() {
        return slug;
    }

    public boolean isPublic() {
        return isPublic;
    }

    public void setPublic(boolean isPublic) {
        this.isPublic = isPublic;
        touch();
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    /** 每次变更都刷新 updatedAt，列表按它排序就是「最近改过的相册靠前」。 */
    public void touch() {
        this.updatedAt = Instant.now();
    }
}