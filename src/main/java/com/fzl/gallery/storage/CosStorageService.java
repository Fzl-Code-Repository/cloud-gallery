package com.fzl.gallery.storage;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Date;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import com.fzl.gallery.config.GalleryProperties;
import com.fzl.gallery.error.BadRequestException;
import com.fzl.gallery.error.StorageException;
import com.qcloud.cos.COSClient;
import com.qcloud.cos.ClientConfig;
import com.qcloud.cos.auth.BasicCOSCredentials;
import com.qcloud.cos.exception.CosClientException;
import com.qcloud.cos.exception.CosServiceException;
import com.qcloud.cos.http.HttpMethodName;
import com.qcloud.cos.http.HttpProtocol;
import com.qcloud.cos.model.GeneratePresignedUrlRequest;
import com.qcloud.cos.model.GetObjectRequest;
import com.qcloud.cos.model.HeadBucketRequest;
import com.qcloud.cos.model.ObjectMetadata;
import com.qcloud.cos.region.Region;

/**
 * 腾讯云 COS 实现。只有 {@code gallery.storage.provider=cos} 才会装配，
 * 默认 local——别人的机器拉了代码不需要任何凭据也能跑。
 *
 * <p>语义与 {@link LocalDiskStorage} 完全对齐：key 规则一字不改
 * （{@code <yyyymm>/<uuid>_<size>.jpg}），读不到返回空 Optional，写失败抛异常不留半截。
 * <b>任何 COS 错误都直接抛出，绝不静默回落到本地磁盘</b>——「有的图在 COS、有的在本地」
 * 是最难排查的状态。</p>
 *
 * <p>启动流程：读凭据（缺 → 直接起不来，错误点名缺哪几项）→ 建客户端 →
 * 探一次 headBucket（失败不阻断启动，但 log.error 并计入 {@link #storageIssue()}，
 * 由 /api/health 带出）。</p>
 */
@Component
@ConditionalOnProperty(prefix = "gallery.storage", name = "provider", havingValue = "cos")
public class CosStorageService implements StorageService {

    private static final Logger log = LoggerFactory.getLogger(CosStorageService.class);

    private final COSClient client;
    private final String bucket;
    private final String region;
    private final long presignTtlSeconds;

    /** headBucket 探测失败的诊断信息；null = 正常。 */
    private volatile String storageIssue;

    public CosStorageService(GalleryProperties properties) {
        this.presignTtlSeconds = Math.max(3600, properties.getCos().getPresignTtlSeconds());
        CosCredentials creds;
        try {
            creds = CosCredentials.load();
        } catch (IllegalStateException e) {
            // provider=cos 但凭据不全：明确报错，指出缺哪几项。不做任何回落。
            log.error("COS 初始化失败: {}", e.getMessage());
            throw e;
        }
        this.bucket = creds.bucket();
        this.region = creds.region();
        ClientConfig config = new ClientConfig(new Region(creds.region()));
        config.setHttpProtocol(HttpProtocol.https);
        this.client = new COSClient(new BasicCOSCredentials(creds.secretId(), creds.secretKey()), config);
        probe();
        log.info("图片存储切换到腾讯云 COS: bucket={} region={} presignTtl={}s",
                bucket, region, presignTtlSeconds);
    }

    /** 启动时探一次桶可达性。失败只记录诊断，不阻断启动（凭据对但网络抖一下不该杀掉整个服务）。 */
    private void probe() {
        try {
            client.headBucket(new HeadBucketRequest(bucket));
            this.storageIssue = null;
        } catch (CosServiceException e) {
            this.storageIssue = classify("headBucket", e);
            log.error("COS 桶探测失败 bucket={} region={}: {}", bucket, region, storageIssue);
        } catch (CosClientException e) {
            this.storageIssue = classify("headBucket(客户端)", e);
            log.error("COS 桶探测失败 bucket={} region={}: {}", bucket, region, storageIssue);
        }
    }

    @Override
    public void write(String key, byte[] content) {
        String normalized = validateKey(key);
        try {
            ObjectMetadata meta = new ObjectMetadata();
            meta.setContentLength(content.length);
            meta.setContentType("image/jpeg");
            client.putObject(bucket, normalized, new ByteArrayInputStream(content), meta);
        } catch (CosClientException e) {
            throw new StorageException("COS 写入失败 key=" + normalized + ": "
                    + classify("putObject", e), e);
        }
    }

    @Override
    public Optional<byte[]> read(String key) {
        String normalized = validateKey(key);
        if (!exists(normalized)) {
            return Optional.empty();
        }
        try (InputStream in = client.getObject(new GetObjectRequest(bucket, normalized))
                .getObjectContent()) {
            return Optional.of(readAll(in));
        } catch (CosClientException | IOException e) {
            throw new StorageException("COS 读取失败 key=" + normalized + ": "
                    + classify("getObject", e), e);
        }
    }

    @Override
    public boolean delete(String key) {
        String normalized = validateKey(key);
        try {
            if (!client.doesObjectExist(bucket, normalized)) {
                return false;
            }
            client.deleteObject(bucket, normalized);
            return true;
        } catch (CosClientException e) {
            // 与 LocalDiskStorage 对齐：删除失败只告警不抛（DB 记录已删，抛出去只是假失败）。
            log.warn("COS 删除失败，可能残留对象: {} ({})", normalized, classify("deleteObject", e));
            return false;
        }
    }

    @Override
    public boolean exists(String key) {
        String normalized = validateKey(key);
        try {
            return client.doesObjectExist(bucket, normalized);
        } catch (CosClientException e) {
            throw new StorageException("COS 存在性检查失败 key=" + normalized + ": "
                    + classify("doesObjectExist", e), e);
        }
    }

    @Override
    public long size(String key) {
        String normalized = validateKey(key);
        try {
            return client.getObjectMetadata(bucket, normalized).getContentLength();
        } catch (CosServiceException e) {
            if (e.getStatusCode() == 404) {
                return 0L;
            }
            throw new StorageException("COS 取大小失败 key=" + normalized + ": "
                    + classify("getObjectMetadata", e), e);
        } catch (CosClientException e) {
            throw new StorageException("COS 取大小失败 key=" + normalized + ": "
                    + classify("getObjectMetadata", e), e);
        }
    }

    @Override
    public Optional<String> presignedGetUrl(String key) {
        String normalized = validateKey(key);
        try {
            Date expiration = new Date(System.currentTimeMillis() + presignTtlSeconds * 1000);
            GeneratePresignedUrlRequest request =
                    new GeneratePresignedUrlRequest(bucket, normalized, HttpMethodName.GET);
            request.setExpiration(expiration);
            return Optional.of(client.generatePresignedUrl(request).toString());
        } catch (CosClientException e) {
            throw new StorageException("COS 生成签名 URL 失败 key=" + normalized + ": "
                    + classify("generatePresignedUrl", e), e);
        }
    }

    @Override
    public String describeRoot() {
        return "cos://" + bucket + " (" + region + ")";
    }

    @Override
    public String storageIssue() {
        return storageIssue;
    }

    /** 关闭底层 HTTP 连接池。Spring 关停容器时调用。 */
    public void shutdown() {
        try {
            client.shutdown();
        } catch (RuntimeException e) {
            log.debug("COS 客户端关闭异常（可忽略）: {}", e.toString());
        }
    }

    /** key 校验与 LocalDiskStorage 的字符串黑名单对齐（没有 root 可比较，所以只有第一道）。
     * COS 的 key 允许 ".." 段，但那意味着一个坏 key 能越过分区目录批量误删/误读，
     * 与本地实现同一标准最容易保持一致。
     */
    private static String validateKey(String key) {
        if (key == null || key.isBlank()) {
            throw new BadRequestException("存储键不能为空");
        }
        String normalized = key.replace('\\', '/');
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        if (normalized.contains(":")) {
            throw new BadRequestException("非法的文件路径");
        }
        for (String segment : normalized.split("/", -1)) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) {
                throw new BadRequestException("非法的文件路径");
            }
        }
        return normalized;
    }

    /** 把 SDK 异常压缩成一行诊断：环节 + HTTP 状态 + 错误码 + RequestId，便于一眼定位。 */
    private String classify(String stage, Exception e) {
        if (e instanceof CosServiceException cse) {
            return "环节=" + stage + " HTTP=" + cse.getStatusCode()
                    + " code=" + cse.getErrorCode()
                    + " requestId=" + cse.getRequestId()
                    + " msg=" + cse.getMessage();
        }
        return "环节=" + stage + " 客户端错误=" + e.getMessage()
                + "（检查网络/Region 是否正确: region=" + region + "）";
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        in.transferTo(out);
        return out.toByteArray();
    }
}
