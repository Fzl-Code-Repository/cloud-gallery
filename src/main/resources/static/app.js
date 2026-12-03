/* 云图库前端：零构建、零依赖，原生 ES2020 + hash 路由。
   数据都来自 /api/**，图片走 /files/**（能力 URL，不需要 token）。 */

'use strict';

/* ============ 小工具 ============ */

const $ = (sel, root = document) => root.querySelector(sel);
const $$ = (sel, root = document) => Array.from(root.querySelectorAll(sel));

/** 转义：标题、标签、相册名全是用户输入，不转义就是 XSS。 */
function esc(s) {
  return String(s == null ? '' : s).replace(/[&<>"']/g, (c) => (
    { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]
  ));
}

function fmtBytes(n) {
  if (!n) return '0 B';
  if (n < 1024) return n + ' B';
  if (n < 1024 * 1024) return (n / 1024).toFixed(0) + ' KB';
  return (n / 1024 / 1024).toFixed(1) + ' MB';
}

function fmtDate(iso) {
  if (!iso) return '';
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return '';
  const p = (x) => String(x).padStart(2, '0');
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`;
}

let toastTimer = 0;
function toast(msg, isErr) {
  const el = $('#toast');
  el.textContent = msg;
  el.className = 'toast on' + (isErr ? ' err' : '');
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => { el.className = 'toast'; }, 2600);
}

/* ============ 状态 ============ */

const state = {
  token: localStorage.getItem('gallery.token') || '',
  user: null,
  albums: [],
  route: { name: 'gallery', params: [] },
  tag: '',
};

/* ============ API ============ */

class ApiError extends Error {
  constructor(status, message) {
    super(message);
    this.status = status;
  }
}

async function api(path, options = {}) {
  const { method = 'GET', body, form, silent401 } = options;
  const headers = {};
  if (state.token) headers.Authorization = 'Bearer ' + state.token;

  let payload;
  if (form) {
    payload = form;               // FormData：让浏览器自己写 boundary
  } else if (body !== undefined) {
    headers['Content-Type'] = 'application/json';
    payload = JSON.stringify(body);
  }

  let res;
  try {
    res = await fetch(path, { method, headers, body: payload });
  } catch (e) {
    throw new ApiError(0, '网络不通，检查后端是否在跑');
  }

  if (res.status === 401 && !silent401) {
    // token 过期或被踢：清掉并弹登录，别让页面停在一堆 401 里。
    logout(false);
    openAuth();
    throw new ApiError(401, '请先登录');
  }

  const text = await res.text();
  let data = null;
  if (text) {
    try { data = JSON.parse(text); } catch { data = null; }
  }

  if (!res.ok) {
    const msg = (data && (data.message || data.error)) || `请求失败（${res.status}）`;
    throw new ApiError(res.status, msg);
  }
  return data;
}

/* ============ 登录 ============ */

function applyUser() {
  const box = $('#userBox');
  if (state.user) {
    box.innerHTML = `
      <span class="who">已登录 <b>${esc(state.user.displayName || state.user.username)}</b></span>
      <button class="btn ghost" id="logoutBtn" type="button">退出</button>`;
    $('#logoutBtn').onclick = () => { logout(true); };
  } else {
    box.innerHTML = '<button class="btn" id="loginBtn" type="button">登录</button>';
    $('#loginBtn').onclick = () => openAuth();
  }
}

function logout(notify) {
  state.token = '';
  state.user = null;
  state.albums = [];
  localStorage.removeItem('gallery.token');
  applyUser();
  renderSide();
  if (notify) {
    toast('已退出');
    route();          // 我的东西突然没了，重绘一次更诚实
  }
}

let authMode = 'login';

function openAuth() {
  authMode = 'login';
  $('#authTitle').textContent = '登录';
  $('#authSubmit').textContent = '登录';
  $('#authSwitch').textContent = '没有账号？去注册';
  $('#authForm [data-register]').hidden = true;
  $('#authErr').hidden = true;
  $('#authForm').reset();
  $('#authModal').hidden = false;
  $('#authForm').identifier.focus();
}

function closeAuth() { $('#authModal').hidden = true; }

$('#authSwitch').onclick = () => {
  authMode = authMode === 'login' ? 'register' : 'login';
  const isReg = authMode === 'register';
  $('#authTitle').textContent = isReg ? '注册' : '登录';
  $('#authSubmit').textContent = isReg ? '注册并登录' : '登录';
  $('#authSwitch').textContent = isReg ? '已有账号？去登录' : '没有账号？去注册';
  $('#authForm [data-register]').hidden = !isReg;
  $('#authErr').hidden = true;
};

$('#authForm').onsubmit = async (e) => {
  e.preventDefault();
  const f = e.target;
  const err = $('#authErr');
  err.hidden = true;
  $('#authSubmit').disabled = true;

  try {
    let data;
    if (authMode === 'login') {
      data = await api('/api/auth/login', {
        method: 'POST',
        body: { identifier: f.identifier.value.trim(), password: f.password.value },
      });
    } else {
      data = await api('/api/auth/register', {
        method: 'POST',
        body: {
          username: f.identifier.value.trim(),
          email: f.email.value.trim(),
          password: f.password.value,
          displayName: f.displayName.value.trim() || undefined,
        },
      });
    }
    state.token = data.token;
    state.user = data.user;
    localStorage.setItem('gallery.token', data.token);
    localStorage.setItem('gallery.user', JSON.stringify(data.user));
    applyUser();
    closeAuth();
    toast(authMode === 'login' ? '登录成功' : '注册成功，已为你登录');
    await loadAlbums();
    renderSide();
    route();
  } catch (ex) {
    err.textContent = ex.message;
    err.hidden = false;
  } finally {
    $('#authSubmit').disabled = false;
  }
};

async function restoreSession() {
  if (!state.token) return;
  try {
    // /api/me 在 gallery 里没有，用相册列表探活：能拿到就是 token 有效。
    state.user = JSON.parse(localStorage.getItem('gallery.user') || 'null');
    const me = await api('/api/albums', { silent401: true });
    if (!state.user) state.user = { username: '已登录' };
    state.albums = me || [];
  } catch {
    state.token = '';
    state.user = null;
    localStorage.removeItem('gallery.token');
  }
}

/* ============ 相册 ============ */

async function loadAlbums() {
  if (!state.token) { state.albums = []; return; }
  try {
    state.albums = await api('/api/albums') || [];
  } catch {
    state.albums = [];
  }
}

$('#albumForm').onsubmit = async (e) => {
  e.preventDefault();
  const f = e.target;
  const err = $('#albumErr');
  err.hidden = true;
  try {
    await api('/api/albums', {
      method: 'POST',
      body: {
        name: f.name.value.trim(),
        description: f.description.value.trim() || null,
        isPublic: f.isPublic.checked,
      },
    });
    $('#albumModal').hidden = true;
    f.reset();
    await loadAlbums();
    renderSide();
    toast('相册已创建');
    route();
  } catch (ex) {
    err.textContent = ex.message;
    err.hidden = false;
  }
};

$('#albumCancel').onclick = () => { $('#albumModal').hidden = true; };

function openAlbumModal() {
  $('#albumErr').hidden = true;
  $('#albumForm').reset();
  $('#albumModal').hidden = false;
  $('#albumForm').name.focus();
}

/* ============ 上传 ============ */

async function uploadFiles(fileList) {
  const files = Array.from(fileList).filter((f) => f.type.startsWith('image/'));
  if (!files.length) { toast('只支持图片文件', true); return; }
  if (!state.token) { openAuth(); return; }

  let ok = 0;
  let dup = 0;
  let failed = 0;

  for (const file of files) {
    const form = new FormData();
    form.append('file', file);
    form.append('title', file.name.replace(/\.[^.]+$/, ''));
    try {
      const res = await fetch('/api/images', {
        method: 'POST',
        headers: { Authorization: 'Bearer ' + state.token },
        body: form,
      });
      if (res.status === 401) { logout(false); openAuth(); return; }
      if (!res.ok) throw new Error('上传失败');
      // 去重标记在响应头里，不在 body —— 后端用 X-Upload-Duplicate 表达这件事。
      const isDup = res.headers.get('X-Upload-Duplicate') === 'true';
      if (isDup) dup += 1; else ok += 1;
    } catch {
      failed += 1;
    }
  }

  const parts = [];
  if (ok) parts.push(`${ok} 张上传成功`);
  if (dup) parts.push(`${dup} 张已存在`);
  if (failed) parts.push(`${failed} 张失败`);
  toast(parts.join('，') || '没有可上传的图片', failed > 0);
  route();
}

$('#uploadBtn').onclick = () => {
  if (!state.token) { openAuth(); return; }
  $('#fileInput').click();
};
$('#fileInput').onchange = (e) => {
  uploadFiles(e.target.files);
  e.target.value = '';
};

/* 拖拽上传：只在真正拖着文件时才亮，别让拖文字也触发。 */
let dragDepth = 0;
window.addEventListener('dragenter', (e) => {
  if (!Array.from(e.dataTransfer?.types || []).includes('Files')) return;
  dragDepth += 1;
  $('#dropVeil').classList.add('on');
});
window.addEventListener('dragleave', () => {
  dragDepth = Math.max(0, dragDepth - 1);
  if (!dragDepth) $('#dropVeil').classList.remove('on');
});
window.addEventListener('dragover', (e) => e.preventDefault());
window.addEventListener('drop', (e) => {
  e.preventDefault();
  dragDepth = 0;
  $('#dropVeil').classList.remove('on');
  if (e.dataTransfer?.files?.length) uploadFiles(e.dataTransfer.files);
});

/* ============ 大图 ============ */

let lbCurrent = null;

function openLightbox(img) {
  lbCurrent = img;
  $('#lbImg').src = img.urls.original;
  $('#lbImg').alt = img.title || '';
  $('#lbTitle').textContent = img.title || '(未命名)';

  const rows = [
    ['尺寸', `${img.width} × ${img.height}`],
    ['体积', fmtBytes(img.bytes)],
    ['格式', img.mimeType || 'image/jpeg'],
    ['上传', fmtDate(img.createdAt)],
    ['原文件名', img.originalFilename || '—'],
  ];
  $('#lbInfo').innerHTML = rows
    .map(([k, v]) => `<dt>${esc(k)}</dt><dd>${esc(v)}</dd>`)
    .join('');

  $('#lbTags').innerHTML = (img.tags || [])
    .map((t) => `<span class="tag" data-tag="${esc(t)}">${esc(t)}</span>`)
    .join('');

  const acts = [];
  acts.push(`<a class="btn" href="/api/images/${img.id}/content?size=original" download>下载原图</a>`);
  acts.push(`<button class="btn" id="lbShareBtn" type="button">生成分享链接</button>`);
  acts.push(`<button class="btn" id="lbToggle" type="button">${img.isPublic ? '设为私有' : '设为公开'}</button>`);
  acts.push(`<button class="btn danger" id="lbDelete" type="button">删除</button>`);
  $('#lbActions').innerHTML = acts.join('');
  $('#lbShare').hidden = true;

  $('#lbShareBtn').onclick = () => shareImage(img);
  $('#lbToggle').onclick = () => toggleVisibility(img);
  $('#lbDelete').onclick = () => deleteImage(img);

  $('#lightbox').hidden = false;
}

function closeLightbox() {
  $('#lightbox').hidden = true;
  $('#lbImg').src = '';
  lbCurrent = null;
}

$('#lbClose').onclick = closeLightbox;
$('#lightbox').addEventListener('click', (e) => {
  if (e.target.id === 'lightbox') closeLightbox();
});
document.addEventListener('keydown', (e) => {
  if (e.key !== 'Escape') return;
  if (!$('#lightbox').hidden) closeLightbox();
  else if (!$('#authModal').hidden) closeAuth();
  else if (!$('#albumModal').hidden) $('#albumModal').hidden = true;
});

async function shareImage(img) {
  const box = $('#lbShare');
  box.hidden = false;
  box.textContent = '生成中…';
  try {
    const data = await api(`/api/images/${img.id}/share`, { method: 'POST' });
    // degraded=true 表示外部短链服务不可用，后端已降级成本地短链。
    const warn = data.degraded
      ? '<div class="warn">外部短链服务不可用，已生成本地链接（仍然能用）</div>'
      : '';
    const abs = new URL(data.url, location.origin).href;
    box.innerHTML = `${warn}<div>分享链接：<code>${esc(abs)}</code></div>
      <div style="margin-top:8px;color:var(--fg-faint)">短码 ${esc(data.code)} · 供应商 ${esc(data.provider)}</div>`;
  } catch (ex) {
    box.innerHTML = `<div class="warn">${esc(ex.message)}</div>`;
  }
}

async function toggleVisibility(img) {
  try {
    const updated = await api(`/api/images/${img.id}/visibility?public=${!img.isPublic}`, {
      method: 'PATCH',
    });
    Object.assign(img, updated);
    toast(updated.isPublic ? '已设为公开' : '已设为私有');
    openLightbox(img);
    route();
  } catch (ex) {
    toast(ex.message, true);
  }
}

async function deleteImage(img) {
  if (!confirm(`删除「${img.title || '这张图'}」？三种尺寸的文件都会一起删掉。`)) return;
  try {
    await api(`/api/images/${img.id}`, { method: 'DELETE' });
    closeLightbox();
    toast('已删除');
    route();
  } catch (ex) {
    toast(ex.message, true);
  }
}

$('#lbTags').addEventListener('click', (e) => {
  const t = e.target.closest('[data-tag]');
  if (!t) return;
  closeLightbox();
  state.tag = t.dataset.tag;
  $('#tagSearch').value = state.tag;
  location.hash = '#/gallery';
  route();
});

/* ============ 侧栏 ============ */

function renderSide() {
  const side = $('#side');
  const blocks = [];

  blocks.push(`<h3>浏览</h3><div class="side-list">
    <a href="#/gallery" class="${state.route.name === 'gallery' ? 'on' : ''}">全部图片</a>
    <a href="#/albums" class="${state.route.name === 'albums' ? 'on' : ''}">我的相册</a>
    <a href="#/public" class="${state.route.name === 'public' ? 'on' : ''}">公开相册</a>
  </div>`);

  if (state.user) {
    const items = state.albums.length
      ? state.albums.map((a) => `
          <a href="#/albums/${a.id}" class="${state.route.name === 'album' && String(state.route.params[0]) === String(a.id) ? 'on' : ''}">
            <span>${esc(a.name)}</span><span class="n">${a.imageCount || 0}</span>
          </a>`).join('')
      : '<div class="side-empty">还没有相册</div>';

    blocks.push(`<h3>我的相册</h3><div class="side-list">${items}</div>
      <button class="btn ghost" id="newAlbumBtn" type="button" style="width:100%">+ 新建相册</button>`);
  }

  side.innerHTML = blocks.join('');
  const nb = $('#newAlbumBtn');
  if (nb) nb.onclick = openAlbumModal;
}

/* ============ 滚动揭示（渐进增强 + 跳屏扫尾） ============ */

/* IntersectionObserver 只在「相交状态变化」时回调。SPA 里整段换 innerHTML 后，
   如果用户按 End / 锚点一次跳过一整屏，被跳过的元素从「下方不相交」直接变成
   「上方不相交」，状态从未变过，回调不会触发，它们会永远停在 opacity:0。
   所以除了观察，还要在滚动时扫一遍：把仍在视口上方的待揭示元素直接标记为已揭示。 */
const revealIO = ('IntersectionObserver' in window && !matchMedia('(prefers-reduced-motion: reduce)').matches)
  ? new IntersectionObserver((entries) => {
      for (const e of entries) {
        if (e.isIntersecting || e.boundingClientRect.bottom < 0) revealIn(e.target);
      }
    }, { rootMargin: '0px 0px -6% 0px', threshold: .05 })
  : null;
const revealPending = new Set();

function revealIn(el) {
  if (!revealPending.has(el)) return;
  el.classList.add('in');
  revealPending.delete(el);
  revealIO.unobserve(el);
}

/** 给 root 内新渲染的 .rv 按文档顺序加 ~45ms 错峰延迟并开始观察。 */
function watchReveals(root) {
  if (!revealIO) return;
  let i = 0;
  for (const el of root.querySelectorAll('.rv:not(.in)')) {
    if (revealPending.has(el)) continue;
    el.style.transitionDelay = Math.min(i++, 8) * 45 + 'ms';
    revealPending.add(el);
    revealIO.observe(el);
  }
}

if (revealIO) {
  document.documentElement.classList.add('js-rv');
  // 视图都是 innerHTML 动态渲染的，用 MutationObserver 统一接管，免得每处渲染都手工调用。
  new MutationObserver(() => watchReveals(document)).observe(document.body, { childList: true, subtree: true });
  let sweepTicking = false;
  window.addEventListener('scroll', () => {
    if (!revealPending.size || sweepTicking) return;
    sweepTicking = true;
    requestAnimationFrame(() => {
      sweepTicking = false;
      for (const el of revealPending) {
        if (el.getBoundingClientRect().bottom < 0) revealIn(el);
      }
    });
  }, { passive: true });
  watchReveals(document);
}

/* ============ 视图 ============ */

function imageCard(img) {
  return `
    <article class="card rv" data-id="${img.id}">
      <a class="card-thumb" data-open="${img.id}" href="javascript:void 0">
        <img src="${esc(img.urls.thumb)}" alt="${esc(img.title || '')}" loading="lazy">
      </a>
      <div class="card-body">
        <p class="card-title">${esc(img.title || '(未命名)')}</p>
        <div class="card-meta">${img.width}×${img.height} · ${fmtBytes(img.bytes)}${img.isPublic ? ' · 公开' : ''}</div>
        ${(img.tags || []).length ? `<div class="tags">${img.tags.map((t) => `<span class="tag" data-tag="${esc(t)}">${esc(t)}</span>`).join('')}</div>` : ''}
      </div>
    </article>`;
}

function albumCard(a) {
  const cover = a.images && a.images.length ? a.images[0].urls.thumb : '';
  return `
    <article class="card album-card rv">
      <a class="card-thumb" href="#/albums/${a.id}">
        ${cover
          ? `<img src="${esc(cover)}" alt="" loading="lazy">`
          : '<div class="album-thumb-empty">空相册</div>'}
      </a>
      <div class="card-body">
        <p class="card-title">${esc(a.name)}</p>
        <div class="card-meta">${a.imageCount || 0} 张${a.isPublic ? ' · 公开' : ''}</div>
        ${a.slug ? `<div class="card-meta">/${esc(a.slug)}</div>` : ''}
      </div>
    </article>`;
}

function emptyBox(title, hint) {
  return `<div class="empty rv"><b>${esc(title)}</b>${esc(hint || '')}</div>`;
}

function bindCards(root) {
  root.addEventListener('click', (e) => {
    const tagEl = e.target.closest('.tag');
    if (tagEl) {
      state.tag = tagEl.dataset.tag;
      $('#tagSearch').value = state.tag;
      if (state.route.name !== 'gallery') location.hash = '#/gallery';
      else route();
      return;
    }
    const open = e.target.closest('[data-open]');
    if (open) {
      const id = Number(open.dataset.open);
      const img = (state._current || []).find((x) => x.id === id);
      if (img) openLightbox(img);
    }
  });
}

/* 当前视图的图片集合，供 lightbox 反查 */
function setCurrent(list) { state._current = list; }

let viewBound = false;

async function viewGallery() {
  const view = $('#view');
  view.innerHTML = '<div class="skeleton"></div>';

  // /api/images 是「我的图片」，需要登录。未登录时**不能**让它抛 401 ——
  // api() 遇 401 会自动弹登录框，一进站就被弹窗盖住整页，体验很糟。
  // 这里显式 silent401 + 自己给空态，用户点了「上传/登录」才弹。
  if (!state.token) {
    view.innerHTML = `
      <div class="view-head rv"><h1>全部图片</h1></div>
      ${emptyBox('登录后查看你的图库', '这是一个私人图库：图片只有你自己看得见，分享出去的链接除外')}`;
    setCurrent([]);
    return;
  }

  const q = state.tag ? `&tag=${encodeURIComponent(state.tag)}` : '';
  let data;
  try {
    data = await api(`/api/images?page=0&size=60${q}`, { silent401: true });
  } catch (ex) {
    if (ex.status === 401) {
      logout(false);
      view.innerHTML = `
        <div class="view-head rv"><h1>全部图片</h1></div>
        ${emptyBox('登录已过期', '请重新登录后再看')}`;
      return;
    }
    throw ex;
  }
  const items = data.items || [];
  setCurrent(items);

  view.innerHTML = `
    <div class="view-head rv">
      <h1>${state.tag ? `标签「${esc(state.tag)}」` : '全部图片'}</h1>
      <span class="sub">${data.total || 0} 张${state.tag ? ' · <a href="#/gallery" id="clearTag" style="color:var(--accent)">清除过滤</a>' : ''}</span>
    </div>
    ${items.length
      ? `<div class="grid">${items.map(imageCard).join('')}</div>`
      : emptyBox(state.tag ? '这个标签下没有图片' : '图库还是空的',
                 '点右上角「上传图片」，或把图片直接拖进来')}`;

  const ct = $('#clearTag');
  if (ct) ct.onclick = (e) => { e.preventDefault(); state.tag = ''; $('#tagSearch').value = ''; route(); };
  if (!viewBound) { bindCards(view); viewBound = true; }
}

async function viewAlbums() {
  const view = $('#view');
  if (!state.token) {
    view.innerHTML = emptyBox('需要登录', '相册是私人的，登录后才看得到') ;
    return;
  }
  await loadAlbums();
  const list = state.albums;
  view.innerHTML = `
    <div class="view-head rv"><h1>我的相册</h1><span class="sub">${list.length} 个</span></div>
    ${list.length
      ? `<div class="grid">${list.map(albumCard).join('')}</div>`
      : emptyBox('还没有相册', '点左边「+ 新建相册」，或直接在侧栏建一个')}`;
}

async function viewAlbum(id) {
  const view = $('#view');
  view.innerHTML = '<div class="skeleton"></div>';
  const a = await api(`/api/albums/${id}`);
  const items = a.images || [];
  setCurrent(items);

  view.innerHTML = `
    <div class="view-head rv">
      <h1>${esc(a.name)}</h1>
      <span class="sub">${a.imageCount || 0} 张${a.isPublic ? ' · <span class="badge-public">公开</span>' : ''}</span>
    </div>
    ${a.description ? `<p style="margin:-6px 0 16px;color:var(--fg-dim)">${esc(a.description)}</p>` : ''}
    ${a.slug ? `<p style="margin:-6px 0 16px;font-size:12.5px;color:var(--fg-faint)">公开地址：#/public/${esc(a.slug)}</p>` : ''}
    ${items.length
      ? `<div class="grid">${items.map(imageCard).join('')}</div>`
      : emptyBox('空相册', '上传图片时可以先传到全部图片，再从这里加进来')}`;
  if (!viewBound) { bindCards(view); viewBound = true; }
}

async function viewPublic() {
  const view = $('#view');
  view.innerHTML = '<div class="skeleton"></div>';
  // 没有「公开相册列表」接口，只能靠已知 slug 直接访问单个；
  // 这里给用户一个输 slug 的入口，比假装有个发现页诚实。
  view.innerHTML = `
    <div class="view-head rv"><h1>公开相册</h1></div>
    <div class="empty rv" style="text-align:left;max-width:520px;margin:0 auto">
      <b>凭链接访问</b>
      <p style="color:var(--fg-dim);margin:10px 0 16px">
        云图库的公开相册是「知道地址就能看」，没有全站发现页。
        把相册的公开地址贴到这里：
      </p>
      <form id="slugForm" style="display:flex;gap:8px">
        <input id="slugInput" placeholder="相册 slug，如 my-trip" style="flex:1;height:36px;padding:0 11px;background:var(--bg-soft);border:1px solid var(--line);border-radius:9px;color:var(--fg);outline:none">
        <button class="btn primary" type="submit">打开</button>
      </form>
      <p id="slugErr" style="color:var(--danger);margin-top:10px" hidden></p>
    </div>`;

  $('#slugForm').onsubmit = async (e) => {
    e.preventDefault();
    const slug = $('#slugInput').value.trim();
    if (!slug) return;
    const err = $('#slugErr');
    err.hidden = true;
    try {
      const a = await api(`/api/public/albums/${encodeURIComponent(slug)}`);
      const items = a.images || [];
      setCurrent(items);
      view.innerHTML = `
        <div class="view-head rv"><h1>${esc(a.name)}</h1><span class="sub">${a.imageCount || 0} 张 · 公开</span></div>
        ${a.description ? `<p style="margin:-6px 0 16px;color:var(--fg-dim)">${esc(a.description)}</p>` : ''}
        ${items.length
          ? `<div class="grid">${items.map(imageCard).join('')}</div>`
          : emptyBox('这个相册还没有图片')}`;
      if (!viewBound) { bindCards(view); viewBound = true; }
    } catch {
      err.textContent = '找不到这个公开相册（未公开或不存在）';
      err.hidden = false;
    }
  };
}

/* ============ 路由 ============ */

function parseHash() {
  const raw = location.hash.replace(/^#/, '') || '/gallery';
  const parts = raw.split('/').filter(Boolean);
  // URL 里是编码过的（%E9%A3%8E），比较时必须先解码，
  // 否则拿编码值去和中文比永远不会相等 —— 页面会一直停在骨架屏。
  const params = parts.slice(1).map((s) => {
    try { return decodeURIComponent(s); } catch { return s; }
  });
  return { name: parts[0] || 'gallery', params };
}

async function route() {
  state.route = parseHash();
  $$('.nav a').forEach((a) => a.classList.toggle('on', a.dataset.nav === state.route.name));
  renderSide();

  try {
    switch (state.route.name) {
      case 'albums':
        await viewAlbums();
        break;
      case 'album':
        await viewAlbum(state.route.params[0]);
        break;
      case 'public':
        await viewPublic();
        break;
      default:
        await viewGallery();
    }
  } catch (ex) {
    $('#view').innerHTML = emptyBox('加载失败', ex.message || '未知错误');
  }
}

window.addEventListener('hashchange', route);

$('#tagSearch').addEventListener('keydown', (e) => {
  if (e.key !== 'Enter') return;
  state.tag = e.target.value.trim();
  if (state.route.name !== 'gallery') location.hash = '#/gallery';
  else route();
});

/* ============ 启动 ============ */

(async function boot() {
  await restoreSession();
  applyUser();
  await loadAlbums();
  if (!location.hash) location.hash = '#/gallery';
  route();
})();
