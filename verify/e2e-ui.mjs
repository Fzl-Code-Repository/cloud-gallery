// 云图库前端真浏览器验收（CDP）。断言「用户能看见 / 能操作」的东西，不看代码。
// 用法：node verify/e2e-ui.mjs

import { spawn } from 'node:child_process';
import { writeFileSync, mkdtempSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

const BASE = 'http://127.0.0.1:8083';
const CHROME = 'C:/Program Files/Google/Chrome/Application/chrome.exe';
const PORT = 9300 + Math.floor(Math.random() * 600);

const results = [];
function check(name, ok, detail = '') {
  results.push({ name, ok, detail });
  console.log(`${ok ? '✓' : '✗'} ${name} — ${detail}`);
}

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

async function main() {
  const udd = mkdtempSync(join(tmpdir(), 'cg-ui-'));
  const proc = spawn(CHROME, [
    '--headless=new', `--remote-debugging-port=${PORT}`, `--user-data-dir=${udd}`,
    '--no-first-run', '--no-default-browser-check', '--disable-gpu',
    '--window-size=1440,900', 'about:blank',
  ], { stdio: 'ignore' });

  let ws = null;
  for (let i = 0; i < 60; i++) {
    try {
      const list = await (await fetch(`http://127.0.0.1:${PORT}/json/list`)).json();
      const page = list.find((t) => t.type === 'page');
      if (page) { ws = new WebSocket(page.webSocketDebuggerUrl); break; }
    } catch { /* 还没起来 */ }
    await sleep(250);
  }
  if (!ws) { console.error('FAIL no cdp'); proc.kill(); process.exit(1); }

  await new Promise((res, rej) => { ws.onopen = res; ws.onerror = rej; });

  let seq = 0;
  const pending = new Map();
  ws.onmessage = (ev) => {
    const msg = JSON.parse(ev.data);
    if (msg.id && pending.has(msg.id)) {
      const { resolve, reject } = pending.get(msg.id);
      pending.delete(msg.id);
      if (msg.error) reject(new Error(JSON.stringify(msg.error)));
      else resolve(msg.result);
    }
  };
  const send = (method, params = {}) => new Promise((resolve, reject) => {
    const id = ++seq;
    pending.set(id, { resolve, reject });
    ws.send(JSON.stringify({ id, method, params }));
  });

  const consoleErrors = [];
  await send('Runtime.enable');
  await send('Page.enable');
  ws.addEventListener('message', (ev) => {
    const m = JSON.parse(ev.data);
    if (m.method === 'Runtime.exceptionThrown') {
      consoleErrors.push(m.params.exceptionDetails.exception?.description || 'exception');
    }
    if (m.method === 'Runtime.consoleAPICalled' && m.params.type === 'error') {
      consoleErrors.push(m.params.args.map((a) => a.value ?? a.description).join(' '));
    }
  });

  const evalJs = async (expr, awaitPromise = false) => {
    const r = await send('Runtime.evaluate', {
      expression: expr, returnByValue: true, awaitPromise,
    });
    if (r.exceptionDetails) {
      throw new Error(r.exceptionDetails.exception?.description || 'eval failed');
    }
    return r.result.value;
  };

  async function go(url) {
    await send('Page.navigate', { url });
    await sleep(1400);
  }

  async function waitFor(expr, timeout = 8000) {
    const t0 = Date.now();
    while (Date.now() - t0 < timeout) {
      try { if (await evalJs(expr)) return true; } catch { /* 页面还没就绪 */ }
      await sleep(180);
    }
    return false;
  }

  // ---------- 1. 首页能开 ----------
  await go(BASE + '/');
  const title = await evalJs('document.title');
  check('首页能打开', title.includes('云图库'), `title=${title}`);

  const brandOk = await evalJs("!!document.querySelector('.brand b')?.textContent.includes('云图库')");
  check('顶栏品牌渲染出来了', brandOk);

  // ---------- 1b. 弹窗一开始必须是不可见的 ----------
  // 这一条是真踩过的坑：.modal { display:grid } 覆盖了 [hidden] 的 UA display:none，
  // 结果弹窗从加载起就盖在整页上。DOM 断言全过（元素确实存在），
  // 只有真看一眼截图才发现整页是黑的 —— 所以这里查 computed display，不看属性。
  const veil = await evalJs(`(() => {
    const ids = ['#authModal', '#albumModal', '#lightbox'];
    const bad = [];
    for (const id of ids) {
      const el = document.querySelector(id);
      if (!el) { bad.push(id + ' 不存在'); continue; }
      if (getComputedStyle(el).display !== 'none') bad.push(id + ' 可见');
    }
    return {ok: bad.length === 0, bad: bad.join(', ')};
  })()`);
  check('弹窗默认不可见（没盖住页面）', veil.ok, veil.bad || '三个都 display:none');

  // ---------- 2. 未登录时是登录态 ----------
  const hasLoginBtn = await evalJs("!!document.querySelector('#loginBtn')");
  check('未登录时显示登录按钮', hasLoginBtn);

  // ---------- 3. 注册一个新账号 ----------
  const uniq = 'ui' + Date.now().toString().slice(-8);
  const reg = await evalJs(`(async () => {
    const r = await fetch('/api/auth/register', {
      method: 'POST', headers: {'Content-Type':'application/json'},
      body: JSON.stringify({username:'${uniq}', email:'${uniq}@example.com', password:'uitest12345', displayName:'UI 测试'})
    });
    const d = await r.json();
    return {status: r.status, hasToken: !!d.token, displayName: d.user?.displayName};
  })()`, true);
  // 注册接口没有 @ResponseStatus，返回的是 200 而不是 201 ——
  // 这是有意的：它同时完成了「建账号 + 发 token」两件事，不是单纯的资源创建。
  check('能注册新账号', (reg.status === 200 || reg.status === 201) && reg.hasToken,
        `status=${reg.status} 昵称=${reg.displayName}`);

  // ---------- 4. 用 UI 登录（走表单，不是 fetch） ----------
  await evalJs(`(() => {
    localStorage.clear();
    location.hash = '#/gallery';
  })()`);
  await go(BASE + '/');
  await evalJs("document.querySelector('#loginBtn').click()");
  await sleep(300);
  const modalOpen = await evalJs("!document.querySelector('#authModal').hidden");
  check('点登录弹出登录框', modalOpen);

  await evalJs(`(() => {
    const f = document.querySelector('#authForm');
    f.identifier.value = '${uniq}';
    f.password.value = 'uitest12345';
    f.dispatchEvent(new Event('submit', {cancelable:true, bubbles:true}));
  })()`);
  const loggedIn = await waitFor("!!document.querySelector('#logoutBtn')");
  check('通过表单真的登录成功', loggedIn, loggedIn ? '显示为 UI 测试' : '超时');

  // ---------- 5. 空图库的空态文案 ----------
  // 登录后刷新一次再断言：登录流程本身会再调一次 route()，但刚上传前
  // 页面还停在登录瞬间的渲染上，不刷新可能读到中间态。
  await evalJs("location.hash='#/gallery'; location.reload(); 1");
  await sleep(1800);
  const emptyTxt = await evalJs("document.querySelector('.empty b')?.textContent || ''");
  check('空图库给出引导文案', emptyTxt.includes('图库还是空的'), `「${emptyTxt}」`);

  // ---------- 6. 上传一张真图（走真实 multipart） ----------
  const up = await evalJs(`(async () => {
    // 现场画一张 320x240 的 PNG，走真正的 multipart 上传
    const c = document.createElement('canvas');
    c.width = 320; c.height = 240;
    const g = c.getContext('2d');
    const grd = g.createLinearGradient(0,0,320,240);
    grd.addColorStop(0,'#35e0d8'); grd.addColorStop(1,'#8b5cf6');
    g.fillStyle = grd; g.fillRect(0,0,320,240);
    g.fillStyle = 'rgba(255,255,255,.9)';
    g.font = 'bold 28px sans-serif';
    g.fillText('UI TEST', 90, 130);
    const blob = await new Promise(r => c.toBlob(r, 'image/png'));
    const fd = new FormData();
    fd.append('file', blob, 'ui-test.png');
    fd.append('title', 'UI 自动化上传');
    fd.append('tags', '测试');
    const res = await fetch('/api/images', {
      method:'POST', headers:{Authorization:'Bearer '+localStorage.getItem('gallery.token')}, body: fd
    });
    const d = await res.json();
    return {status: res.status, dup: res.headers.get('X-Upload-Duplicate'), id: d.id,
            thumb: d.urls?.thumb, w: d.width, h: d.height};
  })()`, true);
  check('上传一张真图成功', up.status === 201 && !!up.id,
        `status=${up.status} id=${up.id} 去重=${up.dup} 尺寸=${up.w}×${up.h}`);

  // ---------- 7. 列表里看得见它 ----------
  await evalJs("location.hash='#/gallery'; location.reload(); 1");
  await sleep(1800);
  const cardCount = await evalJs("document.querySelectorAll('.grid .card').length");
  check('图片出现在网格里', cardCount >= 1, `${cardCount} 张卡片`);

  // ---------- 8. 缩略图真的加载了（不是坏图） ----------
  const imgOk = await evalJs(`(async () => {
    const img = document.querySelector('.card-thumb img');
    if (!img) return {found:false};
    if (!img.complete) await new Promise(r => { img.onload = r; img.onerror = r; });
    return {found:true, w: img.naturalWidth, h: img.naturalHeight, src: img.src.split('/').slice(-1)[0]};
  })()`, true);
  check('缩略图真的加载出来了', imgOk.found && imgOk.w > 0, `${imgOk.w}×${imgOk.h} ${imgOk.src}`);

  // ---------- 9. 点开大图 ----------
  await evalJs("document.querySelector('[data-open]').click()");
  await sleep(600);
  const lbOpen = await evalJs("!document.querySelector('#lightbox').hidden");
  check('点缩略图打开大图', lbOpen);

  const lbImgOk = await evalJs(`(async () => {
    const img = document.querySelector('#lbImg');
    if (!img.complete) await new Promise(r => { img.onload = r; img.onerror = r; });
    return {w: img.naturalWidth, h: img.naturalHeight};
  })()`, true);
  check('大图原图能显示', lbImgOk.w > 0, `${lbImgOk.w}×${lbImgOk.h}`);

  const metaOk = await evalJs("document.querySelectorAll('#lbInfo dd').length");
  check('大图带元信息', metaOk >= 4, `${metaOk} 条`);

  // ---------- 10. 生成分享链接 ----------
  await evalJs("document.querySelector('#lbShareBtn').click()");
  const shareOk = await waitFor("document.querySelector('#lbShare')?.textContent.includes('分享链接')", 6000);
  const shareTxt = await evalJs("document.querySelector('#lbShare')?.textContent || ''");
  check('能生成分享链接', shareOk, shareTxt.replace(/\s+/g, ' ').slice(0, 70));

  // ---------- 11. 分享短码真的 302 ----------
  const codeMatch = shareTxt.match(/短码\s*([A-Za-z0-9_-]+)/);
  if (codeMatch) {
    const r = await evalJs(`(async () => {
      const r = await fetch('/s/${codeMatch[1]}', {redirect:'manual'});
      return {status: r.status, type: r.type};
    })()`, true);
    check('分享短码能跳转', r.status === 0 || r.status === 302, `status=${r.status}（opaqueredirect 也算过）`);
  } else {
    check('分享短码能跳转', false, '没解析出短码');
  }

  // ---------- 12. 关掉大图 ----------
  await evalJs("document.querySelector('#lbClose').click()");
  await sleep(250);
  const lbClosed = await evalJs("document.querySelector('#lightbox').hidden");
  check('能关掉大图', lbClosed);

  // ---------- 13. 新建相册 ----------
  await evalJs("document.querySelector('#newAlbumBtn').click()");
  await sleep(300);
  const albumModalOpen = await evalJs("!document.querySelector('#albumModal').hidden");
  check('能打开新建相册', albumModalOpen);

  await evalJs(`(() => {
    const f = document.querySelector('#albumForm');
    f.name.value = 'UI 测试相册';
    f.description.value = '自动化建的';
    f.dispatchEvent(new Event('submit', {cancelable:true, bubbles:true}));
  })()`);
  await sleep(1200);
  const albumCreated = await evalJs("Array.from(document.querySelectorAll('.side-list a')).some(a => a.textContent.includes('UI 测试相册'))");
  check('相册真的建出来了（侧栏可见）', albumCreated);

  // 建完必须确认弹窗关掉了 —— 忘了关的话整页被遮罩盖着，
  // 后面截出来的图一片黑，看起来像"渲染坏了"。
  const albumModalClosed = await evalJs("document.querySelector('#albumModal').hidden");
  check('建完相册后弹窗自动关闭', albumModalClosed);

  // ---------- 14. 相册详情页 ----------
  await evalJs("location.hash='#/albums'; 1");
  await sleep(900);
  const albumCards = await evalJs("document.querySelectorAll('.album-card').length");
  check('相册页列出相册', albumCards >= 1, `${albumCards} 个`);

  // ---------- 15. CSS 真的生效（不是裸 HTML） ----------
  const styled = await evalJs(`(() => {
    const b = document.querySelector('.brand b');
    const cs = getComputedStyle(b);
    return {bg: cs.backgroundImage.slice(0, 20), body: getComputedStyle(document.body).backgroundColor};
  })()`);
  check('样式表真的生效', styled.bg.includes('gradient') && styled.body === 'rgb(10, 12, 17)',
        `品牌渐变=${styled.bg} 背景=${styled.body}`);

  // ---------- 16. 无横向溢出 ----------
  const overflow = await evalJs("document.documentElement.scrollWidth > window.innerWidth");
  check('没有横向溢出', !overflow);

  // ---------- 17. 无 JS 报错 ----------
  check('无未捕获 JS 报错', consoleErrors.length === 0, consoleErrors.slice(0, 2).join(' | ') || '干净');

  // ---------- 截图 ----------
  // 两个坑：
  // 1) 弹窗/大图任何一个还开着，遮罩会把整页盖成一片黑。
  // 2) 在 evaluate 里调 location.reload() 之后立刻截图，拿到的可能还是旧帧。
  //    所以这里用 Page.navigate 重新导航，并等一个明确的 DOM 条件，再截图。
  await send('Page.navigate', { url: BASE + '/#/gallery' });
  const ready = await waitFor("document.querySelectorAll('.grid .card').length > 0", 12000);
  if (!ready) check('截图前页面已渲染', false, '等不到卡片');
  await sleep(700);
  const shot = await send('Page.captureScreenshot', { format: 'png', captureBeyondViewport: false });
  writeFileSync('D:/F-ALL/.probe/cg-ui.png', Buffer.from(shot.data, 'base64'));

  // 移动端
  await send('Emulation.setDeviceMetricsOverride', { width: 390, height: 844, deviceScaleFactor: 1, mobile: true });
  await sleep(900);
  const mOverflow = await evalJs("document.documentElement.scrollWidth > window.innerWidth");
  check('移动端无横向溢出', !mOverflow, '390×844');
  const mShot = await send('Page.captureScreenshot', { format: 'png' });
  writeFileSync('D:/F-ALL/.probe/cg-ui-mobile.png', Buffer.from(mShot.data, 'base64'));

  // ---------- 汇总 ----------
  const pass = results.filter((r) => r.ok).length;
  console.log(`\n=== ${pass} / ${results.length} 通过 ===`);
  ws.close();
  proc.kill();
  process.exit(pass === results.length ? 0 : 1);
}

main().catch((e) => { console.error('FAIL', e.message); process.exit(1); });
