/* =============================================================
 * 星月夜 · 背景动效 v2.2（纯装饰层，与业务逻辑完全隔离）
 * 作者：雪花
 *
 * v2.1 遗留的三个真实毛病，这一版按「全部画进画布」重做：
 *   1. 柏树 / 村庄 / 窗火是 <i> 半透明层 + 各自的 transform 动画，
 *      在 WebView 合成器里会被糊成一条黑柱、一条黑带，看不出是柏树和村子。
 *      现在柏树、村庄、月亮、星辰、流星全部由 canvas 亲手画。
 *   2. .bg 上挂了 30s 的 scale 呼吸，而 #sky 按 innerWidth 定尺寸，
 *      缩放后画布边缘会露出底色（右上角那条发暗的边就是这么来的）。
 *      现在视差改在 canvas 内部做，.bg 不再有任何变换。
 *   3. 旧版只有「几乎看不见的底纹 + 两三个旋涡」，整体看着是静止的。
 *      现在 5~7 个大旋涡 + 一圈环绕小旋涡，各自沿椭圆轨道游走、正反自转、
 *      螺旋半径与笔触粗细呼吸；再叠一层全屏流场笔触（方向随位置变化），
 *      天空是真的在流。
 *
 * 动态清单：
 *   夜空色温呼吸 / 全屏流场笔触漂移回卷 / 主旋涡自转+游走+呼吸 /
 *   环绕小旋涡反向慢转 / 风带摇摆 / 星辰呼吸漂移+十字星芒伸缩 /
 *   随机流星 / 月亮光晕脉动+月晕旋转 / 柏树火苗状摆动 /
 *   村庄窗火明灭+炊烟螺旋上升 / 整体极缓慢视差
 *
 * 性能与兼容：
 *   - 帧率上限 30fps，DPR 上限 1.6，笔触数量随屏幕面积自适应
 *   - 页面隐藏立即暂停；「减弱动效」时只画一帧静态图
 *   - 零网络请求，只用 canvas 2D 基础 API，老 WebView 也能跑
 *   - 只读 #statusTag 的 class 判断是否在充电给 <body> 打 .chg，
 *     不写任何业务状态
 * ============================================================= */
(function () {
  'use strict';

  var cv = document.getElementById('sky');
  if (!cv || !cv.getContext) { return; }
  var ctx = cv.getContext('2d');
  if (!ctx) { return; }

  var W = 360, H = 640, DPR = 1;
  var stars = [];
  var bigStars = [];
  var swirls = [];
  var winds = [];
  var strokes = [];
  var meteors = [];
  var chimneys = [];
  var clock = 0;
  var raf = null;
  var running = false;
  var lastTs = 0;
  var FRAME_MS = 1000 / 30;
  /* =============================================================
   * 性能闸门（v2.3 新增）
   * -------------------------------------------------------------
   * 面板（sheet）打开时，屏幕上同时有：canvas 全屏重绘 + 磨砂 backdrop-filter
   * + 卡片 sheen 流光 + 位移滤镜，合成器忙不过来 → 打开面板会闪、会卡。
   * 这里提供两档降级：
   *   slow()  → 降到约 12fps（打开面板时调用，视觉上仍在流动，但省 60% 绘制）
   *   pause() → 完全停绘（拖动/滚动长列表时调用）
   * 面板关闭后 restore() 回正常 30fps。
   * ============================================================= */
  var IDLE_MS = 1000 / 30;
  var SLOW_MS = 1000 / 12;
  var curFrameMs = IDLE_MS;
  var paused = false;

  function slow() { curFrameMs = SLOW_MS; }
  function restore() { curFrameMs = IDLE_MS; paused = false; }
  function pause() { paused = true; }
  function resume() { paused = false; }
  var meteorT = 4;
  var reduced = false;

  /* v2.5：星空配色跟着 UI 一起降饱和。
     旧版 GOLD(242,193,78) / CYAN(127,212,232) / VIOLET(196,183,255) 都是高饱和霓虹色，
     在深色背景上非常抢眼，和「低调、手作感」的目标冲突。
     现在整体压低饱和度、往暖灰方向偏，只保留梵高原画里那种「浑浊但有光」的质感。 */
  var GOLD = '216,180,106';
  var CYAN = '143,184,196';
  var VIOLET = '170,158,196';
  var IVORY = '245,238,220';
  var TINTS = [IVORY, GOLD, CYAN, VIOLET];
  var BRUSH = [GOLD, CYAN, VIOLET, IVORY];

  try {
    var mq = window.matchMedia ? window.matchMedia('(prefers-reduced-motion: reduce)') : null;
    if (mq) {
      reduced = !!mq.matches;
      var onMq = function (e) {
        reduced = !!e.matches;
        if (reduced) { stop(); paint(clock); } else { start(); }
      };
      if (mq.addEventListener) { mq.addEventListener('change', onMq); }
      else if (mq.addListener) { mq.addListener(onMq); }
    }
  } catch (e) { reduced = false; }

  function rnd(a, b) { return a + Math.random() * (b - a); }
  function pick(arr) { return arr[Math.floor(Math.random() * arr.length)]; }

  function sizeUp() {
    DPR = Math.min(window.devicePixelRatio || 1, 1.6);
    W = window.innerWidth || document.documentElement.clientWidth || 360;
    H = window.innerHeight || document.documentElement.clientHeight || 640;
    cv.width = Math.max(1, Math.round(W * DPR));
    cv.height = Math.max(1, Math.round(H * DPR));
    cv.style.width = W + 'px';
    cv.style.height = H + 'px';
    ctx.setTransform(DPR, 0, 0, DPR, 0, 0);
  }

  function areaScale() {
    var sc = (W * H) / (390 * 780);
    if (sc < 0.62) { sc = 0.62; }
    if (sc > 1.7) { sc = 1.7; }
    return sc;
  }

  /* 流场：梵高那种「方向大体一致、又互相缠绕」的天。
     给一个点，返回该点笔触应该朝的方向（弧度）。 */
  function flowAt(x, y, t) {
    var nx = x / Math.max(1, W);
    var ny = y / Math.max(1, H);
    var a = Math.sin(nx * 5.4 + t * 0.16) * 0.62 +
            Math.cos(ny * 4.2 - t * 0.11) * 0.55 +
            Math.sin((nx + ny) * 3.1 + t * 0.08) * 0.34;
    return a + Math.PI * 0.10;
  }

  /* ---------------- 场景构建 ---------------- */
  function build() {
    var i;
    var sc = areaScale();

    /* 星辰 */
    stars = [];
    bigStars = [];
    /* v2.5：星星数量从 7600 一档降到 9800 一档，密度略降。
       原来近 90 颗星在 UI 后面同时呼吸，视觉上很吵；
       减少一些之后，天空更「安静」，前景卡片才是主角。 */
    var n = Math.round(W * H / 9800);
    if (n < 40) { n = 40; }
    if (n > 86) { n = 86; }
    for (i = 0; i < n; i++) {
      var rr = rnd(0.55, 2.1);
      var s = {
        x: rnd(-10, W + 10),
        y: rnd(-6, H * 0.86),
        r: rr,
        ph: rnd(0, 6.2832),
        sp: rnd(0.45, 1.5),
        tint: pick(TINTS),
        drift: rnd(4, 16)
      };
      stars.push(s);
      if (rr > 1.55) { bigStars.push(s); }
    }

    /* 主旋涡：沿椭圆轨道游走 + 正反自转 + 半径/笔宽呼吸 */
    swirls = [];
    var mainN = W < 400 ? 4 : (W < 700 ? 5 : 7);
    for (i = 0; i < mainN; i++) {
      swirls.push({
        layer: 1,
        ox: rnd(W * 0.10, W * 0.90),
        oy: rnd(H * 0.05, H * 0.66),
        ax: rnd(W * 0.04, W * 0.13),
        ay: rnd(H * 0.02, H * 0.07),
        op: rnd(0, 6.2832),
        osp: rnd(0.05, 0.13),
        r: rnd(34, 76) * (W < 420 ? 0.86 : 1),
        turns: rnd(1.9, 2.9),
        rot: rnd(0, 6.2832),
        spd: rnd(0.14, 0.30) * (i % 2 ? -1 : 1),
        dir: (i % 2 ? -1 : 1),
        a: rnd(0.10, 0.19),
        w: rnd(2.6, 4.8),
        wPh: rnd(0, 6.2832),
        rPh: rnd(0, 6.2832),
        tint: Math.random() < 0.42 ? GOLD : (Math.random() < 0.5 ? CYAN : VIOLET)
      });
    }

    /* 环绕小旋涡：更慢、更淡、反向，做纵深 */
    var ringN = Math.round(6 * sc);
    if (ringN < 4) { ringN = 4; }
    if (ringN > 10) { ringN = 10; }
    for (i = 0; i < ringN; i++) {
      swirls.push({
        layer: 0,
        ox: rnd(0, W),
        oy: rnd(H * 0.03, H * 0.80),
        ax: rnd(W * 0.03, W * 0.10),
        ay: rnd(H * 0.015, H * 0.05),
        op: rnd(0, 6.2832),
        osp: rnd(0.04, 0.10),
        r: rnd(12, 34),
        turns: rnd(1.2, 2.1),
        rot: rnd(0, 6.2832),
        spd: -rnd(0.06, 0.16),
        dir: -1,
        a: rnd(0.06, 0.12),
        w: rnd(1.2, 2.4),
        wPh: rnd(0, 6.2832),
        rPh: rnd(0, 6.2832),
        tint: Math.random() < 0.4 ? GOLD : (Math.random() < 0.5 ? CYAN : VIOLET)
      });
    }

    /* 风带 */
    winds = [];
    var wn = W < 420 ? 6 : 9;
    for (i = 0; i < wn; i++) {
      winds.push({
        y: rnd(H * 0.08, H * 0.92),
        amp: rnd(9, 26),
        len: rnd(W * 0.5, W * 1.15),
        a: rnd(0.05, 0.11),
        ph: rnd(0, 6.2832),
        sp: rnd(0.05, 0.16),
        sway: rnd(0.02, 0.07),
        w: rnd(1.2, 2.8),
        tint: Math.random() < 0.5 ? CYAN : GOLD
      });
    }

    /* 全屏流场笔触：「天在流」最主要的观感来源 */
    strokes = [];
    var sn = Math.round(W * H / 2400);
    if (sn < 70) { sn = 70; }
    if (sn > 150) { sn = 150; }
    for (i = 0; i < sn; i++) {
      strokes.push({
        x: rnd(-20, W + 20),
        y: rnd(-20, H * 0.95),
        len: rnd(7, 26),
        sp: rnd(2.5, 9),
        a: rnd(0.05, 0.16),
        w: rnd(0.9, 2.6),
        ph: rnd(0, 6.2832),
        tint: pick(BRUSH)
      });
    }

    /* 炊烟位置 */
    chimneys = [];
    var cn = W < 420 ? 2 : 3;
    var cxs = [0.22, 0.46, 0.68];
    for (i = 0; i < cn; i++) {
      chimneys.push({ x: W * cxs[i], ph: rnd(0, 6.2832) });
    }

    meteors = [];
    meteorT = rnd(3, 6);
  }

  /* ---------------- 夜空底色 ---------------- */
  function drawSkyBase(t) {
    var breathe = (Math.sin(t * 0.055) + 1) / 2;
    var g = ctx.createLinearGradient(0, 0, W * 0.35, H);
    g.addColorStop(0, 'rgb(' + Math.round(10 + breathe * 8) + ',' +
                        Math.round(18 + breathe * 12) + ',' +
                        Math.round(52 + breathe * 14) + ')');
    g.addColorStop(0.48, '#0a1234');
    g.addColorStop(1, '#050b1e');
    ctx.fillStyle = g;
    ctx.fillRect(0, 0, W, H);

    /* 左上群青、右上靛蓝两团冷光，缓慢漂移 */
    var p1x = W * (0.18 + Math.sin(t * 0.03) * 0.06);
    var p1y = H * (0.02 + Math.cos(t * 0.026) * 0.03);
    var rg = ctx.createRadialGradient(p1x, p1y, 0, p1x, p1y, Math.max(W, H) * 0.72);
    rg.addColorStop(0, 'rgba(30,48,120,0.55)');
    rg.addColorStop(0.55, 'rgba(24,38,100,0.18)');
    rg.addColorStop(1, 'rgba(24,38,100,0)');
    ctx.fillStyle = rg;
    ctx.fillRect(0, 0, W, H);

    var p2x = W * (0.95 + Math.cos(t * 0.021) * 0.05);
    var p2y = H * (0.10 + Math.sin(t * 0.028) * 0.04);
    var rg2 = ctx.createRadialGradient(p2x, p2y, 0, p2x, p2y, Math.max(W, H) * 0.55);
    rg2.addColorStop(0, 'rgba(24,52,132,0.40)');
    rg2.addColorStop(1, 'rgba(24,52,132,0)');
    ctx.fillStyle = rg2;
    ctx.fillRect(0, 0, W, H);
  }

  /* ---------------- 流场笔触 ---------------- */
  function drawFlowStrokes(t) {
    for (var i = 0; i < strokes.length; i++) {
      var s = strokes[i];
      var ang = flowAt(s.x, s.y, t);
      /* 沿流场方向漂移，出场后从另一侧回卷 */
      s.x += Math.cos(ang) * s.sp * 0.045;
      s.y += Math.sin(ang) * s.sp * 0.045;
      if (s.x < -30) { s.x = W + 25; }
      if (s.x > W + 30) { s.x = -25; }
      if (s.y < -30) { s.y = H * 0.94 + 20; }
      if (s.y > H) { s.y = -20; }

      var len = s.len * (0.85 + 0.30 * Math.sin(t * 0.7 + s.ph));
      var a = s.a * (0.55 + 0.45 * Math.sin(t * 0.5 + s.ph));
      ctx.strokeStyle = 'rgba(' + s.tint + ',' + a.toFixed(3) + ')';
      ctx.lineWidth = s.w;
      ctx.lineCap = 'round';
      ctx.beginPath();
      ctx.moveTo(s.x, s.y);
      var mx = s.x + Math.cos(ang) * len * 0.55 - Math.sin(ang) * len * 0.26;
      var my = s.y + Math.sin(ang) * len * 0.55 + Math.cos(ang) * len * 0.26;
      ctx.quadraticCurveTo(mx, my, s.x + Math.cos(ang) * len, s.y + Math.sin(ang) * len);
      ctx.stroke();
    }
  }

  /* ---------------- 旋涡 ---------------- */
  function drawSwirl(s, t) {
    var x = s.ox + Math.sin(t * s.osp + s.op) * s.ax;
    var y = s.oy + Math.cos(t * s.osp * 0.78 + s.op * 1.37) * s.ay;
    var rScale = 1 + 0.14 * Math.sin(t * 0.42 + s.rPh);
    var wScale = 1 + 0.28 * Math.sin(t * 0.62 + s.wPh);

    ctx.save();
    ctx.translate(x, y);
    ctx.rotate(s.rot + t * s.spd);
    ctx.strokeStyle = 'rgba(' + s.tint + ',' + s.a + ')';
    ctx.lineWidth = s.w * wScale;
    ctx.lineCap = 'round';
    ctx.beginPath();
    var steps = 30;
    var first = true;
    for (var i = 0; i <= steps; i++) {
      var p = i / steps;
      var ang = p * s.turns * 6.2832 * s.dir;
      var r2 = s.r * rScale * (0.20 + 0.80 * p);
      var px = Math.cos(ang) * r2;
      var py = Math.sin(ang) * r2 * 0.62;
      if (first) { ctx.moveTo(px, py); first = false; } else { ctx.lineTo(px, py); }
    }
    ctx.stroke();

    /* 主旋涡再补一圈细笔：梵高的旋涡从来不是一条线 */
    if (s.layer === 1) {
      ctx.strokeStyle = 'rgba(' + s.tint + ',' + (s.a * 0.45).toFixed(3) + ')';
      ctx.lineWidth = Math.max(0.8, s.w * 0.4);
      ctx.beginPath();
      first = true;
      for (var j = 0; j <= steps; j++) {
        var q = j / steps;
        var a2 = q * s.turns * 6.2832 * s.dir + 0.5;
        var r3 = s.r * rScale * (0.55 + 0.55 * q);
        var qx = Math.cos(a2) * r3;
        var qy = Math.sin(a2) * r3 * 0.62;
        if (first) { ctx.moveTo(qx, qy); first = false; } else { ctx.lineTo(qx, qy); }
      }
      ctx.stroke();
    }
    ctx.restore();
  }

  /* ---------------- 风带 ---------------- */
  function drawWind(w, t) {
    var x0 = -W * 0.15 + Math.sin(t * w.sway + w.ph) * (W * 0.06);
    var y0 = w.y + Math.sin(t * w.sp + w.ph) * w.amp;
    ctx.strokeStyle = 'rgba(' + w.tint + ',' + w.a + ')';
    ctx.lineWidth = w.w;
    ctx.lineCap = 'round';
    ctx.beginPath();
    ctx.moveTo(x0, y0);
    ctx.bezierCurveTo(
      x0 + w.len * 0.3, y0 - w.amp * 2.2,
      x0 + w.len * 0.6, y0 + w.amp * 2.2,
      x0 + w.len, y0 - w.amp * 0.5
    );
    ctx.stroke();
  }

  /* ---------------- 星辰 ---------------- */
  function starPos(s, t) {
    return {
      x: s.x + Math.sin(t * 0.11 + s.ph) * s.drift,
      y: s.y + Math.cos(t * 0.085 + s.ph) * (s.drift * 0.45),
      b: 1 + 0.42 * Math.sin(t * s.sp + s.ph)
    };
  }

  function drawStar(s, t) {
    var p = starPos(s, t);
    var r = s.r * p.b;
    ctx.fillStyle = 'rgba(' + s.tint + ',0.055)';
    ctx.beginPath(); ctx.arc(p.x, p.y, r * 4.0, 0, 6.2832); ctx.fill();
    ctx.fillStyle = 'rgba(' + s.tint + ',0.14)';
    ctx.beginPath(); ctx.arc(p.x, p.y, r * 2.05, 0, 6.2832); ctx.fill();

    var core = 0.48 + 0.46 * (p.b / 1.42);
    if (core < 0.2) { core = 0.2; }
    if (core > 0.97) { core = 0.97; }
    ctx.fillStyle = 'rgba(' + s.tint + ',' + core.toFixed(3) + ')';
    ctx.beginPath(); ctx.arc(p.x, p.y, r, 0, 6.2832); ctx.fill();
  }

  function drawStarBurst(s, t) {
    var p = starPos(s, t);
    var r = s.r * p.b;
    var L = r * (4.6 + 1.6 * p.b);
    var alpha = 0.08 + 0.18 * (p.b - 0.58) / 0.84;
    if (alpha < 0.04) { alpha = 0.04; }
    ctx.strokeStyle = 'rgba(' + s.tint + ',' + alpha.toFixed(3) + ')';
    ctx.lineWidth = 1;
    ctx.lineCap = 'round';
    ctx.beginPath();
    ctx.moveTo(p.x - L, p.y); ctx.lineTo(p.x + L, p.y);
    ctx.moveTo(p.x, p.y - L); ctx.lineTo(p.x, p.y + L);
    ctx.stroke();

    /* 短斜芒，让星芒不只是个「加号」 */
    var D = L * 0.45;
    ctx.strokeStyle = 'rgba(' + s.tint + ',' + (alpha * 0.55).toFixed(3) + ')';
    ctx.beginPath();
    ctx.moveTo(p.x - D, p.y - D); ctx.lineTo(p.x + D, p.y + D);
    ctx.moveTo(p.x - D, p.y + D); ctx.lineTo(p.x + D, p.y - D);
    ctx.stroke();
  }

  /* ---------------- 月亮 ---------------- */
  function drawMoon(t) {
    var mx = W * 0.79;
    var my = H * 0.135;
    var mr = 24 * (W / 390);
    if (mr < 14) { mr = 14; }
    if (mr > 42) { mr = 42; }
    var pulse = 1 + 0.075 * Math.sin(t * 0.55);

    var halo = ctx.createRadialGradient(mx, my, mr * 0.8, mx, my, mr * 5.2 * pulse);
    halo.addColorStop(0, 'rgba(246,226,160,0.20)');
    halo.addColorStop(0.35, 'rgba(242,193,78,0.09)');
    halo.addColorStop(1, 'rgba(242,193,78,0)');
    ctx.fillStyle = halo;
    ctx.beginPath(); ctx.arc(mx, my, mr * 5.2 * pulse, 0, 6.2832); ctx.fill();

    /* 月晕弧线缓慢旋转 */
    ctx.save();
    ctx.translate(mx, my);
    ctx.rotate(t * 0.07);
    ctx.strokeStyle = 'rgba(246,226,160,0.16)';
    ctx.lineWidth = 1.5;
    ctx.lineCap = 'round';
    for (var i = 0; i < 6; i++) {
      var a0 = i * 1.0472;
      ctx.beginPath();
      ctx.arc(0, 0, mr * 2.15 * pulse, a0, a0 + 0.5);
      ctx.stroke();
    }
    ctx.restore();

    /* 月盘 */
    var g = ctx.createRadialGradient(mx - mr * 0.3, my - mr * 0.3, mr * 0.12, mx, my, mr);
    g.addColorStop(0, '#fff8dd');
    g.addColorStop(0.55, '#f7e2a0');
    g.addColorStop(1, '#e6bd5e');
    ctx.fillStyle = g;
    ctx.beginPath(); ctx.arc(mx, my, mr, 0, 6.2832); ctx.fill();

    /* 环形山 */
    ctx.fillStyle = 'rgba(214,178,96,0.55)';
    ctx.beginPath(); ctx.arc(mx + mr * 0.33, my - mr * 0.24, mr * 0.19, 0, 6.2832); ctx.fill();
    ctx.beginPath(); ctx.arc(mx - mr * 0.30, my + mr * 0.28, mr * 0.12, 0, 6.2832); ctx.fill();
    ctx.beginPath(); ctx.arc(mx - mr * 0.12, my - mr * 0.42, mr * 0.08, 0, 6.2832); ctx.fill();
  }

  /* ---------------- 柏树（画在画布上，不是 CSS 黑柱子） ---------------- */
  function drawCypress(t) {
    var baseX = W * 0.075;
    var baseY = H + 4;
    var hgt = Math.min(H * 0.42, 260);
    var wid = Math.min(W * 0.115, 44);
    var sway = Math.sin(t * 0.42) * 3.2;

    var layers = 9;
    for (var i = layers; i >= 0; i--) {
      var p = i / layers;
      var w = wid * (1 - p * 0.72);
      var y0 = baseY - hgt * p;
      var y1 = baseY - hgt * (p + 0.14);
      var cx = baseX + sway * p * p;
      var bend = Math.sin(t * 0.9 + p * 3.4) * (wid * 0.35) * p;
      ctx.fillStyle = 'rgba(4,12,30,' + (0.55 + 0.32 * (1 - p)).toFixed(3) + ')';
      ctx.beginPath();
      ctx.moveTo(cx - w, y0);
      ctx.quadraticCurveTo(cx - w * 0.55 + bend, (y0 + y1) / 2, cx - w * 0.16 + bend * 1.4, y1);
      ctx.quadraticCurveTo(cx + bend * 1.4, y1 - 6, cx + w * 0.16 + bend * 1.4, y1);
      ctx.quadraticCurveTo(cx + w * 0.55 + bend, (y0 + y1) / 2, cx + w, y0);
      ctx.closePath();
      ctx.fill();
    }

    /* 树梢一点暗绿反光，让它不是纯黑 */
    ctx.strokeStyle = 'rgba(110,150,120,' + (0.10 + 0.06 * Math.sin(t * 0.8)).toFixed(3) + ')';
    ctx.lineWidth = 1.4;
    ctx.lineCap = 'round';
    for (var k = 0; k < 7; k++) {
      var kp = 0.18 + k * 0.11;
      var ky = baseY - hgt * kp;
      var kx = baseX + sway * kp * kp;
      var kw = wid * (1 - kp * 0.72) * 0.9;
      ctx.beginPath();
      ctx.moveTo(kx - kw, ky);
      ctx.quadraticCurveTo(kx + Math.sin(t * 1.1 + k) * kw * 0.5, ky - 5, kx + kw, ky - 2);
      ctx.stroke();
    }
  }

  /* ---------------- 村庄 + 窗火 + 炊烟 ---------------- */
  function drawVillage(t) {
    var groundY = H;
    var houses = [
      { x: 0.13, w: 0.13, h: 0.085 },
      { x: 0.26, w: 0.17, h: 0.055 },
      { x: 0.40, w: 0.11, h: 0.100 },
      { x: 0.53, w: 0.19, h: 0.048 },
      { x: 0.68, w: 0.14, h: 0.075 },
      { x: 0.82, w: 0.10, h: 0.062 }
    ];
    var i, hs, hw, hh, x, y;

    /* 远处低矮丘陵 */
    ctx.fillStyle = 'rgba(6,14,34,0.85)';
    ctx.beginPath();
    ctx.moveTo(0, groundY);
    for (var gx = 0; gx <= W; gx += 12) {
      var gy = groundY - 26 - Math.sin(gx / W * 3.1 + 0.6) * 12 - Math.cos(gx / W * 5.3) * 7;
      ctx.lineTo(gx, gy);
    }
    ctx.lineTo(W, groundY);
    ctx.closePath();
    ctx.fill();

    for (i = 0; i < houses.length; i++) {
      hs = houses[i];
      hw = W * hs.w;
      hh = H * hs.h;
      x = W * hs.x;
      y = groundY - hh;

      ctx.fillStyle = 'rgba(5,11,26,0.95)';
      ctx.beginPath();
      ctx.moveTo(x, groundY);
      ctx.lineTo(x, y);
      ctx.lineTo(x + hw * 0.5, y - hh * 0.30);
      ctx.lineTo(x + hw, y);
      ctx.lineTo(x + hw, groundY);
      ctx.closePath();
      ctx.fill();

      ctx.strokeStyle = 'rgba(40,66,130,0.55)';
      ctx.lineWidth = 1;
      ctx.beginPath();
      ctx.moveTo(x, y);
      ctx.lineTo(x + hw * 0.5, y - hh * 0.30);
      ctx.lineTo(x + hw, y);
      ctx.stroke();

      /* 窗火：缓慢明灭 */
      var wx = x + hw * 0.5;
      var wy = y + hh * 0.34;
      var flickA = 0.35 + 0.55 * ((Math.sin(t * 1.6 + i) + 1) / 2);
      var flickB = 0.30 + 0.60 * ((Math.sin(t * 1.15 + i * 2.1 + 1.7) + 1) / 2);
      var wrad = Math.max(1.6, hw * 0.075);
      var glow = ctx.createRadialGradient(wx, wy, 0, wx, wy, wrad * 6);
      glow.addColorStop(0, 'rgba(246,226,160,' + (0.36 * flickA).toFixed(3) + ')');
      glow.addColorStop(1, 'rgba(242,193,78,0)');
      ctx.fillStyle = glow;
      ctx.beginPath(); ctx.arc(wx, wy, wrad * 6, 0, 6.2832); ctx.fill();
      ctx.fillStyle = 'rgba(255,244,200,' + (0.55 + 0.40 * flickA).toFixed(3) + ')';
      ctx.beginPath(); ctx.arc(wx, wy, wrad, 0, 6.2832); ctx.fill();
      if (hw > 26) {
        ctx.fillStyle = 'rgba(255,238,186,' + (0.40 + 0.40 * flickB).toFixed(3) + ')';
        ctx.beginPath(); ctx.arc(x + hw * 0.74, wy + hh * 0.10, wrad * 0.72, 0, 6.2832); ctx.fill();
      }
    }

    /* 炊烟：螺旋上升的细笔，越往上越淡 */
    for (var c = 0; c < chimneys.length; c++) {
      var ch = chimneys[c];
      var rise = 46 + 14 * Math.sin(t * 0.35 + ch.ph);
      for (var s2 = 0; s2 < 7; s2++) {
        var p2 = s2 / 6;
        var px = ch.x + Math.sin(t * 0.9 + ch.ph + p2 * 3.4) * (5 + p2 * 13);
        var py = groundY - 34 - p2 * rise;
        ctx.fillStyle = 'rgba(196,183,255,' + (0.16 * (1 - p2)).toFixed(3) + ')';
        ctx.beginPath();
        ctx.arc(px, py, 1.5 + p2 * 2.4, 0, 6.2832);
        ctx.fill();
      }
    }
  }

  /* ---------------- 流星 ---------------- */
  function spawnMeteor() {
    var left = Math.random() < 0.72;
    var x, vx;
    if (left) {
      x = rnd(W * 0.02, W * 0.5);
      vx = rnd(3.4, 6.2);
    } else {
      x = rnd(W * 0.5, W * 0.98);
      vx = -rnd(3.4, 6.2);
    }
    meteors.push({
      x: x,
      y: rnd(H * 0.03, H * 0.32),
      vx: vx,
      vy: rnd(1.5, 3.0),
      len: rnd(9, 16),
      p: 0,
      dur: Math.round(rnd(22, 36))
    });
  }

  function drawMeteors() {
    var i;
    for (i = meteors.length - 1; i >= 0; i--) {
      var m = meteors[i];
      m.p += 1;
      var k = m.p / m.dur;
      if (k >= 1) { meteors.splice(i, 1); continue; }
      var x = m.x + m.vx * m.p;
      var y = m.y + m.vy * m.p;
      var fade = Math.sin(k * 3.1416);
      var ex = x - m.vx * m.len;
      var ey = y - m.vy * m.len;
      var gr = ctx.createLinearGradient(x, y, ex, ey);
      gr.addColorStop(0, 'rgba(255,250,232,' + (0.82 * fade).toFixed(3) + ')');
      gr.addColorStop(0.45, 'rgba(242,193,78,' + (0.30 * fade).toFixed(3) + ')');
      gr.addColorStop(1, 'rgba(127,212,232,0)');
      ctx.strokeStyle = gr;
      ctx.lineWidth = 1.7;
      ctx.lineCap = 'round';
      ctx.beginPath();
      ctx.moveTo(x, y);
      ctx.lineTo(ex, ey);
      ctx.stroke();
      ctx.fillStyle = 'rgba(255,250,232,' + (0.9 * fade).toFixed(3) + ')';
      ctx.beginPath(); ctx.arc(x, y, 1.7, 0, 6.2832); ctx.fill();
    }
    /* 生成节奏：约 3~7 秒一颗，最多同时 2 颗 */
    if (meteors.length < 2) {
      meteorT -= 0.033;
      if (meteorT <= 0) { spawnMeteor(); meteorT = rnd(3, 7); }
    }
  }

  /* ---------------- 充电标记：只读 #statusTag，不写业务状态 ---------------- */
  var chgEl = null;
  var chgNow = null;
  function syncCharging() {
    if (!chgEl) { chgEl = document.getElementById('statusTag'); }
    var on = !!(chgEl && chgEl.className && String(chgEl.className).indexOf('pill-ok') >= 0);
    if (on === chgNow) { return; }
    chgNow = on;
    if (!document.body || !document.body.classList) { return; }
    if (on) { document.body.classList.add('chg'); }
    else { document.body.classList.remove('chg'); }
  }

  /* ---------------- 每帧合成 ---------------- */
  function paint(t) {
    var i;

    /* 整体极缓慢视差：把画面轻轻推一点点，天空就不会显得是贴图 */
    var parX = Math.sin(t * 0.018) * (W * 0.012);
    var parY = Math.cos(t * 0.014) * (H * 0.008);

    ctx.setTransform(DPR, 0, 0, DPR, 0, 0);
    ctx.clearRect(0, 0, W, H);
    drawSkyBase(t);

    ctx.save();
    ctx.translate(parX, parY);

    for (i = 0; i < winds.length; i++) { drawWind(winds[i], t); }
    drawFlowStrokes(t);

    /* 环绕小旋涡整层极慢反向自转，做出纵深 */
    ctx.save();
    ctx.translate(W * 0.5, H * 0.5);
    ctx.rotate(-t * 0.006);
    ctx.translate(-W * 0.5, -H * 0.5);
    for (i = 0; i < swirls.length; i++) {
      if (swirls[i].layer === 0) { drawSwirl(swirls[i], t); }
    }
    ctx.restore();

    /* 主旋涡 */
    for (i = 0; i < swirls.length; i++) {
      if (swirls[i].layer === 1) { drawSwirl(swirls[i], t); }
    }

    drawMoon(t);
    drawMeteors();

    for (i = 0; i < stars.length; i++) { drawStar(stars[i], t); }
    for (i = 0; i < bigStars.length; i++) { drawStarBurst(bigStars[i], t); }

    drawVillage(t);
    drawCypress(t);

    ctx.restore();

    syncCharging();
  }

  /* ---------------- 主循环（30fps 上限） ---------------- */
  function loop(ts) {
    if (!running) { return; }
    if (window.requestAnimationFrame) {
      raf = window.requestAnimationFrame(loop);
    } else {
      raf = window.setTimeout(function () { loop(Date.now()); }, curFrameMs);
    }
    if (paused) { return; }
    var dt = ts - lastTs;
    if (dt < curFrameMs) { return; }
    /* 用取模保留相位，任何刷新率下都稳定在目标帧率，不会掉到 20fps */
    lastTs = ts - (dt % curFrameMs);
    /* 时钟步进跟随实际帧间隔，降帧时动画速度不变（不会变慢动作） */
    clock += curFrameMs / 1000;
    paint(clock);
  }

  function start() {
    if (reduced || running || document.hidden) { return; }
    running = true;
    lastTs = 0;
    if (window.requestAnimationFrame) {
      raf = window.requestAnimationFrame(loop);
    } else {
      raf = window.setTimeout(function () { loop(Date.now()); }, curFrameMs);
    }
  }

  /* 暴露给 app.js：打开面板降帧、关闭面板恢复 */
  window.__iqooSky = {
    slow: slow,
    restore: restore,
    pause: pause,
    resume: resume
  };

  function stop() {
    running = false;
    if (raf) {
      if (window.cancelAnimationFrame) { window.cancelAnimationFrame(raf); }
      else { window.clearTimeout(raf); }
      raf = null;
    }
  }

  /* ---------------- 尺寸变化 ---------------- */
  var rzT = null;
  function onResize() {
    if (rzT) { window.clearTimeout(rzT); }
    rzT = window.setTimeout(function () {
      sizeUp();
      build();
      paint(clock);
    }, 160);
  }

  document.addEventListener('visibilitychange', function () {
    if (document.hidden) { stop(); }
    else if (!reduced) { start(); }
  });
  window.addEventListener('resize', onResize);
  window.addEventListener('orientationchange', onResize);

  sizeUp();
  build();
  syncCharging();
  paint(clock);   /* 先落一帧静态图：减弱动效时也有完整星月夜背景 */
  start();
})();
