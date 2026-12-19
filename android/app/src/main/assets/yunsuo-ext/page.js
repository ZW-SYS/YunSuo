// document_start 同步执行：元素隐藏、强制暗色、强制长按菜单、成人站弹窗/跳转防护
(function () {
  if (window.__ysPage) return;
  window.__ysPage = 1;
  const C = window.__ysCfg || {};
  const host = location.hostname.toLowerCase();
  if (!window.__ysEvents) window.__ysEvents = [];
  const emit = m => { try { window.__ysEvents.push(m); } catch (e) {} };

  function addStyle(css, id) {
    const s = document.createElement('style');
    s.id = id; s.textContent = css;
    (document.head || document.documentElement).appendChild(s);
    return s;
  }

  // 元素隐藏（按站点）
  const sels = [];
  Object.keys(C.hide || {}).forEach(k => { if (host === k || host.endsWith('.' + k)) sels.push.apply(sels, C.hide[k]); });
  if (sels.length) addStyle(sels.join(',') + '{display:none!important}', '__ys_hide');

  // 强制暗色：反色 + 图片视频再反回来；网页本来就是暗色时撤掉
  if (C.dark) {
    const st = addStyle('html{filter:invert(.92) hue-rotate(180deg)!important;background:#fff!important}' +
      'img,video,picture,canvas,iframe,embed,object,svg image,[style*="background-image"]{filter:invert(1) hue-rotate(180deg)!important}', '__ys_dark');
    const check = () => {
      try {
        st.disabled = true;
        const pick = el => el ? getComputedStyle(el).backgroundColor : '';
        let c = pick(document.body);
        if (!c || c === 'rgba(0, 0, 0, 0)' || c === 'transparent') c = pick(document.documentElement);
        const m = (c || '').match(/\d+(\.\d+)?/g);
        let dark = false;
        if (m && m.length >= 3 && (m.length < 4 || parseFloat(m[3]) > 0.5)) {
          const l = (0.299 * m[0] + 0.587 * m[1] + 0.114 * m[2]) / 255;
          dark = l < 0.4;
        }
        st.disabled = dark;
      } catch (e) { st.disabled = false; }
    };
    window.addEventListener('DOMContentLoaded', check);
    window.addEventListener('load', check);
  }

  // 强制长按菜单：不让网页屏蔽长按 / 选择 / 复制
  if (C.forceMenu) {
    ['contextmenu', 'selectstart', 'copy', 'dragstart'].forEach(ev =>
      window.addEventListener(ev, e => e.stopImmediatePropagation(), true));
    addStyle('*{-webkit-touch-callout:default!important;-webkit-user-select:auto!important;user-select:auto!important}', '__ys_menu');
  }

  // 防指纹：隐藏自动化痕迹（navigator.webdriver 恒为 false）
  if (C.antiFp) {
    try {
      const W = window.wrappedJSObject;
      const desc = new W.Object();
      desc.get = exportFunction(function () { return false; }, W);
      desc.configurable = true; desc.enumerable = true;
      W.Object.defineProperty(W.Navigator.prototype, 'webdriver', desc);
    } catch (e) {}
  }

  // 成人站弹窗广告防护
  if (Array.isArray(C.adult)) {
    const AD = C.adult;
    const adHost = h => !!h && AD.some(d => h === d || h.endsWith('.' + d));
    const isAd = u => { try { return adHost(new URL(u, location.href).hostname.toLowerCase()); } catch (e) { return false; } };
    const active = () => { try { return navigator.userActivation ? navigator.userActivation.isActive : true; } catch (e) { return true; } };
    const W = window.wrappedJSObject;
    try {
      const fakeWin = cloneInto({ closed: true, close() {}, focus() {}, blur() {}, postMessage() {}, location: { href: '' } }, window, { cloneFunctions: true });
      // 非用户手势、或打开广告联盟域名的 window.open 一律给个假窗口
      exportFunction(function (url, target, features) {
        const u = url == null ? '' : String(url);
        if (!active() || (u && isAd(u))) { emit({ t: 'popup', url: u }); return fakeWin; }
        return window.open(u, target, features);
      }, W, { defineAs: 'open' });
      // 刷历史记录劫持返回键
      let n = 0, t0 = 0;
      const push = W.history.pushState;
      exportFunction(function (a, b, c) {
        const now = Date.now();
        if (now - t0 > 2000) { n = 0; t0 = now; }
        if (!active() && ++n > 3) return;
        return push.call(W.history, a, b, c);
      }, W.history, { defineAs: 'pushState' });
    } catch (e) {}
    // 离开页面时的挽留对话框
    window.addEventListener('beforeunload', e => e.stopImmediatePropagation(), true);
    // 点击劫持：广告链接、透明全屏遮罩
    const overlay = el => {
      try {
        const cs = getComputedStyle(el), r = el.getBoundingClientRect();
        if (cs.position !== 'fixed' && cs.position !== 'absolute') return false;
        if (r.width < innerWidth * 0.6 || r.height < innerHeight * 0.6) return false;
        if (el.tagName === 'VIDEO' || el.querySelector('video')) return false;
        const clear = parseFloat(cs.opacity) < 0.2 || cs.backgroundColor === 'rgba(0, 0, 0, 0)' || cs.backgroundColor === 'transparent';
        const link = el.tagName === 'A' ? el : el.querySelector('a[target=_blank],a[href^="http"]');
        return clear && !!link && !el.innerText.trim();
      } catch (e) { return false; }
    };
    window.addEventListener('click', e => {
      let el = e.target;
      for (let i = 0; el && el.nodeType === 1 && i < 8; i++, el = el.parentElement) {
        if (el.tagName === 'A' && el.href && isAd(el.href)) {
          e.preventDefault(); e.stopImmediatePropagation(); emit({ t: 'popup', url: el.href }); return;
        }
        if (overlay(el)) { e.preventDefault(); e.stopImmediatePropagation(); el.remove(); emit({ t: 'popup', url: '' }); return; }
      }
    }, true);
  }
})();
