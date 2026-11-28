package com.fzl.gallery.domain;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.Set;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;

/**
 * 图片元数据。二进制本身不进库，只在磁盘上（见 {@code StorageService}）。
 *
 * <p>关键设计：</p>
 * <ul>
 *   <li>{@code checksum} 是文件内容的 sha256，和 ownerId 一起做唯一约束，实现「同一用户
 *       重复上传同一张图直接返回旧记录」。为什么按用户而不是全局：不同用户上传同一张图
 *       应该各自拥有独立记录（各自可删、可改名），共享文件是后续可以做的优化，
 *       但会让「A 删除图片导致 B 的图裂开」这种问题复杂化，这里不做。</li>
 *   <li>{@code storagePath} 存的是「相对 storageRoot 的目录 + 不含尺寸后缀的文件名主干」，
 *       例如 {@code 202611/ab12...}，实际文件是 {@code 202611/ab12..._thumb.jpg}。
 *       这样换存储实现（S3 key）时不用改表结构。</li>
 *   <li>宽高等只在原图上记录，缩略图尺寸可由 maxEdge 推出来。</li>
 * </ul>
 */
@Entity
@Table(name = "gallery_image", indexes = {
        @Index(name = "idx_image_owner", columnList = "owner_id"),
        @Index(name = "idx_image_owner_checksum", columnList = "owner_id,checksum", unique = true)
})
public class Image {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "owner_id", nullable = false)
    private Long ownerId;

    /** 原始文件名，仅用于展示和下载时给个像样的名字，不参与磁盘路径（防穿越第一道）。 */
    @Column(length = 255)
    private String originalFilename;

    @Column(length = 200)
    private String title;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "gallery_image_tag", joinColumns = @JoinColumn(name = "image_id"))
    @Column(name = "tag", length = 40)
    private Set<String> tags = new LinkedHashSet<>();

    @Column(nullable = false, length = 64)
    private String checksum;

    @Column(nullable = false, length = 100)
    private String storagePath;

    @Column(nullable = false, length = 60)
    private String mimeType;

    @Column(nullable = false)
    private int width;

    @Column(nullable = false)
    private int height;

    /** 原图字节数（不是三份之和），健康接口的 storageBytes 另算实际占用。 */
    @Column(nullable = false)
    private long bytes;

    /** 公开后，非 owner 也能 GET /api/images/{id} 看。默认私有。 */
    @Column(nullable = false)
    private boolean isPublic = false;

    @Column(nullable = false)
    private Instant createdAt = Instant.now();

    protected Image() {
    }

    public Image(Long ownerId, String storagePath, String checksum, String mimeType,
                 int width, int height, long bytes) {
        this.ownerId = ownerId;
        this.storagePath = storagePath;
        this.checksum = checksum;
        this.mimeType = mimeType;
        this.width = width;
        this.height = height;
        this.bytes = bytes;
        this.createdAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public Long getOwnerId() {
        return ownerId;
    }

    public String getOriginalFilename() {
        return originalFilename;
    }

    public void setOriginalFilename(String originalFilename) {
        this.originalFilename = originalFilename;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public Set<String> getTags() {
        return tags;
    }

    public void setTags(Set<String> tags) {
        this.tags = tags;
    }

    public String getChecksum() {
        return checksum;
    }

    public String getStoragePath() {
        return storagePath;
    }

    public String getMimeType() {
        return mimeType;
    }

    public int getWidth() {
        return width;
    }

    public int getHeight() {
        return height;
    }

    public long getBytes() {
        return bytes;
    }

    public boolean isPublic() {
        return isPublic;
    }

    public void setPublic(boolean isPublic) {
        this.isPublic = isPublic;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}