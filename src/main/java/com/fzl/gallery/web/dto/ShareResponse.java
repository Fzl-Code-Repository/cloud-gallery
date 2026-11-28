package com.fzl.gallery.web.dto;

import java.time.Instant;

/**
 * 分享结果。
 *
 * <p>degraded 是这套设计的关键字段：外部短链服务不可用时我们**仍然返回 200 + 一条可用的本地短链**，
 * 只是把 degraded 标成 true。前端可以据此提示"短链服务暂不可用，已生成本地链接"，
 * 而不是让用户看到一个 500 然后不知道图片到底传没传上去。</p>
 */
public record ShareResponse(
        String code,
        String url,
        boolean degraded,
        String provider,
        Instant createdAt
) {
}