#!/system/bin/sh
# ============================================================
#  充电定时（v2.9.5）
#  用法：
#    timer.sh start <分钟> <档位 0-4>   0=保持当前
#    timer.sh cancel                    取消并恢复充电
#    timer.sh run                       后台计时（内部用）
#    timer.sh resume                    开机后续跑未到点的定时
#  到点后：停守护 → KEEP_CHG_SOC 保持当前电量（停充但手机仍由充电器供电）
#          → 没有 KEEP 通道时写停充节点。
# ============================================================
MODDIR=${0%/*}/..
[ -f "$MODDIR/lib.sh" ] || MODDIR=/data/adb/modules/iqoo_gt
. "$MODDIR/lib.sh"

TMR_PID=$(state_get TIMER_PID)
TMR_ON=$(state_get TIMER_ON)
TMR_END=$(state_get TIMER_END)

is_num() { case "$1" in ''|*[!0-9]*) return 1 ;; *) return 0 ;; esac; }

# 当前是否真的在充电：定时只在充电时计时，拔掉充电器就暂停
tmr_charging() {
    _tc_st=$(rd "$BAT/status" | tr -d '\r\n')
    case "$_tc_st" in
        Charging*|Full*) return 0 ;;
    esac
    # status 不准的机型：充电口在线 + 电池在进电流，也算在充电
    _tc_on=$(rd "$USB/online" | tr -d '\r\n')
    [ "$_tc_on" = "1" ] || return 1
    _tc_ib=$(rd "$BAT/current_now" | tr -d '\r\n')
    case "$_tc_ib" in ''|*[!0-9-]*) return 1 ;; esac
    [ "$_tc_ib" -gt 0 ] && return 0
    return 1
}

_tmr_pid_matches() {
    case "$1" in ''|*[!0-9]*) return 1 ;; esac
    kill -0 "$1" 2>/dev/null || return 1
    _tmr_cmd=$(tr '\0' ' ' < "/proc/$1/cmdline" 2>/dev/null)
    case "$_tmr_cmd" in *timer.sh*) return 0 ;; *) return 1 ;; esac
}

kill_old() {
    case "$TMR_PID" in ''|*[!0-9]*) return 0 ;; esac
    [ "$TMR_PID" = "$$" ] && return 0
    _tmr_pid_matches "$TMR_PID" || return 0
    kill "$TMR_PID" 2>/dev/null
    sleep 0.2 2>/dev/null || sleep 1
}

do_start() {
    _min=$1; _mode=$2
    is_num "$_min" || { echo "分钟数不对"; return 1; }
    [ "$_min" -ge 1 ] && [ "$_min" -le 1440 ] || { echo "分钟数需在 1~1440"; return 1; }
    is_num "$_mode" || _mode=0
    [ "$_mode" -ge 0 ] && [ "$_mode" -le 4 ] || _mode=0

    kill_old
    keep_off
    gen_chg_resume

    # 本次档位：0 = 不动当前档位；1~4 交给 ctl.sh（含原厂档的释放）
    if [ "$_mode" -ge 1 ] && [ "$_mode" -le 4 ]; then
        sh "$MODDIR/ctl.sh" mode "$_mode" >/dev/null 2>&1
    fi

    _now=$(date +%s)
    _end=$(( _now + _min * 60 ))
    state_set TIMER_ON 1
    state_set TIMER_DONE 0
    state_set TIMER_FAIL 0
    state_set TIMER_START "$_now"
    state_set TIMER_END "$_end"
    state_set TIMER_LEFT $(( _min * 60 ))
    state_set TIMER_RUN 0
    state_set TIMER_MODE "$_mode"
    setsid sh "$0" run >/dev/null 2>&1 &
    state_set TIMER_PID "$!"
    log "充电定时已开始：${_min} 分钟后停止（档位 ${_mode:-0}）"
    echo "定时已开始：${_min} 分钟后停止充电"
}

do_run() {
    state_set TIMER_PID "$$"
    _left=$(state_get TIMER_LEFT)
    is_num "$_left" || _left=""
    _last=$(date +%s)
    while :; do
        [ "$(state_get TIMER_ON)" = "1" ] || exit 0
        _now=$(date +%s)
        # 老 state 没有 TIMER_LEFT 时用 END 反推，保证兼容
        if [ -z "$_left" ]; then
            _e=$(state_get TIMER_END)
            is_num "$_e" || exit 0
            _left=$(( _e - _now ))
        fi
        _d=$(( _now - _last ))
        _last=$_now
        [ "$_d" -lt 0 ] && _d=0
        # 深度休眠醒来时差值会很大，单拍最多按 30 秒算，避免一觉睡到"到点"
        [ "$_d" -gt 30 ] && _d=30
        if tmr_charging; then
            _left=$(( _left - _d ))
            state_set TIMER_RUN 1
        else
            # 拔掉充电器 / 已到上限停充：计时暂停，剩余时间不动
            state_set TIMER_RUN 0
        fi
        if [ "$_left" -le 0 ]; then
            _left=0
            state_set TIMER_LEFT 0
            break
        fi
        state_set TIMER_LEFT "$_left"
        state_set TIMER_END $(( _now + _left ))
        sleep 5
    done

    # 到点：先停守护，避免 3 秒后它把停充放开；再保持当前电量
    sh "$MODDIR/ctl.sh" stop >/dev/null 2>&1
    _soc=$(rd "$BAT/capacity")
    _ok=0
    if keep_on "$_soc"; then
        _ok=1; _how="保持电量 ${_soc}%"
    elif gen_chg_stop; then
        _ok=1; _how="写入停充节点"
    else
        _how="没有可用的停充通道"
    fi
    state_set TIMER_ON 0
    state_set TIMER_PID ""
    state_set TIMER_RUN 0
    if [ "$_ok" = "1" ]; then
        state_set TIMER_DONE 1
        state_set TIMER_FAIL 0
        log "充电定时到点：已停止充电（$_how）"
        echo "到点，已停止充电（$_how）"
    else
        state_set TIMER_DONE 0
        state_set TIMER_FAIL 1
        log "充电定时到点：停止失败（$_how）"
        echo "到点，但停止失败（$_how）"
    fi
}

do_cancel() {
    kill_old
    state_set TIMER_ON 0
    state_set TIMER_DONE 0
    state_set TIMER_FAIL 0
    state_set TIMER_END 0
    state_set TIMER_LEFT 0
    state_set TIMER_RUN 0
    state_set TIMER_START 0
    state_set TIMER_MODE 0
    state_set TIMER_PID ""
    keep_off
    gen_chg_resume
    _mode=$(conf_get MODE 4)
    case "$_mode" in
        1|2|3) sh "$MODDIR/ctl.sh" start >/dev/null 2>&1 ;;
    esac
    log "充电定时已取消，恢复充电"
    echo "已取消定时，恢复充电"
}

case "$1" in
    start)  do_start "$2" "$3" ;;
    cancel) do_cancel ;;
    run)    do_run ;;
    resume)
        if [ "$(state_get TIMER_ON)" = "1" ]; then
            _end=$(state_get TIMER_END)
            if is_num "$_end"; then
                setsid sh "$0" run >/dev/null 2>&1 &
                state_set TIMER_PID "$!"
            fi
        fi
        ;;
    *) echo "用法: timer.sh start <分钟> <档位0-4> | cancel | resume" ;;
esac
