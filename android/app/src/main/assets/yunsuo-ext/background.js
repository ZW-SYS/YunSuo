'use strict';
// 云梭内置扩展后台：广告拦截（规则由原生 AdBlock.kt 下发）、媒体嗅探、请求头记录、Cookie 读写
const APP = 'yunsuo';
let port = null;
let block = new Set(), allow = new Set(), white = [];
let cfg = { adblock: true, sniff: true };
let page = { adult: null, forceMenu: false, dark: false, hide: {} };
const tabTop = {};            // tabId -> 顶层页面主机名
let activeTab = -1;           // 当前前台标签
const reqHeaders = new Map(); // url -> {c, r, u}
const pend = {};              // tabId -> 待上报的拦截数
let flushTimer = 0;
const NO_SNIFF = ['youtube.com', 'googlevideo.com', 'ytimg.com', 'youtube-nocookie.com'];

function post(m) { try { if (port) port.postMessage(m); } catch (e) {} }
function hostOf(u) { try { return new URL(u).hostname.toLowerCase(); } catch (e) { return ''; } }

function connect() {
  try { port = browser.runtime.connectNative(APP); } catch (e) { setTimeout(connect, 2000); return; }
  port.onMessage.addListener(onNative);
  port.onDisconnect.addListener(() => { port = null; setTimeout(connect, 1000); });
  post({ t: 'ready' });
}

// 与 AdBlock.isBlocked 同一算法：逐级向上查父域名，白名单优先
function blocked(h) {
  if (!h) return false;
  while (true) {
    if (allow.has(h)) return false;
    if (block.has(h)) return true;
    const i = h.indexOf('.');
    if (i < 0 || h.indexOf('.', i + 1) < 0) return false;
    h = h.substring(i + 1);
  }
}
function whitelisted(h) { return !!h && white.some(w => h === w || h.endsWith('.' + w)); }
function noSniff(h) { return !!h && NO_SNIFF.some(w => h === w || h.endsWith('.' + w)); }

function count(tab) {
  pend[tab] = (pend[tab] || 0) + 1;
  if (!flushTimer) flushTimer = setTimeout(flush, 400);
}
function flush() {
  flushTimer = 0;
  for (const k of Object.keys(pend)) { post({ t: 'blocked', tabId: +k, n: pend[k] }); delete pend[k]; }
}

function extType(url) {
  let p = url.split('#')[0].split('?')[0].toLowerCase();
  const name = p.substring(p.lastIndexOf('/') + 1);
  const ext = name.indexOf('.') >= 0 ? name.substring(name.lastIndexOf('.') + 1) : '';
  if (ext === 'm3u8' || p.endsWith('/m3u8')) return 'M3U8';
  const map = { mpd: 'DASH', mp4: 'MP4', m4v: 'MP4', webm: 'WEBM', flv: 'FLV', mkv: 'MKV', mov: 'MOV',
    mp3: 'MP3', m4a: 'M4A', aac: 'AAC', flac: 'FLAC', wav: 'WAV', ogg: 'OGG', opus: 'OPUS' };
  return map[ext] || null;
}
function ctypeType(ct) {
  ct = (ct || '').toLowerCase().split(';')[0].trim();
  if (ct.indexOf('mpegurl') >= 0) return 'M3U8';
  if (ct === 'application/dash+xml') return 'DASH';
  if (ct === 'video/mp4') return 'MP4';
  if (ct === 'video/webm') return 'WEBM';
  if (ct === 'video/x-flv') return 'FLV';
  if (ct === 'video/x-matroska') return 'MKV';
  if (ct === 'video/quicktime') return 'MOV';
  if (ct === 'audio/mpeg') return 'MP3';
  if (ct === 'audio/mp4' || ct === 'audio/x-m4a') return 'M4A';
  if (ct === 'audio/aac') return 'AAC';
  if (ct === 'audio/flac') return 'FLAC';
  if (ct === 'audio/ogg') return 'OGG';
  if (ct === 'audio/wav' || ct === 'audio/x-wav') return 'WAV';
  return null;
}
const SEGMENT = /\.(m4s|ts|cmfv|cmfa|m4f)$/i;

function onNative(m) {
  if (!m || typeof m !== 'object') return;
  switch (m.t) {
    case 'rules':
      if (m.reset) { block = new Set(); allow = new Set(); }
      (m.block || []).forEach(h => block.add(h));
      (m.allow || []).forEach(h => allow.add(h));
      break;
    case 'white': white = m.list || []; break;
    case 'cfg': Object.assign(cfg, m.cfg || {}); break;
    case 'page': page = Object.assign(page, m.page || {}); registerPage(); break;
    case 'clearPrivate': clearPrivate(); break;
    case 'req': handleReq(m).then(data => post({ t: 'res', id: m.id, data }), e => post({ t: 'res', id: m.id, error: String(e) })); break;
  }
}

// 关掉最后一个无痕标签：清掉无痕容器里的 Cookie
async function clearPrivate() {
  try {
    const list = await browser.cookies.getAll({ storeId: 'firefox-private', firstPartyDomain: null }).catch(() => browser.cookies.getAll({ storeId: 'firefox-private' }));
    for (const c of list) {
      const url = (c.secure ? 'https://' : 'http://') + c.domain.replace(/^\./, '') + c.path;
      const q = { url, name: c.name, storeId: 'firefox-private' };
      if (c.firstPartyDomain !== undefined) q.firstPartyDomain = c.firstPartyDomain;
      if (c.partitionKey) q.partitionKey = c.partitionKey;
      try { await browser.cookies.remove(q); } catch (e) {}
    }
  } catch (e) { post({ t: 'log', msg: 'clearPrivate: ' + e }); }
}

// Service Worker / 共享 Worker 发出的请求没有 tabId（-1）。很多视频站第二次打开时由 Service Worker 代取 m3u8，
// 按发起页面的主机名把它归到对应标签（优先当前前台标签），否则嗅探不到。
function tabFor(d) {
  if (d.tabId >= 0) return d.tabId;
  const h = hostOf(d.documentUrl || d.originUrl || '');
  if (!h) return -1;
  const ids = Object.keys(tabTop).map(Number).filter(id => tabTop[id] === h || h.endsWith('.' + tabTop[id]) || tabTop[id].endsWith('.' + h));
  if (!ids.length) return -1;
  return ids.indexOf(activeTab) >= 0 ? activeTab : ids[ids.length - 1];
}

async function cookieFor(url, priv) {
  const q = { url };
  if (priv) q.storeId = 'firefox-private';
  try { q.firstPartyDomain = null; return await browser.cookies.getAll(q); }
  catch (e) { delete q.firstPartyDomain; try { return await browser.cookies.getAll(q); } catch (e2) { return []; } }
}

async function handleReq(m) {
  if (m.op === 'headers') {
    const h = reqHeaders.get(m.url) || {};
    let cookie = h.c || '';
    if (!cookie) {
      const list = await cookieFor(m.url, m.private);
      cookie = list.map(c => c.name + '=' + c.value).join('; ');
    }
    return { cookie, referer: h.r || '', ua: h.u || '', origin: h.o || '' };
  }
  if (m.op === 'setCookies') {
    let n = 0;
    for (const c of (m.list || [])) {
      try {
        const d = { url: c.url, name: c.name, value: c.value, path: c.path || '/', secure: !!c.secure };
        if (c.domain) d.domain = c.domain;
        if (c.expires) d.expirationDate = c.expires;
        if (m.private) d.storeId = 'firefox-private';
        await browser.cookies.set(d); n++;
      } catch (e) {}
    }
    return { count: n };
  }
  return null;
}

// 页面级脚本（document_start 同步拿到配置）：元素隐藏、强制暗色、强制长按菜单、成人站弹窗防护
let pageReg = null;
async function registerPage() {
  try { if (pageReg) await pageReg.unregister(); } catch (e) {}
  pageReg = null;
  try {
    pageReg = await browser.contentScripts.register({
      matches: ['<all_urls>'], runAt: 'document_start', allFrames: false,
      js: [{ code: 'window.__ysCfg=' + JSON.stringify(page) + ';' }, { file: 'page.js' }],
    });
  } catch (e) { post({ t: 'log', msg: 'register page.js failed: ' + e }); }
}

browser.webRequest.onBeforeRequest.addListener(d => {
  const h = hostOf(d.url);
  if (d.type === 'main_frame') { if (d.tabId >= 0) tabTop[d.tabId] = h; return {}; }
  if (cfg.adblock) {
    const top = (d.tabId >= 0 && tabTop[d.tabId]) || hostOf(d.documentUrl || d.originUrl || '');
    if (!whitelisted(top) && blocked(h)) { if (d.tabId >= 0) count(d.tabId); return { cancel: true }; }
  }
  const tab = cfg.sniff ? tabFor(d) : -1;
  if (tab >= 0 && !noSniff(h) && !noSniff(tabTop[tab])) {
    const t = extType(d.url);
    if (t && !SEGMENT.test(d.url.split('?')[0])) post({ t: 'media', tabId: tab, url: d.url, type: t, sw: d.tabId < 0 });
  }
  return {};
}, { urls: ['<all_urls>'] }, ['blocking']);

browser.webRequest.onHeadersReceived.addListener(d => {
  if (!cfg.sniff || d.statusCode >= 400) return;
  const tab = tabFor(d);
  if (tab < 0) return;
  const h = hostOf(d.url);
  if (noSniff(h) || noSniff(tabTop[tab]) || extType(d.url) || SEGMENT.test(d.url.split('?')[0])) return;
  let ct = '', len = -1;
  for (const x of (d.responseHeaders || [])) {
    const n = x.name.toLowerCase();
    if (n === 'content-type') ct = x.value; else if (n === 'content-length') len = parseInt(x.value) || -1;
  }
  const t = ctypeType(ct);
  if (!t) return;
  if ((t === 'MP4' || t === 'M4A') && len >= 0 && len < 512 * 1024) return; // 多半是分片
  post({ t: 'media', tabId: tab, url: d.url, type: t, size: len, sw: d.tabId < 0 });
}, { urls: ['<all_urls>'], types: ['media', 'xmlhttprequest', 'other', 'object'] }, ['responseHeaders']);

// 记录每个请求真正发出的 Cookie / Referer / UA，下载交给云梭时原样带上
browser.webRequest.onSendHeaders.addListener(d => {
  let c = '', r = '', u = '', o = '';
  for (const x of (d.requestHeaders || [])) {
    const n = x.name.toLowerCase();
    if (n === 'cookie') c = x.value; else if (n === 'referer') r = x.value; else if (n === 'user-agent') u = x.value; else if (n === 'origin') o = x.value;
  }
  reqHeaders.delete(d.url);
  reqHeaders.set(d.url, { c, r, u, o });
  if (reqHeaders.size > 500) reqHeaders.delete(reqHeaders.keys().next().value);
}, { urls: ['<all_urls>'], types: ['main_frame', 'sub_frame', 'media', 'xmlhttprequest', 'other', 'object', 'image'] }, ['requestHeaders']);

browser.tabs.onRemoved.addListener(id => { delete tabTop[id]; delete pend[id]; });
try { browser.tabs.onActivated.addListener(i => { activeTab = i.tabId; }); } catch (e) {}

browser.runtime.onMessage.addListener((m, sender) => {
  if (m && m.t === 'whoami') return Promise.resolve({ tabId: sender.tab ? sender.tab.id : -1 });
});

connect();
registerPage();
