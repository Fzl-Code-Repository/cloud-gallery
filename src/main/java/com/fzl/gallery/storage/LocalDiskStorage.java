package com.fzl.gallery.storage;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import com.fzl.gallery.config.GalleryProperties;
import com.fzl.gallery.error.BadRequestException;
import com.fzl.gallery.error.StorageException;

/**
 * 本地磁盘实现。以后换 S3 就再加一个 {@code S3Storage implements StorageService}，
 * 业务代码一行不用改（因为它只依赖接口）。
 *
 * <p>安全要点（这是全项目唯一直接摸文件系统的地方，写错了就是任意文件读/写）：</p>
 * <ol>
 *   <li>先做**字符串级**黑名单：{@code ..}、{@code \}、{@code :}、绝对路径、空段，直接拒。
 *       这拦的是「明摆着的恶意」和 Windows 盘符/ADS 之类花样。</li>
 *   <li>再做**路径级**兜底：root.resolve(key).normalize() 之后必须仍然以 root 开头。
 *       这拦的是「黑名单没想到的编码花样」（比如某些平台的符号链接、大小写差异）。</li>
 *   <li>两道都要有。只做 normalize 判断时，Windows 上 {@code C:foo} 这种相对盘符路径的
 *       normalize 行为很反直觉；只做字符串黑名单则挡不住平台特性。纵深防御成本很低。</li>
 * </ol>
 */
@Component
@ConditionalOnProperty(prefix = "gallery.storage", name = "provider",
        havingValue = "local", matchIfMissing = true)
public class LocalDiskStorage implements StorageService {

    private static final Logger log = LoggerFactory.getLogger(LocalDiskStorage.class);

    /** 归一化后的存储根，绝对路径。 */
    private final Path root;

    public LocalDiskStorage(GalleryProperties properties) {
        // toAbsolutePath 必须做：root 若是相对路径，normalize 之后的比较基准会随 cwd 变化。
        this.root = Paths.get(properties.getStorageRoot()).toAbsolutePath().normalize();
        try {
            Files.createDirectories(this.root);
        } catch (IOException e) {
            // 启动时创建不出来（磁盘只读/权限不足）就没有继续的意义，直接让应用起不来。
            throw new IllegalStateException("无法创建存储根目录: " + this.root, e);
        }
        log.info("图片存储根目录: {}", this.root);
    }

    @Override
    public void write(String key, byte[] content) {
        Path target = resolveSafe(key);
        try {
            Files.createDirectories(target.getParent());
            // 先写临时文件再原子改名：避免「写到一半进程挂了，留下一个半截 jpg」，
            // 那种文件能被 ImageIO 读出一半，排查起来极其费劲。
            Path tmp = Files.createTempFile(target.getParent(), ".upload-", ".tmp");
            try {
                Files.write(tmp, content);
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException e) {
                Files.deleteIfExists(tmp);
                throw e;
            }
        } catch (IOException e) {
            throw new StorageException("写入文件失败: " + key, e);
        }
    }

    @Override
    public Optional<byte[]> read(String key) {
        Path target = resolveSafe(key);
        if (!Files.isRegularFile(target)) {
            return Optional.empty();
        }
        try {
            return Optional.of(Files.readAllBytes(target));
        } catch (IOException e) {
            throw new StorageException("读取文件失败: " + key, e);
        }
    }

    @Override
    public boolean delete(String key) {
        Path target = resolveSafe(key);
        try {
            return Files.deleteIfExists(target);
        } catch (IOException e) {
            // 删除失败不向外抛：图片记录已经从库里删了，这里再失败也回滚不了，
            // 抛出去只会让用户看到一个假的「删除失败」。记日志交给运维清理。
            log.warn("删除文件失败，可能残留垃圾文件: {} ({})", target, e.toString());
            return false;
        }
    }

    @Override
    public boolean exists(String key) {
        return Files.isRegularFile(resolveSafe(key));
    }

    @Override
    public long size(String key) {
        Path target = resolveSafe(key);
        try {
            return Files.isRegularFile(target) ? Files.size(target) : 0L;
        } catch (IOException e) {
            return 0L;
        }
    }

    @Override
    public String describeRoot() {
        return root.toString();
    }

    /**
     * 把外部传入的 key 解析成绝对路径，并保证它没有跑出 root。
     *
     * @throws BadRequestException key 非法（含穿越片段）—— 属于调用方给错了，是 400 不是 500
     */
    private Path resolveSafe(String key) {
        if (key == null || key.isBlank()) {
            throw new BadRequestException("存储键不能为空");
        }
        String normalized = key.replace('\\', '/');

        // 第一道：字符串黑名单。注意检查的是「按 / 切分后的段」，这样 "a..b" 这种合法名字不会被误杀，
        // 而 "../a"、"a/../../b" 会被抓住。
        if (normalized.startsWith("/") || normalized.contains(":")) {
            throw new BadRequestException("非法的文件路径");
        }
        for (String segment : normalized.split("/", -1)) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) {
                throw new BadRequestException("非法的文件路径");
            }
        }
        

        // 第二道：解析后必须仍在 root 之下。
        Path resolved = root.resolve(normalized).normalize();
        if (!resolved.startsWith(root)) {
            throw new BadRequestException("非法的文件路径");
        }
        return resolved;
    }
}