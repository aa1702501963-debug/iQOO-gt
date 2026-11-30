#!/system/bin/sh
# ============================================================
#  Vivo iQOO充电管理、温度伪装 —— 开机启动脚本（KernelSU / Magisk service 阶段）
#  作者：雪花
#  ------------------------------------------------------------
#  ★ 注意：本脚本在 late_start service 阶段运行，
#    不能有任何前台输出挂住管道（否则管理器会卡住），
#    所以启动守护进程时必须 setsid + 完全脱离 stdio。
# ============================================================
MODDIR=${0%/*}
STATE=/data/adb/iqoo_gt.state
CONF=/data/adb/iqoo_gt.conf
NODES=/data/adb/iqoo_gt.nodes
LOG=/data/adb/iqoo_gt.log

# 兼容：万一 MODDIR 解析异常
[ -f "$MODDIR/module.prop" ] || MODDIR=/data/adb/modules/iqoo_gt

# ---------------- 日志 ----------------
log() {
    echo "$(date '+%H:%M:%S') $*" >> "$LOG" 2>/dev/null
    _lsz=$(wc -c < "$LOG" 2>/dev/null)
    if [ "${_lsz:-0}" -gt 65536 ]; then
        tail -n 300 "$LOG" > "$LOG.tmp" 2>/dev/null && mv -f "$LOG.tmp" "$LOG" 2>/dev/null
    fi
}

log "模块开机启动"

# ---------------- 单实例保护 ----------------
# 若已有 daemon.sh 在跑，直接退出（避免重复启动抢节点）
_pid_old=$(cat /data/adb/iqoo_gt.pid 2>/dev/null)
if [ -n "$_pid_old" ] && [ -d "/proc/$_pid_old" ]; then
    _cmd=$(tr '\0' ' ' < "/proc/$_pid_old/cmdline" 2>/dev/null)
    case "$_cmd" in
        *daemon.sh*)
            log "保护已经在运行，这次不重复启动"
            exit 0
            ;;
    esac
fi

# ---------------- nodes 校验 ----------------
# 每行必须是 KEY=VALUE：KEY 在白名单内；路径类的值只能是 /sys/ 下、字符集 [A-Za-z0-9_/.-]、且不含 ..
# 任何一行不合规就整体挪开退回默认，防止把任意文件当节点写（守护以 root 运行）。
if [ -f "$NODES" ]; then
    _bad=0
    while IFS= read -r _l || [ -n "$_l" ]; do
        case "$_l" in ''|'#'*) continue ;; esac
        case "$_l" in *=*) ;; *) _bad=1; break ;; esac
        _k=${_l%%=*}; _v=${_l#*=}
        case "$_k" in
            VOT|DCHG|KEEPSOC|BAT|USB|CMS|VFCS|PROTO|PWR|CHG_OFF)
                case "$_v" in /sys/*) ;; *) _bad=1; break ;; esac
                case "$_v" in *[!A-Za-z0-9_/.-]*|*..*) _bad=1; break ;; esac ;;
            PWR_UNIT)
                case "$_v" in ma|ua|100ma) ;; *) _bad=1; break ;; esac ;;
            CHG_OFF_VAL|CHG_ON_VAL)
                case "$_v" in ''|*[!0-9]*) _bad=1; break ;; esac ;;
            *) _bad=1; break ;;
        esac
    done < "$NODES"
    if [ "$_bad" = "1" ]; then
        mv -f "$NODES" "$NODES.bak" 2>/dev/null
        log "充电节点配置有问题，已自动重新识别"
    fi
fi

# ---------------- 平台补测（仅当 state 里没有记录时） ----------------
# ★ 不在 service 阶段跑 apply_profile：那会改用户配置。
#   只在缺 PLAT 时补写一次平台信息，供 UI / ctl 显示。
_have_plat=$(sed -n 's/^PLAT=//p' "$STATE" 2>/dev/null | head -n1)
if [ -z "$_have_plat" ] && [ -f "$MODDIR/profiles/detect.sh" ]; then
    (
        . "$MODDIR/profiles/detect.sh"
        export STATE
        detect_platform
        {
            echo "PLAT=$PLAT"
            echo "PLAT_NAME=$PLAT_NAME"
            echo "SOC_MODEL=$SOC_MODEL"
            echo "BRAND=$BRAND"
            echo "MODEL=$MODEL"
            echo "DEVICE=$DEVICE"
            echo "PROFILE=$PLAT"
        } >> "$STATE" 2>/dev/null
        log "已识别手机：$PLAT_NAME / $SOC_MODEL"
    )
fi

# ---------------- 等待电池节点就绪 ----------------
# 最多等 60 秒；超时也继续（守护进程内部会自己重试）
_i=0
while [ "$_i" -lt 60 ]; do
    [ -r /sys/class/power_supply/battery/capacity ] && break
    sleep 1
    _i=$((_i + 1))
done
[ "$_i" -ge 60 ] && log "等电池信息超时，先继续启动"

# ---------------- debugfs（vivo votable 需要） ----------------
# 旧版只有「votable 目录已存在」才去挂载 ⇒ debugfs 没挂时永远不会挂（先有鸡还是先有蛋）。
# 现在：只要 VOT 默认/配置位于 /sys/kernel/debug 下，就先确保 debugfs 已挂载，再等目录出现。
_vot=$(sed -n 's/^VOT=//p' "$NODES" 2>/dev/null | head -n1)
[ -n "$_vot" ] || _vot=/sys/kernel/debug/pmic-votable
case "$_vot" in
    /sys/kernel/debug*)
        _j=0
        while [ "$_j" -lt 30 ]; do
            grep -q " /sys/kernel/debug " /proc/mounts 2>/dev/null || \
                mount -t debugfs none /sys/kernel/debug 2>/dev/null
            [ -d "$_vot" ] && break
            # 挂载成功但目录始终不存在 ⇒ 不是 vivo votable 机型，别空等 30 秒
            if [ "$_j" -ge 5 ] && grep -q " /sys/kernel/debug " /proc/mounts 2>/dev/null; then break; fi
            sleep 1
            _j=$((_j + 1))
        done
        if [ -d "$_vot" ]; then log "已找到充电控制通道"; else log "没找到充电控制通道（非 vivo 手机正常）"; fi
        ;;
esac

# ---------------- 启动守护进程 ----------------
cd "$MODDIR" 2>/dev/null
if [ -f "$MODDIR/daemon.sh" ]; then
    # ★ 必须完全脱离 stdio，否则 service 阶段等管道关闭会卡死
    setsid sh "$MODDIR/daemon.sh" >/dev/null 2>&1 &
    sleep 1
    _pid=$(cat /data/adb/iqoo_gt.pid 2>/dev/null)
    log "保护已启动"
else
    log "启动失败：保护程序缺失"
fi

# 增强层：即使用户当前是「交给手机」档（守护没开），
# 上次手动开过的温度伪装/风扇也要在开机后恢复，否则重启就静默失效
if [ -f "$MODDIR/ext/enhance.sh" ]; then
    setsid sh "$MODDIR/ext/enhance.sh" start >/dev/null 2>&1 &
fi

# 充电定时：手机重启后如果还没到点，继续计时；已经到点的由 run 立刻执行停充
if [ -f "$MODDIR/ext/timer.sh" ] && [ -f "$STATE" ]; then
    _tmr_on=$(sed -n 's/^TIMER_ON=//p' "$STATE" 2>/dev/null | head -n1)
    if [ "$_tmr_on" = "1" ]; then
        setsid sh "$MODDIR/ext/timer.sh" resume >/dev/null 2>&1 &
        log "充电定时：已恢复未到点的计时"
    fi
fi

log "开机启动完成"
exit 0
