// 与原生通信：标签握手、取页面文字 / 源码 / 资源 / 阅读模式、点选隐藏元素、网站图标
(function () {
  if (window.__ysContent) return;
  window.__ysContent = 1;
  let port = null;
  const queue = [];
  function send(m) {
    if (port) { try { port.postMessage(m); return; } catch (e) { port = null; } }
    queue.push(m);
  }
  // page.js 的事件队列接到这里
  const early = Array.isArray(window.__ysEvents) ? window.__ysEvents : [];
  window.__ysEvents = { push: send };
  early.forEach(send);

  async function init() {
    let tabId = -1;
    try { const r = await browser.runtime.sendMessage({ t: 'whoami' }); if (r) tabId = r.tabId; } catch (e) {}
    try { port = browser.runtime.connectNative('yunsuo'); } catch (e) { return; }
    port.onMessage.addListener(onMsg);
    port.onDisconnect.addListener(() => { port = null; });
    port.postMessage({ t: 'hello', tabId, url: location.href });
    queue.splice(0).forEach(m => { try { port.postMessage(m); } catch (e) {} });
  }
  init();
  // 从往返缓存（后退 / 前进）恢复的页面不会重新发请求，嗅探不到：把页面已经加载过的媒体地址报给原生
  window.addEventListener('pageshow', e => {
    if (!e.persisted) return;
    if (!port) init();
    setTimeout(() => send({ t: 'mediaScan', list: scanMedia() }), 300);
  });
  try { performance.setResourceTimingBufferSize(3000); } catch (e) {}

  const MEDIA_RE = /\.(m3u8|mpd|mp4|m4v|webm|flv|mkv|mov|mp3|m4a|aac|flac|wav)(\?|#|$)|\/m3u8(\?|$)/i;
  function scanMedia() {
    const out = [], seen = new Set();
    try {
      performance.getEntriesByType('resource').forEach(e => {
        const u = e.name;
        if (!u || seen.has(u) || !/^https?:/.test(u) || !MEDIA_RE.test(u)) return;
        seen.add(u); out.push({ url: u, time: Math.round(performance.timeOrigin + e.startTime) });
      });
    } catch (e) {}
    document.querySelectorAll('video,audio,video source,audio source').forEach(v => {
      const u = abs(v.currentSrc || v.src);
      if (u && !seen.has(u)) { seen.add(u); out.push({ url: u, time: Date.now() }); }
    });
    return out;
  }

  function onMsg(m) {
    if (!m || m.t !== 'req') return;
    let r;
    try { r = OPS[m.op] ? OPS[m.op](m) : null; } catch (e) { r = { error: String(e) }; }
    Promise.resolve(r).then(d => send({ t: 'res', id: m.id, data: d === undefined ? null : d }),
      e => send({ t: 'res', id: m.id, data: { error: String(e) } }));
  }

  const abs = u => { try { const x = new URL(u, location.href); return /^https?:$/.test(x.protocol) ? x.href : null; } catch (e) { return null; } };
  function bestSrcset(s) {
    let best = null, w = 0;
    (s || '').split(',').forEach(p => {
      const a = p.trim().split(/\s+/);
      const n = parseFloat(a[1]) || 1;
      if (a[0] && n >= w) { w = n; best = a[0]; }
    });
    return best;
  }

  const OPS = {
    text: () => ({ title: document.title, text: ((document.body && document.body.innerText) || '').slice(0, 300000) }),
    html: () => {
      const doc = document.documentElement.cloneNode(true);
      const head = doc.querySelector('head');
      if (head && !head.querySelector('base')) {
        const b = document.createElement('base'); b.href = location.href; head.insertBefore(b, head.firstChild);
      }
      doc.querySelectorAll('script,noscript').forEach(s => s.remove());
      return { title: document.title, url: location.href, html: '<!DOCTYPE html>\n' + doc.outerHTML };
    },
    resources: () => {
      const media = [], images = [], links = [], seen = new Set();
      const add = (list, url, extra) => { url = abs(url); if (!url || seen.has(url)) return; seen.add(url); list.push(Object.assign({ url }, extra || {})); };
      document.querySelectorAll('video,audio').forEach(v => {
        add(media, v.currentSrc || v.src, { kind: v.tagName === 'AUDIO' ? 'audio' : 'video' });
        v.querySelectorAll('source').forEach(s => add(media, s.src, { kind: v.tagName === 'AUDIO' ? 'audio' : 'video' }));
        if (v.poster) add(images, v.poster);
      });
      document.querySelectorAll('img').forEach(i => add(images, bestSrcset(i.srcset) || i.currentSrc || i.src, { alt: i.alt || '' }));
      document.querySelectorAll('meta[property="og:image"],meta[name="twitter:image"]').forEach(m => add(images, m.content));
      document.querySelectorAll('a[href]').forEach(a => {
        if (links.length < 1500) add(links, a.getAttribute('href'), { text: (a.innerText || a.title || '').trim().slice(0, 120) });
      });
      return { title: document.title, media, images: images.slice(0, 800), links };
    },
    reader: () => {
      const pick = () => {
        const art = document.querySelector('article');
        if (art && art.innerText.length > 400) return art;
        let best = document.body, score = 0;
        document.querySelectorAll('div,section,main').forEach(el => {
          let s = 0;
          el.querySelectorAll(':scope > p').forEach(p => { s += p.innerText.length; });
          if (s > score) { score = s; best = el; }
        });
        return best;
      };
      const root = pick();
      const out = [];
      const walk = el => {
        for (const c of el.children) {
          const tag = c.tagName;
          if (/^(SCRIPT|STYLE|NAV|FOOTER|ASIDE|FORM|BUTTON|IFRAME|NOSCRIPT)$/.test(tag)) continue;
          try { if (getComputedStyle(c).display === 'none') continue; } catch (e) {}
          if (/^(P|H1|H2|H3|H4|BLOCKQUOTE|PRE|LI|FIGCAPTION)$/.test(tag)) {
            const t = c.innerText.trim();
            if (t) out.push('<' + tag.toLowerCase() + '>' + t.replace(/[&<>]/g, x => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;' }[x])) + '</' + tag.toLowerCase() + '>');
            c.querySelectorAll('img').forEach(i => { const u = abs(bestSrcset(i.srcset) || i.currentSrc || i.src); if (u) out.push('<img src="' + u + '">'); });
          } else if (tag === 'IMG') {
            const u = abs(bestSrcset(c.srcset) || c.currentSrc || c.src);
            if (u && c.naturalWidth > 120) out.push('<img src="' + u + '">');
          } else walk(c);
        }
      };
      walk(root);
      return { title: document.title, url: location.href, html: out.join('\n') };
    },
    pick: () => { pick(); return true; },
    info: () => ({ title: document.title, url: location.href }),
    media: () => ({ list: scanMedia() }),
  };

  // 点选隐藏元素
  function pick() {
    const esc = s => (window.CSS && CSS.escape) ? CSS.escape(s) : s.replace(/([^a-zA-Z0-9_-])/g, '\\$1');
    const sel = e => {
      const p = [];
      while (e && e.nodeType === 1 && e !== document.body && e !== document.documentElement && p.length < 5) {
        let s = e.tagName.toLowerCase();
        if (e.id && !/\d{3,}/.test(e.id)) { p.unshift('#' + esc(e.id)); break; }
        const c = [].slice.call(e.classList).filter(x => !/\d{3,}/.test(x)).slice(0, 2);
        if (c.length) s += '.' + c.map(esc).join('.');
        const par = e.parentElement;
        if (par) { const sib = [].filter.call(par.children, x => x.tagName === e.tagName); if (sib.length > 1) s += ':nth-of-type(' + (sib.indexOf(e) + 1) + ')'; }
        p.unshift(s); e = e.parentElement;
      }
      return p.join(' > ');
    };
    const box = document.createElement('div');
    box.style.cssText = 'position:fixed;pointer-events:none;z-index:2147483647;border:2px solid #7c5cff;background:rgba(124,92,255,.18);border-radius:6px;transition:all .08s';
    document.documentElement.appendChild(box);
    const mark = ev => {
      const t = ev.target; if (!t || !t.getBoundingClientRect) return;
      const r = t.getBoundingClientRect();
      box.style.left = r.left + 'px'; box.style.top = r.top + 'px'; box.style.width = r.width + 'px'; box.style.height = r.height + 'px';
    };
    const h = ev => {
      ev.preventDefault(); ev.stopPropagation();
      document.removeEventListener('click', h, true); document.removeEventListener('touchstart', mark, true); box.remove();
      const t = ev.target; const s = sel(t);
      t.style.setProperty('display', 'none', 'important');
      send({ t: 'hidden', selector: s, host: location.hostname });
    };
    document.addEventListener('touchstart', mark, true);
    document.addEventListener('click', h, true);
  }

  // 网站图标：取最大的 icon / apple-touch-icon
  function icon() {
    let best = null, size = -1;
    document.querySelectorAll('link[rel~="icon"],link[rel="apple-touch-icon"],link[rel="apple-touch-icon-precomposed"],link[rel="shortcut icon"]').forEach(l => {
      const u = abs(l.getAttribute('href')); if (!u) return;
      let s = 16;
      const m = (l.getAttribute('sizes') || '').match(/(\d+)/);
      if (m) s = parseInt(m[1]); else if (/apple/.test(l.rel)) s = 180;
      if (/\.svg(\?|$)/i.test(u)) s = Math.min(s, 15); // 安卓解不了 svg，排后面
      if (s > size) { size = s; best = u; }
    });
    send({ t: 'icon', url: best || (location.origin + '/favicon.ico'), host: location.hostname });
  }
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', icon); else icon();
})();
