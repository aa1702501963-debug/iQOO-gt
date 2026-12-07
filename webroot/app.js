/* =============================================================
 * Vivo iQOO充电管理、温度伪装 —— WebUI 前端
 * 作者：雪花
 * 结构：首页 4 个大按钮 → 二级列表 → 三级详情 → 四级节点/高级
 * 刷新：状态 2 秒 / 温度面板 5 秒 / 日志 10 秒
 * ============================================================= */
(function () {
  'use strict';

  var $ = function (id) { return document.getElementById(id); };
  var APP_NAME = 'Vivo iQOO充电管理';
  var APP_FULL = 'Vivo iQOO充电管理、温度伪装';
  var APP_VER = '';

  /* 版本号只在后端 meta 读回真实 module.prop 版本后才显示；
     读不到（接口异常 / 老版本）就不显示版本，避免拿前端写死的旧版本冒充。 */
  function renderVer() {
    var sv = $('setVer');
    if (sv) {
      if (APP_VER) { sv.textContent = APP_VER; sv.hidden = false; }
      else { sv.textContent = ''; sv.hidden = true; }
    }
    var fv = $('footVer');
    if (fv) { fv.textContent = APP_VER ? APP_VER + ' · 雪花' : '雪花'; }
  }

  /* ---------------- KSU / APatch 桥接探测 ---------------- */
  var KSU = null;
  try {
    var _cand = [window.ksu, window.$ksu, window.ksuBridge, window.apatch,
                 window.KernelSU, window.ksud];
    for (var _i = 0; _i < _cand.length; _i++) {
      var _c = _cand[_i];
      if (_c && (typeof _c.exec === 'function' || typeof _c.spawn === 'function')) {
        KSU = _c; break;
      }
    }
    if (!KSU) {
      try {
        if (typeof ksu !== 'undefined' && ksu &&
            (typeof ksu.exec === 'function' || typeof ksu.spawn === 'function')) {
          KSU = ksu;
        }
      } catch (e2) { /* 全局 ksu 不存在 */ }
    }
  } catch (e) { KSU = null; }

  var API = 'api.sh';
  var last = null;
  var tpLast = null;
  var statusTimer = null;
  var tpTimer = null;
  var tpBusy = false;
  var tpSince = 0;
  var logTimer = null;
  var logEveryCur = 0;
  var logBusy = false;
  var logSince = 0;
  var tickTimer = null;
  var chartRaf = null;
  var pwHist = [];
  var PW_MAX = 120;
  /* v4.0.0：手动记录不再限定时长；recHist 单独保存完整一段，直播窗口仍只留 120 点 */
  var recHist = [];
  /* ★ v4.5.0 性能：记录的统计量改为增量维护。
     旧实现每 0.7 秒把整段记录遍历两遍（画图一遍、算峰值/平均一遍），
     记 6 小时就有上万个点，越记越卡。现在 push 时顺手累加，读取是 O(1)。 */
  var recStat = null;
  var recActive = false;
  var recView = false;
  var recStart = 0;
  var recEnd = 0;
  var recLastCharge = 0;
  var recAutoStopped = false;
  var chargingNow = false;
  var tempFixTried = false;
  var pollBusy = false;
  var pollSince = 0;   /* 请求开始时间，用于兜底解锁 */
  var tpEveryCur = 0;
  var sheetStack = [];
  var currentPage = 'home';
  var timerEnd = 0;
  var timerOn = 0;
  var timerDone = 0;
  var timerFail = 0;
  var timerMode = 0;
  var timerTick = null;
  var tempTimer = null;

  /* ---------------- 基础工具 ---------------- */
  function qs(params) {
    var a = [];
    for (var k in params) {
      if (params.hasOwnProperty(k)) {
        a.push(encodeURIComponent(k) + '=' + encodeURIComponent(params[k]));
      }
    }
    return a.join('&');
  }

  function parse(t) {
    var s = (t === null || t === undefined) ? '' : String(t).trim();
    if (s === '') { throw new Error('后端没有返回内容（可能缺少 root 权限）'); }
    if (s.indexOf('__IQOO_TIMEOUT__') >= 0) {
      throw new Error('后端执行超时：可能有节点读取卡住了');
    }
    if (s.indexOf('__IQOO_NO_API__') >= 0) {
      throw new Error('没找到 api.sh，请确认模块已安装并重启');
    }
    if (s.charAt(0) === '#' || s.indexOf('#!/system/bin/sh') >= 0 ||
        s.indexOf('WebUI API') >= 0 || s.indexOf('MODDIR=') >= 0) {
      throw new Error('当前环境不能执行脚本：请在 KernelSU / APatch 里打开本页面');
    }
    var i = s.indexOf('{');
    var j = s.lastIndexOf('}');
    if (i < 0 || j < i) { throw new Error('返回内容不是 JSON：' + s.slice(0, 100)); }
    try { return JSON.parse(s.slice(i, j + 1)); }
    catch (e) { throw new Error('JSON 解析失败：' + s.slice(0, 100)); }
  }

  function execKsu(q, ms) {
    return new Promise(function (resolve, reject) {
      var bases = [];
      try { if (typeof MODDIR !== 'undefined' && MODDIR) { bases.push(MODDIR); } } catch (e) {}
      try { if (window.MODDIR) { bases.push(window.MODDIR); } } catch (e) {}
      if (window.__IQOO_CANDS) {
        for (var ci = 0; ci < window.__IQOO_CANDS.length; ci++) { bases.push(window.__IQOO_CANDS[ci]); }
      }
      bases.push('/data/adb/modules/iqoo_gt');
      bases.push('/data/adb/modules_update/iqoo_gt');

      var cands = [];
      var seen = {};
      for (var bi = 0; bi < bases.length; bi++) {
        var b = bases[bi];
        if (!b || seen[b]) { continue; }
        seen[b] = 1;
        cands.push('"' + b + '/webroot/' + API + '"');
      }
      var cmd = 'for f in ' + cands.join(' ') + '; do ' +
                'if [ -f "$f" ]; then sh "$f" "' + q + '"; exit 0; fi; ' +
                'done; echo __IQOO_NO_API__';
      var ref = 'k' + Math.random().toString(36).slice(2, 10);
      var done = false;
      var timerId = null;

      function fin(t, err) {
        if (done) { return; }
        done = true;
        if (timerId) { clearTimeout(timerId); }
        if (err) { reject(err); } else { resolve(t); }
      }

      function onDone(errno, stdout, stderr) {
        var outS = (stdout === null || stdout === undefined) ? '' : String(stdout);
        var errS = (stderr === null || stderr === undefined) ? '' : String(stderr);
        var hasJson = outS.indexOf('{') >= 0 && outS.lastIndexOf('}') > outS.indexOf('{');
        if (hasJson) { fin(outS); return; }
        if (errno && errno !== 0) {
          var detail = errS.trim() || outS.trim() || '（没有输出）';
          fin(null, new Error('执行失败：' + detail));
          return;
        }
        fin(outS);
      }

      window['ksu_' + ref] = onDone;
      window[ref] = onDone;

      if (typeof KSU.on === 'function') {
        try {
          KSU.on('output', function (code, out) { if (code === ref) { fin(out || ''); } });
          KSU.on('error', function (code, err) { if (code === ref) { fin(null, new Error(err || '执行失败')); } });
        } catch (e) { /* 老版本没有 on() 也能跑 */ }
      }

      try {
        if (typeof KSU.exec === 'function') {
          KSU.exec(cmd, '{}', ref);
        } else if (typeof KSU.spawn === 'function') {
          KSU.spawn(cmd, '{}', ref);
        } else {
          fin(null, new Error('当前环境不支持执行脚本'));
          return;
        }
      } catch (e) {
        fin(null, new Error('调用失败：' + e.message));
        return;
      }

      timerId = setTimeout(function () {
        fin(null, new Error('请求超时（' + Math.round((ms || 15000) / 1000) + ' 秒）'));
      }, ms || 15000);
    });
  }

  function get(path, params, ms) {
    var q = qs(params || {});
    if (KSU && path === API) { return execKsu(q, ms).then(parse); }
    var url = path + (path.indexOf('?') >= 0 ? '&' : '?') + q;
    /* v3.9.0：接口偶尔会卡在 shell/文件锁上，旧版 fetch 没有超时，
       一次挂住就让 pollBusy 永远为真，整个首页再也不刷新。
       12 秒超时后 abort，下一拍还能继续。AI 分析等长请求由调用方传 ms。 */
    var _ctl = (typeof AbortController !== 'undefined') ? new AbortController() : null;
    var _tid = _ctl ? setTimeout(function () { try { _ctl.abort(); } catch (e) {} }, ms || 12000) : null;
    var _opt = { cache: 'no-store' };
    if (_ctl) { _opt.signal = _ctl.signal; }
    function _done() { if (_tid) { clearTimeout(_tid); _tid = null; } }
    return fetch(url, _opt).then(function (r) {
      if (!r.ok) { throw new Error('HTTP ' + r.status); }
      return r.text();
    }).then(parse).then(function (v) {
      _done(); return v;
    })['catch'](function (e) {
      _done();
      if (e && e.name === 'AbortError') { throw new Error('请求超时'); }
      throw e;
    });
  }

  function call(params, ms) { return get(API, params, ms); }
  /* AI 分析等长耗时请求：超时由调用方给（毫秒），默认仍走 12 秒。 */
  function callLong(params, ms) { return get(API, params, ms); }

  function withMsg(base, o) {
    var m = (o && o.msg) ? String(o.msg) : '';
    if (!m) { return base; }
    if (m.length > 80) { m = m.slice(0, 80) + '…'; }
    return base + ' · ' + m;
  }

  function num(v, d) {
    var n = Number(v);
    return (isFinite(n) && v !== null && v !== '' && v !== undefined) ? n : d;
  }

  function txt(v, d) {
    return (v === null || v === undefined || v === '') ? (d || '—') : String(v);
  }

  /* ★ v2.8（治闪/治卡第 1 刀）：只在「值真的变了」的时候才写 DOM。
     旧版每 0.5 秒无条件 textContent = ...，哪怕数字没变也会让 WebView 走一遍
     样式/布局计算；首页 + 打开的面板同时有几十个这样的节点，叠加磨砂玻璃之后
     就是「界面一直在轻微抖动、滑动发涩」。这里做字段级 diff，值不变就完全不碰 DOM。 */
  function setText(id, v, d) {
    var el = $(id);
    if (!el) { return; }
    var s = txt(v, d);
    if (el.textContent !== s) { el.textContent = s; }
  }

  function setHTML(id, v) {
    var el = $(id);
    if (!el) { return; }
    var s = String(v);
    if (el.innerHTML !== s) { el.innerHTML = s; }
  }

  /* ★ v2.8（治闪第 2 刀）：正在编辑的表单控件一律不覆盖。
     光标停在输入框/滑块上时，用户手上的值优先级最高：
     这时任何来自 0.5 秒快照的写回都会让输入框「跳一下」（输到一半被改成旧值），
     在数字输入框上尤其明显（光标会跳到末尾/小数点丢失）。
     判定方式是看 document.activeElement 是否落在该容器里。 */
  function isEditingInside(el) {
    if (!el) { return false; }
    var a = document.activeElement;
    if (!a || a === document.body) { return false; }
    var tag = String(a.tagName || '').toLowerCase();
    if (tag !== 'input' && tag !== 'textarea' && tag !== 'select') { return false; }
    return (a === el) || (el.contains && el.contains(a));
  }

  /* 抖动去抖：连点滑块/±按钮时，只在停手后写一次，避免每点一下都 fork 一次后端 */
  function debounce(fn, ms) {
    var t = null;
    return function () {
      var args = arguments, self = this;
      if (t) { clearTimeout(t); }
      t = setTimeout(function () { t = null; fn.apply(self, args); }, ms);
    };
  }

  function cls(el, name, on) {
    if (!el) { return; }
    if (on) { el.classList.add(name); } else { el.classList.remove(name); }
  }

  function link(state) {
    var d = $('linkDot');
    if (!d) { return; }
    var cls = 'dot ' + (state === 1 ? 'dot-ok' : state === 0 ? 'dot-err' : 'dot-wait');
    /* ★ v2.9.2：轮询前不再把点改成黄色。旧版每 1 秒「黄→绿」切一次，
       看起来就是右上角一直在闪。只反映最终结果，值没变就不碰 DOM。 */
    if (d.className !== cls) { d.className = cls; }
    var t = state === 1 ? '已连接' : state === 0 ? '连接失败' : '连接中';
    if (d.title !== t) { d.title = t; }
  }

  function escapeHtml(s) {
    return String(s).replace(/[&<>"']/g, function (c) {
      return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c];
    });
  }

  function toast(msg, isErr) {
    var t = $('toast');
    if (!t) { return; }
    t.textContent = String(msg);
    t.className = 'toast show' + (isErr ? ' err' : '');
    clearTimeout(toast._t);
    toast._t = setTimeout(function () { t.className = 'toast'; }, 3000);
  }

  function f1(v) {
    var n = Number(v);
    return isFinite(n) ? n.toFixed(1) : '—';
  }

  function tempC(v) {
    var n = Number(v);
    /* ★ v2.9.1：0 是「读不到」的哨兵值；负数（冬天户外/低温仓）是真实温度，要显示 */
    if (!isFinite(n) || n === 0) { return '—'; }
    return (n / 10).toFixed(1);
  }

  /* ★ v2.9.6：真实温度兜底。
     有些机型 thermal_zone 直接给 ℃，后端偶发把 42 当 0.1℃ 传上来；
     只要电池温度/电流表明正在充电，4.2℃ 这种读数就不可能是真的，按 42.0℃ 显示。 */
  /* v3.8.5：没开伪装、节点也没有残留挂载时，真实温度就是电池温度。
     快照（每 0.5 秒）只更新 temp，realTemp 要等 3 秒的完整 status，
     所以旧界面会出现「电池 25.0 / 真实 24.8」这种不同步。这里直接跟随 temp。 */
  function tempFollowsBatt(o) {
    return num(o && o.tpoffActive, 0) !== 1 && num(o && o.tempMount, 0) === 0;
  }
  function realTempRaw(o) {
    return tempFollowsBatt(o) ? num(o && o.temp, -1) : num(o && o.realTemp, -1);
  }
  function realTempC(o) {
    var rt = realTempRaw(o);
    var tb = num(o && o.temp, 0);
    var im = Math.abs(num(o && o.ibat, 0));
    if (rt >= 10 && rt < 70 && (tb > 150 || im > 300)) { rt = rt * 10; }
    return tempC(rt);
  }

  /* 给曲线用：返回 ℃ 数字；读不到返回 null */
  function realTempNum(o) {
    var rt = realTempRaw(o);
    var tb = num(o && o.temp, 0);
    var im = Math.abs(num(o && o.ibat, 0));
    if (rt >= 10 && rt < 70 && (tb > 150 || im > 300)) { rt = rt * 10; }
    return rt >= 0 ? rt / 10 : null;
  }

  /* ---------------- 文案 ---------------- */
  var PLAT_LABEL = {
    qcom: '高通骁龙', mtk: '联发科天玑', exynos: '三星 Exynos',
    kirin: '华为麒麟', unisoc: '紫光展锐',
    unknown: '通用保守', generic: '通用保守'
  };
  /* v2.5：模式图标从 emoji（❄⚡⚙↩）换成统一的线性 SVG。
     emoji 在不同系统上渲染成完全不同的彩色字形，是「AI 生成界面」最明显的痕迹之一；
     线性图标则与首页四个大按钮保持同一套视觉语言。 */
  var SVG = {
    snow: '<svg viewBox="0 0 24 24"><path d="M12 3v18"/><path d="M4.5 7.5 19.5 16.5"/><path d="M19.5 7.5 4.5 16.5"/></svg>',
    bolt: '<svg viewBox="0 0 24 24"><path d="M13 3 6.5 13H11l-.8 8L17.5 11H12.6L13 3Z"/></svg>',
    gear: '<svg viewBox="0 0 24 24"><circle cx="12" cy="12" r="3"/><path d="M12 3v2.2M12 18.8V21M21 12h-2.2M5.2 12H3M18.4 5.6l-1.6 1.6M7.2 16.8l-1.6 1.6M18.4 18.4l-1.6-1.6M7.2 7.2 5.6 5.6"/></svg>',
    balance: '<svg viewBox="0 0 24 24"><path d="M12 3v18M5 7h14M7 7 4.5 12h5L7 7ZM17 7l-2.5 5h5L17 7Z"/></svg>',
    back: '<svg viewBox="0 0 24 24"><path d="M9 5v14"/><path d="M14 5v14" opacity=".45"/></svg>'
  };

  var MODE_META = {
    1: { name: '低温慢充', desc: '15W 以内，温度低、充得稳', ico: SVG.snow, tag: '稳' },
    5: { name: '均衡', desc: '45W 封顶，速度和温度兼顾', ico: SVG.balance, tag: '均衡' },
    2: { name: '极速快充', desc: '不锁功率，温度到线才停', ico: SVG.bolt, tag: '快' },
    6: { name: '自己调', desc: '拖多少到多少，45–200W 无级', ico: SVG.gear, tag: '自定义' },
    4: { name: '交给手机', desc: '完全不干预，原厂策略', ico: SVG.back, tag: '原厂' }
  };
  /* ★ v2.7：温度伪装只保留电池一路。
     删掉处理器/图形/内存/摄像头四路，原因：
       · 它们对充电功率和温度保护没有直接作用
       · 每多一路就多一批挂载，启动更慢、更容易出错
     现在专注把电池这一路做稳。 */
  var TP_META = [
    { k: 'batt', name: '电池温度', short: '电池', desc: '系统判断能不能快充就看这一路' }
  ];
  var TP_ZONE = {};
  for (var _z = 0; _z < TP_META.length; _z++) { TP_ZONE[TP_META[_z].k] = TP_META[_z]; }

  /* ---------------- 首页 ---------------- */
  /* =============================================================
   * 功率口径（v2.3 统一）
   * -------------------------------------------------------------
   * 后端给了两个值：
   *   pw   = 电池侧 电压×电流（VM×IM）——含屏幕/CPU 等负载，是「整机功率」
   *   pwin = 充电口 电压×电流（UB×UI）——是真正灌进电池的「充电功率」
   * v2.2 之前主页和曲线都用了 pw，所以显示值偏大、放电时还会变成负数。
   * 现在统一只认「充电功率」，并按下面的顺序取最可信的那个：
   *   1) pwin > 0.2  → 用 pwin（充电口实测，最准）
   *   2) 否则 pwin 读不到（部分机型 usb 节点无 current_now）
   *      → 退回 pw（电池侧），但只在充电时用
   *   3) 放电 → 0
   * ============================================================= */
  function chgPower(o) {
    var pin = num(o.pwin, -1);
    var pw = num(o.pw, 0);
    var st = String(o.status || '');
    if (st === 'Discharging' || st === 'Not charging') {
      /* 放电/未充：充电功率就是 0，不显示负数整机功率 */
      return 0;
    }
    if (pin > 0.2) { return pin; }
    if (pin === 0 && pw > 0.2) { return pw; }   /* usb 节点缺失时的兜底 */
    return pw > 0.2 ? pw : 0;
  }

  /* 功率读数来源：用来在界面上标「≈」。
     'usb' = 充电口实测，最可信，不标注；
     'bat' = 回退到电池侧（含屏幕/CPU 负载），不是纯充电功率，需要标 ≈。
     这个区分很有必要：有些机器 usb 节点没有 current_now，
     回退后读数会偏大，用户看到「30W」但充电器只有 20W 会以为模块错了。 */
  function chgPowerSrc(o) {
    var pin = num(o.pwin, -1);
    var st = String(o.status || '');
    if (st === 'Discharging' || st === 'Not charging') { return 'none'; }
    if (pin > 0.2) { return 'usb'; }
    return 'bat';
  }

  function renderHome(o) {
    var pw = chgPower(o);
    var src = chgPowerSrc(o);
    var dischg = String(o.status || '') === 'Discharging';
    /* 充电功率不显示负数：放电就是 0.0 */
    setText('vPw', f1(pw));
    /* 回退到电池侧估算时标 ≈，避免用户拿偏大的读数对不上充电器标称功率 */
    var approx = $('vPwApprox');
    if (approx) { approx.hidden = (src !== 'bat'); }
    setText('vSoc', num(o.soc, -1) >= 0 ? num(o.soc, 0) : '—');
    setText('vTemp', tempC(o.temp));
    setText('vIbat', num(o.ibat, 0) ? Math.abs(num(o.ibat, 0)) : '0');
    var vb = num(o.vbat, 0);
    setText('vVbat', vb > 0 ? (vb / 1000).toFixed(2) : '—');
    var ratio = Math.max(0, Math.min(1, pw / 100));
    var ring = $('ringFg');
    if (ring) {
      /* 进度环也是每 0.5 秒一次：值没变就别写 style，否则会反复触发重绘 */
      var roff = String(326.7 * (1 - ratio));
      if (ring.style.strokeDashoffset !== roff) { ring.style.strokeDashoffset = roff; }
    }

    var st = String(o.status || '');
    var tag = $('statusTag');
    if (tag) {
      var tcls, ttxt;
      if (st === 'Charging') { tcls = 'pill pill-ok'; ttxt = '正在充电'; }
      else if (st === 'Full') { tcls = 'pill'; ttxt = '已充满'; }
      else if (st === 'Discharging') { tcls = 'pill pill-warn'; ttxt = '正在放电'; }
      else { tcls = 'pill pill-wait'; ttxt = st || '待机'; }
      /* 状态牌子每秒被赋两次值：先算好再比，一样就不动，省掉无意义的重排 */
      if (tag.textContent !== ttxt) { tag.textContent = ttxt; }
      if (tag.className !== tcls) { tag.className = tcls; }
    }

    /* ★ v3.6：单次充电上限 */
    var lim = num(o.socLimit, 0);
    if (lim !== 0 && (lim < 50 || lim > 100)) { lim = 0; }
    var limRng = $('socLimitRange');
    var limDrag = !!(limRng && limRng.matches && limRng.matches(':active'));
    if (limRng && !limDrag) {
      var limWant = lim > 0 ? lim : num(limRng.value, 80);
      if (num(limRng.value, 0) !== limWant) { limRng.value = limWant; }
      setText('socLimitVal', limWant);
    }
    if (lim > 0) {
      if (num(o.socHold, 0) === 1) {
        setText('socLimitNow', '已到 ' + lim + '%，已停充');
      } else if (num(o.mode, 4) === 4) {
        setText('socLimitNow', '原厂档不生效');
      } else if (num(o.daemon, 0) !== 1) {
        setText('socLimitNow', '守护未运行，暂不生效');
      } else {
        setText('socLimitNow', '到 ' + lim + '% 停充');
      }
    } else if (num(o.socHold, 0) === 1) {
      /* 刚关上限、守护还没走到下一拍：别显示「未开启」却其实还在停充 */
      setText('socLimitNow', '已关闭，正在恢复充电…');
    } else {
      setText('socLimitNow', '未开启');
    }

    var up = num(o.upper, 0);
    var orig = num(o.origUpper, 0);
    setText('vUpper', up > 0 ? (up + '%' + (orig > 0 && up !== orig ? ' / ' + orig + '%' : '')) : '—');
    /* ★ v3.8.3：首页明确的「本次上限」；旧版这里只有原厂上限，用户改了单次上限
       还看到 100%，会误以为没生效。 */
    setText('vSocLimit', lim > 0 ? (num(o.socHold, 0) === 1 ? '已到 ' + lim + '%' : lim + '%') : '未开启');
    setText('dmTxt', num(o.daemon, 0) === 1 ? '运行中' : '已停止');

    /* 第 1 页「温度」区：把模块用到的所有温度口径都摊开 */
    setText('tBatt', tempC(o.temp));
    setText('tReal', realTempC(o));
    setText('tRealHint', num(o.tpoffActive, 0) === 1
      ? '温度伪装已开，真实温度取未伪装的热区传感器。'
      : '未开温度伪装时，真实温度直接取电池读数。');
    var _upT = num(o.effTUp, 0);
    var _dnT = num(o.effTDown, 0);
    var _hdT = num(o.hardT, 0);
    setText('tUp', _upT > 0 ? (_upT / 10).toFixed(1) : '—');
    setText('tDown', _dnT > 0 ? (_dnT / 10).toFixed(1) : '—');
    setText('tHard', _hdT > 0 ? (_hdT / 10).toFixed(1) : '—');
    setText('tFake', tpFakeTarget());
    setText('tpHeadState', tpSummary());
    updateParamsSub();

    var effT = num(o.effTUp, 0);
    var effP = num(o.effPwrCap, 0);
    var m = num(o.mode, 4);
    var forceW = num(o.cusForceW, 0);
    var forceTxt = (m === 3 && forceW > 0 && num(o.cusForceMax, 0) !== 1)
      ? (' · <b>强制功率 ' + forceW + 'W</b>') : '';
    var boostOn = num(o.boostActive, 0) === 1;
    var boostW = num(o.boostW, 0) || num(o.cusBoostW, 0);
    var boostTxt = (m === 3 && boostOn && boostW > 0)
      ? (' · <b>温度冲刺 ' + boostW + 'W</b>') : '';
    /* ★ v2.9.4：原厂档模块完全不介入，写「不限 停充 · 不限 功率上限」会让人
       以为模块还在管但没设上限。直接说清楚是原厂策略。 */
    if (m === 4) {
      setHTML('effLine', '正在生效：<b>原厂策略</b>（模块不介入，电流与停充全由手机决定）');
    } else {
      setHTML('effLine', '正在生效：<b>' + (effT > 0 ? (effT / 10).toFixed(1) + '℃' : '不限') +
        '</b> 停充 · <b>' + (effP > 0 ? effP + 'W' : '不限') + '</b> 功率上限' + forceTxt + boostTxt);
    }

    var mm = MODE_META[m] || MODE_META[4];
    setText('tileModeSub', mm.name + (m === 1 ? ' · ' + (num(o.effPwrCap, 15)) + 'W' : ''));
    setText('tilePwSub', pw > 0.2 ? (f1(pw) + ' W') : '还没有数据');
    setText('tileTpSub', tpSummary());
    setText('tileToolsSub', num(o.daemon, 0) === 1 ? '守护中' : '未运行');

    var warns = [];
    if (num(o.tpoffActive, 0) === 1 && num(o.realTemp, -1) >= 0) {
      warns.push('温度伪装开着：界面读数已伪装，控温仍按真实温度 ' + realTempC(o) + '℃ 判断。');
    }
    if (num(o.socHold, 0) === 1 && lim > 0) {
      warns.push('已达到本次充电上限，模块已暂停充电；关闭上限或重新插拔充电器后恢复。');
      /* ★ v3.8.2：上限停充时温度也可能已经到硬停线，两条都要说，不能只显示上限 */
      if (num(o.direct, 0) === 1 && num(o.hardT, 0) > 0 && realTempRaw(o) >= num(o.hardT, 0)) {
        warns.push('同时温度已到硬停线（' + (num(o.hardT, 0) / 10).toFixed(1) + '℃），关掉上限也不会立刻恢复充电。');
      }
    } else if (num(o.direct, 0) === 1) {
      warns.push('温度到线，模块已暂停充电降温；温度降下来会自动恢复。');
    }
    if (m !== 4 && num(o.daemon, 1) !== 1) { warns.push('保护进程没在运行，温度保护不会生效；去「高级工具」启动。'); }
    /* ★ v3.8.4：界面说没开伪装，但还挂着我们的 bind mount ⇒ 读到的是假温度。
       先自动尝试还原一次；失败就提示用户点温度卡里的「强制还原温度」。 */
    var tm = num(o.tempMount, 0);
    var tpPass = num(o.tempPass, 0) === 1;
    var tpm = $('tpMount');
    if (tpm) {
      if (num(o.tpoffActive, 0) === 1) {
        tpm.hidden = true;
      } else if (tm > 0 && tpPass) {
        tpm.hidden = false;
        tpm.textContent = '温度节点：兼容模式（挂载没卸掉，读数已跟随真实温度）';
      } else if (tm > 0) {
        tpm.hidden = false;
        tpm.textContent = '温度节点：检测到 ' + tm + ' 处残留挂载，温度可能还是假值';
      } else {
        tpm.hidden = false;
        tpm.textContent = '温度节点：干净（没有残留挂载）';
      }
    }
    if (tm > 0 && num(o.tpoffActive, 0) !== 1 && !tpPass) {
      warns.push('检测到 ' + tm + ' 处温度伪装挂载残留（开关显示未开启），当前温度可能不是实际值。已尝试自动清理，没清掉就点温度卡里的「强制还原温度」。');
      if (!tempFixTried) {
        tempFixTried = true;
        setTimeout(function () {
          call({ act: 'tpsafe' }).then(function () {
            return refresh(true, true);
          })['catch'](function () {});
        }, 600);
      }
    }
    var wb = $('warnBox');
    if (wb) {
      if (warns.length) {
        var wh = warns.join('<br>');
        if (wb.innerHTML !== wh) { wb.innerHTML = wh; }
        if (wb.hidden) { wb.hidden = false; }
      } else if (!wb.hidden) {
        wb.hidden = true;
      }
    }
  }

  function tpSummary() {
    if (!tpLast || tpLast.ok !== 1 || !tpLast.zones) { return '未开启'; }
    var n = 0;
    for (var i = 0; i < tpLast.zones.length; i++) {
      if (num(tpLast.zones[i].on, 0) === 1) { n++; }
    }
    // 现在只保留电池一路，不再显示“已开 1 项”。
    var base = n ? '已开启' : '未开启';
    /* v3.9.0：开启时现在会同时挂 battery/temp 和 battery/uevent，tempMount=2 是正常。
       只有「开关已关但还有挂载」才算残留，否则首页会天天显示“有残留”。 */
    if (num((last || {}).tempMount, 0) > 0 && n === 0) {
      base += num((last || {}).tempPass, 0) === 1 ? ' · 兼容模式' : ' · 有残留';
    }
    return base;
  }

  function tpFakeTarget() {
    var z = zoneOf('batt');
    if (!z || num(z.on, 0) !== 1) { return '—'; }
    return num(z.t, 0) > 0 ? String(num(z.t, 0)) : '—';
  }

  function isDischarging() {
    return String((last && last.status) || '') === 'Discharging';
  }

  function recordPw(o) {
    /* 只记录充电功率：放电/未充电时不进历史（曲线会冻结而不是往左推空数据） */
    var pw = chgPower(o);
    var st = String(o.status || '');
    /* 到设定电量后守护会进入 hold：pwin 可能还有输入功率，但电池已经不再进电，
       这时必须算“充电结束”，否则记录永远不自动停。 */
    var holding = num(o.socHold, 0) === 1;
    var charging = (st === 'Charging' || st === 'Full') && pw > 0.2 && !holding;
    if (!charging) {
      chargingNow = false;
      /* ★ v3.8.4：记录不再只靠手停；充电结束/拔线后 5 秒自动收尾，
         并把结束时间定在最后一次有效充电采样，曲线保留完整一段。 */
      if (recActive && recLastCharge && (Date.now() - recLastCharge > 5000)) {
        stopRec(true);
      }
      return;
    }
    chargingNow = true;
    recLastCharge = Date.now();
    var soc = num(o.soc, null);
    var smp = { t: Date.now(), pw: pw, temp: realTempNum(o), soc: soc };
    pwHist.push(smp);
    while (pwHist.length > PW_MAX) { pwHist.shift(); }
    if (recActive) {
      recPush(smp);
    }
  }

  /* ---------------- 记录统计（增量，O(1)） ---------------- */
  function statReset() { recStat = null; }

  function statAdd(smp) {
    if (!recStat) {
      recStat = { max: 0, sum: 0, n: 0, tSum: 0, tN: 0, tMin: null, tMax: null, sStart: null, sEnd: null };
    }
    var s = recStat;
    var p = Number(smp.pw);
    if (isFinite(p)) {
      if (p > s.max) { s.max = p; }
      s.sum += p; s.n++;
    }
    var t = smp.temp;
    if (t !== null && t !== undefined && isFinite(t)) {
      s.tSum += t; s.tN++;
      if (s.tMin === null || t < s.tMin) { s.tMin = t; }
      if (s.tMax === null || t > s.tMax) { s.tMax = t; }
    }
    var sc = smp.soc;
    if (sc !== null && sc !== undefined && isFinite(sc)) {
      sc = Math.max(0, Math.min(100, sc));
      if (s.sStart === null) { s.sStart = sc; }
      s.sEnd = sc;
    }
  }

  /* 所有往 recHist 里塞点的路径都走这里，保证统计和数组永远一致 */
  function recPush(smp) {
    recHist.push(smp);
    statAdd(smp);
  }

  /* ---------------- 状态请求 ---------------- */
  /* =============================================================
   * 状态刷新（v2.4 双通道）
   * -------------------------------------------------------------
   * 之前每 0.5 秒都跑一次完整 `ctl.sh status`：
   *   读配置、读 8 个 sysfs、跑 dumpsys、拼 60 多个字段 —— 单次 300ms+。
   *   6 次/3 秒 × 这个成本，是 WebUI 卡顿的最大固定开销。
   *
   * 现在分两路：
   *   ① 高频（0.5 秒）：act=snap —— 后端只 cat 一个 daemon 写好的
   *      JSON 快照文件，一次 fork 都省了大半，拿到的是读数类字段。
   *   ② 低频（3 秒 / 切换档位后 / 打开面板时）：act=status —— 完整字段，
   *      补齐 effTUp / upper / fanOk 这些慢变元数据。
   *
   * 合并策略：以 last（完整状态）为底，用快照里的读数覆盖上去，
   * 这样界面拿到的永远是「一份完整的状态对象」，业务代码不用改。
   * ============================================================= */
  var SNAP_EVERY = 1;        /* 每 N 次轮询走快照 */
  var FULL_EVERY = 15;       /* 每 N 次轮询走一次完整 status（15 × 3s = 45s） */
  var pollTick = 0;
  var snapFail = 0;          /* 连续快照失败次数，超阈值就退回全量 */
  /* v3.8.7：参数页输入保护。轮询每秒把后端旧值写回输入框，
     用户点保存/输入后输入框失焦，下一拍就被旧值盖回去，看起来一直闪。
     这里在用户输入/保存后的几秒内暂停回写这几个参数。 */
  var paramHoldUntil = 0;
  function holdParamEdit(ms) {
    var until = Date.now() + (ms || 2500);
    if (until > paramHoldUntil) { paramHoldUntil = until; }
  }
  /* ★ v2.8：刚写完后端（保存参数 / 切档位 / 改机型）时置 1，
     让紧接着的那一拍强制走完整 status —— 否则会拿到 daemon 上一拍写的旧快照，
     界面把用户刚改的值「闪回」旧值（最长 3 秒），看着像没生效。 */
  var skipSnapOnce = 0;
  function guardFull() { skipSnapOnce = 2; }

  function mergeSnap(base, snap) {
    if (!base) { return snap; }
    var out = {};
    var k;
    for (k in base) { if (base.hasOwnProperty(k)) { out[k] = base[k]; } }
    for (k in snap) { if (snap.hasOwnProperty(k)) { out[k] = snap[k]; } }
    return out;
  }

  function refresh(silent, forceFull) {
    if (pollBusy) {
      /* ★ v4.5.0 兜底：万一某一拍的回调因为 WebView 桥线程卡住而没回来，
         旧逻辑会让 pollBusy 一直是 true，首页从此再也不刷新（只能杀掉重开）。
         这里超过 12 秒就强制作废旧请求、放行下一拍。 */
      if (pollSince && Date.now() - pollSince > 12000) {
        pollBusy = false; pollSince = 0;
      } else {
        return Promise.resolve();
      }
    }
    /* v2.9.3：WebUI 在后台时不再发请求，省电也避免回前台瞬间堆积 */
    if (silent && document.hidden) { return Promise.resolve(last); }
    pollBusy = true;
    pollSince = Date.now();

    pollTick++;
    if (skipSnapOnce > 0) { skipSnapOnce--; forceFull = true; }
    var needFull = forceFull || !last || (pollTick % FULL_EVERY === 0) || snapFail >= 3;
    var act = needFull ? 'status' : 'snap';

    /* 快照就是读一个文件，卡 6 秒一定不正常；全量读得多，给 12 秒 */
    return call({ act: act }, needFull ? 12000 : 6000).then(function (o) {
      pollBusy = false; pollSince = 0;
      if (!o || o.ok !== 1) { throw new Error((o && o.msg) || '状态接口没有返回 ok'); }

      if (needFull) {
        /* 完整 status：直接作为新基底，并清掉快照失败计数 */
        last = o;
        snapFail = 0;
      } else if (o.snap === 1) {
        /* 快照：只覆盖读数类字段 */
        last = mergeSnap(last, o);
        snapFail = 0;
      } else {
        /* 后端回退了完整 status（快照过期/missing），当成全量用 */
        last = o;
        snapFail = 0;
      }

      link(1);
      recordPw(last);
      renderHome(last);
      refreshOpen();
      return last;
    }).catch(function (e) {
      pollBusy = false; pollSince = 0;
      if (act === 'snap') { snapFail++; }
      link(0);
      if (!silent) { toast(e.message || String(e), true); }
      throw e;
    });
  }

  function loadTp(silent) {
    /* 同一时刻只允许一个 tpget 在飞：0.5 秒定时器 + 状态刷新会叠加，
       旧代码可能同时有 3~4 个 shell 在跑，越积越卡 */
    if (silent && document.hidden) { return Promise.resolve(null); }
    if (tpBusy) {
      if (tpSince && Date.now() - tpSince > 12000) { tpBusy = false; tpSince = 0; }
      else { return Promise.resolve(null); }
    }
    tpBusy = true;
    tpSince = Date.now();
    return call({ act: 'tpget' }, 8000).then(function (o) {
      tpBusy = false; tpSince = 0;
      if (o && o.ok === 1) { renderTp(o); }
      return o;
    }).catch(function (e) {
      tpBusy = false; tpSince = 0;
      if (!silent) { toast('温度状态读取失败：' + (e.message || e), true); }
      return null;
    });
  }

  function loadLog() {
    if (document.hidden) { return Promise.resolve(null); }
    if (logBusy) {
      if (logSince && Date.now() - logSince > 12000) { logBusy = false; logSince = 0; }
      else { return Promise.resolve(null); }
    }
    logBusy = true;
    logSince = Date.now();
    return call({ act: 'log', n: 200 }, 8000).then(function (o) {
      logBusy = false; logSince = 0;
      if (!o || o.ok !== 1) { return; }
      /* 后端 log 走 write_then_status，真正的文本在 o.data 里（o.log 只是历史兼容） */
      var text = String(o.log !== undefined && o.log !== null ? o.log : (o.data || ''));
      ['logBox', 'logBoxSheet'].forEach(function (id) {
        var box = $(id);
        if (!box) { return; }
        var atBottom = box.scrollTop + box.clientHeight >= box.scrollHeight - 24;
        if (box.textContent !== (text || '（还没有日志）')) {
          box.textContent = text || '（还没有日志）';
          if (atBottom) { box.scrollTop = box.scrollHeight; }
        }
      });
    }).catch(function () {
      logBusy = false; logSince = 0;
      /* 日志失败不打扰 */
    });
  }

  /* ---------------- 温度伪装 ---------------- */
  function zoneOf(k) {
    if (!tpLast || !tpLast.zones) { return null; }
    for (var i = 0; i < tpLast.zones.length; i++) {
      if (tpLast.zones[i].k === k) { return tpLast.zones[i]; }
    }
    return null;
  }

  function mLabel(m) {
    if (m === 'bind') { return '读取层伪装'; }
    if (m === 'write') { return '直接写节点'; }
    if (m === 'ro') { return '只读，未生效'; }
    return '未接管';
  }

  /* 把「生效范围」翻译成人话：v2.3 引入、v2.4 用实测数据加强。
     之前用户开完伪装，只有 WebUI 自己读到假温度，系统和游戏还是真温度，
     界面上却显示「已生效」，很容易误判。
     现在后端会真的用 nsenter 进 init 命名空间回读一遍，给出三个计数：
       gk = 在系统视角读到了伪装值的节点数
       lk = 只在模块自己命名空间读到的节点数（= 没全局生效）
       uk = 拿不到系统视角、无法判定的节点数
     用这些数字说话，而不是靠猜。 */
  function renderTpNs(ns, gk, lk, uk) {
    var box = $('tpNs');
    if (!box) { return; }
    var s = String(ns || '');
    if (!s) { box.hidden = true; return; }
    box.hidden = false;

    gk = num(gk, 0); lk = num(lk, 0); uk = num(uk, 0);
    var detail = '';
    if (gk + lk + uk > 0) {
      detail = '（系统视角可见 <b>' + gk + '</b> · 仅本地可见 <b>' + lk +
               '</b> · 无法判定 <b>' + uk + '</b>，共 ' + (gk + lk + uk) + ' 个节点）';
    }

    if (lk > 0) {
      /* 实测到了「只在本地」—— 这是最需要告诉用户的情况 */
      box.innerHTML = '<b style="color:var(--warn)">只在模块自己这里生效</b>' + detail + '<br>' +
        '系统、游戏、温控 HAL 读到的仍是真实温度。常见原因：内核没有 nsenter，' +
        '或 SELinux 禁止切换命名空间。建议把本模块在 KernelSU 里设为「挂载命名空间：全局」，' +
        '或换一个支持 nsenter 的内核。';
      box.className = 'note warn';
    } else if (gk > 0) {
      box.innerHTML = '<b style="color:var(--ok)">已确认全局生效</b>' + detail + '<br>' +
        '系统、游戏、温控 HAL 读到的都是伪装后的温度。';
      box.className = 'note';
    } else if (uk > 0) {
      box.innerHTML = '<b style="color:var(--fg2)">无法验证是否全局生效</b>' + detail + '<br>' +
        '当前拿不到系统命名空间的读数（缺少 nsenter 或被 SELinux 拦），' +
        '所以不能确认系统读到的是伪装值。';
      box.className = 'note';
    } else if (s === 'local') {
      box.innerHTML = '<b style="color:var(--warn)">只对模块自己生效</b><br>' +
        '当前无法进入系统命名空间，系统、游戏、温控 HAL 读到的仍是真实温度。';
      box.className = 'note warn';
    } else {
      box.innerHTML = '<b style="color:var(--ok)">全局生效</b>（' + escapeHtml(s) + '）';
      box.className = 'note';
    }
  }

  function stInfo(z) {
    if (!z || num(z.on, 0) !== 1) { return { t: '未开启', c: '' }; }
    var ok = num(z.ok, 0), total = num(z.total, 0);
    if (z.st === 'ok') { return { t: '已生效 · ' + mLabel(z.m) + ' · ' + ok + '/' + total + ' 节点', c: 'ok' }; }
    if (z.st === 'part') { return { t: '部分生效 · ' + ok + '/' + total + ' 节点' + (z.m === 'write' ? '（内核只读）' : ''), c: 'part' }; }
    if (z.st === 'ro') { return { t: '本机只读，未生效', c: 'ro' }; }
    return { t: '已开启，但没接管到节点', c: 'ro' };
  }

  function tpTopHTML() {
    var h = '';
    for (var i = 0; i < TP_META.length; i++) {
      var meta = TP_META[i];
      var z = zoneOf(meta.k);
      var on = z && num(z.on, 0) === 1;
      var cur = (z && num(z.cur, -1) > 0) ? tempC(z.cur) : '—';
      var t = z ? num(z.t, 38) : 38;
      h += '<div class="tp-cell" data-tp-cell="' + meta.k + '">' +
        '<span class="n">' + meta.short + '</span>' +
        '<b data-tp-cur="' + meta.k + '"' + (on ? ' class="fake"' : '') + '>' + cur + '</b><i>℃</i>' +
        '<small data-tp-top-tgt="' + meta.k + '">目标 ' + t + '℃</small></div>';
    }
    return h;
  }

  function tpRowsHTML() {
    var h = '';
    for (var i = 0; i < TP_META.length; i++) {
      var meta = TP_META[i];
      var z = zoneOf(meta.k);
      var on = z && num(z.on, 0) === 1;
      var t = z ? num(z.t, 38) : 38;
      var cur = (z && num(z.cur, -1) > 0) ? tempC(z.cur) : '—';
      var si = stInfo(z);
      h += '<div class="tp-card" data-z="' + meta.k + '">' +
        '<div class="tp-head"><div class="tp-name"><b>' + meta.name + '</b><small>' + meta.desc + '</small></div>' +
        '<label class="switch"><input type="checkbox" data-tpsw="' + meta.k + '"' + (on ? ' checked' : '') + '><i></i></label></div>' +
        '<div class="tp-live"><span class="target">目标 <b data-tp-tgt="' + meta.k + '">' + t + '</b>℃</span>' +
        '<span class="now" style="font-size:11px">' + (on ? '伪装中' : '未开启') + '</span></div>' +
        '<div class="tp-status ' + si.c + '" data-tp-st="' + meta.k + '">' + si.t + '</div>' +
        '</div>';
    }
    return h;
  }

  /* v2.3：只在文字真的变了才写 DOM。
     直接 el.textContent = x 即使值相同也会让浏览器标记为「可能变更」，
     高频刷新 × 十几个节点，累积起来就是可感知的卡顿。 */
  function setTxt(el, v) {
    var s = String(v);
    if (el.textContent !== s) { el.textContent = s; }
  }

  function renderTp(o) {
    if (!o || o.ok !== 1) { return; }
    tpLast = o;
    var tps = tpSummary();
    setText('tileTpSub', tps);
    setText('tpHeadState', tps);
    setText('tFake', tpFakeTarget());
    setText('setTpSub', tps + ' ›');
    renderTpNs(o.ns, o.gk, o.lk, o.uk);
    /* ★ v4.5.0：首页只借用 tpget 更新「温度伪装」磁贴的一行摘要，
       页面上根本没有温度分区节点。旧逻辑照样跑 for 循环，
       每个分区 11 次 document.querySelectorAll —— 一次刷新上百次全文档扫描，
       元素全都查不到，纯属空转。这里先探一次有没有温度分区 DOM，没有就整段跳过。 */
    var hasZoneDom = document.querySelector('[data-tp-cur],[data-zcur]');
    for (var i = 0; hasZoneDom && i < TP_META.length; i++) {
      /* v2.3：用 IIFE 把每次迭代的 k/z/on/cur/si 锁住。
         var 在 for 里是函数级作用域，闭包共享同一份变量；
         一旦有异步或异常中断，就会读到最后一次迭代的值，
         表现为「某一格数字和别的一模一样」。包一层最稳。 */
      var _m = TP_META[i];
      var _z = zoneOf(_m.k);
      renderTpZone(_m.k, _z,
        !!(_z && num(_z.on, 0) === 1),
        (_z && num(_z.cur, -1) > 0) ? tempC(_z.cur) : '—',
        stInfo(_z));
    }
  }

  /* 单独一路的渲染：参数全部显式传入，不依赖外层循环变量 */
  function renderTpZone(k, z, on, cur, si) {
      document.querySelectorAll('[data-tp-cur="' + k + '"]').forEach(function (el) {
        setTxt(el, cur);
        cls(el, 'fake', !!on);
      });
      document.querySelectorAll('[data-tp-tgt="' + k + '"]').forEach(function (el) {
        setTxt(el, z ? num(z.t, 38) : 38);
      });
      document.querySelectorAll('[data-tp-top-tgt="' + k + '"]').forEach(function (el) {
        setTxt(el, '目标 ' + (z ? num(z.t, 38) : 38) + '℃');
      });
      document.querySelectorAll('[data-tp-st="' + k + '"]').forEach(function (el) {
        setTxt(el, si.t);
        var want = 'tp-status ' + si.c;
        if (el.className !== want) { el.className = want; }
      });
      document.querySelectorAll('[data-tpsw="' + k + '"]').forEach(function (el) {
        if (el.checked !== !!on) { el.checked = !!on; }
      });
      document.querySelectorAll('[data-zcur="' + k + '"]').forEach(function (el) { setTxt(el, cur); });
      document.querySelectorAll('[data-zbefore="' + k + '"]').forEach(function (el) {
        setTxt(el, z && num(z.before, -1) >= 0 ? tempC(z.before) : '—');
      });
      document.querySelectorAll('[data-znodes="' + k + '"]').forEach(function (el) {
        setTxt(el, z ? (num(z.ok, 0) + ' / ' + num(z.total, 0)) : '—');
      });
      document.querySelectorAll('[data-zmethod="' + k + '"]').forEach(function (el) { setTxt(el, mLabel(z && z.m)); });
      document.querySelectorAll('[data-zstate="' + k + '"]').forEach(function (el) { setTxt(el, si.t); });
      document.querySelectorAll('[data-ztotal="' + k + '"]').forEach(function (el) { setTxt(el, z ? num(z.total, 0) : 0); });
      document.querySelectorAll('[data-zok="' + k + '"]').forEach(function (el) { setTxt(el, z ? num(z.ok, 0) : 0); });
      document.querySelectorAll('[data-zrange="' + k + '"]').forEach(function (el) {
        /* 用户正在拖 / 正在聚焦输入时不要回写，否则一拖就被轮询刷新拉回去 */
        if (document.activeElement === el) { return; }
        if (el.getAttribute('data-drag') === '1') { return; }
        var tv = z ? num(z.t, 38) : 38;
        if (String(tv) !== String(el.value)) {
          el.value = tv;
          document.querySelectorAll('[data-zval="' + k + '"]').forEach(function (v) { setTxt(v, tv); });
        }
      });
      document.querySelectorAll('[data-zval="' + k + '"]').forEach(function (el) {
        if (el.getAttribute('data-drag') === '1') { return; }
        setTxt(el, z ? num(z.t, 38) : 38);
      });
  }

  var tpChain = Promise.resolve();
  function setTp(k, on, t) {
    /* 旧实现把整条 Promise 链串在 tpChain 上：只要有一次失败，
       链就永远停在 rejected 状态，之后所有开关都「点了没反应」。
       这里每步自己 catch，链本身永远不断。 */
    var zoneName = (TP_ZONE[k] && TP_ZONE[k].name) || k;
    tpChain = tpChain.then(function () {
      /* v2.3：关闭时不传温度，避免把「当前显示值」误写进配置。
         之前关闭也带着 t，后端 do_set 会先 cfg_set _T 再 cfg_set _ON 0，
         等于用户关一次开关，目标温度就被改成当时的读数了。 */
      var p = { act: 'tpset', z: k, on: on ? 1 : 0 };
      if (on && t !== undefined && t !== null && t !== '') { p.t = t; }
      return call(p);
    }).then(function (o) {
      if (o && o.ok === 1) {
        if (o.data && o.data.zones) { renderTp(o.data); } else { loadTp(true); }
        /* v3.9.0：开关会改变 tpoffActive / tempMount，必须补一次完整 status，
           否则下一次快照合并时首页还可能按旧状态把伪装值当成真实温度。 */
        guardFull();
        refresh(true, true).catch(function () {});
        toast(on ? (zoneName + '伪装已开启') : (zoneName + '伪装已关闭'));
      } else {
        toast((o && (o.err || o.msg)) || '设置失败', true);
        loadTp(true);
      }
      return o;
    })['catch'](function (e) {
      toast('设置失败：' + (e && e.message ? e.message : e), true);
      loadTp(true);
      return null;
    });
    return tpChain;
  }

  /* ---------------- 面板骨架 ---------------- */
  function sheetHead(title, sub) {
    return '<div class="sheet-head">' +
      '<button class="iconbtn back" data-sheet-act="back" aria-label="返回">‹</button>' +
      '<div class="grow"><h3 class="sheet-title">' + escapeHtml(title) + '</h3>' +
      (sub ? '<p class="sheet-sub">' + escapeHtml(sub) + '</p>' : '') + '</div>' +
      '<button class="iconbtn close" data-sheet-act="close" aria-label="关闭">✕</button></div>';
  }

  function openSheet(name, title, sub, body, foot, onMount) {
    var mask = $('sheetMask');
    var stack = $('sheetStack');
    if (!mask || !stack) { return null; }
    mask.hidden = false;
    document.body.classList.add('sheet-open');
    document.body.style.overflow = 'hidden';
    /* 面板打开：星空降到 12fps，把 GPU 让给磨砂/阴影/动画。
       之前这里没降帧，canvas 还在 30fps 全屏重绘，和 backdrop-filter 抢合成器，
       表现就是打开二级/三级面板时闪一下、滑动还发卡。 */
    if (window.__iqooSky && window.__iqooSky.slow) { window.__iqooSky.slow(); }
    /* 面板里要显示 effTUp / upper / fanOk 这些慢变字段，
       打开时立刻补一次完整状态，避免看到 3 秒前的旧值 */
    refresh(true, true).catch(function () {});
    var el = document.createElement('div');
    el.className = 'sheet';
    el.dataset.name = name;
    el.innerHTML = sheetHead(title, sub) +
      '<div class="sheet-body">' + body + '</div>' +
      (foot ? '<div class="sheet-foot">' + foot + '</div>' : '');
    if (sheetStack.length) { sheetStack[sheetStack.length - 1].el.classList.add('lower'); }
    stack.appendChild(el);
    sheetStack.push({ name: name, el: el });
    /* 面板是新建 DOM，曲线指标节点的缓存作废 */
    chartMetaCache = null;
    if (typeof onMount === 'function') {
      try { onMount(el); }
      catch (err) {
        /* 挂载回调里出错不能让整个面板变成「点了没反应」 */
        if (window.console) { console.error('[sheet] ' + name + ' mount failed', err); }
      }
    }
    syncTimers();
    return el;
  }

  function closeTop() {
    var item = sheetStack.pop();
    if (!item) { return; }
    chartMetaCache = null;
    var el = item.el;
    if (sheetStack.length) { sheetStack[sheetStack.length - 1].el.classList.remove('lower'); }
    el.classList.add('leaving');
    /* 等动画真正结束再移除，避免「还没画完就抽掉」造成的闪白 */
    var removed = false;
    var doRemove = function () {
      if (removed) { return; }
      removed = true;
      if (el.parentNode) { el.parentNode.removeChild(el); }
    };
    el.addEventListener('animationend', doRemove);
    setTimeout(doRemove, 260);
    if (!sheetStack.length) {
      var mask = $('sheetMask');
      if (mask) { mask.hidden = true; }
      document.body.classList.remove('sheet-open');
      document.body.style.overflow = '';
      if (window.__iqooSky && window.__iqooSky.restore) { window.__iqooSky.restore(); }
    }
    syncTimers();
    refreshOpen();
  }

  /* 电视遥控/返回键：把「后退」接到面板栈上，否则一按就直接退出 WebUI */
  function backKey() {
    if (sheetStack.length) { closeTop(); }
  }

  function closeAll() {
    var stack = $('sheetStack');
    if (stack) { stack.innerHTML = ''; }
    sheetStack = [];
    var mask = $('sheetMask');
    if (mask) { mask.hidden = true; }
    document.body.classList.remove('sheet-open');
    document.body.style.overflow = '';
    if (window.__iqooSky && window.__iqooSky.restore) { window.__iqooSky.restore(); }
    syncTimers();
  }

  function hasSheet(name) {
    for (var i = 0; i < sheetStack.length; i++) {
      if (sheetStack[i].name === name) { return true; }
    }
    return false;
  }

  function topSheet() {
    return sheetStack.length ? sheetStack[sheetStack.length - 1] : null;
  }

  function syncTimers() {
    /* 温度伪装面板只在「温度伪装 / 单路详情」里自动刷新。
       tpNodes（节点详情）主键是「重新检测」，不能被 0.5 秒轮询覆盖掉，
       否则刚跑完一次检测又被旧的 tpLast 刷回去，看起来像点了没反应。 */
    /* ★ v4.5.0：首页只是借 tpget 更新「温度伪装」磁贴的一行摘要，
       状态本身变得很慢，没必要跟面板一样 5 秒一次（那等于每分钟白跑 12 次 exec）。
       面板里要盯着看实时节点，保持 5 秒。 */
    if (hasSheet('tp') || hasSheet('tpZone')) {
      if (!tpTimer) { tpTimer = setInterval(function () { loadTp(true); }, 5000); }
      tpEveryCur = 5000;
    } else if (currentPage === 'home') {
      if (!tpTimer || tpEveryCur !== 15000) {
        if (tpTimer) { clearInterval(tpTimer); }
        tpEveryCur = 15000;
        tpTimer = setInterval(function () { loadTp(true); }, 15000);
      }
    } else if (tpTimer) {
      clearInterval(tpTimer); tpTimer = null; tpEveryCur = 0;
    }
    /* v3.9.0：日志不再 1.5 秒拉一次。首页 10 秒，打开日志面板 3 秒；
       日志本身是低频内容，拉这么勤只会白烧 CPU。 */
    var logEvery = hasSheet('log') ? 3000 : (currentPage === 'home' ? 10000 : 0);
    if (logEvery !== logEveryCur) {
      if (logTimer) { clearInterval(logTimer); logTimer = null; }
      logEveryCur = logEvery;
      if (logEvery > 0) { logTimer = setInterval(loadLog, logEvery); }
    }
    /* 功率曲线：改成每帧重画，而不是只跟着 0.5 秒的状态刷新画，
       这样平移、呼吸、区域渐变都是连贯的，不会一卡一卡 */
    if (hasSheet('chart') || currentPage === 'home') {
      if (!tickTimer) {
        /* ★ v4.5.0：700ms → 1000ms。曲线是 3 秒一个采样点，1 秒重绘已经完全够顺，
           从 1.4 次/秒降到 1 次/秒，长时间停留首页时省下的 CPU 是实打实的。 */
        tickTimer = setInterval(function () {
          if (document.hidden) { return; }
          if (hasSheet('chart') || currentPage === 'home') { drawPwChart(); updateChartMeta(); }
        }, 1000);
      }
    } else if (tickTimer) {
      clearInterval(tickTimer); tickTimer = null;
    }
  }

  function refreshOpen() {
    if (currentPage === 'power' && !topSheet()) { updatePowerPage(); }
    var top = topSheet();
    if (!top) { return; }
    /* ★ v2.8（治闪第 3 刀）：面板里正在打字 / 拖滑块时，这一拍完全跳过实时刷新。
       0.5 秒一次的读数写回会把用户刚输入的数字抹掉、或让光标跳到末尾，
       手上看着就是「编辑参数时界面一直在闪」。停手（失焦）后自动恢复刷新。 */
    if (isEditingInside(top.el)) { return; }
    /* v2.3：面板里只更新「会变的那几个数」，不要整块重绘。
       旧实现每次 refresh（0.5 秒）都会把 tp 面板所有 data-* 节点重写一遍，
       等于每 0.5 秒强制一次全量样式重算，叠加磨砂后就是卡顿的来源。 */
    if (top.name === 'mode') { updateModeSheet(top.el); }
    else if (top.name === 'modeDetail') { updateModeDetail(top.el); }
    else if (top.name === 'p200') { updateP200Panel(top.el); }
    else if (top.name === 'tp' || top.name === 'tpZone') {
      /* 温度面板自己有 5 秒的 tpTimer，这里不重复触发 */
    }
    /* 曲线面板有自己的 1 秒 tickTimer，这里不再重复画一遍，省一次整幅 canvas 重绘 */
    else if (top.name === 'tools') { updateToolsSheet(top.el); }
    else if (top.name === 'fccc') { updateFcccSheet(top.el); }
  }

  /* ---------------- 充电模式 ---------------- */
  function modeCardsHTML() {
    var cur = last ? num(last.mode, 4) : 4;
    var order = [1, 5, 2, 6, 4];
    var h = '';
    for (var oi = 0; oi < order.length; oi++) {
      var m = order[oi];
      var meta = MODE_META[m];
      var on = m === cur;
      h += '<button class="modecard' + (on ? ' active' : '') + '" data-m="' + m + '">' +
        '<span class="mode-ico">' + meta.ico + '</span>' +
        '<span class="mode-txt"><b>' + meta.name + '</b><small>' + meta.desc + '</small></span>' +
        '<span class="mode-tag">' + (on ? '当前' : meta.tag) + '</span></button>';
    }
    return h;
  }

  function updateModeSheet(el) {
    if (!el) { return; }
    var cur = last ? num(last.mode, 4) : 4;
    el.querySelectorAll('.modecard').forEach(function (card) {
      var on = num(card.dataset.m, 0) === cur;
      cls(card, 'active', on);
      var tag = card.querySelector('.mode-tag');
      if (tag) {
        var tv = on ? '当前' : (MODE_META[num(card.dataset.m, 4)] || {}).tag;
        if (tag.textContent !== tv) { tag.textContent = tv; }
      }
    });
  }

  function openModePanel() {
    var body = '<div class="sec"><div class="sec-title">选一个充电档位</div>' +
      modeCardsHTML() +
      '<div class="note">点一下切换档位；「自己调」会先打开功率面板，调完点保存才切过去。带「当前」标记的是正在用的档位。</div></div>';
    var foot = '<button id="btnAdvParams" class="btn btn-ghost">温度参数</button>' +
      '<button id="btnModeClose" class="btn btn-primary">完成</button>';
    openSheet('mode', '充电模式', '点一下立刻切换', body, foot, function (el) {
      el.querySelectorAll('.modecard').forEach(function (card) {
        card.addEventListener('click', function () {
          var m = num(card.dataset.m, 4);
          var isCur = last && num(last.mode, 4) === m;
          /* 自己调：点卡片先进功率面板，调完保存才切档 */
          if (m === 6) { openP200Panel(!isCur); return; }
          if (isCur) { openModeDetail(m); return; }
          setMode(m);
        });
      });
      var b = el.querySelector('#btnAdvParams'); if (b) { b.onclick = openParams; }
      var c = el.querySelector('#btnModeClose'); if (c) { c.onclick = closeAll; }
    });
  }

  function setMode(m) {
    toast('正在切到「' + (MODE_META[m] || MODE_META[4]).name + '」…');
    /* ★ v2.8：切完档位后的几拍强制走完整 status，
       否则 daemon 最长 3 秒后才读到新档位，中间的快照会把界面刷回旧档位（“闪回”）。 */
    guardFull();
    /* 后端 mode / setall 返回的是 {ok,msg,data:{...status...}}，
       旧代码把整个外层当成 status 去读 mode/effTUp，于是切换后
       「当前」标记、生效温度、功率上限全都读不到，要等下一轮轮询才补上，
       期间还会闪一下错误档位。这里统一解包 data。 */
    call({ act: 'mode', v: m }).then(function (o) {
      if (!o || o.ok !== 1) { throw new Error((o && o.msg) || '切换失败'); }
      if (o.data && o.data.ok === 1) {
        last = o.data;
        link(1);
        renderHome(o.data);
      }
      toast('已切到「' + (MODE_META[m] || MODE_META[4]).name + '」' + (o.msg ? ' · ' + o.msg : ''));
      return refresh(true, true);
    }).then(function () {
      openModeDetail(m);
    }).catch(function (e) {
      toast(e.message || String(e), true);
    });
  }

  function openModeDetail(m) {
    var meta = MODE_META[m] || MODE_META[4];
    var o = last || {};
    var cur = num(o.mode, 4) === m;
    var effT = num(o.effTUp, 0), effP = num(o.effPwrCap, 0);
    /* FCCC 的降档线会被本档停充温度收紧，提示里用真正生效的那条 */
    var fcccUp = num(o.fcccTempUp, 0) > 0 ? num(o.fcccTempUp, 0) : 430;
    if (effT > 0 && fcccUp > effT) { fcccUp = effT; }
    var body = '<div class="sec">' +
      '<div class="modecard active" style="cursor:default"><span class="mode-ico">' + meta.ico + '</span>' +
      '<span class="mode-txt"><b>' + meta.name + '</b><small>' + meta.desc + '</small></span>' +
      '<span class="mode-tag">' + (cur ? '当前' : '未启用') + '</span></div>' +
      '<div class="detail-grid">' +
      '<div class="detail-item"><span class="k">停充温度</span><span class="v" data-md="tup">' + (effT > 0 ? (effT / 10).toFixed(1) + '<small>℃</small>' : '不限') + '</span></div>' +
      '<div class="detail-item"><span class="k">恢复温度</span><span class="v" data-md="tdown">' + (num(o.effTDown, 0) > 0 ? (num(o.effTDown, 0) / 10).toFixed(1) + '<small>℃</small>' : '—') + '</span></div>' +
      '<div class="detail-item"><span class="k">功率上限</span><span class="v" data-md="pwr">' + (effP > 0 ? effP + '<small>W</small>' : '不限') + '</span></div>' +
      '<div class="detail-item"><span class="k">电流上限</span><span class="v">' + (num(o.maxFcc, 0) > 0 ? num(o.maxFcc, 0) + '<small>mA</small>' : '—') + '</span></div>' +
      '<div class="detail-item"><span class="k">保护进程</span><span class="v">' + (num(o.daemon, 0) === 1 ? '运行中' : '已停止') + '</span></div>' +
      '</div>' +
      (m === 1 ? '<div class="note warn" style="margin-top:10px">低温慢充把功率压在 15W 以内，温度低、充得稳。功率很小时个别充电器会判成电流太小而停充，模块会自动放开限流 30 秒重新握手，再按设定功率接管。</div>' : '') +
      (m === 5 ? '<div class="note" style="margin-top:10px">均衡档封顶 45W，42.0℃ 停充、39.0℃ 起充；日常想快一点又不想太热时用这一档。</div>' : '') +
      (m === 6 ? '<div class="note warn" style="margin-top:10px">自己调：拖到多少瓦，首页的充电功率就是多少瓦。模块每 3 秒按实测功率自己找齐（口侧和电池侧的损耗它自己补），不用你算；越过原厂电流封顶，硬上限 56A。45/42℃ 温度墙和 47℃ 硬停照旧。</div>' : '') +
      (m === 2 ? '<div class="note warn" style="margin-top:10px">极速快充不锁功率：切到本档会自动把可拉满的快充项放到最大（最大电流、FCCC 目标、温度冲刺与额外节点同步）；温度墙与硬停温度保持不变。电池会很热，不建议边充边玩大型游戏。</div>' : '') +
      ((m === 2 || m === 3 || m === 5) && num(o.fcccOn, 0) === 1 ? '<div class="note ok" style="margin-top:10px">FCCC 已开启：到 '+ (fcccUp / 10).toFixed(1) +'℃ 先按档位降电流，只有硬停 '+ ((num(o.hardT, 470) > 0 ? num(o.hardT, 470) : 470) / 10).toFixed(0) +'℃ 才真正停充。</div>' : '') +
      ((m === 1 || m === 4) && (o.fcccCfg !== undefined ? num(o.fcccCfg, 0) === 1 : num(o.fcccOn, 0) === 1) ? '<div class="note warn" style="margin-top:10px">FCCC 现在是开着的，但这个档位不执行（低温档刻意压功率、原厂档完全不介入）。切到「自己调」或「极速快充」才会生效。</div>' : '') +
      (m === 4 ? '<div class="note" style="margin-top:10px">交给手机：模块完全不介入，连温度保护也不做——充电电流、停充、温度全都由手机原厂策略决定。</div>' : '') +
      '</div>';
    var foot = '';
    if (!cur) { foot += '<button id="mdSwitch" class="btn btn-primary">切到这个档位</button>'; }
    if (m === 6) { foot += '<button id="mdParams" class="btn btn-ghost">功率</button>'; }
    else if (cur) { foot += '<button id="mdParams" class="btn btn-ghost">温度参数</button>'; }
    openSheet('modeDetail', meta.name, cur ? '当前正在使用' : '还没有启用', body, foot, function (el) {
      var sw = el.querySelector('#mdSwitch');
      if (sw) {
        sw.onclick = m === 6
          ? function () { openP200Panel(true); }
          : function () { setMode(m); };
      }
      var pp = el.querySelector('#mdParams');
      if (pp) {
        pp.onclick = m === 6
          ? function () { openP200Panel(!cur); }
          : openTempPanel;
      }
    });
  }

  function updateModeDetail(el) {
    if (!el || !last) { return; }
    var o = last;
    var effT = num(o.effTUp, 0), effP = num(o.effPwrCap, 0);
    var a = el.querySelector('[data-md="tup"]');
    if (a) {
      var ah = effT > 0 ? (effT / 10).toFixed(1) + '<small>℃</small>' : '不限';
      if (a.innerHTML !== ah) { a.innerHTML = ah; }
    }
    var b = el.querySelector('[data-md="tdown"]');
    if (b) {
      var bh = num(o.effTDown, 0) > 0 ? (num(o.effTDown, 0) / 10).toFixed(1) + '<small>℃</small>' : '—';
      if (b.innerHTML !== bh) { b.innerHTML = bh; }
    }
    var c = el.querySelector('[data-md="pwr"]');
    if (c) {
      var ch = effP > 0 ? effP + '<small>W</small>' : '不限';
      if (c.innerHTML !== ch) { c.innerHTML = ch; }
    }
  }

  /* ---------------- 高级参数 ---------------- */
  function frow(id, label, hint, unit, val) {
    return '<div class="frow"><div class="flabel"><b>' + label + '</b><small>' + hint + '</small></div>' +
      '<div class="finput"><input id="' + id + '" type="number" inputmode="numeric" value="' + escapeHtml(val) + '"><span>' + unit + '</span></div></div>';
  }

  /* ---------------- 充电功率（v2.7 新增） ----------------
     设计说明：
       这个面板做两件事——
       1) 按机型给出「建议电流」，机型来自 modelgear.sh 的匹配表
       2) 实际写入电流上限，走 pwrprobe.sh（自动探测可写节点）

     为什么不直接写固定节点：
       不同机型能写的节点完全不一样（battery/charge_control_limit、
       cms_class/fchg_fcc_ma、usb/input_current_limit……）。
       pwrprobe.sh 会逐个真写一次、回读确认，哪个能改就用哪个。
       这样换机型不用改代码。 */
  function openPwrPanel() {
    var body = '<div class="sec"><div class="sec-title">当前机型</div>' +
      '<div class="detail-grid" id="mgMeta">' +
      '<div class="detail-item"><span class="k">识别到的机型</span><span class="v" data-mg="name">读取中…</span></div>' +
      '<div class="detail-item"><span class="k">机型代码</span><span class="v" data-mg="code">—</span></div>' +
      '<div class="detail-item"><span class="k">建议功率</span><span class="v" data-mg="pw">—</span></div>' +
      '<div class="detail-item"><span class="k">建议电流</span><span class="v" data-mg="ma">—</span></div>' +
      '<div class="detail-item"><span class="k">代码类型</span><span class="v" data-mg="type">—</span></div>' +
      '</div>' +
      '<div class="mg-sel-row"><select id="mgSel" class="mg-sel"><option value="auto">自动识别（推荐）</option></select><span class="mg-badge" id="mgBadge">—</span></div>' +
      '<div class="note" id="mgWarn">机型是从系统属性自动识别的。识别错了可以在这里手动指定：手动指定优先于自动识别，选「自动识别」即可恢复。标「未验证」的代码是社区自造的型号标识，不保证能对上你的机器。</div></div>' +

      '<div class="sec" style="margin-top:12px"><div class="sec-title">充电电流上限</div>' +
      '<div class="slider-row"><input type="range" id="pwrRange" min="500" max="56000" step="100" value="5000">' +
      '<span class="rangeval"><b id="pwrVal">5000</b><small>mA</small></span></div>' +
      '<div class="note">这个值直接写进手机的充电电流限制节点，同时同步到保护进程的电流上限，' +
      '不会被守护进程改回去。范围 500–56000mA（56A）。' +
      '<b>调大 = 充得更快、更热</b>；<b>调小 = 更慢、更凉</b>。' +
      '实际能不能跑到，取决于充电器、线材和电池温度，可以边充边看首页的充电功率；' +
      '温度到线时 FCCC / 硬停保护仍会优先降流或停充。</div>' +
      '<div id="pwrNodeBox" class="note" style="margin-top:8px">正在探测可写节点…</div></div>' +

      '<div class="note warn" style="margin-top:10px">提醒：功率 = 电压 × 电流。' +
      '如果充电器只给到 9V，电流拉到 5A 也只有 45W；' +
      '想更高需要充电器本身支持更高电压档。</div>';

    var foot = '<button id="btnMg" class="btn btn-ghost">用机型建议值</button>' +
      '<button id="btnPwrReset" class="btn btn-ghost">还原</button>' +
      '<button id="btnPwrClose" class="btn btn-primary">完成</button>';

    openSheet('pwr', '充电功率', '按机型选档位 · 直接控制充电电流', body, foot, function (el) {
      var rng = el.querySelector('#pwrRange');
      var val = el.querySelector('#pwrVal');
      var mgBox = el.querySelector('[data-mg="ma"]');

      /* 读取机型建议值 */
      call({ act: 'modelgear' }).then(function (o) {
        if (!o || o.ok !== 1) { return; }
        var nameEl = el.querySelector('[data-mg="name"]');
        var codeEl = el.querySelector('[data-mg="code"]');
        var pwEl = el.querySelector('[data-mg="pw"]');
        if (nameEl) { nameEl.textContent = o.name || '未适配机型'; }
        if (codeEl) { codeEl.textContent = o.code || 'GEN'; }
        if (pwEl) { pwEl.innerHTML = (o.pw || 0) + '<small>W</small>'; }
        if (mgBox) { mgBox.innerHTML = (o.ma || 0) + '<small>mA</small>'; }
        el.dataset.sugMa = String(o.ma || 0);
      }).catch(function () {
        var nameEl = el.querySelector('[data-mg="name"]');
        if (nameEl) { nameEl.textContent = '读取失败'; }
      });
      /* ★ v2.8：机型选择器 —— 自动识别不准时可手动指定（手动优先于自动）。
         列表一次拿全（35 行），识别错了不用自己去翻代码。 */
      var mgSel = el.querySelector('#mgSel');
      var mgBadge = el.querySelector('#mgBadge');
      var mgWarn = el.querySelector('#mgWarn');
      function mgPaint(rec, manual) {
        rec = rec || {};
        var ty = rec.type || '未知';
        var bad = (ty === '自造标识');
        var nameEl = el.querySelector('[data-mg="name"]');
        var codeEl = el.querySelector('[data-mg="code"]');
        var pwEl = el.querySelector('[data-mg="pw"]');
        var maEl = el.querySelector('[data-mg="ma"]');
        var tyEl = el.querySelector('[data-mg="type"]');
        if (nameEl) { nameEl.textContent = rec.name || '未适配机型'; }
        if (codeEl) { codeEl.textContent = rec.code || 'GEN'; }
        if (pwEl) { pwEl.innerHTML = num(rec.pw, 0) + '<small>W</small>'; }
        if (maEl) { maEl.innerHTML = num(rec.ma, 0) + '<small>mA</small>'; }
        if (tyEl) { tyEl.textContent = ty + (manual ? ' · 手动指定' : ''); }
        if (mgBadge) {
          mgBadge.textContent = manual ? '手动指定' : (bad ? '未验证' : (ty === '通用' ? '通用档' : '已适配'));
          mgBadge.className = 'mg-badge' + ((bad && !manual) ? ' warn' : '');
        }
        if (mgWarn) {
          mgWarn.className = 'note' + (bad ? ' warn' : '');
          if (bad) {
            mgWarn.textContent = '⚠ 代码 ' + (rec.code || '') + ' 是「自造标识」——社区自己造的型号标识，不是 vivo 官方型号，档位数值只能当参考，不保证和你的机器对得上。建议选完用下面的滑块自己试一下再定。';
          } else if (manual) {
            mgWarn.textContent = '当前是手动指定的机型，优先于自动识别。想回到自动识别，把上面选回「自动识别」就行。';
          } else {
            mgWarn.textContent = '机型是从系统属性自动识别的。识别错了可以在这里手动指定（手动指定优先于自动识别）。标「未验证」的代码是社区自造的型号标识，不保证能对上你的机器。';
          }
        }
        el.dataset.sugMa = String(num(rec.ma, 0));
      }
      if (mgSel) {
        (function mgLoad() {
          call({ act: 'modelgearlist' }).then(function (o) {
            if (!o || o.ok !== 1 || !o.models) { mgSel.innerHTML = '<option value="auto">机型表读取失败</option>'; return; }
            var h = '<option value="auto">自动识别（推荐）</option>';
            for (var i = 0; i < o.models.length; i++) {
              var m = o.models[i];
              h += '<option value="' + m.code + '">' + m.code + ' · ' + m.name + ' · ' + m.ma + 'mA' + (m.type === '自造标识' ? ' · 未验证' : '') + '</option>';
            }
            mgSel.innerHTML = h;
            mgSel.value = (o.manual && o.manual !== '') ? o.manual : 'auto';
            mgPaint(o.auto, o.source === 'manual');
          })['catch'](function () { mgSel.innerHTML = '<option value="auto">机型表读取失败</option>'; });
        })();
        mgSel.onchange = function () {
          var v = mgSel.value || 'auto';
          call({ act: 'modelgearset', v: v }).then(function (o) {
            if (!o || o.ok !== 1) { throw new Error((o && o.msg) || '设置失败'); }
            var man = num(o.manual, 0) === 1;
            mgPaint(o, man);
            mgSel.value = man ? o.code : 'auto';
            if (mgSel.blur) { mgSel.blur(); }
            guardFull();
            toast(o.msg || '已设置');
          })['catch'](function (e) { toast('设置失败：' + (e.message || e), true); });
        };
      }

      /* 探测可写节点 */
      var nodeBox = el.querySelector('#pwrNodeBox');
      call({ act: 'pwrscan' }).then(function (o) {
        if (!o || o.ok !== 1) { return; }
        if (o.node) {
          nodeBox.textContent = '使用的节点：' + o.node + '（单位 ' + (o.unit || '?') + '，当前 ' + (o.cur || 0) + 'mA）';
          nodeBox.className = 'note';
          if (rng && o.cur > 0 && document.activeElement !== rng) {
            rng.value = o.cur;
            if (val) { val.textContent = o.cur; }
          }
        } else {
          nodeBox.textContent = '没有找到可写的电流节点。这台手机的充电电流可能由驱动独占，改不了。' +
            '温度伪装和充电模式仍然可以正常用。';
          nodeBox.className = 'note warn';
        }
      }).catch(function () {
        nodeBox.textContent = '节点探测失败（可能没有 root 权限）';
        nodeBox.className = 'note warn';
      });

      if (rng) {
      /* ★ v2.8（治卡第 2 刀）：滑块写入做 500ms 防抖。
         旧版每松开一次就发一次请求，而后端每次都要 fork pwrprobe.sh 真写并回读，
         连着拖几下就把请求排成队，表现就是拖动时一卡一卡、数字还在跳。
         现在只在停手 500ms 后写一次。 */
      var pushPwr = debounce(function (v) {
        call({ act: 'pwrlimit', v: v }).then(function (o) {
          if (!o || o.ok !== 1) { throw new Error((o && o.msg) || '设置失败'); }
          guardFull();
          toast(v + 'mA · ' + (o.msg || '已设置'), num(o.warn, 0) === 1);
        })['catch'](function (e) { toast('设置失败：' + (e.message || e), true); });
      }, 500);
        rng.addEventListener('input', function () { if (val) { val.textContent = rng.value; } });
        rng.addEventListener('change', function () {
          var v = num(rng.value, 0);
          pushPwr(v);
        });
      }

      var mg = el.querySelector('#btnMg');
      if (mg) {
        mg.onclick = function () {
          var sug = num(el.dataset.sugMa, 0);
          if (!sug) { toast('还没有读到机型建议值', true); return; }
          if (rng) { rng.value = sug; }
          if (val) { val.textContent = sug; }
          call({ act: 'pwrlimit', v: sug }).then(function (o) {
            if (!o || o.ok !== 1) { throw new Error((o && o.msg) || '设置失败'); }
            toast('已用机型建议值 ' + sug + 'mA' + (o.msg ? '（' + o.msg + '）' : ''), num(o.warn, 0) === 1);
          }).catch(function (e) { toast('设置失败：' + (e.message || e), true); });
        };
      }

      var rs = el.querySelector('#btnPwrReset');
      if (rs) {
        rs.onclick = function () {
          call({ act: 'pwrrelease' }).then(function (o) {
            if (o && o.ok === 1) { toast(o.msg || '已还原'); }
            else { toast((o && o.msg) || '还原失败', true); }
          }).catch(function (e) { toast('还原失败：' + (e.message || e), true); });
        };
      }

      var cl = el.querySelector('#btnPwrClose');
      if (cl) { cl.onclick = closeAll; }
    });
  }

  /* ---------------- FCCC 电流策略面板（v2.8 新增，纯 shell 策略层） ----------------
     背景：v2.7 只有「MAX_FCC 一个上限 + 慢抬慢降」，温度一到就整条掉进直驱，
           属于「要么满要么零」。FCCC 层把「电池侧充电电流」当成一等公民：
             目标电流 + 温度分档（越线降档 / 跌回恢复）+ 死区防抖 + 封顶。
           算法全部在守护的 3 秒控制拍里用 shell 算完，不跑任何 arm64 二进制，
           所以这里只做三件事：开关、填目标与温度线、选策略模式；
           「实际发出去多少」由守护每拍现算，面板上实时显示。
     说明：面板里只有“实发电流”这一小块会随 0.5 秒快照更新，输入框从不被回写，
           所以编辑参数时不会闪。
  ------------------------------------------------------------------------- */
  var FCCC_MODES = [
    ['1', '恒流优先', '不因温度降档：只要不超封顶就一直按目标电流走，手机不烫时最省心。'],
    ['2', '温度优先', '越线就往下让一档（100%→70%→45%→30%），跌回恢复线再一档一档加回来，降温最快。'],
    ['3', '均衡阶梯', '越线按 85%/65%/45% 三段让，跌回恢复线才回满，电流和温度兼顾（默认推荐）。']
  ];
  function fcccModeName(m) {
    m = String(m);
    for (var i = 0; i < FCCC_MODES.length; i++) { if (FCCC_MODES[i][0] === m) { return FCCC_MODES[i][1]; } }
    return '均衡阶梯';
  }
  function fcccModeNote(m) {
    m = String(m);
    for (var i = 0; i < FCCC_MODES.length; i++) { if (FCCC_MODES[i][0] === m) { return FCCC_MODES[i][2]; } }
    return '';
  }
  function openFcccPanel() {
    var o = last || {};
    var on = num(o.fcccOn, 0) === 1;
    var cfgOn = o.fcccCfg !== undefined ? num(o.fcccCfg, 0) === 1 : on;
    var mode = String(num(o.fcccMode, 3));
    var chips = '';
    for (var i = 0; i < FCCC_MODES.length; i++) {
      chips += '<button type="button" class="segbtn' + (FCCC_MODES[i][0] === mode ? ' on' : '') + '" data-fm="' + FCCC_MODES[i][0] + '">' + FCCC_MODES[i][1] + '</button>';
    }
    var body = '<div class="sec"><div class="sec-title">策略开关</div>' +
      '<div class="swline"><span class="swtxt"><b>按温度自动调充电电流</b><small>关掉就完全回到旧行为（只有最大电流上限）</small></span>' +
      '<label class="switch"><input type="checkbox" id="fcccOn"' + (cfgOn ? ' checked' : '') + '><i></i></label></div>' +
      '<div class="note" id="fcccLive">' + (on ? '正在读取实发电流…' : (cfgOn ? '已开启，但当前档位不执行，切到「自己调」或「极速」才会生效。' : '现在没有开。开着的时候这里会显示守护每一拍算出来的实发电流。')) + '</div></div>' +
      '<div class="sec" style="margin-top:12px"><div class="sec-title">目标与温度线</div><div class="form">' +
      frow('fTgt', '目标电流', '想要的电池侧充电电流', 'mA', num(o.fcccTarget, 12000)) +
      frow('fUp', '降档温度', '到这条线开始往下让电流', '℃', tempC(o.fcccTempUp) === '—' ? '43.0' : tempC(o.fcccTempUp)) +
      frow('fDown', '恢复温度', '跌回这条线以下才加回来（要低于降档温度）', '℃', tempC(o.fcccTempDown) === '—' ? '40.0' : tempC(o.fcccTempDown)) +
      frow('fDz', '死区', '变化小于它就保持不动，防止来回抖', 'mA', num(o.fcccDeadzone, 200)) +
      frow('fClamp', '本层封顶', '0 = 用最大充电电流；只会更小，不会更大', 'mA', num(o.fcccClamp, 0)) +
      '</div></div>' +
      '<div class="sec" style="margin-top:12px"><div class="sec-title">策略模式</div>' +
      '<div class="seg3" id="fcccMode">' + chips + '</div>' +
      '<div class="note" id="fcccModeNote">' + fcccModeNote(mode) + '</div></div>' +
      '<div class="note warn" style="margin-top:10px">只在「极致」「均衡」「自己调」档位生效；低温档（刻意压功率）和原厂档不参与，免得互相打架。<br>' +
      '开启后，本档原来的“到线停充”会改由这里的「降档温度」接管——先降电流，只有硬停温度才会真的停充。<br>' +
      '如果这里填的降档温度高于本档停充温度，会按停充温度先降档（不会为了降档把停充温度抬高）。<br>' +
      '目标电流如果超过「最大充电电流」或当前档位的功率上限，会被压到那个较小的值（封顶只会更小，不会更大）。</div>';
    var foot = '<button id="fcccSave" class="btn btn-primary">保存并生效</button>' +
      '<button id="fcccOff" class="btn btn-ghost">关闭策略</button>' +
      '<button id="fcccDoneP" class="btn btn-ghost">完成</button>';
    openSheet('fccc', '电流策略（FCCC）', '目标电流 + 温度分档 · 纯脚本实现', body, foot, function (el) {
      var sel = mode;
      el.querySelectorAll('[data-fm]').forEach(function (b) {
        b.onclick = function () {
          sel = b.getAttribute('data-fm');
          el.querySelectorAll('[data-fm]').forEach(function (x) { cls(x, 'on', x === b); });
          var nt = el.querySelector('#fcccModeNote');
          if (nt) { nt.textContent = fcccModeNote(sel); }
        };
      });
      var sw = el.querySelector('#fcccOn');
      if (sw) {
        sw.onchange = function () {
          var v = sw.checked ? 1 : 0;
          sw.disabled = true;
          call({ act: 'set', k: 'FCCC_ENABLE', v: v }).then(function (r) {
            sw.disabled = false;
            if (!r || r.ok !== 1) { throw new Error((r && r.msg) || '设置失败'); }
            guardFull();
            toast(v ? '电流策略已开启' : '电流策略已关闭');
            if (sw.blur) { sw.blur(); }
            if (v) { return fcccEnsureMode(); }
            return refresh(true, true);
          })['catch'](function (e) { sw.disabled = false; toast('设置失败：' + (e.message || e), true); });
        };
      }
      var sv = el.querySelector('#fcccSave');
      if (sv) { sv.onclick = function () { saveFccc(el, sv, sel); }; }
      var of = el.querySelector('#fcccOff');
      if (of) {
        of.onclick = function () {
          of.disabled = true;
          call({ act: 'set', k: 'FCCC_ENABLE', v: 0 }).then(function (r) {
            of.disabled = false;
            if (!r || r.ok !== 1) { throw new Error((r && r.msg) || '设置失败'); }
            if (sw) { sw.checked = false; }
            guardFull();
            toast('已关闭电流策略，完全交给原来的逻辑');
          })['catch'](function (e) { of.disabled = false; toast('关闭失败：' + (e.message || e), true); });
        };
      }
      var dn = el.querySelector('#fcccDoneP');
      if (dn) { dn.onclick = closeAll; }
      updateFcccSheet(el);
    });
  }
  /* 面板里唯一会随快照变化的一小块（纯文本，不碰输入框 ⇒ 不会闪） */
  function updateFcccSheet(el) {
    if (!el || !last) { return; }
    var o = last;
    var on = num(o.fcccOn, 0) === 1;
    var cfgOn = o.fcccCfg !== undefined ? num(o.fcccCfg, 0) === 1 : on;
    var box = el.querySelector('#fcccLive');
    if (!box) { return; }
    if (cfgOn && !on) {
      var s0 = '已开启，但当前档位（低温慢充 / 原厂）不执行 FCCC；切到「极致」「均衡」或「自己调」才生效。';
      if (box.textContent !== s0) { box.textContent = s0; }
      return;
    }
    if (!cfgOn) {
      var s0b = '现在没有开。开着的时候这里会显示守护每一拍算出来的实发电流。';
      if (box.textContent !== s0b) { box.textContent = s0b; }
      return;
    }
    if (num(o.fcccErr, 0) === 1) {
      var s0c = '电流没写进节点（驱动拒写/权限不足），策略未生效；已自动重试，可看日志确认。';
      if (box.textContent !== s0c) { box.textContent = s0c; }
      return;
    }
    var eff = num(o.fcccEff, 0);
    var tgt = num(o.fcccTarget, 0);
    var stg = num(o.fcccStage, 0);
    var t = tempC(o.temp);
    /* ★ v2.9：目标电流会被 MAX_FCC / 本层封顶 / 本档功率上限压小，这里按同一口径
       显示「实际目标」，否则面板写着 12000、实发永远 8000，看着像策略没生效 */
    var cap = num(o.maxFcc, 0) > 0 ? num(o.maxFcc, 0) : 17600;
    var cl = num(o.fcccClamp, 0);
    if (cl > 0 && cl < cap) { cap = cl; }
    var pcap = num(o.effPwrCap, 0);
    if (pcap > 0) {
      var vb = num(o.vbat, 0) > 0 ? num(o.vbat, 0) : 4300;
      var pma = Math.round(pcap * 1000000 / vb);
      if (pma > 0 && pma < cap) { cap = pma; }
    }
    if (tgt > cap) { tgt = cap; }
    /* 降档线会被本档停充温度收紧（安全优先），这里显示真实生效的那条线 */
    var up = num(o.fcccTempUp, 0);
    var et = num(o.effTUp, 0);
    if (et > 0 && (up <= 0 || up > et)) { up = et; }
    var s = '实发 ' + (eff > 0 ? eff + ' mA' : '—（等下一拍）') + ' · 目标 ' + tgt + 'mA · 电池温度 ' + t + '℃' +
      ' · 模式 ' + fcccModeName(o.fcccMode) + (up > 0 ? ' · 降档线 ' + (up / 10).toFixed(1) + '℃' : '') +
      (stg > 0 ? ' · 已降档 ' + stg + ' 级' : ' · 未降档');
    if (box.textContent !== s) { box.textContent = s; }
  }
  /* 读输入框 → 整数（可乘 10，用于 0.1℃ 档位）；空值返回 null */
  function val10(el, sel, mul) {
    var inp = el.querySelector(sel);
    if (!inp) { return null; }
    var raw = String(inp.value).trim();
    if (raw === '') { return null; }
    var v = Number(raw);
    if (!isFinite(v)) { return NaN; }
    return Math.round(v * mul);
  }
  function saveFccc(el, btn, mode) {
    var t = val10(el, '#fTgt', 1), up = val10(el, '#fUp', 10), dn = val10(el, '#fDown', 10),
      dz = val10(el, '#fDz', 1), cl = val10(el, '#fClamp', 1);
    var all = [t, up, dn, dz, cl];
    for (var i = 0; i < all.length; i++) {
      if (all[i] !== null && !isFinite(all[i])) { toast('温度/电流请填数字', true); return; }
    }
    if (t !== null && (t < 500 || t > 56000)) { toast('目标电流请填 500–56000mA', true); return; }
    if (up !== null && (up < 300 || up > 450)) { toast('降档温度请填 30–45℃', true); return; }
    if (dn !== null && (dn < 300 || dn > 450)) { toast('恢复温度请填 30–45℃', true); return; }
    if (up !== null && dn !== null && dn >= up) { toast('恢复温度要低于降档温度', true); return; }
    if (dz !== null && (dz < 0 || dz > 3000)) { toast('死区请填 0–3000mA', true); return; }
    if (cl !== null && (cl < 0 || cl > 56000)) { toast('封顶请填 0–56000mA', true); return; }
    var p = { act: 'setall', FCCC_MODE: mode, FCCC_ENABLE: 1 };
    if (t !== null) { p.FCCC_TARGET_MA = t; }
    if (up !== null) { p.FCCC_TEMP_UP = up; }
    if (dn !== null) { p.FCCC_TEMP_DOWN = dn; }
    if (dz !== null) { p.FCCC_DEADZONE = dz; }
    if (cl !== null) { p.FCCC_MAX_CLAMP = cl; }
    btn.disabled = true;
    call(p).then(function (r) {
      btn.disabled = false;
      if (!r || r.ok !== 1) { throw new Error((r && r.msg) || '保存失败'); }
      toast('电流策略已保存并生效');
      guardFull();
      return fcccEnsureMode();
    }).then(function () {
      return refresh(true, true);
    })['catch'](function (e) {
      btn.disabled = false;
      toast('保存失败：' + (e.message || e), true);
    });
  }
  /* 原厂档（4）/低温档（1）下守护不会执行 FCCC —— 自动切到「自己调」档。
     ★ v2.9 修复：旧版只处理了原厂档，在低温慢充档打开策略会「显示已开启但完全没反应」 */
  function fcccEnsureMode() {
    var m = num((last || {}).mode, 4);
    if (m === 2 || m === 3 || m === 5) { return Promise.resolve(); }
    return call({ act: 'mode', v: '3' }).then(function (r) {
      if (r && r.ok === 1) { toast('已顺手切到「自己调」档，策略才会执行'); }
    })['catch'](function () {});
  }
  /* ---------------- 温度面板（停充 / 起充） ---------------- */
  function openTempPanel() {
    var o = last || {};
    var body = '<div class="sec"><div class="sec-title">温度保护线</div><div class="form">' +
      frow('pHardT', '硬停温度', '电池到这温度一定停充，最优先', '℃', tempC(o.hardT) === '—' ? '45' : tempC(o.hardT)) +
      frow('pCusUp', '停充温度', '「自己调」档用到的停充线', '℃', tempC(o.cusTUp) === '—' ? '40' : tempC(o.cusTUp)) +
      frow('pCusDown', '起充温度', '降回这条线以下才恢复充电', '℃', tempC(o.cusTDown) === '—' ? '37' : tempC(o.cusTDown)) +
      '</div></div>' +
      '<div class="note" style="margin-top:10px">温度线是全局兜底参数；停充 / 起充只对「自己调」档生效，其它档位用各自的固定温度。改完点保存，几秒内生效，不会切换当前档位。温度伪装在外面「温度伪装」入口单独设置。</div>';
    var foot = '<button id="btnResetT" class="btn btn-ghost">恢复当前值</button>' +
      '<button id="btnSaveT" class="btn btn-primary">保存温度</button>';
    openSheet('params', '温度', '停充线 · 起充线', body, foot, function (el) {
      var r = el.querySelector('#btnResetT');
      if (r) { r.onclick = function () { closeTop(); openTempPanel(); }; }
      var s = el.querySelector('#btnSaveT');
      if (s) { s.onclick = function () { saveTempParams(el, s); }; }
    });
  }

  /* ---------------- 自己调 · 功率参数面板 ----------------
     pendingSwitch=true 表示是从「别的档位点自己调卡片」进来的：
     先在本面板调参数，点保存成功后才真正切到「自己调」档。 */
  /* ---------------- 200W 专用档（MODE=6） ----------------
     设计：只让用户拖一个瓦数，其它参数全由模块每拍自己换算。
       目标电流(mA) = 功率(W) × 1000000 ÷ 电池电压(mV)
     这条路越过了 MAX_FCC 封顶（所以能突破 17.6A 的原厂上限），
     但模块自己的 56000mA 硬上限、温度墙（复用极致档 45/42℃、亮屏 42/40℃）
     和 47℃ 硬停照旧生效。所以面板里直接把「换算出来的电流」摆出来，
     拖到 200W 但电池电压只有 3.6V 时要 55.6A，56A 以内都给写。
  */
  function openP200Panel(pendingSwitch) {
    var o = last || {};
    var curMode = num(o.mode, 4);
    var willSwitch = pendingSwitch === true && curMode !== 6;
    var w = num(o.p200w, 0);
    if (w < 45 || w > 200) { w = 200; }
    var body = '<div class="sec"><div class="bigval" style="padding-top:2px">' +
      '<b id="p200Big">' + w + '</b><i>W</i>' +
      '<span id="p200Sub">拖到多少，充电功率就是多少</span></div>' +
      '<div class="slider-row"><input type="range" id="p200Range" min="45" max="200" step="1" value="' + w + '">' +
      '<span class="rangeval"><b id="p200Val">' + w + '</b><small>W</small></span></div>' +
      '<div style="display:flex;gap:8px;flex-wrap:wrap;margin:2px 0 6px">' +
      [65, 100, 120, 150, 200].map(function (x) {
        return '<button class="btn btn-ghost btn-sm" data-p200="' + x + '">' + x + 'W</button>';
      }).join('') +
      '</div>' +
      '<div class="detail-grid" style="margin-top:4px">' +
      '<div class="detail-item"><span class="k">现在充到</span><span class="v" id="p200Now">—</span></div>' +
      '<div class="detail-item"><span class="k">对齐情况</span><span class="v" id="p200Diff">—</span></div>' +
      '</div>' +
      '<div class="note" id="p200Hint" style="margin-top:8px">插上充电器后模块每 3 秒对一次表：低了往上顶、高了往下收，口侧和电池侧的损耗它自己补，你不用管。</div>' +
      '</div>' +
      '<div class="note">温度保护照旧：到 45℃（熄屏）/42℃（亮屏）先停充降温，降到 42/40℃ 再接着充；47℃ 硬停。实际能到多少瓦，还看充电器和线材给不给。</div>';
    var foot = '<button id="btnReset200" class="btn btn-ghost">恢复当前值</button>' +
      '<button id="btnSave200" class="btn btn-primary">' + (willSwitch ? '保存并切到「自己调」' : '保存') + '</button>';
    openSheet('p200', willSwitch ? '自己调 · 功率' : '自己调', willSwitch ? '先调功率，保存后切档' : '拖多少，充电功率就是多少', body, foot, function (el) {
      var r = el.querySelector('#p200Range');
      var big = el.querySelector('#p200Big');
      var val = el.querySelector('#p200Val');
      function paint(v) {
        if (big) { big.textContent = v; }
        if (val) { val.textContent = v; }
        updateP200Panel(el, v);
      }
      if (r) {
        r.addEventListener('input', function () { holdParamEdit(4000); paint(parseInt(r.value, 10) || 45); });
        r.addEventListener('change', function () { paint(parseInt(r.value, 10) || 45); });
      }
      el.querySelectorAll('[data-p200]').forEach(function (b) {
        b.addEventListener('click', function () {
          var v = num(b.getAttribute('data-p200'), 0);
          if (!v) { return; }
          if (r) { r.value = v; }
          holdParamEdit(4000);
          paint(v);
        });
      });
      paint(w);
      var rs = el.querySelector('#btnReset200');
      if (rs) { rs.onclick = function () { closeTop(); openP200Panel(pendingSwitch); }; }
      var sv = el.querySelector('#btnSave200');
      if (sv) { sv.onclick = function () { saveP200Params(el, sv, willSwitch); }; }
    });
  }

  /* ★ v4.6.0：自己调面板的实时对比。设定值和「现在充到多少」都用首页同一个口径（口侧），
     用户一眼能看出还差多少。refresh 每拍会自动调到这里。 */
  function updateP200Panel(el, targetW) {
    if (!el) { return; }
    var o = last || {};
    var mode = num(o.mode, 4);
    var now = chgPower(o);
    var target = targetW;
    if (target === undefined) {
      var r0 = el.querySelector('#p200Range');
      target = r0 ? (parseInt(r0.value, 10) || 0) : num(o.p200w, 0);
    }
    var nowEl = el.querySelector('#p200Now');
    var diffEl = el.querySelector('#p200Diff');
    var hint = el.querySelector('#p200Hint');
    var charging = mode === 6 && now > 0;
    if (nowEl) {
      nowEl.innerHTML = charging ? (Math.round(now * 10) / 10) + '<small>W</small>' : '—';
    }
    if (diffEl) {
      if (!charging) {
        diffEl.innerHTML = '<small style="color:var(--muted,#8a8f98)">未在充电</small>';
      } else {
        var d = Math.round((now - target) * 10) / 10;
        var tol = Math.max(2, target * 0.04);
        var ok = Math.abs(d) <= tol;
        diffEl.innerHTML = ok
          ? '<span style="color:var(--ok,#34c759)">已对齐</span>'
          : '<span style="color:var(--warn,#e6a23c)">' + (d > 0 ? '+' : '') + d + '<small>W</small></span>';
      }
    }
    if (hint && charging) {
      var tol2 = Math.max(2, target * 0.04);
      var soc = num(o.soc, 0);
      if (soc >= 80 && now < target * 0.6) {
        /* 恒压段：电池吃不下这么多，模块跟着电池走，不是没对齐 */
        hint.innerHTML = '电池已经 ' + soc + '%，快充满了会自动降功率，这是电池保护，不是没对齐。';
      } else {
        hint.innerHTML = Math.abs(now - target) <= tol2
          ? '已经对上了，后面它会自己稳住；插拔充电器后会重新对齐一次。'
          : '正在往 ' + target + 'W 收，低了往上顶、高了往下收，不用你管。';
      }
    }
  }

  function saveP200Params(el, btn, willSwitch) {
    var r = el.querySelector('#p200Range');
    var w = r ? (parseInt(r.value, 10) || 0) : 0;
    if (!(w >= 45 && w <= 200)) { toast('功率请选 45–200W', true); return; }
    holdParamEdit(6000);
    btn.disabled = true;
    call({ act: 'setall', P200_PWR_W: w }).then(function (o) {
      btn.disabled = false;
      if (!o || o.ok !== 1) { throw new Error((o && o.msg) || '保存失败'); }
      if (!willSwitch) {
        toast('已设为 ' + w + 'W（在「自己调」档生效，档位没变）');
        guardFull();
        return refresh(true, true);
      }
      return call({ act: 'mode', v: 6 }).then(function (x) {
        if (!x || x.ok !== 1) { throw new Error('功率已保存，但切档失败：' + ((x && x.msg) || '未知原因')); }
        if (x.data && x.data.ok === 1) { last = x.data; }
        guardFull();
        toast('已设为 ' + w + 'W 并切到「自己调」');
        closeAll();
        return refresh(true, true);
      });
    }).catch(function (e) {
      btn.disabled = false;
      toast('保存失败：' + (e.message || e), true);
    });
  }

  function openCustomPwrPanel(pendingSwitch) {
    var o = last || {};
    var curMode = num(o.mode, 4);
    var willSwitch = pendingSwitch === true && curMode !== 3;
    var fmOn = num(o.cusForceMax, 0) === 1;
    var forceW = num(o.cusForceW, 0);
    var boostW = num(o.cusBoostW, 0);
    var boostSoc = num(o.cusBoostSoc, 80);
    if (boostSoc < 1) { boostSoc = 80; }
    var boostNodes = num(o.cusBoostNodes, 0) === 1;
    var body = '<div class="sec"><div class="sec-title">功率与电流（自己调档）</div><div class="form">' +
      frow('pCusPwr', '自定义功率上限', '填 0 表示不锁功率', 'W', num(o.cusPwr, 45)) +
      '<div class="swline"><span class="swtxt"><b>强制最大电流</b><small>打开后忽略上面的功率上限，直接按「最大充电电流」跑</small></span>' +
      '<label class="switch"><input type="checkbox" id="parForceMax"' + (fmOn ? ' checked' : '') + '><i></i></label></div>' +
      frow('pMaxFcc', '最大充电电流', '0 表示不改；太小会充得很慢', 'mA', num(o.maxFcc, 0)) +
      frow('pRamp', '电流爬升步长', '每次调整的幅度，越小越稳', 'mA', num(o.rampStep, 0)) +
      frow('pSched', '熄屏后延迟', '熄屏多久开始接管', '秒', num(o.schedOffDelay, 60)) +
      '</div></div>' +
      '<div class="sec" style="margin-top:12px"><div class="sec-title">实验：强制功率 / 温度冲刺</div>' +
      '<div class="note" id="nodeInfo">正在检测本机可写节点…</div>' +
      '<div class="note ok" style="margin-top:8px">平时建议关闭；只有想一直满电流充时才打开。</div>' +
      '<div class="form" style="margin-top:6px">' +
      '<div class="frow"><div class="flabel"><b>强制功率（实验）</b><small>按瓦数直接设电流；0=关闭。温度保护仍然有效。</small></div>' +
      '<div class="finput"><input id="parForceW" type="number" inputmode="numeric" min="0" max="300" step="5" value="' + forceW + '"><span>W</span></div></div>' +
      '</div>' +
      '<button id="parForceWSave" class="btn btn-primary btn-sm" style="margin-top:8px">保存功率</button>' +
      '<div id="parForceHint" class="note warn" style="margin-top:8px" hidden></div>' +
      '<div class="form" style="margin-top:12px">' +
      '<div class="frow"><div class="flabel"><b>温度余量冲刺（实验）</b><small>电量低于截止值、温度还凉时临时提高功率；0=关闭。</small></div>' +
      '<div class="finput"><input id="parBoostW" type="number" inputmode="numeric" min="0" max="300" step="5" value="' + boostW + '"><span>W</span></div></div>' +
      '<div class="frow"><div class="flabel"><b>冲刺截止电量</b><small>电量超过这个值就不再冲刺。</small></div>' +
      '<div class="finput"><input id="parBoostSoc" type="number" inputmode="numeric" min="1" max="100" step="5" value="' + boostSoc + '"><span>%</span></div></div>' +
      '</div>' +
      '<div class="swline" style="margin-top:4px">' +
      '<span class="swtxt"><b>同步额外快充节点</b><small>主电流节点被限制时再开；只写本机存在的额外节点。</small></span>' +
      '<label class="switch"><input type="checkbox" id="parBoostNodes"' + (boostNodes ? ' checked' : '') + '><i></i></label></div>' +
      '<button id="parBoostSave" class="btn btn-primary btn-sm" style="margin-top:8px">保存冲刺</button>' +
      '<div id="parBoostHint" class="note warn" style="margin-top:8px" hidden></div>' +
      '</div>' +
      '<div class="sec" style="margin-top:12px"><div class="sec-title">其它电流工具</div>' +
      '<button class="row" data-cp="pwr"><span class="row-main"><span class="row-title">电流上限 / 机型建议</span><span class="row-sub">按机型给建议值，直接写充电电流节点</span></span><span class="row-right">›</span></button>' +
      '<button class="row" data-cp="fccc"><span class="row-main"><span class="row-title">电流策略 FCCC</span><span class="row-sub">按温度分档自动降电流</span></span><span class="row-right">›</span></button>' +
      '</div>' +
      '<div class="note">' + (willSwitch
        ? '先在这里调参数，点底部按钮保存成功后才切换到「自己调」档；不保存就不会切档。'
        : '这些参数只在「自己调」档生效；保存后档位不变。不确定就点「恢复当前值」。') + '</div>';
    var foot = '<button id="btnResetP" class="btn btn-ghost">恢复当前值</button>' +
      '<button id="btnSaveP" class="btn btn-primary">' + (willSwitch ? '保存并切到「自己调」' : '保存功率') + '</button>';
    openSheet('customPwr', willSwitch ? '自己调 · 参数' : '功率参数', willSwitch ? '先调参数，保存后切档' : '只在「自己调」档生效', body, foot, function (el) {
      var r = el.querySelector('#btnResetP');
      if (r) { r.onclick = function () { closeTop(); openCustomPwrPanel(pendingSwitch); }; }
      var s = el.querySelector('#btnSaveP');
      if (s) { s.onclick = function () { saveCustomPwrParams(el, s, willSwitch); }; }
      bindCustomPwrExtras(el);
      el.querySelectorAll('[data-cp]').forEach(function (row) {
        row.addEventListener('click', function () {
          var t = row.getAttribute('data-cp');
          if (t === 'pwr') { openPwrPanel(); }
          else if (t === 'fccc') { openFcccPanel(); }
        });
      });
    });
  }

  /* 实验控件的事件绑定：元素在二级面板里动态生成，打开面板时再挂。 */
  function bindCustomPwrExtras(el) {
    var fm = el.querySelector('#parForceMax');
    if (fm) { fm.onchange = function () { setForceMax(fm.checked); }; }
    var fwbtn = el.querySelector('#parForceWSave');
    if (fwbtn) { fwbtn.onclick = setForceW; }
    var bbtn = el.querySelector('#parBoostSave');
    if (bbtn) { bbtn.onclick = setBoost; }
    ['parForceW', 'parBoostW', 'parBoostSoc'].forEach(function (id) {
      var ex = el.querySelector('#' + id);
      if (!ex) { return; }
      ex.addEventListener('input', function () { holdParamEdit(3000); });
      ex.addEventListener('change', function () { holdParamEdit(3000); });
    });
    ['parForceMax', 'parBoostNodes'].forEach(function (id) {
      var ex = el.querySelector('#' + id);
      if (!ex) { return; }
      ex.addEventListener('change', function () { holdParamEdit(3000); });
    });
  }

  /* 兼容旧入口名：高级参数 / params 现在都进温度面板 */
  function openParams() { openTempPanel(); }

  var forceMaxBusy = false;
  function setForceMax(on) {
    if (forceMaxBusy) { return; }
    holdParamEdit(6000);
    forceMaxBusy = true;
    var cb = $('parForceMax');
    if (cb) { cb.disabled = true; }
    if (on) {
      var fw0 = $('parForceW');
      if (fw0) { fw0.value = '0'; fw0.disabled = true; }
      var fs0 = $('parForceWSave');
      if (fs0) { fs0.disabled = true; }
    }
    var payload = { act: 'setall', CUS_FORCE_MAX: on ? 1 : 0 };
    if (on) { payload.CUS_FORCE_W = 0; }
    call(payload).then(function (o) {
      if (!o || o.ok !== 1) { throw new Error((o && o.msg) || '保存失败'); }
      toast(on ? '已打开强制最大电流（自己调档生效）' : '已关闭强制最大电流');
      return refresh(true, true);
    })['catch'](function (e) {
      toast('保存失败：' + (e.message || e), true);
    }).then(function () {
      forceMaxBusy = false;
      if (cb) { cb.disabled = num((last || {}).forceNodeOk, 1) !== 1; }
    });
  }

  var forceWBusy = false;
  function setForceW() {
    if (forceWBusy) { return; }
    var el = $('parForceW');
    var w = el ? num(el.value, 0) : 0;
    if (w < 0 || w > 300) { toast('强制功率请填 0–300W', true); return; }
    holdParamEdit(6000);
    forceWBusy = true;
    var btn = $('parForceWSave');
    if (btn) { btn.disabled = true; }
    var payload = { act: 'setall', CUS_FORCE_W: w };
    if (w > 0) { payload.CUS_FORCE_MAX = 0; }
    call(payload).then(function (o) {
      if (!o || o.ok !== 1) { throw new Error((o && o.msg) || '保存失败'); }
      toast(w > 0 ? ('强制功率已设为 ' + w + 'W（仅自己调档生效）') : '强制功率已关闭');
      return refresh(true, true);
    })['catch'](function (e) {
      toast('保存失败：' + (e.message || e), true);
    }).then(function () {
      forceWBusy = false;
      if (btn) { btn.disabled = num((last || {}).forceNodeOk, 1) !== 1; }
    });
  }

  var boostBusy = false;
  function setBoost() {
    if (boostBusy) { return; }
    var wel = $('parBoostW');
    var sel = $('parBoostSoc');
    var nel = $('parBoostNodes');
    var w = wel ? num(wel.value, 0) : 0;
    var soc = sel ? num(sel.value, 80) : 80;
    if (w < 0 || w > 300) { toast('冲刺功率请填 0–300W', true); return; }
    if (soc < 1 || soc > 100) { toast('冲刺截止电量请填 1–100%', true); return; }
    holdParamEdit(6000);
    boostBusy = true;
    var btn = $('parBoostSave');
    if (btn) { btn.disabled = true; }
    var nodes = (w > 0 && nel && nel.checked) ? 1 : 0;
    call({ act: 'setall', CUS_BOOST_W: w, CUS_BOOST_SOC: Math.round(soc), CUS_BOOST_NODES: nodes }).then(function (o) {
      if (!o || o.ok !== 1) { throw new Error((o && o.msg) || '保存失败'); }
      toast(w > 0 ? ('温度冲刺已设为 ' + w + 'W，低于 ' + Math.round(soc) + '% 且温度有余量时生效') : '温度冲刺已关闭');
      return refresh(true, true);
    })['catch'](function (e) {
      toast('保存失败：' + (e.message || e), true);
    }).then(function () {
      boostBusy = false;
      if (btn) { btn.disabled = num((last || {}).forceNodeOk, 1) !== 1; }
    });
  }

  function _readForm(el, keys, p) {
    for (var i = 0; i < keys.length; i++) {
      var input = el.querySelector('#' + keys[i][0]);
      if (!input) { continue; }
      var raw = input.value.trim();
      if (raw === '') { continue; }
      var v = Number(raw);
      if (!isFinite(v)) { toast('「' + keys[i][1] + '」不是有效数字', true); return false; }
      p[keys[i][1]] = Math.round(v * (keys[i][2] === 10 ? 10 : 1));
    }
    return true;
  }

  function saveTempParams(el, btn) {
    var p = { act: 'setall' };
    var keys = [
      ['pHardT', 'HARD_T', 10], ['pCusUp', 'CUS_T_UP', 10], ['pCusDown', 'CUS_T_DOWN', 10]
    ];
    if (!_readForm(el, keys, p)) { return; }
    if (p.HARD_T !== undefined && (p.HARD_T < 300 || p.HARD_T > 450)) { toast('硬停温度请填 30–45℃', true); return; }
    if (p.CUS_T_UP !== undefined && (p.CUS_T_UP < 300 || p.CUS_T_UP > 450)) { toast('停充温度请填 30–45℃', true); return; }
    if (p.CUS_T_DOWN !== undefined && p.CUS_T_UP !== undefined && p.CUS_T_DOWN >= p.CUS_T_UP) { toast('起充温度要低于停充温度', true); return; }
    holdParamEdit(6000);
    btn.disabled = true;
    call(p).then(function (o) {
      btn.disabled = false;
      if (!o || o.ok !== 1) { throw new Error((o && o.msg) || '保存失败'); }
      toast('温度参数已保存（在「自己调」档生效，档位没变）');
      guardFull();
      return refresh(true, true);
    }).catch(function (e) {
      btn.disabled = false;
      toast('保存失败：' + (e.message || e), true);
    });
  }

  function saveCustomPwrParams(el, btn, willSwitch) {
    var p = { act: 'setall' };
    var keys = [
      ['pCusPwr', 'CUS_PWR_W', 1], ['pMaxFcc', 'MAX_FCC', 1], ['pRamp', 'RAMP_STEP_MA', 1],
      ['pSched', 'SCHED_OFF_DELAY', 1]
    ];
    if (!_readForm(el, keys, p)) { return; }
    if (p.CUS_PWR_W !== undefined && (p.CUS_PWR_W < 0 || p.CUS_PWR_W > 300)) { toast('功率上限请填 0–300W', true); return; }
    if (p.MAX_FCC !== undefined && (p.MAX_FCC < 0 || p.MAX_FCC > 56000)) { toast('最大电流请填 0–56000mA', true); return; }
    if (p.RAMP_STEP_MA !== undefined && (p.RAMP_STEP_MA < 0 || p.RAMP_STEP_MA > 3000)) { toast('爬升步长请填 0–3000mA', true); return; }
    if (p.SCHED_OFF_DELAY !== undefined && (p.SCHED_OFF_DELAY < 0 || p.SCHED_OFF_DELAY > 3600)) { toast('延迟请填 0–3600 秒', true); return; }
    holdParamEdit(6000);
    var curMode = num((last || {}).mode, 0);
    btn.disabled = true;
    call(p).then(function (o) {
      btn.disabled = false;
      if (!o || o.ok !== 1) { throw new Error((o && o.msg) || '保存失败'); }
      if (!willSwitch) {
        toast(curMode === 3 ? '功率参数已保存' : '功率参数已保存（在「自己调」档生效，档位没变）');
        guardFull();
        return refresh(true, true);
      }
      /* 先保存参数，参数写成功后再真正切到「自己调」档 */
      return call({ act: 'mode', v: 3 }).then(function (r) {
        if (!r || r.ok !== 1) { throw new Error('参数已保存，但切档失败：' + ((r && r.msg) || '未知原因')); }
        if (r.data && r.data.ok === 1) { last = r.data; }
        guardFull();
        toast('参数已保存，已切到「自己调」');
        closeAll();
        return refresh(true, true);
      });
    }).catch(function (e) {
      btn.disabled = false;
      toast('保存失败：' + (e.message || e), true);
    });
  }

  /* ---------------- 温度伪装 ---------------- */
  function tpSectionHTML() {
    return '<div class="sec"><div class="sec-title">电池温度 · 5 秒刷新</div>' +
      '<div class="tp-top" id="tpTop">' + tpTopHTML() + '</div>' +
      '<div class="note" style="margin-top:9px">这里就是系统此刻读到的温度；开了伪装后，显示的是模块让系统看到的温度。</div>' +
      '<div id="tpNs" class="note" style="margin-top:9px">正在检测生效范围…</div></div>' +
      '<div class="sec" style="margin-top:12px"><div class="sec-title">温度伪装开关</div><div id="tpList">' + tpRowsHTML() + '</div>' +
      '<div class="note">开关打开后，模块会让系统读到你设定的温度；真实温度仍用于保护，不会把手机烧了。点某一行可以单独调目标值和看接管方式。</div></div>';
  }

  function bindTpPanel(el) {
    el.querySelectorAll('[data-tpsw]').forEach(function (cb) {
      cb.addEventListener('click', function (e) { e.stopPropagation(); });
      cb.addEventListener('change', function () {
        var k = cb.getAttribute('data-tpsw');
        var z = zoneOf(k);
        /* v2.3：开启时直接用「配置里的目标温度」生效，不再依赖用户先拖滑块。 */
        var t = z ? num(z.t, 38) : 38;
        if (!z || !num(z.t, 0)) { t = 38; }
        setTp(k, cb.checked ? 1 : 0, t);
      });
    });
    el.querySelectorAll('.tp-card').forEach(function (card) {
      card.addEventListener('click', function (e) {
        if (e.target.closest('.switch')) { return; }
        openTpZone(card.getAttribute('data-z'));
      });
    });
    var all = el.querySelector('#btnTpAllOff');
    if (all) {
      all.onclick = function () {
        call({ act: 'tpalloff' }).then(function (o) {
          if (o && o.ok === 1) { toast('已全部关闭并还原真实温度'); guardFull(); loadTp(true); refresh(true, true).catch(function () {}); }
          else { toast((o && (o.err || o.msg)) || '关闭失败', true); }
        }).catch(function (e) { toast('关闭失败：' + (e.message || e), true); });
      };
    }
    /* v2.6：强制还原 —— 从原值保险副本再写一遍，用于温度卡住时抢救 */
    var safe = el.querySelector('#btnTpSafe');
    if (safe) {
      safe.onclick = function () {
        if (!window.confirm('强制还原会用备份把温度写回真实值。\n如果之前没有开过伪装，这个操作不会改变任何东西。\n继续？')) { return; }
        call({ act: 'tpsafe' }).then(function (o) {
          if (o && o.ok === 1) { toast(o.msg || '已强制还原'); guardFull(); loadTp(true); refresh(true, true).catch(function () {}); }
          else { toast((o && (o.err || o.msg)) || '强制还原失败', true); }
        }).catch(function (e) { toast('强制还原失败：' + (e.message || e), true); });
      };
    }
    loadTp(true);
  }

  function openTpPanel() {
    var body = tpSectionHTML();
    var foot = '<button id="btnTpAllOff" class="btn btn-danger">全部关闭并还原</button>' +
      '<button id="btnTpSafe" class="btn btn-ghost">强制还原</button>' +
      '<button id="btnTpDone" class="btn btn-primary">完成</button>';
    openSheet('tp', '温度伪装', '让系统只读到你想给的温度', body, foot, function (el) {
      bindTpPanel(el);
      var done = el.querySelector('#btnTpDone'); if (done) { done.onclick = closeAll; }
    });
  }

  function openTpZone(k) {
    var meta = TP_ZONE[k] || { name: k, desc: '' };
    var z = zoneOf(k) || { k: k, on: 0, t: 38, st: 'none', m: 'none', ok: 0, total: 0, cur: -1, before: -1 };
    var on = num(z.on, 0) === 1;
    var t = num(z.t, 38);
    var cur = (num(z.cur, -1) > 0) ? tempC(z.cur) : '—';
    var before = num(z.before, -1) >= 0 ? tempC(z.before) : '—';
    var si = stInfo(z);
    var body = '<div class="bigval"><b data-zcur="' + k + '">' + cur + '</b><i>℃</i>' +
      '<span>系统现在读到的温度</span><div class="from">开启前真实温度：<b data-zbefore="' + k + '">' + before + '</b>℃</div></div>' +
      '<div class="sec"><div class="sec-title">想让它读到多少度</div>' +
      '<div class="slider-row"><input type="range" min="30" max="45" step="1" value="' + t + '" data-zrange="' + k + '">' +
      '<span class="rangeval"><b data-zval="' + k + '">' + t + '</b><small>℃</small></span></div>' +
      '<div class="note">拖到目标值，松手就生效。设得太低会让系统以为很凉、可能放开充电；设得太高会提前限速。</div></div>' +
      '<div class="sec"><div class="sec-title">接管情况</div><div class="detail-grid">' +
      '<div class="detail-item"><span class="k">生效方式</span><span class="v" data-zmethod="' + k + '">' + mLabel(z.m) + '</span></div>' +
      '<div class="detail-item"><span class="k">已接管节点</span><span class="v" data-znodes="' + k + '">' + num(z.ok, 0) + ' / ' + num(z.total, 0) + '</span></div>' +
      '<div class="detail-item"><span class="k">目标温度</span><span class="v">' + t + '<small>℃</small></span></div>' +
      '<div class="detail-item"><span class="k">当前状态</span><span class="v" data-zstate="' + k + '" style="font-size:11.5px;line-height:1.4;white-space:normal">' + si.t + '</span></div>' +
      '</div></div>' +
      (z.m === 'ro' ? '<div class="note warn">这一路在当前内核上完全只读，模块没法接管。可以换内核，或只开其他能生效的路。</div>' : '') +
      (z.m === 'write' ? '<div class="note warn">内核不允许挂载替身，模块退回到「直接写可写节点」。只写进去的那部分会生效，只读节点还是真实值。</div>' : '') +
      (z.m === 'bind' ? '<div class="note ok">读取层伪装已接管：系统、游戏、温控 HAL 打开这些节点，读到的都是目标值。</div>' : '');
    var foot = '<button id="tzToggle" class="btn ' + (on ? 'btn-danger' : 'btn-primary') + '">' + (on ? '关闭这一路' : '开启这一路') + '</button>' +
      '<button id="tzNodes" class="btn btn-ghost">节点详情</button>';
    openSheet('tpZone', meta.name, meta.desc, body, foot, function (el) {
      var range = el.querySelector('[data-zrange="' + k + '"]');
      var val = el.querySelector('[data-zval="' + k + '"]');
      if (range) {
        range.addEventListener('input', function () {
          range.setAttribute('data-drag', '1');
          if (val) { val.textContent = range.value; }
          var mirror = el.querySelectorAll('[data-zval="' + k + '"]');
          for (var mi = 0; mi < mirror.length; mi++) {
            mirror[mi].setAttribute('data-drag', '1');
            mirror[mi].textContent = range.value;
          }
        });
        range.addEventListener('pointerup', function () { range.removeAttribute('data-drag'); });
        range.addEventListener('touchend', function () { range.removeAttribute('data-drag'); });
        range.addEventListener('change', function () {
          range.removeAttribute('data-drag');
          var zz = zoneOf(k);
          var isOn = zz && num(zz.on, 0) === 1;
          if (!isOn) {
            /* v2.3：未开启时就拖滑块，不应该偷偷把它打开（旧行为），
               但也不能什么都不做——直接按「开启并使用这个目标值」处理，并提示。 */
            setTp(k, 1, num(range.value, 38));
            toast('已开启这一路并设为 ' + range.value + '℃');
            return;
          }
          setTp(k, 1, num(range.value, 38));
        });
      }
      var tg = el.querySelector('#tzToggle');
      if (tg) {
        tg.onclick = function () {
          var zz = zoneOf(k);
          setTp(k, zz && num(zz.on, 0) === 1 ? 0 : 1, num(range ? range.value : 38, 38));
        };
      }
      var nd = el.querySelector('#tzNodes'); if (nd) { nd.onclick = function () { openTpNodes(k); }; }
      loadTp(true);
    });
  }

  function openTpNodes(k) {
    var meta = TP_ZONE[k] || { name: k, desc: '' };
    var z = zoneOf(k) || {};
    var body = '<div class="sec"><div class="sec-title">模块到底改了什么</div>' +
      '<div class="detail-grid">' +
      '<div class="detail-item"><span class="k">节点总数</span><span class="v" data-ztotal="' + k + '">' + num(z.total, 0) + '</span></div>' +
      '<div class="detail-item"><span class="k">成功接管</span><span class="v" data-zok="' + k + '" style="color:var(--ok)">' + num(z.ok, 0) + '</span></div>' +
      '<div class="detail-item"><span class="k">生效方式</span><span class="v">' + mLabel(z.m) + '</span></div>' +
      '<div class="detail-item"><span class="k">状态</span><span class="v" style="font-size:12px;line-height:1.45;white-space:normal">' + stInfo(z).t + '</span></div>' +
      '</div></div>' +
      '<div class="sec"><div class="sec-title">读取层伪装怎么工作</div>' +
      '<div class="note">模块在 <b>/data/adb/iqoo_gt.tpfs</b> 里造一个内容可控的同名文件，再用 <b>mount --bind</b> 盖到真实温度节点上。系统、游戏、温控 HAL、监控软件打开原路径时，读到的是替身值；真实温度仍由模块自己读，用来做保护。</div>' +
      '<div class="note" style="margin-top:8px">如果这里显示「直接写节点」，说明内核不允许 bind mount，只能改可写节点；只读节点会保持真实值，界面不会谎报全部生效。</div></div>' +
      '<div class="note warn">不建议把目标温度设得比真实温度低太多：系统会以为很凉，可能把充电功率放得很高。建议只低 5–10℃。</div>';
    var foot = '<button id="nodesRefresh" class="btn btn-ghost">重新检测</button>' +
      '<button id="nodesBack" class="btn btn-primary">知道了</button>';
    openSheet('tpNodes', meta.name + ' · 节点', '接管明细', body, foot, function (el) {
      var r = el.querySelector('#nodesRefresh');
      if (r) { r.onclick = function () { toast('正在重新检测…'); loadTp(true); }; }
      var b = el.querySelector('#nodesBack'); if (b) { b.onclick = closeTop; }
    });
  }

  /* ---------------- 功率曲线 ---------------- */
  function chartPanelHTML() {
    return '<div id="chartEmptySheet" class="note warn" hidden style="margin-bottom:10px">正在放电，这次不显示功率曲线；插上充电会自动开始记录。</div>' +
      '<div class="card" id="pwCardSheet" style="padding:12px 10px 8px">' +
      '<canvas id="pwChartSheet" style="width:100%;height:220px;display:block"></canvas>' +
      '<div style="display:flex;gap:14px;align-items:center;justify-content:center;margin:6px 0 2px;font-size:10.5px;color:var(--fg3)">' +
      '<span style="display:inline-flex;align-items:center;gap:5px"><i style="width:16px;height:3px;border-radius:2px;background:#7fd4e8;display:inline-block"></i>充电功率</span>' +
      '<span style="display:inline-flex;align-items:center;gap:5px"><i style="width:16px;height:3px;border-radius:2px;background:#ff9f58;display:inline-block"></i>电池温度</span>' +
      '<span style="display:inline-flex;align-items:center;gap:5px"><i style="width:16px;height:3px;border-radius:2px;background:#55d98a;display:inline-block"></i>剩余电量</span>' +
      '</div></div>' +
      '<div class="sec" style="margin-top:12px"><div class="sec-title">本次记录</div><div class="detail-grid" id="pwMetaSheet">' +
      '<div class="detail-item"><span class="k">当前充电功率</span><span class="v" data-pwm="pin">—</span></div>' +
      '<div class="detail-item"><span class="k">峰值</span><span class="v" data-pwm="max">—</span></div>' +
      '<div class="detail-item"><span class="k">平均</span><span class="v" data-pwm="avg">—</span></div>' +
      '<div class="detail-item"><span class="k">开始电量</span><span class="v" data-pwm="socStart">—</span></div>' +
      '<div class="detail-item"><span class="k">结束电量</span><span class="v" data-pwm="socEnd">—</span></div>' +
      '</div></div>' +
      '<div class="note">功率按充电口电压×电流统计；绿色电量线显示开始到结束的剩余电量，没有充电时曲线冻结，不会补空数据。</div>';
  }

  function openChartPanel() {
    openSheet('chart', '充电曲线', '不限时长 · 0.5 秒一采样', chartPanelHTML(), '<button id="chartClose" class="btn btn-primary">完成</button>', function (el) {
      var b = el.querySelector('#chartClose'); if (b) { b.onclick = closeAll; }
      setTimeout(function () { drawPwChart(); updateChartMeta(); }, 30);
    });
  }

  /* ---------------- 手动记录 / 曲线 ---------------- */
  function fmtLen(ms) {
    var s = Math.max(0, Math.floor(ms / 1000));
    var h = Math.floor(s / 3600);
    var m = Math.floor((s % 3600) / 60);
    var ss = s % 60;
    function p(n) { return n < 10 ? '0' + n : String(n); }
    return h > 0 ? (h + ':' + p(m) + ':' + p(ss)) : (p(m) + ':' + p(ss));
  }

  function chartData() {
    if (recActive || (recView && recHist.length)) { return recHist; }
    return pwHist;
  }

  function chartStats() {
    var d = chartData();
    /* ★ v4.5.0：记录模式下直接用增量统计，不再每 0.7 秒扫一遍整段记录。
       记录越长越卡的老问题就出在这里 —— 6 小时记录上万个点，每帧扫两遍。
       增量值缺失（刚重置/尾点被修正）时退回全量扫一次重建。 */
    if (d === recHist && d.length) {
      if (!recStat) {
        for (var b = 0; b < d.length; b++) { statAdd(d[b]); }
      }
      if (recStat) {
        var s0 = recStat;
        return {
          len: d.length,
          last: d[d.length - 1],
          max: s0.max,
          avg: s0.n ? s0.sum / s0.n : 0,
          tAvg: s0.tN ? s0.tSum / s0.tN : null,
          tMin: s0.tMin,
          tMax: s0.tMax,
          sStart: s0.sStart,
          sEnd: s0.sEnd,
          sDelta: (s0.sStart === null || s0.sEnd === null) ? null : s0.sEnd - s0.sStart
        };
      }
    }
    var max = 0, sum = 0, n = 0;
    var tSum = 0, tN = 0, tMin = null, tMax = null;
    var sStart = null, sEnd = null;
    for (var i = 0; i < d.length; i++) {
      var p = Number(d[i].pw);
      if (isFinite(p)) { if (p > max) { max = p; } sum += p; n++; }
      var t = d[i].temp;
      if (t !== null && t !== undefined && isFinite(t)) {
        tSum += t; tN++;
        if (tMin === null || t < tMin) { tMin = t; }
        if (tMax === null || t > tMax) { tMax = t; }
      }
      var s = d[i].soc;
      if (s !== null && s !== undefined && isFinite(s)) {
        s = Math.max(0, Math.min(100, s));
        if (sStart === null) { sStart = s; }
        sEnd = s;
      }
    }
    return {
      len: d.length,
      last: d.length ? d[d.length - 1] : null,
      max: max,
      avg: n ? sum / n : 0,
      tAvg: tN ? tSum / tN : null,
      tMin: tMin,
      tMax: tMax,
      sStart: sStart,
      sEnd: sEnd,
      sDelta: (sStart === null || sEnd === null) ? null : sEnd - sStart
    };
  }

  function updateRecUI() {
    var btn = $('pwRecBtn');
    if (btn) {
      var bl = recActive ? '结束记录' : '开始记录';
      var bc = 'btn btn-sm ' + (recActive ? 'btn-danger' : 'btn-ghost');
      if (btn.textContent !== bl) { btn.textContent = bl; }
      if (btn.className !== bc) { btn.className = bc; }
    }
    var live = $('pwLiveBtn');
    if (live) { live.hidden = !(recView && !recActive); }
    var st = $('pwChartState');
    if (st) {
      var stTxt = recActive ? '记录中 · 不限时长'
        : (recView ? '本次记录 · ' + fmtLen(recEnd - recStart) : '最近 2 分钟 · 0.5 秒一采样');
      if (st.textContent !== stTxt) { st.textContent = stTxt; }
    }
    var note = $('pwRecNote');
    if (note) {
      if (recActive) {
        note.textContent = '记录中 ' + fmtLen(Date.now() - recStart) + ' · 拔线/停充 5 秒后自动结束';
      } else if (recView && recHist.length) {
        var s = chartStats();
        var socTxt = (s.sStart !== null && s.sEnd !== null)
          ? ' · 电量 ' + Math.round(s.sStart) + '% → ' + Math.round(s.sEnd) + '%' +
            (s.sDelta !== null ? '（+' + Math.round(s.sDelta) + '%）' : '')
          : '';
        note.textContent = (recAutoStopped ? '充电结束，已自动停止 · ' : '已记录 ') +
          fmtLen(recEnd - recStart) + ' · 平均 ' + f1(s.avg) + 'W' +
          (s.tAvg !== null ? ' · 温度 ' + f1(s.tAvg) + '℃' : '') + socTxt;
      } else {
        note.textContent = '点「开始记录」，充电结束会自动停止；电量曲线不限时长。';
      }
    }
  }

  function startRec() {
    if (recActive) { return; }
    if (!chargingNow || !pwHist.length) {
      toast('插上充电器、有充电功率后再开始记录', true);
      return;
    }
    recHist = [];
    statReset();
    recStart = Date.now();
    recEnd = 0;
    recLastCharge = recStart;
    recAutoStopped = false;
    recActive = true;
    recView = true;
    var s = pwHist[pwHist.length - 1];
    var startSoc = (s.soc !== null && s.soc !== undefined && isFinite(s.soc))
      ? Math.max(0, Math.min(100, s.soc))
      : num(last && last.soc, null);
    recPush({ t: recStart, pw: s.pw, temp: s.temp, soc: startSoc });
    updateRecUI();
    drawPwChart();
    updateChartMeta();
    toast('开始记录，手动点「结束记录」停止');
  }

  function stopRec(auto) {
    if (!recActive) { return; }
    recActive = false;
    recAutoStopped = !!auto;
    recEnd = auto && recLastCharge ? recLastCharge : Date.now();
    if (recHist.length) {
      var endSample = recHist[recHist.length - 1];
      var endSoc = num(last && last.soc, endSample.soc);
      if (endSoc !== null && endSoc !== undefined && isFinite(endSoc)) {
        endSample.soc = Math.max(0, Math.min(100, endSoc));
        statReset();   /* 尾点电量被修正，增量统计作废，下次读时重建一次 */
      }
    }
    if (!recHist.length) { recView = false; }
    updateRecUI();
    drawPwChart();
    updateChartMeta();
    if (recHist.length) {
      toast(auto ? '充电结束，记录已自动停止：' + fmtLen(recEnd - recStart)
                 : '记录结束：' + fmtLen(recEnd - recStart));
    }
  }

  function backLive() {
    recActive = false;
    recView = false;
    recHist = [];
    statReset();
    recStart = 0;
    recEnd = 0;
    recLastCharge = 0;
    recAutoStopped = false;
    updateRecUI();
    drawPwChart();
    updateChartMeta();
  }

  function initChart() {
    var btn = $('pwRecBtn');
    if (btn) {
      btn.onclick = function () { if (recActive) { stopRec(); } else { startRec(); } };
    }
    var live = $('pwLiveBtn');
    if (live) { live.onclick = backLive; }
    var ts = $('btnTpSafeHome');
    if (ts) {
      ts.onclick = function () {
        if (!window.confirm('会把温度节点从备份还原回真实值。\n如果当前还开着伪装，请先关闭伪装。继续？')) { return; }
        ts.disabled = true;
        call({ act: 'tpsafe' }).then(function (o) {
          toast((o && (o.msg || o.err)) || '已尝试还原');
          return refresh(true, true);
        })['catch'](function (e) {
          toast('还原失败：' + (e.message || e), true);
        }).then(function () { ts.disabled = false; });
      };
    }
    updateRecUI();
  }

  /* ★ v4.5.0：曲线指标节点的引用缓存。
     旧版每 0.7 秒做 1 次全文档 querySelectorAll + 每个面板 5 次 querySelector，
     首页一个面板、二级面板再叠一个，等于每秒几十次 DOM 查询，白白吃 CPU。
     DOM 是稳定结构（面板新建时才变），缓存引用后每轮只做 innerHTML 比较。 */
  var chartMetaCache = null;

  function chartMetaNodes() {
    if (chartMetaCache && chartMetaCache.length) {
      var alive = true;
      for (var k = 0; k < chartMetaCache.length; k++) {
        if (!chartMetaCache[k].el.isConnected) { alive = false; break; }
      }
      if (alive) { return chartMetaCache; }
    }
    var metas = document.querySelectorAll('#pwMeta,#pwMetaSheet');
    var out = [];
    for (var mi = 0; mi < metas.length; mi++) {
      out.push({
        el: metas[mi],
        pin: metas[mi].querySelector('[data-pwm="pin"]'),
        max: metas[mi].querySelector('[data-pwm="max"]'),
        avg: metas[mi].querySelector('[data-pwm="avg"]'),
        socStart: metas[mi].querySelector('[data-pwm="socStart"]'),
        socEnd: metas[mi].querySelector('[data-pwm="socEnd"]')
      });
    }
    chartMetaCache = out;
    return out;
  }

  function updateChartMeta() {
    /* 记录结束后即使已经拔线，也保留曲线让用户回看完整一段 */
    var off = isDischarging() && !recActive && !recView;
    var card = $('pwCard');
    var empty = $('chartEmpty');
    if (card) { card.hidden = off; }
    if (empty) { empty.hidden = !off; }
    var s = chartStats();
    var srcTxt = (chgPowerSrc(last || {}) === 'bat') ? '<small style="color:var(--warn)">≈</small>' : '';
    var pinTxt = s.last ? f1(s.last.pw) + '<small>W</small>' + srcTxt : '—';
    var maxTxt = s.max > 0 ? f1(s.max) + '<small>W</small>' : '—';
    var avgTxt = s.avg > 0 ? f1(s.avg) + '<small>W</small>' : '—';
    var socStartTxt = s.sStart !== null ? Math.round(s.sStart) + '<small>%</small>' : '—';
    var socEndTxt = s.sEnd !== null ? Math.round(s.sEnd) + '<small>%</small>' : '—';
    var metas = chartMetaNodes();
    for (var mi = 0; mi < metas.length; mi++) {
      var m = metas[mi];
      if (m.pin && m.pin.innerHTML !== pinTxt) { m.pin.innerHTML = pinTxt; }
      if (m.max && m.max.innerHTML !== maxTxt) { m.max.innerHTML = maxTxt; }
      if (m.avg && m.avg.innerHTML !== avgTxt) { m.avg.innerHTML = avgTxt; }
      if (m.socStart && m.socStart.innerHTML !== socStartTxt) { m.socStart.innerHTML = socStartTxt; }
      if (m.socEnd && m.socEnd.innerHTML !== socEndTxt) { m.socEnd.innerHTML = socEndTxt; }
    }
    updateRecUI();
  }

  /* ★ v4.5.0：canvas 纵向渐变缓存。
     渐变只跟图表高度有关，尺寸不变就可以一直复用；
     旧版每帧都 createLinearGradient + 三次 addColorStop，
     等于每秒造几个新对象，白白增加 GC 次数。 */
  var gradCache = { key: '', soc: null, pw: null, now: null };

  function drawPwChart() {
    var c = $('pwChart');
    if (!c) { return; }
    var cx0 = c.getContext('2d');
    var w = c.clientWidth || 320;
    var h = c.clientHeight || 220;
    var dpr = Math.min(window.devicePixelRatio || 1, 2);
    if (c.width !== Math.round(w * dpr) || c.height !== Math.round(h * dpr)) {
      c.width = Math.round(w * dpr);
      c.height = Math.round(h * dpr);
      /* 画布尺寸变了，缓存渐变的坐标就错了，必须重建 */
      gradCache.soc = null;
      gradCache.pw = null;
      gradCache.now = null;
    }
    var ctx = cx0;
    if (!ctx) { return; }
    /* ★ v4.4.2：放电且没在记录时直接返回，不白跑一次 clearRect（会造成空画布闪动） */
    if (isDischarging() && !recActive && !recView) { return; }
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, w, h);

    var raw = chartData();
    var recMode = recActive || (recView && recHist.length > 0);
    var now = Date.now();
    var t0, t1;
    if (recMode) {
      if (recActive) {
        /* v4.0.0：手动记录不限时长；横轴按整段记录时间压缩，不再固定 10 分钟窗口。 */
        t0 = recStart || (raw.length ? raw[0].t : now);
        t1 = now;
      } else {
        t0 = recStart || (raw.length ? raw[0].t : now);
        t1 = recEnd || (raw.length ? raw[raw.length - 1].t : now);
      }
    } else {
      t0 = now - 120000;
      t1 = now;
    }
    if (t1 <= t0) { t1 = t0 + 1000; }

    var draw = raw;
    if (raw.length > 720) {
      /* ★ v4.5.0：按索引直接取点，循环次数固定 720 次。
         旧写法 `di += step` 看起来是抽稀，实际循环次数还是 raw.length，
         记满 12 小时就是每帧空转 1.4 万次。改成乘法取下标后，
         记录再长，每帧的取点成本也不变。首尾点必须保留，最新读数才在曲线上。 */
      var step = Math.ceil(raw.length / 720);
      draw = [];
      for (var k = 0; k * step < raw.length; k++) { draw.push(raw[k * step]); }
      if (draw[draw.length - 1] !== raw[raw.length - 1]) { draw.push(raw[raw.length - 1]); }
    }

    var hasTemp = false;
    var hasSoc = false;
    var tempMin = 999, tempMax = -999;
    /* ★ v4.5.0：温度轴范围只看抽稀后的点（≤722 个），不再扫整段记录。
       温度范围是拿来定刻度的，抽稀点完全够用，画面上看不出差别。 */
    for (var ti = 0; ti < draw.length; ti++) {
      var tv = draw[ti].temp;
      if (tv !== null && tv !== undefined && isFinite(tv)) {
        hasTemp = true;
        if (tv < tempMin) { tempMin = tv; }
        if (tv > tempMax) { tempMax = tv; }
      }
      var sv0 = draw[ti].soc;
      if (sv0 !== null && sv0 !== undefined && isFinite(sv0)) { hasSoc = true; }
    }
    if (hasTemp) {
      /* 温度轴跟随本次记录的实际温度区间展开，避免 20–60℃ 大刻度把小幅波动压平；
         不放大读数，只调整可视比例。 */
      var tMid = (tempMin + tempMax) / 2;
      tempMin -= 1.5;
      tempMax += 1.5;
      if (tempMax - tempMin < 6) {
        tempMin = tMid - 3;
        tempMax = tMid + 3;
      }
      tempMin = Math.floor(tempMin * 10) / 10;
      tempMax = Math.ceil(tempMax * 10) / 10;
    }

    /* 顶部只留一行刻度位：左侧 W、右侧 ℃（有温度时才占位） */
    var padL = 36, padR = hasTemp ? 36 : 12, padT = 20, padB = 18;
    var iw = Math.max(10, w - padL - padR);
    var ih = Math.max(10, h - padT - padB);

    /* ★ v4.5.0：功率轴上限用统计里的精确峰值（O(1)），不再为了找最大值扫一遍全部点。
       用抽稀点取最大值会漏掉尖峰，导致曲线被裁顶，所以这里用增量统计的 max。 */
    var maxV = 60;
    var peak = chartStats().max;
    if (isFinite(peak) && peak > maxV) { maxV = peak; }
    maxV = Math.ceil(maxV / 20) * 20;
    if (maxV < 40) { maxV = 40; }

    var FONT = '9.5px -apple-system,BlinkMacSystemFont,"PingFang SC",sans-serif';
    ctx.font = FONT;
    ctx.textBaseline = 'middle';

    /* 横向网格：细虚线，只保留 5 条，最后一条做基线 */
    for (var g = 0; g <= 4; g++) {
      var gy = padT + ih * g / 4;
      ctx.beginPath();
      ctx.setLineDash([3, 5]);
      ctx.lineWidth = 1;
      ctx.strokeStyle = g === 4 ? 'rgba(255,255,255,0.15)' : 'rgba(255,255,255,0.055)';
      if (g === 4) { ctx.setLineDash([]); }
      ctx.moveTo(padL, gy);
      ctx.lineTo(padL + iw, gy);
      ctx.stroke();
      ctx.setLineDash([]);

      ctx.fillStyle = 'rgba(147,166,207,0.85)';
      ctx.textAlign = 'right';
      ctx.fillText(String(Math.round(maxV * (1 - g / 4))), padL - 7, gy);
      if (hasTemp) {
        ctx.fillStyle = 'rgba(217,154,99,0.85)';
        ctx.textAlign = 'left';
        ctx.fillText(String(Math.round(tempMin + (tempMax - tempMin) * (1 - g / 4))), padL + iw + 7, gy);
      }
    }

    /* 轴单位：功率 W 在左上，温度 ℃ 在右上，避免纵轴数字看不出量纲 */
    ctx.fillStyle = 'rgba(147,166,207,0.65)';
    ctx.textAlign = 'right';
    ctx.fillText('W', padL - 7, padT - 8);
    if (hasTemp) {
      ctx.textAlign = 'left';
      ctx.fillStyle = 'rgba(217,154,99,0.75)';
      ctx.fillText('℃', padL + iw + 7, padT - 8);
    }

    if (!raw.length) {
      ctx.fillStyle = '#93a6cf';
      ctx.textAlign = 'center';
      ctx.font = '12px -apple-system,BlinkMacSystemFont,"PingFang SC",sans-serif';
      ctx.fillText(recMode ? '正在等待充电数据…' : '插上充电器，曲线就会长出来', padL + iw / 2, padT + ih / 2);
      return;
    }

    function xAt(i) {
      var t = draw[i].t;
      return padL + iw * (t - t0) / (t1 - t0);
    }
    function yAt(v) { return padT + ih * (1 - Math.max(0, Math.min(maxV, v)) / maxV); }
    function yTemp(v) {
      return padT + ih * (1 - Math.max(0, Math.min(1, (v - tempMin) / (tempMax - tempMin))));
    }
    function ySoc(v) {
      var s = Math.max(0, Math.min(100, Number(v) || 0));
      return padT + ih * (1 - s / 100);
    }

    /* 把某条曲线的连续段拆出来（中间缺值就断开），再用二次贝塞尔平滑，
       避免旧版折线在采样抖动时出现的锯齿感。 */
    function runsOf(key, yFn) {
      var out = [], cur = null;
      for (var ri = 0; ri < draw.length; ri++) {
        var rv = draw[ri][key];
        if (rv === null || rv === undefined || !isFinite(rv)) { cur = null; continue; }
        var rp = { x: xAt(ri), y: yFn(rv) };
        if (!cur) { cur = [rp]; out.push(cur); } else { cur.push(rp); }
      }
      return out;
    }
    function pathSmooth(pts) {
      ctx.beginPath();
      if (!pts.length) { return; }
      if (pts.length < 3) {
        ctx.moveTo(pts[0].x, pts[0].y);
        if (pts.length === 2) { ctx.lineTo(pts[1].x, pts[1].y); }
        return;
      }
      ctx.moveTo(pts[0].x, pts[0].y);
      for (var si = 1; si < pts.length - 1; si++) {
        var mx = (pts[si].x + pts[si + 1].x) / 2;
        var my = (pts[si].y + pts[si + 1].y) / 2;
        ctx.quadraticCurveTo(pts[si].x, pts[si].y, mx, my);
      }
      ctx.lineTo(pts[pts.length - 1].x, pts[pts.length - 1].y);
    }
    function areaSmooth(pts) {
      if (!pts.length) { return; }
      pathSmooth(pts);
      ctx.lineTo(pts[pts.length - 1].x, padT + ih);
      ctx.lineTo(pts[0].x, padT + ih);
      ctx.closePath();
    }

    /* ① 电量垫底：绿色渐变面积 + 平滑线，0–100% 全高映射 */
    if (hasSoc) {
      var socRuns = runsOf('soc', ySoc);
      for (var sr = 0; sr < socRuns.length; sr++) {
        var sRun = socRuns[sr];
        if (sRun.length < 2) { continue; }
        areaSmooth(sRun);
        if (!gradCache.soc) {
          var sg = ctx.createLinearGradient(0, padT, 0, padT + ih);
          sg.addColorStop(0, 'rgba(85,217,138,0.15)');
          sg.addColorStop(0.6, 'rgba(85,217,138,0.05)');
          sg.addColorStop(1, 'rgba(85,217,138,0.01)');
          gradCache.soc = sg;
        }
        ctx.fillStyle = gradCache.soc;
        ctx.fill();

        pathSmooth(sRun);
        ctx.lineWidth = 1.7;
        ctx.lineJoin = 'round';
        ctx.lineCap = 'round';
        ctx.strokeStyle = 'rgba(85,217,138,0.80)';
        ctx.stroke();
      }
      /* 只标起止点，点内收一点，避免贴边 */
      var sFirst = socRuns.length ? socRuns[0][0] : null;
      var sLastRun = socRuns.length ? socRuns[socRuns.length - 1] : null;
      var sLast = sLastRun ? sLastRun[sLastRun.length - 1] : null;
      [sFirst, sLast].forEach(function (pt) {
        if (!pt) { return; }
        ctx.beginPath();
        ctx.arc(pt.x, pt.y, 3, 0, Math.PI * 2);
        ctx.fillStyle = '#55d98a';
        ctx.fill();
        ctx.lineWidth = 1.4;
        ctx.strokeStyle = 'rgba(10,16,32,0.85)';
        ctx.stroke();
      });
    }

    /* ② 温度：橙色短线 + 很淡的面积，右轴刻度；轴区间随本次记录展开 */
    if (hasTemp) {
      var tempRuns = runsOf('temp', yTemp);
      for (var tr = 0; tr < tempRuns.length; tr++) {
        pathSmooth(tempRuns[tr]);
        ctx.save();
        ctx.shadowColor = 'rgba(255,159,88,0.28)';
        ctx.shadowBlur = 4;
        ctx.lineWidth = 1.6;
        ctx.lineJoin = 'round';
        ctx.lineCap = 'round';
        ctx.strokeStyle = 'rgba(255,159,88,0.85)';
        ctx.stroke();
        ctx.restore();
      }
    }

    /* ③ 功率放最上层：竖向渐变面积 + 亮青色主线 */
    var pwRuns = runsOf('pw', yAt);
    for (var pr = 0; pr < pwRuns.length; pr++) {
      var pRun = pwRuns[pr];
      if (pRun.length < 2) { continue; }
      areaSmooth(pRun);
      if (!gradCache.pw) {
        var pg = ctx.createLinearGradient(0, padT, 0, padT + ih);
        pg.addColorStop(0, 'rgba(127,212,232,0.30)');
        pg.addColorStop(0.55, 'rgba(127,212,232,0.09)');
        pg.addColorStop(1, 'rgba(127,212,232,0.01)');
        gradCache.pw = pg;
      }
      ctx.fillStyle = gradCache.pw;
      ctx.fill();

      ctx.save();
      pathSmooth(pRun);
      ctx.shadowColor = 'rgba(127,212,232,0.45)';
      ctx.shadowBlur = 6;
      ctx.lineWidth = 2.3;
      ctx.lineJoin = 'round';
      ctx.lineCap = 'round';
      ctx.strokeStyle = '#7fd4e8';
      ctx.stroke();
      ctx.restore();
    }

    /* ④ 当前点：静态高亮（旧版用正弦脉冲，疑成闪烁） */
    var lastIdx = draw.length - 1;
    var px = xAt(lastIdx);
    var py = yAt(draw[lastIdx].pw);
    ctx.beginPath();
    ctx.arc(px, py, 7, 0, Math.PI * 2);
    ctx.fillStyle = 'rgba(127,212,232,0.16)';
    ctx.fill();
    ctx.beginPath();
    ctx.arc(px, py, 3, 0, Math.PI * 2);
    ctx.fillStyle = '#eafcff';
    ctx.fill();
    ctx.lineWidth = 1.8;
    ctx.strokeStyle = '#7fd4e8';
    ctx.stroke();

    /* 实时模式：最右侧一条淡竖线，表示「现在」 */
    if (!recMode) {
      if (!gradCache.now) {
        var nl = ctx.createLinearGradient(padL + iw - 1, padT, padL + iw, padT + ih);
        nl.addColorStop(0, 'rgba(127,212,232,0.28)');
        nl.addColorStop(1, 'rgba(127,212,232,0.02)');
        gradCache.now = nl;
      }
      ctx.strokeStyle = gradCache.now;
      ctx.lineWidth = 1;
      ctx.beginPath();
      ctx.moveTo(padL + iw, padT);
      ctx.lineTo(padL + iw, padT + ih);
      ctx.stroke();
    }

    ctx.fillStyle = 'rgba(147,166,207,0.85)';
    ctx.font = FONT;
    ctx.textAlign = 'left';
    ctx.fillText(recActive ? '开始' : (recMode ? '开始' : '−2min'), padL, h - 7);
    ctx.textAlign = 'right';
    ctx.fillText(recActive ? '记录中' : (recMode ? '结束' : '现在'), padL + iw, h - 7);
  }

  /* =============================================================
   * v3.7：底部五页导航：首页 / 功率 / 参数 / 定时 / 设置
   * ============================================================= */
  function updateParamsSub() {
    var o = last || {};
    var cfg = o.fcccCfg !== undefined ? num(o.fcccCfg, 0) === 1 : num(o.fcccOn, 0) === 1;
    var on = num(o.fcccOn, 0) === 1;
    var paused = num(o.fcccPaused, 0) === 1;
    var sub = '按温度分档降流 ›';
    if (!cfg) { sub = '未开启 · 按温度分档降流 ›'; }
    else if (!on) { sub = '已开启但本档不执行 ›'; }
    else if (paused) { sub = '已开启 · 本档暂停 ›'; }
    else { sub = '已开启 · 实发 ' + num(o.fcccEff, 0) + 'mA ›'; }
    setText('parFcccSub', sub);

    var hold = Date.now() < paramHoldUntil;
    var fmOn = num(o.cusForceMax, 0) === 1;
    var forceW = num(o.cusForceW, 0);
    var boostW = num(o.cusBoostW, 0);
    var boostNodes = num(o.cusBoostNodes, 0) === 1;
    /* 老后端没有这两个字段时按“可用”处理，避免升级后突然把旧机锁死。 */
    var forceNodeOk = o.forceNodeOk === undefined ? true : num(o.forceNodeOk, 0) === 1;
    var extraNodes = num(o.extraNodeCount, 0);
    var lockForce = !forceNodeOk;

    if (!hold) {
      var fm = $('parForceMax');
      if (fm && document.activeElement !== fm && fm.checked !== fmOn) { fm.checked = fmOn; }
      var fw = $('parForceW');
      if (fw && document.activeElement !== fw) {
        var fws = String(forceW);
        if (fw.value !== fws) { fw.value = fws; }
      }
      var bw = $('parBoostW');
      if (bw && document.activeElement !== bw) {
        var bws = String(boostW);
        if (bw.value !== bws) { bw.value = bws; }
      }
      var bs = $('parBoostSoc');
      if (bs && document.activeElement !== bs) {
        var bsoc = num(o.cusBoostSoc, 80);
        if (bsoc < 1) { bsoc = 80; }
        var bss = String(bsoc);
        if (bs.value !== bss) { bs.value = bss; }
      }
      var bn = $('parBoostNodes');
      if (bn && document.activeElement !== bn && bn.checked !== boostNodes) { bn.checked = boostNodes; }
    }

    /* 这些开关有互斥或节点前置条件，不能只靠后端默默忽略：
       没有可写 force 节点时，强制电流/强制功率/冲刺全部锁死；
       强制最大电流开着时，强制功率输入和保存按钮禁用；
       冲刺功率为 0 或没有额外节点时，节点同步开关禁用。 */
    var fwInput = $('parForceW');
    var fwSave = $('parForceWSave');
    var fmaxCb = $('parForceMax');
    var boostInput = $('parBoostW');
    var boostSoc = $('parBoostSoc');
    var boostSave = $('parBoostSave');
    var nodesCb = $('parBoostNodes');
    var boostNow = boostInput ? num(boostInput.value, boostW) : boostW;
    if (fmaxCb) { fmaxCb.disabled = lockForce; }
    if (fwInput) { fwInput.disabled = fmOn || lockForce; }
    if (fwSave) { fwSave.disabled = fmOn || lockForce; }
    if (boostInput) { boostInput.disabled = lockForce; }
    if (boostSoc) { boostSoc.disabled = lockForce; }
    if (boostSave) { boostSave.disabled = lockForce; }
    if (nodesCb) { nodesCb.disabled = lockForce || boostNow <= 0 || extraNodes <= 0; }

    var ni = $('nodeInfo');
    if (ni) {
      var nmsg;
      if (!forceNodeOk) {
        nmsg = '本机没有可写的充电电流节点，下面的开关已锁定。';
      } else if (extraNodes > 0) {
        nmsg = '本机节点已识别：主电流可用，额外快充节点 ' + extraNodes + ' 个。';
      } else {
        nmsg = '本机节点已识别：主电流可用，没有找到额外快充节点。';
      }
      ni.hidden = false;
      if (ni.textContent !== nmsg) { ni.textContent = nmsg; }
    }

    var fh = $('parForceHint');
    if (fh) {
      var fmsg = '';
      if (lockForce) {
        fmsg = '本机没有可写的电流节点，强制最大电流和强制功率都用不了。';
      } else if (fmOn) {
        fmsg = '强制最大电流已开启：强制功率会被忽略，先关掉上面的开关，再保存功率。';
      } else if (forceW > 0) {
        fmsg = '强制功率会越过 MAX_FCC 封顶，但温度墙、硬停和充电上限仍然生效。';
      }
      fh.hidden = !fmsg;
      if (fmsg && fh.textContent !== fmsg) { fh.textContent = fmsg; }
    }
    var bh = $('parBoostHint');
    if (bh) {
      var bmsg = '';
      if (lockForce) {
        bmsg = '本机没有可写的电流节点，冲刺用不了。';
      } else if (boostNow <= 0) {
        bmsg = '冲刺功率是 0，冲刺和额外节点同步都不会执行。';
      } else if (extraNodes <= 0) {
        bmsg = '本机没有找到额外快充节点，节点同步开关已锁定。';
      } else if (boostNodes) {
        bmsg = '冲刺时只写本机存在的额外节点；写不进会自动跳过，退出时还原。';
      }
      bh.hidden = !bmsg;
      if (bmsg && bh.textContent !== bmsg) { bh.textContent = bmsg; }
    }

    setText('setTpSub', tpSummary() + ' ›');
    setText('setToolsSub', num(o.daemon, 0) === 1 ? '保护进程运行中 · 风扇 · 设备 ›' : '保护进程已停止 · 风扇 · 设备 ›');
  }

  /* ---------------- 赞赏弹窗：每次打开 WebUI 最多一次 ---------------- */
  var REWARD_LS = 'iqoo_reward_off';
  var rewardShown = false;

  function rewardLocalOff() {
    try { return localStorage.getItem(REWARD_LS) === '1'; } catch (e) { return false; }
  }

  function openRewardPanel() {
    openSheet('reward', '赞赏支持', '感谢每一份支持',
      '<div class="reward-big"><img src="reward.webp" alt="雪花的赞赏码"></div>' +
      '<div class="note" style="margin-top:10px">扫码请雪花喝杯咖啡。模块一直免费开源，你的支持会让它继续更新。</div>',
      '<button id="rewardDone" class="btn btn-primary">关闭</button>',
      function (el) {
        var b = el.querySelector('#rewardDone'); if (b) { b.onclick = closeAll; }
      });
  }

  function paintRewardGate() {
    openSheet('rewardGate', '赞赏支持', '模块一直免费开源',
      '<div class="reward-big"><img src="reward.webp" alt="雪花的赞赏码"></div>' +
      '<div class="note" style="margin-top:10px">扫码请雪花喝杯咖啡。这个模块从第一版到现在一直免费开源，没有广告，也没有收费版。</div>',
      '<button id="rewardNever" class="btn btn-ghost">永久关闭</button>' +
      '<button id="rewardOnce" class="btn btn-primary">关闭一次</button>',
      function (el) {
        var never = el.querySelector('#rewardNever');
        if (never) {
          never.onclick = function () {
            try { localStorage.setItem(REWARD_LS, '1'); } catch (e) {}
            call({ act: 'rewardoff' }).then(function (o) {
              if (o && o.ok === 1 && num(o.off, 0) === 1) {
                toast('已永久关闭，以后不再弹出');
              } else {
                toast('已在本浏览器关闭；标记写入失败，换浏览器可能再弹', true);
              }
            })['catch'](function () {
              toast('已在本浏览器关闭；标记写入失败，换浏览器可能再弹', true);
            });
            closeAll();
          };
        }
        var once = el.querySelector('#rewardOnce');
        if (once) { once.onclick = function () { closeAll(); }; }
      });
  }

  /* ★ v4.7.0：开屏提示——整个模块是干什么的。
     用户明确要求：不允许永久关闭，每次打开界面都要弹一次。
     所以这里不读也不写任何「已看过」标记，纯内存判断防重复（同一页面里只挂一个）。
     点掉之后再轮到赞赏码，两个弹窗不叠在一起。 */
  /* 开屏说明是否还挂着：更新面板要等它关掉再弹，两个窗叠一起很难看 */
  var noticeOpen = false;

  function showStartupNotice(after) {
    var old = document.getElementById('startupNotice');
    if (old) {
      old.parentNode && old.parentNode.removeChild(old);
    }
    noticeOpen = true;
    var closed = false;
    function close() {
      if (closed) { return; }
      closed = true;
      noticeOpen = false;
      var m = document.getElementById('startupNotice');
      if (m) {
        m.style.opacity = '0';
        setTimeout(function () { if (m.parentNode) { m.parentNode.removeChild(m); } }, 230);
      }
      if (typeof after === 'function') { setTimeout(after, 280); }
      /* 开屏期间查到的更新，等用户点掉说明再弹 */
      if (pendingUpd) {
        var p = pendingUpd; pendingUpd = null;
        setTimeout(function () { if (!topSheet()) { openUpdatePanel(p); } }, 320);
      }
    }
    var mask = document.createElement('div');
    mask.id = 'startupNotice';
    mask.style.cssText = 'position:fixed;top:0;right:0;bottom:0;left:0;z-index:9998;display:flex;'
      + 'align-items:center;justify-content:center;padding:18px;background:rgba(4,7,16,.66);'
      + 'opacity:0;transition:opacity .22s ease;overflow:auto;';
    function row(color, name, desc) {
      return '<div style="display:flex;gap:10px;padding:6px 0">'
        + '<span style="flex:0 0 auto;width:8px;height:8px;border-radius:50%;margin-top:6px;background:' + color + '"></span>'
        + '<div style="flex:1 1 auto">'
        + '<b style="display:block;font-size:13px;font-weight:600;color:var(--fg)">' + name + '</b>'
        + '<span style="display:block;margin-top:2px;font-size:12px;line-height:1.5;color:var(--fg2)">' + desc + '</span>'
        + '</div></div>';
    }
    mask.innerHTML =
      '<div id="startupNoticeCard" style="width:100%;max-width:390px;box-sizing:border-box;'
      + 'background:linear-gradient(180deg,rgba(28,38,70,.99),rgba(15,22,44,.99));'
      + 'border:1px solid var(--line2);border-radius:20px;padding:20px 20px 16px;'
      + 'box-shadow:0 24px 64px rgba(0,0,0,.62);transform:scale(.94);transition:transform .24s ease">'
      + '<div style="font-size:16.5px;font-weight:600;color:var(--fg);letter-spacing:.2px">Vivo iQOO 充电管理</div>'
      + '<div style="margin-top:5px;font-size:12px;line-height:1.55;color:var(--fg3)">'
      + '插着充电器时，让手机少受温度限制、充得更快一点，同时不伤电池</div>'
      + '<div style="margin-top:10px;max-height:44vh;overflow-y:auto">'
      + row('var(--accent)', '充电档位', '低温慢充、均衡、极速快充、自己调、交给手机五个档；默认「交给手机」，模块什么都不改')
      + row('var(--ok)', '温度保护', '读电池真实温度，到你设的线就停充，降下来自动接着充')
      + row('var(--accent2)', '充电上限', '可设 50~100%，充到就停；拔掉再插会重新判断')
      + row('var(--purple)', '温度伪装', '让系统以为电池更凉，它就更敢给功率（默认关，要自己开）')
      + row('var(--warn)', '电流策略 FCCC', '按温度分档自动降流，只有到硬停线才真正停充（实验，默认关）')
      + '</div>'
      + '<div style="margin-top:10px;font-size:11px;line-height:1.55;color:var(--fg3)">'
      + '完全免费，作者雪花。如果你花钱买了这个模块，说明你被骗了。'
      + '</div>'
      + '<button id="startupNoticeOk" class="btn btn-primary" style="width:100%;margin-top:14px">知道了</button>'
      + '</div>';
    document.body.appendChild(mask);
    var card = document.getElementById('startupNoticeCard');
    requestAnimationFrame(function () {
      mask.style.opacity = '1';
      if (card) { card.style.transform = 'scale(1)'; }
    });
    var ok = document.getElementById('startupNoticeOk');
    if (ok) { ok.onclick = close; }
    /* 点空白不关：必须看到「知道了」 */
    mask.onclick = function (e) { if (e.target === mask) { e.stopPropagation(); } };
  }

  function showRewardGate(tries) {
    if (rewardShown || rewardLocalOff()) { return; }
    if (sheetStack.length) {
      if ((tries || 0) >= 6) { return; }
      setTimeout(function () { showRewardGate((tries || 0) + 1); }, 1200);
      return;
    }
    rewardShown = true;
    call({ act: 'reward' }).then(function (o) {
      if (o && o.ok === 1 && num(o.off, 0) === 1) {
        try { localStorage.setItem(REWARD_LS, '1'); } catch (e) {}
        return;
      }
      paintRewardGate();
    })['catch'](function () { paintRewardGate(); });
  }

  /* =============================================================
   * v2.9.5 四页导航：首页 / 功率 / 定时 / 设置
   * ============================================================= */
  function showPage(name) {
    if (name !== 'home' && name !== 'power' && name !== 'params' && name !== 'timer' && name !== 'settings') { name = 'home'; }
    currentPage = name;
    document.querySelectorAll('.page').forEach(function (p) {
      cls(p, 'on', p.id === 'page-' + name);
    });
    document.querySelectorAll('#tabbar button').forEach(function (b) {
      cls(b, 'on', b.getAttribute('data-page') === name);
    });
    try { window.scrollTo(0, 0); } catch (e) {}
    syncTimers();
    if (name === 'home') {
      setTimeout(function () { drawPwChart(); updateChartMeta(); }, 30);
      loadTp(true); loadLog();
    } else if (name === 'power') {
      updatePowerPage();
      loadPowerMeta();
    } else if (name === 'params') {
      loadTp(true).catch(function () {});
      updateParamsSub();
    } else if (name === 'timer') {
      loadTimer();
    } else if (name === 'settings') {
      renderVer();
    }
  }

  /* ---------------- 充电上限（v3.6） ---------------- */
  var socLimitReady = false;

  function initSocLimit() {
    if (socLimitReady) { return; }
    socLimitReady = true;
    var rng = $('socLimitRange');
    var val = $('socLimitVal');
    if (!rng) { return; }
    rng.addEventListener('input', function () { if (val) { val.textContent = rng.value; } });
    rng.addEventListener('change', function () { setSocLimit(num(rng.value, 80)); });
    var on = $('socLimitOn');
    if (on) { on.onclick = function () { setSocLimit(num(rng.value, 80)); }; }
    var off = $('socLimitOff');
    if (off) { off.onclick = function () { setSocLimit(0); }; }
  }

  function setSocLimit(v) {
    call({ act: 'soclimit', v: v }).then(function (o) {
      if (!o || o.ok !== 1) { throw new Error((o && o.msg) || '设置失败'); }
      if (o.data && o.data.ok === 1) { last = o.data; renderHome(o.data); }
      toast(v > 0 ? ('充电到 ' + v + '% 自动停') : '已关闭充电上限');
    })['catch'](function (e) { toast('设置失败：' + (e.message || e), true); });
  }

  /* ---------------- 第 2 页：功率 ---------------- */
  var powerReady = false;
  var powerSug = 0;

  function initPowerPage() {
    if (powerReady) { return; }
    powerReady = true;
    var box = $('modeCards');
    if (box) {
      box.innerHTML = modeCardsHTML();
      box.addEventListener('click', function (e) {
        var card = e.target.closest ? e.target.closest('.modecard') : null;
        if (!card) { return; }
        var m = num(card.getAttribute('data-m'), 4);
        var isCur = last && num(last.mode, 4) === m;
        /* 自己调：点卡片先进功率面板，调完保存才切档 */
        if (m === 6) { openP200Panel(!isCur); return; }
        if (isCur) { toast('已经是「' + MODE_META[m].name + '」'); return; }
        applyModeQuick(m);
      });
    }
    var rng = $('pwrRange');
    var val = $('pwrVal');
    if (rng) {
      var pushPwr = debounce(function (v) {
        call({ act: 'pwrlimit', v: v }).then(function (o) {
          if (!o || o.ok !== 1) { throw new Error((o && o.msg) || '设置失败'); }
          guardFull();
          toast(v + 'mA · ' + (o.msg || '已设置'), num(o.warn, 0) === 1);
        })['catch'](function (e) { toast('设置失败：' + (e.message || e), true); });
      }, 500);
      rng.addEventListener('input', function () { if (val) { val.textContent = rng.value; } });
      rng.addEventListener('change', function () { pushPwr(num(rng.value, 5000)); });
    }
    var sug = $('pwrUseSug');
    if (sug) {
      sug.onclick = function () {
        if (!powerSug) { toast('还没有读到机型建议值', true); return; }
        if (rng) { rng.value = powerSug; }
        if (val) { val.textContent = powerSug; }
        call({ act: 'pwrlimit', v: powerSug }).then(function (o) {
          if (!o || o.ok !== 1) { throw new Error((o && o.msg) || '设置失败'); }
          guardFull();
          toast('已用机型建议值 ' + powerSug + 'mA' + (o.msg ? '（' + o.msg + '）' : ''), num(o.warn, 0) === 1);
        })['catch'](function (e) { toast('设置失败：' + (e.message || e), true); });
      };
    }
    var rst = $('pwrReset');
    if (rst) {
      rst.onclick = function () {
        call({ act: 'pwrrelease' }).then(function (o) {
          if (!o || o.ok !== 1) { throw new Error((o && o.msg) || '还原失败'); }
          guardFull(); toast('已还原充电电流');
          return refresh(true, true);
        })['catch'](function (e) { toast('还原失败：' + (e.message || e), true); });
      };
    }
    document.querySelectorAll('[data-open]').forEach(function (b) {
      b.addEventListener('click', function () {
        var t = b.getAttribute('data-open');
        if (t === 'params') { openParams(); }
        else if (t === 'fccc') { openFcccPanel(); }
      });
    });
  }

  function loadPowerMeta() {
    if (window.__powerMetaLoaded) { return; }
    window.__powerMetaLoaded = true;
    call({ act: 'modelgear' }).then(function (o) {
      if (!o || o.ok !== 1) { return; }
      powerSug = num(o.ma, 0);
      var box = $('pwrSug');
      if (box) {
        box.className = 'note';
        box.innerHTML = '机型：<b>' + escapeHtml(o.name || '未适配') + '</b> · 建议 ' + num(o.pw, 0) + 'W / ' + powerSug + 'mA';
      }
      var rng = $('pwrRange');
      if (rng && powerSug && !num($('pwrVal') ? $('pwrVal').textContent : 0, 0)) {
        rng.value = powerSug;
        if ($('pwrVal')) { $('pwrVal').textContent = powerSug; }
      }
    })['catch'](function () {
      var box = $('pwrSug');
      if (box) { box.className = 'note warn'; box.textContent = '机型建议值读取失败'; }
    });
    call({ act: 'pwrscan' }).then(function (o) {
      if (!o || o.ok !== 1) { return; }
      var box = $('pwrNodeBox');
      if (!box) { return; }
      if (o.node) {
        box.className = 'note';
        box.textContent = '使用的节点：' + o.node + '（单位 ' + (o.unit || '?') + '，当前 ' + (o.cur || 0) + 'mA）';
      } else {
        box.className = 'note warn';
        box.textContent = '没有找到可写的电流节点。这台手机的充电电流可能由驱动独占，改不了；档位和温度保护仍可用。';
      }
    })['catch'](function () {
      var box = $('pwrNodeBox');
      if (box) { box.className = 'note warn'; box.textContent = '节点探测失败（可能没有 root 权限）'; }
    });
  }

  function updatePowerPage() {
    var o = last || {};
    var box = $('modeCards');
    if (box && !box.children.length) { box.innerHTML = modeCardsHTML(); }
    if (box && last) { updateModeSheet(box); }
    var m = num(o.mode, 4);
    setText('pwrModeNow', (MODE_META[m] || MODE_META[4]).name);
    var fcc = num(o.maxFcc, 0);
    var rng = $('pwrRange');
    var val = $('pwrVal');
    if (rng && document.activeElement !== rng && fcc > 0 && String(rng.value) !== String(fcc)) {
      rng.value = fcc;
    }
    if (val && rng && document.activeElement !== rng) { val.textContent = rng.value; }
    setText('pwrNow', fcc > 0 ? (fcc + ' mA') : '未单独限制');
  }

  function applyModeQuick(m) {
    toast('正在切到「' + (MODE_META[m] || MODE_META[4]).name + '」…');
    guardFull();
    call({ act: 'mode', v: m }).then(function (o) {
      if (!o || o.ok !== 1) { throw new Error((o && o.msg) || '切换失败'); }
      if (o.data && o.data.ok === 1) { last = o.data; renderHome(o.data); }
      updatePowerPage();
      toast('已切到「' + (MODE_META[m] || MODE_META[4]).name + '」' + (o.msg ? ' · ' + o.msg : ''));
      return refresh(true, true);
    })['catch'](function (e) { toast(e.message || String(e), true); });
  }

  /* ---------------- 第 3 页：充电定时 ---------------- */
  function initTimerPage() {
    var presets = $('timerPresets');
    var minInp = $('timerMin');
    if (presets && minInp) {
      presets.addEventListener('click', function (e) {
        var b = e.target.closest ? e.target.closest('button[data-min]') : null;
        if (!b) { return; }
        minInp.value = b.getAttribute('data-min');
        presets.querySelectorAll('button').forEach(function (x) { cls(x, 'on', x === b); });
      });
      minInp.addEventListener('input', function () {
        presets.querySelectorAll('button').forEach(function (x) {
          cls(x, 'on', String(x.getAttribute('data-min')) === String(minInp.value));
        });
      });
    }
    var st = $('timerStart');
    if (st) { st.onclick = startTimer; }
    var cc = $('timerCancel');
    if (cc) { cc.onclick = cancelTimer; }
    timerTick = setInterval(tickTimerCountdown, 1000);
    loadTimer();
  }

  function fmtDur(sec) {
    sec = Math.max(0, Math.floor(sec));
    var h = Math.floor(sec / 3600), m = Math.floor((sec % 3600) / 60), s = sec % 60;
    function p2(n) { return (n < 10 ? '0' : '') + n; }
    return p2(h) + ':' + p2(m) + ':' + p2(s);
  }

  function loadTimer() {
    return call({ act: 'timer' }).then(function (o) {
      if (!o || o.ok !== 1) { return; }
      timerOn = num(o.on, 0);
      timerEnd = num(o.end, 0);
      timerDone = num(o.done, 0);
      timerFail = num(o.fail, 0);
      timerMode = num(o.mode, 0);
      paintTimer();
    })['catch'](function () { /* 定时状态读不到不打扰 */ });
  }

  function paintTimer() {
    var state = $('timerState');
    var count = $('timerCount');
    var hint = $('timerHint');
    var cancel = $('timerCancel');
    var start = $('timerStart');
    if (timerFail) {
      if (state) { state.className = 'pill pill-warn'; state.textContent = '到点但停止失败'; }
      if (count) { count.textContent = '00:00:00'; }
      if (hint) { hint.textContent = '这台机器没有可用的停充通道，请手动拔线或切原厂档'; }
      if (cancel) { cancel.hidden = false; cancel.textContent = '清除提示'; }
      if (start) { start.textContent = '重新定时'; }
      return;
    }
    if (timerDone) {
      if (state) { state.className = 'pill pill-warn'; state.textContent = '已到点 · 已停止充电'; }
      if (count) { count.textContent = '00:00:00'; }
      if (hint) { hint.textContent = '充电已停止，手机由充电器供电；恢复后按当前档位继续'; }
      if (cancel) { cancel.hidden = false; cancel.textContent = '恢复充电'; }
      if (start) { start.textContent = '重新定时'; }
    } else if (timerOn && timerEnd > 0) {
      if (state) { state.className = 'pill pill-ok'; state.textContent = '定时中'; }
      if (hint) { hint.textContent = '到点后自动停止充电'; }
      if (cancel) { cancel.hidden = false; cancel.textContent = '取消并恢复充电'; }
      if (start) { start.textContent = '重新定时'; }
      tickTimerCountdown();
    } else {
      if (state) { state.className = 'pill pill-wait'; state.textContent = '未设置'; }
      if (count) { count.textContent = '--:--:--'; }
      if (hint) { hint.textContent = '设置一个时长，到点模块会停止充电'; }
      if (cancel) { cancel.hidden = true; }
      if (start) { start.textContent = '开始定时'; }
    }
  }

  function tickTimerCountdown() {
    if (!timerOn || timerDone) { return; }
    var remain = timerEnd - Math.floor(Date.now() / 1000);
    var count = $('timerCount');
    if (count) { count.textContent = fmtDur(remain); }
    if (remain <= 0) {
      timerOn = 0;
      setTimeout(loadTimer, 1200);
      refresh(true, true);
    }
  }

  function startTimer() {
    var inp = $('timerMin');
    var sel = $('timerMode');
    var minutes = num(inp ? inp.value : 60, 60);
    minutes = Math.floor(minutes);
    if (minutes < 1 || minutes > 1440) { toast('定时时长需在 1~1440 分钟', true); return; }
    var mode = num(sel ? sel.value : 0, 0);
    if (mode < 0 || mode > 4) { mode = 0; }
    var btn = $('timerStart');
    if (btn) { btn.disabled = true; }
    toast('正在设置 ' + minutes + ' 分钟定时…');
    call({ act: 'timerstart', minutes: minutes, mode: mode }).then(function (o) {
      if (!o || o.ok !== 1) { throw new Error((o && o.msg) || '设置失败'); }
      timerEnd = num(o.end, 0);
      timerOn = 1; timerDone = 0;
      paintTimer();
      toast((o.msg || '定时已开始') + ' · ' + minutes + ' 分钟');
      return loadTimer();
    })['catch'](function (e) { toast('设置失败：' + (e.message || e), true); })
      .then(function () { if (btn) { btn.disabled = false; } });
  }

  function cancelTimer() {
    var btn = $('timerCancel');
    if (btn) { btn.disabled = true; }
    toast('正在取消定时…');
    call({ act: 'timercancel' }).then(function (o) {
      if (!o || o.ok !== 1) { throw new Error((o && o.msg) || '取消失败'); }
      timerOn = 0; timerDone = 0; timerFail = 0; timerEnd = 0;
      paintTimer();
      toast(o.msg || '已取消定时，恢复充电');
      return refresh(true, true);
    })['catch'](function (e) { toast('取消失败：' + (e.message || e), true); })
      .then(function () { if (btn) { btn.disabled = false; } loadTimer(); });
  }

  /* ---------------- AI 助手（只读分析 · 采纳需确认） ---------------- */
  function aiTextRow(id, label, hint, type, val, placeholder) {
    return '<div class="frow"><div class="flabel"><b>' + label + '</b><small>' + hint + '</small></div>' +
      '<div class="finput"><input id="' + id + '" type="' + type + '" value="' + escapeHtml(val || '') + '" placeholder="' + escapeHtml(placeholder || '') + '"></div></div>';
  }

  function openAiPanel() {
    var conf = null, snap = null, suggest = null;

    var body =
      '<div class="sec"><div class="sec-title">AI 接口配置</div>' +
      '<div class="note">填兼容 OpenAI /chat/completions 的接口地址、Key 与模型。Key 只存在本机（/data/adb，权限 600）；分析时本机充电读数和节点路径会发到你填的这个第三方接口，请确认信任该服务。</div>' +
      '<div class="form">' +
        aiTextRow('aiUrl', '接口地址', '如 https://api.openai.com/v1', 'text', '', 'https://…/v1') +
        aiTextRow('aiKey', 'API Key', '留空表示不修改已有 Key', 'password', '', '已设置则显示掩码') +
        aiTextRow('aiModel', '模型名', '如 gpt-4o-mini', 'text', '', 'gpt-4o-mini') +
        aiTextRow('aiTimeout', '超时（秒）', '5~300，AI 回复慢就调大', 'number', '120', '120') +
      '</div>' +
      '<div class="note warn" style="margin-top:10px">AI 全程只读本机数据，不直接写任何节点；下面的建议都要你手动点「采纳」，由本地脚本校验后落盘。AI 不能替你切档位，也不改硬停温度。</div></div>' +
      '<div class="sec" style="margin-top:12px"><div class="sec-title">分析与建议</div>' +
        '<div id="aiSnapBox" class="note">尚未采集本机快照。</div>' +
        '<div id="aiNoteBox"></div>' +
        '<div id="aiSugBox"></div>' +
      '</div>';

    var foot =
      '<button id="aiClearNodes" class="btn btn-ghost">清除 AI 通道</button>' +
      '<button id="aiSaveConf" class="btn btn-ghost">保存配置</button>' +
      '<button id="aiAnalyze" class="btn btn-primary">让 AI 分析</button>';

    openSheet('ai', 'AI 助手', '只读分析 · 采纳需确认', body, foot, function (el) {
      var q$ = function (id) { return el.querySelector('#' + id); };

      call({ act: 'aiconf', sub: 'get' }).then(function (o) {
        if (!o || o.ok !== 1) { return; }
        conf = o;
        q$('aiUrl').value = o.url || '';
        q$('aiModel').value = o.model || '';
        q$('aiTimeout').value = o.timeout || 120;
        q$('aiKey').placeholder = o.hasKey ? ('已设置：' + o.keyMask) : '未设置';
      })['catch'](function () {});

      function snapSummary(s) {
        var d = s.device || {}, r = s.reading || {}, n = s.nodes || {};
        var cand = (n.candidates || []).length;
        var temp = (r.temp || 0) / 10;
        return '机型：' + (d.brand || '?') + ' ' + (d.model || '?') +
          ' · 电量 ' + (r.soc || 0) + '% · 温度 ' + temp.toFixed(1) + '℃ · 功率 ' + (r.pw || 0) +
          'W · 候选节点 ' + cand + ' 个';
      }

      function loadSnap() {
        return call({ act: 'aisnap' }).then(function (s) {
          if (!s || s.ok === 0) { q$('aiSnapBox').textContent = '快照采集失败（可能需要 root）'; return null; }
          snap = s;
          q$('aiSnapBox').textContent = snapSummary(s);
          return s;
        });
      }

      q$('aiSaveConf').onclick = function () {
        var url = q$('aiUrl').value.trim(), key = q$('aiKey').value,
            model = q$('aiModel').value.trim(), to = q$('aiTimeout').value.trim();
        if (!url) { toast('请填写接口地址', true); return; }
        var q = { act: 'aiconf', sub: 'set', API_URL: url, MODEL: model || 'gpt-4o-mini', AI_TIMEOUT: to || '120' };
        if (key) { q.API_KEY = key; }
        var btn = q$('aiSaveConf'); btn.disabled = true;
        call(q).then(function (o) {
          btn.disabled = false;
          if (o && o.ok === 1) {
            toast('AI 配置已保存');
            q$('aiKey').value = '';
            q$('aiKey').placeholder = '已设置：' + (o.keyMask || '••••');
          } else {
            toast((o && o.err) || '保存失败', true);
          }
        })['catch'](function (e) { btn.disabled = false; toast('保存失败：' + (e.message || e), true); });
      };

      function extractSuggest(content) {
        var txt = String(content || '').trim();
        var m = txt.match(/```(?:json)?\s*([\s\S]*?)```/);
        if (m) { txt = m[1].trim(); }
        if (txt.charAt(0) !== '{') {
          var a = txt.indexOf('{'), b = txt.lastIndexOf('}');
          if (a >= 0 && b > a) { txt = txt.slice(a, b + 1); }
        }
        try { return JSON.parse(txt); } catch (e) { return { note: String(content) }; }
      }

      function renderSuggest() {
        var box = q$('aiSugBox'), note = q$('aiNoteBox');
        box.innerHTML = ''; note.innerHTML = '';
        if (!suggest) { return; }
        if (suggest.note) { note.innerHTML = '<div class="note" style="margin-top:8px">' + escapeHtml(suggest.note) + '</div>'; }
        var params = suggest.params || {}, channels = suggest.channels || {};
        var pk = Object.keys(params), ck = Object.keys(channels);
        if (!pk.length && !ck.length) {
          box.innerHTML = '<div class="note" style="margin-top:8px">AI 没有给出可采纳的建议。</div>'; return;
        }
        var html = '<div class="sec" style="margin-top:10px"><div class="sec-title">建议明细</div>';
        if (pk.length) {
          html += '<div class="note" style="margin:6px 0"><b>参数建议</b></div><div class="form">';
          pk.forEach(function (k) {
            html += '<div class="frow"><div class="flabel"><b>' + escapeHtml(k) + '</b></div>' +
              '<div class="finput"><input readonly value="' + escapeHtml(params[k]) + '"></div></div>';
          });
          html += '</div>';
        }
        if (ck.length) {
          html += '<div class="note" style="margin:6px 0"><b>通道建议</b></div><div class="form">';
          ck.forEach(function (k) {
            html += '<div class="frow"><div class="flabel"><b>' + escapeHtml(k) + '</b>' +
              '<small>' + escapeHtml(channels[k]) + '</small></div></div>';
          });
          html += '</div>';
        }
        html += '<div style="display:flex;gap:8px;margin-top:10px">';
        if (pk.length) { html += '<button id="aiApplyParams" class="btn btn-primary">采纳参数建议</button>'; }
        if (ck.length) { html += '<button id="aiApplyChannels" class="btn btn-ghost">采纳通道建议</button>'; }
        html += '</div><div id="aiApplyMsg" class="note" style="margin-top:8px"></div></div>';
        box.innerHTML = html;

        var msg = q$('aiApplyMsg');
        function apply(kind, prefix) {
          var src = kind === 'channels' ? channels : params;
          var q = { act: 'aiapply', apply: kind };
          Object.keys(src).forEach(function (k) { q[prefix + k] = src[k]; });
          var btn = kind === 'channels' ? q$('aiApplyChannels') : q$('aiApplyParams');
          if (btn) { btn.disabled = true; }
          call(q).then(function (o) {
            if (btn) { btn.disabled = false; }
            if (!o || o.ok !== 1) { msg.innerHTML = '<span style="color:#ff9a9a">' + escapeHtml((o && o.err) || '采纳失败') + '</span>'; return; }
            var rej = (o.rejected || []).map(function (r) { return r.key + '：' + r.reason; });
            msg.innerHTML = '<span style="color:#9fe6b0">已采纳 ' + o.appliedCount + ' 项' +
              (rej.length ? '，拒绝 ' + rej.length + ' 项：' + escapeHtml(rej.join('；')) : '') + '</span>';
            refresh(true, true)['catch'](function () {});
          })['catch'](function (e) {
            if (btn) { btn.disabled = false; }
            msg.innerHTML = '<span style="color:#ff9a9a">采纳失败：' + escapeHtml(e.message || String(e)) + '</span>';
          });
        }
        var bp = q$('aiApplyParams'), bc = q$('aiApplyChannels');
        if (bp) { bp.onclick = function () { apply('params', 'p_'); }; }
        if (bc) { bc.onclick = function () { apply('channels', 'c_'); }; }
      }

      q$('aiAnalyze').onclick = function () {
        var to = parseInt(q$('aiTimeout').value, 10);
        if (isNaN(to) || to < 5) { to = 120; }
        if (to > 300) { to = 300; }
        var btn = q$('aiAnalyze'); btn.disabled = true;
        var snapP = snap ? Promise.resolve(snap) : loadSnap();
        snapP.then(function () { return callLong({ act: 'aianalyze' }, to * 1000); })
          .then(function (raw) {
            btn.disabled = false;
            var obj = (raw && typeof raw === 'object') ? raw : (function () { try { return JSON.parse(raw); } catch (e) { return null; } })();
            if (!obj) { toast('AI 响应解析失败', true); return; }
            if (obj.ok === 0) { toast(obj.err || 'AI 接口返回错误', true); return; }
            var content = obj.choices && obj.choices[0] && obj.choices[0].message && obj.choices[0].message.content;
            if (!content) { toast('AI 没有返回可用内容', true); return; }
            suggest = extractSuggest(content);
            renderSuggest();
          })['catch'](function (e) { btn.disabled = false; toast('分析失败：' + (e.message || e), true); });
      };

      q$('aiClearNodes').onclick = function () {
        if (!window.confirm('清除 AI 建议的通道配置，回到本机自动识别？')) { return; }
        call({ act: 'ainodesclear' }).then(function (o) {
          toast((o && o.msg) || '已清除');
          refresh(true, true)['catch'](function () {});
        })['catch'](function (e) { toast('清除失败：' + (e.message || e), true); });
      };
    });
  }

  /* ---------------- 第 4 页：设置 ---------------- */
  function initSettingsPage() {
    renderVer();
    var ab = $('setAboutSub'); if (ab) { ab.textContent = '雪花 ›'; }
    function on(id, fn) { var el = $(id); if (el) { el.onclick = fn; } }
    on('setUpdate', function () { openUpdatePanel(); });
    on('setTools', function () { openToolsPanel(); });
    on('setTp', function () { openTpPanel(); });
    on('setAbout', function () { openAbout(); });
    on('setAi', function () { openAiPanel(); });
    /* 清理旧版残留：只有 APK 壳注入的桥才有 cleanup，模块 WebUI 里整行隐藏 */
    var cu = $('setCleanup');
    if (cu) {
      var hasCleanup = false;
      try { hasCleanup = !!(window.ksu && typeof window.ksu.cleanup === 'function'); } catch (e) {}
      cu.hidden = !hasCleanup;
      if (hasCleanup) { cu.onclick = openCleanupPanel; }
    }
    var qr = $('quickRelease');
    if (qr) { qr.addEventListener('click', doRelease); }
    on('setReward', function () { openRewardPanel(); });
    var lc = $('logClearHome');
    if (lc) {
      lc.onclick = function () {
        call({ act: 'logclear' }).then(function (o) {
          if (o && o.ok === 1) { toast('日志已清空'); loadLog(); }
          else { toast((o && o.msg) || '清空失败', true); }
        })['catch'](function (e) { toast('清空失败：' + (e.message || e), true); });
      };
    }
  }

  /* ---------------- 高级工具 ---------------- */
  function toolRow(tool, ico, title, sub, right) {
    return '<button class="row" data-tool="' + tool + '"><span class="row-ico">' + ico + '</span>' +
      '<span class="row-main"><span class="row-title">' + title + '</span><span class="row-sub" data-tool-sub="' + tool + '">' + sub + '</span></span>' +
      '<span class="row-right">' + (right || '') + '<span style="font-size:16px;color:#b6c7dc">›</span></span></button>';
  }

  function openToolsPanel() {
    var o = last || {};
    var body = '<div class="sec"><div class="sec-title">保护与设备</div>' +
      toolRow('daemon', '护', '保护进程', num(o.daemon, 0) === 1 ? '运行中，温度保护正常' : '已停止，温度保护不生效', num(o.daemon, 0) === 1 ? '运行中' : '已停止') +
      toolRow('fan', '风', '风扇增强', num(o.fanOk, 0) === 1 ? '本机支持，可按需开启' : '本机没有检测到风扇节点', '') +
      toolRow('device', '机', '设备信息', '型号、平台、SoC、温控档', '') +
      '</div>';
    var foot = '<button id="toolsDone2" class="btn btn-ghost">完成</button>';
    openSheet('tools', '高级工具', '守护 · 风扇 · 设备', body, foot, function (el) {
      el.querySelectorAll('[data-tool]').forEach(function (row) {
        row.addEventListener('click', function () {
          var t = row.getAttribute('data-tool');
          if (t === 'daemon') { openDaemonPanel(); }
          else if (t === 'fan') { openFanPanel(); }
          else if (t === 'params') { openParams(); }
          else if (t === 'pwr') { openPwrPanel(); }
          else if (t === 'fccc') { openFcccPanel(); }
          else if (t === 'device') { openDevicePanel(); }
          else if (t === 'log') { openLogPanel(); }
          else if (t === 'update') { openUpdatePanel(); }
          else if (t === 'about') { openAbout(); }
        });
      });
      var rel = el.querySelector('#toolsRelease');
      if (rel) { rel.onclick = doRelease; }
      var d = el.querySelector('#toolsDone2'); if (d) { d.onclick = closeAll; }
    });
  }

  function updateToolsSheet(el) {
    if (!el || !last) { return; }
    var sub = el.querySelector('[data-tool-sub="daemon"]');
    if (sub) { sub.textContent = num(last.daemon, 0) === 1 ? '运行中，温度保护正常' : '已停止，温度保护不生效'; }
    var right = el.querySelector('[data-tool="daemon"] .row-right');
    if (right) { right.firstChild && (right.firstChild.textContent = num(last.daemon, 0) === 1 ? '运行中' : '已停止'); }
    /* ★ v2.8：FCCC 电流策略行的副标题直接跟「实发电流」走，一眼能看出策略在不在干活 */
    var usub = el.querySelector('[data-tool-sub="update"]');
    if (usub) {
      usub.textContent = (updInfo && num(updInfo.hasUpdate, 0) === 1)
        ? '发现 ' + txt(updInfo.latest, '') + '，点此查看'
        : (APP_VER ? '对接 GitHub 仓库 · 当前 ' + APP_VER : '对接 GitHub 仓库');
    }
    var fsub = el.querySelector('[data-tool-sub="fccc"]');
    if (fsub) {
      var feff = num(last.fcccEff, 0);
      var fcfg = last.fcccCfg !== undefined ? num(last.fcccCfg, 0) === 1 : num(last.fcccOn, 0) === 1;
      var fon = num(last.fcccOn, 0) === 1;
      if (!fcfg) {
        fsub.textContent = '未开启 · 按温度分档调充电电流，纯脚本实现';
      } else if (!fon) {
        fsub.textContent = '已开启但本档不执行（低温/原厂）';
      } else if (num(last.fcccErr, 0) === 1) {
        fsub.textContent = '已开启 · 电流写入失败，看日志';
      } else {
        fsub.textContent = feff > 0 ? '已开启 · 实发 ' + feff + 'mA（目标 ' + num(last.fcccTarget, 0) + 'mA）'
                                    : '已开启 · 等下一拍出数（停充时为 0）';
      }
    }
  }

  function openDaemonPanel() {
    var o = last || {};
    var on = num(o.daemon, 0) === 1;
    var body = '<div class="sec"><div class="bigval" style="padding-top:0"><b style="font-size:34px">' + (on ? '运行中' : '已停止') + '</b>' +
      '<span>保护进程负责读温度、限功率、到线停充</span></div>' +
      '<div class="detail-grid">' +
      '<div class="detail-item"><span class="k">当前状态</span><span class="v">' + (on ? '正常守护' : '没有保护') + '</span></div>' +
      '<div class="detail-item"><span class="k">硬停温度</span><span class="v">' + tempC(o.hardT) + '<small>℃</small></span></div>' +
      '<div class="detail-item"><span class="k">真实电池温度</span><span class="v">' + realTempC(o) + '<small>℃</small></span></div>' +
      '</div><div class="note" style="margin-top:10px">停了保护进程，温度伪装仍然可以单独开关，但到线停充、功率限制都不会执行。</div></div>';
    var foot = '<button id="dmStart" class="btn btn-primary"' + (on ? ' disabled' : '') + '>启动保护</button>' +
      '<button id="dmStop" class="btn btn-danger"' + (!on ? ' disabled' : '') + '>停止保护</button>';
    openSheet('daemon', '保护进程', on ? '正在守护' : '当前没有保护', body, foot, function (el) {
      var s = el.querySelector('#dmStart');
      if (s) { s.onclick = function () { daemonCtl('start'); }; }
      var p = el.querySelector('#dmStop');
      if (p) { p.onclick = function () { daemonCtl('stop'); }; }
    });
  }

  function daemonCtl(v) {
    call({ act: 'daemon', v: v }).then(function (o) {
      if (!o || o.ok !== 1) { throw new Error((o && o.msg) || '操作失败'); }
      toast(v === 'start' ? '保护进程已启动' : '保护进程已停止');
      closeTop();
      return refresh(true, true);
    }).catch(function (e) { toast(e.message || String(e), true); });
  }

  function openFanPanel() {
    var o = last || {};
    /* ★ v2.9.1：可用性看「有没有硬件」(fanCap)，不能看 fanOk——
       fanOk 要求风扇已经开着且进程在跑，没开时永远是 0，按钮被禁死，形成死循环。 */
    var cap = num(o.fanCap, 0) === 1;
    var on = num(o.fanOk, 0) === 1;
    var body = '<div class="sec"><div class="bigval" style="padding-top:0"><b style="font-size:34px">' + (cap ? (on ? '运行中' : '可用 · 当前关闭') : '不支持') + '</b>' +
      '<span>风扇增强会让散热更快，但可能更吵、更费电</span></div>' +
      (cap ? '<div class="note">有些机器风扇节点是只读的，打开没反应就是内核没给权限，不是模块坏了。</div>' :
        '<div class="note warn">这台机器没检测到可控风扇节点。散热靠系统温控就够了，不用强行开。</div>') + '</div>';
    var foot = '<button id="fanOn" class="btn btn-primary"' + (!cap ? ' disabled' : '') + '>打开风扇</button>' +
      '<button id="fanOff" class="btn btn-ghost"' + (!cap ? ' disabled' : '') + '>关闭风扇</button>';
    openSheet('fan', '风扇增强', cap ? '本机支持' : '本机不支持', body, foot, function (el) {
      var a = el.querySelector('#fanOn');
      if (a) { a.onclick = function () { fanCtl('on'); }; }
      var b = el.querySelector('#fanOff');
      if (b) { b.onclick = function () { fanCtl('off'); }; }
    });
  }

  function fanCtl(v) {
    call({ act: 'fan', v: v }).then(function (o) {
      if (!o || o.ok !== 1) { throw new Error((o && o.msg) || '操作失败'); }
      toast(v === 'on' ? '风扇已打开' : '风扇已关闭（模块不再接管）');
      closeTop();
      return refresh(true, true);
    }).catch(function (e) { toast(e.message || String(e), true); });
  }

  function openDevicePanel() {
    var o = last || {};
    var plat = PLAT_LABEL[o.plat] || txt(o.platName || o.plat, '未知平台');
    var body = '<div class="sec"><div class="devhead"><div><h2>' + escapeHtml(txt(o.brand, '') + ' ' + txt(o.model, '')).trim() + '</h2>' +
      '<p>' + escapeHtml(txt(o.device, '')) + ' · ' + escapeHtml(plat) + '</p></div><span class="badge">' + escapeHtml(plat) + '</span></div>' +
      '<div class="devgrid">' +
      '<div class="devitem"><span class="k">品牌</span><span class="v">' + escapeHtml(txt(o.brand)) + '</span></div>' +
      '<div class="devitem"><span class="k">型号</span><span class="v">' + escapeHtml(txt(o.model)) + '</span></div>' +
      '<div class="devitem"><span class="k">设备代号</span><span class="v">' + escapeHtml(txt(o.device)) + '</span></div>' +
      '<div class="devitem"><span class="k">芯片平台</span><span class="v">' + escapeHtml(plat) + '</span></div>' +
      '<div class="devitem"><span class="k">适配档</span><span class="v">' + escapeHtml(txt(o.vendorName, '通用')) + '</span></div>' +
      '<div class="devitem"><span class="k">SoC 型号</span><span class="v">' + escapeHtml(txt(o.socModel)) + '</span></div>' +
      '<div class="devitem"><span class="k">温控档</span><span class="v">' + escapeHtml(txt(o.profile)) + '</span></div>' +
      '<div class="devitem"><span class="k">当前档位</span><span class="v">' + (MODE_META[num(o.mode, 4)] || MODE_META[4]).name + '</span></div>' +
      '</div>' +
      '<div class="caps"><span class="cap ' + (num(o.daemon, 0) === 1 ? 'on' : '') + '">保护进程</span>' +
      '<span class="cap ' + (num(o.direct, 0) === 1 ? 'on' : '') + '">到线停充</span>' +
      '<span class="cap ' + (num(o.fanOk, 0) === 1 ? 'on' : '') + '">风扇节点</span>' +
      '<span class="cap ' + (num(o.tpoffActive, 0) === 1 ? 'on' : '') + '">温度伪装</span></div></div>';
    openSheet('device', '设备信息', '模块识别到的硬件', body, '<button id="devDone" class="btn btn-primary">完成</button>', function (el) {
      var b = el.querySelector('#devDone'); if (b) { b.onclick = closeAll; }
    });
  }

  function openLogPanel() {
    var body = '<div class="sec"><div class="sec-title">运行日志 · 3 秒刷新</div>' +
      '<pre id="logBoxSheet" class="logbox">读取中…</pre>' +
      '<div class="note" style="margin-top:9px">日志里出现「充电被限流憋停了」是低温档的防停充保护在工作，不是报错。</div></div>';
    var foot = '<button id="logClear" class="btn btn-danger">清空日志</button>' +
      '<button id="logClose" class="btn btn-primary">完成</button>';
    openSheet('log', '运行日志', '最近 200 行', body, foot, function (el) {
      var c = el.querySelector('#logClear');
      if (c) {
        c.onclick = function () {
          call({ act: 'logclear' }).then(function (o) {
            if (o && o.ok === 1) { toast('日志已清空'); loadLog(); }
            else { toast((o && o.msg) || '清空失败', true); }
          }).catch(function (e) { toast('清空失败：' + (e.message || e), true); });
        };
      }
      var d = el.querySelector('#logClose'); if (d) { d.onclick = closeAll; }
      loadLog();
    });
  }

  /* ---------------- 检查更新 ---------------- */
  /* ★ v2.9：打开 WebUI 自动检查一次；手动「重新检查」force 绕过缓存。
     同一版本点过「稍后 / ×」后不再弹提示条，换新版本会重新提示。 */
  var updInfo = null;
  var updAutoTried = false;

  function updSkipped(v) {
    try { return !!v && localStorage.getItem('iqoo_upd_skip') === v; } catch (e) { return false; }
  }
  function updMarkSkip(v) {
    try { if (v) { localStorage.setItem('iqoo_upd_skip', v); } } catch (e) { /* ignore */ }
  }
  function updHideBar() { var b = $('updBar'); if (b) { b.hidden = true; } }

  function showUpdBar(o) {
    var bar = $('updBar');
    if (!bar) { return; }
    setText('updBarT1', '发现新版本 ' + txt(o.latest, ''));
    setText('updBarT2', '当前 ' + txt(o.current, APP_VER) + ' · 点此查看更新内容');
    bar.hidden = false;
  }

  var pendingUpd = null;

  function autoCheckUpdate() {
    if (updAutoTried) { return; }
    updAutoTried = true;
    /* ★ v3.8.2：每次打开都真查一次（force=1 绕过后端 10 分钟缓存）。
       旧版这里不带 force，10 分钟内重新打开拿到的是旧缓存，刚发版会看不到更新。
       不 await、不挡首屏：网络不通最多在后台空转几秒。 */
    call({ act: 'update', force: 1 }).then(function (o) {
      if (!o || o.ok !== 1 || num(o.hasUpdate, 0) !== 1) { return; }
      updInfo = o;
      if (updSkipped(txt(o.latest, ''))) { return; }
      showUpdBar(o);
      /* v4.10.0：发现有更新直接弹下载面板。开屏说明还没关、或者用户正开着
         别的面板时不抢，排到关掉之后再弹（只留顶部提示条给他自己点）。 */
      if (noticeOpen) { pendingUpd = o; }
      else if (!topSheet()) { openUpdatePanel(o); }
    })['catch'](function () { /* 自动检查失败就安静，别打扰 */ });
  }

  /* ★ v4.10.0：模块只报模块自己的更新（APK 的更新在 App 里自己查）。
     下载给三个源：GitHub 原始 + 两个常用加速，哪个能连上用哪个。 */
  function updMirrors(url) {
    if (!url) { return []; }
    return [
      { name: 'GitHub 官方', u: url },
      { name: 'ghfast 加速', u: 'https://ghfast.top/' + url },
      { name: 'gh-proxy 加速', u: 'https://gh-proxy.com/' + url }
    ];
  }

  function updPaint(o, box) {
    if (!box || !o) { return; }
    var cur = txt(o.current, APP_VER);
    var latest = txt(o.latest, '');
    var curEl = $('updCur');
    if (curEl) { curEl.textContent = cur; }
    var repo = txt(o.repo, '') || 'github.com/aa1702501963-debug/iQOO-gt';
    if (num(o.hasUpdate, 0) === 1) {
      updInfo = o;
      var log = txt(o.changelog, '');
      var url = txt(o.url, '');
      var bufs = updMirrors(url).map(function (m) {
        return '<a class="btn btn-ghost" style="justify-content:center;text-decoration:none"'
          + ' href="' + escapeHtml(m.u) + '" target="_blank" rel="noopener">' + m.name + '</a>';
      }).join('');
      box.className = 'note';
      box.innerHTML = '<b style="color:#8fd3ab">发现新版本 ' + escapeHtml(latest) + '</b>' +
        '<br><span class="tiny">当前 ' + escapeHtml(cur) + ' · 模块 zip</span>' +
        (log ? '<br><br><span class="tiny" style="white-space:pre-line;line-height:1.6">' + escapeHtml(log) + '</span>' : '') +
        (bufs ? '<div style="display:flex;flex-direction:column;gap:8px;margin-top:12px">' + bufs + '</div>' : '') +
        '<div class="tiny" style="margin-top:8px">下载后在 KernelSU / Magisk 里直接刷入 zip，重启生效；配置不会丢。</div>';
    } else {
      box.className = 'note';
      box.innerHTML = '<b style="color:#8fd3ab">模块已是最新版本</b><br><span class="tiny">当前 ' + escapeHtml(cur) +
        ' · 仓库 ' + escapeHtml(repo) + '</span>';
    }
  }

  function openUpdatePanel(pre) {
    var body = '<div class="sec">' +
      '<div class="bigval" style="padding-top:0"><b style="font-size:26px" id="updCur">' + (APP_VER || '—') + '</b>' +
      '<span>当前安装的版本</span></div>' +
      '<div id="updBox" class="note" style="margin-top:10px">正在检查更新…</div>' +
      '<div class="note" style="margin-top:8px">只检查模块（zip）的更新，App 的更新在 App 里自己查。每次打开 WebUI 都会自动查一次；仓库：github.com/aa1702501963-debug/iQOO-gt</div></div>';
    var foot = '<button id="updCheck" class="btn btn-primary">重新检查</button>' +
      '<button id="updLater" class="btn btn-ghost">稍后</button>' +
      '<button id="updDone" class="btn btn-ghost">完成</button>';
    openSheet('update', '检查更新', '打开界面自动检查', body, foot, function (el) {
      var box = el.querySelector('#updBox');
      var c = el.querySelector('#updCheck');
      if (c) { c.onclick = function () { checkUpdate(box, c, 1); }; }
      var later = el.querySelector('#updLater');
      if (later) {
        later.onclick = function () {
          if (updInfo && num(updInfo.hasUpdate, 0) === 1) { updMarkSkip(txt(updInfo.latest, '')); }
          updHideBar();
          closeAll();
        };
      }
      var d = el.querySelector('#updDone');
      if (d) { d.onclick = closeAll; }
      if (pre) { updPaint(pre, box); }
      else if (updInfo) { updPaint(updInfo, box); }
      else { checkUpdate(box, c, 0); }
    });
  }

  function checkUpdate(box, btn, force) {
    if (box) { box.className = 'note'; box.innerHTML = '正在连接仓库…'; }
    if (btn) { btn.disabled = true; }
    return call({ act: 'update', force: force ? 1 : 0 }).then(function (o) {
      if (!o) { throw new Error('没有返回'); }
      if (o.ok !== 1) { throw new Error((o && o.msg) || '检查失败'); }
      updPaint(o, box);
      if (num(o.hasUpdate, 0) === 1 && !updSkipped(txt(o.latest, ''))) { showUpdBar(o); }
    }).catch(function (e) {
      if (box) {
        box.className = 'note warn';
        box.innerHTML = '<b style="color:#e0a0a8">检查失败</b><br><span class="tiny">' +
          escapeHtml(e.message || String(e)) + '</span>';
      }
    }).then(function () {
      if (btn) { btn.disabled = false; }
    });
  }

  /* ---------------- 清理旧版残留（APK 版专属） ---------------- */
  function openCleanupPanel() {
    var body = '<div class="sec">' +
      '<div class="note">用于清理旧版 APK 留下的脚本与过期标记。换过好几个版本的，先跑一次这里。</div>' +
      '<div class="note" style="margin-top:8px"><b>会清理</b><br>' +
      '· 旧版释放的脚本目录 /data/adb/iqoo_gt_app<br>' +
      '· 残留的守护进程（校验进程归属后才停）<br>' +
      '· 过期的 pid / 交还状态 / 动作临时文件</div>' +
      '<div class="note" style="margin-top:8px"><b>不会动</b><br>' +
      '· 你的配置：档位、电流上限、温度线、充电上限<br>' +
      '· 机型识别结果、AI 配置、运行日志</div>' +
      '<div id="cleanBox" class="note" style="margin-top:10px">点下面的按钮开始，过程约 5~20 秒。</div></div>';
    var foot = '<button id="cleanGo" class="btn btn-primary">开始清理</button>' +
      '<button id="cleanDone" class="btn btn-ghost">关闭</button>';
    openSheet('cleanup', '清理旧版残留', 'APK 专属', body, foot, function (el) {
      var box = el.querySelector('#cleanBox');
      var go = el.querySelector('#cleanGo');
      var dn = el.querySelector('#cleanDone');
      if (dn) { dn.onclick = closeAll; }
      if (!go) { return; }
      go.onclick = function () {
        if (!window.confirm('开始清理？会停掉当前保护进程并重装脚本，配置不受影响。')) { return; }
        go.disabled = true;
        box.className = 'note';
        box.innerHTML = '正在清理，请不要退出…';
        /* 桥调用是同步的，先让浏览器把「清理中」画出来再执行 */
        setTimeout(function () {
          var r;
          try {
            r = JSON.parse(window.ksu.cleanup());
          } catch (e) {
            box.className = 'note warn';
            box.innerHTML = '<b style="color:#e0a0a8">清理失败</b><br><span class="tiny">' +
              escapeHtml(e.message || String(e)) + '</span>';
            go.disabled = false;
            return;
          }
          if (!r || r.ok !== 1) {
            box.className = 'note warn';
            box.innerHTML = '<b style="color:#e0a0a8">清理失败</b><br><span class="tiny">' +
              escapeHtml((r && r.err) || '未知错误') + '</span>';
            go.disabled = false;
            return;
          }
          box.className = 'note';
          box.innerHTML = '<b style="color:#8fd3ab">清理完成</b>' +
            '<br><span class="tiny">' + escapeHtml(txt(r.detail, '')) + '</span>' +
            '<br><span class="tiny">脚本重装：' + (num(r.reinstalled, 0) === 1 ? '成功' : '失败') +
            ' · 配置保留：' + (num(r.confKept, 0) === 1 ? '是' : '有变化，请检查') + '</span>' +
            (txt(r.modules, '') ? '<br><span class="tiny">检测到模块目录：' + escapeHtml(r.modules) +
              '（未删除，模块与 APK 可共存）</span>' : '');
          toast('残留已清理');
          go.textContent = '再清一次';
          go.disabled = false;
        }, 60);
      };
    });
  }

  function openAbout() {
    var verLine = APP_VER ? APP_VER + ' · 作者 雪花' : '作者 雪花';
    var body = '<div class="sec"><div class="devhead"><div><h2>' + APP_FULL + '</h2><p>' + verLine + '</p></div><span class="badge">KernelSU</span></div>' +
      '<div class="note">这是一个运行在 KernelSU / APatch 里的充电管理模块：按温度限制功率、到线停充、可选的温度伪装，以及一个不用装 App 的 WebUI。</div>' +
      '<div class="note" style="margin-top:8px">温度伪装只改「系统读到的值」，真实温度仍用于保护；不要把目标温度设得比真实温度低太多。</div>' +
      '<div class="note" style="margin-top:8px">项目地址：github.com/aa1702501963-debug/iQOO-gt，有新版本可以直接在仓库下载覆盖安装。</div></div>';
    openSheet('about', '关于', APP_VER, body,      '<button id="aboutUpd" class="btn btn-ghost">检查更新</button>' +
      '<button id="aboutDone" class="btn btn-primary">完成</button>', function (el) {
        var b = el.querySelector('#aboutDone'); if (b) { b.onclick = closeAll; }
        var u = el.querySelector('#aboutUpd'); if (u) { u.onclick = openUpdatePanel; }
      });
  }

  /* v4.1.0：交还改成「后台执行 + 轮询状态」。
     旧版同步等 ctl.sh release，停守护 + 还原温度挂载一旦超过 15 秒，
     前端就报「请求超时」，而实际后台还在跑 —— 用户看到的就是「交还失败」。 */
  var relStageShown = '';
  function relStageText(s) {
    switch (s) {
      case 'starting': return '准备中';
      case 'set_mode': return '切换原厂策略';
      case 'stop_daemon': return '停止保护进程';
      case 'cancel_timer': return '取消充电定时';
      case 'stop_enhance': return '还原温度伪装';
      case 'done': return '收尾';
      case 'timeout': return '后台超时';
      default: return '交还中';
    }
  }
  function pollRelease(n) {
    n = n || 0;
    return call({ act: 'releasestatus' }).then(function (o) {
      var st = (o && o.state) ? String(o.state) : 'idle';
      var stage = (o && o.stage) ? String(o.stage) : '';
      if (st === 'done') {
        var rc = (o && o.rc !== undefined && o.rc !== '') ? String(o.rc) : '0';
        closeAll();
        if (rc === '0') {
          toast('已交还手机，全部干预已停止');
        } else {
          toast('交还没跑完（' + relStageText(stage) + '），请再点一次', true);
        }
        return refresh(true, true);
      }
      if (n >= 45) {
        closeAll();
        toast('交还仍在后台执行，稍后自动刷新', true);
        return refresh(true, true);
      }
      if (stage !== relStageShown) {
        relStageShown = stage;
        toast('交还中：' + relStageText(stage));
      }
      return new Promise(function (res) { setTimeout(res, 1000); }).then(function () { return pollRelease(n + 1); });
    });
  }

  function doRelease() {
    if (!window.confirm('确定交还手机？会停止保护进程、关掉温度伪装、还原充电限制。')) { return; }
    relStageShown = '';
    toast('正在交还…');
    call({ act: 'release' }).then(function (o) {
      if (!o || o.ok !== 1) { throw new Error((o && o.msg) || '交还失败'); }
      if (num(o.async, 0) !== 1) {
        /* 老后端：同步返回，直接刷新 */
        toast('已交还手机，全部干预已停止');
        closeAll();
        return refresh(true, true);
      }
      return pollRelease(0);
    })['catch'](function (e) {
      var msg = (e && e.message) || String(e);
      if (/超时|Timeout/i.test(msg)) {
        toast('交还响应超时：后台可能仍在交还，稍后自动刷新', true);
      } else {
        toast('交还失败：' + msg, true);
      }
      setTimeout(function () { closeAll(); refresh(true, true); }, 800);
    });
  }

  /* ---------------- 首页打开面板 ---------------- */
  function openPanel(name) {
    if (name === 'mode') { openModePanel(); }
    else if (name === 'tp') { openTpPanel(); }
    else if (name === 'chart') { openChartPanel(); }
    else if (name === 'tools') { openToolsPanel(); }
  }

  /* ---------------- 启动 ---------------- */
  function start() {
    /* ★ v2.9.2 流畅模式：手机 WebView 上大范围 backdrop-filter（首页卡片、面板头尾、
       全屏遮罩）是掉帧/闪烁的主要来源。安卓端默认关掉磨砂，改用不透明底色，
       观感差别很小，滚动和开面板会明显顺很多。 */
    /* ★ v4.4.2：流畅模式常开（不再只限 Android）。
       本 WebUI 就是给手机 WebView 用的，磨砂玻璃在大面积卡片/遮罩上会让整块区域
       每帧重新采样背景，是滚动发涩和面板开合掉帧的主要来源。 */
    try { document.body.classList.add('lite'); } catch (e) {}

    document.querySelectorAll('#tabbar button').forEach(function (b) {
      b.addEventListener('click', function () { showPage(b.getAttribute('data-page')); });
    });
    initSocLimit();
    initChart();
    initPowerPage();
    initTimerPage();
    initSettingsPage();
    var _pg = String((location.hash || '').replace('#', ''));
    showPage((_pg === 'power' || _pg === 'params' || _pg === 'timer' || _pg === 'settings') ? _pg : 'home');

    var stack = $('sheetStack');
    if (stack) {
      stack.addEventListener('click', function (e) {
        var b = e.target.closest('[data-sheet-act]');
        if (!b) { return; }
        if (b.getAttribute('data-sheet-act') === 'back') { closeTop(); }
        else { closeAll(); }
      });
    }

    document.addEventListener('keydown', function (e) {
      if (!sheetStack.length) { return; }
      /* ★ v2.9 修复：正在输入框/文本域里编辑时，Backspace 是「删一个字符」，
         不是「返回」。旧版不判断焦点，一按退格就把二级页面关掉，
         改参数时删一个数字页面就没了。这里把编辑中的按键完全交还给控件。 */
      var t = e.target;
      var tag = t && t.tagName ? String(t.tagName).toLowerCase() : '';
      if (tag === 'input' || tag === 'textarea' || tag === 'select' ||
          (t && t.isContentEditable)) { return; }
      /* 有些 WebView 把按键派发给 body，这里再按「当前焦点」兜一层 */
      var ae = document.activeElement;
      var atag = ae && ae.tagName ? String(ae.tagName).toLowerCase() : '';
      if (atag === 'input' || atag === 'textarea' || atag === 'select' ||
          (ae && ae.isContentEditable)) { return; }
      var k = e.key || '';
      if (k === 'Escape' || k === 'Esc' || e.keyCode === 27 ||
          k === 'Backspace' || e.keyCode === 8 || e.keyCode === 4) {
        e.preventDefault();
        backKey();
      }
    });

    /* 版本号从 module.prop 读；读不到或返回“未知”就不显示，不拿前端旧版本冒充。 */
    call({ act: 'meta' }).then(function (o) {
      var vv = (o && o.version) ? String(o.version) : '';
      if (!vv || vv === '未知') { APP_VER = ''; renderVer(); return; }
      APP_VER = vv;
      renderVer();
    })['catch'](function () {});

    /* 更新提示条：点条打开面板；× 只忽略当前这个版本 */
    var ub = $('updBar');
    if (ub) {
      ub.addEventListener('click', function () { openUpdatePanel(updInfo); });
      var ux = $('updBarX');
      if (ux) {
        ux.addEventListener('click', function (e) {
          e.stopPropagation();
          if (updInfo) { updMarkSkip(txt(updInfo.latest, '')); }
          updHideBar();
        });
      }
    }

    /* v4.7.0：开屏先讲清楚这个模块是干什么的（每次打开都弹，不可关闭），
       点掉之后才轮到赞赏码（赞赏码本身仍是可永久关闭的） */
    setTimeout(function () {
      showStartupNotice(function () { setTimeout(function () { showRewardGate(0); }, 300); });
    }, 700);
    refresh(true).catch(function () {});
    loadTp(true).catch(function () {});
    /* 首屏数据先出来，再在后台查更新；后端有 30 分钟缓存 */
    setTimeout(autoCheckUpdate, 1200);
    statusTimer = setInterval(function () { refresh(true).catch(function () {}); }, 3000);
    window.addEventListener('resize', function () { if (currentPage === 'home') { drawPwChart(); } });
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', start);
  } else {
    start();
  }
})();
