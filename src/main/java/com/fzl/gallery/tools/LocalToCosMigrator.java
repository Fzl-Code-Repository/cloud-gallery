package com.fzl.gallery.tools;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import com.fzl.gallery.storage.CosCredentials;
import com.qcloud.cos.COSClient;
import com.qcloud.cos.ClientConfig;
import com.qcloud.cos.auth.BasicCOSCredentials;
import com.qcloud.cos.model.ObjectMetadata;
import com.qcloud.cos.region.Region;

/**
 * 本地磁盘 → COS 批量迁移（复制，绝不删除本地文件——任务书红线）。
 *
 * <p>幂等：目标 key 已存在则跳过，中断后可直接重跑。
 * key 规则 = 相对 storage-root 的路径（{@code <yyyymm>/<uuid>_<size>.jpg}），与线上读取路径一字不差。</p>
 *
 * <p>用法（仓库根目录）：</p>
 * <pre>
 * mvn -q -DskipTests compile org.codehaus.mojo:exec-maven-plugin:3.1.0:java \
 *     "-Dexec.mainClass=com.fzl.gallery.tools.LocalToCosMigrator"
 * # 可选：-Dexec.args="--root ./data/storage"
 * </pre>
 * <p>失败清单写到 ./cos-migrate-failures.txt，退出码非 0。</p>
 */
public final class LocalToCosMigrator {

    public static void main(String[] args) throws IOException {
        Path root = parseRoot(args);
        if (!Files.isDirectory(root)) {
            System.err.println("storage-root 不存在: " + root.toAbsolutePath());
            System.exit(2);
        }
        CosCredentials creds = CosCredentials.load();
        ClientConfig config = new ClientConfig(new Region(creds.region()));
        COSClient client = new COSClient(new BasicCOSCredentials(creds.secretId(), creds.secretKey()), config);

        List<Path> files;
        try (Stream<Path> s = Files.walk(root)) {
            files = s.filter(Files::isRegularFile).toList();
        }
        System.out.printf("发现 %d 个本地文件，目标 cos://%s (%s)%n", files.size(), creds.bucket(), creds.region());

        int ok = 0, skipped = 0;
        List<String> failures = new ArrayList<>();
        int i = 0;
        for (Path f : files) {
            i++;
            String key = root.relativize(f).toString().replace('\\', '/');
            try {
                if (client.doesObjectExist(creds.bucket(), key)) {
                    skipped++;
                } else {
                    byte[] bytes = Files.readAllBytes(f);
                    ObjectMetadata meta = new ObjectMetadata();
                    meta.setContentLength(bytes.length);
                    meta.setContentType("image/jpeg");
                    client.putObject(creds.bucket(), key, new ByteArrayInputStream(bytes), meta);
                    ok++;
                }
            } catch (Exception e) {
                failures.add(key + " :: " + e.getClass().getSimpleName() + ": " + e.getMessage());
            }
            if (i % 20 == 0 || i == files.size()) {
                System.out.printf("进度 %d/%d（上传 %d，跳过 %d，失败 %d）%n",
                        i, files.size(), ok, skipped, failures.size());
            }
        }

        client.shutdown();
        if (!failures.isEmpty()) {
            Path out = Paths.get("cos-migrate-failures.txt");
            Files.write(out, failures);
            System.err.println("有 " + failures.size() + " 个失败，清单见 " + out.toAbsolutePath());
            System.exit(1);
        }
        System.out.println("迁移完成：上传 " + ok + "，跳过已存在 " + skipped + "，失败 0。本地文件全部保留。");
    }

    private static Path parseRoot(String[] args) {
        for (int a = 0; a < args.length - 1; a++) {
            if ("--root".equals(args[a])) {
                return Paths.get(args[a + 1]);
            }
        }
        String env = System.getenv("GALLERY_STORAGE_ROOT");
        return Paths.get(env != null && !env.isBlank() ? env : "./data/storage");
    }
}
