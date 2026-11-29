/* =============================================================
 * iQOO GT WebUI 前端（v1.1.0 白色科技风）
 * 作者：雪花
 * 数据全部来自 api.sh → ctl.sh status 的 JSON 快照
 * 原则：字段缺失一律降级显示「—」，绝不白屏
 * ============================================================= */
(function () {
  'use strict';

  var $ = function (id) { return document.getElementById(id); };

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
  var timer = null;
  var pwHist = [];
  var PW_MAX = 120;
  var chargingNow = false;   // 当前是否在充电：没充电时曲线冻结，不再往左推
  var pollBusy = false;      // 上一次状态查询还没回来就不再发，避免慢机器上请求堆积

  /* ---------------- 工具 ---------------- */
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
      bases.push('/data/adb/modules/iqoo_gt');
      bases.push('/data/adb/modules_update/iqoo_gt');
      bases.push('/data/adb/modules/iqoo_gt/webroot/..');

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

  /* ---------------- 平台名称 ---------------- */
  var PLAT_LABEL = {
    qcom: '高通骁龙', mtk: '联发科天玑', exynos: '三星 Exynos',
    kirin: '华为麒麟', unisoc: '紫光展锐',
    unknown: '通用保守', generic: '通用保守'
  };
  var PLAT_CLASS = {
    qcom: 'p-qcom', mtk: 'p-mtk', exynos: 'p-exynos',
    kirin: 'p-kirin', unisoc: 'p-unisoc',
    unknown: 'p-generic', generic: 'p-generic'
  };

  /* ---------------- 设备信息 ---------------- */
  function renderDevice(o) {
    var plat = txt(o.plat, 'unknown');
    var platName = txt(o.platName, PLAT_LABEL[plat] || '未知平台');

    var brand = txt(o.brand, '');
    var model = txt(o.model, '');
    var device = txt(o.device, '');
    var title;
    if (brand && model) { title = brand + ' ' + model; }
    else if (model) { title = model; }
    else if (device) { title = device; }
    else { title = '未知设备'; }

    setText('devName', title);
    setText('devBrand', brand || '未知品牌');
    setText('devDevice', device);
    setText('devSoc', o.socModel);
    setText('devPlat', platName);
    setText('devProfile', o.profile);
    setText('devCode', device);

    var badge = $('platBadge');
    if (badge) {
      badge.textContent = platName;
      badge.className = 'badge badge-plat ' + (PLAT_CLASS[plat] || 'p-generic');
    }

    var a = num(o.profileAdded, 0);
    var u = num(o.profileUpdated, 0);
    var k = num(o.profileKept, 0);
    setText('psAdd', a);
    setText('psUpd', u);
    setText('psKeep', k);

    var note = $('psNote');
    if (note) {
      if (a === 0 && u === 0 && k === 0) {
        note.textContent = '安装时按本机平台自动套用保守参数档。';
      } else {
        note.textContent = '配置档已按本机平台套用：新增 ' + a + ' 项、更新 ' + u + ' 项、保留你自己的 ' + k + ' 项。';
      }
    }

    cls($('capDirect'), 'on', num(o.direct, 0) === 1);
    cls($('capKeep'), 'on', String(o.keepSoc || '').split('/')[0] === '1');
    cls($('capProto'), 'on', num(o.protoMask, 0) > 0);
    cls($('capTemp'), 'on', num(o.realTemp, -1) >= 0);
    cls($('capFan'), 'on', num(o.fanOk, 0) === 1);
  }

  /* ---------------- 功率曲线 ---------------- */
  /* 判断「到底在不在充电」：
     优先看系统状态；状态读不到（Unknown）时用电流/功率兜底，
     避免有的机型 status 恒为 Unknown 导致曲线永远不动。 */
  function isCharging(o) {
    var st = String(o.status || '');
    if (st === 'Charging') { return true; }
    if (st === 'Full' || st === 'Discharging' || st === 'Not charging') { return false; }
    return num(o.ibat, 0) > 100 || num(o.pw, 0) > 0.3;
  }

  function recordPw(o) {
    pwHist.push({ t: Date.now(), pw: num(o.pw, 0), pin: num(o.pwin, 0) });
    while (pwHist.length > PW_MAX) { pwHist.shift(); }
  }

  function niceCeil(v) {
    if (v <= 5) { return 5; }
    var step = v <= 15 ? 5 : v <= 40 ? 10 : v <= 100 ? 20 : 50;
    return Math.ceil(v / step) * step;
  }

  function drawPwChart() {
    var canvas = $('pwChart');
    if (!canvas) { return; }
    var wrap = canvas.parentElement;
    var w = wrap.clientWidth, h = wrap.clientHeight;
    if (w <= 0 || h <= 0) { return; }
    var dpr = window.devicePixelRatio || 1;
    var needW = Math.round(w * dpr), needH = Math.round(h * dpr);
    var ctx = canvas.getContext('2d');
    if (!ctx) { return; }
    /* 每 0.5 秒重建画布会闪、也费电，只在尺寸变化时改一次 */
    if (canvas.width !== needW || canvas.height !== needH) {
      canvas.width = needW;
      canvas.height = needH;
    }
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, w, h);

    var padL = 34, padR = 10, padT = 12, padB = 18;
    var iw = w - padL - padR, ih = h - padT - padB;

    if (!pwHist.length) {
      ctx.fillStyle = '#7e97b6';
      ctx.font = '12px sans-serif';
      ctx.textAlign = 'center';
      ctx.fillText('还没有数据，插上充电器就会自动记录', w / 2, h / 2);
      var m0 = $('pwMeta');
      if (m0) { m0.textContent = '插上充电器后开始记录'; }
      return;
    }

    var maxV = 0, i;
    for (i = 0; i < pwHist.length; i++) {
      if (pwHist[i].pw > maxV) { maxV = pwHist[i].pw; }
      if (pwHist[i].pin > maxV) { maxV = pwHist[i].pin; }
    }
    var yMax = niceCeil(maxV) || 5;
    yMax = Math.ceil(yMax / 5) * 5;   // 让五个刻度都是整数

    ctx.strokeStyle = 'rgba(140,175,220,.38)';
    ctx.fillStyle = '#7e97b6';
    ctx.lineWidth = 1;
    ctx.font = '10px sans-serif';
    var rows = 5, g;
    for (g = 0; g <= rows; g++) {
      var gy = padT + ih - ih * g / rows;
      ctx.beginPath();
      ctx.moveTo(padL, gy);
      ctx.lineTo(w - padR, gy);
      ctx.stroke();
      ctx.textAlign = 'right';
      ctx.textBaseline = 'middle';
      ctx.fillText(Math.round(yMax * g / rows) + '', padL - 6, gy);
    }

    var n = pwHist.length;
    function xAt(slot) { return padL + iw * slot / (PW_MAX - 1); }
    function yAt(v) { return padT + ih - ih * Math.min(v, yMax) / yMax; }

    /* 功率线下方的渐变填充 */
    var grad = ctx.createLinearGradient(0, padT, 0, padT + ih);
    grad.addColorStop(0, 'rgba(43,127,255,.20)');
    grad.addColorStop(1, 'rgba(43,127,255,0)');
    ctx.beginPath();
    ctx.moveTo(xAt(PW_MAX - n), yAt(pwHist[0].pw));
    for (i = 1; i < n; i++) { ctx.lineTo(xAt(PW_MAX - n + i), yAt(pwHist[i].pw)); }
    ctx.lineTo(xAt(PW_MAX - 1), padT + ih);
    ctx.lineTo(xAt(PW_MAX - n), padT + ih);
    ctx.closePath();
    ctx.fillStyle = grad;
    ctx.fill();

    function line(key, color, width, dash) {
      ctx.strokeStyle = color;
      ctx.lineWidth = width;
      ctx.setLineDash(dash || []);
      ctx.beginPath();
      for (var k = 0; k < n; k++) {
        var px = xAt(PW_MAX - n + k);
        var py = yAt(pwHist[k][key]);
        if (k === 0) { ctx.moveTo(px, py); } else { ctx.lineTo(px, py); }
      }
      ctx.stroke();
      ctx.setLineDash([]);
    }

    line('pin', '#7c5cff', 1.5, [4, 3]);
    line('pw', '#2b7fff', 2.2, []);

    var lastPt = pwHist[n - 1];
    ctx.fillStyle = '#fff';
    ctx.strokeStyle = '#2b7fff';
    ctx.lineWidth = 2.4;
    ctx.beginPath();
    ctx.arc(xAt(PW_MAX - 1), yAt(lastPt.pw), 3.4, 0, Math.PI * 2);
    ctx.fill();
    ctx.stroke();

    function fmt(ts) {
      var d = new Date(ts);
      function p(x) { return (x < 10 ? '0' : '') + x; }
      return p(d.getHours()) + ':' + p(d.getMinutes()) + ':' + p(d.getSeconds());
    }
    ctx.fillStyle = '#7e97b6';
    ctx.font = '10px sans-serif';
    ctx.textBaseline = 'alphabetic';
    ctx.textAlign = 'left';
    ctx.fillText(fmt(pwHist[0].t), padL, h - 5);
    ctx.textAlign = 'right';
    ctx.fillText(fmt(lastPt.t), w - padR, h - 5);

    var meta = $('pwMeta');
    if (meta) {
      var peak = 0;
      for (var q = 0; q < pwHist.length; q++) { if (pwHist[q].pw > peak) { peak = pwHist[q].pw; } }
      meta.textContent = chargingNow
        ? ('现在 ' + lastPt.pw.toFixed(1) + 'W · 最高 ' + peak.toFixed(1) + 'W')
        : '没在充电，曲线已暂停';
    }
  }

  /* ---------------- 实时数值 ---------------- */
  function renderLive(o) {
    var soc = num(o.soc, 0);
    var tRaw = num(o.temp, 0);
    var rTemp = num(o.realTemp, -1);

    var charging = isCharging(o);

    setText('vSoc', num(o.soc, -1) >= 0 ? soc : '—');
    setText('vTemp', tRaw > 0 ? (tRaw / 10).toFixed(1) : '—');
    setText('vPw', num(o.pw, 0).toFixed(1));
    setText('vIbat', num(o.ibat, 0));
    /* 没充电时这两个数其实是放电数据，标题得跟着换，否则会看错 */
    setText('lblPw', charging ? '充电功率' : '放电功率');
    setText('lblIbat', charging ? '充电电流' : '电池电流');
    setText('vVbat', num(o.vbat, 0) > 0 ? ((num(o.vbat, 0) / 1000).toFixed(2) + ' V') : '—');
    var scr = txt(o.screen, '');
    setText('vScr', scr === 'off' ? '熄屏' : scr === 'on' ? '亮屏' : '读不到');

    var upper = txt(o.upper);
    var orig = txt(o.origUpper);
    if (!orig) { setText('vUpper', upper); }
    else { setText('vUpper', upper === orig ? (upper + ' 原厂') : (upper + ' / 原厂 ' + orig)); }
    setText('vRtemp', rTemp >= 0 ? ((rTemp / 10).toFixed(1) + ' ℃') : '不可读');

    var tag = $('statusTag');
    if (tag) {
      var st = txt(o.status, 'Unknown');
      var stName = st === 'Charging' ? '正在充电'
        : st === 'Discharging' ? '正在放电'
        : st === 'Full' ? '已充满'
        : st === 'Not charging' ? '没在充电'
        : (st === 'Unknown' || !st) ? '状态未知'
        : st;
      tag.textContent = stName;
      tag.className = 'tag ' + (st === 'Charging' ? 't-ok'
        : st === 'Discharging' ? 't-mute'
        : st === 'Full' ? 't-warn' : 't-mute');
    }

    var effT = num(o.effTUp, 0), effP = num(o.effPwrCap, 0);
    setText('effT', effT > 0 ? (effT / 10).toFixed(1) : '不限');
    setText('effP', effP > 0 ? effP : '不限');

    setText('dmTxt', num(o.daemon, 0) === 1 ? '运行中' : '没在运行');

    var wasCharging = chargingNow;
    chargingNow = charging;
    if (chargingNow) {
      /* 隔了 15 秒以上才重新插上：上一段是上一次充电的，清掉重新记，
         否则中间拔电的空档会被画成一条“连续充电”的假曲线 */
      if (!wasCharging && pwHist.length &&
          Date.now() - pwHist[pwHist.length - 1].t > 15000) {
        pwHist = [];
      }
      recordPw(o);                      /* 没充电就不加点，曲线保持不动 */
    }
    drawPwChart();
    renderWarns(o, rTemp);
  }

  function renderWarns(o, rTemp) {
    var warns = [];
    if (num(o.tpoffActive, 0) === 1) {
      warns.push('温度伪装开着：系统看到的温度是假的，手机原生高温保护可能失效，别长时间满载。');
    }
    if (num(o.stale, 0) === 1) {
      warns.push('发现有没清干净的接管（保护进程没跑但还在限制充电），建议点「一键交还手机」。');
    }
    if (num(o.daemon, 0) === 0 && num(o.mode, 4) !== 4) {
      warns.push('保护进程没在跑，参数不会被持续维持。');
    }
    if (rTemp >= 0 && num(o.hardT, 0) > 0 && rTemp >= num(o.hardT, 0)) {
      warns.push('电池真实温度已经到最高保护温度，充电正在被压住。');
    }
    /* 只有「模块想停充（direct=1）但节点没真的接管（directReal=0）」才是故障。
       正常充电时 direct/directReal 本来就是 0，旧条件会每充一次电都误报。 */
    if (num(o.mode, 4) !== 4 && num(o.direct, 0) === 1 && num(o.directReal, 0) === 0) {
      warns.push('该停充的时候没停下来，这台机器的停充节点可能不匹配。');
    }

    var box = $('warnBox');
    if (!box) { return; }
    if (warns.length) {
      box.hidden = false;
      box.innerHTML = warns.map(function (w) {
        return '<div class="w"><span class="wi">⚠</span><span>' + escapeHtml(w) + '</span></div>';
      }).join('');
    } else {
      box.hidden = true;
      box.innerHTML = '';
    }
  }

  /* ---------------- 档位 ---------------- */
  function renderModes(o) {
    var m = num(o.mode, 0);
    var btns = document.querySelectorAll('#modes .mode');
    for (var i = 0; i < btns.length; i++) {
      cls(btns[i], 'active', num(btns[i].getAttribute('data-m'), -1) === m);
    }
  }

  /* ---------------- 参数回填 ---------------- */
  function fillParams(o) {
    var map = {
      fHardT: num(o.hardT, 0) / 10,
      fCusTUp: num(o.cusTUp, 0) / 10,
      fCusTDown: num(o.cusTDown, 0) / 10,
      fCusPwr: num(o.cusPwr, 0),
      fMaxFcc: num(o.maxFcc, 0),
      fRamp: num(o.rampStep, 0),
      fSchedOff: num(o.schedOffDelay, 0)
    };
    for (var id in map) {
      if (map.hasOwnProperty(id)) {
        var el = $(id);
        if (el && document.activeElement !== el) {
          el.value = (id === 'fHardT' || id === 'fCusTUp' || id === 'fCusTDown')
            ? map[id].toFixed(1) : String(Math.round(map[id]));
        }
      }
    }
  }

  /* ---------------- 主刷新 ---------------- */
  function refresh(silent, fill) {
    return call({ act: 'status' }).then(function (o) {
      if (!o || o.ok !== 1) { throw new Error((o && o.err) || '后端返回异常'); }
      last = o;
      link(1);
      renderDevice(o);
      renderLive(o);
      renderModes(o);
      /* 只有首次进入、手动刷新、保存后回读才覆盖输入框；
         0.5 秒的自动轮询不碰输入框，否则用户打字会被冲掉 */
      if (fill) { fillParams(o); }
      return o;
    }).catch(function (e) {
      link(0);
      if (!silent) { toast('读取失败：' + e.message, true); }
      throw e;
    });
  }

  /* ---------------- 轻提示 ---------------- */
  var toastTimer = null;
  function toast(msg, isErr) {
    var t = $('toast');
    if (!t) { return; }
    t.textContent = msg;
    t.className = 'toast show' + (isErr ? ' err' : '');
    if (toastTimer) { clearTimeout(toastTimer); }
    toastTimer = setTimeout(function () {
      t.className = 'toast' + (isErr ? ' err' : '');
    }, 2600);
  }

  /* ---------------- 温度伪装面板 ---------------- */
  var TP_ZONES = ['batt', 'cpu', 'gpu', 'ddr', 'cam'];
  var tpLast = null;

  function tpStatusText(z) {
    if (!z) { return '未开启'; }
    if (Number(z.on) !== 1) { return '未开启'; }
    if (z.st === 'ok') {
      return '已生效：' + z.t + '℃（' + z.ok + ' 个温度节点全部校验通过）';
    }
    if (z.st === 'part') {
      return '部分生效：' + z.ok + '/' + z.total + ' 个节点可写，其余内核只读';
    }
    if (z.st === 'ro') {
      return '本机不让改：找到 ' + z.total + ' 个节点都是只读的';
    }
    return '这台机器没找到对应的温度节点';
  }

  function renderTp(data) {
    if (!data || !data.zones) { return; }
    tpLast = data;
    var activeCnt = 0;
    for (var i = 0; i < data.zones.length; i++) {
      var z = data.zones[i];
      var k = z.k;
      var sw = $('tpSw_' + k), rg = $('tpRg_' + k), vl = $('tpVal_' + k), st = $('tpSt_' + k);
      if (sw) { sw.checked = Number(z.on) === 1; }
      if (rg && document.activeElement !== rg) { rg.value = z.t; }
      if (vl) { vl.textContent = z.t; }
      if (st) {
        st.textContent = tpStatusText(z);
        st.className = 'tp-st' + (z.st === 'ok' && Number(z.on) === 1 ? ' ok'
          : z.st === 'part' && Number(z.on) === 1 ? ' part'
          : z.st === 'ro' && Number(z.on) === 1 ? ' ro' : '');
      }
      if (Number(z.on) === 1) { activeCnt++; }
    }
    var sum = $('tpSummary');
    if (sum) {
      if (!activeCnt) {
        sum.textContent = '未开启';
      } else {
        var okCnt = 0;
        for (var j = 0; j < data.zones.length; j++) {
          if (Number(data.zones[j].on) === 1 && data.zones[j].st === 'ok') { okCnt++; }
        }
        if (Number(data.run) !== 1) {
          sum.textContent = '已开 ' + activeCnt + ' 项 · 后台没在跑';
        } else {
          sum.textContent = '已开 ' + activeCnt + ' 项 · ' + okCnt + ' 项完全生效';
        }
      }
    }
  }

  function loadTp() {
    return call({ act: 'tpget' }).then(function (o) {
      if (o && o.zones) { renderTp(o); }
      else if (o && o.err) { toast('读取温度伪装状态失败：' + o.err, true); }
    }).catch(function (e) {
      toast('读取温度伪装状态失败：' + e.message, true);
    });
  }

  var tpTimers = {};
  var tpQueue = [];
  var tpRunning = false;

  function tpPump() {
    if (tpRunning || !tpQueue.length) { return; }
    tpRunning = true;
    var job = tpQueue.shift();
    call(job.p).then(function (o) {
      if (o && o.ok === 1) {
        if (o.data && o.data.zones) { renderTp(o.data); }
        if (!job.quiet) { toast(o.msg || '已处理'); }
      } else {
        toast((o && o.err) || '设置失败', true);
      }
    }).catch(function (e) {
      toast('设置失败：' + e.message, true);
    }).then(function () {
      tpRunning = false;
      tpPump();
    });
  }

  /* 连续点几个开关时排队处理：旧实现遇到上一个请求没回来就直接丢弃，
     会出现“开关是开的、其实没写进去”的假象 */
  function setTp(zone, on, t, quiet) {
    var p = { act: 'tpset', z: zone, on: on };
    if (t !== null && t !== undefined && t !== '') { p.t = t; }
    tpQueue.push({ p: p, quiet: !!quiet });
    tpPump();
  }

  function openSheet() {
    var p = $('tpPanel');
    if (p) { p.hidden = false; }
    /* 面板下面那层不许跟着滑，否则拖滑块会带动整页 */
    document.body.style.overflow = 'hidden';
    loadTp();
  }

  function closeSheet(reload) {
    var p = $('tpPanel');
    if (p) { p.hidden = true; }
    document.body.style.overflow = '';
    if (reload) { loadTp(); }
  }

  function bindTpPanel() {
    var open = $('btnTpPanel');
    if (open) { open.onclick = openSheet; }
    var mask = $('tpPanel');
    if (mask) {
      mask.addEventListener('click', function (e) {
        if (e.target === mask) { closeSheet(false); }
      });
    }
    var close = $('btnTpClose');
    if (close) { close.onclick = function () { closeSheet(false); }; }
    var done = $('btnTpDone');
    if (done) { done.onclick = function () { closeSheet(true); }; }
    var allOff = $('btnTpAllOff');
    if (allOff) {
      allOff.onclick = function () {
        toast('正在全部关闭…');
        call({ act: 'tpalloff' }).then(function (o) {
          if (o && o.data && o.data.zones) { renderTp(o.data); }
          toast((o && o.msg) || '已全部关闭并还原');
        }).catch(function (e) { toast('操作失败：' + e.message, true); });
      };
    }

    TP_ZONES.forEach(function (z) {
      var sw = $('tpSw_' + z), rg = $('tpRg_' + z), vl = $('tpVal_' + z);
      if (sw) {
        sw.onchange = function () {
          setTp(z, sw.checked ? 1 : 0, rg ? rg.value : null);
        };
      }
      if (rg) {
        rg.oninput = function () { if (vl) { vl.textContent = rg.value; } };
        rg.onchange = function () {
          if (tpTimers[z]) { clearTimeout(tpTimers[z]); }
          tpTimers[z] = setTimeout(function () {
            var on = sw && sw.checked ? 1 : 0;
            setTp(z, on, rg.value, true);
          }, 260);
        };
      }
    });
  }

  /* ---------------- 保存参数 ---------------- */
  function readNum(id) {
    var el = $(id);
    if (!el) { return NaN; }
    var v = parseFloat(el.value);
    return isFinite(v) ? v : NaN;
  }

  function saveParams() {
    var hardT = readNum('fHardT');
    var up = readNum('fCusTUp');
    var down = readNum('fCusTDown');
    var pwr = readNum('fCusPwr');
    var fcc = readNum('fMaxFcc');
    var ramp = readNum('fRamp');
    var soff = readNum('fSchedOff');

    if (!isFinite(hardT) || hardT < 30 || hardT > 60) { toast('「最高保护温度」请填 30~60℃', true); return; }
    if (!isFinite(up) || up < 20 || up > 60) { toast('「停充温度」请填 20~60℃', true); return; }
    if (!isFinite(down) || down < 20 || down > 59) { toast('「恢复充电温度」请填 20~59℃', true); return; }
    if (down > up - 2) { toast('「恢复充电温度」要比「停充温度」低 2℃ 以上', true); return; }
    if (!isFinite(pwr) || pwr < 0 || pwr > 150) { toast('「充电功率上限」请填 0~150W', true); return; }
    if (!isFinite(fcc) || fcc < 500 || fcc > 20000) { toast('「最大充电电流」请填 500~20000mA', true); return; }
    if (!isFinite(ramp) || ramp < 0 || ramp > 2000) { toast('「电流爬升速度」请填 0~2000mA', true); return; }
    if (!isFinite(soff) || soff < 0 || soff > 600) { toast('「熄屏后多久切省电」请填 0~600 秒', true); return; }

    var btn = $('btnSaveP');
    if (btn) { btn.disabled = true; }

    call({
      act: 'setall',
      HARD_T: Math.round(hardT * 10),
      CUS_T_UP: Math.round(up * 10),
      CUS_T_DOWN: Math.round(down * 10),
      CUS_PWR_W: Math.round(pwr),
      MAX_FCC: Math.round(fcc),
      RAMP_STEP_MA: Math.round(ramp),
      SCHED_OFF_DELAY: Math.round(soff)
    }).then(function (o) {
      if (o && o.ok === 1) {
        toast(withMsg('已保存，正在生效', o));
        setTimeout(function () { refresh(true, true).catch(function () {}); }, 1200);
      } else {
        toast((o && o.err) || '保存失败', true);
      }
    }).catch(function (e) {
      toast('保存失败：' + e.message, true);
    }).then(function () {
      if (btn) { btn.disabled = false; }
    });
  }

  /* ---------------- 事件绑定 ---------------- */
  function bind() {
    var rf = $('btnRefresh');
    if (rf) { rf.onclick = function () { refresh(false, true).catch(function () {}); }; }

    var modes = document.querySelectorAll('#modes .mode');
    for (var i = 0; i < modes.length; i++) {
      (function (btn) {
        btn.onclick = function () {
          var m = btn.getAttribute('data-m');
          call({ act: 'mode', v: m }).then(function (o) {
            toast(o.ok === 1 ? withMsg('已切换', o) : (o.err || '切换失败'), o.ok !== 1);
            return refresh(true);
          }).catch(function (e) { toast(e.message, true); });
        };
      })(modes[i]);
    }

    var save = $('btnSaveP');
    if (save) { save.onclick = saveParams; }
    var reset = $('btnResetP');
    if (reset) { reset.onclick = function () { if (last) { fillParams(last); toast('已恢复成当前生效值'); } }; }

    var dmOn = $('btnDmOn');
    if (dmOn) {
      dmOn.onclick = function () {
        call({ act: 'daemon', v: 'start' }).then(function (o) {
          toast(o.ok === 1 ? withMsg('保护进程已开启', o) : (o.err || '开启失败'), o.ok !== 1);
          return refresh(true);
        }).catch(function (e) { toast(e.message, true); });
      };
    }
    var dmOff = $('btnDmOff');
    if (dmOff) {
      dmOff.onclick = function () {
        call({ act: 'daemon', v: 'stop' }).then(function (o) {
          toast(o.ok === 1 ? withMsg('保护进程已关闭', o) : (o.err || '关闭失败'), o.ok !== 1);
          return refresh(true);
        }).catch(function (e) { toast(e.message, true); });
      };
    }

    var fOn = $('btnFanOn');
    if (fOn) {
      fOn.onclick = function () {
        call({ act: 'fan', v: 'on' }).then(function (o) {
          toast(o.ok === 1 ? withMsg('风扇增强已开启', o) : (o.err || '失败'), o.ok !== 1);
          return refresh(true);
        }).catch(function (e) { toast(e.message, true); });
      };
    }
    var fOff = $('btnFanOff');
    if (fOff) {
      fOff.onclick = function () {
        call({ act: 'fan', v: 'off' }).then(function (o) {
          toast(o.ok === 1 ? withMsg('风扇增强已关闭', o) : (o.err || '失败'), o.ok !== 1);
          return refresh(true);
        }).catch(function (e) { toast(e.message, true); });
      };
    }

    var rel = $('btnRelease');
    if (rel) {
      rel.onclick = function () {
        if (!confirm('会停止保护进程、放开所有限制，把充电完全交还给手机。\n确定吗？')) { return; }
        rel.disabled = true;
        call({ act: 'release' }).then(function (o) {
          toast(o.ok === 1 ? withMsg('已交还手机', o) : (o.err || '失败'), o.ok !== 1);
          return refresh(true);
        }).catch(function (e) {
          toast(e.message, true);
        }).then(function () { rel.disabled = false; });
      };
    }

    var bl = $('btnLog');
    if (bl) {
      bl.onclick = function () {
        bl.disabled = true;
        call({ act: 'log', n: 200 }).then(function (o) {
          var box = $('logBox');
          if (!box) { return; }
          if (o && o.ok === 1) {
            box.textContent = (o.data && String(o.data).length) ? o.data : '（暂无记录）';
            box.scrollTop = box.scrollHeight;
          } else {
            box.textContent = '读取失败：' + ((o && o.err) || '未知错误');
          }
        }).catch(function (e) {
          var box = $('logBox');
          if (box) { box.textContent = '读取失败：' + e.message; }
        }).then(function () { bl.disabled = false; });
      };
    }

    var blc = $('btnLogClear');
    if (blc) {
      blc.onclick = function () {
        if (!confirm('清空全部运行日志？')) { return; }
        call({ act: 'logclear' }).then(function (o) {
          var box = $('logBox');
          if (box) { box.textContent = '日志已清空'; }
          toast((o && o.msg) || '日志已清空');
        }).catch(function (e) { toast('清空失败：' + e.message, true); });
      };
    }

    bindTpPanel();
  }

  /* ---------------- 背景音乐 ---------------- */
  var bgmEl = null, bgmBtn = null;
  var bgmWanted = true;          // 用户想不想要（记在 localStorage）
  var bgmArmed = false;          // 是否在等第一次点击解锁自动播放
  var bgmPausedByHide = false;
  var bgmArmHandlers = [];
  var bgmHinted = false;

  function bgmHint() {
    if (bgmHinted) { return; }
    bgmHinted = true;
    try { toast('浏览器不让自动播放，点一下屏幕就有音乐了'); } catch (e) {}
  }

  function bgmPaint() {
    if (!bgmBtn) { return; }
    bgmBtn.classList.toggle('on', bgmWanted);
    bgmBtn.classList.toggle('off', !bgmWanted);
    bgmBtn.title = '背景音乐：' + (bgmWanted ? '开' : '关');
  }

  function bgmTry() {
    if (!bgmEl || !bgmWanted) { return; }
    try {
      bgmEl.volume = 0.35;
      var p = bgmEl.play();
      if (p && typeof p.catch === 'function') {
        /* 浏览器/WebView 拦截有声自动播放：挂一次手势监听，用户第一次点屏幕就响 */
        p.catch(function () { bgmHint(); bgmArm(); });
      }
    } catch (e) {
      bgmHint();
      bgmArm();
    }
  }

  function bgmDisarm() {
    for (var i = 0; i < bgmArmHandlers.length; i++) {
      document.removeEventListener(bgmArmHandlers[i][0], bgmArmHandlers[i][1], true);
    }
    bgmArmHandlers = [];
    bgmArmed = false;
  }

  function bgmArm() {
    if (bgmArmed) { return; }
    bgmArmed = true;
    var h = function () { bgmDisarm(); bgmTry(); };
    var evs = ['pointerdown', 'touchstart', 'click', 'keydown'];
    for (var i = 0; i < evs.length; i++) {
      document.addEventListener(evs[i], h, true);
      bgmArmHandlers.push([evs[i], h]);
    }
  }

  function bgmInit() {
    bgmEl = $('bgm');
    bgmBtn = $('btnBgm');
    try {
      if (localStorage.getItem('iqoo_bgm') === 'off') { bgmWanted = false; }
    } catch (e) { /* 读不到就按默认开 */ }
    bgmPaint();

    if (bgmBtn) {
      bgmBtn.onclick = function () {
        bgmWanted = !bgmWanted;
        try { localStorage.setItem('iqoo_bgm', bgmWanted ? 'on' : 'off'); } catch (e) {}
        bgmPaint();
        if (bgmWanted) { bgmTry(); } else if (bgmEl) { bgmEl.pause(); }
      };
    }

    if (!bgmEl) { return; }
    bgmEl.volume = 0.35;
    bgmEl.addEventListener('canplay', function () { bgmTry(); });
    bgmTry();

    /* 切到后台先停，回来再续，别在后台一直响 */
    document.addEventListener('visibilitychange', function () {
      if (document.hidden) {
        if (bgmEl && !bgmEl.paused) { bgmPausedByHide = true; bgmEl.pause(); }
      } else if (bgmPausedByHide && bgmWanted) {
        bgmPausedByHide = false;
        bgmTry();
      }
    });
  }

  /* ---------------- 背景粒子流 ---------------- */
  function initFx() {
    var c = $('fx');
    if (!c) { return; }
    var ctx = c.getContext('2d');
    var w = 0, h = 0, dpr = 1;
    var pts = [];
    var N = 46;
    var raf = null;

    function resize() {
      dpr = window.devicePixelRatio || 1;
      w = window.innerWidth;
      h = window.innerHeight;
      c.width = Math.round(w * dpr);
      c.height = Math.round(h * dpr);
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    }

    function seed() {
      pts = [];
      for (var i = 0; i < N; i++) {
        pts.push({
          x: Math.random() * w,
          y: Math.random() * h,
          vx: (Math.random() - 0.5) * 0.26,
          vy: (Math.random() - 0.5) * 0.26,
          r: 1 + Math.random() * 1.6
        });
      }
    }

    function step() {
      ctx.clearRect(0, 0, w, h);
      var i, j, a, b, dx, dy, d;
      for (i = 0; i < pts.length; i++) {
        a = pts[i];
        a.x += a.vx; a.y += a.vy;
        if (a.x < -20) { a.x = w + 20; }
        if (a.x > w + 20) { a.x = -20; }
        if (a.y < -20) { a.y = h + 20; }
        if (a.y > h + 20) { a.y = -20; }
      }
      for (i = 0; i < pts.length; i++) {
        a = pts[i];
        for (j = i + 1; j < pts.length; j++) {
          b = pts[j];
          dx = a.x - b.x; dy = a.y - b.y;
          d = dx * dx + dy * dy;
          if (d < 12100) {
            ctx.strokeStyle = 'rgba(43,127,255,' + (0.14 * (1 - d / 12100)).toFixed(3) + ')';
            ctx.lineWidth = 1;
            ctx.beginPath();
            ctx.moveTo(a.x, a.y);
            ctx.lineTo(b.x, b.y);
            ctx.stroke();
          }
        }
      }
      for (i = 0; i < pts.length; i++) {
        a = pts[i];
        var g = ctx.createRadialGradient(a.x, a.y, 0, a.x, a.y, a.r * 3.4);
        g.addColorStop(0, 'rgba(43,127,255,.65)');
        g.addColorStop(1, 'rgba(0,200,255,0)');
        ctx.fillStyle = g;
        ctx.beginPath();
        ctx.arc(a.x, a.y, a.r * 3.4, 0, Math.PI * 2);
        ctx.fill();
      }
      raf = requestAnimationFrame(step);
    }

    var reduce = false;
    try {
      reduce = window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches;
    } catch (e) { reduce = false; }
    if (reduce) { c.style.display = 'none'; return; }

    resize();
    seed();
    step();

    window.addEventListener('resize', function () { resize(); seed(); });

    document.addEventListener('visibilitychange', function () {
      if (document.hidden) {
        if (raf) { cancelAnimationFrame(raf); raf = null; }
      } else if (!raf) {
        step();
      }
    });
  }

  /* ---------------- 启动 ---------------- */
  function start() {
    link(2);
    bind();
    bgmInit();
    initFx();
    refresh(true, true).catch(function () {});
    loadTp();

    timer = setInterval(function () {
      if (document.hidden || pollBusy) { return; }
      pollBusy = true;
      refresh(true).catch(function () {}).then(function () { pollBusy = false; });
    }, 500);

    window.addEventListener('resize', function () { drawPwChart(); });

    document.addEventListener('visibilitychange', function () {
      if (!document.hidden) { refresh(true).catch(function () {}); }
    });
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', start);
  } else {
    start();
  }
})();
