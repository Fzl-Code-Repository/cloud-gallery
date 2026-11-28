package com.fzl.gallery.web;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.fzl.gallery.security.AuthPrincipal;
import com.fzl.gallery.service.AlbumService;
import com.fzl.gallery.web.dto.AlbumImagesRequest;
import com.fzl.gallery.web.dto.AlbumResponse;
import com.fzl.gallery.web.dto.CreateAlbumRequest;
import com.fzl.gallery.web.dto.UpdateAlbumRequest;

import jakarta.validation.Valid;

/** 相册接口（需登录）。 */
@RestController
@RequestMapping("/api/albums")
public class AlbumController {

    private final AlbumService albumService;

    public AlbumController(AlbumService albumService) {
        this.albumService = albumService;
    }

    @PostMapping
    public ResponseEntity<AlbumResponse> create(AuthPrincipal principal,
                                                @Valid @RequestBody CreateAlbumRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(albumService.create(principal, request));
    }

    @GetMapping
    public List<AlbumResponse> list(AuthPrincipal principal) {
        return albumService.list(principal);
    }

    @GetMapping("/{id}")
    public AlbumResponse detail(AuthPrincipal principal, @PathVariable Long id) {
        return albumService.detail(principal, id);
    }

    /** PATCH：只改传了的字段。 */
    @PatchMapping("/{id}")
    public AlbumResponse update(AuthPrincipal principal, @PathVariable Long id,
                                @Valid @RequestBody UpdateAlbumRequest request) {
        return albumService.update(principal, id, request);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(AuthPrincipal principal, @PathVariable Long id) {
        albumService.delete(principal, id);
        return ResponseEntity.noContent().build();
    }

    /**
     * 加图片。
     *
     * <p>用 POST /images 而不是 PUT：语义是「把这一批加进来」，重复调用应当无副作用（幂等实现），
     * 但路径表达的是集合上的新增操作。</p>
     */
    @PostMapping("/{id}/images")
    public AlbumResponse addImages(AuthPrincipal principal, @PathVariable Long id,
                                   @Valid @RequestBody AlbumImagesRequest request) {
        return albumService.addImages(principal, id, request.imageIds());
    }

    /** 移图片。用 DELETE + body 而不是 /images/{imageId}：前端多选一次移除，少 N 次请求。 */
    @DeleteMapping("/{id}/images")
    public AlbumResponse removeImages(AuthPrincipal principal, @PathVariable Long id,
                                      @Valid @RequestBody AlbumImagesRequest request) {
        return albumService.removeImages(principal, id, request.imageIds());
    }
}