package com.fzl.gallery.domain;

import java.io.Serializable;
import java.time.Instant;
import java.util.Objects;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

/**
 * 相册-图片的连接实体（多对多）。
 *
 * <p>复合主键用 {@link IdClass} 而不是 {@code @EmbeddedId}：字段仍以 albumId/imageId 平铺，
 * 写 JPQL 和派生查询（{@code findByAlbumId}）时更顺，不用 {@code id.albumId} 这种绕路写法。</p>
 *
 * <p>等价的「同一张图重复加同一相册」由主键天然保证：第二次插入会撞主键，
 * service 层捕获后按幂等处理（直接当成功返回），所以接口可以放心重试。</p>
 */
@Entity
@Table(name = "gallery_album_image", indexes = {
        @Index(name = "idx_ai_album", columnList = "album_id"),
        @Index(name = "idx_ai_image", columnList = "image_id")
})
@IdClass(AlbumImage.Key.class)
public class AlbumImage {

    @Id
    @Column(name = "album_id", nullable = false)
    private Long albumId;

    @Id
    @Column(name = "image_id", nullable = false)
    private Long imageId;

    @Column(nullable = false)
    private Instant addedAt = Instant.now();

    protected AlbumImage() {
    }

    public AlbumImage(Long albumId, Long imageId) {
        this.albumId = albumId;
        this.imageId = imageId;
        this.addedAt = Instant.now();
    }

    public Long getAlbumId() {
        return albumId;
    }

    public Long getImageId() {
        return imageId;
    }

    public Instant getAddedAt() {
        return addedAt;
    }

    /** 复合主键。JPA 要求它 public、无参可构造、实现 equals/hashCode。 */
    public static class Key implements Serializable {

        private Long albumId;
        private Long imageId;

        public Key() {
        }

        public Key(Long albumId, Long imageId) {
            this.albumId = albumId;
            this.imageId = imageId;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof Key other)) {
                return false;
            }
            return Objects.equals(albumId, other.albumId) && Objects.equals(imageId, other.imageId);
        }

        @Override
        public int hashCode() {
            return Objects.hash(albumId, imageId);
        }
    }
}