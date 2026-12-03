package com.fzl.gallery.storage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * COS 凭据加载。铁律：**代码和配置里永远不出现密钥值**，只有这一条读取路径——
 * <ol>
 *   <li>环境变量：{@code COS_SECRET_ID} / {@code COS_SECRET_KEY} / {@code COS_BUCKET} / {@code COS_REGION}</li>
 *   <li>逐项回落文件：{@code COS_CREDENTIALS_FILE} 指向的 JSON（默认 {@code D:/F-ALL/.secrets/cos.json}），
 *       键名兼容 secretId / SecretId / secret_id 三种写法</li>
 *   <li>任一项两处都拿不到 → 抛 {@link IllegalStateException}，消息里点名缺哪几项、找过哪里。
 *       绝不编默认值，绝不静默换别的凭据。</li>
 * </ol>
 */
public record CosCredentials(String secretId, String secretKey, String bucket, String region) {

    private static final String DEFAULT_FILE = "D:/F-ALL/.secrets/cos.json";
    private static final Map<String, String> ENV_TO_JSON_KEYS = Map.of(
            "COS_SECRET_ID", "secretid",
            "COS_SECRET_KEY", "secretkey",
            "COS_BUCKET", "bucket",
            "COS_REGION", "region");

    public static CosCredentials load() {
        Path file = Paths.get(System.getenv().getOrDefault("COS_CREDENTIALS_FILE", DEFAULT_FILE));
        return load(System.getenv(), file);
    }

    /** 可注入 env/文件的内核，单测直接跑这里。 */
    static CosCredentials load(Map<String, String> env, Path file) {
        Map<String, String> fromFile = readJsonFile(file);

        List<String> missing = new ArrayList<>();
        Map<String, String> resolved = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : ENV_TO_JSON_KEYS.entrySet()) {
            String fromEnv = env.get(e.getKey());
            String value = (fromEnv != null && !fromEnv.isBlank()) ? fromEnv.trim() : fromFile.get(e.getValue());
            if (value == null || value.isBlank()) {
                missing.add(e.getKey());
            } else {
                resolved.put(e.getKey(), value);
            }
        }
        if (!missing.isEmpty()) {
            throw new IllegalStateException("COS 凭据不完整，缺少: " + String.join(", ", missing)
                    + "。已查找: 环境变量；文件 " + file
                    + "（可通过 COS_CREDENTIALS_FILE 指定）。请把值放入环境变量或该 JSON 文件，禁止写进代码。");
        }
        return new CosCredentials(
                resolved.get("COS_SECRET_ID"), resolved.get("COS_SECRET_KEY"),
                resolved.get("COS_BUCKET"), resolved.get("COS_REGION"));
    }

    /** 供测试/工具判断本机现在能不能真的连 COS。 */
    public static boolean available() {
        try {
            load();
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static Map<String, String> readJsonFile(Path file) {
        Map<String, String> result = new LinkedHashMap<>();
        if (!Files.isRegularFile(file)) {
            return result;
        }
        try {
            JsonNode root = new ObjectMapper().readTree(Files.readAllBytes(file));
            root.fields().forEachRemaining(entry ->
                    result.put(normalizeKey(entry.getKey()), entry.getValue().asText("")));
        } catch (IOException e) {
            throw new IllegalStateException("COS 凭据文件存在但无法解析: " + file + " (" + e.getMessage() + ")", e);
        }
        return result;
    }

    /** secretId / SecretId / secret_id 归一到同一个键。 */
    private static String normalizeKey(String raw) {
        return raw.toLowerCase().replace("_", "");
    }
}
