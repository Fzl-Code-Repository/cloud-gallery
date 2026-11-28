package com.fzl.gallery.repo;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

import com.fzl.gallery.domain.ShareLink;

public interface ShareLinkRepository extends JpaRepository<ShareLink, Long> {

    Optional<ShareLink> findByCode(String code);

    Optional<ShareLink> findFirstByImageIdOrderByCreatedAtDesc(Long imageId);

    boolean existsByCode(String code);
}