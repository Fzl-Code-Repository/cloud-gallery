package com.fzl.gallery.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fzl.gallery.config.GalleryProperties;
import com.fzl.gallery.error.BadRequestException;
import com.fzl.gallery.web.dto.HealthResponse;

/**
 * 对真实 COS 桶的往返测试。任务书约定：无凭据机器上直接跳过，不算失败。
 * 有凭据时验证三件事——key 规则不变、字节进出一字不差、错误不静默。
 */
class CosStorageRoundTripTest {

    private static CosStorageService storage;

    @BeforeAll
    static void setUp() {
        assumeTrue(CosCredentials.available(), "本机无 COS 凭据，跳过真实桶往返测试");
        GalleryProperties props = new GalleryProperties();
        props.getStorage().setProvider("cos");
        storage = new CosStorageService(props);
    }

    @AfterAll
    static void cleanUp() {
        if (storage != null) {
            storage.shutdown();
        }
    }

    @Test
    @DisplayName("按 <yyyymm>/<uuid>_<size>.jpg 写读删，字节完全一致")
    void roundTripKeepsKeyRulesAndBytes() throws Exception {
        String ym = String.valueOf(java.time.YearMonth.now())
                .replace("-", "").substring(0, 6);
        String uuid = UUID.randomUUID().toString().replace("-", "");
        String key = StorageKeys.of(StorageKeys.stem(ym, uuid),
                com.fzl.gallery.domain.ImageSize.THUMB);
        assertThat(key).matches("\\d{6}/[0-9a-f]{32}_thumb\\.jpg");

        byte[] payload = ("cos-roundtrip-" + uuid).getBytes(StandardCharsets.UTF_8);
        storage.write(key, payload);
        try {
            assertThat(storage.exists(key)).isTrue();
            assertThat(storage.size(key)).isEqualTo(payload.length);
            Optional<byte[]> back = storage.read(key);
            assertThat(back).isPresent();
            assertThat(back.get()).isEqualTo(payload);

            // 签名 URL 可用（bucket 私有也能取回内容）
            String url = storage.presignedGetUrl(key).orElseThrow();
            try (java.io.InputStream in = new java.net.URI(url).toURL().openStream()) {
                assertThat(in.readAllBytes()).isEqualTo(payload);
            }
        } finally {
            assertThat(storage.delete(key)).isTrue();
            assertThat(storage.exists(key)).isFalse();
        }
    }

    @Test
    @DisplayName("读不存在的 key 返回空 Optional（对齐 404 语义），不抛异常")
    void missingKeyIsEmptyOptional() {
        assertThat(storage.read("1970/" + UUID.randomUUID() + "_thumb.jpg")).isEmpty();
        assertThat(storage.size("1970/" + UUID.randomUUID() + "_thumb.jpg")).isZero();
    }

    @Test
    @DisplayName("穿越 key 一律 400：与 LocalDiskStorage 同一黑名单标准")
    void traversalKeysRejected() {
        assertThatThrownBy(() -> storage.read("../etc/passwd"))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> storage.write("a/../../b", new byte[1]))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> storage.read(""))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    @DisplayName("初始化成功则 storageIssue 为空、describeRoot 指向桶")
    void healthFieldsReflectProbe() {
        assertThat(storage.storageIssue()).isNull();
        assertThat(storage.describeRoot()).startsWith("cos://");
        HealthResponse h = new HealthResponse("ok", 0, 0, storage.describeRoot(), storage.storageIssue());
        assertThat(h.storageIssue()).isNull();
    }
}
