package com.fzl.gallery;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.util.LinkedHashMap;
import java.util.Map;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fzl.gallery.web.dto.AuthResponse;
import com.fzl.gallery.web.dto.ImageResponse;
import com.fzl.gallery.web.dto.ShareResponse;
import com.sun.net.httpserver.HttpServer;

/**
 * 专测「外部短链服务可用」这条分支。
 *
 * <p>为什么单独一个测试类：{@code ImageGalleryIntegrationTest} 的 application-test.yml 把
 * endpoint 指向一个没人监听的端口，专门验证降级；而外部分支需要真的起一个 HTTP 服务。
 * 两种场景的 Spring 上下文配置不同（一个指向死端口、一个指向活服务），分两个类比在一个类里
 * 反复刷新上下文更干净。</p>
 *
 * <p>核心回归点：外部服务同时返回 {@code url}（**目标**地址）和 {@code shortUrl}（短链本身），
 * 我们必须取 {@code shortUrl}。历史 bug 就是取了 {@code url}，导致"分享成功"但返回的其实是原图地址。
 * 这个类用桩服务把两个字段都摆出来，就为了钉住这个顺序。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class ShareExternalIntegrationTest {

    private static final int FAKE_PORT = 59391;
    private static final String FAKE_SHORT_CODE = "EXT12345";
    private static final String FAKE_SHORT_URL = "http://short.local/" + FAKE_SHORT_CODE;
    /** 桩服务返回里故意放一个「看起来更像 url」的目标地址，用来检测取值顺序。 */
    private static final String DECOY_TARGET_URL = "http://127.0.0.1:8083/api/images/999";

    private static HttpServer stub;

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private ObjectMapper objectMapper;

    /**
     * 在上下文创建之前把桩服务拉起来。
     *
     * <p>用 static 块 + {@link DynamicPropertySource}：{@code @SpringBootTest(properties=...)} 是
     * 编译期常量，没法写运行时才定的端口；DynamicPropertySource 是 Spring 提供的正路。</p>
     */
    @BeforeAll
    static void startStub() throws IOException {
        stub = HttpServer.create(new InetSocketAddress("127.0.0.1", FAKE_PORT), 0);
        stub.createContext("/api/links", exchange -> {
            // 读完请求体（不读会让客户端在某些实现上卡住）。
            exchange.getRequestBody().readAllBytes();
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("code", FAKE_SHORT_CODE);
            payload.put("url", DECOY_TARGET_URL);   // 目标地址：绝对不能选它
            payload.put("shortUrl", FAKE_SHORT_URL); // 真正的短链
            byte[] body = new ObjectMapper().writeValueAsBytes(payload);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        stub.start();
    }

    @AfterAll
    static void stopStub() {
        if (stub != null) {
            stub.stop(0);
        }
    }

    @DynamicPropertySource
    static void shareEndpoint(DynamicPropertyRegistry registry) {
        registry.add("gallery.share.endpoint",
                () -> "http://127.0.0.1:" + FAKE_PORT + "/api/links");
    }

    @Test
    @DisplayName("分享：外部服务可用时取 shortUrl（而不是同名字段里的目标 url）")
    void usesExternalShortUrlNotTargetUrl() throws Exception {
        rest.getRestTemplate().setRequestFactory(new JdkClientHttpRequestFactory());

        String token = newUser();
        Long imageId = upload(token);

        ResponseEntity<ShareResponse> resp = rest.exchange("/api/images/" + imageId + "/share",
                HttpMethod.POST, authEntity(token), ShareResponse.class);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        ShareResponse body = resp.getBody();
        assertThat(body).isNotNull();
        // 外部服务活着 → 不是降级，且标记为 EXTERNAL。
        assertThat(body.degraded()).isFalse();
        assertThat(body.provider()).isEqualTo("EXTERNAL");
        assertThat(body.code()).isEqualTo(FAKE_SHORT_CODE);
        // 回归断言：必须是短链，绝不能是桩服务里那个诱饵目标地址。
        assertThat(body.url())
                .isEqualTo(FAKE_SHORT_URL)
                .isNotEqualTo(DECOY_TARGET_URL)
                .doesNotContain("/api/images/");

        // 幂等：外部短链已经存过一次，再点不应重复调外部服务、也不应换 code。
        ResponseEntity<ShareResponse> again = rest.exchange("/api/images/" + imageId + "/share",
                HttpMethod.POST, authEntity(token), ShareResponse.class);
        assertThat(again.getBody()).isNotNull();
        assertThat(again.getBody().code()).isEqualTo(FAKE_SHORT_CODE);
    }

    // ------------------------------------------------------------------
    // 工具方法（本类自用，不共享：两个测试类的上下文配置不同，共享工具类反而增加耦合）
    // ------------------------------------------------------------------

    private String newUser() throws Exception {
        String username = "sx" + System.nanoTime();
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        Map<String, Object> payload = Map.of(
                "username", username,
                "email", username + "@example.com",
                "password", "Passw0rd!2026");
        ResponseEntity<AuthResponse> resp = rest.postForEntity("/api/auth/register",
                new HttpEntity<>(payload, headers), AuthResponse.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        return resp.getBody().token();
    }

    private Long upload(String token) throws Exception {
        MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
        HttpHeaders partHeaders = new HttpHeaders();
        partHeaders.setContentType(MediaType.IMAGE_PNG);
        body.add("file", new HttpEntity<>(new PngResource(makePng()), partHeaders));

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.MULTIPART_FORM_DATA);
        headers.setBearerAuth(token);

        ResponseEntity<ImageResponse> resp = rest.exchange("/api/images", HttpMethod.POST,
                new HttpEntity<>(body, headers), ImageResponse.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return resp.getBody().id();
    }

    private HttpEntity<Void> authEntity(String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        return new HttpEntity<>(headers);
    }

    /** 现场画一张小 PNG（渐变 + 圆），保证不是纯色、能被 ImageIO 真解码。 */
    private static byte[] makePng() throws Exception {
        int w = 96;
        int h = 72;
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        try {
            for (int y = 0; y < h; y++) {
                g.setColor(new Color(30 + y * 2, 80, 210 - y * 2));
                g.fillRect(0, y, w, 1);
            }
            g.setColor(Color.WHITE);
            g.fillOval(w / 4, h / 4, w / 3, h / 3);
        } finally {
            g.dispose();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    /** 带上 filename 的 Resource —— 不带的话服务端 originalFilename 为 null。 */
    private static final class PngResource extends ByteArrayResource {
        private PngResource(byte[] bytes) {
            super(bytes);
        }

        @Override
        public String getFilename() {
            return "share-sample.png";
        }
    }
}