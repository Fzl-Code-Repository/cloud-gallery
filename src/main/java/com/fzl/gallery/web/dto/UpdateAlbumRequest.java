package com.fzl.gallery.web.dto;

import jakarta.validation.constraints.Size;

/**
 * 修改相册（PATCH 语义：字段为 null 表示"不改"，而不是"清空"）。
 *
 * <p>为什么不用 PUT 全量替换：相册改名是高频操作，全量替换要求前端每次都回传
 * description 和 isPublic，漏传一个就把用户辛苦写的描述清空了。</p>
 */
public record UpdateAlbumRequest(
        @Size(max = 120, message = "相册名最长 120 字符") String name,
        @Size(max = 500, message = "描述最长 500 字符") String description,
        Boolean isPublic
) {
}