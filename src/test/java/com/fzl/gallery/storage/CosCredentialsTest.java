package com.fzl.gallery.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 凭据加载单测：不碰网络，专门验证「缺哪项报哪项」这条铁律——
 * 这是没有 COS 凭据时唯一能跑、也最需要在没有凭据时被验证的行为。
 */
class CosCredentialsTest {

    @Test
    @DisplayName("四项全缺：异常消息点名所有缺失项，且不回落到任何默认值")
    void allMissingListsEveryKey() {
        Map<String, String> emptyEnv = Map.of();
        assertThatThrownBy(() -> CosCredentials.load(emptyEnv, Path.of("nonexistent-cos.json")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("COS_SECRET_ID")
                .hasMessageContaining("COS_SECRET_KEY")
                .hasMessageContaining("COS_BUCKET")
                .hasMessageContaining("COS_REGION");
    }

    @Test
    @DisplayName("只缺一项：消息只点名那一项")
    void partialMissingNamesOnlyTheGap(@TempDir Path tmp) throws IOException {
        Files.writeString(tmp.resolve("cos.json"), """
                {"secretId":"id-1","secretKey":"key-1","bucket":"b-1"}
                """);
        assertThatThrownBy(() -> CosCredentials.load(Map.of(), tmp.resolve("cos.json")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("COS_REGION");
    }

    @Test
    @DisplayName("环境变量优先于文件；文件键名兼容 secret_id / SecretId 写法")
    void envWinsAndJsonKeysNormalized(@TempDir Path tmp) throws IOException {
        Files.writeString(tmp.resolve("cos.json"), """
                {"SecretId":"from-file","secret_key":"from-file","bucket":"b","region":"r"}
                """);
        CosCredentials creds = CosCredentials.load(Map.of("COS_SECRET_ID", "from-env"), tmp.resolve("cos.json"));
        assertThat(creds.secretId()).isEqualTo("from-env");
        assertThat(creds.secretKey()).isEqualTo("from-file");
        assertThat(creds.bucket()).isEqualTo("b");
        assertThat(creds.region()).isEqualTo("r");
    }

    @Test
    @DisplayName("空值等于没给：env 里的空串不会顶掉文件值，也不会被当成有效凭据")
    void blankIsMissing(@TempDir Path tmp) throws IOException {
        Files.writeString(tmp.resolve("cos.json"), """
                {"secretId":"","secretKey":"","bucket":"","region":""}
                """);
        assertThatThrownBy(() -> CosCredentials.load(Map.of("COS_SECRET_ID", "  "), tmp.resolve("cos.json")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("COS_SECRET_KEY");
    }

    @Test
    @DisplayName("凭据文件存在但非法 JSON：报错点名文件路径，而不是当作没找到")
    void brokenJsonIsExplicit(@TempDir Path tmp) throws IOException {
        Path bad = tmp.resolve("cos.json");
        Files.writeString(bad, "not-json{{{");
        assertThatThrownBy(() -> CosCredentials.load(Map.of(), bad))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("无法解析")
                .hasMessageContaining(bad.toString());
    }
}
