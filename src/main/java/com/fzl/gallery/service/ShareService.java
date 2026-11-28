package com.fzl.gallery.service;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fzl.gallery.config.GalleryProperties;
import com.fzl.gallery.domain.Image;
import com.fzl.gallery.domain.ShareLink;
import com.fzl.gallery.error.NotFoundException;
import com.fzl.gallery.repo.ImageRepository;
import com.fzl.gallery.repo.ShareLinkRepository;
import com.fzl.gallery.security.AuthPrincipal;
import com.fzl.gallery.web.dto.ShareResponse;

/**
 * 分享短链。核心是**优雅降级**：
 *
 * <p>外部短链服务（默认 127.0.0.1:8082）是另一个项目，随时可能没启动。它对本项目来说是
 * 「锦上添花」能力，不是核心链路。所以规矩是：</p>
 * <ul>
 *   <li>**任何**外部异常（连不上、超时、返回 5xx、返回体不是预期 JSON、缺字段）都归一到同一条降级路径；</li>
 *   <li>降级时我们自己生成短码、**落库**，这样 {@code GET /s/{code}} 能真的跳过去，链接不是死的；</li>
 *   <li>响应仍然是 200，只把 {@code degraded} 标成 true。**绝不 500**。</li>
 * </ul>
 *
 * <p>为什么用 JDK 的 HttpClient 而不是 RestTemplate/WebClient：只需要发一个 POST、读一个小 JSON，
 * JDK 自带的就够，而且能精确控制 connectTimeout（RestTemplate 默认那是无限等，
 * 外部服务挂住会把 Tomcat 线程池慢慢吃光）。</p>
 */
@Service
public class ShareService {

    private static final Logger log = LoggerFactory.getLogger(ShareService.class);

    private final ImageRepository imageRepository;
    private final ShareLinkRepository shareLinkRepository;
    private final HashService hashService;
    private final GalleryProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public ShareService(ImageRepository imageRepository,
                        ShareLinkRepository shareLinkRepository,
                        HashService hashService,
                        GalleryProperties properties,
                        ObjectMapper objectMapper) {
        this.imageRepository = imageRepository;
        this.shareLinkRepository = shareLinkRepository;
        this.hashService = hashService;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(properties.getShare().getConnectTimeoutMs()))
                .build();
    }

    /**
     * 为图片创建分享短链。重复调用返回同一条（不每次生成新短码，否则分享面板一刷新就多一条链接）。
     */
    @Transactional
    public ShareResponse create(AuthPrincipal principal, Long imageId) {
        Image image = imageRepository.findById(imageId)
                .orElseThrow(() -> new NotFoundException("图片不存在"));
        if (!image.getOwnerId().equals(principal.userId())) {
            throw new com.fzl.gallery.error.ForbiddenException("无权分享该图片");
        }

        // 幂等：已经有短链就直接返回。这里不做"过期重建"——本项目的短链不过期。
        return shareLinkRepository.findFirstByImageIdOrderByCreatedAtDesc(imageId)
                .map(this::toResponse)
                .orElseGet(() -> createFresh(image));
    }

    private ShareResponse createFresh(Image image) {
        // 分享目标必须是**不需要登录**的地址。
        //
        // 这里原来写的是 /api/images/{id}，那个端点挂在鉴权拦截器下面，所以任何人点开分享链接
        // 看到的都是 {"status":401,"error":"unauthorized","message":"请先登录"} —— 分享等于没分享。
        // 正确的目标是 /files/ 下的能力 URL：路径里带 32 位随机 stem，不可枚举，本身就是凭证，
        // 所以它能匿名直连。用 original 那一档，分享出去的是原图。
        String targetUrl = capabilityUrl(image);

        // 第一步：尝试外部服务。整个调用包在 try 里，兜住一切。
        ShareLink external = tryExternal(image.getId(), targetUrl);
        if (external != null) {
            return toResponse(shareLinkRepository.save(external));
        }

        // 第二步：降级。本地短码落库，保证 /s/{code} 可解析。
        //
        // 一行里要存两个不同的东西：给人看的短链（url）和点开之后去哪（targetUrl）。
        // 早先只有一个 url 字段，于是这里只能二选一，两种写法都是错的：
        // 存 /s/{code} → /s/{code} 302 到自己，浏览器转圈到超时；
        // 存 /files/... → 前端拿到的「分享链接」其实是原图长地址，根本没缩短。
        String code = uniqueCode();
        String shortUrl = properties.getShare().getPublicBaseUrl() + "/s/" + code;
        ShareLink local = new ShareLink(image.getId(), code, shortUrl, targetUrl, ShareLink.Provider.LOCAL);
        log.info("短链服务不可用，已降级为本地短码 imageId={} code={} target={}",
                image.getId(), code, targetUrl);
        return toResponse(shareLinkRepository.save(local));
    }

    /**
     * 调外部短链服务。
     *
     * @return 成功则返回待保存的 ShareLink；任何异常都返回 null（调用方走降级）
     */
    private ShareLink tryExternal(Long imageId, String targetUrl) {
        String endpoint = properties.getShare().getEndpoint();
        try {
            String body = objectMapper.writeValueAsString(Map.of("url", targetUrl));
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint))
                    .timeout(Duration.ofMillis(properties.getShare().getReadTimeoutMs()))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() / 100 != 2) {
                log.warn("短链服务返回非 2xx: status={} body={}", response.statusCode(), abbreviate(response.body()));
                return null;
            }
            JsonNode node = objectMapper.readTree(response.body());
            String code = firstText(node, "code", "shortCode", "slug", "id");
            // 注意字段顺序：外部服务通常同时返回 url（**目标**地址）和 shortUrl（短链本身），
            // 必须优先取 shortUrl，否则会把原始长链接当成"短链"返回给前端，功能看起来正常但其实没缩短。
            String url = firstText(node, "shortUrl", "short_url", "link", "url");
            if (url == null || url.isBlank()) {
                // 有的服务只回 code 不回 url，这种情况我们自己拼，但仍然算外部成功。
                if (code == null || code.isBlank()) {
                    log.warn("短链服务响应缺少 code/url 字段: {}", abbreviate(response.body()));
                    return null;
                }
                url = properties.getShare().getPublicBaseUrl() + "/s/" + code;
            }
            if (code == null || code.isBlank()) {
                // 只有 url 没有 code：从 URL 尾部取一段作为本地可解析的 code。
                code = tailSegment(url);
            }
            return new ShareLink(imageId, code, url, targetUrl, ShareLink.Provider.EXTERNAL);
        } catch (InterruptedException e) {
            // 中断要恢复标志位，否则线程池里的中断信号会被吞掉。
            Thread.currentThread().interrupt();
            log.warn("调用短链服务被中断，走本地降级", e);
            return null;
        } catch (IOException | RuntimeException e) {
            // 连接被拒 / 超时 / JSON 解析失败 / 任何 RuntimeException 全落这里。
            // 这里**必须**只记 warn 不抛：这是设计上的正常分支，不是错误。
            log.warn("短链服务不可用({})，走本地降级: {}", endpoint, e.toString());
            return null;
        }
    }

    /** 依序取第一个存在且非空的文本字段。 */
    private String firstText(JsonNode node, String... fields) {
        for (String field : fields) {
            JsonNode value = node.get(field);
            if (value != null && !value.isNull()) {
                String text = value.asText();
                if (text != null && !text.isBlank()) {
                    return text;
                }
            }
        }
        return null;
    }

    private String tailSegment(String url) {
        String cleaned = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
        int slash = cleaned.lastIndexOf('/');
        String tail = slash >= 0 ? cleaned.substring(slash + 1) : cleaned;
        return tail.isBlank() ? hashService.randomCode(8) : tail;
    }

    /** 短码必须全局唯一（有唯一索引），撞了就换一个。碰撞概率极低，循环 5 次足够。 */
    private String uniqueCode() {
        for (int i = 0; i < 5; i++) {
            String code = hashService.randomCode(8);
            if (!shareLinkRepository.existsByCode(code)) {
                return code;
            }
        }
        // 兜底：更长 + 带时间戳，几乎不可能再撞。
        return hashService.randomCode(12);
    }

    /** 解析短码（公开访问 /s/{code}）。 */
    @Transactional(readOnly = true)
    public ShareLink resolve(String code) {
        return shareLinkRepository.findByCode(code)
                .orElseThrow(() -> new NotFoundException("短链不存在或已失效"));
    }

    /**
     * 解析短码该跳到哪 —— {@code /s/{code}} 用它拼 Location 头。
     *
     * <p>为什么不直接 {@code link.getTargetUrl()}：加 target_url 这一列之前落库的老数据里，
     * url 存的可能是 /s/{code} 自己（那次自环 bug 的产物）。deserialize 时那列是 null，
     * getTargetUrl() 会退回 url，于是老链接照样原地打转。这里对老数据现算一遍能力 URL，
     * 让已经分享出去的链接**重新可用**，而不是让用户重新点一次分享。</p>
     */
    @Transactional(readOnly = true)
    public String resolveTargetUrl(String code) {
        ShareLink link = resolve(code);
        if (link.hasExplicitTarget()) {
            return link.getTargetUrl();
        }
        Image image = imageRepository.findById(link.getImageId())
                .orElseThrow(() -> new NotFoundException("短链对应的图片已被删除"));
        return capabilityUrl(image);
    }

    /** 图片的能力 URL（匿名可读）—— 分享跳转目标与分享面板展示都统一走这里。 */
    private String capabilityUrl(Image image) {
        return properties.getShare().getPublicBaseUrl()
                + "/files/" + image.getStoragePath() + "_original.jpg?size=original";
    }

    private ShareResponse toResponse(ShareLink link) {
        return new ShareResponse(link.getCode(), link.getUrl(), link.isDegraded(),
                link.getProvider(), link.getCreatedAt());
    }

    /** 日志里截断响应体，避免一个巨大的错误页把日志刷爆。 */
    private String abbreviate(String body) {
        if (body == null) {
            return "";
        }
        return body.length() > 200 ? body.substring(0, 200) + "..." : body;
    }
}