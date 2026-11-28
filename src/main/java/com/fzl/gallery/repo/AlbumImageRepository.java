package com.fzl.gallery.repo;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.fzl.gallery.domain.AlbumImage;

public interface AlbumImageRepository extends JpaRepository<AlbumImage, AlbumImage.Key> {

    List<AlbumImage> findByAlbumIdOrderByAddedAtAsc(Long albumId);

    @Query("select ai.imageId from AlbumImage ai where ai.albumId = :albumId")
    List<Long> findImageIdsByAlbumId(@Param("albumId") Long albumId);

    Optional<AlbumImage> findByAlbumIdAndImageId(Long albumId, Long imageId);

    long countByAlbumId(Long albumId);

    /**
     * 删图时清关联。
     *
     * <p>用 @Modifying 的 bulk delete 而不是「查出来逐条删」：一张图可能进了很多相册，
     * 逐条删要 N 次 select + N 次 delete；这里一条 SQL 解决，且不需要加载实体。</p>
     *
     * <p>clearAutomatically：bulk 操作绕过持久化上下文，不清的话上下文里还留着已删的连接实体。</p>
     */
    @Modifying(clearAutomatically = true)
    @Query("delete from AlbumImage ai where ai.imageId = :imageId")
    int deleteByImageIdBulk(@Param("imageId") Long imageId);

    @Modifying(clearAutomatically = true)
    @Query("delete from AlbumImage ai where ai.albumId = :albumId")
    int deleteByAlbumIdBulk(@Param("albumId") Long albumId);
}