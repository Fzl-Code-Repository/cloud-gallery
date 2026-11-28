package com.fzl.gallery.repo;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import com.fzl.gallery.domain.Album;

public interface AlbumRepository extends JpaRepository<Album, Long> {

    List<Album> findByOwnerIdOrderByUpdatedAtDesc(Long ownerId);

    Optional<Album> findBySlug(String slug);

    /** 公开浏览只认 public 的相册；私有相册的 slug 对外表现成 404。 */
    Optional<Album> findBySlugAndIsPublicTrue(String slug);

    Optional<Album> findByIdAndOwnerId(Long id, Long ownerId);

    boolean existsBySlug(String slug);
}