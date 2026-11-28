package com.fzl.gallery.repo;

import java.util.Optional;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.fzl.gallery.domain.Image;

public interface ImageRepository extends JpaRepository<Image, Long> {

    Page<Image> findByOwnerId(Long ownerId, Pageable pageable);

    /**
     * 按标签过滤 + 分页。
     *
     * <p>tags 是 @ElementCollection，用 {@code member of} 走集合表；
     * 必须加 {@code distinct}，否则一张图有多个标签重复命中（虽然这里条件只有一个标签，
     * 但 join 语义仍可能返回重复行）。countQuery 要显式写，Spring Data 无法从 distinct 查询推导。</p>
     */
    @Query(value = "select distinct i from Image i join i.tags t where i.ownerId = :ownerId and t = :tag",
            countQuery = "select count(distinct i) from Image i join i.tags t where i.ownerId = :ownerId and t = :tag")
    Page<Image> findByOwnerIdAndTag(@Param("ownerId") Long ownerId, @Param("tag") String tag, Pageable pageable);

    /** 去重核心：同一 owner 下 checksum 唯一。 */
    Optional<Image> findByOwnerIdAndChecksum(Long ownerId, String checksum);

    /** 健康接口统计图片数用（全站，不分用户）。 */
    long count();

    /** 统计磁盘占用：三份文件之和，不是逻辑上的 bytes 字段。 */
    @Query("select coalesce(sum(i.bytes), 0) from Image i")
    long sumOriginalBytes();

    boolean existsByIdAndOwnerId(Long id, Long ownerId);

    /** 公开相册里展示别人的图时用：只认 public。 */
    Optional<Image> findByIdAndIsPublicTrue(Long id);
}