/* 液态玻璃（Liquid Glass）—— 可选增强层
 * 说明：v2.2 起 WebUI 主题是深色《星月夜》，默认不引用本文件，
 *       保留它是为了在浅色/玻璃主题下随时启用（给元素加 data-glass 即可）。
 * -------------------------------------------------------------
 */
/* =============================================================
 * 液态玻璃（Liquid Glass）
 * -------------------------------------------------------------
 * 取自 rdev/liquid-glass-react 的思路，纯原生重写、不依赖 React / 打包器：
 *   1) 用 canvas 2D 生成一张「边缘折射」位移图（圆角矩形 SDF，中心不动、越靠边偏移越大）；
 *   2) 每个玻璃面插入一层 .lg-warp，给它 backdrop-filter: blur + saturate 做磨砂；
 *   3) 再用 SVG feImage + feDisplacementMap 把磨砂层按位移图掰弯，形成玻璃边缘的折射。
 * 不需要 WebGL：那套库本身也是 canvas2D 生成位移图 + SVG 滤镜，不是 WebGL。
 * 老 WebView 不支持 backdrop-filter 时整段自动跳过，页面按原样式显示，不会白屏。
 * ============================================================= */
(function () {
  'use strict';
  if (window.__iqooGlass) { return; }
  window.__iqooGlass = 1;

  var NS = 'http://www.w3.org/2000/svg';
  var XLINK = 'http://www.w3.org/1999/xlink';
  var MAP_URL = '';
  var DEFS = null;
  var SEQ = 0;
  var MAX_GLASS = 24;

  function hasGlass() {
    try {
      return !!(window.CSS && CSS.supports &&
        (CSS.supports('backdrop-filter', 'blur(4px)') ||
         CSS.supports('-webkit-backdrop-filter', 'blur(4px)')));
    } catch (e) { return false; }
  }

  /* ---------- 位移图：圆角矩形边缘的折射偏移 ---------- */
  function buildMap() {
    var W = 168, H = 168;
    var c = document.createElement('canvas');
    c.width = W; c.height = H;
    var ctx = c.getContext('2d');
    if (!ctx) { return ''; }
    var img = ctx.createImageData(W, H);
    var d = img.data;
    var RAD = 0.62;      // 圆角（归一化后）
    var BEVEL = 0.55;    // 边缘倒角宽度

    for (var y = 0; y < H; y++) {
      for (var x = 0; x < W; x++) {
        var px = ((x + 0.5) / W - 0.5) * 2;
        var py = ((y + 0.5) / H - 0.5) * 2;

        // 圆角矩形 SDF（半边长 1.0）
        var qx = Math.abs(px) - 1 + RAD;
        var qy = Math.abs(py) - 1 + RAD;
        var mx = Math.max(qx, 0), my = Math.max(qy, 0);
        var sd = Math.sqrt(mx * mx + my * my) + Math.min(Math.max(qx, qy), 0) - RAD;

        // 只在「边内侧 BEVEL 宽」的带子里给位移，中间是平的
        var t = 1 + sd / BEVEL;
        var mag = 0;
        if (t > 0 && t < 1) { mag = Math.sin(Math.PI * t); }

        // 折射方向：沿 SDF 外法线（近似用位置方向）
        var len = Math.sqrt(px * px + py * py) || 1;
        var nx = px / len, ny = py / len;
        if (mag > 0) {
          // 贴近四边时，法线更接近轴向，避免角落拉扯过猛
          var ax = Math.max(-1, Math.min(1, px));
          var ay = Math.max(-1, Math.min(1, py));
          var al = Math.sqrt(ax * ax + ay * ay) || 1;
          nx = ax / al; ny = ay / al;
        }

        var ox = nx * mag * 0.5;   // [-0.5, 0.5]
        var oy = ny * mag * 0.5;
        var i = (y * W + x) * 4;
        d[i]     = Math.round((ox + 0.5) * 255);
        d[i + 1] = Math.round((oy + 0.5) * 255);
        d[i + 2] = Math.round((oy + 0.5) * 255);
        d[i + 3] = 255;
      }
    }
    ctx.putImageData(img, 0, 0);
    try { return c.toDataURL('image/png'); } catch (e) { return ''; }
  }

  function ensureDefs() {
    if (DEFS) { return DEFS; }
    var host = document.createElement('div');
    host.id = 'lgDefs';
    host.setAttribute('aria-hidden', 'true');
    host.style.cssText = 'position:fixed;left:-9999px;top:-9999px;width:0;height:0;overflow:hidden;pointer-events:none';
    var svg = document.createElementNS(NS, 'svg');
    svg.setAttribute('width', '0');
    svg.setAttribute('height', '0');
    DEFS = document.createElementNS(NS, 'defs');
    svg.appendChild(DEFS);
    host.appendChild(svg);
    document.body.appendChild(host);
    return DEFS;
  }

  function makeFilter(scale) {
    var id = 'lgFilter' + (++SEQ);
    var f = document.createElementNS(NS, 'filter');
    f.setAttribute('id', id);
    f.setAttribute('x', '-20%');
    f.setAttribute('y', '-20%');
    f.setAttribute('width', '140%');
    f.setAttribute('height', '140%');
    f.setAttribute('color-interpolation-filters', 'sRGB');

    var im = document.createElementNS(NS, 'feImage');
    im.setAttribute('href', MAP_URL);
    im.setAttributeNS(XLINK, 'xlink:href', MAP_URL);
    im.setAttribute('x', '0');
    im.setAttribute('y', '0');
    im.setAttribute('width', '100%');
    im.setAttribute('height', '100%');
    im.setAttribute('preserveAspectRatio', 'none');
    im.setAttribute('result', 'LG_MAP');

    var dm = document.createElementNS(NS, 'feDisplacementMap');
    dm.setAttribute('in', 'SourceGraphic');
    dm.setAttribute('in2', 'LG_MAP');
    dm.setAttribute('scale', String(scale));
    dm.setAttribute('xChannelSelector', 'R');
    dm.setAttribute('yChannelSelector', 'B');

    f.appendChild(im);
    f.appendChild(dm);
    ensureDefs().appendChild(f);
    return id;
  }

  function upgrade(el) {
    if (!el || el.__lgDone) { return; }
    if (SEQ >= MAX_GLASS) { return; }
    var r = el.getBoundingClientRect();
    if (r.width < 40 || r.height < 30) { return; }
    el.__lgDone = 1;

    var strong = el.getAttribute('data-glass') === 'strong';
    var scale = strong ? 10 : 18;

    var warp = el.querySelector(':scope > .lg-warp');
    if (!warp) {
      warp = document.createElement('span');
      warp.className = 'lg-warp';
      el.insertBefore(warp, el.firstChild);
    }
    el.classList.add('lg-on');
    if (strong) { el.classList.add('lg-strong'); }

    var blur = strong ? 'blur(22px) saturate(165%)' : 'blur(16px) saturate(180%)';
    warp.style.webkitBackdropFilter = blur;
    warp.style.backdropFilter = blur;
    // 大面板（抽屉）只用磨砂：面积太大，再叠位移图会明显拖慢滑动
    if (!strong) {
      try {
        warp.style.filter = 'url(#' + makeFilter(scale) + ')';
      } catch (e) { /* 滤镜不支持就只留磨砂 */ }
    }
  }

  function scan(root) {
    if (!root || !root.querySelectorAll) { return; }
    if (root.matches && root.matches('[data-glass]')) { upgrade(root); }
    var list = root.querySelectorAll('[data-glass]');
    for (var i = 0; i < list.length; i++) { upgrade(list[i]); }
  }

  function boot() {
    if (!hasGlass()) { return; }
    MAP_URL = buildMap();
    if (!MAP_URL) { return; }
    scan(document);

    var ob = new MutationObserver(function (muts) {
      for (var i = 0; i < muts.length; i++) {
        var added = muts[i].addedNodes;
        for (var j = 0; j < added.length; j++) {
          if (added[j].nodeType === 1) { scan(added[j]); }
        }
      }
    });
    ob.observe(document.body, { childList: true, subtree: true });
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', boot);
  } else {
    boot();
  }
})();
