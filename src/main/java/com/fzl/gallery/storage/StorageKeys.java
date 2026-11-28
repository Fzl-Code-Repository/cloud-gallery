package com.fzl.gallery.storage;

import com.fzl.gallery.domain.ImageSize;

/**
 * 存储键的拼装规则集中在这里。
 *
 * <p>三个地方必须一致：service 写文件时的 key、文件服务读文件时由 URL 反推的 key、
 * 删图时算出来的 key。散落在各处手拼字符串，改一次命名规则（比如加 .jpeg 后缀、
 * 加前缀目录）就会出现「写了读不到、删了删不掉」的静默 bug。</p>
 *
 * <p>布局：{@code <yyyymm>/<uuid>_<size>.jpg}。按年月分目录是因为单目录几十万文件
 * 在 Windows/NTFS 上目录遍历会明显变慢，也方便按时间归档/冷备。</p>
 */
public final class StorageKeys {

    private StorageKeys() {
    }

    /** 生成某一尺寸的 key，例如 {@code 202611/9f3a..._thumb.jpg}。 */
    public static String of(String stem, ImageSize size) {
        return stem + "_" + size.code() + ".jpg";
    }

    /** 生成文件名主干（不含尺寸后缀），month 形如 {@code 202611}。 */
    public static String stem(String yearMonth, String uuid) {
        return yearMonth + "/" + uuid;
    }

    /**
     * 从任意 key 反推主干：去掉 {@code _thumb.jpg}/{@code _medium.jpg}/{@code _original.jpg} 后缀。
     * 对不上就原样返回——让上层拿它去查/去拼，查不到自然 404，不做多余猜测。
     */
    public static String stemOf(String key) {
        if (key == null) {
            return "";
        }
        for (ImageSize size : ImageSize.values()) {
            String suffix = "_" + size.code() + ".jpg";
            if (key.endsWith(suffix)) {
                return key.substring(0, key.length() - suffix.length());
            }
        }
        return key;
    }
}