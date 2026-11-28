package com.fzl.gallery.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.UUID;

import org.springframework.stereotype.Service;

/**
 * 小工具集合：sha256、年月目录、UUID。抽出来是因为多个 service 都要用，
 * 而且这几段逻辑都带「为什么这么写」的讲究（见方法注释）。
 */
@Service
public class HashService {

    private static final DateTimeFormatter YEAR_MONTH =
            DateTimeFormatter.ofPattern("yyyyMM").withZone(ZoneOffset.UTC);

    /**
     * sha256 十六进制小写。
     *
     * <p>不用 MD5：虽然这里只是去重用途、不涉及安全，但 sha256 在现代 JVM 上
     * 有 SHA-NI 硬件加速，10MB 文件耗时可忽略，没有理由选一个已经不能出现在
     * 任何代码审查里的算法。</p>
     */
    public String sha256(byte[] bytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JRE 不支持 SHA-256", e);
        }
    }

    /** 按 UTC 年月分目录，例如 202611。用 UTC 而不是本地时区，避免服务器换时区导致目录跳变。 */
    public String yearMonth() {
        return YEAR_MONTH.format(Instant.now());
    }

    /** 文件名主干用的随机串。用 UUID 而不是自增 id：不泄露上传量，也不会被枚举。 */
    public String randomStem() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    /** 短链码：8 位 base36 级别的随机串，足够短也足够难猜（36^8 ≈ 2.8e12）。 */
    public String randomCode(int length) {
        String alphabet = "0123456789abcdefghijklmnopqrstuvwxyz";
        byte[] random = new byte[length];
        new java.security.SecureRandom().nextBytes(random);
        StringBuilder sb = new StringBuilder(length);
        for (byte b : random) {
            sb.append(alphabet.charAt(Math.floorMod(b, alphabet.length())));
        }
        return sb.toString();
    }

    /** 相册 slug：12 位，比短链码长一点，因为 slug 会出现在公开 URL 里且长期有效。 */
    public String randomSlug() {
        return randomCode(12);
    }

    /** 把用户给的 tags 逐个 trim + 去空 + 截断，防止超长串撑爆列宽（40）。 */
    public java.util.Set<String> normalizeTags(java.util.Collection<String> raw) {
        java.util.Set<String> result = new java.util.LinkedHashSet<>();
        if (raw == null) {
            return result;
        }
        for (String tag : raw) {
            if (tag == null) {
                continue;
            }
            // 有的前端会把 "a,b,c" 整个塞进一个字段，这里也顺手拆开。
            for (String part : tag.split(",")) {
                String trimmed = part.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }
                if (trimmed.length() > 40) {
                    trimmed = trimmed.substring(0, 40);
                }
                result.add(trimmed);
            }
        }
        return result;
    }

    /** 仅用于测试/调试时把任意字符串转成稳定的短标识。 */
    public String shortHash(String input) {
        return sha256(input.getBytes(StandardCharsets.UTF_8)).substring(0, 8);
    }
}