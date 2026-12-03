# 云图库服务（cloud-gallery）

一个自托管的图片托管/相册服务：注册登录、上传图片（自动三种尺寸缩略图）、按标签检索、
相册组织、公开分享、分享短链。**单个 jar + 一个 H2 文件 + 一个目录** 就能跑起来，不依赖
MySQL / Redis / MinIO。

自带一个零构建前端：打开 `http://127.0.0.1:8083/` 就能用，不用单独起前端服务、不用 npm。

- Spring Boot 3.3.5 / Java 17 / 包名 `com.fzl.gallery` / 端口 **8083**
- 数据库：H2 文件模式（`./data/gallery.mv.db`）
- 文件：本地磁盘 `./data/storage/<yyyymm>/<uuid>_{thumb,medium,original}.jpg`
- 鉴权：JWT（HS384，jjwt 0.12.6）+ BCrypt 密码哈希
- 前端：`src/main/resources/static/`（`index.html` + `style.css` + `app.js`，原生 ES2020 + hash 路由，零依赖）

---

## 一、架构（文字版）

```
                        HTTP :8083
                            │
        ┌───────────────────┴────────────────────┐
        │           web/  （只做协议转换）          │
        │  AuthController   ImageController       │
        │  AlbumController  PublicAlbumController │
        │  FileController   MiscController        │
        │  ApiExceptionHandler (@RestControllerAdvice) │
        └───────────────────┬────────────────────┘
                            │  只在 service 层做校验/事务
        ┌───────────────────┴────────────────────┐
        │              service/                   │
        │  UserService     ImageService (核心)     │
        │  AlbumService    ShareService (含降级)   │
        │  ImageProcessingService (javax.imageio) │
        │  HashService (sha256 / 短码 / slug)      │
        └──────┬──────────────────────┬───────────┘
               │                      │
      ┌────────┴─────────┐   ┌────────┴──────────────┐
      │      repo/        │   │      storage/         │
      │ Spring Data JPA   │   │  StorageService(接口)  │
      │ 5 个 Repository   │   │  └ LocalDiskStorage    │
      └────────┬─────────┘   │    (以后加 S3Storage)   │
               │             └────────┬──────────────┘
      ┌────────┴─────────┐            │
      │     domain/       │      ./data/storage/
      │ User Image Album  │      三份 jpg/图
      │ AlbumImage Share  │
      └────────┬─────────┘
               │
          ./data/gallery.mv.db (H2)

  横切：security/  JwtService · AuthInterceptor · AuthPrincipalResolver
        error/     7 个异常类 → 统一 ErrorResponse
        config/    GalleryProperties · WebConfig
```

分层规矩（为什么这样切）：

| 层 | 只做 | 不做 |
|---|---|---|
| `web/` | 解析参数、拼状态码/响应头、抛业务异常 | 不写业务判断、不碰 Repository |
| `service/` | 校验、事务边界、编排（解码→缩放→落盘→入库） | 不碰 `HttpServletRequest` |
| `repo/` | 查询 | 不含业务规则 |
| `storage/` | 字节进/字节出 | 不认识 `Image` 实体 |

`web/dto/` 与 `domain/` 分开：实体里有 `passwordHash`、`storagePath`、`checksum` 这些东西，
一旦直接序列化出去就是信息泄漏 + 客户端耦合。DTO 是唯一出口。

---

## 二、API

鉴权：除标注「公开」的，全部需要 `Authorization: Bearer <token>`。

### 用户

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/api/auth/register` | 公开。username(3-50, `[A-Za-z0-9_.-]`)、email、password(8-72)、displayName 可选 |
| POST | `/api/auth/login` | 公开。`identifier` 传用户名**或**邮箱 |

### 图片

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/api/images` | multipart：`file` 必填，`title`/`tags` 可选。新建 **201**，命中 sha256 去重 **200** + `X-Upload-Duplicate: true` |
| GET | `/api/images?page=0&size=20&tag=xxx` | 只返回当前用户的图 |
| GET | `/api/images/{id}` | owner 或 `public` 才能看，否则 403 / 404 |
| GET | `/api/images/{id}/content?size=thumb\|medium\|original` | 带鉴权下载字节 |
| PATCH | `/api/images/{id}?public=true` | 改可见性 |
| DELETE | `/api/images/{id}` | **204**，同时删磁盘上三份文件 |
| POST | `/api/images/{id}/share` | 创建/复用分享短链，见「降级」 |

### 相册

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/api/albums` | 201，自动生成 12 位 slug |
| GET | `/api/albums` | 我的相册 |
| GET | `/api/albums/{id}` | 详情（含图片列表） |
| PATCH | `/api/albums/{id}` | 部分更新：只传想改的字段 |
| DELETE | `/api/albums/{id}` | 204 |
| POST | `/api/albums/{id}/images` | body `{"imageIds":[1,2]}` 批量加入 |
| DELETE | `/api/albums/{id}/images` | body 同上，批量移除（相册多对多，不删图本身） |
| GET | `/api/public/albums/{slug}` | **公开**，无需登录；只返回其中的 public 图 |

### 文件与其它

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/files/{path}?size=thumb\|medium\|original` | **公开**。`Cache-Control: max-age=31536000, public, immutable`，防目录穿越 |
| GET | `/s/{code}` | **公开**。302 跳到分享目标 |
| GET | `/api/health` | **公开**。`{"status":"ok","images":n,"storageBytes":n}` |

### 统一错误响应

任何异常都由 `ApiExceptionHandler` 归一成同一个形状（不泄露堆栈、不泄露 SQL）：

```json
{"code":"NOT_FOUND","message":"图片不存在","status":404,
 "path":"/api/images/1","timestamp":"2026-11-28T04:29:13.49Z"}
```

校验失败额外带 `details:["title: 长度不能超过 100"]`。

---

## 三、参考与取舍（GitHub 实际调研）

动手前在 GitHub 上实搜过（`api.github.com` 逐一核对过 star 数与语言，未编造）：

| 仓库 | star | 是什么 | 借鉴了什么 / 为什么没照抄 |
|---|---|---|---|
| [jonathanborenstein/image-gallery](https://github.com/jonathanborenstein/image-gallery) | 27 · Java | 最贴近本任务的「Spring Boot 图片库」 | 借鉴其**上传即生成多种尺寸**的思路。但它只做单尺寸直出、无去重，图片元数据也基本不落库；本项目补上了 `width/height/bytes/mimeType` 与 sha256 去重 |
| [jpablodrexler/jp-photo-manager](https://github.com/jpablodrexler/jp-photo-manager) | 30 · Java | WPF 桌面端 + Spring Boot/Angular 的照片管理套件 | **重复检测**的设计启发最大：它按内容哈希判重。本项目把它简化成 `(owner_id, checksum)` 唯一索引 + 上传时命中即返回旧记录，连磁盘都不再写一份 |
| [kaseketsu/CloudPicturePlatForm](https://github.com/kaseketsu/CloudPicturePlatForm) | 2 · Java | Vue3 + Spring Boot + 腾讯 COS 的云图库 | 借鉴**存储与业务解耦**：它把 COS 调用包在一层后面。本项目落成 `StorageService` 接口（见下），只是实现换成 `LocalDiskStorage` |

没参考的部分：以上项目多依赖外部对象存储/数据库，而本机没有 MySQL/Redis/MinIO，
所以持久化与存储都选了零依赖方案。UI 一律不做——只交付 API。

---

## 四、启动

### 前置

- JDK 17
- Maven 3.6.1（**注意**：本项目 pom 已把 `maven-compiler-plugin` 钉在 `3.11.0`、
  `maven-jar-plugin` 钉在 `3.3.0`，因为 Boot 3.3.5 默认拉的 3.13.0 / 3.4.2 都要求
  Maven ≥ 3.6.3，在 3.6.1 上会直接构建失败）

```bash
# Windows Git Bash 环境（JAVA_HOME 必须用反斜杠路径，否则 maven 解析失败）
export JAVA_HOME='D:\development\environment\JDK\17'
export PATH="/d/development/environment/apache-maven-3.6.1/bin:$JAVA_HOME/bin:$PATH"
```

### 构建 / 测试 / 运行

```bash
cd /d/F-ALL/cloud-gallery
mvn -B test                    # 11 个集成测试
mvn -B -DskipTests package     # → target/cloud-gallery-1.0.0.jar
java -jar target/cloud-gallery-1.0.0.jar
```

启动后监听 `http://127.0.0.1:8083`。首次运行会自动建库建表（`ddl-auto: update`）并
创建 `./data/storage/`。

### 生产要改的两处

```bash
# 1) JWT 密钥（默认值只用于开发；HS384 要求 ≥ 32 字节）
export GALLERY_JWT_SECRET='…换成你自己的长随机串…'
# 2) 对外基地址（分享短链会用它拼 URL）
#    application.yml → gallery.share.public-base-url
```

### 切换到腾讯云 COS 存储（默认仍是本地磁盘）

开关是 `gallery.storage.provider`（环境变量 `GALLERY_STORAGE`），只有 `local` / `cos` 两个值。
**默认 local，不配任何东西行为与从前完全一致**；切 `cos` 后本地磁盘不会被回落使用——COS 失败就是明确失败。

1. 备凭据（两种途径，环境变量优先、逐项回落文件，见 `.env.example`；**密钥绝不进 git**）：

   ```bash
   export COS_SECRET_ID=…   export COS_SECRET_KEY=…
   export COS_BUCKET=…-1300000000   # 桶名含 APPID 后缀
   export COS_REGION=ap-shanghai
   # 或写 D:/F-ALL/.secrets/cos.json（可用 COS_CREDENTIALS_FILE 改路径）
   ```

   缺任何一项，服务**启动即报错并点名缺哪几项**，不会带病上线。

2. 建议桶权限：**私有读写**（不开公共读、不可列举）。读路径由应用出：
   `/files/**` 在 COS 模式下 302 到带签名的临时直链（有效期 `gallery.cos.presign-ttl-seconds`，默认 24h），
   对象永远不需要公开。

3. 启动并看健康：`/api/health` 的 `storage` 会显示 `cos://bucket (region)`；
   启动时探一次 `headBucket`，失败会在 `storageIssue` 字段带出诊断（环节/HTTP 码/RequestId）。

4. key 规则与本地完全相同（`<yyyymm>/<uuid>_<size>.jpg`），历史文件先迁移再切：

   ```bash
   mvn -q -DskipTests compile org.codehaus.mojo:exec-maven-plugin:3.1.0:java \
       "-Dexec.mainClass=com.fzl.gallery.tools.LocalToCosMigrator"
   ```

   幂等（桶里已存在的 key 跳过）、只复制不删除、进度实时打印、失败清单落 `cos-migrate-failures.txt`。

---

## 五、curl 示例

```bash
BASE=http://127.0.0.1:8083

# 注册（直接拿 token）
TOKEN=$(curl -s -X POST $BASE/api/auth/register -H 'Content-Type: application/json' \
  -d '{"username":"alice","email":"alice@example.com","password":"Passw0rd!2026","displayName":"Alice"}' \
  | sed -n 's/.*"token":"\([^"]*\)".*/\1/p')

# 或登录
TOKEN=$(curl -s -X POST $BASE/api/auth/login -H 'Content-Type: application/json' \
  -d '{"identifier":"alice@example.com","password":"Passw0rd!2026"}' \
  | sed -n 's/.*"token":"\([^"]*\)".*/\1/p')

# 上传（文本字段用 --form-string，否则含中文/逗号会被 curl 当文件名解析）
curl -X POST $BASE/api/images -H "Authorization: Bearer $TOKEN" \
  -F 'file=@cat.png;type=image/png' \
  --form-string 'title=我的猫' --form-string 'tags=cat,pet'

# 列表 / 按标签
curl "$BASE/api/images?page=0&size=20" -H "Authorization: Bearer $TOKEN"
curl "$BASE/api/images?tag=cat"        -H "Authorization: Bearer $TOKEN"

# 下载缩略图（公开，不需要 token）
curl -o thumb.jpg "$BASE/files/202611/<uuid>_thumb.jpg?size=thumb"

# 分享
curl -X POST $BASE/api/images/1/share -H "Authorization: Bearer $TOKEN"
curl -i "$BASE/s/<code>"            # → 302

# 相册
curl -X POST $BASE/api/albums -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' -d '{"name":"旅行","description":"2026 秋"}'
curl -X POST $BASE/api/albums/1/images -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' -d '{"imageIds":[1,2]}'
curl "$BASE/api/public/albums/<slug>"   # 公开浏览，无需登录

# 删除
curl -X DELETE $BASE/api/images/1 -H "Authorization: Bearer $TOKEN"   # 204
```

---

## 六、设计取舍

### 1. 为什么自己缩图（用 `javax.imageio`，不引第三方库）

- **零依赖**：`ImageIO` 在 JDK 里，`Graphics2D + drawImage` 就能做高质量双线性缩放。
  引 Thumbnailator / imgscalr 会多一个依赖和一条需要跟的漏洞通告线，而本项目的需求只是
  「按最长边缩到 N 像素、输出 JPEG」，几十行搞定。
- **必须真解码**：注册的 `ImageReader` 读一次才算数。只信 `Content-Type` 是不行的——
  客户端可以随便写 header，把一个 `.zip` 标成 `image/png`。实测用例 `rejectsFakeImage`
  就是拿一堆文本冒充 PNG，必须 400。
- **小图不放大**：`resizeToJpeg` 里当原图最长边 ≤ 目标时就原样输出。放大只会增加字节数、
  降低画质，是纯粹的负收益。
- **透明图的坑**：JPEG 不支持 alpha，直接写会得到黑底/花屏。所以缩放前先在一张
  `TYPE_INT_RGB` 白底画布上打底，再把图贴上去。PNG 的透明区域落到白底上是符合直觉的。
- **质量 0.85**：肉眼与 1.0 难分，体积通常小 40%+。

代价：没有渐进式 JPEG、没有 WebP 输出、没有 EXIF 方向纠正（手机竖拍照片可能躺倒）。
这几项要做得好看，才是该引专业库的时候。

### 2. 存储抽象（换 S3 只改一个类）

```
StorageService (接口)
  ├─ LocalDiskStorage      ← 当前实现
  └─ S3Storage / OSSStorage ← 以后加，业务代码一行不用改
```

接口只有 6 个方法：`write / read / delete / exists / size / describeRoot`，全部围绕
**「一个 key ↔ 一段字节」**，刻意不认识 `Image` 实体、也不知道缩略图有几档。这样换实现时
只需要保证 key 语义不变。

`storagePath` 存的是**不带尺寸后缀的主干**（`202611/<uuid>`），三档尺寸由
`StorageKeys.of(stem, size)` 拼出来。好处：数据库里一个字段就够，加第四档尺寸时不用改表。

`LocalDiskStorage` 里两处刻意的实现细节：

- **两道防穿越**：先用字符串黑名单挡 `..` / 反斜杠 / 盘符 / 空段；再 `normalize()` 之后
  断言结果仍在 root 之内。只做前者会被 `%2e%2e`、`a/../../` 这类绕过；只做后者在一些
  平台的分隔符差异上不稳。两层都留。
- **写临时文件 + `ATOMIC_MOVE`**：进程在写一半时被杀，不会留下半张图让 `ImageIO` 报错。
- **删除失败只 warn**：数据库记录已经删了，磁盘上留个孤儿文件是可接受的（有清理任务可以扫），
  但为此让用户的 DELETE 返回 500 是不能接受的。

### 3. 分享降级策略（核心是「绝不让锦上添花的功能拖垮主链路」）

外部短链服务（`127.0.0.1:8092`，即 shortlink 项目）是另一个项目，随时可能不在。规矩：

```
create()
  ├─ 试外部：POST /api/links
  │    ├─ 2xx 且解析出短链 → provider=EXTERNAL, degraded=false
  │    └─ 连不上/超时/5xx/JSON 怪/缺字段 → 落到下面
  └─ 本地降级：自己生成 8 位短码 + **落库**
       → provider=LOCAL, degraded=true，GET /s/{code} 真的能跳
```

几个刻意的选择：

- **降级也要落库**，不是返回一个假链接。否则用户点开就是 404，比"没有短链"更糟。
- **超时压到 1s/2s**：分享是同步接口，外部服务挂住时不能把 Tomcat 线程池慢慢吃光。
  用 JDK `HttpClient` 就是为了能精确设 `connectTimeout`（`RestTemplate` 默认无限等）。
- **`degraded` 显式暴露给前端**，让它能提示用户「短链服务暂时不可用，已用本地短码」。
- **幂等**：同一张图重复分享返回同一条，不会每刷新一次就多一条记录。
- 实测：8092 没启动时接口仍 **200**（`provider=LOCAL`、`degraded=true`）；8092 在时 `provider=EXTERNAL`、`degraded=false`（两种分支都有测试覆盖，且真机验证过）。

> 踩过的坑：外部服务同时返回 `url`（**目标**地址）与 `shortUrl`（短链本身）。
> 若取值顺序写错，接口看着成功、其实返回的是原图长链接。`ShareService` 里已把
> `shortUrl` 排在 `url` 前面，并用 `ShareExternalIntegrationTest` 桩服务钉死这个顺序。

#### 分享目标必须是「匿名能看」的地址（这条差点把分享功能做废）

分享的语义不是「接口返回了 200」，而是**没有账号的人点开能不能看到图**。这里踩过两个坑，都出在同一个地方：

**坑一：目标指向了需要登录的接口。** 最初 `createFresh()` 拼的目标是 `/api/images/{id}`，
而这个端点挂在鉴权拦截器下面。于是 `GET /s/{code}` → `302 /api/images/207` → 匿名跟进去
`401 {"status":401,"error":"unauthorized","message":"请先登录"}`。分享出去等于没分享。

**坑二：修的时候把短码自己当成了目标。** 换成 `/files/...` 之后，降级分支里 `ShareLink` 只有一个
`url` 字段可用，于是要么存 `/s/{code}`（`GET /s/{code}` 302 到它自己 —— 浏览器原地打转到超时），
要么存 `/files/...`（前端拿到的「短链」其实是原图长地址，根本没缩短）。**一个字段表达两个概念，怎么存都是错的。**

最终把两个概念拆开：

| 字段 | 含义 | 降级时 |
| --- | --- | --- |
| `ShareLink.url` | 给用户看的**短链本身** | `{base}/s/{code}` |
| `ShareLink.targetUrl` | 点开之后**去哪**（能力 URL） | `/files/<yyyymm>/<uuid>_original.jpg?size=original` |

`/s/{code}` 跳的是 `targetUrl`，不是 `url`。

为什么目标可以用 `/files/`：路径里带 32 位随机 stem，不可枚举，本身就是凭证（见 `FileController` 类注释）。
真正的私有访问走 `/api/images/{id}/content`（带 token）。

**老数据会自愈**：加 `target_url` 列之前落库的记录那列是 `null`，`ShareService.resolveTargetUrl()`
会对这种记录现算一遍能力 URL，让**已经分享出去的链接重新可用**，不用等用户重新点一次分享。

回归测试钉在 `ImageGalleryIntegrationTest.shareDegradesGracefully()` 的最后：
不跟随 302、不拿 token，直接匿名取 `image.urls().original()`，断言 `200 + image/*` 且 body 非空。
只断言「302 且 Location 不为空」是抓不到这个 bug 的——那两个断言在 bug 存在时也全绿。

### 4. 去重：按 `(owner, sha256)`，不是全库

- 内容相同才去重，改个标题重传不会产生第二份磁盘文件。
- **限定在同一个用户内**：跨用户去重会让 B 的"删除"影响 A 的图，还需要引用计数，
  复杂度和风险都不值当（真要省空间，应该在存储层按 checksum 做 CAS，而不是在业务表上做）。
- 唯一索引是兜底：并发两个相同上传，第二个会撞唯一约束。

### 5. 数据库与文件的一致性

没有分布式事务，所以顺序是**先写文件、后写库**：写库失败时最多留个孤儿文件（可清理），
而反过来会留下一条指向空文件的记录（用户点开就 500）。删除时反过来：**先删库、后删文件**，
理由同上。

### 6. 已知不足（如实列出）

- 缩略图**同步生成**：上传大图时请求会慢（几十到几百毫秒）。生产上应该丢进队列异步做，
  接口先返回、前端轮询。
- 没有 EXIF 方向纠正，手机竖拍照片可能躺倒。
- `/files/**` 完全公开：URL 里有 UUID，不可猜，但没有做签名/过期。
- H2 文件模式适合单机；多副本部署需要换 PostgreSQL（JPA 已经隔离了大部分差异）。
- 无速率限制、无审计日志、无回收站。

---

## 七、测试

```bash
mvn -B test
# Tests run: 11, Failures: 0, Errors: 0, Skipped: 0
```

两个集成测试类（`@SpringBootTest(webEnvironment = RANDOM_PORT)` + `TestRestTemplate`，
真起 Tomcat、真走 HTTP、不打桩 Service）：

| 类 | 覆盖 |
|---|---|
| `ImageGalleryIntegrationTest`（10） | 主链路（注册→登录→上传现场生成的 PNG→列表→tag 过滤→取 thumb 字节并 `ImageIO` 解码回 200×150→删除→404）、重复上传去重、假图片被拒、非法 Content-Type 被拒、越权（403）、无 token（401）、相册全流程（含公开/私有切换）、**短链降级**、**目录穿越**、健康检查 |
| `ShareExternalIntegrationTest`（1） | 外部短链服务**可用**分支：起一个 `com.sun.net.httpserver` 桩服务，同时返回 `url` 与 `shortUrl`，断言取的是 `shortUrl` |

测试用独立的 H2 内存库（`application-test.yml`），不污染 `./data/`。

### 真机端到端（`verify/e2e.sh`）

集成测试是 JVM 内的。另有一份跑在**已部署进程**上的验收脚本，用 curl 打真实 HTTP，
对着 `http://127.0.0.1:8083` 的活进程走完整条链路：

```bash
bash verify/e2e.sh          # 22 项断言
# ===== 结果：22 通过 / 0 失败 =====
```

覆盖：注册 → 建相册 → 现场生成真 PNG 上传（400×300，校验识别出的尺寸）→ 响应头
`X-Upload-Duplicate: false` → 重传返回 200 命中去重 → 加入相册并核对 `images.length == 1`
→ **三种尺寸都取回并校验 JPEG 魔数 `ffd8ff`**、解析 SOF0 确认 thumb 长边确实是 200、thumb 比 original 小
→ 分享出短码 → **再分享一次短码不变**（幂等）→ `GET /s/{code}` 返回 302 且 `Location` 指向 shortlink
→ 无 token 401 / 他人访问 403 / 他人分享被拒 → 删除 204、删后详情 404 → 健康检查。

两个写脚本时踩的点，都是「断言口径必须对着代码核实，不能照着直觉写」：

- 去重标记在响应头 `X-Upload-Duplicate`，**不在 body** 里；
- 存储层把三种尺寸**一律转码成 JPEG**（带 alpha 的 PNG 写 JPEG 会抛
  `Bogus input colorspace`，所以先铺白底再编码）。所以校验 `original` 也必须是
  `ffd8ff`，用 PNG 魔数去断言会得到「原图是假图」的错误结论。

> 一个值得记的坑：`TestRestTemplate` 默认的 `SimpleClientHttpRequestFactory` 走
> `HttpURLConnection`，**不支持 PATCH**（会抛 `Invalid HTTP method: PATCH`），而且会自动
> 跟随 302（把 `GET /s/{code}` 的断言搞乱）。改用 `JdkClientHttpRequestFactory` 两个问题一起解决。

### 前端真浏览器验收（`verify/e2e-ui.mjs`）

接口通了不等于用户能用。这份脚本用 CDP 驱动一个真的无头 Chrome，只断言「人看得见、点得动」的事：

```bash
node verify/e2e-ui.mjs      # 25 项断言
# === 25 / 25 通过 ===
```

覆盖：首页能开 → **弹窗默认不可见** → 真实表单登录 → 空态引导 → 真的走 multipart 上传一张现场画的 PNG
→ 卡片出现在网格 → 缩略图 `naturalWidth > 0`（不是坏图）→ 点开大图、原图能显示、元信息齐全
→ 生成分享链接、短码能 302 → 关得掉大图 → 建相册、侧栏立刻可见、**建完弹窗自动关闭**
→ 相册页列出相册 → 样式表真的生效（查 computed `background-image` 有没有渐变）
→ 桌面/移动端都没有横向溢出 → 无未捕获 JS 报错。

写这份脚本抓出了三个真 bug，都是接口测试完全看不出来的：

| 现象 | 根因 |
|---|---|
| 整页被一个弹窗盖住，一片黑 | `.modal { display: grid }` 是作者样式，优先级压过 `[hidden]` 的 UA `display:none` —— 得显式写 `.modal[hidden] { display: none }` |
| 一打开就被弹登录框 | 未登录时请求 `/api/images` 得到 401，而统一的 401 处理器会自动弹登录框。改成该处 `silent401` + 自己给空态 |
| 截图是旧的 | 在 `Runtime.evaluate` 里调 `location.reload()` 后立刻截图，拿到的可能还是旧帧。改用 `Page.navigate` 再等明确的 DOM 条件 |

---

## 八、目录树

```
cloud-gallery/
├── pom.xml                  # 钉了 4 个 maven 插件版本，兼容 Maven 3.6.1
├── LICENSE                  # MIT
├── .gitignore
├── README.md
├── verify/
│   ├── e2e.sh               # 接口级真机验收（22 项断言，跑在已部署进程上）
│   └── e2e-ui.mjs           # 前端真浏览器验收（25 项断言，CDP 驱动）
└── src/
    ├── main/
    │   ├── java/com/fzl/gallery/
    │   │   ├── CloudGalleryApplication.java
    │   │   ├── config/      GalleryProperties, WebConfig
    │   │   ├── domain/      User, Image, ImageSize, Album, AlbumImage, ShareLink
    │   │   ├── repo/        5 个 Spring Data 接口
    │   │   ├── service/     User, Image, ImageProcessing, Album, Share, Hash
    │   │   ├── storage/     StorageService, LocalDiskStorage, StorageKeys
    │   │   ├── security/    JwtService, AuthInterceptor, AuthPrincipal(+Resolver), CurrentUser
    │   │   ├── error/       7 个异常 + 基类 GalleryException
    │   │   └── web/         6 个 Controller + ApiExceptionHandler + dto/（14 个 DTO）
    │   └── resources/
    │       ├── application.yml
    │       └── static/      index.html + style.css + app.js（零构建前端）
    └── test/
        ├── java/com/fzl/gallery/  ImageGalleryIntegrationTest, ShareExternalIntegrationTest
        └── resources/application-test.yml
```

---

## LICENSE

MIT © 2026 Fzl-Code-Repository