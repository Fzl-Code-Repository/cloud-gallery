#!/usr/bin/env bash
# 端到端 curl 实测：注册 → 登录 → 上传真 PNG → 列表 → 下载 thumb → 验证是图片 → 删除 → 再取 404
# 用法：bash verify/verify.sh   （会自动在 verify/ 目录里生成样例图）
set -u
BASE=http://127.0.0.1:8083
cd "$(dirname "$0")"            # verify/ 目录
PNG=upload-sample.png
U="demo_$(date +%s)"

hr() { printf '\n===== %s =====\n' "$1"; }

hr "0) 现场生成一张真 PNG 并确认"
"${JAVA_HOME:-D:\\development\\environment\\JDK\\17}/bin/java" MakePng.java "$PNG"
ls -l "$PNG"
echo "file 判定: $(file "$PNG" 2>/dev/null || echo n/a)"
echo "sha256: $(sha256sum "$PNG" | cut -d' ' -f1)"

hr "1) POST /api/auth/register"
curl -s -X POST "$BASE/api/auth/register" \
  -H 'Content-Type: application/json' \
  -d "{\"username\":\"$U\",\"email\":\"$U@example.com\",\"password\":\"Passw0rd!2026\",\"displayName\":\"Demo User\"}" \
  -o reg.json -w 'HTTP=%{http_code}\n'
cat reg.json; echo

hr "2) POST /api/auth/login"
curl -s -X POST "$BASE/api/auth/login" -H 'Content-Type: application/json' \
  -d "{\"identifier\":\"$U@example.com\",\"password\":\"Passw0rd!2026\"}" \
  -o login.json -w 'HTTP=%{http_code}\n'
cat login.json; echo
TOKEN=$(sed -n 's/.*"token":"\([^"]*\)".*/\1/p' login.json)
echo "TOKEN length=${#TOKEN}"

hr "3) POST /api/images  (multipart: file + title + tags)"
curl -s -X POST "$BASE/api/images" \
  -H "Authorization: Bearer $TOKEN" \
  -F "file=@$PNG;type=image/png" \
  --form-string "title=my first cloud image" \
  --form-string "tags=cat,demo" \
  -D up.hdr -o up.json
grep -iE '^HTTP/|^X-Upload-Duplicate|^Content-Type' up.hdr
cat up.json; echo
ID=$(sed -n 's/.*"id":\([0-9]*\).*/\1/p' up.json | head -1)
THUMB=$(sed -n 's/.*"thumb":"\([^"]*\)".*/\1/p' up.json)
echo "IMAGE_ID=$ID"
echo "THUMB_URL=$THUMB"

hr "3b) 同一张图再传一次（sha256 去重应命中旧记录）"
curl -s -X POST "$BASE/api/images" \
  -H "Authorization: Bearer $TOKEN" \
  -F "file=@$PNG;type=image/png" \
  -D dup.hdr -o dup.json
grep -iE '^HTTP/|^X-Upload-Duplicate' dup.hdr
echo "re-upload returned id=$(sed -n 's/.*"id":\([0-9]*\).*/\1/p' dup.json | head -1)"

hr "4) GET /api/images?page=0&size=20"
curl -s "$BASE/api/images?page=0&size=20" -H "Authorization: Bearer $TOKEN" -o list.json -w 'HTTP=%{http_code}\n'
cat list.json; echo

hr "4b) GET /api/images?tag=cat （标签过滤）"
curl -s "$BASE/api/images?tag=cat" -H "Authorization: Bearer $TOKEN" -o tag.json -w 'HTTP=%{http_code}\n'
sed -n 's/.*"total":\([0-9]*\).*/total=\1/p' tag.json

hr "5) GET $THUMB  (无鉴权静态服务，下载 thumb)"
curl -s -D thumb.hdr "$BASE$THUMB" -o thumb-downloaded.jpg
grep -iE '^HTTP/|^Content-Type|^Cache-Control|^Content-Length' thumb.hdr
ls -l thumb-downloaded.jpg
echo "file 判定: $(file thumb-downloaded.jpg 2>/dev/null || echo n/a)"

echo "--- Java ImageIO 复核（能解码才算真图片）---"
cat > VerifyImage.java <<'JAVA'
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
public class VerifyImage {
    public static void main(String[] a) throws Exception {
        BufferedImage img = ImageIO.read(new File(a[0]));
        if (img == null) { System.out.println("NOT AN IMAGE"); System.exit(1); }
        System.out.printf("OK ImageIO decoded: %dx%d bytes=%d%n", img.getWidth(), img.getHeight(), new File(a[0]).length());
    }
}
JAVA
"${JAVA_HOME:-D:\\development\\environment\\JDK\\17}/bin/java" VerifyImage.java thumb-downloaded.jpg

hr "6) GET /api/images/$ID/content?size=medium （带鉴权下载）"
curl -s -o medium.jpg -w 'HTTP=%{http_code} bytes=%{size_download}\n' \
  "$BASE/api/images/$ID/content?size=medium" -H "Authorization: Bearer $TOKEN"
echo "file 判定: $(file medium.jpg 2>/dev/null || echo n/a)"

hr "7) POST /api/images/$ID/share"
curl -s -X POST "$BASE/api/images/$ID/share" -H "Authorization: Bearer $TOKEN" \
  -o share.json -w 'HTTP=%{http_code}\n'
cat share.json; echo
CODE=$(sed -n 's/.*"code":"\([^"]*\)".*/\1/p' share.json)
SHORTURL=$(sed -n 's/.*"url":"\([^"]*\)".*/\1/p' share.json)
echo "code=$CODE"
echo "url=$SHORTURL   （应为短链，不是 /api/images/$ID 这种目标地址）"

hr "7b) GET /s/$CODE"
curl -s -o /dev/null -D short.hdr "$BASE/s/$CODE"
grep -iE '^HTTP/|^Location' short.hdr

hr "8) 安全：目录穿越（--path-as-is 阻止 curl 自己归一化路径）"
for p in '/files/../pom.xml' '/files/%2e%2e/pom.xml' '/files/a/../../etc/passwd'; do
  code=$(curl -s --path-as-is -o trav.out -w '%{http_code}' "$BASE$p")
  echo "$p -> HTTP=$code  body=$(head -c 90 trav.out)"
done

hr "9) DELETE /api/images/$ID"
curl -s -o /dev/null -w 'HTTP=%{http_code}\n' -X DELETE "$BASE/api/images/$ID" -H "Authorization: Bearer $TOKEN"

hr "10) GET /api/images/$ID  （应当 404）"
curl -s -w '\nHTTP=%{http_code}\n' "$BASE/api/images/$ID" -H "Authorization: Bearer $TOKEN"

hr "11) GET $THUMB  （磁盘文件应已随删除清掉 → 404）"
curl -s -o /dev/null -w 'HTTP=%{http_code}\n' "$BASE$THUMB"

hr "12) GET /api/health"
curl -s "$BASE/api/health"; echo

hr "13) 鉴权：不带 token"
curl -s -o /dev/null -w 'GET /api/images (no token) -> HTTP=%{http_code}\n' "$BASE/api/images"