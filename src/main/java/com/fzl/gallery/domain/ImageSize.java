package com.fzl.gallery.domain;

/**
 * 一张图的三种派生尺寸。
 *
 * <p>用枚举而不是魔法字符串：文件名后缀、API 的 ?size= 参数、测试断言三处共用一套常量，
 * 拼错会编译失败而不是运行时 404。</p>
 */
public enum ImageSize {

    /** 网格列表用，200px 长边。 */
    THUMB("thumb", 200),
    /** 详情页预览用，800px 长边。 */
    MEDIUM("medium", 800),
    /** 原图。maxEdge = -1 表示不缩放。 */
    ORIGINAL("original", -1);

    private final String code;
    private final int maxEdge;

    ImageSize(String code, int maxEdge) {
        this.code = code;
        this.maxEdge = maxEdge;
    }

    public String code() {
        return code;
    }

    /** 长边上限；-1 表示原样保存。 */
    public int maxEdge() {
        return maxEdge;
    }

    /**
     * 解析 ?size= 参数。容错：null/空 视为 original，未知值也回退 original 而不是 400——
     * 图片 URL 常被各处拼接，为一个可有可无的参数把整张图打回错误页不值当。
     */
    public static ImageSize fromCode(String code) {
        if (code == null || code.isBlank()) {
            return ORIGINAL;
        }
        String normalized = code.trim().toLowerCase();
        for (ImageSize size : values()) {
            if (size.code.equals(normalized)) {
                return size;
            }
        }
        return ORIGINAL;
    }
}