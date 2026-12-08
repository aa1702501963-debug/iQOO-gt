#!/system/bin/sh
# ============================================================
#  Vivo iQOO充电管理、温度伪装
#  Copyright (c) 2026 雪花
#  License: GPLv3 + 禁止商业售卖/禁止加密闭源
#  本项目完全免费，如果你花钱购买了此模块，说明你被骗了！
# ============================================================
# ============================================================
#  Vivo iQOO充电管理、温度伪装 守护进程
#  每 3 秒一个控制拍：
#    读温度/电量/电流 → 按档位决定「充电目标」或「转直驱」
#  直驱 = 接管厂家保持电量通道 pmic-votable/KEEP_CHG_SOC
#         （force_val=当前电量 + force_active=1；实测电池电流归零、SOC 冻结）
#  官方设置项 smart_charge_upper_value 只在释放/恢复时还原原厂值，**不再是**直驱手段
#  充电目标 = pmic-votable/DCHG_FCC 的 force_val（电池侧 mA）
#  所有控制都是「可逆」的：退出/异常/切原厂 一律释放
# ============================================================
MODDIR=${0%/*}
. "$MODDIR/lib.sh"

ensure_conf
# v3.8.7：冲刺功率为 0 时，额外节点开关没有意义，启动时清一次，
# 避免界面显示“同步已开”但守护永远不会写。
if [ "$(conf_get CUS_BOOST_W 0)" = "0" ] && [ "$(conf_get CUS_BOOST_NODES 0)" = "1" ]; then
    conf_set CUS_BOOST_NODES 0
fi
ORIG=$(orig_upper)
# ★ v3.6：充电上限日志去重标记（内存里维护，避免每拍读文件）
SOC_LOGGED=$(state_get SOC_LOGGED)

# 通用通道（2026-11-09 新增，其它厂商机型）：记录限流节点的原始值，释放/退出时还原
if [ -n "$GEN_PWR" ] && [ -w "$GEN_PWR" ]; then
    _pnow=$(rd "$GEN_PWR")
    case "$_pnow" in ''|*[!0-9]*) _pnow="" ;; esac
    if [ -n "$_pnow" ]; then
        if [ "$(state_get GEN_PWR_PATH)" != "$GEN_PWR" ] || [ -z "$(state_get GEN_PWR_ORIG)" ]; then
            state_set GEN_PWR_ORIG "$_pnow"
            state_set GEN_PWR_PATH "$GEN_PWR"
            log "记下手机原来的限流值，退出时会还原"
        fi
    fi
fi
# 温度伪装的开关键在 tpspoof.conf，不在主充电配置 iqoo_gt.conf。
# 旧代码用 conf_get BATT_ON 读主配置，永远拿到 0 ⇒ 每次开机 daemon 都
# 把 tpspoof restoresafe 跑一遍（alloff），用户开着的温度伪装被静默关掉。
tp_conf_get() {
    _tpc_key=$1
    _tpc_def=${2:-}
    _tpc_f=${TP_CONF:-/data/adb/iqoo_gt.tpspoof.conf}
    [ -f "$_tpc_f" ] || { echo "$_tpc_def"; return 0; }
    while IFS='=' read -r _tpc_k _tpc_v; do
        if [ "$_tpc_k" = "$_tpc_key" ]; then
            [ -n "$_tpc_v" ] && { printf '%s\n' "$_tpc_v"; return 0; }
            break
        fi
    done < "$_tpc_f"
    echo "$_tpc_def"
}

# v3.8.7：老版本可能把记录删了但 bind mount 还留在 init ns。
# 启动时如果配置里没有开启伪装，就在 daemon 自己的全局 ns 清一次残留；
# 只清没开启的情况，避免把用户正在用的伪装卸掉。
if [ -f "$MODDIR/ext/tpspoof.sh" ] && [ "$(tp_conf_get BATT_ON 0)" != "1" ]; then
    ( TP_IN_DAEMON=1 sh "$MODDIR/ext/tpspoof.sh" restoresafe --if-off >/dev/null 2>&1 & )
fi

ensure_votable >/dev/null 2>&1
if [ ! -d "$DCHG" ] && [ -z "$GEN_PWR" ]; then
    log "这台手机找不到能控制充电的地方，暂时管不了充电"
fi

# ---- 单实例 ----
if [ -f "$PIDF" ]; then
    OLD=$(cat "$PIDF" 2>/dev/null)
    if pid_matches "$OLD" "daemon.sh"; then
        echo "already running (pid $OLD)"
        exit 0
    fi
fi
echo $$ > "$PIDF"

# ---- 启动自愈：清理「上一次被软重启/被杀死」可能留下的残留 ----
#   · force / keep（votable 状态在**内核**里）不会随用户空间重启重置 ⇒ 先无条件释放
#   · 若状态文件显示"直驱中"是残留 ⇒ 也把官方充电上限还原，否则会一直充不进电
force_off
keep_off
proto_off
if [ "$(state_get DIRECT)" = "1" ]; then
    upper_set "$ORIG"
    state_set DIRECT 0
    log "上次退出没清干净，已自动放开停充，上限恢复为 $ORIG"
fi

DIRECT=0
state_set DIRECT_SRC ""
state_set DIRECT_LIMIT ""      # v2.9.1：清掉上次运行残留的「停充前限流」
PROTO_TOUCHED=0
TICK=0
SOC_FAST_F=/data/adb/iqoo_gt.socfast   # 接近上限时的提前唤醒标记
APPLIED=""
RAMP_CUR=""
FORCE_PWR=0          # v3.8.5：本拍是否走「强制功率」策略
BOOST_ACTIVE=0       # v3.8.6：本拍是否走「温度余量冲刺」
BOOST_W=0
state_set BOOST_ACTIVE 0
state_set BOOST_W 0
LOW_STOP_N=0          # 低温档连续“没在充电”的拍数
LOW_GUARD_UNTIL=0     # 放开限流、等手机重新握手的截止时间
SCR_RAW_LAST=""
SCR_EFF=""
SCR_SINCE=0

# 只有底层 keep/停充通道写入并回读成功，才允许对外报告 DIRECT=1。
enter_direct() {
    keep_on "$SOC" || { log "暂停充电没成功，这轮先不限制（电量 $SOC%）"; return 1; }
    # ★ v2.9.1：记住停充前的限流值。降温恢复那一拍先用它顶住，
    #   否则 keep/force 一起放开，会出现最长 3 秒的满流空窗（实测）。
    state_set DIRECT_LIMIT "$APPLIED"
    upper_set "$ORIG"
    DIRECT=1
    state_set DIRECT 1
    state_set DIRECT_SRC temp      # v3.8.2：温度/策略造成的停充，不参与上限释放
    force_off
    APPLIED=""
    RAMP_CUR=""
    # ★ v2.9：已经停充了，网页端就不该再显示 FCCC 的「实发电流」
    state_set FCCC_ACTIVE 0
    state_set FCCC_LAST 0
    return 0
}

CLEANED=0
cleanup() {
    [ "$CLEANED" = "1" ] && return 0
    CLEANED=1
    keep_off
    force_off
    proto_off
    upper_set "$ORIG"
    state_set DIRECT 0
    rm -f "$PIDF"
    log "保护已退出，所有限制已放开，上限恢复为 $ORIG"
}
trap 'cleanup; exit 0' TERM INT HUP
# 崩溃 / 脚本错误退出时同样释放内核里的 keep/force（SIGKILL 无法捕获，由下次启动自愈）
trap 'cleanup' EXIT

[ -f "$CSV" ] || echo "t,mode,ev,soc,tbat,vbat_mV,ibat_mA,pw_W,in_W,direct,set_ma,natural_ma,upper,screen,sched,temp_real" > "$CSV"

# v4.4.9：电流硬上限（与 lib.sh 的 CUR_HARD_MA 同源，这里再兜一层）
: "${CUR_HARD_MA:=56000}"
log "保护已启动，手机原厂充电上限 ${ORIG:-未知}（模块电流硬上限 ${CUR_HARD_MA}mA）"

# ★ v4.4.1：历史配置里可能残留超界电流（旧版极速档写死 30000mA）。
#   v4.4.9：模块硬上限提到 CUR_HARD_MA（56000mA），收回阈值同步跟着抬。
#   启动时统一收回到安全上限，避免升级后仍把超界值往充电 IC 写。
_mx_boot=$(conf_get MAX_FCC 17600)
case "$_mx_boot" in
    ''|*[!0-9]*) ;;
    *) [ "$_mx_boot" -gt "$CUR_HARD_MA" ] && { conf_set MAX_FCC "$CUR_HARD_MA"; log "电流上限 $_mx_boot 超过模块上限，已收回 ${CUR_HARD_MA}mA"; } ;;
esac

# 增强层（温度伪装/风扇/温控服务，全部默认关）：由开关决定，这里只负责启动与巡检
if [ -f "$MODDIR/ext/enhance.sh" ]; then
    ( TP_IN_DAEMON=1 sh "$MODDIR/ext/enhance.sh" start >/dev/null 2>&1 & )
fi

# ---------------- 策略（AI「创造」模式的产出）----------------
#  文件 = /data/adb/iqoo_gt.policies.json（网页端写入）
#  过滤 = bin/jq + policies.jq（只筛选，不执行）→ 每行一个 action（TSV）
#  执行 = apply_action 白名单 case；绝不 eval 任何来自 AI 的字符串
POLICY_RELOAD=0
POLICY_RAMP=""
POLICY_ACT=/data/adb/iqoo_gt.actions.tmp
trap 'POLICY_RELOAD=1' USR1

# jq 是否就绪只在启动时验一次（每 3 秒 fork 一个 jq 只为跑 --version 太浪费）
# 用户中途下载/修好 jq 后，策略应用会触发 USR1，届时再复查一次（见主循环）
JQ_OK=0
if jq_ready; then
    JQ_OK=1
    log "设置解析功能已就绪"
elif [ -e "$JQ" ]; then
    log "设置解析组件损坏了，请在网页里重新下载"
else
    log "设置解析组件还没装，用到时会自动下载"
fi

apply_action() {
    case "$1" in
        set_power_cap)
            case "$2" in ''|*[!0-9]*) return 0 ;; esac
            # v2.9.3：与网页端允许的 300W 上限对齐（旧版夹到 200，界面显示 300W 实际只跑 200W）
            _w=$2; [ "$_w" -gt 300 ] && _w=300
            if [ "$_w" -eq 0 ]; then
                PWR=0; FMAX=0; RAMP_CUR=""; APPLIED=""; force_off
            else
                PWR=$_w; FMAX=0; RAMP_CUR=""
            fi ;;
        set_temp_wall)
            case "$2" in ''|*[!0-9]*) ;; *) _u=$2; [ "$_u" -gt 800 ] && _u=800; T_UP=$_u ;; esac
            case "$3" in ''|*[!0-9]*) ;; *) _d=$3; [ "$_d" -gt 800 ] && _d=800; T_DOWN=$_d ;; esac ;;
        set_screen_params)
            if [ "$SCR" = "off" ]; then _p=$5; _u=$6; _d=$7
            else _p=$2; _u=$3; _d=$4; fi
            case "$_p" in ''|*[!0-9]*) ;; *) [ "$_p" -gt 300 ] && _p=300; PWR=$_p; RAMP_CUR="" ;; esac
            case "$_u" in ''|*[!0-9]*) ;; *) [ "$_u" -gt 800 ] && _u=800; T_UP=$_u ;; esac
            case "$_d" in ''|*[!0-9]*) ;; *) [ "$_d" -gt 800 ] && _d=800; T_DOWN=$_d ;; esac ;;
        set_force_max)
            case "$2" in true|1) FMAX=1; PWR=0; RAMP_CUR="" ;; *) FMAX=0 ;; esac ;;
        set_protocol_mask)
            case "$2" in ''|*[!0-9]*) ;; *) _p=$2; [ "$_p" -gt 63 ] && _p=63; PMASK=$_p ;; esac ;;
        set_ramp_step)
            case "$2" in ''|*[!0-9]*) ;; *) _s=$2; [ "$_s" -gt 5000 ] && _s=5000; POLICY_RAMP=$_s ;; esac ;;
        enter_direct)
            if enter_direct; then
                POLICY_DIRECT=1
                log "按设置暂停充电（电量 ${SOC}%）"
            else
                POLICY_DIRECT=0
                log "想暂停充电，但没成功"
            fi ;;
        release)
            keep_off; force_off; proto_off; upper_set "$ORIG"
            DIRECT=0; POLICY_DIRECT=0; state_set DIRECT 0; state_set DIRECT_SRC ""
            APPLIED=""; RAMP_CUR=""
            log "按设置交回手机自己充电" ;;
        schedule_charge)
            # 按「到 by_time 充到 target_soc」换算电流上限，交给主循环按功率目标收敛
            _ts=$2; _bt=$3; _mw=$4
            case "$_ts" in ''|*[!0-9]*) return 0 ;; esac
            [ "$_ts" -gt 100 ] && return 0
            case "$_bt" in ??:??) ;; *) return 0 ;; esac
            _rem=$(awk -v t="$_bt" -v n="$(date +%H:%M:%S)" 'BEGIN{
                split(t,a,":"); split(n,b,":");
                d=(a[1]*3600+a[2]*60)-(b[1]*3600+b[2]*60+b[3]);
                if(d<=0)d+=86400; printf "%d",d }' 2>/dev/null)
            case "$_rem" in ''|*[!0-9]*|0) return 0 ;; esac
            _d=$(( _ts - ${SOC:-0} ))
            [ "$_d" -gt 0 ] || return 0
            _cap=$(rd "$BAT/charge_full")
            case "$_cap" in ''|*[!0-9]*) _cap=0 ;; esac
            [ "$_cap" -gt 100000 ] && _cap=$(( _cap / 1000 ))
            # 容量读不到/明显不合理 ⇒ 放弃本条策略（宁可不充，也不按瞎猜的容量算电流）
            if [ "$_cap" -lt 1000 ] || [ "$_cap" -gt 20000 ]; then
                log "读不到电池容量，定时充电这次先不启用"
                return 0
            fi
            # 36 = 单位换算系数：ΔSOC% × 容量(mAh) × 3.6C/mAh ÷ 100 ÷ 秒 × 1000mA/A
            #      = ΔSOC × 容量 × 36 ÷ 剩余秒
            _ma=$(( _d * _cap * 36 / _rem ))
            _mx=$(conf_get MAX_FCC 17600)
            case "$_mx" in ''|*[!0-9]*|0) _mx=17600 ;; esac
            [ "$_ma" -gt "$_mx" ] && _ma=$_mx
            # 策略可选字段 max_power_w：换算成 mA 后再封顶（不填 = 只受 MAX_FCC 限制）
            case "$_mw" in ''|*[!0-9]*) ;; *)
                if [ "$_mw" -gt 0 ] && [ "$_mw" -le 200 ]; then
                    _vmw=${VM:-0}; [ "$_vmw" -gt 0 ] || _vmw=4300
                    _mwma=$(( _mw * 1000000 / _vmw ))
                    [ "$_ma" -gt "$_mwma" ] && _ma=$_mwma
                fi ;;
            esac
            [ "$_ma" -lt 50 ] && return 0
            _vm=${VM:-0}; [ "$_vm" -gt 0 ] || _vm=4300
            PWR=$(( (_ma * _vm + 999999) / 1000000 ))
            [ "$PWR" -lt 1 ] && PWR=1
            FMAX=0; RAMP_CUR="" ;;
        *) log "有条设置看不懂，已跳过" ;;
    esac
}

apply_policies() {
    [ -f "$POLICY_FILE" ] || return 0
    [ "$JQ_OK" = "1" ] || return 0
    _fg=""
    # ★ v4.4.1：前台应用探测加 10 秒缓存。
    #   旧版只要策略里写了 app_foreground，就每 3 秒跑一次 dumpsys activity activities
    #   （单次 0.5~2 秒的 ART 调用），是常驻 CPU 占用和界面卡顿的大头之一。
    if grep -q app_foreground "$POLICY_FILE" 2>/dev/null; then
        _fgnow=$(date +%s)
        case "${FG_CACHE_T:-}" in ''|*[!0-9]*) FG_CACHE_T=0 ;; esac
        if [ "$FG_CACHE_T" = "0" ] || [ $(( _fgnow - FG_CACHE_T )) -ge 10 ]; then
            FG_CACHE_V=$(timeout 2 dumpsys activity activities 2>/dev/null | grep -m1 -E 'mResumedActivity|topResumedActivity' | sed -n 's/.*u0 \([^ \/]*\).*/\1/p')
            FG_CACHE_T=$_fgnow
        fi
        _fg=${FG_CACHE_V:-}
    fi
    _now=$(date +%H:%M)
    # jq 失败不能静默：策略 JSON 语法错 / policies.jq 有 bug 时，用户会以为策略已生效。
    # 同一个错误只记一次（用 state 里的上一次错误串去重，避免每 3 秒刷日志）。
    if ! "$JQ" -r --argjson soc "${SOC:-0}" --argjson temp "${TB:-0}" --argjson uon "${UON:-0}" \
        --arg screen "$SCR" --arg time "$_now" --arg fg "${_fg:-}" \
        -f "$MODDIR/policies.jq" "$POLICY_FILE" > "$POLICY_ACT" 2> "$POLICY_ACT.err"; then
        _emsg=$(head -c 160 "$POLICY_ACT.err" 2>/dev/null | tr '\n' ' ' | tr '|' '/')
        rm -f "$POLICY_ACT.err" "$POLICY_ACT"
        if [ -n "$_emsg" ] && [ "$_emsg" != "$(state_get POLICY_ERR)" ]; then
            log "自定义设置读不懂，已跳过"
            state_set POLICY_ERR "$_emsg"
        fi
        return 0
    fi
    rm -f "$POLICY_ACT.err"
    [ -n "$(state_get POLICY_ERR)" ] && state_set POLICY_ERR ""
    [ -s "$POLICY_ACT" ] || { rm -f "$POLICY_ACT"; return 0; }
    # 分隔符用 |（不能是 tab：IFS 空白会折叠连续空字段 ⇒ 列错位）
    # ⚠ 依赖：policies.jq 每行只输出一个 action；apply_action 内部用的 _d/_p/_s 等
    #   会污染本循环的同名变量（shell 无 local），但每次 read 会重新覆盖，所以单行单 action 是安全的。
    while IFS='|' read -r _t _a _b _c _d _e _f _g _h _i _j _k _l _m _n _o; do
        case "$_t" in
            ''|'#') continue ;;
            set_power_cap)     apply_action set_power_cap "$_a" ;;
            set_temp_wall)     apply_action set_temp_wall "$_b" "$_c" ;;
            set_screen_params) apply_action set_screen_params "$_i" "$_j" "$_k" "$_l" "$_m" "$_n" ;;
            set_force_max)     apply_action set_force_max "$_h" ;;
            set_protocol_mask) apply_action set_protocol_mask "$_d" ;;
            set_ramp_step)     apply_action set_ramp_step "$_e" ;;
            schedule_charge)   apply_action schedule_charge "$_f" "$_g" "$_o" ;;
            enter_direct|release) apply_action "$_t" ;;
            *) log "有条设置不能执行，已跳过" ;;
        esac
    done < "$POLICY_ACT"
    rm -f "$POLICY_ACT"
}

while :; do
    rm -f "$SOC_FAST_F" 2>/dev/null
    ensure_conf
    MODE=$(conf_get MODE 4)
    case "$MODE" in 1|2|3|4|5|6) ;; *) MODE=4 ;; esac
    # ★ v4.6.0：旧「自己调」（MODE=3）退役，并进现在的「自己调」（MODE=6）。
    #   把原来设的功率上限原样搬过去，档位语义不变，用户升级后不会突然变功率。
    if [ "$MODE" = "3" ]; then
        _mig_w=$(conf_get CUS_PWR_W 45)
        case "$_mig_w" in ''|*[!0-9]*|0) _mig_w=45 ;; esac
        [ "$_mig_w" -lt 45 ] && _mig_w=45
        [ "$_mig_w" -gt 200 ] && _mig_w=200
        conf_set P200_PWR_W "$_mig_w"
        conf_set MODE 6
        MODE=6
        log "旧「自己调」（MODE=3）已并入新「自己调」（MODE=6），功率沿用 ${_mig_w}W"
    fi

    # ---- 不公平调度开关 ----
    FAIR=$(conf_get FAIR_SCHED 1)
    case "$FAIR" in 0|1) ;; *) FAIR=1 ;; esac

    # ---- 亮/熄屏：raw = 立即（温度墙安全用）；eff = 延迟后（功率调度用）----
    SCR=$(screen_state)
    if [ "$SCR" = "unknown" ]; then SCR=${SCR_RAW_LAST:-on}; fi
    NOW=$(date +%s)
    if [ "$SCR" != "$SCR_RAW_LAST" ]; then
        SCR_RAW_LAST="$SCR"
        SCR_SINCE="$NOW"
        state_set SCHED_SINCE "$NOW"
        log "屏幕状态：$([ "$SCR" = off ] && echo 熄屏 || echo 亮屏)"
    fi
    if [ -z "$SCR_EFF" ]; then
        SCR_EFF="$SCR"
        state_set SCHED "$SCR_EFF"
    fi
    if [ "$FAIR" = "0" ]; then
        # 关闭不公平调度：两态同一套参数、立即生效、不做延迟/慢抬
        SCR_EFF="$SCR"
    else
        OFF_DELAY=$(conf_get SCHED_OFF_DELAY 60)
        ON_DELAY=$(conf_get SCHED_ON_DELAY 20)
        case "$OFF_DELAY" in ''|*[!0-9]*) OFF_DELAY=60 ;; esac
        case "$ON_DELAY"  in ''|*[!0-9]*) ON_DELAY=20  ;; esac
        case "$SCR" in
            off) [ $((NOW - SCR_SINCE)) -ge "$OFF_DELAY" ] && SCR_EFF=off ;;
            on)  [ $((NOW - SCR_SINCE)) -ge "$ON_DELAY" ]  && SCR_EFF=on  ;;
        esac
    fi
    if [ "$SCR_EFF" != "$(state_get SCHED)" ]; then
        state_set SCHED "$SCR_EFF"
        log "按屏幕状态调整充电：$([ "$SCR_EFF" = off ] && echo 熄屏慢充 || echo 亮屏正常充)"
    fi

    # 各档参数（温度墙用 raw 立即切换；功率目标用 eff，带延迟）
    if [ "$FAIR" = "1" ]; then
        case "$MODE" in
            1) if [ "$SCR" = "off" ]; then
                   T_UP=$(conf_get LOW_T_UP_OFF 400); T_DOWN=$(conf_get LOW_T_DOWN_OFF 370)
               else
                   T_UP=$(conf_get LOW_T_UP 400); T_DOWN=$(conf_get LOW_T_DOWN 370)
               fi
               if [ "$SCR_EFF" = "off" ]; then PWR=$(conf_get LOW_PWR_W_OFF 15); else PWR=$(conf_get LOW_PWR_W 15); fi
               FMAX=0 ;;
            2) if [ "$SCR" = "off" ]; then
                   T_UP=$(conf_get EXT_T_UP 450); T_DOWN=$(conf_get EXT_T_DOWN 420)
               else
                   T_UP=$(conf_get EXT_T_UP_ON 420); T_DOWN=$(conf_get EXT_T_DOWN_ON 400)
               fi
               PWR=0; FMAX=1 ;;
            3) if [ "$SCR" = "off" ]; then
                   T_UP=$(conf_get CUS_T_UP_OFF 400); T_DOWN=$(conf_get CUS_T_DOWN_OFF 380)
               else
                   T_UP=$(conf_get CUS_T_UP 400); T_DOWN=$(conf_get CUS_T_DOWN 380)
               fi
               if [ "$SCR_EFF" = "off" ]; then PWR=$(conf_get CUS_PWR_W_OFF 50); else PWR=$(conf_get CUS_PWR_W 45); fi
               FMAX=$(conf_get CUS_FORCE_MAX 0) ;;
            5) if [ "$SCR" = "off" ]; then
                   T_UP=$(conf_get BAL_T_UP_OFF 420); T_DOWN=$(conf_get BAL_T_DOWN_OFF 390)
               else
                   T_UP=$(conf_get BAL_T_UP 420); T_DOWN=$(conf_get BAL_T_DOWN 390)
               fi
               if [ "$SCR_EFF" = "off" ]; then PWR=$(conf_get BAL_PWR_W_OFF 45); else PWR=$(conf_get BAL_PWR_W 45); fi
               FMAX=0 ;;
            6) if [ "$SCR" = "off" ]; then
                   T_UP=$(conf_get EXT_T_UP 450); T_DOWN=$(conf_get EXT_T_DOWN 420)
               else
                   T_UP=$(conf_get EXT_T_UP_ON 420); T_DOWN=$(conf_get EXT_T_DOWN_ON 400)
               fi
               PWR=$(conf_get P200_PWR_W 200); FMAX=0 ;;
            *) T_UP=0; T_DOWN=0; PWR=0; FMAX=0 ;;
        esac
    else
        case "$MODE" in
            1) T_UP=$(conf_get LOW_T_UP 400); T_DOWN=$(conf_get LOW_T_DOWN 370)
               PWR=$(conf_get LOW_PWR_W 15); FMAX=0 ;;
            2) T_UP=$(conf_get EXT_T_UP 450); T_DOWN=$(conf_get EXT_T_DOWN 420)
               PWR=0; FMAX=1 ;;
            3) T_UP=$(conf_get CUS_T_UP 400); T_DOWN=$(conf_get CUS_T_DOWN 380)
               PWR=$(conf_get CUS_PWR_W 45); FMAX=$(conf_get CUS_FORCE_MAX 0) ;;
            5) T_UP=$(conf_get BAL_T_UP 420); T_DOWN=$(conf_get BAL_T_DOWN 390)
               PWR=$(conf_get BAL_PWR_W 45); FMAX=0 ;;
            6) T_UP=$(conf_get EXT_T_UP 450); T_DOWN=$(conf_get EXT_T_DOWN 420)
               PWR=$(conf_get P200_PWR_W 200); FMAX=0 ;;
            *) T_UP=0; T_DOWN=0; PWR=0; FMAX=0 ;;
        esac
    fi
    # v3.8.5：强制功率只在自己调档生效；强制最大电流优先级更高。
    #   它按目标 W 换算出电流后越过 MAX_FCC 封顶（上限 CUR_HARD_MA=56000mA），
    #   但仍然受 T_UP/HARD 温度墙和停充逻辑约束。
    FORCE_PWR=0
    PWR_MW=0
    # ★ 自己调（MODE=6，原「200W专用」）：瓦数即目标，电流每拍按电池电压自动换算。
    #   v4.6.0：口侧→电池侧的转换损耗不再让用户调，改成守护自己学
    #   （P200_TRIM 千分比，见下面的闭环），用户只拖一条滑块。
    P200_SET=0
    if [ "$MODE" = "6" ]; then
        _pw6=$(conf_get P200_PWR_W 200)
        case "$_pw6" in ''|*[!0-9]*) _pw6=200 ;; esac
        [ "$_pw6" -lt 45 ] && _pw6=45
        [ "$_pw6" -gt 200 ] && _pw6=200
        P200_SET=$_pw6
        _trim=$(state_get P200_TRIM)
        case "$_trim" in ''|*[!0-9]*) _trim=930 ;; esac
        [ "$_trim" -lt 840 ] && _trim=840
        # ★ v4.12.0：上限就是 1000，不能更高。
        #   1000 = 电池侧目标正好等于滑块值；再往上等于说「电池吃进去的比充电器给的还多」，
        #   能量守恒不允许，写了也只是空头支票，IC 一样不给。
        #   所以高电量掉功率只能从别的层找（见下面的 CV 判定 + 额外节点同步）。
        [ "$_trim" -gt 1000 ] && _trim=1000
        PWR=$(( _pw6 * _trim / 1000 ))
        [ "$PWR" -lt 1 ] && PWR=1
        # 毫瓦级目标：整数瓦会让 59W 掉到 58.x，闭环就永远差 1W
        PWR_MW=$(( _pw6 * _trim ))
        FORCE_PWR=1
    fi
    if [ "$MODE" = "3" ] && [ "$FMAX" != "1" ]; then
        _fw=$(conf_get CUS_FORCE_W 0)
        case "$_fw" in ''|*[!0-9]*) _fw=0 ;; esac
        [ "$_fw" -gt 300 ] && _fw=300
        if [ "$_fw" -gt 0 ]; then
            PWR=$_fw
            FORCE_PWR=1
        fi
    fi

    HARD=$(conf_get HARD_T 470)
    PMASK=$(conf_get PROTO_MASK 0)
    case "$T_UP"    in ''|*[!0-9]*) T_UP=0 ;; esac
    case "$T_DOWN"  in ''|*[!0-9]*) T_DOWN=0 ;; esac
    case "$PWR"     in ''|*[!0-9]*) PWR=0 ;; esac
    case "$HARD"    in ''|*[!0-9]*) HARD=470 ;; esac
    case "$PMASK"   in ''|*[!0-9]*) PMASK=0 ;; esac
    [ "$PMASK" -gt 63 ] && PMASK=63
    # 硬上限不允许被关掉/调到离谱：<300(含旧版的 0) 视为 470，>600 夹到 600
    if [ "$HARD" -lt 300 ]; then HARD=470; elif [ "$HARD" -gt 600 ]; then HARD=600; fi
    # 迟滞保护：恢复线必须低于转直驱线，否则每拍来回切换
    if [ "$T_UP" -gt 0 ] && [ "$T_DOWN" -ge "$T_UP" ]; then T_DOWN=$(( T_UP - 20 )); fi

    TICK=$(( TICK + 1 ))
    FC_APPLY=0            # 本拍的电流目标是否来自 FCCC（决定写成功后更新「实发」）
    # =========================================================
    # v2.5：温度伪装的「全局拉起」巡检
    # ---------------------------------------------------------
    # 这里有两条触发：
    #   ① 每 2 拍（约 6 秒）常规保活巡检 —— 原来每 10 拍（30 秒）太慢，
    #      WebUI 点了开关要等半分钟才生效，体验上就是「要再点一次」。
    #   ② 发现 pending 标记就立刻巡检 —— WebUI 不是靠信号通知的
    #      （USR1 已经被策略重载占用），而是落一个标记文件，这里看到就跑。
    # daemon 在全局 mount ns，由它调 enhance.sh watch 起的 tpspoof
    # 自然就在全局命名空间，不需要 nsenter / su --mount-master。
    # =========================================================
    # v3.8.7：WebUI 和 init 的 mount namespace 可能不同。
    # 关闭温度伪装时 WebUI 只落一个请求文件，这里由 daemon 在全局 ns 真正 unmount。
    _tp_rq=/data/adb/iqoo_gt.restore_req
    if [ -f "$_tp_rq" ] && [ -f "$MODDIR/ext/tpspoof.sh" ]; then
        if TP_IN_DAEMON=1 sh "$MODDIR/ext/tpspoof.sh" _restore_only >/dev/null 2>&1; then
            rm -f "$_tp_rq" 2>/dev/null
            log "温度伪装：已按 WebUI 请求完成全局还原"
        else
            # 保留请求，下一拍继续试；同时保持 ACTIVE，避免温度保护失效。
            log "温度伪装：全局还原仍有残留，下一拍重试"
        fi
    fi

    # v3.8.8：某些设备 unmount 永远失败，tpspoof 会把伪装源改成真实温度
    # 并留下 passthrough 标记。这里在全局 ns 定期刷新，避免温度变化后又变旧值。
    if [ -f "$MODDIR/ext/run/passthrough" ] && [ "$(tp_conf_get BATT_ON 0)" != "1" ]; then
        [ $(( TICK % 5 )) -eq 0 ] && ( TP_IN_DAEMON=1 sh "$MODDIR/ext/tpspoof.sh" passthrough >/dev/null 2>&1 & )
    fi

    _need_watch=0
    # v3.9.0：温度伪装自己已有低频循环；这里保留每 2 拍（约 6 秒）兜底巡检。
    # 不能放宽到 15 秒：WebUI 关闭温度后，若 unmount 失败需要尽快重试；
    # 且 pending 标记虽然每拍都看，但拉起仍要等巡检。
    [ $(( TICK % 2 )) -eq 0 ] && _need_watch=1
    # PENDING 是 tpspoof 的 $RUN/pending，即模块 ext/run/pending；
    # 旧版检查的是模块根目录的 run/pending（根本不存在），WebUI 点开关后
    # 要白等最多 15 秒才被巡检拉起。
    [ -f "$MODDIR/ext/run/pending" ] && _need_watch=1
    if [ "$_need_watch" = "1" ]; then
        [ -d "$DCHG" ] || ensure_votable >/dev/null 2>&1
        # 让 watch 及它拉起的 tpspoof 知道自己在全局 ns，关闭时不要再向自己发请求。
        [ -f "$MODDIR/ext/enhance.sh" ] && ( TP_IN_DAEMON=1 sh "$MODDIR/ext/enhance.sh" watch >/dev/null 2>&1 & )
    fi

    read_all
    EV="IDLE"; SET=""

    # ★ v3.6：单次充电上限（按电量停充）
    #   SOC_LIMIT=0 关闭；50~100 到点停充；拔掉充电器后清掉保持标记，
    #   下次插上重新判断（低于上限就继续充）
    SOC_LIM=$(conf_get SOC_LIMIT 0)
    case "$SOC_LIM" in ''|*[!0-9]*) SOC_LIM=0 ;; esac
    if [ "$SOC_LIM" != "0" ] && { [ "$SOC_LIM" -lt 50 ] || [ "$SOC_LIM" -gt 100 ]; }; then SOC_LIM=0; fi
    SOC_HOLD=$(state_get SOC_HOLD)
    [ "$SOC_HOLD" = "1" ] || SOC_HOLD=0
    if [ "$UON" != "1" ] && [ "$SOC_HOLD" = "1" ]; then
        state_set SOC_HOLD 0
        SOC_HOLD=0
    fi

    # ★ v2.4：维护快照需要的两个慢变字段（不 fork）
    case "$MODE" in
        1) MODE_NAME="低温慢充" ;;
        5) MODE_NAME="均衡" ;;
        2) MODE_NAME="极速快充" ;;
        3) MODE_NAME="自己调" ;;
        6) MODE_NAME="自己调" ;;
        *) MODE_NAME="交给手机" ;;
    esac
    DM=1

    # ---- 低温档防“憋停”：限流太小/充电器不接受时，BMS 会直接停充 ----
    # 连续 4 拍（约 12 秒）插着电却没在充电、电量又不高，就先放开限流 30 秒，
    # 让手机和充电器重新握手，再按设定功率接管。
    if [ "$MODE" = "1" ] && [ "$UON" = "1" ] && [ -n "$APPLIED" ] && \
       [ "${SOC:-0}" -lt 95 ] && [ "$ST" != "Charging" ] && [ "$ST" != "Full" ]; then
        LOW_STOP_N=$(( LOW_STOP_N + 1 ))
        if [ "$LOW_STOP_N" -ge 4 ]; then
            force_off; upper_set "$ORIG"; APPLIED=""; RAMP_CUR=""
            LOW_GUARD_UNTIL=$(( $(date +%s) + 30 ))
            LOW_STOP_N=0
            log "充电被限流憋停了，先放开 30 秒让手机重新握手"
        fi
    else
        LOW_STOP_N=0
    fi

    # ================= Vivo iQOO充电管理、温度伪装 增强层：温度诚信号保护 =================
    # tpoff（温度伪装）运行时会把 $BAT/temp 写成伪造值。若不处理，下面所有温度墙
    # 判断都基于假数据 ⇒ HARD_T 永久失效 ⇒ 这是最危险的"假保护"。
    # 因此：EXT_TPOFF_ACTIVE=1 时，改用 thermal_zone 实体传感器读数覆盖 TB。
    # 读不到真实温度时不覆盖、并记一次日志（此时退化为"原厂温度保护 + 伪装"，
    # 用户需自行承担风险；不会静默假装一切正常）。
    if [ "$(state_get EXT_TPOFF_ACTIVE)" = "1" ]; then
        # v3.9.0：走 8 秒缓存。旧版每 3 秒直接 real_temp()，会遍历所有
        # thermal_zone（几十个 cat/awk），开着伪装时 CPU 一直下不来。
        _rt=$(real_temp_cached)
        case "$_rt" in
            ''|*[!0-9]*)
                TB=""  # 真实温度不可验证时，禁止继续使用被伪装的 battery/temp
                # 标记为“真实值模式”，快照里的 realTemp 会输出 0（界面显示 —），
                # 而不是把 battery/temp 的伪装值当成真实温度显示。
                TEMP_REAL=1
                if [ "$(state_get RT_WARNED)" != "1" ]; then
                    log "开着温度伪装但读不到真实温度，先暂停控电以防过热"
                    state_set RT_WARNED 1
                fi ;;
            *)
                [ "$(state_get RT_WARNED)" = "1" ] && state_set RT_WARNED 0
                # 必须无条件用真实传感器覆盖：旧写法只在「真实 > 伪装」时替换，
                # 用户把伪装温度设得比真实高（例如真实 35℃、伪装 45℃）时，
                # TB 仍是 45℃，界面“真实温度”和温度墙全都在用假值。
                TB="$_rt"
                TEMP_REAL=1 ;;
        esac
    else
        [ "$(state_get RT_WARNED)" = "1" ] && state_set RT_WARNED 0
        TEMP_REAL=0
    fi
    # =================================================================

    case "$TB" in
        ''|*[!0-9]*) TEMP_VALID=0 ;;
        *)
            # 电池温度按 0.1℃ 计，超出合理范围的数字同样视为传感器异常。
            if [ "${#TB}" -gt 4 ] || [ "$TB" -gt 1200 ]; then
                TEMP_VALID=0
            else
                TEMP_VALID=1
                [ "$(state_get TEMP_WARNED)" = "1" ] && state_set TEMP_WARNED 0
            fi ;;
    esac

    # ★ v3.8.6：温度余量冲刺。
    #   v3.8.5 的「强制功率」是常开；这个策略只在电池电量还低、温度离停充线
    #   还有余量时临时把目标抬到 CUS_BOOST_W，接近温度线自动回落到普通功率。
    #   硬停线、HARD_T、充电上限都不变；不是永久绕过温度保护。
    BOOST_ACTIVE=0
    BOOST_W=0
    _prev_boost=$(state_get BOOST_ACTIVE)
    [ "$_prev_boost" = "1" ] || _prev_boost=0
    if [ "$MODE" = "3" ] && [ "$FMAX" != "1" ] && [ "$FORCE_PWR" != "1" ] && [ "$TEMP_VALID" = "1" ]; then
        _bw=$(conf_get CUS_BOOST_W 0)
        case "$_bw" in ''|*[!0-9]*) _bw=0 ;; esac
        [ "$_bw" -gt 300 ] && _bw=300
        _bs=$(conf_get CUS_BOOST_SOC 80)
        case "$_bs" in ''|*[!0-9]*) _bs=80 ;; esac
        [ "$_bs" -lt 1 ] && _bs=80
        [ "$_bs" -gt 100 ] && _bs=100
        _bm=$(conf_get CUS_BOOST_MARGIN 20)
        case "$_bm" in ''|*[!0-9]*) _bm=20 ;; esac
        [ "$_bm" -gt 50 ] && _bm=50
        if [ "$_bw" -gt 0 ] && [ "${SOC:-0}" -lt "$_bs" ] && [ "${T_UP:-0}" -gt 0 ]; then
            _b_on=$(( T_UP - _bm ))
            [ "$_b_on" -lt 0 ] && _b_on=0
            # 退出线固定在进入线上方 0.5℃，形成迟滞；余量很小时也不会低过进入线。
            _b_off=$(( _b_on + 5 ))
            [ "$_b_off" -gt "$T_UP" ] && _b_off=$T_UP
            _b_thr=$_b_on
            [ "$_prev_boost" = "1" ] && _b_thr=$_b_off
            if [ "${TB:-0}" -le "$_b_thr" ]; then
                PWR=$_bw
                FORCE_PWR=1
                BOOST_ACTIVE=1
                BOOST_W=$_bw
            fi
        fi
    fi
    if [ "$BOOST_ACTIVE" = "1" ] && [ "$_prev_boost" != "1" ]; then
        log "温度余量冲刺：${TB} 低于 ${T_UP}，本拍临时抬到 ${BOOST_W}W"
    elif [ "$BOOST_ACTIVE" != "1" ] && [ "$_prev_boost" = "1" ]; then
        log "温度余量冲刺：温度或电量接近边界，回到普通功率"
    fi
    # 冲刺进入/退出时不要沿用上一拍的慢 ramp：进入要立刻抬，退出要立刻降，
    # 否则退出后还会用 22A 继续跑几十秒，温度会顶到墙。
    [ "$BOOST_ACTIVE" != "$_prev_boost" ] && RAMP_CUR=""
    state_set BOOST_ACTIVE "$BOOST_ACTIVE"
    state_set BOOST_W "$BOOST_W"

    # ★ v3.8.2：上限被关闭/调高后，由守护自己释放停充。
    #   不能在 ctl 里直接 keep_off——守护内存里 DIRECT 仍是 1，下一拍会把它
    #   当成「温度停充被外部放开」，在 40~47℃ 又 keep_on，出现「关了上限还停充」。
    #   也不能在 ≥HARD 时放开——那是温度保护，放开会满流充电升温。
    if [ "$DIRECT" = "1" ]; then
        _src=$(state_get DIRECT_SRC)
        # 老版本升级上来没有 DIRECT_SRC：按 SOC_HOLD 推断一次
        [ -n "$_src" ] || { [ "$SOC_HOLD" = "1" ] && _src=soc; }
        if [ "$_src" = "soc" ]; then
            _dh=$(conf_get HARD_T 470)
            case "$_dh" in ''|*[!0-9]*) _dh=470 ;; esac
            [ "$_dh" -lt 300 ] && _dh=470
            [ "$_dh" -gt 600 ] && _dh=600
            soc_limit_apply "$SOC_LIM" "${SOC:-0}" soc "${TB:-0}" "$_dh"
            case $? in
                1) log "充电上限已关闭或调高（当前 ${SOC}%），已恢复充电" ;;
                2) log "充电上限已取消，但温度 ${TB} 已到硬停线，继续停充降温" ;;
                3) log "充电上限已取消，但停充没放开，下一拍重试" ;;
            esac
        fi
    fi

    NAT=0   # 每拍重置（0 = 本拍没算/未知）：否则极致档、直驱、未插电等分支不加 NAT=$(natural_fcc)，
            # CSV 的 natural_ma 列会残留上一拍的旧值，分析时会读错
    if [ -z "$SOC" ] && [ "$(state_get SOC_WARNED)" != "1" ]; then
        # v1.0.3：文案与实际行为对齐。keep_on 在 SOC 无效时是「直接跳过本拍」，
        # 不再有任何 50% 兜底（兜底会在电量未知时误压电流，比不动作更危险）。
        log "读不到电量，这轮先不接管停充"
        state_set SOC_WARNED 1
    fi
    POLICY_RAMP=""
    POLICY_DIRECT=0

    # ---- 策略（AI 创造模式）：硬上限优先、原厂档/未插电不应用 ----
    if [ "$POLICY_RELOAD" = "1" ]; then
        POLICY_RELOAD=0
        # 用户可能刚下载好了 jq：重载时复查一次（平时不每拍 fork）
        if [ "$JQ_OK" = "0" ] && jq_ready; then
            JQ_OK=1
            log "设置解析功能已就绪"
        fi
        log "收到刷新，重新读取设置"
    fi
    if [ "$MODE" != "4" ] && [ "$UON" = "1" ] && [ "$TEMP_VALID" = "1" ] && { [ "$HARD" -le 0 ] || [ "$TB" -lt "$HARD" ]; }; then
        apply_policies
    fi

    # ---- 充电协议位图（与温度逻辑无关的静态偏好：非原厂档 + 实际插电时才施加）----
    #   只在值有变化时写一次，避免每 3 秒重复写 debugfs。
    if [ "$MODE" != "4" ] && [ "$UON" = "1" ]; then
        CURP=$(rd "$PROTO")
        if [ "$PMASK" -eq 0 ]; then
            if [ "$PROTO_TOUCHED" = "1" ]; then
                proto_off; PROTO_TOUCHED=0; log "快充协议已交回手机"
            fi
        else
            WANT="0x$(printf '%x' "$PMASK")"
            if [ "$CURP" != "$WANT" ]; then
                proto_on "$PMASK" && PROTO_TOUCHED=1
                log "快充协议已按设置切换"
            fi
        fi
    fi

    if [ "$MODE" = "4" ]; then
        # ---------------- 原厂档：彻底不干预 ----------------
        if [ "$DIRECT" = "1" ]; then
            keep_off; upper_set "$ORIG"; DIRECT=0; state_set DIRECT 0; state_set DIRECT_SRC ""; EV="STOCK_RELEASE"
        fi
        if [ -n "$APPLIED" ] || [ "$PROTO_TOUCHED" = "1" ] || [ "$(rd $DCHG/force_active)" = "1" ] || [ "$(rd $KEEPSOC/force_active)" = "1" ]; then
            keep_off; force_off; proto_off; PROTO_TOUCHED=0; EV="STOCK_RELEASE"
        fi
        APPLIED=""
        RAMP_CUR=""
    else
        if [ "$UON" != "1" ]; then
            # ---------------- 未插电：释放一切 ----------------
            if [ "$DIRECT" = "1" ]; then
                keep_off; upper_set "$ORIG"; DIRECT=0; state_set DIRECT 0; state_set DIRECT_SRC ""
            fi
            keep_off; force_off; APPLIED=""; RAMP_CUR=""
            EV="UNPLUGGED"
        elif [ "$TEMP_VALID" != "1" ]; then
            # 温度未知不能当作 0℃：释放模块控制权，交还原厂温控/充电策略。
            keep_off; force_off; upper_set "$ORIG"
            DIRECT=0; state_set DIRECT 0; state_set DIRECT_SRC ""
            APPLIED=""; RAMP_CUR=""
            EV="TEMP_INVALID"
            if [ "$(state_get TEMP_WARNED)" != "1" ]; then
                log "读不到电池温度，先交回手机温控，恢复后自动继续"
                state_set TEMP_WARNED 1
            fi
        elif [ "$HARD" -gt 0 ] && [ "$TB" -ge "$HARD" ]; then
            # ---------------- 全局硬上限：立刻转直驱 ----------------
            # ★ v3.8.2：和 DIRECT 分支一样要自检 keep。外部（ctl release / 重装 /
            #   内核重置）把 keep 清掉后，内存里 DIRECT 还是 1，会「显示在停充、
            #   实际满流充电」。keep 不在就补写。
            if [ "$DIRECT" != "1" ] || ! keep_active; then
                if enter_direct; then
                    EV="HARD_DIRECT"; log "温度偏高（${TB}），已暂停充电降温（电量 ${SOC}%）"
                else
                    EV="DIRECT_FAIL"
                fi
            else
                EV="HARD_DIRECT"
            fi
        elif [ "$SOC_LIM" != "0" ] && [ "${SOC:-0}" -ge "$SOC_LIM" ]; then
            # ---------------- 充电上限：到设定电量自动停充 ----------------
            if [ "$SOC_HOLD" != "1" ] || ! keep_active; then
                if keep_on "$SOC"; then
                    SOC_HOLD=1
                    state_set SOC_HOLD 1
                    DIRECT=1; state_set DIRECT 1
                    state_set DIRECT_SRC soc
                    EV="SOC_HOLD"
                    [ "$SOC_LOGGED" = "$SOC_LIM" ] || {
                        log "充到 ${SOC}%，已达到设定上限 ${SOC_LIM}%，已停止充电"
                        SOC_LOGGED="$SOC_LIM"; state_set SOC_LOGGED "$SOC_LIM"
                    }
                else
                    EV="SOC_HOLD_FAIL"
                    [ "$SOC_LOGGED" = "fail$SOC_LIM" ] || {
                        log "到 ${SOC}% 了，但这台手机停不住充电（没找到可用的停充通道）"
                        SOC_LOGGED="fail$SOC_LIM"; state_set SOC_LOGGED "fail$SOC_LIM"
                    }
                fi
            else
                EV="SOC_HOLD"
            fi
        elif [ "$DIRECT" = "1" ]; then
            # ---------------- 直驱中：等温度降下来再恢复充电 ----------------
            #  ★★ 2026-10-16 修（v1.2.4）：这里必须【自检并补写】keep！——
            #     keep 是内核态，可能被外部清掉：网页端「一键交还官方」= ctl.sh release、
            #     重装时的 ctl.sh stop、内核重置… 而守护内存里的 DIRECT 还是 1
            #     ⇒ 会一直停在 DIRECT_HOLD 却其实没直驱
            #     （实机现象：模块自报 direct=1，内核 keep=0/0，电池在 3.3A 充电）
            if [ "$POLICY_DIRECT" != "1" ] && [ "$SOC_HOLD" != "1" ] && [ "${TB:-0}" -le "$T_DOWN" ] && [ "${TB:-0}" -lt "$HARD" ]; then
                # ★ v2.9.1：恢复前先把停充前的限流顶回去，再放开 keep。
                #   下一拍正常逻辑会把它抬到新目标，这一拍不会满流。
                _DL=$(state_get DIRECT_LIMIT); case "$_DL" in ''|*[!0-9]*) _DL=0 ;; esac
                if [ "$_DL" -gt 0 ]; then
                    force_on "$_DL" && APPLIED="$_DL"
                fi
                state_set DIRECT_LIMIT 0
                keep_off; upper_set "$ORIG"; DIRECT=0; state_set DIRECT 0; state_set DIRECT_SRC ""
                RAMP_CUR=""
                EV="RESUME"
                log "温度降到 ${TB}，已恢复充电"
            elif ! keep_active; then
                if keep_on "$SOC"; then
                    state_set DIRECT 1
                    EV="DIRECT_REARM"
                    log "停充被别人放开了，已重新接管（电量 ${SOC}%）"
                else
                    DIRECT=0; state_set DIRECT 0; state_set DIRECT_SRC ""
                    EV="DIRECT_FAIL"
                    log "重新接管停充没成功"
                fi
            else
                EV="DIRECT_HOLD"
            fi
        else
            # ---------------- 充电中：判温度墙 + 功率/电流目标 ----------------
            # 防御：若内核里还残留着直驱的 keep（例如上次守护被强杀），先释放
            [ "$(rd $KEEPSOC/force_active)" = "1" ] && { keep_off; log "发现上次残留的停充接管，已自动放开"; }
            # 电量低于上限（或上限已关）时清掉上次的停充记忆
            [ "$SOC_HOLD" = "1" ] && { SOC_HOLD=0; state_set SOC_HOLD 0; }
            [ -n "$SOC_LOGGED" ] && { SOC_LOGGED=""; state_set SOC_LOGGED ""; }
            # ================= ★ v2.9 修复：FCCC 必须【先算】再判温度墙 =================
            #  旧版把这一层写在温度墙之后 ⇒ 温度一到档位软墙（低温 40℃ / 极致 42℃ /
            #  自控 42℃）就直接「停充」，而 FCCC 的降档线默认是 43℃ —— 永远到不了，
            #  再加上目标电流被 MAX_FCC 封顶（默认就等于本档上限），整层看起来完全没生效。
            #  现在：FCCC 开着时由它做「降流」这道软墙（越线按 85/65/45% 往下让），
            #  只有 HARD_T（硬上限）才真的停充；关掉 FCCC 则完全回到旧行为。
            FC_EN=$(conf_get FCCC_ENABLE 0)
            # 强制功率是「越顶」策略：这一拍先不让 FCCC 把目标压回 MAX_FCC
            [ "$FORCE_PWR" = "1" ] && FC_EN=0
            case "$FC_EN" in 1) ;; *) FC_EN=0 ;; esac
            case "$MODE" in 2|3|5) ;; *) FC_EN=0 ;; esac
            FC_PCT=100; FC_TGT=0; FC_WANT=0; FC_STG_OUT=0; FC_MD=3; FC_LAST=0
            if [ "$FC_EN" = "1" ]; then
                FC_TGT=$(conf_get FCCC_TARGET_MA 12000)
                FC_UP=$(conf_get FCCC_TEMP_UP 430)
                FC_DN=$(conf_get FCCC_TEMP_DOWN 400)
                FC_DZ=$(conf_get FCCC_DEADZONE 200)
                FC_CL=$(conf_get FCCC_MAX_CLAMP 0)
                FC_MD=$(conf_get FCCC_MODE 3)
                case "$FC_TGT" in ''|*[!0-9]*) FC_TGT=12000 ;; esac
                case "$FC_UP"  in ''|*[!0-9]*) FC_UP=430 ;; esac
                case "$FC_DN"  in ''|*[!0-9]*) FC_DN=400 ;; esac
                case "$FC_DZ"  in ''|*[!0-9]*) FC_DZ=200 ;; esac
                case "$FC_CL"  in ''|*[!0-9]*) FC_CL=0 ;; esac
                case "$FC_MD"  in 1|2|3) ;; *) FC_MD=3 ;; esac
                [ "$FC_TGT" -lt 500 ] && FC_TGT=500
                [ "$FC_TGT" -gt "$CUR_HARD_MA" ] && FC_TGT=$CUR_HARD_MA
                [ "$FC_UP" -lt 200 ] && FC_UP=200
                [ "$FC_UP" -gt 1000 ] && FC_UP=1000
                # 降档线不能高过硬上限，否则「降档」永远发生在硬停之后（等于没有）
                # HARD_T=0 表示不设硬上限，这时不能拿它去压降档线
                if [ "$HARD" -gt 0 ] && [ "$FC_UP" -ge "$HARD" ]; then FC_UP=$(( HARD - 10 )); fi
                [ "$FC_UP" -lt 200 ] && FC_UP=200
                # 安全优先：降档线不高于本档软墙 —— 接管软墙不等于把软墙抬高，
                # 否则用户设 42℃ 停充、FCCC 填 43℃，会以满电流多冲 1℃
                if [ "${T_UP:-0}" -gt 0 ] && [ "$FC_UP" -gt "$T_UP" ]; then FC_UP=$T_UP; fi
                [ "$FC_DN" -ge "$FC_UP" ] && FC_DN=$(( FC_UP - 20 ))
                [ "$FC_DN" -lt 150 ] && FC_DN=150
                # 本层封顶 = min(FCCC_MAX_CLAMP, MAX_FCC)；MAX_FCC 永远是一把手
                FC_MX=$(conf_get MAX_FCC 17600)
                case "$FC_MX" in ''|*[!0-9]*|0) FC_MX=17600 ;; esac
                FC_CAP=$FC_MX
                if [ "$FC_CL" -gt 0 ] && [ "$FC_CL" -lt "$FC_CAP" ]; then FC_CAP=$FC_CL; fi
                # 当前档位的功率上限同样要遵守：不能让 FCCC 把电流抬过用户设的瓦数
                if [ "${PWR:-0}" -gt 0 ]; then
                    _fc_vm=${VM:-0}; [ "$_fc_vm" -gt 0 ] || _fc_vm=4300
                    _fc_pcap=$(( PWR * 1000000 / _fc_vm ))
                    [ "$_fc_pcap" -lt 500 ] && _fc_pcap=500
                    [ "$_fc_pcap" -lt "$FC_CAP" ] && FC_CAP=$_fc_pcap
                fi
                [ "$FC_TGT" -gt "$FC_CAP" ] && FC_TGT=$FC_CAP
                # ---- 温度分档（TB 单位 0.1℃）----
                if [ "$FC_MD" = "2" ]; then
                    # 逐级降档：越降档线降一档，跌回恢复线升一档（带记忆）
                    FC_ST=$(state_get FCCC_STAGE); case "$FC_ST" in ''|*[!0-9]*) FC_ST=0 ;; esac
                    if [ "${TB:-0}" -ge "$FC_UP" ]; then
                        [ "$FC_ST" -lt 3 ] && FC_ST=$(( FC_ST + 1 ))
                        state_set FCCC_STAGE "$FC_ST"
                    elif [ "${TB:-0}" -le "$FC_DN" ]; then
                        [ "$FC_ST" -gt 0 ] && FC_ST=$(( FC_ST - 1 ))
                        state_set FCCC_STAGE "$FC_ST"
                    fi
                    case "$FC_ST" in 0) FC_PCT=100 ;; 1) FC_PCT=70 ;; 2) FC_PCT=45 ;; *) FC_PCT=30 ;; esac
                    FC_STG_OUT=$FC_ST
                elif [ "$FC_MD" = "3" ]; then
                    # 四段阶梯：越档线 85/65/45%，跌回恢复线才回 100%
                    if   [ "${TB:-0}" -ge "$(( FC_UP + 40 ))" ]; then FC_PCT=45
                    elif [ "${TB:-0}" -ge "$(( FC_UP + 20 ))" ]; then FC_PCT=65
                    elif [ "${TB:-0}" -ge "$FC_UP" ];           then FC_PCT=85
                    elif [ "${TB:-0}" -le "$FC_DN" ];           then FC_PCT=100
                    else
                        # 升/降两条线之间：保持上一拍档位，不来回跳
                        FC_PV=$(state_get FCCC_LAST); case "$FC_PV" in ''|*[!0-9]*) FC_PV=0 ;; esac
                        if [ "$FC_PV" -gt 0 ]; then
                            FC_W=$(( FC_PV * 100 / FC_TGT ))
                            if   [ "$FC_W" -ge 90 ]; then FC_PCT=100
                            elif [ "$FC_W" -ge 75 ]; then FC_PCT=85
                            elif [ "$FC_W" -ge 55 ]; then FC_PCT=65
                            else FC_PCT=45; fi
                        fi
                    fi
                fi
                FC_WANT=$(( FC_TGT * FC_PCT / 100 ))
                [ "$FC_WANT" -lt 500 ] && FC_WANT=500
                [ "$FC_WANT" -gt "$FC_CAP" ] && FC_WANT=$FC_CAP
                # ---- 死区：变化太小就沿用上一拍，不写节点 ----
                FC_LAST=$(state_get FCCC_LAST); case "$FC_LAST" in ''|*[!0-9]*) FC_LAST=0 ;; esac
                if [ "$FC_LAST" -gt 0 ]; then
                    FC_D=$(( FC_WANT - FC_LAST )); [ "$FC_D" -lt 0 ] && FC_D=$(( -FC_D ))
                    [ "$FC_D" -lt "$FC_DZ" ] && FC_WANT=$FC_LAST
                fi
                # 档位（给网页端显示）：模式 2 用逐级记忆的真实档位；
                # 模式 1/3 没有记忆，按「实发 / 目标」折算，比只看模式更真实
                FC_W=$(( FC_WANT * 100 / FC_TGT ))
                if [ "$FC_MD" = "3" ]; then
                    if   [ "$FC_W" -ge 95 ]; then FC_STG_OUT=0
                    elif [ "$FC_W" -ge 75 ]; then FC_STG_OUT=1
                    elif [ "$FC_W" -ge 55 ]; then FC_STG_OUT=2
                    else FC_STG_OUT=3; fi
                fi
            fi
            # ---- 温度软墙：FCCC 开着时交给它降流，只有硬上限（前面已判）才停充 ----
            if [ "${TB:-0}" -ge "$T_UP" ] && [ "$FC_EN" != "1" ]; then
                if enter_direct; then
                    EV="ENTER_DIRECT"
                    log "温度到 ${TB}，已暂停充电降温（电量 ${SOC}%）"
                else
                    EV="DIRECT_FAIL"
                fi
            else
                if [ "$MODE" = "1" ] && [ "$(date +%s)" -lt "${LOW_GUARD_UNTIL:-0}" ]; then
                    # 还在“重新握手”窗口：先完全不限流
                    PWR=0; EV="LOW_RECOVER"
                fi
                if [ "$FMAX" = "1" ]; then
                    SET=$(conf_get MAX_FCC 17600)
                    case "$SET" in ''|*[!0-9]*) SET=17600 ;; esac
                    # 模块允许的最大电流就是 CUR_HARD_MA（56000mA）；更大的历史脏值统一夹回。
                    [ "$SET" -gt "$CUR_HARD_MA" ] && SET=$CUR_HARD_MA
                    EV="CHARGE_MAX"
                    RAMP_CUR=""
                elif [ "$PWR" -le 0 ]; then
                    # 功率上限 = 0 ⇒ 【不限制电流】：模块完全不写 force，只保留温度墙
                    # （注意：绝不能当成"上限 0mA"，那会等于停止充电）
                    SET=""; EV="NO_CAP"; RAMP_CUR=""
                    if [ -n "$APPLIED" ] || [ "$(rd $DCHG/force_active)" = "1" ]; then
                        force_off; APPLIED=""
                    fi
                else
                    NAT=$(natural_fcc)
                    case "$NAT" in ''|*[!0-9]*) NAT=0 ;; esac
                    [ "$VM" -gt 0 ] || VM=4300
                    MAXFCC=$(conf_get MAX_FCC 17600)
                    case "$MAXFCC" in ''|*[!0-9]*|0) MAXFCC=17600 ;; esac
                    if [ "${PWR_MW:-0}" -gt 0 ] && [ "$MODE" = "6" ]; then
                        CAP=$(( PWR_MW * 1000 / VM ))
                    else
                        CAP=$(( PWR * 1000000 / VM ))
                    fi
                    # 低温档兜底：再低也要留够维持充电的电流，避免“限流限到停充”
                    if [ "$MODE" = "1" ] && [ "$CAP" -lt 1800 ]; then CAP=1800; fi
                    if [ "$FORCE_PWR" = "1" ]; then
                        # v4.4.9：不再夹 30A。200W 在单电芯 3.6V 时要 55556mA，
                        # 夹 30A 会把它锁在 130W 左右。改由 CUR_HARD_MA 兜底。
                        [ "$CAP" -gt "$CUR_HARD_MA" ] && CAP=$CUR_HARD_MA
                    else
                        [ "$CAP" -gt "$MAXFCC" ] && CAP=$MAXFCC
                    fi
                    # ★ v4.12.0：高电量贴顶判定（用户反馈「电量越高功率越低」）。
                    #   锂电的 CV（恒压）段是物理，改不了：电芯到截止电压后电流必须降，
                    #   这一段模块写多大都进不去。但厂家通常在物理墙之前就提前压流
                    #   （70% 左右开始阶梯降），这一段是策略，能抢。
                    #   判据取物理特征而不是 SOC 阈值（见下面 SET 算完之后那一段）：
                    #   写着 SET 却只跑出 7 成电流、连续几拍 → 就是充电 IC 在限流。
                    #   命中就锁住补偿，让 TRIM 自己回落到 1000，不再拿大电流白烧电芯。
                    CEIL=$(state_get CV_CEIL)
                    case "$CEIL" in ''|*[!0-9]*) CEIL=0 ;; esac
                    # ★ v4.6.0：自己调档的功率闭环。
                    #   用户设定的是「首页看到的充电功率」（充电口口径），模块写的是电池侧电流，
                    #   中间差一个 buck + 线材的损耗（5~8%，各机型不同）。这里按实测误差
                    #   慢慢调 P200_TRIM（电池侧目标 = 设定 × TRIM/1000），收敛后
                    #   设 59W 首页就是 59W，用户不用管折算。
                    if [ "$MODE" = "6" ] && [ "${P200_SET:-0}" -gt 0 ] && [ "${ST:-}" = "Charging" ] \
                       && [ "${PWI:-0}" -ge $(( P200_SET / 2 )) ] && [ "${FC_EN:-0}" != "1" ]; then
                        _tr=$(state_get P200_TRIM)
                        case "$_tr" in ''|*[!0-9]*) _tr=930 ;; esac
                        _rel=$(( (P200_SET - PWI) * 1000 / P200_SET ))
                        # 死区 1.2%：功率本身有小幅抖动，再小就来回追了
                        if [ "$CEIL" = "1" ]; then
                            # 已经在恒压段：TRIM 停住不追。此时它本来就顶在 995+，
                            # 再调只是让节点值来回抖，功率一点都不会多。
                            :
                        elif [ "$_rel" -gt 12 ] || [ "$_rel" -lt -12 ]; then
                            _adj=$(( _tr * _rel / 1000 / 8 ))
                            [ "$_adj" -gt 25 ] && _adj=25
                            [ "$_adj" -lt -25 ] && _adj=-25
                            _tr=$(( _tr + _adj ))
                            [ "$_tr" -lt 840 ] && _tr=840
                            [ "$_tr" -gt 1000 ] && _tr=1000
                            state_set P200_TRIM "$_tr"
                        fi
                    fi
                    BOOST_SOC=$(conf_get BOOST_MAX_SOC 0)
                    case "$BOOST_SOC" in ''|*[!0-9]*) BOOST_SOC=0 ;; esac
                    if [ "$NAT" -gt 0 ] || [ -n "$GEN_PWR" ]; then
                        # ★ 2026-10-21：默认【抬到 CAP】，不再与厂家目标取 min
                        #   旧逻辑 min(CAP,NAT) 会被厂家动态目标（2700~7400mA）拖住，
                        #   实测设 40W 只有 29W。BOOST_MAX_SOC>0 时到线回落为厂家渐降。
                        if [ "$NAT" -le 0 ]; then
                            # 通用通道（本机没有 DCHG_FCC）：没有厂家目标，直接按目标功率
                            TGT=$CAP; EV="CHARGE_CAP"
                        elif [ "$BOOST_SOC" -gt 0 ] && [ "${SOC:-0}" -ge "$BOOST_SOC" ]; then
                            if [ "$CAP" -lt "$NAT" ]; then TGT=$CAP; else TGT=$NAT; fi
                            EV="CHARGE_TAPER"
                        else
                            TGT=$CAP; EV="CHARGE_CAP"
                        fi
                        # 慢抬 / 慢降：每拍最多走 RAMP_STEP_MA，避免亮熄屏切换时功率阶跃
                        STEP=${POLICY_RAMP:-$(conf_get RAMP_STEP_MA 500)}
                        case "$STEP" in ''|*[!0-9]*) STEP=500 ;; esac
                        # 200W 档电流大（可达 20A+），500mA/拍要爬两分钟；
                        # 用户没自定义步长时抬到 2000mA/拍（约 30 秒到位），温度墙照旧每拍生效
                        if [ "$MODE" = "6" ] && [ -z "$POLICY_RAMP" ] && [ "$STEP" -lt 2000 ]; then
                            STEP=2000
                        fi
                        if [ "$FAIR" = "1" ] && [ -n "$RAMP_CUR" ] && [ "$STEP" -gt 0 ] && [ "$RAMP_CUR" -ne "$TGT" ]; then
                            D=$(( TGT - RAMP_CUR ))
                            if [ "$D" -gt "$STEP" ]; then
                                RAMP_CUR=$(( RAMP_CUR + STEP ))
                            elif [ "$D" -lt "-$STEP" ]; then
                                RAMP_CUR=$(( RAMP_CUR - STEP ))
                            else
                                RAMP_CUR=$TGT
                            fi
                            EV="CHARGE_RAMP"
                        else
                            RAMP_CUR=$TGT
                        fi
                        SET=$RAMP_CUR
                        # ★ v4.12.0：恒压段判定（放在 SET 算完之后，用当拍目标 + 上一拍实测）。
                        #   写着 SET 却只跑出不到 72% 的电流，连续 4 拍（约 12 秒）就认定
                        #   是充电 IC 在限流（CV 段或厂家策略墙），此时再放补偿只是白烧电芯。
                        #   另外加一条绝对电压兜底：>6V 必是双电芯串联。
                        # 守卫只用「有实际电流」，不能用 PWI >= 设定一半：
                        # 真掉到一半以下的时候才是要判的时候，用 PWI 守卫等于自己把判定关掉。
                        if [ "$MODE" = "6" ] && [ "${ST:-}" = "Charging" ] \
                           && [ "${SET:-0}" -gt 0 ] && [ "${IM:-0}" -gt 300 ]; then
                            _cum=$(state_get CV_CEIL); case "$_cum" in 1) ;; *) _cum=0 ;; esac
                            _cc=$(state_get CV_CNT); case "$_cc" in ''|*[!0-9]*) _cc=0 ;; esac
                            _trnow=$(state_get P200_TRIM); case "$_trnow" in ''|*[!0-9]*) _trnow=930 ;; esac
                            _pct=$(( IM * 100 / SET ))
                            # 电压硬顶：>6V 必是双电芯串联，每芯 4.45V
                            if [ "$VM" -gt 6000 ]; then [ "$VM" -ge 8830 ] && _cum=1; else [ "$VM" -ge 4390 ] && _cum=1; fi
                            if [ "$_cum" = "1" ]; then
                                # 已判定到墙：只有功率真的回来了才解锁，避免来回抖
                                [ "$_pct" -ge 92 ] && { _cum=0; _cc=0; }
                            elif [ "$_trnow" -ge 995 ] && [ "$_pct" -lt 78 ]; then
                                # 只有在 TRIM 已经顶到物理上限（995+）还跑不出来时才算数：
                                # 低电量段 TRIM 本来就低，不会误判
                                _cc=$(( _cc + 1 )); [ "$_cc" -gt 6 ] && _cc=6
                                [ "$_cc" -ge 4 ] && _cum=1
                            else
                                _cc=0
                            fi
                            state_set CV_CNT "$_cc"
                            state_set CV_CEIL "$_cum"
                        else
                            # 不在本档 / 没在充：清掉判定，别把上一次的锁带进来
                            _cum=0
                            state_set CV_CNT 0
                            state_set CV_CEIL 0
                        fi
                        # 额外节点不用在这里再加一遍：MODE=6 是 FORCE_PWR=1，
                        # 下面落地那段本来就会跟 boost_nodes_on 同步，
                        # 用户开「同步额外快充节点」即可，两处都写会互相打架。
                    else
                        SET=""; EV="CHARGE_WAIT"
                    fi
                fi
                # ================= ★ v2.9：FCCC 电流策略层 —— 只负责「本拍发多少」 =================
                #  计算部分已经挪到温度墙之前（见上面的 FC_* 块）：
                #   ① 目标电流先被 min(FCCC_MAX_CLAMP, MAX_FCC, 本档功率上限) 封顶；
                #   ② 按 FCCC_MODE 因温度降档（1=不降 / 2=逐级 / 3=四段阶梯）；
                #   ③ 温度跌回 FCCC_TEMP_DOWN 才允许回拾 ⇒ 升/降两条线之间天然是死区；
                #   ④ 与上一拍实发差 < FCCC_DEADZONE 就不重写节点（写 debugfs 会让电流抖一下）。
                #  这里只把 FC_WANT 落到 SET，并维护给网页端看的运行态。
                if [ "$FC_EN" = "1" ]; then
                    SET=$FC_WANT
                    FC_APPLY=1
                    RAMP_CUR=""
                    if [ "$FC_STG_OUT" -gt 0 ]; then EV="FCCC_DERATE"; else EV="FCCC_HOLD"; fi
                    state_set FCCC_ACTIVE 1
                else
                    # 关闭时清一次「实发」读数，免得网页端一直显示上一个残留值
                    if [ "$(state_get FCCC_ACTIVE)" = "1" ]; then
                        state_set FCCC_ACTIVE 0
                        state_set FCCC_LAST 0
                        state_set FCCC_STAGE 0
                        state_set FCCC_ERR 0
                    fi
                fi
                if [ -n "$SET" ]; then
                    if [ "$SET" != "$APPLIED" ] || { [ -d "$DCHG" ] && [ "$(rd $DCHG/force_active)" != "1" ]; }; then
                        if force_on "$SET"; then
                            APPLIED="$SET"
                            # v3.8.6：只有强制/冲刺时才同步额外的 CMS/VFCS 快充节点；
                            # 普通功率控制不碰，避免改到驱动内部状态。
                            # 极速快充（MODE=2）强制最大电流且开了额外节点同步时，也一并写 CMS/VFCS/BAT 等额外通道；
                            # 节点不存在或驱动拒写由 boost_nodes_on 内部自动跳过。
                            if [ "$FORCE_PWR" = "1" ] || [ "$BOOST_ACTIVE" = "1" ] || \
                               { [ "$MODE" = "2" ] && [ "$FMAX" = "1" ] && [ "$(conf_get CUS_BOOST_NODES 0)" = "1" ]; }; then
                                boost_nodes_on "$SET"
                            else
                                boost_nodes_off
                            fi
                            # ★ v2.9.1：只在真的写进节点之后，才把「实发」报给网页。
                            #   旧版先写状态再写节点，驱动拒写时界面照样显示 12000mA。
                            if [ "$FC_APPLY" = "1" ]; then
                                state_set FCCC_ERR 0
                                if [ "$FC_WANT" != "$FC_LAST" ]; then
                                    state_set FCCC_LAST "$FC_WANT"
                                    if [ "$FC_STG_OUT" -gt 0 ]; then
                                        log "FCCC 电流策略：温度 ${TB} 越线降档 ⇒ 实发 ${FC_WANT}mA（目标 ${FC_TGT}mA，档位 ${FC_W}%）"
                                    else
                                        log "FCCC 电流策略：实发 ${FC_WANT}mA（目标 ${FC_TGT}mA，温度 ${TB}）"
                                    fi
                                fi
                                # 模式 2 的档位由上面的逐级记忆维护；模式 3 按实发比例折算，供网页显示
                                if [ "$FC_MD" = "3" ] && [ "$(state_get FCCC_STAGE)" != "$FC_STG_OUT" ]; then
                                    state_set FCCC_STAGE "$FC_STG_OUT"
                                fi
                            fi
                        else
                            APPLIED=""
                            EV="LIMIT_WRITE_FAIL"
                            force_off
                            # ★ v2.9.1：FCCC 写失败要如实报给网页，不能继续显示「已生效」
                            [ "$FC_APPLY" = "1" ] && state_set FCCC_ERR 1
                            if [ "$(state_get LIMIT_WARNED)" != "1" ]; then
                                log "限流没写进去，下一轮再试"
                                state_set LIMIT_WARNED 1
                            fi
                        fi
                    fi
                fi
            fi
        fi
    fi

    # ---------------- 记录 ----------------
    echo "$(date '+%H:%M:%S'),$MODE,$EV,$SOC,$TB,$VM,$IM,$PW,$PWI,$DIRECT,$SET,$NAT,$(upper_cur),$SCR,$SCR_EFF,${TEMP_REAL:-0}" >> "$CSV"
    SZ=$(wc -c < "$CSV" 2>/dev/null)
    if [ "${SZ:-0}" -gt 1048576 ]; then mv -f "$CSV" "$CSV.1" 2>/dev/null; fi

    # ================================================================
    # ★ v3.9.0：控制拍结束后写状态快照。
    # ----------------------------------------------------------------
    # 旧版是 6 个 0.5 秒小循环（每秒 2 次 wakeup + 2 次 date/printf）。
    # 现在 WebUI 改为 2 秒轮询，快照也降到 3 个 1 秒循环：
    #   · 读数仍然够新（≤1 秒）
    #   · 每秒只醒来 1 次，减少待机 CPU 和电量消耗
    #   · 电量到线仍然每秒检查，不会推迟停充
    # ================================================================
    _snap_i=0
    while [ "$_snap_i" -lt 3 ]; do
        sleep 1
        # ★ v3.8.4：3 秒控制拍对 58% 这种整数上限太慢，快充时可能在下一拍
        #   已经跳到 59% 才停。v3.9.0 快照循环改成 1 秒，每次醒来读一次电量，
        #   一到线就打断快照循环，让下一拍控制逻辑立刻执行 keep_on。
        if [ "${SOC_LIM:-0}" -gt 0 ] && [ "${SOC_HOLD:-0}" != "1" ] && [ ! -f "$SOC_FAST_F" ]; then
            _snap_soc=""
            read -r _snap_soc < "$BAT/capacity" 2>/dev/null
            case "$_snap_soc" in
                ''|*[!0-9]*) ;;
                *)
                    if [ "$_snap_soc" -ge "$SOC_LIM" ]; then
                        : > "$SOC_FAST_F" 2>/dev/null
                        break
                    fi
                    ;;
            esac
        fi
        snapshot_write "$(date +%s)"
        _snap_i=$(( _snap_i + 1 ))
    done
done
