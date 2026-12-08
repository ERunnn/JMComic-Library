'use strict';

const $ = (s) => document.querySelector(s);

const state = {
  albums: [],
  filter: '',
  sort: 'recent',
  view: 'library',
  rank: 'month',
  disc: {                 // 发现页筛选状态
    tab: 'browse',        // browse | jobs（下载队列已并入发现页）
    category: 'all',
    order: 'mv',
    time: 'm',
    q: '',
    page: 1,
    items: [],
    hasMore: false,
    loading: false,
    loaded: false,        // 数据是否已拉取过（用于切换时免重复请求）
  },
  libLoaded: false,  // 书库列表是否已拉取（发现页判断「已在书库」要用）
  detail: null,      // 当前详情
  reader: null,      // { uid, title, chapters, ci, pi, fit, mode }
  jobTimer: null,
  follow: { items: {}, updates: 0, loaded: false },  // 追更列表
  ctxTarget: null,   // 右键菜单当前指向的本子
};

/* ---------------- 界面偏好（ui.json，改完立刻生效） ---------------- */
const UI_DEFAULT = {
  theme: 'dark',        // dark | light
  cover: 'md',          // sm | md | lg
  badges: true,         // 封面右下角的页数角标
  fit: 'height',        // 阅读器默认适应：height | width | origin
  reader_mode: 'page',  // 阅读模式：page 翻页 | scroll 滚动
  page_pad: 0,          // 阅读器留白（px）
  preload: 2,           // 预加载页数
  resume: false,        // 点卡片直接续读
  confirm_delete: true, // 删除前确认
  auto_check: true,     // 启动时自动检查追更
  auto_download: true,  // 检查到新章节自动下载
};
let ui = { ...UI_DEFAULT };

const COVER_MIN = { sm: '126px', md: '158px', lg: '196px' };

async function loadUI() {
  try {
    const r = await api('/api/ui');
    ui = { ...UI_DEFAULT, ...(r.ui || {}) };
  } catch (_) {
    /* 服务端还没起来时先吃默认值 */
  }
  applyUI();
}

function applyUI() {
  document.documentElement.dataset.theme = ui.theme === 'light' ? 'light' : 'dark';
  const st = document.documentElement.style;
  st.setProperty('--card-min', COVER_MIN[ui.cover] || COVER_MIN.md);
  st.setProperty('--page-pad', (Number(ui.page_pad) || 0) + 'px');
  document.body.classList.toggle('no-badges', !ui.badges);
}

async function saveUI(patch) {
  ui = { ...ui, ...patch };
  applyUI();
  if (state.view === 'library' && state.libLoaded) renderLibrary();
  try {
    const r = await api('/api/ui', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(ui),
    });
    if (r && r.ui) { ui = { ...UI_DEFAULT, ...r.ui }; applyUI(); }
  } catch (e) {
    toast('保存失败：' + e.message);
  }
}

/* ---------------- 基础工具 ---------------- */
async function api(path, opts) {
  const res = await fetch(path, opts);
  if (!res.ok) {
    let msg = res.statusText;
    try { msg = (await res.json()).error || msg; } catch (_) {}
    throw new Error(msg);
  }
  return res.json();
}

let toastTimer = null;
function toast(msg) {
  const el = $('#toast');
  el.textContent = msg;
  el.classList.add('show');
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => el.classList.remove('show'), 2200);
}

const esc = (s) => String(s).replace(/[&<>"']/g, (c) => (
  { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]
));

// 自己画确认框：WebView 里原生 confirm 表现不一致
function askConfirm(msg) {
  return new Promise((resolve) => {
    const m = $('#modal');
    $('#modal-msg').textContent = msg;
    m.classList.remove('hidden');
    const done = (v) => {
      m.classList.add('hidden');
      $('#modal-ok').onclick = null;
      $('#modal-cancel').onclick = null;
      resolve(v);
    };
    $('#modal-ok').onclick = () => done(true);
    $('#modal-cancel').onclick = () => done(false);
  });
}

function fmtSize(n) {
  return n >= 10000 ? (n / 10000).toFixed(1) + ' 万' : String(n);
}

/* ---------------- 书库右键菜单 ---------------- */
function showCtxMenu(x, y, album) {
  const menu = $('#ctx-menu');
  state.ctxTarget = album;
  menu.classList.remove('hidden');
  // 先显示再量尺寸，避免菜单超出窗口
  const r = menu.getBoundingClientRect();
  menu.style.left = Math.max(6, Math.min(x, window.innerWidth - r.width - 8)) + 'px';
  menu.style.top = Math.max(6, Math.min(y, window.innerHeight - r.height - 8)) + 'px';
}

function hideCtxMenu() {
  $('#ctx-menu').classList.add('hidden');
  state.ctxTarget = null;
}

async function copyText(text) {
  try {
    await navigator.clipboard.writeText(text);
    return true;
  } catch (_) {
    // WebView 里 clipboard API 可能被禁，退回 textarea
    const ta = document.createElement('textarea');
    ta.value = text;
    ta.style.cssText = 'position:fixed;opacity:0;left:-9999px';
    document.body.appendChild(ta);
    ta.select();
    let ok = false;
    try { ok = document.execCommand('copy'); } catch (_) {}
    ta.remove();
    return ok;
  }
}

async function deleteAlbum(album) {
  if (ui.confirm_delete) {
    const ok = await askConfirm(
      `删除《${album.title}》？\n\n会移到系统回收站，需要时可以从回收站还原。`
    );
    if (!ok) return;
  }
  try {
    await api('/api/album/delete', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ uid: album.uid }),
    });
    toast('已移到回收站');
    await loadLibrary();
    // 正在看这本就退回书库
    if (state.detail && state.detail.uid === album.uid) setHash('#/library');
  } catch (e) {
    toast('删除失败：' + e.message);
  }
}

async function revealAlbum(album) {
  try {
    await api('/api/album/reveal', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ uid: album.uid }),
    });
  } catch (e) {
    toast('打开失败：' + e.message);
  }
}

// 菜单项点击
$('#ctx-menu').addEventListener('click', async (e) => {
  const btn = e.target.closest('.ctx-item');
  if (!btn) return;
  const album = state.ctxTarget;
  const act = btn.dataset.act;
  hideCtxMenu();
  if (!album) return;
  if (act === 'reveal') return revealAlbum(album);
  if (act === 'copy') {
    const ok = await copyText(album.path || album.title);
    toast(ok ? '路径已复制' : '复制失败');
    return;
  }
  if (act === 'delete') return deleteAlbum(album);
});

// 点别处 / Esc / 滚动 都关掉菜单
document.addEventListener('click', (e) => {
  if (!$('#ctx-menu').classList.contains('hidden') && !e.target.closest('#ctx-menu')) hideCtxMenu();
});
document.addEventListener('keydown', (e) => {
  if (e.key === 'Escape') hideCtxMenu();
});
window.addEventListener('resize', hideCtxMenu);
window.addEventListener('scroll', hideCtxMenu, true);

/* ---------------- 路由 ---------------- */
// #/library  #/discover  #/discover/jobs  #/album/<uid>  #/read/<uid>/<ci>/<pi>
function setHash(h) {
  if (location.hash === h) return;
  history.replaceState(null, '', h);
}

/* 顶栏返回：只在详情类页面上出现 */
function setBack(on) {
  const b = $('#btn-up');
  if (b) b.classList.toggle('on', !!on);
}

function goBack() {
  const to = state.returnTo || 'library';
  state.detail = null;
  state.remote = null;
  if (to === 'discover') {
    setHash('#/discover');
    switchView('discover', true);
  } else {
    setHash('#/library');
    switchView('library', true);
  }
}

function parseHash() {
  return location.hash.replace(/^#\/?/, '').split('/');
}

async function route() {
  const p = parseHash();
  if (p[0] === 'album' && p[1]) return openDetail(decodeURIComponent(p[1]), true);
  if (p[0] === 'read' && p[1]) {
    return openReader(decodeURIComponent(p[1]), +p[2] || 0, +p[3] || 0, true);
  }
  if (p[0] === 'discover') {
    if (p[1]) return openRemote(p[1], true);
    return switchView('discover', true);
  }
  if (p[0] === 'downloads') return switchView('downloads', true);
  if (p[0] === 'follow') return switchView('library', true);   // 追更已并入书库封面
  if (p[0] === 'settings') return switchView('settings', true);
  return switchView('library', true);
}

/* ---------------- 设置 ---------------- */
async function pickFolder(current) {
  const bridge = window.pywebview && window.pywebview.api;
  if (!bridge || typeof bridge.pick_folder !== 'function') {
    toast('选目录只能在程序窗口里用，直接粘贴路径也行');
    return '';
  }
  try {
    return (await bridge.pick_folder(current || '')) || '';
  } catch (e) {
    toast('打开选择框失败：' + e.message);
    return '';
  }
}

const SETTINGS_FALLBACK = {
  proxy: 'http://127.0.0.1:7890',
  thread_photo: 4,
  thread_image: 8,
  image_suffix: '.png',
  retry_times: 3,
  zip_after: true,
};

async function renderSettings() {
  $('#page-title').textContent = '设置';
  $('#search-wrap').classList.add('hidden');
  document.querySelector('#sort').classList.add('hidden');
  const view = $('#view');
  view.innerHTML = `<div class="settings"><div class="set-loading">读取配置…</div></div>`;

  let data;
  try {
    data = await api('/api/settings');
  } catch (e) {
    view.innerHTML = `<div class="empty"><h2>读取配置失败</h2><p>${esc(e.message)}</p></div>`;
    return;
  }
  const s = data.settings || {};
  const sfx = s.image_suffix || '';

  // 三选一用分段控件，改一下立刻存
  const seg = (name, opts, cur) => `<div class="seg" data-seg="${name}">`
    + opts.map(([v, t]) => `<button data-val="${v}" class="${String(cur) === String(v) ? 'on' : ''}">${t}</button>`).join('')
    + '</div>';

  view.innerHTML = `
    <div class="settings">

      <section class="set-group">
        <h3><span class="dot"></span>外观</h3>
        <div class="set-row">
          <label>主题</label>
          ${seg('theme', [['dark', '深色'], ['light', '浅色']], ui.theme)}
          <span class="hint">只换界面里的颜色</span>
        </div>
        <div class="set-row">
          <label>封面大小</label>
          ${seg('cover', [['sm', '小'], ['md', '中'], ['lg', '大']], ui.cover)}
        </div>
        <div class="set-row">
          <label>页数角标</label>
          <label class="switch"><input type="checkbox" data-ui="badges" ${ui.badges ? 'checked' : ''}><span class="switch-track"></span></label>
          <span class="hint">封面右下角的 168P</span>
        </div>
        <div class="set-note">窗口边框固定是黑色，不跟随系统主题——深色界面在夜里不发灰。</div>
      </section>

      <section class="set-group">
        <h3><span class="dot"></span>阅读</h3>
        <div class="set-row">
          <label>默认适应</label>
          ${seg('fit', [['height', '适高'], ['width', '适宽'], ['origin', '原图']], ui.fit)}
          <span class="hint">阅读器里按 F 仍可临时切换</span>
        </div>
        <div class="set-row">
          <label>阅读模式</label>
          ${seg('reader_mode', [['page', '翻页'], ['scroll', '滚动']], ui.reader_mode)}
          <span class="hint">阅读器里按 M 切换</span>
        </div>
        <div class="set-row">
          <label>页面留白</label>
          ${seg('page_pad', [[0, '无'], [16, '16'], [32, '32']], ui.page_pad)}
        </div>
        <div class="set-row">
          <label>预加载</label>
          ${seg('preload', [[1, '1 页'], [2, '2 页'], [4, '4 页']], ui.preload)}
          <span class="hint">往后多抓几页，翻页更顺</span>
        </div>
        <div class="set-row">
          <label>点卡片直接续读</label>
          <label class="switch"><input type="checkbox" data-ui="resume" ${ui.resume ? 'checked' : ''}><span class="switch-track"></span></label>
          <span class="hint">跳过详情，回到上次那一页</span>
        </div>
      </section>

      <section class="set-group">
        <h3><span class="dot"></span>书库</h3>
        <div class="set-row">
          <label for="set-library">书库目录</label>
          <input id="set-library" type="text" value="${esc(s.library || '')}" spellcheck="false">
          <button class="btn ghost" id="set-library-browse" type="button">浏览</button>
        </div>
        <div class="set-row">
          <label>删除前确认</label>
          <label class="switch"><input type="checkbox" data-ui="confirm_delete" ${ui.confirm_delete ? 'checked' : ''}><span class="switch-track"></span></label>
        </div>
        <div class="set-row">
          <label>启动时检查追更</label>
          <label class="switch"><input type="checkbox" data-ui="auto_check" ${ui.auto_check ? 'checked' : ''}><span class="switch-track"></span></label>
        </div>
        <div class="set-row">
          <label>有新章节自动下载</label>
          <label class="switch"><input type="checkbox" data-ui="auto_download" ${ui.auto_download ? 'checked' : ''}><span class="switch-track"></span></label>
        </div>
      </section>

      <section class="set-group">
        <h3><span class="dot"></span>网络</h3>
        <div class="set-row">
          <label for="set-proxy-on">使用代理</label>
          <label class="switch">
            <input type="checkbox" id="set-proxy-on" ${s.proxy_enabled ? 'checked' : ''}>
            <span class="switch-track"></span>
          </label>
        </div>
        <div class="set-row">
          <label for="set-proxy">代理地址</label>
          <input id="set-proxy" type="text" value="${esc(s.proxy || SETTINGS_FALLBACK.proxy)}" spellcheck="false">
          <button class="btn ghost" id="set-probe">测试</button>
        </div>
      </section>

      <section class="set-group">
        <h3><span class="dot"></span>连接</h3>
        <div class="set-row set-col">
          <label for="set-domains">API 域名（留空用内置）</label>
          <textarea id="set-domains" rows="3" spellcheck="false"
            placeholder="每行一个域名">${esc((s.api_domains || []).join('\n'))}</textarea>
        </div>
        <div class="set-row set-col">
          <label>当前生效</label>
          <div class="dom-list">${(data.effective_domains || [])
            .map((d) => `<code>${esc(d)}</code>`).join('') || '<span class="dim">—</span>'}</div>
        </div>
      </section>

      <section class="set-group">
        <h3><span class="dot"></span>下载</h3>
        <div class="set-row">
          <label for="set-tphoto">章节并发</label>
          <input id="set-tphoto" type="number" min="1" max="16" value="${s.thread_photo}">
        </div>
        <div class="set-row">
          <label for="set-timage">图片并发</label>
          <input id="set-timage" type="number" min="1" max="32" value="${s.thread_image}">
        </div>
        <div class="set-row">
          <label for="set-suffix">图片格式</label>
          <select id="set-suffix">
            <option value="" ${sfx === '' ? 'selected' : ''}>保留原格式</option>
            <option value=".png" ${sfx === '.png' ? 'selected' : ''}>PNG</option>
            <option value=".jpg" ${sfx === '.jpg' ? 'selected' : ''}>JPG</option>
          </select>
        </div>
        <div class="set-row">
          <label for="set-retry">失败重试</label>
          <input id="set-retry" type="number" min="1" max="10" value="${s.retry_times}">
        </div>
        <div class="set-row">
          <label for="set-zip">下载完成后打包 zip</label>
          <label class="switch">
            <input type="checkbox" id="set-zip" ${s.zip_after ? 'checked' : ''}>
            <span class="switch-track"></span>
          </label>
        </div>
      </section>

      <section class="set-group">
        <h3><span class="dot"></span>缓存</h3>
        <div class="set-row">
          <label>缩略图缓存</label>
          <span class="hint" id="cache-size">读取中…</span>
          <button class="btn ghost" id="set-clear-cache">清空</button>
        </div>
        <div class="set-note">清掉只是重新生成缩略图，不影响已下载的书。</div>
      </section>

      <div class="set-actions">
        <button class="btn ghost" id="set-open">打开配置文件</button>
        <button class="btn ghost" id="set-reset">恢复默认</button>
        <button class="btn" id="set-save">保存</button>
      </div>
    </div>`;

  /* —— 界面偏好：点了就存 —— */
  view.querySelectorAll('.seg').forEach((box) => {
    box.addEventListener('click', (e) => {
      const btn = e.target.closest('button[data-val]');
      if (!btn) return;
      box.querySelectorAll('button').forEach((b) => b.classList.toggle('on', b === btn));
      const key = box.dataset.seg;
      const raw = btn.dataset.val;
      const val = /^\d+$/.test(raw) ? +raw : raw;
      saveUI({ [key]: val });
    });
  });
  view.querySelectorAll('[data-ui]').forEach((el) => {
    el.addEventListener('change', () => {
      const key = el.dataset.ui;
      saveUI({ [key]: el.type === 'checkbox' ? el.checked : el.value });
    });
  });

  /* —— 书库目录：原生选目录 —— */
  $('#set-library-browse').addEventListener('click', async () => {
    const input = $('#set-library');
    const picked = await pickFolder(input.value.trim());
    if (picked) {
      input.value = picked;
      input.dispatchEvent(new Event('change'));
    }
  });

  /* —— 缓存 —— */
  const cacheEl = $('#cache-size');
  try {
    const c = await api('/api/cache');
    cacheEl.textContent = c.files ? `${c.files} 张 · ${fmtSize(c.bytes)}` : '空的';
  } catch (_) {
    cacheEl.textContent = '读不到';
  }
  $('#set-clear-cache').addEventListener('click', async (ev) => {
    const btn = ev.currentTarget;
    if (!(await askConfirm('清空缩略图缓存？下次打开会重新生成。'))) return;
    btn.disabled = true;
    try {
      const r = await api('/api/cache', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: '{}',
      });
      cacheEl.textContent = '空的';
      toast(`已清空 ${r.files || 0} 张`);
    } catch (e) {
      toast('清空失败：' + e.message);
    } finally {
      btn.disabled = false;
    }
  });

  /* —— jmcomic 配置 —— */
  const proxyOn = $('#set-proxy-on');
  const proxyInput = $('#set-proxy');
  const syncProxy = () => { proxyInput.disabled = !proxyOn.checked; };
  proxyOn.addEventListener('change', syncProxy);
  syncProxy();

  $('#set-probe').addEventListener('click', async (ev) => {
    const btn = ev.currentTarget;
    const proxy = proxyInput.value.trim();
    if (!proxy) return toast('代理地址为空');
    btn.disabled = true;
    btn.textContent = '测试中…';
    try {
      const r = await api('/api/settings/probe', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ proxy }),
      });
      toast(r.ok ? '代理可用' : '连不通：' + r.detail);
    } catch (err) {
      toast('测试失败：' + err.message);
    } finally {
      btn.disabled = false;
      btn.textContent = '测试';
    }
  });

  $('#set-open').addEventListener('click', async () => {
    try {
      await api('/api/settings/open', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: '{}',
      });
    } catch (e) {
      toast('打开失败：' + e.message);
    }
  });

  $('#set-reset').addEventListener('click', async () => {
    const ok = await askConfirm('恢复默认设置？书库目录保持不变。');
    if (!ok) return;
    proxyOn.checked = true;
    proxyInput.value = SETTINGS_FALLBACK.proxy;
    $('#set-tphoto').value = SETTINGS_FALLBACK.thread_photo;
    $('#set-timage').value = SETTINGS_FALLBACK.thread_image;
    $('#set-suffix').value = SETTINGS_FALLBACK.image_suffix;
    $('#set-retry').value = SETTINGS_FALLBACK.retry_times;
    $('#set-zip').checked = SETTINGS_FALLBACK.zip_after;
    syncProxy();
    toast('已恢复默认，点保存生效');
  });

  $('#set-save').addEventListener('click', async (ev) => {
    const btn = ev.currentTarget;
    const body = {
      library: $('#set-library').value.trim(),
      proxy_enabled: proxyOn.checked,
      proxy: proxyInput.value.trim(),
      thread_photo: +$('#set-tphoto').value,
      thread_image: +$('#set-timage').value,
      image_suffix: $('#set-suffix').value,
      retry_times: +$('#set-retry').value,
      zip_after: $('#set-zip').checked,
      api_domains: ($('#set-domains').value || '')
        .split('\n').map((x) => x.trim()).filter(Boolean),
    };
    btn.disabled = true;
    btn.textContent = '保存中…';
    try {
      await api('/api/settings', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(body),
      });
      state.libLoaded = false;
      toast('已保存');
    } catch (err) {
      toast('保存失败：' + err.message);
    } finally {
      btn.disabled = false;
      btn.textContent = '保存';
    }
  });
}

/* ---------------- 追更 ---------------- */
async function loadFollow() {
  try {
    const r = await api('/api/follow');
    const map = {};
    (r.items || []).forEach((i) => { map[i.album_id] = i; });
    state.follow = { items: map, updates: r.updates || 0, loaded: true };
  } catch (_) {
    state.follow.loaded = true;
  }
  renderFollowBadge();
}

function renderFollowBadge() {
  const n = state.follow.updates || 0;
  const badge = $('#follow-badge');
  if (!badge) return;
  badge.classList.toggle('hidden', n === 0);
  badge.textContent = n || '';
}

function followRow(it) {
  const n = it.new_chapters || 0;
  const ts = n && it.updated
    ? relTime(it.updated)
    : (it.checked ? '检查于 ' + relTime(it.checked) : '未检查');
  // 已在书库的用本地封面，快且不依赖网络
  const local = state.albums.find((a) => a.album_id === String(it.album_id));
  const cover = local
    ? `/api/cover/${local.uid}?w=120`
    : `/api/discover/cover/${esc(it.album_id)}`;
  return `
    <div class="follow-row" data-aid="${esc(it.album_id)}">
      <div class="follow-cover">
        <img loading="lazy" src="${cover}" alt=""
             onerror="this.style.display='none'">
      </div>
      <div class="follow-info">
        <div class="follow-title" title="${esc(it.title)}">${esc(it.title || ('JM' + it.album_id))}</div>
        <div class="follow-sub">
          <span>JM${esc(it.album_id)}</span>
          ${n ? `<span class="upd">+${n} 新章节</span>` : ''}
          <span class="dim">${ts}</span>
        </div>
      </div>
      <button class="btn ghost follow-x" data-unfollow="${esc(it.album_id)}">取消</button>
    </div>`;
}

async function renderFollow() {
  $('#page-title').textContent = '追更';
  $('#search-wrap').classList.add('hidden');
  document.querySelector('#sort').classList.add('hidden');
  const view = $('#view');

  if (!state.follow.loaded) await loadFollow();
  // 拿本地封面用，失败也不影响列表
  await ensureLibrary().catch(() => {});
  const items = Object.values(state.follow.items)
    .sort((a, b) => (b.updated || 0) - (a.updated || 0) || (b.added || 0) - (a.added || 0));
  const upd = state.follow.updates || 0;

  view.innerHTML = `
    <div class="follow">
      <div class="follow-head">
        <span class="follow-count">${items.length} 本追更${upd ? ` · ${upd} 本有更新` : ''}</span>
        <span class="spacer"></span>
        <button class="btn ghost" id="follow-check">检查更新</button>
      </div>
      ${items.length
        ? `<div class="follow-list">${items.map(followRow).join('')}</div>`
        : `<div class="empty" style="height:auto;padding:60px 0"><p>还没有追更的本子</p><p class="dim">在详情页点「追更」就会出现在这里</p></div>`}
    </div>`;

  const btn = $('#follow-check');
  if (btn) {
    btn.addEventListener('click', async () => {
      btn.disabled = true;
      btn.textContent = '检查中…';
      try {
        const r = await api('/api/follow/check', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: '{}',
        });
        const map = {};
        (r.items || []).forEach((i) => { map[i.album_id] = i; });
        state.follow.items = map;
        state.follow.updates = r.updates || 0;
        renderFollowBadge();
        toast(r.checked ? `已检查 ${r.checked} 本` : '没有可检查的');
        renderFollow();
      } catch (e) {
        toast('检查失败：' + e.message);
        btn.disabled = false;
        btn.textContent = '检查更新';
      }
    });
  }

  view.querySelectorAll('.follow-row').forEach((el) => {
    el.addEventListener('click', (ev) => {
      if (ev.target.closest('[data-unfollow]')) return;
      openRemote(el.dataset.aid);
    });
  });
  view.querySelectorAll('[data-unfollow]').forEach((el) => {
    el.addEventListener('click', async (ev) => {
      ev.stopPropagation();
      try {
        await api('/api/follow/toggle', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ album_id: el.dataset.unfollow }),
        });
        delete state.follow.items[el.dataset.unfollow];
        toast('已取消追更');
        renderFollowBadge();
        renderFollow();
      } catch (e) {
        toast('失败：' + e.message);
      }
    });
  });
}

async function checkFollowManual(btn) {
  const label = btn ? btn.textContent : '';
  if (btn) { btn.disabled = true; btn.textContent = '检查中…'; }
  try {
    const r = await api('/api/follow/check', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: '{}',
    });
    const map = {};
    (r.items || []).forEach((i) => { map[i.album_id] = i; });
    state.follow.items = map;
    state.follow.updates = r.updates || 0;
    if (state.view === 'library') renderLibrary();
    const upd = r.updates || 0;
    toast(upd ? `${upd} 本有新章节` : `已检查 ${r.checked} 本，暂无更新`);
  } catch (e) {
    toast('检查失败：' + e.message);
    if (btn) { btn.disabled = false; btn.textContent = label; }
  }
}

// 启动后自动检查，有新章节直接排进下载队列
async function autoCheckFollow() {
  if (!ui.auto_check) return;
  if (!Object.keys(state.follow.items).length) return;
  try {
    const r = await api('/api/follow/auto', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ download: !!ui.auto_download }),
    });
    const map = {};
    (r.items || []).forEach((i) => { map[i.album_id] = i; });
    state.follow.items = map;
    state.follow.updates = r.updates || 0;

    const queued = r.queued || [];
    if (queued.length) {
      toast(`${queued.length} 本有新章节，已加入下载队列`);
      lastJobSig = null;
      refreshJobs();
      if (state.view === 'library') renderLibrary();
    } else if ((r.updates || 0) > 0) {
      toast(`${r.updates} 本有新章节`);
      if (state.view === 'library') renderLibrary();
    }
  } catch (_) {
    /* 启动时静默失败，不打扰 */
  }
}

/* ---------------- 书库 ---------------- */
async function ensureLibrary(force) {
  if (state.libLoaded && !force) return;
  const data = await api('/api/library');
  state.albums = data.albums;
  state.libLoaded = true;
}

async function loadLibrary() {
  if (!state.libLoaded) {
    $('#view').innerHTML = `<div class="grid">${skeletonCards(12)}</div>`;
  }
  await ensureLibrary(true);
  renderLibrary();
}

function visibleAlbums() {
  let list = state.albums.slice();
  const q = state.filter.trim().toLowerCase();
  if (q) {
    list = list.filter((a) =>
      a.title.toLowerCase().includes(q) || a.album_id.includes(q));
  }
  if (state.sort === 'title') {
    list.sort((a, b) => a.title.localeCompare(b.title, 'zh-CN'));
  } else if (state.sort === 'chapters') {
    list.sort((a, b) => b.chapter_count - a.chapter_count);
  } else {
    list.sort((a, b) => b.mtime - a.mtime);
  }
  return list;
}

function renderLibrary() {
  $('#page-title').textContent = '书库';
  $('#search-wrap').classList.remove('hidden');
  document.querySelector('#sort').classList.remove('hidden');
  const view = $('#view');
  const list = visibleAlbums();

  if (state.albums.length === 0) {
    view.innerHTML = `<div class="empty"><h2>书库还是空的</h2></div>`;
    return;
  }

  if (list.length === 0) {
    view.innerHTML = `<div class="empty"><h2>没有匹配的结果</h2><p>换个关键词试试</p></div>`;
    return;
  }

  view.innerHTML = `<div class="grid">${list.map((a) => {
    const f = a.album_id ? state.follow.items[a.album_id] : null;
    const upd = f ? (f.new_chapters || 0) : 0;
    return `
    <div class="card" data-uid="${a.uid}">
      <div class="card-cover">
        <div class="ph">无封面</div>
        <img loading="lazy" src="/api/cover/${a.uid}?w=320" alt=""
             onload="this.classList.add('loaded')"
             onerror="this.style.display='none'">
        <span class="card-badge">${a.page_count}P</span>
        ${upd ? `<span class="card-upd" title="${upd} 个新章节">${upd > 99 ? '99+' : upd}</span>` : ''}
        ${f ? `<span class="card-follow" title="已追更"><svg viewBox="0 0 24 24"><path d="M5 13l4 4L19 7" fill="none" stroke="currentColor" stroke-width="2.6" stroke-linecap="round" stroke-linejoin="round"/></svg></span>` : ''}
      </div>
      <div class="card-title" title="${esc(a.title)}">${esc(a.title)}</div>
      <div class="card-sub">${a.chapter_count} 章${a.album_id ? ' · JM' + a.album_id : ''}</div>
    </div>`;
  }).join('')}</div>`;

  // 有追更项时给一个手动检查入口
  if (Object.keys(state.follow.items).length) {
    view.insertAdjacentHTML('afterbegin',
      `<div class="lib-tools"><button class="btn ghost" id="lib-check">检查更新</button></div>`);
    const cb = $('#lib-check');
    if (cb) cb.addEventListener('click', () => checkFollowManual(cb));
  }

  view.querySelectorAll('.card').forEach((el) => {
    el.addEventListener('click', () => openDetail(el.dataset.uid));
    el.addEventListener('contextmenu', (e) => {
      e.preventDefault();
      const album = state.albums.find((a) => a.uid === el.dataset.uid);
      if (album) showCtxMenu(e.clientX, e.clientY, album);
    });
  });
}

/* ---------------- 详情 ---------------- */
async function openDetail(uid, silent) {
  // 设置里开了「点卡片直接续读」，且有进度，就直接进阅读器
  if (ui.resume && !silent) {
    const pos = loadPos(uid);
    if (pos && typeof pos.c === 'number') {
      return openReader(uid, pos.c, pos.p || 0);
    }
  }
  try {
    const album = await api('/api/album/' + uid);
    state.detail = album;
    if (!silent) setHash('#/album/' + uid);
    renderDetail(album);
  } catch (e) {
    toast('打不开：' + e.message);
  }
}

function renderDetail(album) {
  $('#page-title').textContent = '详情';
  state.returnTo = 'library';
  setBack(true);
  $('#search-wrap').classList.add('hidden');
  document.querySelector('#sort').classList.add('hidden');
  const view = $('#view');
  const pos = loadPos(album.uid);
  const hasId = !!album.album_id;
  const following = hasId && !!state.follow.items[album.album_id];

  view.innerHTML = `
    <div class="detail">
      <div class="detail-cover">
        <img src="/api/cover/${album.uid}?w=420" alt="">
      </div>
      <div class="detail-meta">
        <h2>${esc(album.title)}</h2>
        <div class="detail-tags">
          ${album.album_id ? `<span class="tag">JM${album.album_id}</span>` : ''}
          <span class="tag">${album.chapters.length} 章</span>
          <span class="tag">${album.page_count} 页</span>
          <span class="tag" id="detail-size">统计中…</span>
        </div>
        <div class="detail-actions">
          <button class="btn" id="btn-read">${pos ? `继续阅读（第 ${pos.c + 1} 章 ${pos.p + 1} 页）` : '从头开始读'}</button>
          ${hasId ? `<button class="btn ghost" id="btn-follow">${following ? '已追更' : '追更'}</button>` : ''}
          <button class="btn ghost" id="btn-back">返回书库</button>
        </div>
        <div class="chapter-head">章节</div>
        <div class="chapters">
          ${album.chapters.map((c, i) => `
            <div class="chapter-row" data-ci="${i}">
              <span class="cname">${esc(c.name)}</span>
              <span class="pages">${c.pages} 页</span>
            </div>`).join('')}
        </div>
      </div>
    </div>
    ${hasId ? `
    <section class="related-wrap">
      <div class="related-head">
        <h3>类似本子</h3>
        <span class="related-src" id="related-src"></span>
      </div>
      <div class="grid related-grid" id="related-grid">${skeletonCards(4)}</div>
    </section>` : ''}`;

  $('#btn-read').addEventListener('click', () => {
    const p = loadPos(album.uid) || { c: 0, p: 0 };
    openReader(album.uid, p.c, p.p);
  });
  $('#btn-back').addEventListener('click', goBack);
  view.querySelectorAll('.chapter-row').forEach((el) => {
    el.addEventListener('click', () => openReader(album.uid, +el.dataset.ci, 0));
  });

  // 文件大小：递归统计要时间，异步补
  api('/api/album/size/' + album.uid)
    .then((r) => {
      const el = $('#detail-size');
      if (el) el.textContent = r.human;
    })
    .catch(() => {
      const el = $('#detail-size');
      if (el) el.textContent = '—';
    });

  const fb = $('#btn-follow');
  if (fb) {
    fb.addEventListener('click', async () => {
      fb.disabled = true;
      try {
        const r = await api('/api/follow/toggle', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({
            album_id: album.album_id,
            title: album.title,
            chapters: album.chapters.length,
          }),
        });
        if (r.following) {
          state.follow.items[album.album_id] = r.item;
          fb.textContent = '已追更';
          toast('已加入追更');
        } else {
          delete state.follow.items[album.album_id];
          fb.textContent = '追更';
          toast('已取消追更');
        }
        renderFollowBadge();
      } catch (e) {
        toast('操作失败：' + e.message);
      } finally {
        fb.disabled = false;
      }
    });
  }

  if (hasId) loadRelated(album.album_id);
}

async function loadRelated(albumId) {
  const grid = $('#related-grid');
  if (!grid) return;
  try {
    const r = await api('/api/related/' + albumId);
    if (!$('#related-grid')) return;   // 已经切走了
    const src = $('#related-src');
    if (src) src.textContent = r.source || '';
    if (!r.items.length) {
      grid.innerHTML = `<div class="empty" style="grid-column:1/-1"><p>没找到类似的本子</p></div>`;
      return;
    }
    grid.innerHTML = r.items.map((it) => `
      <div class="card rel-card" data-aid="${esc(it.id)}">
        <div class="card-cover">
          <div class="ph">无封面</div>
          <img loading="lazy" src="/api/discover/cover/${esc(it.id)}" alt=""
               onload="this.classList.add('loaded')"
               onerror="this.style.display='none'">
        </div>
        <div class="card-title" title="${esc(it.title)}">${esc(it.title)}</div>
        <div class="card-sub">${esc(it.author || '—')}</div>
      </div>`).join('');
    grid.querySelectorAll('.rel-card').forEach((el) => {
      el.addEventListener('click', () => openRemote(el.dataset.aid));
    });
  } catch (e) {
    grid.innerHTML = `<div class="empty" style="grid-column:1/-1"><p>推荐加载失败</p></div>`;
  }
}

/* ---------------- 阅读位置记忆 ---------------- */
function posKey(uid) { return 'jmlib:pos:' + uid; }
function loadPos(uid) {
  try { return JSON.parse(localStorage.getItem(posKey(uid))); } catch (_) { return null; }
}
function savePos(uid, c, p) {
  try { localStorage.setItem(posKey(uid), JSON.stringify({ c, p })); } catch (_) {}
}

/* ---------------- 阅读器 ---------------- */
async function openReader(uid, ci, pi, silent) {
  let album;
  try {
    album = await api('/api/album/' + uid);
  } catch (e) {
    return toast('打开失败：' + e.message);
  }
  if (!album.chapters.length) return toast('这本没有可读的章节');

  ci = Math.min(Math.max(0, ci || 0), album.chapters.length - 1);
  pi = Math.min(Math.max(0, pi || 0), album.chapters[ci].pages - 1);

  state.reader = {
    uid, title: album.title, chapters: album.chapters,
    ci, pi, fit: localStorage.getItem('jmlib:fit') || ui.fit || 'height',
    mode: (localStorage.getItem('jmlib:readmode') || ui.reader_mode) === 'scroll' ? 'scroll' : 'page',
  };

  $('#reader').classList.remove('hidden');
  document.body.style.overflow = 'hidden';
  renderPage();
  wakeBar();
}

function closeReader() {
  if (state.reader) {
    savePos(state.reader.uid, state.reader.ci, state.reader.pi);
    setHash('#/album/' + state.reader.uid);
  }
  state.reader = null;
  $('#reader').classList.add('hidden');
  $('#r-end').classList.add('hidden');
  $('#r-img').src = '';
  $('#r-scroll').innerHTML = '';
  if (state.detail) {
    renderDetail(state.detail);   // 刷新「继续阅读」按钮文案
  } else {
    renderLibrary();
  }
}

function updateReaderIndicators() {
  const r = state.reader;
  if (!r) return;
  const ch = r.chapters[r.ci];
  $('#r-title').textContent = r.title;
  $('#r-chapter').textContent = ch.name;
  $('#r-page').textContent = `${r.pi + 1} / ${ch.pages}`;
  $('#r-bar').style.width = ((r.pi + 1) / ch.pages * 100) + '%';
  const mb = $('#r-mode');
  if (mb) mb.textContent = r.mode === 'scroll' ? '滚动' : '翻页';
  const fb = $('#r-fit');
  if (fb) fb.style.opacity = r.mode === 'scroll' ? '.35' : '';
  $('#reader').classList.toggle('mode-scroll', r.mode === 'scroll');
}

function renderScrollChapter() {
  const r = state.reader;
  const ch = r.chapters[r.ci];
  const box = $('#r-scroll');
  const stage = $('#r-stage');
  $('#r-img').classList.add('hidden');
  box.classList.remove('hidden');
  box.innerHTML = '';
  const frag = document.createDocumentFragment();
  for (let i = 0; i < ch.pages; i += 1) {
    const img = document.createElement('img');
    img.src = `/api/image/${r.uid}/${r.ci}/${i}`;
    img.loading = i < 4 ? 'eager' : 'lazy';
    img.dataset.pi = String(i);
    img.alt = `${ch.name} - ${i + 1}`;
    frag.appendChild(img);
  }
  box.appendChild(frag);
  stage.scrollTop = 0;
  // 等布局完成再定位到当前页
  requestAnimationFrame(() => {
    const t = box.querySelector(`img[data-pi="${r.pi}"]`);
    if (t) stage.scrollTop = Math.max(0, t.offsetTop - 8);
    updateReaderIndicators();
  });
}

function renderPage() {
  const r = state.reader;
  if (!r) return;
  const ch = r.chapters[r.ci];
  $('#r-end').classList.add('hidden');

  if (r.mode === 'scroll') {
    renderScrollChapter();
  } else {
    $('#r-scroll').classList.add('hidden');
    const img = $('#r-img');
    img.classList.remove('hidden');
    img.className = 'fit-' + r.fit;
    img.src = `/api/image/${r.uid}/${r.ci}/${r.pi}`;
    img.alt = `${ch.name} - ${r.pi + 1}`;
    $('#r-stage').scrollTop = 0;
    $('#r-stage').scrollLeft = 0;

    // 预加载：按设置往后多抓几页
    const ahead = Math.max(1, Number(ui.preload) || 1);
    for (let k = 1; k <= ahead; k += 1) {
      if (r.pi + k < ch.pages) {
        const pre = new Image();
        pre.src = `/api/image/${r.uid}/${r.ci}/${r.pi + k}`;
      }
    }
  }

  updateReaderIndicators();
  savePos(r.uid, r.ci, r.pi);
  setHash(`#/read/${r.uid}/${r.ci}/${r.pi}`);
}

function toggleReaderMode() {
  const r = state.reader;
  if (!r) return;
  r.mode = r.mode === 'scroll' ? 'page' : 'scroll';
  localStorage.setItem('jmlib:readmode', r.mode);
  renderPage();
  toast(r.mode === 'scroll' ? '滚动阅读' : '翻页阅读');
}

function goPage(delta) {
  const r = state.reader;
  if (!r) return;
  const ch = r.chapters[r.ci];

  // 滚动模式：翻页键变成滚到上/下一页
  if (r.mode === 'scroll') {
    const target = r.pi + delta;
    if (target < 0 || target >= ch.pages) {
      if (target >= ch.pages && r.ci + 1 < r.chapters.length) {
        r.ci += 1;
        r.pi = 0;
        renderPage();
      }
      return;
    }
    const box = $('#r-scroll');
    const t = box.querySelector(`img[data-pi="${target}"]`);
    if (t) $('#r-stage').scrollTo({ top: Math.max(0, t.offsetTop - 8), behavior: 'smooth' });
    return;
  }

  const next = r.pi + delta;

  if (next >= ch.pages) {
    if (r.ci + 1 < r.chapters.length) {
      r.ci += 1;
      r.pi = 0;
      renderPage();
    } else {
      showEnd();
    }
    return;
  }
  if (next < 0) {
    if (r.ci > 0) {
      r.ci -= 1;
      r.pi = r.chapters[r.ci].pages - 1;
      renderPage();
    }
    return;
  }
  r.pi = next;
  renderPage();
}

// 滚动模式：跟着滚动位置更新页码
function onStageScroll() {
  const r = state.reader;
  if (!r || r.mode !== 'scroll') return;
  if (r._scrollRaf) return;
  r._scrollRaf = requestAnimationFrame(() => {
    r._scrollRaf = null;
    const box = $('#r-scroll');
    const stage = $('#r-stage');
    if (!box || !stage) return;
    const top = stage.getBoundingClientRect().top + 80;
    const imgs = box.querySelectorAll('img');
    let cur = r.pi;
    for (let i = 0; i < imgs.length; i += 1) {
      if (imgs[i].getBoundingClientRect().bottom > top) { cur = i; break; }
    }
    if (cur !== r.pi) {
      r.pi = cur;
      updateReaderIndicators();
      savePos(r.uid, r.ci, r.pi);
    }
  });
}

function showEnd() {
  const el = $('#r-end');
  const r = state.reader;
  const hasNext = r && r.ci + 1 < r.chapters.length;
  el.innerHTML = `
    <div style="font-size:15px">本章已读完</div>
    <div style="display:flex;gap:10px;margin-top:4px">
      ${hasNext ? '<button class="btn" id="e-next">下一章</button>' : ''}
      <button class="btn ghost" id="e-back">返回详情</button>
    </div>`;
  el.classList.remove('hidden');
  if (hasNext) {
    $('#e-next').addEventListener('click', () => {
      r.ci += 1; r.pi = 0; renderPage();
    });
  }
  $('#e-back').addEventListener('click', closeReader);
}

function cycleFit() {
  const order = ['height', 'width', 'origin'];
  const r = state.reader;
  if (!r) return;
  r.fit = order[(order.indexOf(r.fit) + 1) % order.length];
  localStorage.setItem('jmlib:fit', r.fit);
  $('#r-img').className = 'fit-' + r.fit;
  const label = { height: '适应高度', width: '适应宽度', origin: '原始大小' }[r.fit];
  toast(label);
}

/* ---------------- 下载（提交入口已并入发现页在线详情） ---------------- */
async function startDownloadId(id, btn, title) {
  if (!/^\d+$/.test(String(id))) return toast('请输入纯数字 ID');
  const label = btn ? btn.textContent : '';
  if (btn) { btn.disabled = true; btn.textContent = '提交中…'; }
  try {
    await api('/api/download', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ id: String(id), title: title || '' }),
    });
    toast('已开始下载 ' + (title || id));
  } catch (e) {
    toast('失败：' + e.message);
  } finally {
    if (btn) { btn.disabled = false; btn.textContent = label; }
  }
}

let lastJobSig = null;
async function refreshJobs() {
  let data;
  try { data = await api('/api/jobs'); } catch (_) { return; }
  const jobs = data.jobs;
  const sig = jobs.map((j) =>
    j.id + j.status + j.log.length + (j.progress ? j.progress.percent : 0)).join('|');
  if (sig === lastJobSig) return;
  lastJobSig = sig;

  const wrap = $('#job-list');
  if (!wrap) return;

  // 侧边栏气泡：运行中任务数
  const running = jobs.filter((j) => j.status === 'running').length;
  const badge = $('#rail-badge');
  if (badge) {
    badge.classList.toggle('hidden', running === 0);
    badge.textContent = running || '';
  }

  if (!jobs.length) {
    wrap.innerHTML = `<div class="empty" style="height:auto;padding:40px 0">
      <p>还没有下载任务</p></div>`;
    return;
  }

  const label = { running: '下载中', done: '完成', error: '失败', cancelled: '已取消' };
  wrap.innerHTML = jobs.map((j) => {
    const p = j.progress || { percent: 0, stage: '' };
    const pct = Math.max(0, Math.min(100, p.percent || 0));
    // 书名优先，没拿到书名才退回编号
    const name = j.title || ('JM' + j.album_id);
    return `
    <div class="job" data-job-id="${esc(j.id)}">
      <div class="job-head">
        <span class="job-title" title="${esc(name)}">${esc(name)}</span>
        <span class="st ${j.status}">${label[j.status] || j.status}</span>
        <span class="spacer"></span>
        ${j.status === 'running' ? `<button class="job-cancel" data-cancel="${j.id}">取消</button>` : ''}
        <span class="toggle" data-job="${j.id}">日志</span>
      </div>
      <div class="job-progress">
        <div class="job-bar"><div class="job-bar-fill st-${j.status}" style="width:${pct}%"></div></div>
        <div class="job-progress-text">
          <span>${esc(p.stage || (j.status === 'running' ? '准备中' : ''))}</span>
          <span>${pct}%</span>
        </div>
      </div>
      <div class="job-log hidden" id="log-${j.id}">${esc(j.log.join('\n') || '…')}</div>
    </div>`;
  }).join('');

  wrap.querySelectorAll('.toggle').forEach((el) => {
    el.addEventListener('click', () => {
      $(`#log-${el.dataset.job}`).classList.toggle('hidden');
    });
  });

  wrap.querySelectorAll('[data-cancel]').forEach((el) => {
    el.addEventListener('click', async () => {
      el.disabled = true;
      el.textContent = '取消中…';
      try {
        await api('/api/job/cancel', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ id: el.dataset.cancel }),
        });
      } catch (e) {
        toast('取消失败：' + e.message);
        el.disabled = false;
        el.textContent = '取消';
      }
    });
  });

  // 任务右键：打开位置 / 移出列表 / 删文件
  wrap.querySelectorAll('.job').forEach((el) => {
    el.addEventListener('contextmenu', (e) => {
      e.preventDefault();
      const job = jobs.find((x) => x.id === el.dataset.jobId);
      if (job) showJobMenu(e.clientX, e.clientY, job);
    });
  });

  // 全部结束后重新扫描一次书库
  const allDone = jobs.every((j) => j.status !== 'running');
  if (allDone && jobs.some((j) => j.status === 'done') && !state.rescanned) {
    state.rescanned = true;
    loadLibrary().catch(() => {});
  }
}

let jobMenuTarget = null;

function hideJobMenu() {
  const menu = $('#job-menu');
  if (menu) menu.classList.add('hidden');
  jobMenuTarget = null;
}

function showJobMenu(x, y, job) {
  const menu = $('#job-menu');
  if (!menu) return;
  jobMenuTarget = job;
  const running = job.status === 'running';
  const items = [
    { act: 'reveal', text: '打开文件位置', off: !job.dir },
    { act: 'remove', text: running ? '停止并移出' : '从列表移除', off: false },
    { act: 'delete', text: '删除文件', danger: true, off: running || !job.dir },
  ];
  menu.innerHTML = items.map((it) => `
    <button class="ctx-item${it.danger ? ' danger' : ''}" data-act="${it.act}"
            ${it.off ? 'disabled' : ''}>${it.text}</button>`).join('');
  menu.classList.remove('hidden');
  const r = menu.getBoundingClientRect();
  menu.style.left = Math.max(6, Math.min(x, window.innerWidth - r.width - 8)) + 'px';
  menu.style.top = Math.max(6, Math.min(y, window.innerHeight - r.height - 8)) + 'px';
}

document.addEventListener('click', (e) => {
  const menu = $('#job-menu');
  if (!menu || menu.classList.contains('hidden')) return;
  const btn = e.target.closest('#job-menu .ctx-item');
  if (!btn || btn.disabled) return hideJobMenu();
  const job = jobMenuTarget;
  const act = btn.dataset.act;
  hideJobMenu();
  if (!job) return;

  if (act === 'reveal') {
    api('/api/job/reveal', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ id: job.id }),
    }).catch((err) => toast('打开失败：' + err.message));
    return;
  }

  if (act === 'remove') {
    api('/api/job/remove', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ id: job.id }),
    }).then(() => { lastJobSig = null; refreshJobs(); })
      .catch((err) => toast('移除失败：' + err.message));
    return;
  }

  if (act === 'delete') {
    askConfirm(`删除《${job.title || ('JM' + job.album_id)}》的已下载文件？\n\n会移到系统回收站，可以从那里还原。`)
      .then(async (ok) => {
        if (!ok) return;
        try {
          await api('/api/job/delete-files', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ id: job.id }),
          });
          toast('已移到回收站');
          lastJobSig = null;
          refreshJobs();
          state.libLoaded = false;
          if (state.view === 'library') loadLibrary().catch(() => {});
        } catch (err) {
          toast('删除失败：' + err.message);
        }
      });
  }
});

/* ---------------- 发现 / 排行榜 ---------------- */
const DISC_CATEGORIES = {
  all: '全部', doujin: '同人', single: '单本', short: '短篇',
  another: '其他', hanman: '韩漫', meiman: '美漫',
  doujin_cosplay: '同人Cos', '3D': '3D', english_site: '英文',
};
const DISC_ORDERS = {
  mv: '最多观看', mr: '最新', tr: '评分',
  tf: '最多喜欢', md: '最多评论', mp: '最多图片',
};
const DISC_TIMES = { a: '全部时间', t: '今天', w: '本周', m: '本月' };

function inLibrary(aid) {
  return state.albums.some((a) => a.album_id === String(aid));
}

function discUrl(page) {
  const d = state.disc;
  const p = new URLSearchParams({
    category: d.category, order: d.order, time: d.time, page: String(page),
  });
  if (d.q) p.set('q', d.q);
  return '/api/discover?' + p.toString();
}

function relTime(ts) {
  if (!ts) return '';
  const diff = Date.now() / 1000 - ts;
  if (diff < 3600) return '刚刚';
  if (diff < 86400) return Math.floor(diff / 3600) + ' 小时前';
  if (diff < 2592000) return Math.floor(diff / 86400) + ' 天前';
  return new Date(ts * 1000).toLocaleDateString('zh-CN', { month: 'numeric', day: 'numeric' });
}

// 发现页骨架（只建一次，后续筛选/翻页只更新列表，不重建 DOM）
function buildDiscoverShell() {
  const d = state.disc;
  $('#view').innerHTML = `
    <div class="disc-page">
      <div class="disc-cats" id="disc-cats">
          ${Object.entries(DISC_CATEGORIES).map(([k, v]) =>
            `<button class="disc-cat ${d.category === k ? 'active' : ''}" data-cat="${k}">${v}</button>`
          ).join('')}
        </div>
        <div class="disc-toolbar">
          <div class="disc-search">
            <svg viewBox="0 0 24 24"><circle cx="11" cy="11" r="7" fill="none" stroke="currentColor" stroke-width="1.8"/><path d="M16.5 16.5L21 21" stroke="currentColor" stroke-width="1.8" stroke-linecap="round"/></svg>
            <input id="disc-q" type="text" placeholder="搜索标题 / 作者 / 标签，或输入 JM 编号直达下载…" value="${esc(d.q)}" autocomplete="off">
            ${d.q ? '<button class="disc-clear" id="disc-clear" title="清除">×</button>' : ''}
          </div>
          <select id="disc-order" class="disc-select">
            ${Object.entries(DISC_ORDERS).map(([k, v]) =>
              `<option value="${k}" ${d.order === k ? 'selected' : ''}>${v}</option>`
            ).join('')}
          </select>
          <select id="disc-time" class="disc-select">
            ${Object.entries(DISC_TIMES).map(([k, v]) =>
              `<option value="${k}" ${d.time === k ? 'selected' : ''}>${v}</option>`
            ).join('')}
          </select>
          <span class="disc-hint" id="disc-hint"></span>
        </div>
        <div class="disc-banner" id="disc-banner"></div>
        <div class="disc-section-title"><span id="disc-section-text">推荐</span></div>
        <div id="disc-grid" class="grid"></div>
      <div class="disc-more" id="disc-more"></div>
    </div>`;

  $('#disc-cats').querySelectorAll('.disc-cat').forEach((b) => {
    b.addEventListener('click', () => {
      if (state.disc.category === b.dataset.cat) return;
      state.disc.category = b.dataset.cat;
      $('#disc-cats').querySelectorAll('.disc-cat').forEach((x) =>
        x.classList.toggle('active', x === b));
      loadDiscover(1);
    });
  });
  const doSearch = () => {
    const raw = $('#disc-q').value.trim();
    // 纯数字 = JM 编号，直接打开在线详情（可一键下载），与下载页入口合并
    if (/^\d+$/.test(raw)) {
      state.disc.q = '';
      $('#disc-q').value = '';
      openRemote(raw);
      return;
    }
    if (raw === state.disc.q) return;
    state.disc.q = raw;
    loadDiscover(1);
  };
  $('#disc-q').addEventListener('keydown', (e) => { if (e.key === 'Enter') doSearch(); });
  $('#disc-q').addEventListener('blur', doSearch);
  if ($('#disc-clear')) {
    $('#disc-clear').addEventListener('click', (e) => {
      e.stopPropagation();
      $('#disc-q').value = '';
      state.disc.q = '';
      loadDiscover(1);
    });
  }
  $('#disc-order').addEventListener('change', (e) => {
    state.disc.order = e.target.value;
    loadDiscover(1);
  });
  $('#disc-time').addEventListener('change', (e) => {
    state.disc.time = e.target.value;
    loadDiscover(1);
  });
}

function discCardHtml(it, i) {
  const owned = inLibrary(it.id);
  const tags = (it.tags || []).slice(0, 3).map((t) =>
    `<span class="disc-tag">${esc(t)}</span>`).join('');
  return `
    <div class="card disc-card" data-aid="${esc(it.id)}">
      <div class="card-cover">
        <div class="ph">加载中</div>
        <img loading="lazy" src="/api/discover/cover/${esc(it.id)}" alt=""
             onload="this.classList.add('loaded')"
             onerror="this.style.display='none'">
        <span class="card-badge">#${i + 1}</span>
        ${owned ? '<span class="disc-owned">已在书库</span>' : ''}
      </div>
      <div class="card-title" title="${esc(it.title)}">${esc(it.title)}</div>
      <div class="card-sub">${esc(it.author || '—')}${it.category ? ' · ' + esc(it.category) : ''}</div>
      <div class="disc-card-foot">
        <span>${relTime(it.update_at)}</span>
        <span class="disc-tags">${tags}</span>
      </div>
    </div>`;
}

function bindDiscCards() {
  $('#disc-grid').querySelectorAll('.disc-card').forEach((el) => {
    el.addEventListener('click', () => openRemote(el.dataset.aid));
  });
}

// 加载骨架屏（带 shimmer 动画）
function skeletonCards(n) {
  return Array.from({ length: n }, () => `
    <div class="card skeleton-card">
      <div class="card-cover skeleton"></div>
      <div class="skeleton-line w90"></div>
      <div class="skeleton-line w60"></div>
    </div>`).join('');
}

async function renderDiscover() {
  $('#page-title').textContent = '发现';
  $('#search-wrap').classList.add('hidden');
  $('#sort').classList.add('hidden');

  // 骨架还在时不重建，避免来回切换重新拉网络
  if ($('#view .disc-page')) return;

  buildDiscoverShell();
  if (!state.disc.loaded) await loadDiscover(1);
  else renderDiscCached();
}

// 用缓存数据重绘（切换 tab 回来时秒开）
function renderDiscCached() {
  if (!state.disc.items.length) {
    $('#disc-grid').innerHTML = `<div class="empty" style="grid-column:1/-1;height:auto;padding:60px 0">
      <h2>还没有加载内容</h2></div>`;
    return;
  }
  $('#disc-grid').innerHTML = state.disc.items.map(discCardHtml).join('');
  bindDiscCards();
  const banner = $('#disc-banner');
  if (banner && !state.disc.q && state.disc.items.length) {
    banner.innerHTML = state.disc.items.slice(0, 5).map((it, i) => `
      <div class="disc-slide" data-aid="${esc(it.id)}">
        <img src="/api/discover/cover/${esc(it.id)}" alt="" onerror="this.style.display='none'">
        <div class="disc-slide-mask"></div>
        <span class="disc-slide-rank">${i + 1}</span>
        <div class="disc-slide-info">
          <div class="disc-slide-title">${esc(it.title)}</div>
          <div class="disc-slide-sub">${esc(it.author || '')} · ${esc(it.category || '')}</div>
        </div>
      </div>`).join('');
    banner.classList.remove('hidden');
    banner.querySelectorAll('.disc-slide').forEach((el) => {
      el.addEventListener('click', () => openRemote(el.dataset.aid));
    });
  }
  $('#disc-section-text').textContent = state.disc.q
    ? `搜索「${state.disc.q}」· ${state.disc.items.length} 条`
    : `${DISC_CATEGORIES[state.disc.category]} · ${DISC_ORDERS[state.disc.order]} · ${DISC_TIMES[state.disc.time]}`;
  $('#disc-more').innerHTML = state.disc.hasMore
    ? `<button class="btn ghost" id="disc-load-more">加载更多</button>`
    : '<span class="dim-note">到底了~</span>';
  if (state.disc.hasMore) {
    $('#disc-load-more').addEventListener('click', () => loadDiscover(state.disc.page + 1));
  }
}

async function loadDiscover(page, retry) {
  const d = state.disc;
  if (d.loading) return;
  d.loading = true;
  const hint = $('#disc-hint');
  if (hint) hint.textContent = '加载中…';

  // 骨架屏：翻页时保留已有卡片，只在末尾加一个 loading 项
  const grid = $('#disc-grid');
  if (page === 1 || !d.items.length) {
    grid.innerHTML = skeletonCards(12);
    $('#disc-banner').classList.add('hidden');
    $('#disc-more').innerHTML = '';
  } else {
    grid.insertAdjacentHTML('beforeend', skeletonCards(4));
  }

  let data;
  try {
    data = await api(discUrl(page));
  } catch (e) {
    if (hint) hint.textContent = '';
    grid.innerHTML =
      `<div class="empty" style="height:auto;padding:60px 0">
         <h2>内容拉不下来</h2><p>${esc(e.message)}<br>检查一下 option.yml 里的代理端口。</p>
       </div>`;
    d.loading = false;
    return;
  }

  d.page = page;
  d.hasMore = data.has_more;

  if (page === 1) {
    d.items = data.items;
  } else {
    // JM 的分页会重复给同一本，按 id 去重，否则「加载更多」看着像没动
    const seen = new Set(d.items.map((x) => x.id));
    const fresh = (data.items || []).filter((x) => !seen.has(x.id));
    if (!fresh.length && data.has_more && (retry || 0) < 3) {
      // 整页都是旧的，直接再翻一页，最多连翻 3 次
      d.loading = false;
      return loadDiscover(page + 1, (retry || 0) + 1);
    }
    d.items = d.items.concat(fresh);
  }
  d.loaded = true;

  const section = $('#disc-section-text');
  if (section) {
    section.textContent = d.q
      ? `搜索「${d.q}」· ${d.items.length} 条`
      : `${DISC_CATEGORIES[d.category]} · ${DISC_ORDERS[d.order]} · ${DISC_TIMES[d.time]}`;
  }
  if (hint) hint.textContent = `本页 ${data.count} 条${d.q ? ' · 搜索结果' : ''}`;

  if (d.items.length === 0) {
    $('#disc-grid').innerHTML =
      `<div class="empty" style="grid-column:1/-1;height:auto;padding:60px 0">
         <h2>这个组合下没有内容</h2>
         <p>换个分类、时间范围或排序方式试试</p>
       </div>`;
  } else {
    $('#disc-grid').innerHTML = d.items.map(discCardHtml).join('');
    bindDiscCards();
  }

  // banner：只取第一页前 5 条，避免额外请求
  const banner = $('#disc-banner');
  if (banner) {
    if (page === 1 && d.items.length && !d.q) {
      banner.innerHTML = d.items.slice(0, 5).map((it, i) => `
        <div class="disc-slide" data-aid="${esc(it.id)}">
          <img src="/api/discover/cover/${esc(it.id)}" alt="" onerror="this.style.display='none'">
          <div class="disc-slide-mask"></div>
          <span class="disc-slide-rank">${i + 1}</span>
          <div class="disc-slide-info">
            <div class="disc-slide-title">${esc(it.title)}</div>
            <div class="disc-slide-sub">${esc(it.author || '')} · ${esc(it.category || '')}</div>
          </div>
        </div>`).join('');
      banner.querySelectorAll('.disc-slide').forEach((el) => {
        el.addEventListener('click', () => openRemote(el.dataset.aid));
      });
      banner.classList.remove('hidden');
    } else {
      banner.classList.add('hidden');
      banner.innerHTML = '';
    }
  }

  const more = $('#disc-more');
  if (more) {
    more.innerHTML = d.hasMore
      ? `<button class="btn ghost" id="disc-load-more">加载更多</button>`
      : (d.items.length ? '<span class="dim-note">到底了~</span>' : '');
    if (d.hasMore) {
      $('#disc-load-more').addEventListener('click', () => loadDiscover(d.page + 1));
    }
  }
  d.loading = false;
}

async function openRemote(aid, silent) {
  $('#page-title').textContent = '详情';
  state.returnTo = state.view === 'discover' ? 'discover' : 'library';
  setBack(true);
  $('#search-wrap').classList.add('hidden');
  $('#sort').classList.add('hidden');
  if (!silent) setHash('#/discover/' + aid);

  const view = $('#view');
  view.innerHTML = `<div class="empty" style="height:auto;padding:80px 0"><p>正在获取详情…</p></div>`;

  let d;
  try {
    d = await api('/api/remote/' + aid);
  } catch (e) {
    view.innerHTML = `<div class="empty" style="height:auto;padding:80px 0">
      <h2>拿不到详情</h2><p>${esc(e.message)}</p></div>`;
    return;
  }

  await ensureLibrary();  // 直接打开 #/discover/<id> 时也要能判断「已在书库」
  const owned = inLibrary(d.id);
  view.innerHTML = `
    <div class="detail">
      <div class="detail-cover">
        <img src="/api/discover/cover/${esc(d.id)}" alt="">
      </div>
      <div class="detail-meta">
        <h2>${esc(d.title)}</h2>
        <div class="detail-tags">
          <span class="tag">JM${esc(d.id)}</span>
          <span class="tag">${esc(d.author || '未知作者')}</span>
          <span class="tag">${d.chapter_count} 章</span>
          <span class="tag">${d.page_count} 页</span>
          ${d.tags.map((t) => `<span class="tag">${esc(t)}</span>`).join('')}
        </div>
        <div class="detail-actions">
          ${owned
            ? '<button class="btn" disabled>已在书库</button>'
            : '<button class="btn" id="btn-dl">下载到书库</button>'}
          <button class="btn ghost" id="btn-discover-back">返回发现</button>
        </div>
        <div class="chapter-head">简介</div>
        ${d.description
          ? `<p class="album-desc">${esc(d.description)}</p>`
          : '<p class="album-desc dim">这本没填简介</p>'}
      </div>
    </div>`;

  $('#btn-discover-back').addEventListener('click', goBack);
  if (!owned) {
    $('#btn-dl').addEventListener('click', async () => {
      await startDownloadId(d.id, $('#btn-dl'), d.title);
      $('#btn-dl').textContent = '已加入队列';
      $('#btn-dl').disabled = true;
    });
  }
}

/* ---------------- 视图切换 ---------------- */
function switchView(name, silent) {
  state.view = name;
  setBack(false);
  if (!silent) setHash('#/' + name);
  document.querySelectorAll('.rail-btn[data-view]').forEach((b) => {
    b.classList.toggle('active', b.dataset.view === name);
  });
  clearInterval(state.jobTimer);
  state.rescanned = false;
  state.detail = null;

  if (name === 'downloads') {
    // 下载改为右下角浮窗，主视图保持当前页面
    openDlPanel();
    return;
  }
  closeDlPanel();
  if (name === 'discover') {
    renderDiscover();
  } else if (name === 'settings') {
    renderSettings();
  } else {
    // 书库已有缓存就直接渲染，不再每次强制请求 API（消除切换卡顿）
    if (state.libLoaded) renderLibrary();
    else loadLibrary().catch((e) => toast('读取书库失败：' + e.message));
  }
}

/* ---------------- 右下角下载浮窗 ---------------- */
function openDlPanel() {
  $('#dl-panel').classList.remove('hidden');
  document.querySelector('.rail-btn[data-view="downloads"]').classList.add('active');
  lastJobSig = null;
  startJobTimer();
  refreshJobs();
}

function closeDlPanel() {
  $('#dl-panel').classList.add('hidden');
  document.querySelector('.rail-btn[data-view="downloads"]').classList.remove('active');
  clearInterval(state.jobTimer);
  state.jobTimer = null;
}

function startJobTimer() {
  if (state.jobTimer) return;
  state.jobTimer = setInterval(refreshJobs, 1000);
}

/* ---------------- 事件绑定 ---------------- */
document.querySelectorAll('.rail-btn[data-view]').forEach((btn) => {
  btn.addEventListener('click', () => switchView(btn.dataset.view));
});

$('#dl-panel-close').addEventListener('click', closeDlPanel);
$('#dl-panel-clear').addEventListener('click', closeDlPanel);

$('#btn-rescan').addEventListener('click', () => {
  loadLibrary().then(() => toast('已重新扫描')).catch((e) => toast('失败：' + e.message));
});

$('#btn-quit').addEventListener('click', async () => {
  if (!await askConfirm('确定退出 JMshuku 吗？')) return;
  try {
    await api('/api/quit', { method: 'POST' });
  } catch (_) {}
  document.body.innerHTML =
    '<div style="height:100vh;display:flex;align-items:center;justify-content:center;' +
    'color:#888;font-size:15px;background:#1b1b1b">已退出，可以关闭这个标签页了</div>';
});

$('#search').addEventListener('input', (e) => {
  state.filter = e.target.value;
  if (state.view === 'library') renderLibrary();
});

$('#sort').addEventListener('change', (e) => {
  state.sort = e.target.value;
  if (state.view === 'library') renderLibrary();
});

$('#r-prev').addEventListener('click', () => goPage(-1));
$('#r-next').addEventListener('click', () => goPage(1));
$('#r-back').addEventListener('click', closeReader);
$('#r-fit').addEventListener('click', cycleFit);
$('#r-mode').addEventListener('click', toggleReaderMode);
$('#r-stage').addEventListener('scroll', onStageScroll, { passive: true });

document.addEventListener('keydown', (e) => {
  if (e.key === 'Escape' && !$('#feed').classList.contains('hidden')) {
    closeFeed();
    return;
  }
  if (!state.reader) {
    if (e.key === 'Escape' && $('#btn-up')?.classList.contains('on')) {
      e.preventDefault();
      goBack();
    }
    return;
  }
  if (e.key === 'ArrowLeft' || e.key === 'a') { e.preventDefault(); goPage(-1); }
  else if (e.key === 'ArrowRight' || e.key === 'd' || e.key === ' ') { e.preventDefault(); goPage(1); }
  else if (e.key === 'Escape') { e.preventDefault(); closeReader(); }
  else if (e.key === 'f' || e.key === 'F') { cycleFit(); }
  else if (e.key === 'm' || e.key === 'M') { toggleReaderMode(); }
});

$('#btn-up').addEventListener('click', goBack);

// 鼠标滚轮翻页（翻页模式 + 适应高度/宽度时；滚动模式放行给浏览器）
$('#r-stage').addEventListener('wheel', (e) => {
  if (!state.reader || state.reader.fit === 'origin') return;
  if (state.reader.mode === 'scroll') return;
  if (Math.abs(e.deltaY) < 12) return;
  e.preventDefault();
  goPage(e.deltaY > 0 ? 1 : -1);
}, { passive: false });

// 鼠标静止 2.5 秒后隐藏顶栏，鼠标一动就显示
let barTimer = null;
function wakeBar() {
  const bar = document.querySelector('.reader-bar');
  if (!bar) return;
  bar.classList.remove('fade');
  clearTimeout(barTimer);
  barTimer = setTimeout(() => {
    if (state.reader) bar.classList.add('fade');
  }, 2500);
}
$('#reader').addEventListener('mousemove', wakeBar);

/* ---------------- 投喂作者 ---------------- */
function openFeed() {
  const el = $('#feed');
  if (el) el.classList.remove('hidden');
}
function closeFeed() {
  const el = $('#feed');
  if (el) el.classList.add('hidden');
}
const feedBtn = $('#btn-feed');
if (feedBtn) feedBtn.addEventListener('click', openFeed);
const feedClose = $('#feed-close');
if (feedClose) feedClose.addEventListener('click', closeFeed);
const feedMask = $('#feed');
if (feedMask) {
  feedMask.addEventListener('click', (e) => {
    if (e.target === feedMask) closeFeed();   // 点遮罩关闭
  });
}

/* ---------------- 启动 ---------------- */
window.addEventListener('hashchange', () => {
  // 阅读器内部的翻页用 replaceState，不会触发这里
  route().catch((e) => toast('加载失败：' + e.message));
});

loadUI()
  .then(() => loadFollow())
  .then(() => route())
  .then(() => { setTimeout(autoCheckFollow, 2500); })
  .catch((e) => toast('读取书库失败：' + e.message));

// 常驻轮询：浮窗关闭时也更新侧边栏气泡（浮窗打开时由 openDlPanel 切到 1 秒）
setInterval(() => {
  if (!$('#dl-panel').classList.contains('hidden')) return;  // 浮窗开着有更快的定时器
  refreshJobs();
}, 3000);
