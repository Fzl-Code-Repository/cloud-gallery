package com.fzl.gallery.web.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** 新建相册。public 默认 false，必须显式传入才会公开。 */
public record CreateAlbumRequest(
        @NotBlank(message = "相册名不能为空")
        @Size(max = 120, message = "相册名最长 120 字符")
        String name,

        @Size(max = 500, message = "描述最长 500 字符")
        String description,

        Boolean isPublic
) {
}