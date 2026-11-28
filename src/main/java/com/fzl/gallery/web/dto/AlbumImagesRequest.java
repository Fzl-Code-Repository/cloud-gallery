package com.fzl.gallery.web.dto;

import java.util.List;

import jakarta.validation.constraints.NotEmpty;

/** 相册批量加/移图片。批量而不是单张：前端多选后一次提交，少 N 次往返。 */
public record AlbumImagesRequest(
        @NotEmpty(message = "imageIds 不能为空") List<Long> imageIds
) {
}