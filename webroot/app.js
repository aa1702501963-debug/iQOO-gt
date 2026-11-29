/* =============================================================
 * Vivo iQOO充电管理、温度伪装 —— WebUI 前端
 * 作者：雪花
 * 结构：首页 4 个大按钮 → 二级列表 → 三级详情 → 四级节点/高级
 * 刷新：状态 / 温度面板 / 日志 全部 0.5 秒
 * ============================================================= */
(function () {
  'use strict';

  var $ = function (id) { return document.getElementById(id); };
  var APP_NAME = 'Vivo iQOO充电管理';
  var APP_FULL = 'Vivo iQOO充电管理、温度伪装';
  var APP_VER = 'v2.6';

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
  var logTimer = null;
  var logBusy = false;
  var tickTimer = null;
  var chartRaf = null;
  var pwHist = [];
  var PW_MAX = 120;
  var chargingNow = false;
  var pollBusy = false;
  var sheetStack = [];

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

  function execKsu(q) {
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
        fin(null, new Error('请求超时（15 秒）'));
      }, 15000);
    });
  }

  function get(path, params) {
    var q = qs(params || {});
    if (KSU && path === API) { return execKsu(q).then(parse); }
    var url = path + (path.indexOf('?') >= 0 ? '&' : '?') + q;
    return fetch(url, { cache: 'no-store' }).then(function (r) {
      if (!r.ok) { throw new Error('HTTP ' + r.status); }
      return r.text();
    }).then(parse);
  }

  function call(params) { return get(API, params); }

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

  function setText(id, v, d) {
    var el = $(id);
    if (el) { el.textContent = txt(v, d); }
  }

  function setHTML(id, v) {
    var el = $(id);
    if (el) { el.innerHTML = v; }
  }

  function cls(el, name, on) {
    if (!el) { return; }
    if (on) { el.classList.add(name); } else { el.classList.remove(name); }
  }

  function link(state) {
    var d = $('linkDot');
    if (!d) { return; }
    d.className = 'dot ' + (state === 1 ? 'dot-ok' : state === 0 ? 'dot-err' : 'dot-wait');
    d.title = state === 1 ? '已连接' : state === 0 ? '连接失败' : '连接中';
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
    if (!isFinite(n) || n < 0) { return '—'; }
    return (n / 10).toFixed(1);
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
    back: '<svg viewBox="0 0 24 24"><path d="M9 5v14"/><path d="M14 5v14" opacity=".45"/></svg>'
  };

  var MODE_META = {
    1: { name: '低温慢充', desc: '15W 以内，温度低、充得稳', ico: SVG.snow, tag: '稳' },
    2: { name: '极速快充', desc: '不锁功率，温度到线才停', ico: SVG.bolt, tag: '快' },
    3: { name: '自己调', desc: '功率、停充温度都按你的来', ico: SVG.gear, tag: '自定义' },
    4: { name: '交给手机', desc: '完全不干预，原厂策略', ico: SVG.back, tag: '原厂' }
  };
  var TP_META = [
    { k: 'batt', name: '电池温度', short: '电池', desc: '最影响充电速度的一路' },
    { k: 'cpu', name: '处理器温度', short: '处理器', desc: '大核一热就锁频、掉帧' },
    { k: 'gpu', name: '图形芯片温度', short: '图形', desc: '管画面，热了游戏掉帧' },
    { k: 'ddr', name: '运行内存温度', short: '内存', desc: '管后台能开多少个应用' },
    { k: 'cam', name: '摄像头温度', short: '摄像头', desc: '录像、直播容易过热' }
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
    if (ring) { ring.style.strokeDashoffset = String(326.7 * (1 - ratio)); }

    var st = String(o.status || '');
    var tag = $('statusTag');
    if (tag) {
      if (st === 'Charging') { tag.className = 'pill pill-ok'; tag.textContent = '正在充电'; }
      else if (st === 'Full') { tag.className = 'pill'; tag.textContent = '已充满'; }
      else if (st === 'Discharging') { tag.className = 'pill pill-warn'; tag.textContent = '正在放电'; }
      else { tag.className = 'pill pill-wait'; tag.textContent = st || '待机'; }
    }

    var up = num(o.upper, 0);
    var orig = num(o.origUpper, 0);
    setText('vUpper', up > 0 ? (up + '%' + (orig > 0 && up !== orig ? ' / ' + orig + '%' : '')) : '—');
    setText('vRtemp', tempC(o.realTemp));
    setText('dmTxt', num(o.daemon, 0) === 1 ? '运行中' : '已停止');

    var effT = num(o.effTUp, 0);
    var effP = num(o.effPwrCap, 0);
    setHTML('effLine', '正在生效：<b>' + (effT > 0 ? (effT / 10).toFixed(0) + '℃' : '不限') +
      '</b> 停充 · <b>' + (effP > 0 ? effP + 'W' : '不限') + '</b> 功率上限');

    var m = num(o.mode, 4);
    var mm = MODE_META[m] || MODE_META[4];
    setText('tileModeSub', mm.name + (m === 1 ? ' · ' + (num(o.effPwrCap, 15)) + 'W' : ''));
    setText('tilePwSub', pw > 0.2 ? (f1(pw) + ' W') : '还没有数据');
    setText('tileTpSub', tpSummary());
    setText('tileToolsSub', num(o.daemon, 0) === 1 ? '守护中' : '未运行');

    var warns = [];
    if (num(o.tpoffActive, 0) === 1 && num(o.realTemp, -1) >= 0) {
      warns.push('温度伪装开着：界面读数已伪装，控温仍按真实温度 ' + tempC(o.realTemp) + '℃ 判断。');
    }
    if (num(o.direct, 0) === 1) { warns.push('温度到线，模块已暂停充电降温；温度降下来会自动恢复。'); }
    if (num(o.daemon, 1) !== 1) { warns.push('保护进程没在运行，温度保护不会生效；去「高级工具」启动。'); }
    var wb = $('warnBox');
    if (wb) {
      if (warns.length) { wb.innerHTML = warns.join('<br>'); wb.hidden = false; }
      else { wb.hidden = true; }
    }
  }

  function tpSummary() {
    if (!tpLast || tpLast.ok !== 1 || !tpLast.zones) { return '未开启'; }
    var n = 0;
    for (var i = 0; i < tpLast.zones.length; i++) {
      if (num(tpLast.zones[i].on, 0) === 1) { n++; }
    }
    return n ? ('已开 ' + n + ' 项') : '未开启';
  }

  function isDischarging() {
    return String((last && last.status) || '') === 'Discharging';
  }

  function recordPw(o) {
    /* 只记录充电功率：放电/未充电时不进历史（曲线会冻结而不是往左推空数据） */
    var pw = chgPower(o);
    var st = String(o.status || '');
    var charging = (st === 'Charging' || st === 'Full') && pw > 0.2;
    if (!charging) { chargingNow = false; return; }
    chargingNow = true;
    pwHist.push({ t: Date.now(), pw: pw });
    while (pwHist.length > PW_MAX) { pwHist.shift(); }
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
  var FULL_EVERY = 6;        /* 每 N 次轮询走一次完整 status（6 × 0.5s = 3s） */
  var pollTick = 0;
  var snapFail = 0;          /* 连续快照失败次数，超阈值就退回全量 */

  function mergeSnap(base, snap) {
    if (!base) { return snap; }
    var out = {};
    var k;
    for (k in base) { if (base.hasOwnProperty(k)) { out[k] = base[k]; } }
    for (k in snap) { if (snap.hasOwnProperty(k)) { out[k] = snap[k]; } }
    return out;
  }

  function refresh(silent, forceFull) {
    if (pollBusy) { return Promise.resolve(); }
    pollBusy = true;
    link(2);

    pollTick++;
    var needFull = forceFull || !last || (pollTick % FULL_EVERY === 0) || snapFail >= 3;
    var act = needFull ? 'status' : 'snap';

    return call({ act: act }).then(function (o) {
      pollBusy = false;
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
      pollBusy = false;
      if (act === 'snap') { snapFail++; }
      link(0);
      if (!silent) { toast(e.message || String(e), true); }
      throw e;
    });
  }

  function loadTp(silent) {
    /* 同一时刻只允许一个 tpget 在飞：0.5 秒定时器 + 状态刷新会叠加，
       旧代码可能同时有 3~4 个 shell 在跑，越积越卡 */
    if (tpBusy) { return Promise.resolve(null); }
    tpBusy = true;
    return call({ act: 'tpget' }).then(function (o) {
      tpBusy = false;
      if (o && o.ok === 1) { renderTp(o); }
      return o;
    }).catch(function (e) {
      tpBusy = false;
      if (!silent) { toast('温度状态读取失败：' + (e.message || e), true); }
      return null;
    });
  }

  function loadLog() {
    if (logBusy) { return Promise.resolve(null); }
    logBusy = true;
    return call({ act: 'log', n: 200 }).then(function (o) {
      logBusy = false;
      if (!o || o.ok !== 1) { return; }
      var box = $('logBox');
      /* 后端 log 走 write_then_status，真正的文本在 o.data 里（o.log 只是历史兼容） */
      var text = String(o.log !== undefined && o.log !== null ? o.log : (o.data || ''));
      if (box) {
        var atBottom = box.scrollTop + box.clientHeight >= box.scrollHeight - 24;
        if (box.textContent !== (text || '（还没有日志）')) {
          box.textContent = text || '（还没有日志）';
          if (atBottom) { box.scrollTop = box.scrollHeight; }
        }
      }
    }).catch(function () {
      logBusy = false;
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
     0.5 秒一次 × 十几个节点 × 五个温度区，累积起来就是可感知的卡顿。 */
  function setTxt(el, v) {
    var s = String(v);
    if (el.textContent !== s) { el.textContent = s; }
  }

  function renderTp(o) {
    if (!o || o.ok !== 1) { return; }
    tpLast = o;
    setText('tileTpSub', tpSummary());
    renderTpNs(o.ns, o.gk, o.lk, o.uk);
    for (var i = 0; i < TP_META.length; i++) {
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
        /* 用户正在拖 / 正在聚焦输入时不要回写，否则一拖就被 0.5 秒刷新拉回去 */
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
    if (hasSheet('tp') || hasSheet('tpZone')) {
      if (!tpTimer) { tpTimer = setInterval(function () { loadTp(true); }, 500); }
    } else if (tpTimer) {
      clearInterval(tpTimer); tpTimer = null;
    }
    if (hasSheet('log')) {
      if (!logTimer) { logTimer = setInterval(loadLog, 500); }
    } else if (logTimer) {
      clearInterval(logTimer); logTimer = null;
    }
    /* 功率曲线：改成每帧重画，而不是只跟着 0.5 秒的状态刷新画，
       这样平移、呼吸、区域渐变都是连贯的，不会一卡一卡 */
    if (hasSheet('chart')) {
      if (!tickTimer) {
        tickTimer = setInterval(function () {
          if (hasSheet('chart')) { drawPwChart(); updateChartMeta(); }
        }, 250);
      }
    } else if (tickTimer) {
      clearInterval(tickTimer); tickTimer = null;
    }
  }

  function refreshOpen() {
    var top = topSheet();
    if (!top) { return; }
    /* v2.3：面板里只更新「会变的那几个数」，不要整块重绘。
       旧实现每次 refresh（0.5 秒）都会把 tp 面板所有 data-* 节点重写一遍，
       等于每 0.5 秒强制一次全量样式重算，叠加磨砂后就是卡顿的来源。 */
    if (top.name === 'mode') { updateModeSheet(top.el); }
    else if (top.name === 'modeDetail') { updateModeDetail(top.el); }
    else if (top.name === 'tp' || top.name === 'tpZone') {
      /* 温度面板自己有 0.5 秒的 tpTimer，这里不重复触发 */
    }
    else if (top.name === 'chart') { drawPwChart(); updateChartMeta(); }
    else if (top.name === 'tools') { updateToolsSheet(top.el); }
  }

  /* ---------------- 充电模式 ---------------- */
  function modeCardsHTML() {
    var cur = last ? num(last.mode, 4) : 4;
    var h = '';
    for (var m = 1; m <= 4; m++) {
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
      if (tag) { tag.textContent = on ? '当前' : (MODE_META[num(card.dataset.m, 4)] || {}).tag; }
    });
  }

  function openModePanel() {
    var body = '<div class="sec"><div class="sec-title">选一个充电档位</div>' +
      modeCardsHTML() +
      '<div class="note">点一下立刻切换，带「当前」标记的是正在用的档位。切完可以继续进详情看实际生效值。</div></div>';
    var foot = '<button id="btnAdvParams" class="btn btn-ghost">高级参数</button>' +
      '<button id="btnModeClose" class="btn btn-primary">完成</button>';
    openSheet('mode', '充电模式', '点一下立刻切换', body, foot, function (el) {
      el.querySelectorAll('.modecard').forEach(function (card) {
        card.addEventListener('click', function () {
          var m = num(card.dataset.m, 4);
          if (last && num(last.mode, 4) === m) { openModeDetail(m); return; }
          setMode(m);
        });
      });
      var b = el.querySelector('#btnAdvParams'); if (b) { b.onclick = openParams; }
      var c = el.querySelector('#btnModeClose'); if (c) { c.onclick = closeAll; }
    });
  }

  function setMode(m) {
    toast('正在切到「' + (MODE_META[m] || MODE_META[4]).name + '」…');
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
    var body = '<div class="sec">' +
      '<div class="modecard active" style="cursor:default"><span class="mode-ico">' + meta.ico + '</span>' +
      '<span class="mode-txt"><b>' + meta.name + '</b><small>' + meta.desc + '</small></span>' +
      '<span class="mode-tag">' + (cur ? '当前' : '未启用') + '</span></div>' +
      '<div class="detail-grid">' +
      '<div class="detail-item"><span class="k">停充温度</span><span class="v" data-md="tup">' + (effT > 0 ? (effT / 10).toFixed(0) + '<small>℃</small>' : '不限') + '</span></div>' +
      '<div class="detail-item"><span class="k">恢复温度</span><span class="v" data-md="tdown">' + (num(o.effTDown, 0) > 0 ? (num(o.effTDown, 0) / 10).toFixed(0) + '<small>℃</small>' : '—') + '</span></div>' +
      '<div class="detail-item"><span class="k">功率上限</span><span class="v" data-md="pwr">' + (effP > 0 ? effP + '<small>W</small>' : '不限') + '</span></div>' +
      '<div class="detail-item"><span class="k">电流上限</span><span class="v">' + (num(o.maxFcc, 0) > 0 ? num(o.maxFcc, 0) + '<small>mA</small>' : '—') + '</span></div>' +
      '<div class="detail-item"><span class="k">保护进程</span><span class="v">' + (num(o.daemon, 0) === 1 ? '运行中' : '已停止') + '</span></div>' +
      '</div>' +
      (m === 1 ? '<div class="note warn" style="margin-top:10px">低温慢充把功率压在 15W 以内，温度低、充得稳。功率很小时个别充电器会判成电流太小而停充，模块会自动放开限流 30 秒重新握手，再按设定功率接管。</div>' : '') +
      (m === 2 ? '<div class="note warn" style="margin-top:10px">极速快充不锁功率，靠温度线保护；电池会很热，不建议边充边玩大型游戏。</div>' : '') +
      (m === 4 ? '<div class="note ok" style="margin-top:10px">交给手机：模块只做温度保护，不主动改充电电流、不写任何充电节点。</div>' : '') +
      '</div>';
    var foot = '';
    if (!cur) { foot += '<button id="mdSwitch" class="btn btn-primary">切到这个档位</button>'; }
    if (m === 3) { foot += '<button id="mdParams" class="btn btn-ghost">调整参数</button>'; }
    else if (cur) { foot += '<button id="mdParams" class="btn btn-ghost">高级参数</button>'; }
    openSheet('modeDetail', meta.name, cur ? '当前正在使用' : '还没有启用', body, foot, function (el) {
      var sw = el.querySelector('#mdSwitch');
      if (sw) { sw.onclick = function () { setMode(m); }; }
      var pp = el.querySelector('#mdParams');
      if (pp) { pp.onclick = openParams; }
    });
  }

  function updateModeDetail(el) {
    if (!el || !last) { return; }
    var o = last;
    var effT = num(o.effTUp, 0), effP = num(o.effPwrCap, 0);
    var a = el.querySelector('[data-md="tup"]');
    if (a) { a.innerHTML = effT > 0 ? (effT / 10).toFixed(0) + '<small>℃</small>' : '不限'; }
    var b = el.querySelector('[data-md="tdown"]');
    if (b) { b.innerHTML = num(o.effTDown, 0) > 0 ? (num(o.effTDown, 0) / 10).toFixed(0) + '<small>℃</small>' : '—'; }
    var c = el.querySelector('[data-md="pwr"]');
    if (c) { c.innerHTML = effP > 0 ? effP + '<small>W</small>' : '不限'; }
  }

  /* ---------------- 高级参数 ---------------- */
  function frow(id, label, hint, unit, val) {
    return '<div class="frow"><div class="flabel"><b>' + label + '</b><small>' + hint + '</small></div>' +
      '<div class="finput"><input id="' + id + '" type="number" inputmode="numeric" value="' + escapeHtml(val) + '"><span>' + unit + '</span></div></div>';
  }

  function openParams() {
    var o = last || {};
    var body = '<div class="sec"><div class="sec-title">保护线</div><div class="form">' +
      frow('pHardT', '硬停温度', '电池到这温度一定停充，最优先', '℃', tempC(o.hardT) === '—' ? '45' : tempC(o.hardT)) +
      frow('pCusUp', '自定义停充温度', '「自己调」档用的停充线', '℃', tempC(o.cusTUp) === '—' ? '40' : tempC(o.cusTUp)) +
      frow('pCusDown', '自定义恢复温度', '降回这条线以下才恢复充电', '℃', tempC(o.cusTDown) === '—' ? '37' : tempC(o.cusTDown)) +
      frow('pCusPwr', '自定义功率上限', '填 0 表示不锁功率', 'W', num(o.cusPwr, 45)) +
      '</div></div>' +
      '<div class="sec"><div class="sec-title">充电细节</div><div class="form">' +
      frow('pMaxFcc', '最大充电电流', '0 表示不改；太小会充得很慢', 'mA', num(o.maxFcc, 0)) +
      frow('pRamp', '电流爬升步长', '每次调整的幅度，越小越稳', 'mA', num(o.rampStep, 0)) +
      frow('pSched', '熄屏后延迟', '熄屏多久开始接管', '秒', num(o.schedOffDelay, 60)) +
      '</div></div>' +
      '<div class="note">这些是全局兜底参数，四个档位都会参考。改完点保存，0.5 秒内生效；不确定就点「恢复当前值」。</div>';
    var foot = '<button id="btnResetP" class="btn btn-ghost">恢复当前值</button>' +
      '<button id="btnSaveP" class="btn btn-primary">保存参数</button>';
    openSheet('params', '高级参数', '不懂就别乱改，默认值最稳', body, foot, function (el) {
      var r = el.querySelector('#btnResetP');
      if (r) { r.onclick = function () { closeTop(); openParams(); }; }
      var s = el.querySelector('#btnSaveP');
      if (s) { s.onclick = function () { saveParams(el, s); }; };
    });
  }

  function saveParams(el, btn) {
    var keys = [
      ['pHardT', 'HARD_T', 10], ['pCusUp', 'CUS_T_UP', 10], ['pCusDown', 'CUS_T_DOWN', 10],
      ['pCusPwr', 'CUS_PWR_W', 1], ['pMaxFcc', 'MAX_FCC', 1], ['pRamp', 'RAMP_STEP_MA', 1],
      ['pSched', 'SCHED_OFF_DELAY', 1]
    ];
    var p = { act: 'setall' };
    for (var i = 0; i < keys.length; i++) {
      var input = el.querySelector('#' + keys[i][0]);
      if (!input) { continue; }
      var raw = input.value.trim();
      if (raw === '') { continue; }
      var v = Number(raw);
      if (!isFinite(v)) { toast('「' + keys[i][1] + '」不是有效数字', true); return; }
      p[keys[i][1]] = Math.round(v * (keys[i][2] === 10 ? 10 : 1));
    }
    if (p.HARD_T !== undefined && (p.HARD_T < 350 || p.HARD_T > 600)) { toast('硬停温度请填 35–60℃', true); return; }
    if (p.CUS_T_UP !== undefined && (p.CUS_T_UP < 300 || p.CUS_T_UP > 550)) { toast('停充温度请填 30–55℃', true); return; }
    if (p.CUS_T_DOWN !== undefined && p.CUS_T_UP !== undefined && p.CUS_T_DOWN >= p.CUS_T_UP) { toast('恢复温度要低于停充温度', true); return; }
    if (p.CUS_PWR_W !== undefined && (p.CUS_PWR_W < 0 || p.CUS_PWR_W > 120)) { toast('功率上限请填 0–120W', true); return; }
    btn.disabled = true;
    call(p).then(function (o) {
      btn.disabled = false;
      if (!o || o.ok !== 1) { throw new Error((o && o.msg) || '保存失败'); }
      toast('参数已保存');
      return refresh(true, true);
    }).catch(function (e) {
      btn.disabled = false;
      toast('保存失败：' + (e.message || e), true);
    });
  }

  /* ---------------- 温度伪装面板 ---------------- */
  function openTpPanel() {
    var body = '<div class="sec"><div class="sec-title">五路温度 · 0.5 秒刷新</div>' +
      '<div class="tp-top" id="tpTop">' + tpTopHTML() + '</div>' +
      '<div class="note" style="margin-top:9px">这里就是系统此刻读到的温度；开了伪装后，显示的是模块让系统看到的温度。</div>' +
      '<div id="tpNs" class="note" style="margin-top:9px">正在检测生效范围…</div></div>' +
      '<div class="sec" style="margin-top:12px"><div class="sec-title">每一路单独设置</div><div id="tpList">' + tpRowsHTML() + '</div>' +
      '<div class="note">开关打开后，模块会让系统读到你设定的温度；真实温度仍用于保护，不会把手机烧了。点某一行可以单独调目标值和看接管方式。</div></div>';
    var foot = '<button id="btnTpAllOff" class="btn btn-danger">全部关闭并还原</button>' +
      '<button id="btnTpSafe" class="btn btn-ghost">强制还原</button>' +
      '<button id="btnTpDone" class="btn btn-primary">完成</button>';
    openSheet('tp', '温度伪装', '让系统只读到你想给的温度', body, foot, function (el) {
      el.querySelectorAll('[data-tpsw]').forEach(function (cb) {
        cb.addEventListener('click', function (e) { e.stopPropagation(); });
        cb.addEventListener('change', function () {
          var k = cb.getAttribute('data-tpsw');
          var z = zoneOf(k);
          /* v2.3：开启时直接用「配置里的目标温度」生效，不再依赖用户先拖滑块。
             旧代码这里传的是 z.t（当前值），第一次开时 z 可能还不存在，
             于是回落到 38℃ 之外的值，看起来像「要先调一下才生效」。 */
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
            if (o && o.ok === 1) { toast('已全部关闭并还原真实温度'); loadTp(true); }
            else { toast((o && o.msg) || '关闭失败', true); }
          }).catch(function (e) { toast('关闭失败：' + (e.message || e), true); });
        };
      }
      var done = el.querySelector('#btnTpDone'); if (done) { done.onclick = closeAll; }
      /* v2.6：强制还原 —— 从原值保险副本再写一遍，用于温度卡住时抢救 */
      var safe = el.querySelector('#btnTpSafe');
      if (safe) {
        safe.onclick = function () {
          if (!window.confirm('强制还原会用备份把温度写回真实值。\n如果之前没有开过伪装，这个操作不会改变任何东西。\n继续？')) { return; }
          call({ act: 'tpsafe' }).then(function (o) {
            if (o && o.ok === 1) { toast(o.msg || '已强制还原'); loadTp(true); }
            else { toast((o && o.msg) || '强制还原失败', true); }
          }).catch(function (e) { toast('强制还原失败：' + (e.message || e), true); });
        };
      }
      loadTp(true);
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
      '<div class="slider-row"><input type="range" min="25" max="65" step="1" value="' + t + '" data-zrange="' + k + '">' +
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
    return '<div id="chartEmpty" class="note warn" hidden style="margin-bottom:10px">正在放电，这次不显示功率曲线；插上充电会自动开始记录。</div>' +
      '<div class="card" id="pwCard" style="padding:12px 10px 8px">' +
      '<canvas id="pwChart" style="width:100%;height:220px;display:block"></canvas>' +
      '<div style="display:flex;gap:14px;align-items:center;justify-content:center;margin:6px 0 2px;font-size:10.5px;color:var(--fg3)">' +
      '<span style="display:inline-flex;align-items:center;gap:5px"><i style="width:16px;height:3px;border-radius:2px;background:#7fd4e8;display:inline-block"></i>充电功率</span>' +
      '</div></div>' +
      '<div class="sec" style="margin-top:12px"><div class="sec-title">这 60 秒</div><div class="detail-grid" id="pwMeta">' +
      '<div class="detail-item"><span class="k">当前充电功率</span><span class="v" data-pwm="pin">—</span></div>' +
      '<div class="detail-item"><span class="k">峰值</span><span class="v" data-pwm="max">—</span></div>' +
      '<div class="detail-item"><span class="k">平均</span><span class="v" data-pwm="avg">—</span></div>' +
      '<div class="detail-item"><span class="k">采样</span><span class="v">0.5<small>秒</small></span></div>' +
      '</div></div>' +
      '<div class="note">只统计真正充进电池的功率（充电口电压×电流）。没有充电时曲线会冻结，不会往左推空数据。</div>';
  }

  function openChartPanel() {
    openSheet('chart', '功率曲线', '最近 60 秒 · 0.5 秒一采样', chartPanelHTML(), '<button id="chartClose" class="btn btn-primary">完成</button>', function (el) {
      var b = el.querySelector('#chartClose'); if (b) { b.onclick = closeAll; }
      setTimeout(function () { drawPwChart(); updateChartMeta(); }, 30);
    });
  }

  function updateChartMeta() {
    var off = isDischarging();
    var card = $('pwCard');
    var empty = $('chartEmpty');
    if (card) { card.hidden = off; }
    if (empty) { empty.hidden = !off; }
    var meta = $('pwMeta');
    if (!meta) { return; }
    var lastP = pwHist.length ? pwHist[pwHist.length - 1] : null;
    var max = 0, sum = 0;
    for (var i = 0; i < pwHist.length; i++) {
      if (pwHist[i].pw > max) { max = pwHist[i].pw; }
      sum += pwHist[i].pw;
    }
    var avg = pwHist.length ? sum / pwHist.length : 0;
    var a = meta.querySelector('[data-pwm="pin"]');
    var c = meta.querySelector('[data-pwm="max"]');
    var g = meta.querySelector('[data-pwm="avg"]');
    if (a) {
      var srcTxt = (chgPowerSrc(last || {}) === 'bat') ? '<small style="color:var(--warn)">≈</small>' : '';
      a.innerHTML = lastP ? f1(lastP.pw) + '<small>W</small>' + srcTxt : '—';
    }
    if (c) { c.innerHTML = max > 0 ? f1(max) + '<small>W</small>' : '—'; }
    if (g) { g.innerHTML = avg > 0 ? f1(avg) + '<small>W</small>' : '—'; }
  }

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
    }
    var ctx = cx0;
    if (!ctx) { return; }
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, w, h);

    if (isDischarging()) { return; }

    var tt = (Date.now() % 600000) / 1000;

    var padL = 34, padR = 10, padT = 12, padB = 22;
    var iw = Math.max(10, w - padL - padR);
    var ih = Math.max(10, h - padT - padB);

    var maxV = 60;
    for (var i = 0; i < pwHist.length; i++) {
      if (pwHist[i].pw > maxV) { maxV = pwHist[i].pw; }
    }
    maxV = Math.ceil(maxV / 20) * 20;
    if (maxV < 40) { maxV = 40; }

    ctx.font = '10px -apple-system,BlinkMacSystemFont,"PingFang SC",sans-serif';
    ctx.textBaseline = 'middle';
    for (var g = 0; g <= 4; g++) {
      var y = padT + ih * g / 4;
      ctx.strokeStyle = 'rgba(242,193,78,' + (g === 0 ? 0.26 : 0.12) + ')';
      ctx.lineWidth = 1;
      ctx.beginPath();
      ctx.moveTo(padL, y);
      ctx.lineTo(padL + iw, y);
      ctx.stroke();
      ctx.fillStyle = '#93a6cf';
      ctx.textAlign = 'right';
      ctx.fillText(String(Math.round(maxV * (1 - g / 4))), padL - 6, y);
    }

    if (!pwHist.length) {
      ctx.fillStyle = '#93a6cf';
      ctx.textAlign = 'center';
      ctx.font = '12px -apple-system,BlinkMacSystemFont,"PingFang SC",sans-serif';
      ctx.fillText('插上充电器，曲线就会长出来', padL + iw / 2, padT + ih / 2);
      return;
    }

    /* 采样点固定占 120 格（60 秒），从右往左长：点太少了也不拉伸，
       否则充了几秒的样子看起来像「曲线已经满了」 */
    function xAt(i) { return padL + iw * i / Math.max(1, PW_MAX - 1); }
    function yAt(v) { return padT + ih * (1 - Math.max(0, Math.min(maxV, v)) / maxV); }

    function pathOf(key, from, to) {
      ctx.beginPath();
      for (var i = from; i <= to; i++) {
        var x = xAt(i);
        var y = yAt(pwHist[i][key]);
        if (i === from) { ctx.moveTo(x, y); } else { ctx.lineTo(x, y); }
      }
    }
    function areaOf(key) {
      ctx.beginPath();
      ctx.moveTo(xAt(0), yAt(pwHist[0][key]));
      for (var i = 1; i < pwHist.length; i++) { ctx.lineTo(xAt(i), yAt(pwHist[i][key])); }
      ctx.lineTo(xAt(pwHist.length - 1), padT + ih);
      ctx.lineTo(xAt(0), padT + ih);
      ctx.closePath();
    }
    function lineOf(key, color, width) {
      pathOf(key, 0, pwHist.length - 1);
      ctx.setLineDash([]);
      ctx.lineWidth = width;
      ctx.lineJoin = 'round';
      ctx.lineCap = 'round';
      ctx.strokeStyle = color;
      ctx.stroke();
    }

    /* 整机功率：金 → 湖蓝 → 鸢尾紫，横向随呼吸缓缓流动的区域 */
    areaOf('pw');
    var gx = ctx.createLinearGradient(padL, 0, padL + iw, 0);
    var ph = (Math.sin(tt * 0.6) + 1) / 2;
    gx.addColorStop(0, 'rgba(127,212,232,0.05)');
    gx.addColorStop(0.25 + ph * 0.25, 'rgba(127,212,232,0.22)');
    gx.addColorStop(0.75 + ph * 0.12, 'rgba(242,193,78,0.10)');
    gx.addColorStop(1, 'rgba(157,140,240,0.04)');
    ctx.fillStyle = gx;
    ctx.fill();

    /* 充电功率：只画一条线（青色），带呼吸光晕 */
    ctx.globalAlpha = 0.60 + 0.30 * ph;
    lineOf('pw', 'rgba(127,212,232,0.95)', 2.4);
    ctx.globalAlpha = 1;

    var lastIdx = pwHist.length - 1;

    /* 当前点：外扩呼吸光圈，暗示「还在长」 */
    var pulse = 1 + 0.35 * Math.sin(tt * 3.2);
    var px = xAt(lastIdx);
    var py = yAt(pwHist[lastIdx].pw);
    ctx.beginPath();
    ctx.arc(px, py, 6.5 * pulse, 0, Math.PI * 2);
    ctx.fillStyle = 'rgba(247,240,218,0.10)';
    ctx.fill();
    ctx.beginPath();
    ctx.arc(px, py, 3, 0, Math.PI * 2);
    ctx.fillStyle = '#fff6dd';
    ctx.fill();
    ctx.lineWidth = 2;
    ctx.strokeStyle = '#7fd4e8';
    ctx.stroke();

    /* 右边「现在」处的竖向扫描线 */
    ctx.globalAlpha = 0.25;
    ctx.strokeStyle = '#f2c14e';
    ctx.lineWidth = 1;
    ctx.beginPath();
    ctx.moveTo(padL + iw, padT);
    ctx.lineTo(padL + iw, padT + ih);
    ctx.stroke();
    ctx.globalAlpha = 1;

    ctx.fillStyle = '#93a6cf';
    ctx.font = '10px -apple-system,BlinkMacSystemFont,"PingFang SC",sans-serif';
    ctx.textAlign = 'left';
    ctx.fillText('−60s', padL, h - 8);
    ctx.textAlign = 'right';
    ctx.fillText('现在', padL + iw, h - 8);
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
      toolRow('params', '调', '高级参数', '停充温度、功率、电流、延迟', '') +
      '<div class="sec-title" style="margin-top:14px">查看</div>' +
      toolRow('device', '机', '设备信息', '型号、平台、SoC、温控档', '') +
      toolRow('log', '志', '运行日志', '最近 200 行，0.5 秒刷新', '') +
      toolRow('update', '↻', '检查更新', '对接 GitHub 仓库 · 当前 ' + APP_VER, '') +
      toolRow('about', 'i', '关于', APP_FULL + ' · ' + APP_VER, '') +
      '</div>';
    var foot = '<button id="toolsRelease" class="btn btn-danger">一键交还手机</button>' +
      '<button id="toolsDone2" class="btn btn-ghost">完成</button>';
    openSheet('tools', '高级工具', '守护 · 风扇 · 日志 · 交还', body, foot, function (el) {
      el.querySelectorAll('[data-tool]').forEach(function (row) {
        row.addEventListener('click', function () {
          var t = row.getAttribute('data-tool');
          if (t === 'daemon') { openDaemonPanel(); }
          else if (t === 'fan') { openFanPanel(); }
          else if (t === 'params') { openParams(); }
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
  }

  function openDaemonPanel() {
    var o = last || {};
    var on = num(o.daemon, 0) === 1;
    var body = '<div class="sec"><div class="bigval" style="padding-top:0"><b style="font-size:34px">' + (on ? '运行中' : '已停止') + '</b>' +
      '<span>保护进程负责读温度、限功率、到线停充</span></div>' +
      '<div class="detail-grid">' +
      '<div class="detail-item"><span class="k">当前状态</span><span class="v">' + (on ? '正常守护' : '没有保护') + '</span></div>' +
      '<div class="detail-item"><span class="k">硬停温度</span><span class="v">' + tempC(o.hardT) + '<small>℃</small></span></div>' +
      '<div class="detail-item"><span class="k">真实电池温度</span><span class="v">' + tempC(o.realTemp) + '<small>℃</small></span></div>' +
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
    var ok = num(o.fanOk, 0) === 1;
    var body = '<div class="sec"><div class="bigval" style="padding-top:0"><b style="font-size:34px">' + (ok ? '可用' : '不可用') + '</b>' +
      '<span>风扇增强会让散热更快，但可能更吵、更费电</span></div>' +
      (ok ? '<div class="note">有些机器风扇节点是只读的，打开没反应就是内核没给权限，不是模块坏了。</div>' :
        '<div class="note warn">这台机器没检测到可控风扇节点。散热靠系统温控就够了，不用强行开。</div>') + '</div>';
    var foot = '<button id="fanOn" class="btn btn-primary"' + (!ok ? ' disabled' : '') + '>打开风扇</button>' +
      '<button id="fanOff" class="btn btn-ghost"' + (!ok ? ' disabled' : '') + '>交给系统</button>';
    openSheet('fan', '风扇增强', ok ? '本机支持' : '本机不支持', body, foot, function (el) {
      var a = el.querySelector('#fanOn');
      if (a) { a.onclick = function () { fanCtl('on'); }; }
      var b = el.querySelector('#fanOff');
      if (b) { b.onclick = function () { fanCtl('auto'); }; }
    });
  }

  function fanCtl(v) {
    call({ act: 'fan', v: v }).then(function (o) {
      if (!o || o.ok !== 1) { throw new Error((o && o.msg) || '操作失败'); }
      toast(v === 'on' ? '风扇已打开' : '风扇已交给系统');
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
    var body = '<div class="sec"><div class="sec-title">运行日志 · 0.5 秒刷新</div>' +
      '<pre id="logBox" class="logbox">读取中…</pre>' +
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
  function openUpdatePanel() {
    var body = '<div class="sec">' +
      '<div class="bigval" style="padding-top:0"><b style="font-size:26px">' + APP_VER + '</b>' +
      '<span>当前安装的版本</span></div>' +
      '<div id="updBox" class="note" style="margin-top:10px">点下面「检查更新」，去仓库看看有没有新版本。</div>' +
      '<div class="note" style="margin-top:8px">仓库：github.com/aa1702501963-debug/iQOO-gt</div></div>';
    var foot = '<button id="updCheck" class="btn btn-primary">检查更新</button>' +
      '<button id="updDone" class="btn btn-ghost">完成</button>';
    openSheet('update', '检查更新', '对接 GitHub 仓库', body, foot, function (el) {
      var c = el.querySelector('#updCheck');
      if (c) {
        c.onclick = function () { checkUpdate(el.querySelector('#updBox'), c); };
      }
      var d = el.querySelector('#updDone');
      if (d) { d.onclick = closeAll; }
    });
  }

  function checkUpdate(box, btn) {
    if (box) { box.innerHTML = '正在连接仓库…'; }
    if (btn) { btn.disabled = true; }
    call({ act: 'update' }).then(function (o) {
      if (!o) { throw new Error('没有返回'); }
      if (o.ok !== 1) { throw new Error((o && o.msg) || '检查失败'); }
      var cur = escapeHtml(txt(o.current, APP_VER));
      if (num(o.hasUpdate, 0) === 1) {
        var log = txt(o.changelog, '');
        var url = txt(o.url, '');
        if (box) {
          box.innerHTML = '<b style="color:#0a7d55">发现新版本 ' + escapeHtml(txt(o.latest, '')) + '</b><br>' +
            '<span class="tiny">当前 ' + cur + '</span>' +
            (log ? '<br><span class="tiny">更新内容：' + escapeHtml(log) + '</span>' : '') +
            (url ? '<br><a href="' + escapeHtml(url) + '" target="_blank" rel="noopener" ' +
              'style="display:inline-block;margin-top:8px;color:#1a6cf0;font-weight:600;text-decoration:underline">打开下载页</a>' : '');
        }
      } else if (box) {
        box.innerHTML = '<b style="color:#0a7d55">已经是最新版本</b><br><span class="tiny">当前 ' + cur + '</span>';
      }
    }).catch(function (e) {
      if (box) {
        box.innerHTML = '<b style="color:#c0392b">检查失败</b><br><span class="tiny">' +
          escapeHtml(e.message || String(e)) + '</span>';
      }
    }).then(function () {
      if (btn) { btn.disabled = false; }
    });
  }

  function openAbout() {
    var body = '<div class="sec"><div class="devhead"><div><h2>' + APP_FULL + '</h2><p>' + APP_VER + ' · 作者 雪花</p></div><span class="badge">KernelSU</span></div>' +
      '<div class="note">这是一个运行在 KernelSU / APatch 里的充电管理模块：按温度限制功率、到线停充、可选的温度伪装，以及一个不用装 App 的 WebUI。</div>' +
      '<div class="note" style="margin-top:8px">温度伪装只改「系统读到的值」，真实温度仍用于保护；不要把目标温度设得比真实温度低太多。</div>' +
      '<div class="note" style="margin-top:8px">项目地址：github.com/aa1702501963-debug/iQOO-gt，有新版本可以直接在仓库下载覆盖安装。</div></div>';
    openSheet('about', '关于', APP_VER, body,
      '<button id="aboutUpd" class="btn btn-ghost">检查更新</button>' +
      '<button id="aboutDone" class="btn btn-primary">完成</button>', function (el) {
        var b = el.querySelector('#aboutDone'); if (b) { b.onclick = closeAll; }
        var u = el.querySelector('#aboutUpd'); if (u) { u.onclick = openUpdatePanel; }
      });
  }

  function doRelease() {
    if (!window.confirm('确定交还手机？会停止保护进程、关掉温度伪装、还原充电限制。')) { return; }
    toast('正在交还…');
    call({ act: 'release' }).then(function (o) {
      if (!o || o.ok !== 1) { throw new Error((o && o.msg) || '交还失败'); }
      toast('已交还手机，全部干预已停止');
      closeAll();
      return refresh(true, true);
    }).catch(function (e) { toast('交还失败：' + (e.message || e), true); });
  }

  /* ---------------- 首页打开面板 ---------------- */
  function openPanel(name) {
    if (name === 'mode') { openModePanel(); }
    else if (name === 'tp') { openTpPanel(); }
    else if (name === 'chart') { openChartPanel(); }
    else if (name === 'tools') { openToolsPanel(); }
  }

  /* ---------------- 背景音乐 ---------------- */
  var bgmEl = null;
  var bgmBtn = null;
  var bgmWanted = true;
  var bgmBlocked = false;
  var bgmArmed = false;
  var bgmUrl = null;

  function b64ToBlob(b64) {
    var bin = atob(b64);
    var len = bin.length;
    var u8 = new Uint8Array(len);
    for (var i = 0; i < len; i++) { u8[i] = bin.charCodeAt(i); }
    return new Blob([u8], { type: (window.BGM_TYPE || 'audio/mpeg') });
  }

  function bgmPaint() {
    if (!bgmBtn) { return; }
    bgmBtn.className = 'iconbtn bgmbtn';
    if (!bgmWanted) {
      bgmBtn.classList.add('off');
      bgmBtn.title = '背景音乐：关（点一下打开）';
    } else {
      bgmBtn.classList.add('on');
      bgmBtn.title = '背景音乐：开（点一下关闭）';
    }
  }

  function bgmDisarm() {
    if (!bgmArmed) { return; }
    bgmArmed = false;
    document.removeEventListener('touchend', bgmGesture, true);
    document.removeEventListener('click', bgmGesture, true);
    document.removeEventListener('pointerup', bgmGesture, true);
    document.removeEventListener('keydown', bgmGesture, true);
  }

  function bgmGesture() {
    bgmDisarm();
    if (!bgmWanted || !bgmEl) { return; }
    try { bgmEl.muted = false; bgmEl.volume = 0.35; } catch (e) { /* 忽略 */ }
    if (bgmEl.paused) { bgmPlay(); return; }
    // 有的内核/WebView 在取消静音的那一刻会自己暂停一次，这里补一次
    setTimeout(function () {
      if (bgmWanted && bgmEl && bgmEl.paused) { bgmPlay(); }
    }, 140);
  }

  function bgmArm() {
    if (bgmArmed) { return; }
    bgmArmed = true;
    document.addEventListener('touchend', bgmGesture, true);
    document.addEventListener('click', bgmGesture, true);
    document.addEventListener('pointerup', bgmGesture, true);
    document.addEventListener('keydown', bgmGesture, true);
  }

  // 没拿到有声播放许可时：先静音起播（浏览器一定放行），
  // 之后第一次触屏自动恢复音量。界面不提示、不闪橙色、不弹任何“被拦截”。
  function bgmQuiet() {
    if (!bgmEl || !bgmWanted) { return; }
    try {
      bgmEl.muted = true;
      var p = bgmEl.play();
      if (p && typeof p.catch === 'function') {
        p.catch(function () { bgmArm(); });
      }
    } catch (e) { /* 忽略 */ }
    bgmArm();
  }

  function bgmPlay() {
    if (!bgmEl || !bgmWanted) { return; }
    bgmEl.volume = 0.35;
    var p = null;
    try {
      bgmEl.muted = false;
      p = bgmEl.play();
    } catch (e) {
      bgmQuiet();
      return;
    }
    if (p && typeof p.catch === 'function') {
      p.catch(function () { bgmQuiet(); });
    } else if (!p) {
      bgmQuiet();
    }
  }

  function bgmInit() {
    bgmEl = $('bgm');
    bgmBtn = $('btnBgm');
    if (!bgmEl) { return; }
    try {
      var saved = localStorage.getItem('iqoo_bgm');
      if (saved === '0') { bgmWanted = false; }
    } catch (e) { /* 忽略 */ }

    var b64 = '';
    try {
      if (window.BGM_B64) { b64 = window.BGM_B64; }
      else if (window.BGM_CHUNKS && window.BGM_CHUNKS.length) { b64 = window.BGM_CHUNKS.join(''); }
    } catch (e) { b64 = ''; }
    if (b64) {
      try {
        var blob = b64ToBlob(b64);
        bgmUrl = URL.createObjectURL(blob);
        bgmEl.src = bgmUrl;
      } catch (e) {
        bgmEl.src = 'bgm.mp3';
      }
    } else {
      bgmEl.src = 'bgm.mp3';
    }

    bgmEl.addEventListener('playing', function () {
      bgmBlocked = false;
      if (bgmEl.muted) { bgmArm(); } else { bgmDisarm(); }
      bgmPaint();
    });
    bgmEl.addEventListener('pause', function () {
      if (bgmWanted && !document.hidden) { bgmPaint(); }
    });
    bgmEl.addEventListener('error', function () {
      if (bgmEl.src && bgmEl.src.indexOf('bgm.mp3') < 0) {
        try { bgmEl.src = 'bgm.mp3'; bgmPlay(); return; } catch (e) { /* ignore */ }
      }
      bgmBlocked = true; bgmPaint();
    });

    if (bgmBtn) {
      bgmBtn.addEventListener('click', function (e) {
        e.stopPropagation();
        bgmWanted = !bgmWanted;
        try { localStorage.setItem('iqoo_bgm', bgmWanted ? '1' : '0'); } catch (e2) {}
        if (bgmWanted) {
          try { bgmEl.muted = false; } catch (e4) { /* 忽略 */ }
          bgmPlay();
        } else {
          try { bgmEl.pause(); } catch (e3) { /* 忽略 */ }
        }
        bgmPaint();
      });
    }

    bgmPaint();
    setTimeout(bgmPlay, 160);

    document.addEventListener('visibilitychange', function () {
      if (document.hidden) {
        try { bgmEl.pause(); } catch (e) {}
      } else if (bgmWanted) {
        bgmPlay();
      }
    });
  }

  /* ---------------- 启动 ---------------- */
  function start() {
    document.querySelectorAll('.tile').forEach(function (b) {
      b.addEventListener('click', function () { openPanel(b.getAttribute('data-panel')); });
    });
    var qr = $('quickRelease');
    if (qr) { qr.addEventListener('click', doRelease); }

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
      var k = e.key || '';
      if (k === 'Escape' || k === 'Esc' || e.keyCode === 27 || k === 'Backspace' || e.keyCode === 4) {
        e.preventDefault();
        backKey();
      }
    });

    bgmInit();
    refresh(true).catch(function () {});
    loadTp(true).catch(function () {});
    statusTimer = setInterval(function () { refresh(true).catch(function () {}); }, 500);
    window.addEventListener('resize', function () { drawPwChart(); });
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', start);
  } else {
    start();
  }
})();
