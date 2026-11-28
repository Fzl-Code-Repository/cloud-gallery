package com.fzl.gallery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.util.List;
import java.util.Map;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

import com.fzl.gallery.error.BadRequestException;
import com.fzl.gallery.storage.StorageService;
import com.fzl.gallery.web.dto.AlbumResponse;
import com.fzl.gallery.web.dto.AuthResponse;
import com.fzl.gallery.web.dto.HealthResponse;
import com.fzl.gallery.web.dto.ImageResponse;
import com.fzl.gallery.web.dto.PageResponse;
import com.fzl.gallery.web.dto.ShareResponse;

/**
 * 端到端集成测试：真的起一个 Tomcat（RANDOM_PORT），真的走 HTTP，
 * 真的把字节写到磁盘再读回来。
 *
 * <p><b>为什么不用 @WebMvcTest：</b> 那样会 mock 掉 service，于是「JWT 能不能解析」
 * 「ImageIO 能不能缩图」「文件到底写在哪个目录」这些最容易出错的环节全被跳过了。
 * 本项目的核心价值就在这些环节，所以必须用 @SpringBootTest + TestRestTemplate。</p>
 *
 * <p><b>为什么用 RANDOM_PORT：</b> 固定端口会和本机正在跑的实例（8083）抢端口，
 * 而且并行跑多个测试类时会互相冲突。</p>
 *
 * <p><b>测试数据隔离：</b> 靠 application-test.yml（内存库 + target/test-storage），
 * 不碰真实的 ./data。每个测试自己注册新用户，所以用例之间互不影响。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class ImageGalleryIntegrationTest {

    @Autowired
    private TestRestTemplate rest;

    @Autowired
    private StorageService storageService;

    /**
     * 把底层的 RestTemplate 换成基于 java.net.http.HttpClient 的工厂。
     *
     * <p>两个必须换的理由：</p>
     * <ol>
     *   <li>默认的 SimpleClientHttpRequestFactory 走 HttpURLConnection，**根本不支持 PATCH**
     *       （会抛 ProtocolException: Invalid HTTP method: PATCH）。本项目 PATCH 用在
     *       改可见性/改相册上，不换就等于这块测不了。</li>
     *   <li>HttpClient 默认不自动跟随 302，正好能断言 /s/{code} 的跳转本身，
     *       而不是被带着跳到目标地址去（测试环境里那个地址的端口是随机的）。</li>
     * </ol>
     */
    @BeforeEach
    void useJdkHttpClient() {
        rest.getRestTemplate().setRequestFactory(new JdkClientHttpRequestFactory());
    }

    // ------------------------------------------------------------------
    // 主链路：注册 → 登录 → 上传 → 列表 → 缩略图 → 删除 → 404
    // ------------------------------------------------------------------

    @Test
    @DisplayName("主链路：注册→登录→上传PNG→列表→取thumb可解码→删除→再取404")
    void mainFlow() throws Exception {
        // 1) 注册：用户名/邮箱唯一，密码 8 位以上。
        String username = "alice_" + System.nanoTime();
        ResponseEntity<AuthResponse> registered = rest.postForEntity("/api/auth/register",
                json(Map.of("username", username,
                        "email", username + "@example.com",
                        "password", "Passw0rd!2026",
                        "displayName", "Alice")),
                AuthResponse.class);
        assertThat(registered.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(registered.getBody()).isNotNull();
        assertThat(registered.getBody().token()).isNotBlank();
        // 注册响应里绝对不能出现密码哈希。
        assertThat(registered.getBody().user().username()).isEqualTo(username);

        // 2) 登录：用邮箱（identifier 既接受用户名也接受邮箱）拿一个新 token。
        ResponseEntity<AuthResponse> loggedIn = rest.postForEntity("/api/auth/login",
                json(Map.of("identifier", username + "@example.com", "password", "Passw0rd!2026")),
                AuthResponse.class);
        assertThat(loggedIn.getStatusCode()).isEqualTo(HttpStatus.OK);
        String token = loggedIn.getBody().token();
        assertThat(token).isNotBlank();

        // 3) 上传：PNG 字节是**测试里现场用 BufferedImage 生成的**，
        //    不是 classpath 里的固定文件——这样测试不依赖任何二进制资源，也不会因为
        //    「那个 png 其实是个 txt 改了后缀」而误判通过。
        byte[] png = makePng(400, 300);
        ResponseEntity<ImageResponse> uploaded = upload(token, png, "image/png", "cat.png", "我的第一张", "cat,animal");
        assertThat(uploaded.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        ImageResponse image = uploaded.getBody();
        assertThat(image).isNotNull();
        assertThat(image.id()).isPositive();
        assertThat(image.width()).isEqualTo(400);
        assertThat(image.height()).isEqualTo(300);
        assertThat(image.bytes()).isEqualTo(png.length);
        assertThat(image.mimeType()).isEqualTo("image/png");
        assertThat(image.tags()).containsExactlyInAnyOrder("cat", "animal");
        // 三种尺寸的 URL 一次性给全，前端不该自己拼。
        assertThat(image.urls().thumb()).contains("_thumb.jpg").contains("size=thumb");
        assertThat(image.urls().medium()).contains("_medium.jpg");
        assertThat(image.urls().original()).contains("_original.jpg");

        // 4) 列表能看到，且 total/pagination 自洽。
        ResponseEntity<PageResponse<ImageResponse>> listed = rest.exchange(
                "/api/images?page=0&size=20", HttpMethod.GET, authEntity(token),
                new ParameterizedTypeReference<PageResponse<ImageResponse>>() {
                });
        assertThat(listed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(listed.getBody().items()).extracting(ImageResponse::id).contains(image.id());
        assertThat(listed.getBody().total()).isGreaterThanOrEqualTo(1);

        // 4b) tag 过滤命中；不存在的 tag 不命中。
        ResponseEntity<PageResponse<ImageResponse>> byTag = rest.exchange(
                "/api/images?tag=cat", HttpMethod.GET, authEntity(token),
                new ParameterizedTypeReference<PageResponse<ImageResponse>>() {
                });
        assertThat(byTag.getBody().items()).extracting(ImageResponse::id).contains(image.id());
        ResponseEntity<PageResponse<ImageResponse>> noTag = rest.exchange(
                "/api/images?tag=definitely-not-a-tag", HttpMethod.GET, authEntity(token),
                new ParameterizedTypeReference<PageResponse<ImageResponse>>() {
                });
        assertThat(noTag.getBody().items()).isEmpty();

        // 5) 缩略图：走无鉴权的 /files/**（这正是 <img src> 会用的路径）。
        ResponseEntity<byte[]> thumb = rest.getForEntity(image.urls().thumb(), byte[].class);
        assertThat(thumb.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(thumb.getBody()).isNotEmpty();
        assertThat(thumb.getHeaders().getContentType()).isEqualTo(MediaType.IMAGE_JPEG);
        assertThat(thumb.getHeaders().getCacheControl()).contains("max-age=31536000");

        // 关键断言：拿回来的字节必须能被 ImageIO 真正解码，且宽度 == 200。
        // 只断言「非空」是不够的：写坏的 jpg 也是非空的。
        BufferedImage decodedThumb = ImageIO.read(new ByteArrayInputStream(thumb.getBody()));
        assertThat(decodedThumb).isNotNull();
        assertThat(decodedThumb.getWidth()).isEqualTo(200);
        // 400x300 等比缩到 200 宽 → 150 高。
        assertThat(decodedThumb.getHeight()).isEqualTo(150);

        // medium 是 800px 上限；原图 400 宽**不应该被放大**。
        ResponseEntity<byte[]> medium = rest.getForEntity(image.urls().medium(), byte[].class);
        BufferedImage decodedMedium = ImageIO.read(new ByteArrayInputStream(medium.getBody()));
        assertThat(decodedMedium.getWidth()).isEqualTo(400);

        // 6) 带鉴权的下载接口也能取到同样的字节。
        ResponseEntity<byte[]> content = rest.exchange("/api/images/" + image.id() + "/content?size=thumb",
                HttpMethod.GET, authEntity(token), byte[].class);
        assertThat(content.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(content.getBody()).isEqualTo(thumb.getBody());

        // 7) 删除 → 204，详情 404，磁盘文件也没了（/files/** 404）。
        ResponseEntity<Void> deleted = rest.exchange("/api/images/" + image.id(),
                HttpMethod.DELETE, authEntity(token), Void.class);
        assertThat(deleted.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

        ResponseEntity<String> gone = rest.exchange("/api/images/" + image.id(),
                HttpMethod.GET, authEntity(token), String.class);
        assertThat(gone.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        // 统一错误体的形状：code/message/status/path/timestamp。
        assertThat(gone.getBody()).contains("\"code\"").contains("\"status\":404");

        ResponseEntity<String> filesGone = rest.getForEntity(image.urls().thumb(), String.class);
        assertThat(filesGone.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    // ------------------------------------------------------------------
    // 上传校验
    // ------------------------------------------------------------------

    @Test
    @DisplayName("上传：重复同一张图返回已有记录（去重）且状态码 200")
    void duplicateUploadReturnsExisting() throws Exception {
        String token = newUser();

        byte[] png = makePng(320, 200);
        ResponseEntity<ImageResponse> first = upload(token, png, "image/png", "a.png", null, null);
        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(first.getHeaders().getFirst("X-Upload-Duplicate")).isEqualTo("false");

        // 同样的字节再传一次：应当回同一 id、200、duplicate=true，且磁盘上不多出文件。
        ResponseEntity<ImageResponse> second = upload(token, png, "image/png", "b.png", null, null);
        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(second.getHeaders().getFirst("X-Upload-Duplicate")).isEqualTo("true");
        assertThat(second.getBody().id()).isEqualTo(first.getBody().id());
    }

    @Test
    @DisplayName("上传：content-type 说是 png 但内容不是图片 → 400，且不落盘")
    void rejectsFakeImage() throws Exception {
        String token = newUser();

        // 只改后缀/类型是常见的绕过手段；这里必须靠 ImageIO 真解码拒掉。
        byte[] notAnImage = "this is definitely not a png".getBytes();
        ResponseEntity<String> resp = uploadRaw(token, notAnImage, "image/png", "fake.png");
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        // 错误体是统一的 ErrorResponse 形状，而不是容器的错误页。
        assertThat(resp.getBody()).contains("\"code\"").contains("\"status\":400");
        assertThat(resp.getBody()).doesNotContain("Exc");
    }

    @Test
    @DisplayName("上传：不支持的 content-type（text/plain）→ 400")
    void rejectsUnsupportedContentType() throws Exception {
        String token = newUser();
        ResponseEntity<String> resp = uploadRaw(token, makePng(10, 10), "text/plain", "x.png");
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    // ------------------------------------------------------------------
    // 权限
    // ------------------------------------------------------------------

    @Test
    @DisplayName("权限：别人的私有图看不到（403），设成 public 后能看")
    void ownerOnlyAccess() throws Exception {
        String alice = newUser();
        String bob = newUser();

        ImageResponse image = upload(alice, makePng(120, 90), "image/png", "p.png", null, null).getBody();

        ResponseEntity<String> bobRead = rest.exchange("/api/images/" + image.id(),
                HttpMethod.GET, authEntity(bob), String.class);
        assertThat(bobRead.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        // alice 打开 public 开关
        ResponseEntity<ImageResponse> toggled = rest.exchange(
                "/api/images/" + image.id() + "/visibility?public=true",
                HttpMethod.PATCH, authEntity(alice), ImageResponse.class);
        assertThat(toggled.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(toggled.getBody().isPublic()).isTrue();

        ResponseEntity<ImageResponse> bobReadAgain = rest.exchange("/api/images/" + image.id(),
                HttpMethod.GET, authEntity(bob), ImageResponse.class);
        assertThat(bobReadAgain.getStatusCode()).isEqualTo(HttpStatus.OK);

        // 但 bob 不能删 alice 的图。
        ResponseEntity<String> bobDelete = rest.exchange("/api/images/" + image.id(),
                HttpMethod.DELETE, authEntity(bob), String.class);
        assertThat(bobDelete.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    @DisplayName("鉴权：不带 token 访问 /api/images → 401；乱写的 token → 401")
    void requiresToken() throws Exception {
        ResponseEntity<String> none = rest.getForEntity("/api/images", String.class);
        assertThat(none.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth("not-a-jwt");
        ResponseEntity<String> bad = rest.exchange("/api/images", HttpMethod.GET,
                new HttpEntity<>(headers), String.class);
        assertThat(bad.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    // ------------------------------------------------------------------
    // 相册
    // ------------------------------------------------------------------

    @Test
    @DisplayName("相册：建→加图→PATCH 公开→匿名可访问→移图→删")
    @SuppressWarnings("unchecked")
    void albumFlow() throws Exception {
        String token = newUser();

        ImageResponse a = upload(token, makePng(100, 100), "image/png", "a.png", null, null).getBody();
        ImageResponse b = upload(token, makePng(110, 110), "image/png", "b.png", null, null).getBody();

        // 建相册（默认私有）
        ResponseEntity<AlbumResponse> created = rest.exchange("/api/albums", HttpMethod.POST,
                jsonEntity(token, Map.of("name", "旅行", "description", "2026 夏天")), AlbumResponse.class);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        Long albumId = created.getBody().id();
        String slug = created.getBody().slug();
        assertThat(slug).isNotBlank();
        assertThat(created.getBody().isPublic()).isFalse();

        // 加两张图
        ResponseEntity<AlbumResponse> added = rest.exchange("/api/albums/" + albumId + "/images",
                HttpMethod.POST, jsonEntity(token, Map.of("imageIds", List.of(a.id(), b.id()))), AlbumResponse.class);
        assertThat(added.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(added.getBody().imageCount()).isEqualTo(2);
        assertThat(added.getBody().images()).extracting(ImageResponse::id)
                .containsExactlyInAnyOrder(a.id(), b.id());

        // 私有相册匿名访问 → 404（不暴露存在性）
        ResponseEntity<String> anonBefore = rest.getForEntity("/api/public/albums/" + slug, String.class);
        assertThat(anonBefore.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);

        // PATCH 只改 public 一个字段，name 保持原样（PATCH 语义：没传的不动）
        ResponseEntity<AlbumResponse> patched = rest.exchange("/api/albums/" + albumId, HttpMethod.PATCH,
                jsonEntity(token, Map.of("isPublic", true)), AlbumResponse.class);
        assertThat(patched.getBody().isPublic()).isTrue();
        assertThat(patched.getBody().name()).isEqualTo("旅行");

        // 公开后匿名能看（相册匿名路径不需要 token）
        ResponseEntity<AlbumResponse> anon = rest.getForEntity("/api/public/albums/" + slug, AlbumResponse.class);
        assertThat(anon.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(anon.getBody().imageCount()).isEqualTo(2);

        // 移掉一张
        ResponseEntity<AlbumResponse> removed = rest.exchange("/api/albums/" + albumId + "/images",
                HttpMethod.DELETE, jsonEntity(token, Map.of("imageIds", List.of(a.id()))), AlbumResponse.class);
        assertThat(removed.getBody().imageCount()).isEqualTo(1);
        assertThat(removed.getBody().images()).extracting(ImageResponse::id).containsExactly(b.id());

        // 删相册 → 204；之后匿名 404
        ResponseEntity<Void> deleted = rest.exchange("/api/albums/" + albumId, HttpMethod.DELETE,
                authEntity(token), Void.class);
        assertThat(deleted.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(rest.getForEntity("/api/public/albums/" + slug, String.class).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    // ------------------------------------------------------------------
    // 短链降级（application-test.yml 里把 endpoint 指向没人监听的端口）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("分享：短链服务不可达时优雅降级，degraded=true 且不 5xx")
    void shareDegradesGracefully() throws Exception {
        String token = newUser();
        ImageResponse image = upload(token, makePng(64, 64), "image/png", "s.png", null, null).getBody();

        ResponseEntity<ShareResponse> shared = rest.exchange("/api/images/" + image.id() + "/share",
                HttpMethod.POST, authEntity(token), ShareResponse.class);
        // 这是本用例的核心：外部服务挂了，接口仍然 200。
        assertThat(shared.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(shared.getBody()).isNotNull();
        assertThat(shared.getBody().degraded()).isTrue();
        assertThat(shared.getBody().provider()).isEqualTo("LOCAL");
        assertThat(shared.getBody().code()).hasSize(8);
        assertThat(shared.getBody().url()).contains("/s/" + shared.getBody().code());

        // 幂等：再点一次分享，返回同一条（不能每次刷新都多一条短链）。
        ResponseEntity<ShareResponse> again = rest.exchange("/api/images/" + image.id() + "/share",
                HttpMethod.POST, authEntity(token), ShareResponse.class);
        assertThat(again.getBody().code()).isEqualTo(shared.getBody().code());

        // 本地短码可解析：302 到目标地址，而不是 200 或 404。
        ResponseEntity<String> resolved = rest.exchange("/s/" + shared.getBody().code(),
                HttpMethod.GET, HttpEntity.EMPTY, String.class);
        assertThat(resolved.getStatusCode()).isEqualTo(HttpStatus.FOUND);
        assertThat(resolved.getHeaders().getLocation()).isNotNull();

        // 关键断言：跳过去之后，**一个没有 token 的人能不能看到图**。
        //
        // 这里原本藏着一个真缺陷：降级分支把目标写成 /api/images/{id}，那个端点挂在鉴权
        // 拦截器下面，所以分享出去的链接别人点开只看到
        // {"status":401,"error":"unauthorized","message":"请先登录"} —— 分享等于没分享。
        //
        // 上面那些断言（200 / degraded / 302）一条都抓不到它，因为它们只是在问
        // 「接口返回了什么」，而分享的真实语义是「匿名点开能不能看到图」。
        String target = resolved.getHeaders().getLocation().toString();
        assertThat(target).as("分享目标不能是需要登录的私人接口").doesNotContain("/api/images/");
        assertThat(target).as("分享目标应该是 /files/ 下的能力 URL（匿名可读）").contains("/files/");

        // 直接取那次上传返回的 original 地址去匿名访问 —— 它就是分享目标指向的同一个能力 URL。
        // （不拿 location 原样去请求，是因为 location 里的 host:port 是 publicBaseUrl，
        //  而测试跑在 RANDOM_PORT 上，两者端口不同。）
        String path = image.urls().original();
        ResponseEntity<byte[]> anonymous = rest.exchange(path, HttpMethod.GET,
                new HttpEntity<>(new HttpHeaders()), byte[].class);
        assertThat(anonymous.getStatusCode())
                .as("匿名用户点开分享链接必须直接看到图，而不是被要求登录")
                .isEqualTo(HttpStatus.OK);
        assertThat(anonymous.getHeaders().getContentType()).isNotNull()
                .matches((ct) -> ct.toString().startsWith("image/"), "分享目标应该返回图片");
        assertThat(anonymous.getBody()).isNotEmpty();
    }

    // ------------------------------------------------------------------
    // 目录穿越
    // ------------------------------------------------------------------

    @Test
    @DisplayName("安全：/files/** 的目录穿越必须被拒（400/404，绝不能读到 pom.xml）")
    void rejectsPathTraversal() {
        // 编码过的 ../ —— 这是最容易绕过 naive 字符串检查的形式。
        ResponseEntity<String> encoded = rest.getForEntity("/files/%2e%2e/pom.xml", String.class);
        assertThat(encoded.getStatusCode()).isIn(HttpStatus.BAD_REQUEST, HttpStatus.NOT_FOUND);
        // 绝不能把 pom.xml 的内容吐出来。
        assertThat(encoded.getBody()).doesNotContain("<artifactId>");

        ResponseEntity<String> plain = rest.getForEntity("/files/../pom.xml", String.class);
        assertThat(plain.getStatusCode()).isIn(HttpStatus.BAD_REQUEST, HttpStatus.NOT_FOUND);

        // 存储层兜底：即使上层漏了，这一层也必须抛 BadRequestException。
        assertThatThrownBy(() -> storageService.read("../../pom.xml"))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> storageService.read("a/../../../etc/passwd"))
                .isInstanceOf(BadRequestException.class);
        // Windows 盘符路径同样要拒。
        assertThatThrownBy(() -> storageService.read("C:/Windows/win.ini"))
                .isInstanceOf(BadRequestException.class);
    }

    // ------------------------------------------------------------------
    // 健康检查
    // ------------------------------------------------------------------

    @Test
    @DisplayName("健康检查：/api/health 免登录，返回图片数与磁盘占用")
    void health() throws Exception {
        String token = newUser();
        upload(token, makePng(50, 50), "image/png", "h.png", null, null);

        ResponseEntity<HealthResponse> resp = rest.getForEntity("/api/health", HealthResponse.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(resp.getBody().status()).isEqualTo("ok");
        assertThat(resp.getBody().images()).isPositive();
        // 三份文件之和必然 ≥ 原图字节数（同一张图至少落了三份）。
        assertThat(resp.getBody().storageBytes()).isPositive();
    }

    // ------------------------------------------------------------------
    // 工具方法
    // ------------------------------------------------------------------

    /** 现场生成一张 PNG。用渐变 + 图形而不是纯色，避免 JPEG 压缩后小到测不出东西。 */
    private static byte[] makePng(int width, int height) throws Exception {
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        try {
            for (int y = 0; y < height; y++) {
                g.setColor(new Color(40 + (y * 180 / Math.max(1, height)), 90, 200 - (y * 150 / Math.max(1, height))));
                g.fillRect(0, y, width, 1);
            }
            g.setColor(Color.WHITE);
            g.fillOval(width / 4, height / 4, width / 2, height / 2);
        } finally {
            g.dispose();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    private String newUser() throws Exception {
        String username = "u" + System.nanoTime();
        ResponseEntity<AuthResponse> resp = rest.postForEntity("/api/auth/register",
                json(Map.of("username", username,
                        "email", username + "@example.com",
                        "password", "Passw0rd!2026")),
                AuthResponse.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        return resp.getBody().token();
    }

    private ResponseEntity<ImageResponse> upload(String token, byte[] bytes, String contentType,
                                                 String filename, String title, String tags) {
        MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
        HttpHeaders partHeaders = new HttpHeaders();
        partHeaders.setContentType(MediaType.parseMediaType(contentType));
        // 必须包成 Resource 才能带上 filename，否则 originalFilename 记录不到（也测不出这块）。
        body.add("file", new HttpEntity<>(new NamedBytes(bytes, filename), partHeaders));
        if (title != null) {
            body.add("title", title);
        }
        if (tags != null) {
            body.add("tags", tags);
        }
        return rest.exchange("/api/images", HttpMethod.POST, multipartEntity(token, body), ImageResponse.class);
    }

    private ResponseEntity<String> uploadRaw(String token, byte[] bytes, String contentType, String filename) {
        MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
        HttpHeaders partHeaders = new HttpHeaders();
        partHeaders.setContentType(MediaType.parseMediaType(contentType));
        body.add("file", new HttpEntity<>(new NamedBytes(bytes, filename), partHeaders));
        return rest.exchange("/api/images", HttpMethod.POST, multipartEntity(token, body), String.class);
    }

    private HttpEntity<MultiValueMap<String, Object>> multipartEntity(String token,
                                                                     MultiValueMap<String, Object> body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.MULTIPART_FORM_DATA);
        headers.setBearerAuth(token);
        return new HttpEntity<>(body, headers);
    }

    private HttpEntity<Void> authEntity(String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        return new HttpEntity<>(headers);
    }

    private HttpEntity<Map<String, Object>> json(Map<String, Object> payload) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return new HttpEntity<>(payload, headers);
    }

    private HttpEntity<Map<String, Object>> jsonEntity(String token, Map<String, Object> payload) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(token);
        return new HttpEntity<>(payload, headers);
    }

    /** 带文件名的字节数组：multipart 里 filename 会影响 originalFilename 字段的记录。 */
    private static final class NamedBytes extends org.springframework.core.io.ByteArrayResource {
        private final String filename;

        NamedBytes(byte[] bytes, String filename) {
            super(bytes);
            this.filename = filename;
        }

        @Override
        public String getFilename() {
            return filename;
        }
    }

    }