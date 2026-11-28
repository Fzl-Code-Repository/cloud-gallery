#!/usr/bin/env bash
# cloud-gallery 端到端验收：注册 → 建相册 → 传图 → 去重 → 加相册 → 三尺寸 → 分享 → 匿名访问 → 权限
# 全部走真实 HTTP，不 mock。
#
# 关于断言口径（都是对着代码核实过的，不是猜的）：
#   - 去重标记在响应头 X-Upload-Duplicate，不在 body 里
#   - 存储一律转码成 JPEG：三种尺寸（thumb/medium/original）返回的都是 JPEG，
#     所以校验魔数要用 ffd8ff，不是 PNG 的 89504e47
#   - 分享是**按图片**分享（POST /api/images/{id}/share），不是按相册
set -u
BASE=http://127.0.0.1:8083
U="probe$(date +%s)"
PASS="Probe12345"
TMP="D:/F-ALL/.probe/cg"
mkdir -p "$TMP"
JPEG_MAGIC=ffd8ff

pass=0; fail=0
ck() { if [ "$2" = "$3" ]; then echo "  ✓ $1（$3）"; pass=$((pass+1));
       else echo "  ✗ $1：期望 $2，实际 $3"; fail=$((fail+1)); fi }
jget() { node -e "let s='';process.stdin.on('data',d=>s+=d).on('end',()=>{try{const o=JSON.parse(s);console.log(String(o$1??''))}catch{console.log('')}})"; }
magic() { node -e "try{const b=require('fs').readFileSync('$1');console.log(b.subarray(0,3).toString('hex'))}catch{console.log('none')}"; }

echo "== 1. 注册 $U"
REG=$(curl -s -m 10 -X POST "$BASE/api/auth/register" -H 'Content-Type: application/json' \
  -d "{\"username\":\"$U\",\"email\":\"$U@example.com\",\"password\":\"$PASS\",\"displayName\":\"探针\"}")
TOKEN=$(echo "$REG" | jget ".token")
ck "拿到 token" "yes" "$([ -n "$TOKEN" ] && echo yes || echo no)"

echo "== 2. 建相册"
ALB=$(curl -s -m 10 -X POST "$BASE/api/albums" -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' -d '{"name":"端到端验收相册","description":"自动验收用"}')
ALB_ID=$(echo "$ALB" | jget ".id")
ck "相册已建（id=$ALB_ID）" "yes" "$([ -n "$ALB_ID" ] && echo yes || echo no)"

echo "== 3. 造一张真 PNG 并上传"
node -e "
const fs=require('fs'),zlib=require('zlib');
function crc32(buf){let c,t=[];for(let n=0;n<256;n++){c=n;for(let k=0;k<8;k++)c=c&1?0xEDB88320^(c>>>1):c>>>1;t[n]=c>>>0}
let crc=0xFFFFFFFF;for(const b of buf)crc=t[(crc^b)&0xFF]^(crc>>>8);return (crc^0xFFFFFFFF)>>>0}
function chunk(type,data){const len=Buffer.alloc(4);len.writeUInt32BE(data.length);const td=Buffer.concat([Buffer.from(type,'ascii'),data]);const c=Buffer.alloc(4);c.writeUInt32BE(crc32(td));return Buffer.concat([len,td,c])}
const W=400,H=300;
const ihdr=Buffer.alloc(13);ihdr.writeUInt32BE(W,0);ihdr.writeUInt32BE(H,4);ihdr[8]=8;ihdr[9]=2;
const raw=Buffer.alloc(H*(1+W*3));
for(let y=0;y<H;y++){raw[y*(1+W*3)]=0;for(let x=0;x<W;x++){const i=y*(1+W*3)+1+x*3;raw[i]=Math.round(30+200*x/W);raw[i+1]=Math.round(20+150*y/H);raw[i+2]=210}}
const png=Buffer.concat([Buffer.from([137,80,78,71,13,10,26,10]),chunk('IHDR',ihdr),chunk('IDAT',zlib.deflateSync(raw)),chunk('IEND',Buffer.alloc(0))]);
fs.writeFileSync('$TMP/probe.png',png);
"
SRC_SIZE=$(stat -c%s "$TMP/probe.png")
echo "     源图 $SRC_SIZE B (400x300 PNG)"

UP_HDR="$TMP/up.hdr"
UP=$(curl -s -m 20 -D "$UP_HDR" -X POST "$BASE/api/images" -H "Authorization: Bearer $TOKEN" \
  -F "file=@$TMP/probe.png;type=image/png" -F "title=端到端验收图" -F "tags=probe" -F "tags=test")
IMG_ID=$(echo "$UP" | jget ".id")
DUP_HDR=$(grep -i '^X-Upload-Duplicate:' "$UP_HDR" | tr -d '\r' | awk '{print $2}')
W=$(echo "$UP" | jget ".width"); H=$(echo "$UP" | jget ".height")
ck "图片已上传（id=$IMG_ID）" "yes" "$([ -n "$IMG_ID" ] && echo yes || echo no)"
ck "识别出尺寸 400x300" "400x300" "${W}x${H}"
ck "首次上传去重标记为 false" "false" "$DUP_HDR"

echo "== 4. 重复上传命中去重（返回 200 而非 201）"
DUP_CODE=$(curl -s -m 20 -o /dev/null -w '%{http_code}' -X POST "$BASE/api/images" -H "Authorization: Bearer $TOKEN" \
  -F "file=@$TMP/probe.png;type=image/png")
ck "重复上传返回 200" "200" "$DUP_CODE"

echo "== 5. 加进相册"
ADDA=$(curl -s -m 10 -o /dev/null -w '%{http_code}' -X POST "$BASE/api/albums/$ALB_ID/images" \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' -d "{\"imageIds\":[$IMG_ID]}")
ck "加入相册" "200" "$ADDA"
ALBD=$(curl -s -m 10 "$BASE/api/albums/$ALB_ID" -H "Authorization: Bearer $TOKEN")
ALB_N=$(echo "$ALBD" | node -e "let s='';process.stdin.on('data',d=>s+=d).on('end',()=>{try{const o=JSON.parse(s);console.log(String((o.images||o.imageIds||[]).length))}catch{console.log('0')}})")
ck "相册里有 1 张图" "1" "$ALB_N"

echo "== 6. 三种尺寸都能取到，且都是真 JPEG"
for size in thumb medium original; do
  code=$(curl -s -m 15 -o "$TMP/$size.jpg" -w '%{http_code}' "$BASE/api/images/$IMG_ID/content?size=$size" -H "Authorization: Bearer $TOKEN")
  mg=$(magic "$TMP/$size.jpg"); sz=$(stat -c%s "$TMP/$size.jpg" 2>/dev/null ?? echo 0)
  if [ "$code" = "200" ] && [ "$mg" = "$JPEG_MAGIC" ]; then
    echo "  ✓ $size 可用（$sz B JPEG）"; pass=$((pass+1))
  else echo "  ✗ $size：http=$code magic=$mg"; fail=$((fail+1)); fi
done
THUMB_W=$(node -e "
const b=require('fs').readFileSync('$TMP/thumb.jpg');
let i=2;while(i<b.length){if(b[i]!==0xFF){i++;continue}const m=b[i+1];
if(m>=0xC0&&m<=0xCF&&m!==0xC4&&m!==0xC8&&m!==0xCC){console.log(b.readUInt16BE(i+7));break}
i+=2+b.readUInt16BE(i+2)}")
ck "缩略图长边被缩到 200" "200" "$THUMB_W"

echo "== 7. 缩略图确实比原图小"
T_SZ=$(stat -c%s "$TMP/thumb.jpg"); O_SZ=$(stat -c%s "$TMP/original.jpg")
ck "thumb < original" "yes" "$([ "$T_SZ" -lt "$O_SZ" ] && echo yes || echo "no($T_SZ vs $O_SZ)")"

echo "== 8. 分享短链（按图片分享）"
SH=$(curl -s -m 15 -X POST "$BASE/api/images/$IMG_ID/share" -H "Authorization: Bearer $TOKEN")
SCODE=$(echo "$SH" | jget ".code")
SDEG=$(echo "$SH" | jget ".degraded")
SPROV=$(echo "$SH" | jget ".provider")
ck "拿到短码（$SCODE）" "yes" "$([ -n "$SCODE" ] && echo yes || echo no)"
echo "     降级=$SDEG provider=$SPROV（外部短链没起时降级为本地短链是设计行为）"

echo "== 9. 幂等：再分享一次应返回同一个短码"
SCODE2=$(curl -s -m 15 -X POST "$BASE/api/images/$IMG_ID/share" -H "Authorization: Bearer $TOKEN" | jget ".code")
ck "短码不变" "$SCODE" "$SCODE2"

echo "== 10. 短链能跳（不跟随重定向，只看状态码和 Location）"
if [ -n "$SCODE" ] && [ "$SCODE" != "NOT_FOUND" ]; then
  LOC=$(curl -s -m 10 -o /dev/null -D - "$BASE/s/$SCODE" | tr -d '\r' | grep -iE '^(HTTP/|Location:)' | tr '\n' ' ')
  echo "     响应：$LOC"
  ST=$(echo "$LOC" | grep -oE 'HTTP/[0-9.]+ [0-9]+' | head -1 | awk '{print $2}')
  ck "短链返回 302/200" "yes" "$([ "$ST" = "302" ] || [ "$ST" = "200" ] && echo yes || echo "no($ST)")"
else
  echo "  ✗ 没有可用短码，跳过跳转检查"; fail=$((fail+1))
fi

echo "== 11. 未授权必须 401，越权必须 403/404"
ck "匿名访问私有接口 401" "401" "$(curl -s -m 10 -o /dev/null -w '%{http_code}' "$BASE/api/albums")"
U2="probe2$(date +%s)"
TOKEN2=$(curl -s -m 10 -X POST "$BASE/api/auth/register" -H 'Content-Type: application/json' \
  -d "{\"username\":\"$U2\",\"email\":\"$U2@example.com\",\"password\":\"$PASS\"}" | jget ".token")
X=$(curl -s -m 10 -o /dev/null -w '%{http_code}' "$BASE/api/images/$IMG_ID/content" -H "Authorization: Bearer $TOKEN2")
ck "他人访问我的图被拒" "yes" "$([ "$X" = "403" ] || [ "$X" = "404" ] && echo yes || echo "no($X)")"
X2=$(curl -s -m 10 -o /dev/null -w '%{http_code}' -X POST "$BASE/api/images/$IMG_ID/share" -H "Authorization: Bearer $TOKEN2")
ck "他人分享我的图被拒" "yes" "$([ "$X2" = "403" ] || [ "$X2" = "404" ] && echo yes || echo "no($X2)")"

echo "== 12. 删除后应 404"
DEL=$(curl -s -m 10 -o /dev/null -w '%{http_code}' -X DELETE "$BASE/api/images/$IMG_ID" -H "Authorization: Bearer $TOKEN")
ck "删除返回 204" "204" "$DEL"
ck "删除后再取详情 404" "404" "$(curl -s -m 10 -o /dev/null -w '%{http_code}' "$BASE/api/images/$IMG_ID" -H "Authorization: Bearer $TOKEN")"

echo "== 13. 健康检查"
ck "health ok" "ok" "$(curl -s -m 5 "$BASE/api/health" | jget ".status")"

echo
echo "===== 结果：$pass 通过 / $fail 失败 ====="
[ "$fail" -eq 0 ] || exit 1