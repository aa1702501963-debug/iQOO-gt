#!/system/bin/sh
# ============================================================
#  Vivo iQOO充电管理、温度伪装
#  Copyright (c) 2026 雪花
#  License: GPLv3 + 禁止商业售卖/禁止加密闭源
#  本项目完全免费，如果你花钱购买了此模块，说明你被骗了！
# ============================================================
# ============================================================
#  Vivo iQOO充电管理、温度伪装 控制入口
#  ctl.sh status                 → 单行 JSON（网页端轮询用）
#  ctl.sh mode 1|2|3|4|5        → 切换档位
#  ctl.sh conf KEY=VALUE [...]   → 改参数（自控档等）
#  ctl.sh start|stop|restart     → 守护进程
#  ctl.sh release                → 立即交还官方（等价于切到原厂档）
#  ctl.sh capture                → 重新记录「官方原厂充电上限」
#  ctl.sh log [N]  /  csv [N]    → 文本尾部（logclear 清空日志）
#  ctl.sh update                 → 检查仓库是否有新版本（对接 GitHub）
#  ctl.sh nodes | nodes-reset    → 节点映射（其它机型适配）
#  ctl.sh policy-reload          → 通知守护重读 /data/adb/iqoo_gt.policies.json
#  ctl.sh ai                     → AI 代理（curl 转发，规避 WebView CORS）
# ============================================================
MODDIR=${0%/*}
# 相对路径调用或经 sh 解释时，${0%/*} 可能得到 "." 或错误目录，兜底修正
if [ ! -f "$MODDIR/lib.sh" ]; then
    case "$0" in
        */*) MODDIR=$(cd "${0%/*}" 2>/dev/null && pwd) ;;
        *) [ -f ./lib.sh ] && MODDIR=$(pwd) ;;
    esac
fi
[ -f "$MODDIR/lib.sh" ] || MODDIR=/data/adb/modules/iqoo_gt
. "$MODDIR/lib.sh"
ensure_conf

mode_name() {
    case "$1" in
        1) echo "低温慢充" ;;
        2) echo "极致" ;;
        3) echo "自控" ;;
        4) echo "原厂" ;;
        5) echo "均衡" ;;
        *) echo "未知" ;;
    esac
}

jesc() {
    # JSON 字符串转义：反斜杠、双引号（getprop 值理论上干净，但不能赌）
    printf '%s' "$1" | sed -e 's/\\/\\\\/g' -e 's/"/\\"/g'
}

# ---------------- 检查更新（对接 GitHub 仓库）----------------
UPDATE_REPO=https://github.com/aa1702501963-debug/iQOO-gt
UPDATE_RAW=https://raw.githubusercontent.com/aa1702501963-debug/iQOO-gt/main
UPD_CACHE=${UPD_CACHE:-/data/adb/iqoo_gt.update.cache}

# 取一个 URL 的正文：curl → wget → busybox wget 逐级兜底；单个 3 秒超时，失败返回空
upd_fetch() {
    if [ -n "$CURL" ] && [ -x "$CURL" ]; then
        "$CURL" -fsSL -m 2 -A "iqoo-gt-updater" "$1" 2>/dev/null && return 0
    fi
    if command -v wget >/dev/null 2>&1; then
        wget -q -T 2 -O - "$1" 2>/dev/null && return 0
    fi
    # Magisk / KernelSU / APatch 自带 busybox，Android 本身多半没有 curl/wget
    for _bb in /data/adb/magisk/busybox /data/adb/ksu/bin/busybox \
               /data/adb/ap/bin/busybox /system/bin/busybox; do
        [ -x "$_bb" ] || continue
        "$_bb" wget -q -T 2 -O - "$1" 2>/dev/null && return 0
    done
    return 1
}

# 极简 JSON 取值：只用于 update.json 这种单层对象
upd_get() {
    # ★ v2.9.1：字符串值改成「一直取到下一个引号」，不再在英文逗号处截断
    #   （更新日志里只要出现英文逗号，旧正则就会把后半段吃掉）。
    _ug=$(printf '%s' "$1" | tr -d '\r\n' \
        | sed -n "s/.*\"$2\"[[:space:]]*:[[:space:]]*\"\([^\"]*\)\".*/\1/p" | head -n1)
    if [ -z "$_ug" ]; then
        _ug=$(printf '%s' "$1" | tr -d '\r\n' \
            | sed -n "s/.*\"$2\"[[:space:]]*:[[:space:]]*\([-0-9][0-9]*\).*/\1/p" | head -n1)
    fi
    printf '%s' "$_ug"
}

# 去掉版本号前导 v，只留数字段，便于比较
upd_num() {
    printf '%s' "${1#v}" | tr -cd '0-9'
}

do_update() {
    _cur=$(grep '^version=' "$MODDIR/module.prop" 2>/dev/null | head -n1 | cut -d= -f2)
    _curc=$(grep '^versionCode=' "$MODDIR/module.prop" 2>/dev/null | head -n1 | cut -d= -f2)
    [ -n "$_cur" ] || _cur="未知"
    case "$_curc" in ''|*[!0-9]*) _curc=0 ;; esac

    _body=""
    _src=""
    # 10 分钟缓存：WebUI 每次打开都会自动查一次，不缓存的话每次都打四个镜像
    if [ "$1" != "force" ] && [ -s "$UPD_CACHE" ]; then
        _ts=$(head -n1 "$UPD_CACHE" 2>/dev/null)
        case "$_ts" in ''|*[!0-9]*) _ts=0 ;; esac
        _age=$(( $(date +%s) - _ts ))
        if [ "$_age" -ge 0 ] && [ "$_age" -lt 600 ]; then
            _body=$(tail -n +2 "$UPD_CACHE" 2>/dev/null)
            case "$_body" in \{*) _src="cache" ;; *) _body="" ;; esac
        fi
    fi
    if [ -z "$_body" ]; then
        # 多个源取「版本号最大」的那份：GitHub raw / jsDelivr / 代理的缓存时间不一样，
        # 刚发版时 raw 可能还是旧的，只取第一个源会把「有新版本」误判成「已最新」。
        _best=""; _bestc=-1
        for _u in "$UPDATE_RAW/update.json" \
                  "https://cdn.jsdelivr.net/gh/aa1702501963-debug/iQOO-gt@main/update.json" \
                  "https://ghfast.top/$UPDATE_RAW/update.json" \
                  "https://gh-proxy.com/$UPDATE_RAW/update.json"; do
            _b=$(upd_fetch "$_u")
            case "$_b" in \{*) ;; *) continue ;; esac
            _bc=$(upd_get "$_b" versionCode)
            case "$_bc" in ''|*[!0-9]*) _bc=0 ;; esac
            if [ "$_bc" -gt "$_bestc" ]; then
                _bestc=$_bc; _best=$_b; _src=$_u
            fi
        done
        _body=$_best
        case "$_body" in
            \{*) { echo "$(date +%s)"; printf '%s\n' "$_body"; } > "$UPD_CACHE" 2>/dev/null ;;
        esac
    fi

    if [ -z "$_body" ]; then
        printf '{"ok":0,"current":"%s","currentCode":%s,"repo":"%s","msg":"连不上仓库，检查网络后重试"}' \
            "$(jesc "$_cur")" "$_curc" "$UPDATE_REPO"
        return 0
    fi

    _lv=$(upd_get "$_body" version)
    _lvc=$(upd_get "$_body" versionCode)
    _zip=$(upd_get "$_body" zipUrl)
    _log=$(upd_get "$_body" changelog)
    [ -n "$_lv" ] || _lv="$_cur"
    case "$_lvc" in ''|*[!0-9]*) _lvc=$(upd_num "$_lv") ;; esac
    case "$_lvc" in ''|*[!0-9]*|0) _lvc=0 ;; esac
    [ -n "$_zip" ] || _zip="$UPDATE_REPO/releases"

    _has=0
    [ "$_lvc" -gt "$_curc" ] && _has=1
    printf '{"ok":1,"current":"%s","currentCode":%s,"latest":"%s","latestCode":%s,"hasUpdate":%s,"url":"%s","changelog":"%s","repo":"%s"}' \
        "$(jesc "$_cur")" "$_curc" "$(jesc "$_lv")" "$_lvc" "$_has" "$(jesc "$_zip")" "$(jesc "$_log")" "$UPDATE_REPO"
}

daemon_pid() {
    [ -f "$PIDF" ] || { echo ""; return; }
    p=$(cat "$PIDF" 2>/dev/null)
    if pid_matches "$p" "daemon.sh"; then echo "$p"; else echo ""; fi
}

do_start() {
    if [ -n "$(daemon_pid)" ]; then echo "守护已在运行 (pid $(daemon_pid))"; return 0; fi
    # 清掉「文件在、pid 已死」的残留，避免新守护被单实例检查误挡
    [ -f "$PIDF" ] && rm -f "$PIDF"
    setsid sh "$MODDIR/daemon.sh" >/dev/null 2>&1 &
    sleep 1
    if [ -n "$(daemon_pid)" ]; then echo "守护已启动 (pid $(daemon_pid))"; else echo "启动失败"; fi
}

do_stop() {
    p=$(daemon_pid)
    if [ -n "$p" ]; then
        kill -TERM "$p" 2>/dev/null
        # 守护的 trap 要等当前 sleep 3 结束才执行 ⇒ 最多等 2 秒就强杀，
        # 否则「一键交还」光等守护退出就可能吃掉前端 15 秒预算的一大半。
        i=0
        while [ "$i" -lt 4 ] && kill -0 "$p" 2>/dev/null; do
            sleep 0.5
            i=$((i + 1))
        done
        kill -0 "$p" 2>/dev/null && kill -9 "$p" 2>/dev/null
        echo "守护已停止 (pid $p)"
    else
        echo "守护未在运行"
    fi
    rm -f "$PIDF"
    keep_off
    force_off
    proto_off
    # 无条件把官方上限还原（不只依赖 DIRECT 标志：标志可能因强杀而残留/丢失）
    upper_set "$(orig_upper)"
    state_set DIRECT 0
    # 停守护也要把「电量上限」的停充保持清掉，避免停了模块还被卡在不充电
    state_set SOC_HOLD 0
}

# 释放 = 切到原厂档 + 停守护 + 还原节点。
# （旧版只写节点、不改 MODE、不停守护 ⇒ 守护 3 秒内又把直驱抢回去）
rel_stage() { [ -n "$CC_REL_ST" ] && printf 'stage=%s\nts=%s\n' "$1" "$(date +%s 2>/dev/null || echo 0)" >> "$CC_REL_ST" 2>/dev/null; return 0; }

do_release() {
    rel_stage set_mode
    conf_set MODE 4
    rel_stage stop_daemon
    do_stop >/dev/null
    # 交还官方 = 连「充电上限」的停充保持一起放开
    state_set SOC_HOLD 0
    # 一键交还 = 停止一切干预：温度伪装/风扇都要关掉并还原，而且要把开关本身清零，
    # 否则下次开机会被 service.sh 重新拉起来（旧版连停都没停，交还后仍是假温度）
    rel_stage cancel_timer
    if [ -f "$MODDIR/ext/timer.sh" ]; then
        sh "$MODDIR/ext/timer.sh" cancel >/dev/null 2>&1
    fi
    # 增强层在的时候交给它一次停干净（它内部会调 tpspoof.sh stop）；
    # 只在没有增强层时才单独 alloff，避免同一轮跑两遍全局还原（交还超时的主要来源）。
    rel_stage stop_enhance
    if [ -f "$MODDIR/ext/enhance.sh" ]; then
        # 先只写持久化配置，再统一停止一次；避免旧流程里 TPOFF/FAN/THERMAL 各自重复 alloff/stop。
        sh "$MODDIR/ext/enhance.sh" setconf EXT_TPOFF 0 >/dev/null 2>&1
        sh "$MODDIR/ext/enhance.sh" setconf EXT_FAN 0 >/dev/null 2>&1
        sh "$MODDIR/ext/enhance.sh" setconf EXT_THERMAL_OFF 0 >/dev/null 2>&1
        sh "$MODDIR/ext/enhance.sh" stop >/dev/null 2>&1
    elif [ -f "$MODDIR/ext/tpspoof.sh" ]; then
        sh "$MODDIR/ext/tpspoof.sh" alloff >/dev/null 2>&1
    fi
    rel_stage done
    echo "已交还手机：充电限制和温度伪装都关了，完全交给系统"
    log "已交还手机：所有限制放开"
}

# 量纲校验（与 README 一致；api.sh 之外的命令行入口也必须过这一关）
valid_val() {   # $1=KEY $2=VALUE
    case "$2" in ''|*[!0-9]*) return 1 ;; esac
    [ "${#2}" -le 9 ] || return 1
    case "$1" in
        MODE)                   [ "$2" -ge 1 ] && [ "$2" -le 5 ] ;;
        HARD_T)                 [ "$2" -ge 300 ] && [ "$2" -le 600 ] ;;
        LOW_T_*|EXT_T_*|CUS_T_*|BAL_T_*) [ "$2" -ge 200 ] && [ "$2" -le 1000 ] ;;
        *PWR_W*)                [ "$2" -le 2000 ] ;;
        MAX_FCC)                [ "$2" -le 30000 ] ;;
        # ★ v2.8：FCCC 电流策略层参数（纯 shell 策略，说明见 lib.sh 配置区）
        FCCC_ENABLE)            [ "$2" -le 1 ] ;;
        FCCC_MODE)              [ "$2" -ge 1 ] && [ "$2" -le 3 ] ;;
        FCCC_TARGET_MA|FCCC_MAX_CLAMP) [ "$2" -le 30000 ] ;;
        FCCC_TEMP_UP|FCCC_TEMP_DOWN) [ "$2" -ge 200 ] && [ "$2" -le 1000 ] ;;
        FCCC_DEADZONE)          [ "$2" -le 3000 ] ;;
        RAMP_STEP_MA)           [ "$2" -le 3000 ] ;;
        SCHED_OFF_DELAY|SCHED_ON_DELAY) [ "$2" -le 3600 ] ;;
        BOOST_MAX_SOC)          [ "$2" -le 100 ] ;;
        PROTO_MASK)             [ "$2" -le 63 ] ;;
        FAIR_SCHED|CUS_FORCE_MAX) [ "$2" -le 1 ] ;;
        CUS_FORCE_W)            [ "$2" -le 300 ] ;;
        CUS_BOOST_W)            [ "$2" -le 300 ] ;;
        CUS_BOOST_SOC)          [ "$2" -le 100 ] ;;
        CUS_BOOST_MARGIN)       [ "$2" -le 50 ] ;;
        CUS_BOOST_NODES)        [ "$2" -le 1 ] ;;
        *) return 1 ;;
    esac
}

case "$1" in
    status)
        # v3.9.0：能力缓存（安装/开机时算好）优先；没有缓存才回退探测。
        caps_load >/dev/null 2>&1 || true
        # ★ 性能：网页端每秒调用本命令，原来共有 ~30 次 fork 与 2 次 app_process 启动
        #   （`settings get` 会拉起一个 ART 进程，单次约 0.2~0.4 秒）。
        #   现在：① 配置一次性读进变量 ② upper_cur 只调一次 ③ 读数用内建 read。
        C_MODE=""; C_LOW_T_UP=""; C_LOW_T_DOWN=""; C_LOW_PWR_W=""
        C_EXT_T_UP=""; C_EXT_T_DOWN=""; C_CUS_PWR_W=""; C_CUS_T_UP=""
        C_CUS_T_DOWN=""; C_CUS_FORCE_MAX=""; C_CUS_FORCE_W=""; C_HARD_T=""; C_PROTO_MASK=""
        C_CUS_BOOST_W=""; C_CUS_BOOST_SOC=""; C_CUS_BOOST_MARGIN=""; C_CUS_BOOST_NODES=""
        C_LOW_PWR_OFF=""; C_EXT_T_UP_ON=""; C_EXT_T_DOWN_ON=""
        _PA=$(state_get PROFILE_ADDED); case "$_PA" in ''|*[!0-9]*) _PA=0 ;; esac
        _PU=$(state_get PROFILE_UPDATED); case "$_PU" in ''|*[!0-9]*) _PU=0 ;; esac
        _PK=$(state_get PROFILE_KEPT); case "$_PK" in ''|*[!0-9]*) _PK=0 ;; esac
        # ★ v2.8：FCCC 运行态（daemon 写入的实发电流 / 降档级数；未启用时为 0）
        _FCCC_EFF=$(state_get FCCC_LAST); case "$_FCCC_EFF" in ''|*[!0-9]*) _FCCC_EFF=0 ;; esac
        _FCCC_STG=$(state_get FCCC_STAGE); case "$_FCCC_STG" in ''|*[!0-9]*) _FCCC_STG=0 ;; esac
        C_BOOST_SOC=""; C_MAX_FCC=""
        C_SCHED_OFF=""; C_SCHED_ON=""; C_RAMP=""
        C_FAIR=""; C_LOW_T_UP_OFF=""; C_LOW_T_DOWN_OFF=""
        C_CUS_PWR_OFF=""; C_CUS_T_UP_OFF=""; C_CUS_T_DOWN_OFF=""
        C_BAL_PWR_W=""; C_BAL_PWR_OFF=""; C_BAL_T_UP=""; C_BAL_T_DOWN=""
        C_BAL_T_UP_OFF=""; C_BAL_T_DOWN_OFF=""
        # ★ v2.8：FCCC 电流策略层（7 个配置项）
        C_FCCC_EN=""; C_FCCC_TGT=""; C_FCCC_UP=""; C_FCCC_DN=""
        C_FCCC_DZ=""; C_FCCC_CLM=""; C_FCCC_MD=""
        C_SOC_LIMIT=""
        while IFS='=' read -r _k _v; do
            case "$_k" in
                \#*|'') continue ;;
                MODE)           C_MODE=$_v ;;
                LOW_T_UP)       C_LOW_T_UP=$_v ;;
                LOW_T_DOWN)     C_LOW_T_DOWN=$_v ;;
                LOW_PWR_W)      C_LOW_PWR_W=$_v ;;
                EXT_T_UP)       C_EXT_T_UP=$_v ;;
                EXT_T_DOWN)     C_EXT_T_DOWN=$_v ;;
                CUS_PWR_W)      C_CUS_PWR_W=$_v ;;
                CUS_T_UP)       C_CUS_T_UP=$_v ;;
                CUS_T_DOWN)     C_CUS_T_DOWN=$_v ;;
                CUS_FORCE_MAX)  C_CUS_FORCE_MAX=$_v ;;
                CUS_FORCE_W)    C_CUS_FORCE_W=$_v ;;
                CUS_BOOST_W)    C_CUS_BOOST_W=$_v ;;
                CUS_BOOST_SOC)  C_CUS_BOOST_SOC=$_v ;;
                CUS_BOOST_MARGIN) C_CUS_BOOST_MARGIN=$_v ;;
                CUS_BOOST_NODES)  C_CUS_BOOST_NODES=$_v ;;
                HARD_T)         C_HARD_T=$_v ;;
                PROTO_MASK)     C_PROTO_MASK=$_v ;;
                LOW_PWR_W_OFF)  C_LOW_PWR_OFF=$_v ;;
                EXT_T_UP_ON)    C_EXT_T_UP_ON=$_v ;;
                EXT_T_DOWN_ON)  C_EXT_T_DOWN_ON=$_v ;;
                BOOST_MAX_SOC)  C_BOOST_SOC=$_v ;;
                MAX_FCC)        C_MAX_FCC=$_v ;;
                SCHED_OFF_DELAY) C_SCHED_OFF=$_v ;;
                SCHED_ON_DELAY)  C_SCHED_ON=$_v ;;
                RAMP_STEP_MA)    C_RAMP=$_v ;;
                FAIR_SCHED)      C_FAIR=$_v ;;
                LOW_T_UP_OFF)    C_LOW_T_UP_OFF=$_v ;;
                LOW_T_DOWN_OFF)  C_LOW_T_DOWN_OFF=$_v ;;
                FCCC_ENABLE)     C_FCCC_EN=$_v ;;
                FCCC_TARGET_MA)  C_FCCC_TGT=$_v ;;
                FCCC_TEMP_UP)    C_FCCC_UP=$_v ;;
                FCCC_TEMP_DOWN)  C_FCCC_DN=$_v ;;
                FCCC_DEADZONE)   C_FCCC_DZ=$_v ;;
                FCCC_MAX_CLAMP)  C_FCCC_CLM=$_v ;;
                FCCC_MODE)       C_FCCC_MD=$_v ;;
                SOC_LIMIT)       C_SOC_LIMIT=$_v ;;
                CUS_PWR_W_OFF)   C_CUS_PWR_OFF=$_v ;;
                CUS_T_UP_OFF)    C_CUS_T_UP_OFF=$_v ;;
                CUS_T_DOWN_OFF)  C_CUS_T_DOWN_OFF=$_v ;;
                BAL_PWR_W)       C_BAL_PWR_W=$_v ;;
                BAL_PWR_W_OFF)   C_BAL_PWR_OFF=$_v ;;
                BAL_T_UP)        C_BAL_T_UP=$_v ;;
                BAL_T_DOWN)      C_BAL_T_DOWN=$_v ;;
                BAL_T_UP_OFF)    C_BAL_T_UP_OFF=$_v ;;
                BAL_T_DOWN_OFF)  C_BAL_T_DOWN_OFF=$_v ;;
            esac
        done < "$CONF"

        MODE=${C_MODE:-4}; [ -n "$MODE" ] || MODE=4
        case "$MODE" in 1|2|3|4|5) ;; *) MODE=4 ;; esac

        read_all
        DIRECT=$(state_get DIRECT); [ -n "$DIRECT" ] || DIRECT=0
        PID=$(daemon_pid)
        [ -n "$PID" ] && DM=1 || DM=0
        FS=$(rd $DCHG/force_active); [ -n "$FS" ] || FS=-1
        FV=$(rd $DCHG/force_val);    [ -n "$FV" ] || FV=0
        KS=$(rd $KEEPSOC/force_active); [ -n "$KS" ] || KS=-1
        KV=$(rd $KEEPSOC/force_val);    [ -n "$KV" ] || KV=0
        UPPER=$(upper_cur)
        SCR=$(screen_state)
        [ "$SCR" = "unknown" ] && SCR=on
        FAIR=${C_FAIR:-1}; case "$FAIR" in 0|1) ;; *) FAIR=1 ;; esac
        SOFF=${C_SCHED_OFF:-60}; case "$SOFF" in ''|*[!0-9]*) SOFF=60 ;; esac
        SON=${C_SCHED_ON:-20};   case "$SON"  in ''|*[!0-9]*) SON=20  ;; esac
        SCHED=$(state_get SCHED); [ -n "$SCHED" ] || SCHED=$SCR
        [ "$FAIR" = "0" ] && SCHED=$SCR
        SINCE=$(state_get SCHED_SINCE)
        case "$SINCE" in ''|*[!0-9]*) SINCE=0 ;; esac
        REMAIN=0
        if [ "$SINCE" -gt 0 ] && [ "$SCHED" != "$SCR" ]; then
            NOWT=$(date +%s)
            case "$SCR" in
                off) REMAIN=$(( SOFF - (NOWT - SINCE) )) ;;
                on)  REMAIN=$(( SON  - (NOWT - SINCE) )) ;;
            esac
        fi
        [ "$REMAIN" -lt 0 ] && REMAIN=0
        # 基础值（亮屏那套）
        case "$MODE" in
            1) TU=${C_LOW_T_UP:-400};  TD=${C_LOW_T_DOWN:-370}; PCAP=${C_LOW_PWR_W:-15}; FM=0 ;;
            2) TU=${C_EXT_T_UP:-450};  TD=${C_EXT_T_DOWN:-420}; PCAP=0; FM=1 ;;
            3) TU=${C_CUS_T_UP:-400};  TD=${C_CUS_T_DOWN:-380}; PCAP=${C_CUS_PWR_W:-45}; FM=${C_CUS_FORCE_MAX:-0} ;;
            5) TU=${C_BAL_T_UP:-420};  TD=${C_BAL_T_DOWN:-390}; PCAP=${C_BAL_PWR_W:-45}; FM=0 ;;
            *) TU=0; TD=0; PCAP=0; FM=0 ;;
        esac
        # 当前档位的“亮屏/熄屏”两套值（网页表单回填用）
        P_ON=$PCAP; P_OFF=$PCAP; TU_ON=$TU; TU_OFF=$TU; TD_ON=$TD; TD_OFF=$TD
        # v3.8.5：强制功率在「自己调」档覆盖普通功率上限；强制最大电流优先
        _cfw=${C_CUS_FORCE_W:-0}
        case "$_cfw" in ''|*[!0-9]*) _cfw=0 ;; esac
        if [ "$MODE" = "3" ] && [ "$_cfw" -gt 0 ] && [ "${C_CUS_FORCE_MAX:-0}" != "1" ]; then
            PCAP=$_cfw; P_ON=$_cfw; P_OFF=$_cfw
        fi
        case "$MODE" in
            1) P_OFF=${C_LOW_PWR_OFF:-15}
               TU_OFF=${C_LOW_T_UP_OFF:-400}; TD_OFF=${C_LOW_T_DOWN_OFF:-370} ;;
            2) TU_ON=${C_EXT_T_UP_ON:-420}; TD_ON=${C_EXT_T_DOWN_ON:-400}
               P_ON=0; P_OFF=0 ;;
            3) P_OFF=${C_CUS_PWR_OFF:-50}
               TU_OFF=${C_CUS_T_UP_OFF:-400}; TD_OFF=${C_CUS_T_DOWN_OFF:-380} ;;
            5) P_OFF=${C_BAL_PWR_OFF:-45}
               TU_OFF=${C_BAL_T_UP_OFF:-420}; TD_OFF=${C_BAL_T_DOWN_OFF:-390} ;;
        esac
        # 当前生效值（温度墙按 raw 立即；功率按延迟后的 SCHED）
        if [ "$FAIR" = "1" ]; then
            if [ "$SCR" = "off" ]; then EFF_TU=$TU_OFF; EFF_TD=$TD_OFF; else EFF_TU=$TU_ON; EFF_TD=$TD_ON; fi
            if [ "$SCHED" = "off" ]; then EFF_P=$P_OFF; else EFF_P=$P_ON; fi
        else
            EFF_TU=$TU; EFF_TD=$TD; EFF_P=$PCAP
        fi
        HARD=${C_HARD_T:-470}
        PMASK=${C_PROTO_MASK:-0}
        case "$PMASK" in ''|*[!0-9]*) PMASK=0 ;; esac
        PLIVE=$(rd $PROTO); [ -n "$PLIVE" ] || PLIVE=0x0
        PONLINE=$(proto_online)
        ORIG=$(orig_upper)
        # ★ 直驱是否【真的】在生效：厂家 KEEP_CHG_SOC 已被我们接管，且电池电流已压到很小
        # ★ v1.0.3 健壮性修复：原来只看「电流 < 300mA」一条硬指标，刚进直驱的首拍/次拍
        #   电流还没降下来（充电器与电池需要几百毫秒~数秒收敛），此时会误报 directReal=0，
        #   前端随即弹出「直驱未确认生效且电流偏高」的误告警。
        #   现在增加「已写入保持 + 守护在跑」作为宽限条件：只要 keep 确实被我们接管、
        #   守护进程活着，就认为直驱已建立，电流指标只用于判定「电流是否已收敛」。
        DR=0
        DR_CALM=0
        [ "${IM:-0}" -lt 300 ] && DR_CALM=1
        if [ "$KS" = "1" ] && [ "$DR_CALM" = "1" ]; then DR=1; fi
        # 宽限：keep 已被接管且守护在跑 → 直驱已建立，等电流自然收敛
        if [ "$DR" = "0" ] && [ "$KS" = "1" ] && [ "$DM" = "1" ]; then DR=1; fi
        # 通用通道（停充节点）同样算真直驱
        if [ "$DR" = "0" ] && [ -n "$CHG_OFF" ] && [ "$DIRECT" = "1" ] && [ "$DR_CALM" = "1" ]; then DR=1; fi
        # 通用通道宽限：DIRECT 已置位且守护在跑
        if [ "$DR" = "0" ] && [ -n "$CHG_OFF" ] && [ "$DIRECT" = "1" ] && [ "$DM" = "1" ]; then DR=1; fi
        # 残留检测：守护没跑，却还有 keep/强制/协议位图/非原厂上限 ⇒ 需要一键恢复
        STALE=0
        if [ "$DM" = "0" ]; then
            if [ "$KS" = "1" ] || [ "$FS" = "1" ]; then STALE=1; fi
            # 原厂上限未知(ORIG 为空)时无从比较；协议位图只在节点存在且非 0 时才算残留
            case "$PLIVE" in 0x0|0|0x00) ;; *) [ -r "$PROTO" ] && STALE=1 ;; esac
            [ -n "$ORIG" ] && [ "$UPPER" != "$ORIG" ] && STALE=1
        fi
        _tb=${TB:-0}; _sg=""; [ "$_tb" -lt 0 ] && { _sg="-"; _tb=$(( -_tb )); }
        TEMPC="$_sg$(( _tb / 10 )).$(( _tb % 10 ))"
        KEEP_SRC=$(state_get EXT_TPOFF_ACTIVE); [ "$KEEP_SRC" = "1" ] || KEEP_SRC=0
        RT=$(real_temp_cached)
        case "$RT" in ''|*[!0-9]*) RT=-1 ;; esac
        _tm=$(spoof_mount_count 2>/dev/null || echo 0)
        _tp_pass=$(spoof_passthrough 2>/dev/null || echo 0)
        # v3.8.5：没开伪装且没有残留挂载时，真实温度必须和电池温度同一个数；
        # 旧版 realTemp 走 8 秒缓存，电池温度每 0.5 秒变一次，界面就会“不同步”。
        if [ "$KEEP_SRC" != "1" ] && [ "$_tm" = "0" ]; then
            RT=${TB:-0}
        fi
        # ★ v2.9.6：4.2℃ 这类单位错位的读数，只要电池温度/电流表明正在充电，
        #    就在状态出口再兜一层（real_temp 内部的参照判断偶发失效时也不会漏）。
        _im_abs=${IM:-0}; [ "$_im_abs" -lt 0 ] && _im_abs=$(( -_im_abs ))
        if [ "$RT" -ge 10 ] && [ "$RT" -lt 70 ] && { [ "${TB:-0}" -gt 150 ] || [ "$_im_abs" -gt 300 ]; }; then
            RT=$(( RT * 10 ))
        fi
        # ★ v1.0.3 修复：网页端「风扇」能力徽章读的是 fanOk，但此前后端从未产出该字段，
        #   导致即使 EXT_FAN=1 且 fanctld 正常运行，徽章也永远灰显。
        #   这里按「有硬件 + 已开配置 + 进程在跑」三条件给值，全部满足才算 fanOk=1。
        # ★ v2.9.1：FCCC 状态分三层 —— 配置(fcccCfg) / 本档是否执行(fcccOn) / 是否暂停(fcccPaused)
        #   旧版只报配置，低温档、原厂档、守护停了都还显示「已开启 + 实发 X mA」。
        _FCCC_CFG=${C_FCCC_EN:-0}; case "$_FCCC_CFG" in 1) ;; *) _FCCC_CFG=0 ;; esac
        _FCCC_ON=0
        case "$MODE" in 2|3|5) [ "$_FCCC_CFG" = "1" ] && _FCCC_ON=1 ;; esac
        _FCCC_PAUSED=0
        [ "$_FCCC_CFG" = "1" ] && [ "$_FCCC_ON" = "0" ] && _FCCC_PAUSED=1
        if [ "$_FCCC_ON" != "1" ] || [ "$DM" != "1" ]; then _FCCC_EFF=0; _FCCC_STG=0; fi
        _FCCC_ERR=$(state_get FCCC_ERR); case "$_FCCC_ERR" in 1) ;; *) _FCCC_ERR=0 ;; esac
        [ "$_FCCC_ON" = "1" ] || _FCCC_ERR=0

        FAN_CAP=0      # 硬件能力：存在 /dev/fanpwm 才算有风扇
        [ -e /dev/fanpwm ] && FAN_CAP=1
        FAN_ON=0       # 控制层是否已开启（读增强层配置，缺失按关）
        _fc=$(conf_get_ext EXT_FAN 0)
        case "$_fc" in 1) FAN_ON=1 ;; esac
        # fanctld 的 pid 文件由 enhance.sh 维护在 <模块>/ext/run/fanctld.pid
        FAN_RUN=0
        _fp=$(cat "$MODDIR/ext/run/fanctld.pid" 2>/dev/null)
        if [ -n "$_fp" ] && kill -0 "$_fp" 2>/dev/null; then FAN_RUN=1; fi
        FAN_OK=0
        [ "$FAN_CAP" = "1" ] && [ "$FAN_ON" = "1" ] && [ "$FAN_RUN" = "1" ] && FAN_OK=1
        _SOC_HOLD=$(state_get SOC_HOLD)
        [ "$_SOC_HOLD" = "1" ] || _SOC_HOLD=0
        _BST_ACTIVE=$(state_get BOOST_ACTIVE); [ "$_BST_ACTIVE" = "1" ] || _BST_ACTIVE=0
        _BST_W=$(state_get BOOST_W); case "$_BST_W" in ''|*[!0-9]*) _BST_W=0 ;; esac
        _BST_NODES=$(boost_nodes_count 2>/dev/null || echo 0)
        case "$_BST_NODES" in ''|*[!0-9]*) _BST_NODES=0 ;; esac
        # v3.8.8：节点能力探测。没有可写 force 节点时，强制最大电流/强制功率/冲刺都锁死；
        # 没有 CMS/VFCS/BAT 额外节点时，只锁“同步额外快充节点”，不影响冲刺本身。
        if [ -n "$CAP_FORCE" ]; then
            _FORCE_NODE_OK=$CAP_FORCE
        else
            _FORCE_NODE_OK=$(force_node_ok_probe 2>/dev/null || echo 0)
        fi
        case "$_FORCE_NODE_OK" in 0|1) ;; *) _FORCE_NODE_OK=0 ;; esac
        if [ -n "$CAP_EXTRA" ]; then
            _EXTRA_NODES=$CAP_EXTRA
        else
            _EXTRA_NODES=$(boost_nodes_probe 2>/dev/null || echo 0)
        fi
        case "$_EXTRA_NODES" in ''|*[!0-9]*) _EXTRA_NODES=0 ;; esac
        printf '{"ok":1,"mode":%s,"modeName":"%s","temp":%s,"tempC":%s,"soc":%s,"vbat":%s,"ibat":%s,"pw":%s,"pwin":%s,"direct":%s,"directReal":%s,"keepSoc":"%s/%s","daemon":%s,"pid":"%s","forceActive":%s,"forceVal":%s,"upper":"%s","origUpper":"%s","tUp":%s,"tDown":%s,"pwrCap":%s,"forceMax":%s,"cusTUp":%s,"cusTDown":%s,"cusPwr":%s,"cusForceMax":%s,"cusForceW":%s,"cusBoostW":%s,"cusBoostSoc":%s,"cusBoostMargin":%s,"cusBoostNodes":%s,"boostActive":%s,"boostW":%s,"boostNodes":%s,"forceNodeOk":%s,"extraNodeCount":%s,"hardT":%s,"protoMask":%s,"protoLive":"%s","protoOnline":"%s","stale":%s,"status":"%s","screen":"%s","effTUp":%s,"effTDown":%s,"effPwrCap":%s,"lowPwrOff":%s,"extTUpOn":%s,"extTDownOn":%s,"boostMaxSoc":%s,"maxFcc":%s,"sched":"%s","schedRemain":%s,"schedOffDelay":%s,"schedOnDelay":%s,"rampStep":%s,"fairSched":%s,"pwrOn":%s,"pwrOff":%s,"tUpOn":%s,"tUpOff":%s,"tDownOn":%s,"tDownOff":%s,"tpoffActive":%s,"realTemp":%s,"fanOk":%s,"fanCap":%s,"plat":"%s","platName":"%s","socModel":"%s","brand":"%s","model":"%s","device":"%s","vendor":"%s","vendorName":"%s","profile":"%s","profileAdded":%s,"profileUpdated":%s,"profileKept":%s,"fcccCfg":%s,"fcccOn":%s,"fcccPaused":%s,"fcccErr":%s,"fcccMode":%s,"fcccTarget":%s,"fcccTempUp":%s,"fcccTempDown":%s,"fcccDeadzone":%s,"fcccClamp":%s,"fcccEff":%s,"fcccStage":%s,"socLimit":%s,"socHold":%s,"tempMount":%s,"tempPass":%s}'\
            "$MODE" "$(mode_name $MODE)" \
            "${TB:-0}" "$TEMPC" \
            "${SOC:-0}" "${VM:-0}" "${IM:-0}" "${PW:-0}" "${PWI:-0}" \
            "${DIRECT:-0}" "$DR" "$KS" "$KV" "$DM" "$PID" "$FS" "$FV" \
            "$UPPER" "$ORIG" \
            "$TU" "$TD" "$PCAP" "$FM" \
            "${C_CUS_T_UP:-400}" "${C_CUS_T_DOWN:-380}" "${C_CUS_PWR_W:-45}" "${C_CUS_FORCE_MAX:-1}" "${C_CUS_FORCE_W:-0}" \
            "${C_CUS_BOOST_W:-0}" "${C_CUS_BOOST_SOC:-80}" "${C_CUS_BOOST_MARGIN:-20}" "${C_CUS_BOOST_NODES:-0}" \
            "$_BST_ACTIVE" "$_BST_W" "$_BST_NODES" "$_FORCE_NODE_OK" "$_EXTRA_NODES" \
            "$HARD" "$PMASK" "$PLIVE" "$PONLINE" "$STALE" "${ST:-Unknown}" \
            "$SCR" "$EFF_TU" "$EFF_TD" "$EFF_P" \
            "${C_LOW_PWR_OFF:-15}" "${C_EXT_T_UP_ON:-420}" "${C_EXT_T_DOWN_ON:-400}" \
            "${C_BOOST_SOC:-0}" "${C_MAX_FCC:-17600}" \
            "$SCHED" "$REMAIN" "$SOFF" "$SON" "${C_RAMP:-500}" \
            "$FAIR" "$P_ON" "$P_OFF" "$TU_ON" "$TU_OFF" "$TD_ON" "$TD_OFF" \
            "$KEEP_SRC" "$RT" "$FAN_OK" "$FAN_CAP" \
            "$(jesc "$(state_get PLAT)")" "$(jesc "$(state_get PLAT_NAME)")" \
            "$(jesc "$(state_get SOC_MODEL)")" "$(jesc "$(state_get BRAND)")" \
            "$(jesc "$(state_get MODEL)")" "$(jesc "$(state_get DEVICE)")" \
            "$(jesc "$(state_get VENDOR)")" "$(jesc "$(state_get VENDOR_NAME)")" \
            "$(jesc "$(state_get PROFILE)")" \
            "${_PA:-0}" "${_PU:-0}" "${_PK:-0}" \
            "$_FCCC_CFG" "$_FCCC_ON" "$_FCCC_PAUSED" "$_FCCC_ERR" "${C_FCCC_MD:-3}" "${C_FCCC_TGT:-12000}" \
            "${C_FCCC_UP:-430}" "${C_FCCC_DN:-400}" "${C_FCCC_DZ:-200}" "${C_FCCC_CLM:-0}" \
            "$_FCCC_EFF" "$_FCCC_STG" "${C_SOC_LIMIT:-0}" "$_SOC_HOLD" "$_tm" "$_tp_pass"
        ;;

    mode)
        M="$2"
        case "$M" in
            1|2|3|4|5) ;;
            *) echo "用法: ctl.sh mode 1|2|3|4|5  (1=低温 5=均衡 2=极致 3=自控 4=原厂)"; exit 1 ;;
        esac
        conf_set MODE "$M"
        log "切换到档位：$(mode_name $M)"
        if [ "$M" = "4" ]; then
            do_release
        else
            do_start >/dev/null
            echo "档位已切换 → $M ($(mode_name $M))"
        fi
        ;;

    soclimit)
        # ★ v3.6：单次充电上限（按电量停充）。0 = 关闭，50~100 = 到点停充
        _v=$2
        case "$_v" in ''|*[!0-9]*) echo "电量上限需填 0 或 50~100 的整数"; exit 1 ;; esac
        if [ "$_v" != "0" ] && { [ "$_v" -lt 50 ] || [ "$_v" -gt 100 ]; }; then
            echo "电量上限需在 50~100%"; exit 1
        fi
        conf_set SOC_LIMIT "$_v"
        if [ "$_v" = "0" ]; then
            # ★ v3.8.2：守护在跑时【不能】在这里直接 keep_off。
            #   守护内存里 DIRECT 仍是 1，下一拍会把它当成「温度停充被外部放开」，
            #   在 40~47℃ 又重新 keep_on ⇒ 关了上限还在停充。
            #   只写配置，SOC_HOLD / DIRECT 都留给守护释放（≤3 秒），
            #   这 3 秒界面还显示「已到 X%」，不会误报成温度停充。
            if [ -z "$(daemon_pid)" ]; then
                state_set SOC_HOLD 0
                if ! keep_off; then
                    log "关闭充电上限时释放停充失败"
                    echo "上限已关闭，但停充释放失败，请使用「一键交还」"
                    exit 1
                fi
                state_set DIRECT 0
                state_set DIRECT_SRC ""
            fi
            log "已关闭充电上限"
            echo "已关闭充电上限，会一直充到满"
        else
            _mode=$(conf_get MODE 4)
            if [ "$_mode" = "4" ]; then
                conf_set MODE 3
                do_start >/dev/null
                log "充电上限 ${_v}%：原厂档不接管，已切到「自己调」"
                echo "充电上限 ${_v}%；原厂档不接管充电，已切到「自己调」"
            else
                do_start >/dev/null
                log "充电上限设为 ${_v}%"
                echo "充电上限 ${_v}%，到点自动停充"
            fi
        fi
        ;;

    saveparams)
        _tocus=0
        # ★ 网页端「参数」卡片专用：写入参数 + 自动切到「自控」档
        #   （与 conf 分开，避免脚本里改 EXT_* 之类的操作把档位也切走）
        shift
        [ $# -gt 0 ] || { echo "用法: ctl.sh saveparams KEY=VALUE [...]"; exit 1; }
        _pwr_touched=0
        _force_max_req=0; _force_max_val=0; _force_w_req=0; _force_w_val=0
        _boost_w_req=0; _boost_w_val=0
        _tup_req=0; _tup_off_req=0; _tdn_req=0; _tdn_off_req=0; _cpw_req=0; _cpw_off_req=0
        for kv in "$@"; do
            k=${kv%%=*}; v=${kv#*=}
            case "$k" in
                LOW_PWR_W|LOW_PWR_W_OFF|FAIR_SCHED|LOW_T_UP_OFF|LOW_T_DOWN_OFF|CUS_PWR_W_OFF|CUS_T_UP_OFF|CUS_T_DOWN_OFF|LOW_T_UP|LOW_T_DOWN|EXT_T_UP|EXT_T_DOWN|EXT_T_UP_ON|EXT_T_DOWN_ON|CUS_PWR_W|CUS_T_UP|CUS_T_DOWN|CUS_FORCE_MAX|CUS_FORCE_W|CUS_BOOST_W|CUS_BOOST_SOC|CUS_BOOST_MARGIN|CUS_BOOST_NODES|BAL_PWR_W|BAL_PWR_W_OFF|BAL_T_UP|BAL_T_DOWN|BAL_T_UP_OFF|BAL_T_DOWN_OFF|HARD_T|MAX_FCC|BOOST_MAX_SOC|SCHED_OFF_DELAY|SCHED_ON_DELAY|RAMP_STEP_MA|PROTO_MASK|FCCC_ENABLE|FCCC_MODE|FCCC_TARGET_MA|FCCC_TEMP_UP|FCCC_TEMP_DOWN|FCCC_DEADZONE|FCCC_MAX_CLAMP)
                    valid_val "$k" "$v" || { echo "跳过非法/越界值: $kv"; continue; }
                    conf_set "$k" "$v"
                    case "$k" in
                        CUS_FORCE_MAX) _force_max_req=1; _force_max_val=$v ;;
                        CUS_FORCE_W)   _force_w_req=1; _force_w_val=$v ;;
                        CUS_BOOST_W)   _boost_w_req=1; _boost_w_val=$v ;;
                        MAX_FCC)       _pwr_touched=1 ;;
                        CUS_PWR_W)     _pwr_touched=1; _cpw_req=1 ;;
                        CUS_T_UP)      _tup_req=1 ;;
                        CUS_T_UP_OFF)  _tup_off_req=1 ;;
                        CUS_T_DOWN)    _tdn_req=1 ;;
                        CUS_T_DOWN_OFF) _tdn_off_req=1 ;;
                        CUS_PWR_W)     _cpw_req=1 ;;
                        CUS_PWR_W_OFF) _cpw_off_req=1 ;;
                    esac ;;
                *) echo "未知配置项: $k" ;;
            esac
        done
        # v3.8.7：强制最大电流和强制功率是互斥的两条路。
        #   只改其中一个时，自动把另一个清掉；两个同时提交时以「强制功率」为准。
        #   旧版两个都留着，守护按强制最大电流跑，用户填的 80W 看起来完全没生效。
        if [ "$_force_max_req" = 1 ] && [ "$_force_max_val" = 1 ]; then
            if [ "$_force_w_req" = 1 ] && [ "$_force_w_val" -gt 0 ]; then
                conf_set CUS_FORCE_MAX 0
                echo "强制功率优先，已关闭强制最大电流"
            else
                conf_set CUS_FORCE_W 0
                echo "强制最大电流已开，已清空强制功率"
            fi
        elif [ "$_force_w_req" = 1 ] && [ "$_force_w_val" -gt 0 ]; then
            conf_set CUS_FORCE_MAX 0
        fi
        # WebUI 只提供亮屏这套自定义参数；熄屏充电才是常见场景。旧版主参数写了，
        # 熄屏仍读旧的 *_OFF 值，表现就是“停充温度/功率设置不生效”。本次没单独提交
        # 熄屏值时，把主参数同步到熄屏档，避免两套参数悄悄分叉。
        [ "$_tup_req" = 1 ] && [ "$_tup_off_req" = 0 ] && conf_set CUS_T_UP_OFF "$(conf_get CUS_T_UP 400)"
        [ "$_tdn_req" = 1 ] && [ "$_tdn_off_req" = 0 ] && conf_set CUS_T_DOWN_OFF "$(conf_get CUS_T_DOWN 380)"
        [ "$_cpw_req" = 1 ] && [ "$_cpw_off_req" = 0 ] && conf_set CUS_PWR_W_OFF "$(conf_get CUS_PWR_W 45)"
        # 冲刺功率为 0 时，额外节点同步没有意义，顺手清掉，避免界面显示“开着但永远不写”。
        if { [ "$_boost_w_req" = 1 ] && [ "$_boost_w_val" = 0 ]; } || [ "$(conf_get CUS_BOOST_W 0)" = "0" ]; then
            conf_set CUS_BOOST_NODES 0
        fi
        # 高级参数里手动改过电流/功率上限后，作废「功率面板还原」的快照，
        # 避免之后点还原把用户刚手填的值覆盖回旧值。
        [ "$_pwr_touched" = "1" ] && state_set PWR_OLD_SET 0
        # ★ v2.9.1：不再因为改 CUS_* 就偷偷把档位切到「自己调」。
        #   旧版在极速/低温档打开「高级参数」，只改个硬停温度，档位就被换掉了。
        log "参数已保存"
        [ "$(conf_get MODE 4)" = "4" ] || do_start >/dev/null
        echo "参数已保存（档位不变）"
        ;;

    conf)
        shift
        [ $# -gt 0 ] || { echo "用法: ctl.sh conf KEY=VALUE [...]"; exit 1; }
        for kv in "$@"; do
            k=${kv%%=*}; v=${kv#*=}
            case "$k" in
                MODE|LOW_PWR_W|LOW_PWR_W_OFF|FAIR_SCHED|LOW_T_UP_OFF|LOW_T_DOWN_OFF|CUS_PWR_W_OFF|CUS_T_UP_OFF|CUS_T_DOWN_OFF|LOW_T_UP|LOW_T_DOWN|EXT_T_UP|EXT_T_DOWN|EXT_T_UP_ON|EXT_T_DOWN_ON|CUS_PWR_W|CUS_T_UP|CUS_T_DOWN|CUS_FORCE_MAX|CUS_FORCE_W|CUS_BOOST_W|CUS_BOOST_SOC|CUS_BOOST_MARGIN|CUS_BOOST_NODES|BAL_PWR_W|BAL_PWR_W_OFF|BAL_T_UP|BAL_T_DOWN|BAL_T_UP_OFF|BAL_T_DOWN_OFF|HARD_T|MAX_FCC|BOOST_MAX_SOC|SCHED_OFF_DELAY|SCHED_ON_DELAY|RAMP_STEP_MA|PROTO_MASK|FCCC_ENABLE|FCCC_MODE|FCCC_TARGET_MA|FCCC_TEMP_UP|FCCC_TEMP_DOWN|FCCC_DEADZONE|FCCC_MAX_CLAMP)
                    valid_val "$k" "$v" || { echo "跳过非法/越界值: $kv"; continue; }
                    conf_set "$k" "$v"; echo "$k=$v"
                    log "参数已保存" ;;
                *) echo "未知配置项: $k" ;;
            esac
        done
        # 原厂档下不要为了改个参数就把守护拉起来
        [ "$(conf_get MODE 4)" = "4" ] || do_start >/dev/null
        ;;

    # ---- 网页「充电功率」面板专用：只写电流/功率两个上限，不重启守护进程 ----
    #   ★ v2.9.3：旧实现走 saveparams，每松一次滑块就 do_start 一次，
    #   保护进程被反复杀掉重启，调电流时会掉一拍温度保护，FCCC 状态也被重置。
    pwrconf)
        shift
        _ma=$1; _pw=$2
        case "$_ma" in ''|*[!0-9]*) echo "电流不正确"; exit 1 ;; esac
        [ "$_ma" -ge 500 ] && [ "$_ma" -le 30000 ] || { echo "电流需在 500~30000mA"; exit 1; }
        case "$_pw" in ''|*[!0-9]*) _pw=$(( (_ma + 199) / 200 )) ;; esac
        [ "$_pw" -ge 0 ] && [ "$_pw" -le 2000 ] || _pw=2000
        # 第一次改之前把用户原来的配置存下来，还原时原样还回去
        if [ "$(state_get PWR_OLD_SET)" != "1" ]; then
            state_set PWR_OLD_MAX "$(conf_get MAX_FCC 0)"
            state_set PWR_OLD_CUS "$(conf_get CUS_PWR_W 45)"
            state_set PWR_OLD_SET 1
        fi
        conf_set MAX_FCC "$_ma"
        conf_set CUS_PWR_W "$_pw"
        log "网页设电流上限 ${_ma}mA（同步功率上限 ${_pw}W）"
        case "$(conf_get MODE 4)" in
            1) echo "电流上限已同步为 ${_ma}mA；但低温慢充档不执行它，切到「自己调」或「极速快充」才生效" ;;
            4) echo "电流上限已同步为 ${_ma}mA（原厂档不介入，切回自控档后生效）" ;;
            *) echo "电流上限已同步为 ${_ma}mA（保护进程下一拍按此执行）" ;;
        esac
        ;;
    pwrrestore)
        if [ "$(state_get PWR_OLD_SET)" = "1" ]; then
            _om=$(state_get PWR_OLD_MAX); _oc=$(state_get PWR_OLD_CUS)
            case "$_om" in ''|*[!0-9]*) _om=0 ;; esac
            case "$_oc" in ''|*[!0-9]*) _oc=45 ;; esac
            conf_set MAX_FCC "$_om"; conf_set CUS_PWR_W "$_oc"
            state_set PWR_OLD_SET 0
            echo "已恢复原来的上限（MAX_FCC=${_om}，CUS_PWR_W=${_oc}）"
        else
            echo "没有需要恢复的电流设置"
        fi
        ;;

    logclear) : > "$LOG" 2>/dev/null; echo "日志已清空" ;;
    start)   do_start ;;
    stop)    do_stop ;;
    restart) do_stop; do_start ;;
    release) do_release ;;
    capture) echo "已记录官方原厂充电上限 = $(capture_orig_upper)" ;;

    # ---- 安装/开机能力缓存（WebUI 只读它，不再每次扫描）----
    refreshcaps)
        caps_refresh "${2:-manual}" >/dev/null 2>&1
        echo "能力缓存已更新：$CAPS"
        ;;
    caps)
        [ -f "$CAPS" ] && cat "$CAPS" 2>/dev/null || echo "还没有能力缓存"
        ;;

    # ---- 节点映射（其它机型适配入口）----
    nodes)
        if [ -f "$NODES" ]; then
            echo "# 当前节点映射（$NODES）"
            cat "$NODES" 2>/dev/null
        else
            echo "# 使用默认节点（$NODES 不存在）"
        fi
        echo ""
        echo "# 解析后的生效值"
        echo "VOT=$VOT"
        echo "DCHG=$DCHG"
        echo "KEEPSOC=$KEEPSOC"
        echo "BAT=$BAT"
        echo "USB=$USB"
        echo "CMS=$CMS"
        echo "VFCS=$VFCS"
        echo "PROTO=$PROTO"
        echo "PWR=$GEN_PWR"
        echo "PWR_UNIT=$GEN_PWR_UNIT"
        echo "CHG_OFF=$CHG_OFF"
        echo "CHG_OFF_VAL=$CHG_OFF_VAL"
        echo "CHG_ON_VAL=$CHG_ON_VAL"
        ;;

    nodes-reset)
        rm -f "$NODES"
        rm -f "$CAPS"
        log "充电节点已恢复默认"
        caps_refresh reset >/dev/null 2>&1
        do_stop >/dev/null
        do_start
        echo "已清除 $NODES，守护已按默认节点重启"
        ;;

    # ---- 策略热重载（daemon.sh 的 USR1；不要用 HUP，HUP 绑的是退出）----
    policy-reload)
        p=$(daemon_pid)
        if [ -n "$p" ]; then
            if kill -USR1 "$p" 2>/dev/null; then
                echo "已通知守护重读策略 (pid $p)"
            else
                echo "通知失败（pid $p，守护可能正在退出）"
                exit 1
            fi
        else
            echo "守护未运行，策略将在下次启动时加载"
        fi
        ;;

    # ---- 策略引擎 jq：首次从 CDN 下载并缓存（大小 + SHA-256 强校验）----
    jq-status)
        if [ -f "$JQ" ]; then _sz=$(wc -c < "$JQ" 2>/dev/null); else _sz=0; fi
        if jq_ready; then
            echo "ready $("$JQ" --version 2>/dev/null) size=${_sz:-?} path=$JQ"
        elif [ -e "$JQ" ]; then
            echo "broken path=$JQ size=${_sz:-?} reason=not-executable"
        else
            echo "missing path=$JQ size=0"
        fi
        ;;

    ensure-jq)
        _force=0
        [ "$2" = "--force" ] && _force=1
        # 允许 /data/adb/iqoo_gt.jq.conf 覆盖下载源（空格分隔多个 URL）
        if [ -f "$JQ_CONF" ]; then
            _u=$(sed -n 's/^JQ_URLS=//p' "$JQ_CONF" 2>/dev/null | head -n1)
            [ -n "$_u" ] && JQ_URLS="$_u"
        fi
        if jq_ready && [ "$_force" = "0" ]; then
            echo "jq 已就绪：$("$JQ" --version 2>/dev/null)（$JQ）"
            exit 0
        fi
        [ -n "$CURL" ] && [ -x "$CURL" ] || { echo "缺少 curl，无法下载；可手动放置 jq 到 $JQ_CACHE"; exit 1; }
        mkdir -p "$JQ_CACHE_DIR" 2>/dev/null || { echo "无法创建 $JQ_CACHE_DIR"; exit 1; }
        _tmp=$JQ_CACHE.part
        _want=$(echo "$JQ_SHA256" | tr 'a-f' 'A-F')
        for _url in $JQ_URLS; do
            echo "下载：$_url"
            rm -f "$_tmp"
            "$CURL" -L -sS --fail -m 180 -o "$_tmp" "$_url" 2>/dev/null || { echo "  ↳ 下载失败"; continue; }
            _sz=$(wc -c < "$_tmp" 2>/dev/null)
            case "$_sz" in ''|*[!0-9]*) _sz=0 ;; esac
            if [ "$_sz" != "$JQ_SIZE" ]; then
                echo "  ↳ 大小不符（$_sz ≠ $JQ_SIZE），换源"
                rm -f "$_tmp"
                continue
            fi
            _sum=$(sha256sum "$_tmp" 2>/dev/null | cut -d' ' -f1 | tr 'a-f' 'A-F')
            if [ "$_sum" != "$_want" ]; then
                echo "  ↳ SHA-256 校验失败，换源"
                rm -f "$_tmp"
                continue
            fi
            chmod 755 "$_tmp"
            mv -f "$_tmp" "$JQ_CACHE"
            if jq_ready; then
                echo "完成：$("$JQ" --version 2>/dev/null)（$JQ）"
                log "解析组件已就绪"
                exit 0
            fi
            echo "  ↳ 二进制无法执行（架构不符？）"
            rm -f "$JQ_CACHE"
        done
        rm -f "$_tmp"
        echo "下载失败：可把 arm64 静态 jq 手动放到 $JQ_CACHE（chmod 755）"
        exit 1
        ;;

    # ---- AI 代理（避开 WebView 的 CORS；Key 只存在单次请求，用完即删）----
    ai)
        [ -f "$AI_CONF" ] || { echo "AI 未配置：$AI_CONF 不存在"; exit 1; }
        _url=$(sed -n 's/^API_URL=//p' "$AI_CONF" 2>/dev/null | head -n1)
        if [ -f "$AI_KEY_FILE" ]; then
            _key=$(cat "$AI_KEY_FILE" 2>/dev/null)
        else
            _key=$(sed -n 's/^API_KEY=//p' "$AI_CONF" 2>/dev/null | head -n1)   # 兼容旧版配置文件
        fi
        [ -n "$_url" ] && [ -n "$_key" ] || { echo "AI 配置缺少 API_URL/API_KEY"; exit 1; }
        [ -f "$AI_REQ" ] || { echo "请求体不存在：$AI_REQ"; exit 1; }
        _url=${_url%/}
        [ -n "$CURL" ] && [ -x "$CURL" ] || { echo "缺少 curl，无法转发 AI 请求"; exit 1; }
        # 超时可由页面通过 ai.conf 的 AI_TIMEOUT 指定（秒，5~300）
        _to=$(sed -n 's/^AI_TIMEOUT=//p' "$AI_CONF" 2>/dev/null | head -n1)
        case "$_to" in ''|*[!0-9]*) _to=120 ;; esac
        [ "$_to" -lt 5 ] && _to=5
        [ "$_to" -gt 300 ] && _to=300
        _cfg=/data/adb/iqoo_gt.curlrc
        _out=/data/adb/iqoo_gt.ai-resp.json
        _err=/data/adb/iqoo_gt.ai-err.txt
        _code=/data/adb/iqoo_gt.ai-code.txt
        umask 077
        printf 'header = "Authorization: Bearer %s"\n' "$_key" > "$_cfg"
        # 无论成功失败都擦掉：Key 文件 + curlrc（阅后即焚）
        trap 'rm -f "$_cfg" "$AI_KEY_FILE"' EXIT HUP INT TERM
        "$CURL" -sS -m "$_to" -K "$_cfg" \
            -H 'Content-Type: application/json' \
            --data-binary @"$AI_REQ" \
            -o "$_out" -w '%{http_code}' \
            "$_url/chat/completions" > "$_code" 2> "$_err"
        _rc=$?
        cat "$_out" 2>/dev/null
        if [ "$_rc" -ne 0 ]; then
            echo "网络错误：$(head -c 200 "$_err" 2>/dev/null | tr '\n' ' ')（curl exit $_rc）" >&2
        else
            case "$(cat "$_code" 2>/dev/null)" in
                2*) : ;;
                *) echo "HTTP $(cat "$_code" 2>/dev/null)" >&2 ;;
            esac
        fi
        rm -f "$_cfg" "$AI_KEY_FILE"
        exit $_rc
        ;;

    update)
        do_update "$2"
        ;;
    log)
        N=${2:-15}
        tail -n "$N" "$LOG" 2>/dev/null || echo "(暂无日志)"
        ;;
    csv)
        N=${2:-10}
        tail -n "$N" "$CSV" 2>/dev/null || echo "(暂无数据)"
        ;;
    *)
        cat <<EOF
Vivo iQOO充电管理、温度伪装 控制台
  ctl.sh status                单行 JSON 状态
  ctl.sh mode 1|2|3|4|5          1=低温 5=均衡 2=极致 3=自控 4=原厂
  ctl.sh soclimit 0|50-100     单次充电上限（0=关闭）
  ctl.sh conf KEY=VALUE ...    例: ctl.sh conf CUS_PWR_W=50 CUS_T_UP=410
  ctl.sh start|stop|restart
  ctl.sh release               立即交还官方
  ctl.sh capture               重新记录原厂充电上限
  ctl.sh log [N] | csv [N]
  ctl.sh nodes | nodes-reset   查看/重置节点映射（适配其它机型）
  ctl.sh update                检查更新（对接 GitHub 仓库）
  ctl.sh policy-reload         热重载策略文件
  ctl.sh jq-status             查看策略引擎 jq 是否就绪
  ctl.sh ensure-jq [--force]   下载/校验 jq（首次用创造模式时自动调用）
  ctl.sh ai                    AI 代理（网页端专用）
EOF
        ;;
esac
