#!/system/bin/sh
# ============================================================
#  Vivo iQOO充电管理、温度伪装  —— ext 增强层调度器
#  作者：雪花
#  ------------------------------------------------------------
#  把可选增强组件（风扇 / 温度伪装）接入本模块，全部可选、默认关闭。
#  本脚本只负责「按开关启动/停止/巡检」，不修改任何原版二进制。
#
#  组件说明：
#    tpoff    旧版整体温度伪装（已由 tpspoof.sh 取代，仅保留文件不再调用）
#             ⚠ 开启后系统读到的电池温度是假的
#    fanctld  风扇控制（配置文件 ext/fan.conf；无风扇设备的机型开了也无副作用）
#
#  ⚠ 已刻意不集成：
#    fccc     —— 接管 DCHG_FCC，与主模块抢同一节点，会造成互相覆盖
#    fbpat.ko —— 内核 patch，强绑定 uname -r，一换内核即崩，风险过高
#    停温控服务（stop thermal_core / thermald）—— 见 EXTREME_THERMAL_OFF
# ============================================================

# 本脚本自身就在 ext/ 里：旧版用 ${0%/*} 当模块目录再拼 /ext ⇒ 得到 ext/ext，
# 导致 tpoff / fanctld / fan.conf 全部找不到（环境里的 MODDIR 也不会被子进程继承）。
EXT=$(cd "${0%/*}" 2>/dev/null && pwd)
[ -n "$EXT" ] || EXT=/data/adb/modules/iqoo_gt/ext
MODDIR=${EXT%/ext}
# 配置放 /data/adb（与 lib.sh 的 EXT_CONF 同一个文件）：升级/覆盖模块不会丢，real_temp() 也读同一份
CONF=${EXT_CONF:-/data/adb/iqoo_gt.ext.conf}
STATE=/data/adb/iqoo_gt.state
LOG=/data/adb/iqoo_gt.log
RUN=$EXT/run          # 运行态目录（pid 文件）
COOLBAK=$RUN/thermal.cooling.bak

mkdir -p "$RUN" 2>/dev/null
[ -f "$CONF" ] || cp -f "$EXT/enhance.conf.default" "$CONF" 2>/dev/null

_log() {
    echo "$(date '+%H:%M:%S') $1" >> "$LOG" 2>/dev/null
}

enh_to() {
    _eh_s=$1; shift
    if command -v timeout >/dev/null 2>&1; then
        timeout "$_eh_s" "$@"
    else
        "$@"
    fi
}

# 读配置（缺省值即「全关」）
_cfg() {
    _k=$1; _d=$2
    if [ -f "$CONF" ]; then
        _v=$(sed -n "s/^${_k}=//p" "$CONF" 2>/dev/null | head -n1)
        case "$_v" in ''|'#'*) _v=$_d ;; esac
    else
        _v=$_d
    fi
    case "$_v" in *[!0-9]*) _v=$_d ;; esac
    echo "$_v"
}

# ------------------------------------------------------------------
#  冲突检测：与主模块的直驱/温度墙互斥关系
# ------------------------------------------------------------------
# tpoff 会伪造 battery/temp，主模块温度墙将永远读不到真实温度。
# 因此开启 tpoff 时，必须同时把主模块的「硬上限」判断切到真实热区温度，
# 否则会出现「以为有保护、实际裸奔」。这里只做标记，由 daemon.sh 读取
# EXT_TPOFF_ACTIVE 决定用哪个温度源。
_mark_tpoff() {
    # $1 = 1 表示 tpoff 正在运行
    if grep -q '^EXT_TPOFF_ACTIVE=' "$STATE" 2>/dev/null; then
        sed -i "s/^EXT_TPOFF_ACTIVE=.*/EXT_TPOFF_ACTIVE=$1/" "$STATE" 2>/dev/null
    else
        echo "EXT_TPOFF_ACTIVE=$1" >> "$STATE" 2>/dev/null
    fi
}

# ------------------------------------------------------------------
#  温度伪装（v1.1.0 起改用 tpspoof.sh：可分区设置，写后回读校验）
#  EXT_TPOFF_ACTIVE 由 tpspoof.sh 按「电池伪装是否真的写成功」自行维护
# ------------------------------------------------------------------
tpspoof_status() {
    _r=$(sh "$EXT/tpspoof.sh" status 2>/dev/null)
    case "$_r" in
        *'"run":1'*) echo "running:$(cat "$RUN/tpspoof.pid" 2>/dev/null)" ;;
        *) echo "stopped" ;;
    esac
}

tpspoof_any_on() {
    _r=$(sh "$EXT/tpspoof.sh" status 2>/dev/null)
    case "$_r" in
        *'"on":1'*) return 0 ;;
    esac
    return 1
}

# 本脚本不 source lib.sh，单独数一次残留挂载（和 lib.sh spoof_mount_count 同口径）
spoof_mount_count() {
    _smc=0
    if [ -r /proc/mounts ]; then
        while read -r _sms _smt _smrest; do
            case "$_sms" in /data/adb/iqoo_gt.tpfs/*) _smc=$((_smc + 1)) ;; esac
        done < /proc/mounts
    fi
    echo "$_smc"
}

tpspoof_start() {
    # 纯 shell 实现，不再依赖 aarch64 二进制（旧版 tpoff 才需要架构校验）
    [ -f "$EXT/tpspoof.sh" ] || { _log "温度伪装跳过：程序文件缺失"; return 1; }
    sh "$EXT/tpspoof.sh" start >/dev/null 2>&1
    case "$(tpspoof_status)" in running:*) return 0 ;; *) return 1 ;; esac
}

tpspoof_stop() {
    # 进程不在、配置也没有开启项时，不再重复跑一次全局还原，避免交还流程被命名空间命令拖住。
    _tp_pid=$(cat "$RUN/tpspoof.pid" 2>/dev/null)
    if { [ -z "$_tp_pid" ] || ! kill -0 "$_tp_pid" 2>/dev/null; } && ! tpspoof_any_on; then
        return 0
    fi
    sh "$EXT/tpspoof.sh" stop >/dev/null 2>&1
}

# ------------------------------------------------------------------
#  fanctld 风扇控制
# ------------------------------------------------------------------
fanctld_pid() {
    [ -f "$RUN/fanctld.pid" ] && cat "$RUN/fanctld.pid" 2>/dev/null
}
_fan_pid_matches() {
    case "$1" in ''|*[!0-9]*) return 1 ;; esac
    kill -0 "$1" 2>/dev/null || return 1
    _fc_cmd=$(tr '\0' ' ' < "/proc/$1/cmdline" 2>/dev/null)
    case "$_fc_cmd" in *fanctld*) return 0 ;; *) return 1 ;; esac
}

fanctld_status() {
    _p=$(fanctld_pid)
    if _fan_pid_matches "$_p"; then
        echo "running:$_p"
    else
        echo "stopped"
    fi
}

fanctld_start() {
    [ "$_arch_ok" = "1" ] || { _log "风扇控制跳过：处理器架构不支持"; return 1; }
    [ -x "$EXT/fanctld" ] || { _log "风扇控制跳过：程序文件缺失"; return 1; }

    _st=$(fanctld_status)
    case "$_st" in running:*) _log "风扇控制已在运行"; return 0 ;; esac

    # 无风扇设备直接跳过，不写日志噪音
    # 注意：cooling_device* 每部手机都有（cpu/gpu 降频），不能当作「有风扇」的依据；
    # fanctld 真正驱动的是 /dev/fanpwm
    if [ ! -e /dev/fanpwm ]; then
        _log "风扇控制跳过：本机没有风扇硬件"
        return 1
    fi

    setsid "$EXT/fanctld" -c "$EXT/fan.conf" >/dev/null 2>&1 &
    echo $! > "$RUN/fanctld.pid" 2>/dev/null
    sleep 1
    if _fan_pid_matches "$(cat "$RUN/fanctld.pid" 2>/dev/null)"; then
        _log "风扇控制已启动"
        return 0
    else
        _log "风扇控制启动失败，或本机没有风扇"
        rm -f "$RUN/fanctld.pid" 2>/dev/null
        return 1
    fi
}

fanctld_stop() {
    _p=$(fanctld_pid)
    if _fan_pid_matches "$_p"; then
        kill "$_p" 2>/dev/null
        sleep 1
        kill -0 "$_p" 2>/dev/null && kill -9 "$_p" 2>/dev/null
        _log "风扇控制已关闭"
    fi
    rm -f "$RUN/fanctld.pid" 2>/dev/null
}

# ------------------------------------------------------------------
#  温控服务接管（高风险，默认关闭）
# ------------------------------------------------------------------
thermal_off_pid() {
    [ -f "$RUN/thermal.pid" ] && cat "$RUN/thermal.pid" 2>/dev/null
}

thermal_off_status() {
    if [ "$(getprop init.svc.thermal_core 2>/dev/null)" = "stopped" ] || \
       [ "$(getprop init.svc.thermald 2>/dev/null)" = "stopped" ]; then
        echo "active"
    else
        echo "inactive"
    fi
}

thermal_cooling_save() {
    [ -f "$COOLBAK" ] && return 0
    : > "$COOLBAK" 2>/dev/null
    for cd in /sys/class/thermal/cooling_device*; do
        [ -d "$cd" ] || continue
        _t=$(cat "$cd/type" 2>/dev/null)
        case "$_t" in
            *cpu*|*gpu*|*batt*|*charger*|*thermal*)
                _cur=$(cat "$cd/cur_state" 2>/dev/null)
                case "$_cur" in ''|*[!0-9]*) ;; *) printf '%s|%s\n' "$cd" "$_cur" >> "$COOLBAK" 2>/dev/null ;; esac
                ;;
        esac
    done
}
thermal_cooling_restore() {
    [ -f "$COOLBAK" ] || return 0
    while IFS='|' read -r _cb_path _cb_val; do
        case "$_cb_path" in /sys/class/thermal/cooling_device*) ;; *) continue ;; esac
        echo "$_cb_val" > "$_cb_path/cur_state" 2>/dev/null
    done < "$COOLBAK"
    rm -f "$COOLBAK" 2>/dev/null
}

thermal_off_start() {
    # 停止系统温控服务：仅当用户明确开启
    if [ "$(getprop init.svc.thermal_core 2>/dev/null)" = "running" ]; then
        enh_to 2 stop thermal_core 2>/dev/null && _log "已关闭系统温控服务（散热保护会减弱）"
    fi
    if [ "$(getprop init.svc.thermald 2>/dev/null)" = "running" ]; then
        enh_to 2 stop thermald 2>/dev/null && _log "已关闭系统温控服务（散热保护会减弱）"
    fi
    # 冷却设备全部置 0；先把原值记下来，关闭时还原，避免卸载/关闭后散热档位残留 0。
    thermal_cooling_save
    _n=0
    for cd in /sys/class/thermal/cooling_device*; do
        [ -d "$cd" ] || continue
        _t=$(cat "$cd/type" 2>/dev/null)
        case "$_t" in
            *cpu*|*gpu*|*batt*|*charger*|*thermal*)
                echo 0 > "$cd/cur_state" 2>/dev/null && _n=$((_n + 1))
                ;;
        esac
    done
    echo "$_n" > "$RUN/thermal.count" 2>/dev/null
    _log "已把散热设备调回最低档"
    return 0
}

thermal_off_stop() {
    [ "$(thermal_off_status)" = "active" ] || return 0
    # 恢复：让 init 重新拉起服务，冷却设备交还内核
    enh_to 2 start thermal_core 2>/dev/null
    enh_to 2 start thermald 2>/dev/null
    thermal_cooling_restore
    _log "已尝试重新开启系统温控服务；若没恢复请手动重启手机"
    return 0
}

ecfg_set() {
    _ek=$1; _ev=$2
    [ -f "$CONF" ] || cp -f "$EXT/enhance.conf.default" "$CONF" 2>/dev/null
    _et="$CONF.write.tmp"
    if grep -q "^${_ek}=" "$CONF" 2>/dev/null; then
        sed "s/^${_ek}=.*/${_ek}=${_ev}/" "$CONF" > "$_et" 2>/dev/null && \
            mv -f "$_et" "$CONF" 2>/dev/null || rm -f "$_et" 2>/dev/null
    else
        echo "${_ek}=${_ev}" >> "$CONF" 2>/dev/null
    fi
}

# ------------------------------------------------------------------
#  统一入口
# ------------------------------------------------------------------
_arch_ok=0
[ "$(uname -m 2>/dev/null)" = "aarch64" ] && _arch_ok=1

DO_TPOFF=$(_cfg EXT_TPOFF 0)
DO_FAN=$(_cfg EXT_FAN 0)
DO_THERMAL=$(_cfg EXT_THERMAL_OFF 0)
DO_WATCH=$(_cfg EXT_WATCH 1)     # 巡检：组件意外退出时自动重启（1=开）

# 开机/巡检对齐一次：旧版本可能分项配置还开着、总开关被清掉。只在 start/watch 里查，
# 不能放在脚本顶层 —— ctl.sh 交还时会连续调 setconf，每次都扫一遍 status 会明显拖慢交还。
align_tpoff() {
    if tpspoof_any_on; then
        DO_TPOFF=1
        ecfg_set EXT_TPOFF 1
    fi
}

case "$1" in
    start)
        align_tpoff
        # ★ v3.8.4：总开关关着就一律清理，不再看 BATT_ON 等分项。
        #   升级后旧配置里 BATT_ON=1、EXT_TPOFF=0 很常见，旧逻辑会把它当成
        #   “还有伪装要保活”，开机又把 25℃ 挂回去，界面却显示未开启。
        if [ "$DO_TPOFF" != "1" ]; then
            # 只有确实还留着分项/挂载时才动，避免每次开机都跑一遍 su/nsenter。
            if tpspoof_any_on || [ "$(spoof_mount_count 2>/dev/null || echo 0)" != "0" ]; then
                sh "$EXT/tpspoof.sh" alloff >/dev/null 2>&1
            fi
        else
            tpspoof_start
        fi
        [ "$DO_FAN" = "1" ] && fanctld_start
        [ "$DO_THERMAL" = "1" ] && thermal_off_start
        ;;
    stop)
        # 反序停止，先还原最危险的
        thermal_off_stop
        tpspoof_stop
        fanctld_stop
        ;;
    status)
        # 输出单行 JSON，供网页端解析
        printf '{"tpoff":"%s","fan":"%s","thermal":"%s","conf":{"EXT_TPOFF":%s,"EXT_FAN":%s,"EXT_THERMAL_OFF":%s,"EXT_WATCH":%s},"arch_ok":%s}\n' \
            "$(tpspoof_status)" "$(fanctld_status)" "$(thermal_off_status)" \
            "${DO_TPOFF:-0}" "${DO_FAN:-0}" "${DO_THERMAL:-0}" "${DO_WATCH:-1}" "$_arch_ok"
        ;;
    watch)
        # 单次巡检（由 daemon.sh 每 N 拍调用一次，不常驻）
        [ "$DO_WATCH" = "1" ] || exit 0
        align_tpoff
        # 温度伪装：总开关开着才保活；关着就清掉旧配置里残留的分项，
        # 避免「界面未开启、watch 每 30 秒又挂回去」。
        if [ "$DO_TPOFF" = "1" ]; then
            sh "$EXT/tpspoof.sh" watch >/dev/null 2>&1
        elif tpspoof_any_on; then
            sh "$EXT/tpspoof.sh" alloff >/dev/null 2>&1
        fi
        if [ "$DO_FAN" = "1" ]; then
            case "$(fanctld_status)" in running:*) : ;; *) fanctld_start ;; esac
        fi
        ;;
    set)
        # ext/enhance.sh set EXT_TPOFF 1
        _k=$2; _v=$3
        case "$_k" in EXT_TPOFF|EXT_FAN|EXT_THERMAL_OFF|EXT_WATCH) ;; *) echo "非法键"; exit 1 ;; esac
        case "$_v" in 0|1) ;; *) echo "值必须为 0 或 1"; exit 1 ;; esac
        ecfg_set "$_k" "$_v"
        echo "已设置 $_k=$_v"
        # 立即生效
        case "$_k" in
            EXT_TPOFF)
                # ★ v3.8.3：关闭时走 alloff（全局还原），不只把 BATT_ON 置 0；
                #   旧版只调 set batt 0，引擎被 kill 后若 trap 没跑完，温度会卡在伪装值。
                if [ "$_v" = "1" ]; then
                    sh "$EXT/tpspoof.sh" set batt 1 >/dev/null 2>&1
                else
                    sh "$EXT/tpspoof.sh" alloff >/dev/null 2>&1
                fi
                ;;
            EXT_FAN)          if [ "$_v" = "1" ]; then fanctld_start; else fanctld_stop; fi ;;
            EXT_THERMAL_OFF)  if [ "$_v" = "1" ]; then thermal_off_start; else thermal_off_stop; fi ;;
        esac
        ;;
    setconf)
        # 只写持久化配置，不触发启停；交还流程用它避免重复 alloff/stop。
        _k=$2; _v=$3
        case "$_k" in EXT_TPOFF|EXT_FAN|EXT_THERMAL_OFF|EXT_WATCH) ;; *) echo "非法键"; exit 1 ;; esac
        case "$_v" in 0|1) ;; *) echo "值必须为 0 或 1"; exit 1 ;; esac
        ecfg_set "$_k" "$_v"
        echo "已保存 $_k=$_v"
        ;;
    *)
        echo "用法: enhance.sh {start|stop|status|watch|set KEY 0|1|setconf KEY 0|1}"
        ;;
esac
