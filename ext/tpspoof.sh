#!/system/bin/sh
# ============================================================
#  iQOO GT —— 分区温度伪装引擎
#  作者：雪花
# ------------------------------------------------------------
#  能伪装哪些部位：电池 / 处理器 / 显卡 / 运行内存 / 摄像头
#  每一条都做「写入后回读校验」：回读等于写入值才算生效，
#  只读节点会明确标记为「内核不让改」，绝不谎报成功。
#
#  配置：/data/adb/iqoo_gt.tpspoof.conf
#  状态：/data/adb/iqoo_gt.tpspoof.st
#  原值：/data/adb/iqoo_gt.tpspoof.orig（关闭时按原值还原）
#  pid ：ext/run/tpspoof.pid
# ============================================================
EXT=$(cd "${0%/*}" 2>/dev/null && pwd)
[ -n "$EXT" ] || EXT=/data/adb/modules/iqoo_gt/ext
MODDIR=${EXT%/ext}
RUN=${TP_RUN:-$EXT/run}
SELF="$EXT/tpspoof.sh"
mkdir -p "$RUN" 2>/dev/null

CONF=${TP_CONF:-/data/adb/iqoo_gt.tpspoof.conf}
ST=${TP_ST:-/data/adb/iqoo_gt.tpspoof.st}
ORIG=${TP_ORIG:-/data/adb/iqoo_gt.tpspoof.orig}
NODEF=${TP_NODES:-/data/adb/iqoo_gt.tpspoof.nodes}   # 已被伪造的节点清单：守护据此绕开假温度
PIDF=$RUN/tpspoof.pid
LOG=/data/adb/iqoo_gt.log
MODSTATE=/data/adb/iqoo_gt.state

ZONES="batt cpu gpu ddr cam"

log() {
    { echo "$(date '+%H:%M:%S') $*" >> "$LOG"; } 2>/dev/null
    if [ -f "$LOG" ]; then
        _sz=$(wc -c < "$LOG" 2>/dev/null)
        if [ "${_sz:-0}" -gt 65536 ]; then
            { tail -n 300 "$LOG" > "$LOG.tmp"; } 2>/dev/null && mv -f "$LOG.tmp" "$LOG" 2>/dev/null
        fi
    fi
}

# ---------------- 配置 ----------------
conf_init() {
    [ -f "$CONF" ] && return 0
    cat > "$CONF" <<'EOF'
# 温度伪装：1=开启  0=关闭；温度单位 ℃（可填 25~65 的整数）
BATT_ON=0
BATT_T=38
CPU_ON=0
CPU_T=45
GPU_ON=0
GPU_T=45
DDR_ON=0
DDR_T=45
CAM_ON=0
CAM_T=45
EOF
}

cfg_get() {   # $1=键 $2=缺省
    _v=$(sed -n "s/^$1=//p" "$CONF" 2>/dev/null | head -n1)
    case "$_v" in ''|*[!0-9]*) _v=$2 ;; esac
    echo "$_v"
}

cfg_set() {   # $1=键 $2=值
    conf_init
    if grep -q "^$1=" "$CONF" 2>/dev/null; then
        sed -i "s/^$1=.*/$1=$2/" "$CONF" 2>/dev/null
    else
        echo "$1=$2" >> "$CONF" 2>/dev/null
    fi
}

# ---------------- 节点发现 ----------------
BATT_NODES=""; CPU_NODES=""; GPU_NODES=""; DDR_NODES=""; CAM_NODES=""

discover_nodes() {
    BATT_NODES=""
    if [ -d /sys/class/cms_class ]; then
        for _n in fixed_temp primary_board_temp main_batt_temp bat_btb_temp; do
            [ -e "/sys/class/cms_class/$_n" ] && BATT_NODES="$BATT_NODES /sys/class/cms_class/$_n"
        done
    fi
    [ -e /sys/class/power_supply/battery/temp ] && BATT_NODES="$BATT_NODES /sys/class/power_supply/battery/temp"

    CPU_NODES=""; GPU_NODES=""; DDR_NODES=""; CAM_NODES=""
    for _z in /sys/class/thermal/thermal_zone*; do
        [ -e "$_z/temp" ] || continue
        _ty=$(cat "$_z/type" 2>/dev/null | tr 'A-Z' 'a-z')
        case "$_ty" in
            *gpu*|*kgsl*|*mali*)      GPU_NODES="$GPU_NODES $_z/temp" ;;
            *ddr*|*dram*)             DDR_NODES="$DDR_NODES $_z/temp" ;;
            *cam*|*camera*)           CAM_NODES="$CAM_NODES $_z/temp" ;;
            *cpu*|*cluster*|*core*|*soc*|*tsens*|*apc*|*little*|*big*|*gold*|*silver*)
                                      CPU_NODES="$CPU_NODES $_z/temp" ;;
        esac
    done
}

zone_nodes() {   # $1=zone 键
    case "$1" in
        batt) echo "$BATT_NODES" ;;
        cpu)  echo "$CPU_NODES" ;;
        gpu)  echo "$GPU_NODES" ;;
        ddr)  echo "$DDR_NODES" ;;
        cam)  echo "$CAM_NODES" ;;
        *)    echo "" ;;
    esac
}

# ---------------- 单位自适应 ----------------
# 节点原值可能用 ℃(36) / 0.1℃(365) / 0.01℃(3650) / 毫℃(36500)，按原值量级换算
calc_val() {   # $1=原值 $2=目标℃
    _cur=$1; _t=$2
    case "$_cur" in
        *.*)
            # 原来是 38.5 就写 38.5，原来是 38.50 就写 38.50：
            # 有的内核节点按字符串比对格式，位数不对会回读不一致
            _dec=${_cur#*.}
            _d=${#_dec}
            [ "$_d" -ge 1 ] || _d=1
            [ "$_d" -le 3 ] || _d=3
            printf "%.${_d}f" "$_t"
            return 0 ;;
    esac
    _a=$_cur
    case "$_a" in -*) _a=${_a#-} ;; esac
    case "$_a" in ''|*[!0-9]*) return 1 ;; esac
    if [ "$_a" -ge 10000 ]; then printf '%s' "$(( _t * 1000 ))"
    elif [ "$_a" -ge 1000 ]; then printf '%s' "$(( _t * 100 ))"
    elif [ "$_a" -ge 100 ]; then printf '%s' "$(( _t * 10 ))"
    else printf '%s' "$_t"
    fi
}

save_orig() {   # $1=路径 $2=原值
    [ -f "$ORIG" ] || : > "$ORIG" 2>/dev/null
    grep -q "^$1=" "$ORIG" 2>/dev/null && return 0
    echo "$1=$2" >> "$ORIG" 2>/dev/null
}

# 写一个节点：0=成功/已一致  1=不可写  2=写入后回读不一致
put_node() {   # $1=路径 $2=目标℃
    _p=$1; _t=$2
    _cur=$(cat "$_p" 2>/dev/null)
    [ -n "$_cur" ] || return 1
    _want=$(calc_val "$_cur" "$_t") || return 1
    [ "$_cur" = "$_want" ] && return 0
    [ -w "$_p" ] || return 1
    save_orig "$_p" "$_cur"
    printf '%s\n' "$_want" > "$_p" 2>/dev/null
    _back=$(cat "$_p" 2>/dev/null)
    [ "$_back" = "$_want" ] && return 0
    return 2
}

# ---------------- 应用一轮 ----------------
apply_all() {
    _stfile="$ST.tmp"
    _ndfile="$NODEF.tmp"
    : > "$_stfile" 2>/dev/null
    : > "$_ndfile" 2>/dev/null
    _batt_ok=0
    for _z in $ZONES; do
        _u=$(echo "$_z" | tr 'a-z' 'A-Z')
        _on=$(cfg_get "${_u}_ON" 0)
        _tt=$(cfg_get "${_u}_T" 40)
        [ "$_tt" -ge 25 ] || _tt=25
        [ "$_tt" -le 65 ] || _tt=65
        _total=0; _ok=0; _ro=0
        if [ "$_on" = "1" ]; then
            for _p in $(zone_nodes "$_z"); do
                [ -e "$_p" ] || continue
                _total=$(( _total + 1 ))
                put_node "$_p" "$_tt"
                case $? in
                    0) _ok=$(( _ok + 1 )); echo "$_p" >> "$_ndfile" 2>/dev/null ;;
                    1) _ro=$(( _ro + 1 )) ;;
                esac
            done
        else
            for _p in $(zone_nodes "$_z"); do
                [ -e "$_p" ] && _total=$(( _total + 1 ))
            done
        fi
        if [ "$_on" != "1" ]; then _s=none
        elif [ "$_total" = "0" ]; then _s=none
        elif [ "$_ok" = "$_total" ]; then _s=ok
        elif [ "$_ok" -gt 0 ]; then _s=part
        else _s=ro
        fi
        echo "$_u=$_on|$_tt|$_s|$_ok|$_total" >> "$_stfile" 2>/dev/null
        [ "$_z" = "batt" ] && [ "$_ok" -gt 0 ] && _batt_ok=1
    done
    mv -f "$_stfile" "$ST" 2>/dev/null
    mv -f "$_ndfile" "$NODEF" 2>/dev/null
    set_active "$_batt_ok"
}

set_active() {
    _v=$1
    # 状态文件不在也要建出来：否则守护读不到 EXT_TPOFF_ACTIVE，
    # 电池路伪装开着时它仍拿被伪装的温度做判断（假保护）
    [ -f "$MODSTATE" ] || : > "$MODSTATE" 2>/dev/null
    [ -f "$MODSTATE" ] || return 0
    if grep -q '^EXT_TPOFF_ACTIVE=' "$MODSTATE" 2>/dev/null; then
        sed -i "s/^EXT_TPOFF_ACTIVE=.*/EXT_TPOFF_ACTIVE=$_v/" "$MODSTATE" 2>/dev/null
    else
        echo "EXT_TPOFF_ACTIVE=$_v" >> "$MODSTATE" 2>/dev/null
    fi
}

# ---------------- 还原 ----------------
restore_all() {
    rm -f "$NODEF" 2>/dev/null
    [ -f "$ORIG" ] || return 0
    while IFS='=' read -r _p _v; do
        case "$_p" in /sys/*) ;; *) continue ;; esac
        case "$_p" in *[!A-Za-z0-9_/.-]*) continue ;; esac
        [ -w "$_p" ] || continue
        printf '%s\n' "$_v" > "$_p" 2>/dev/null
    done < "$ORIG"
    rm -f "$ORIG" 2>/dev/null
}

# ---------------- 运行控制 ----------------
pid_alive() {
    _p=$(cat "$PIDF" 2>/dev/null)
    [ -n "$_p" ] && kill -0 "$_p" 2>/dev/null
}

any_on() {
    for _z in $ZONES; do
        _u=$(echo "$_z" | tr 'a-z' 'A-Z')
        [ "$(cfg_get "${_u}_ON" 0)" = "1" ] && return 0
    done
    return 1
}

do_start() {
    if pid_alive; then return 0; fi
    discover_nodes
    apply_all
    setsid sh "$SELF" _loop >/dev/null 2>&1 &
    sleep 1
    pid_alive && log "温度伪装已启动" || log "温度伪装启动失败"
}

do_stop() {
    if pid_alive; then
        _p=$(cat "$PIDF" 2>/dev/null)
        kill -TERM "$_p" 2>/dev/null
        sleep 1
        kill -0 "$_p" 2>/dev/null && kill -9 "$_p" 2>/dev/null
    fi
    rm -f "$PIDF" 2>/dev/null
    restore_all
    rm -f "$ST" 2>/dev/null
    set_active 0
    log "温度伪装已关闭，温度已还原"
}

_loop() {
    echo $$ > "$PIDF" 2>/dev/null
    trap 'restore_all; rm -f "$ST" "$PIDF"; set_active 0; log "温度伪装已停止"; exit 0' TERM INT HUP
    _n=0
    while :; do
        _n=$(( _n + 1 ))
        [ $(( _n % 60 )) -eq 1 ] && discover_nodes
        apply_all
        sleep 1
    done
}

# ---------------- 状态输出 ----------------
out_status() {
    _run=0
    pid_alive && _run=1
    _body=""
    for _z in $ZONES; do
        _u=$(echo "$_z" | tr 'a-z' 'A-Z')
        _on=$(cfg_get "${_u}_ON" 0)
        _tt=$(cfg_get "${_u}_T" 40)
        _line=$(grep "^$_u=" "$ST" 2>/dev/null | head -n1)
        _s=none; _ok=0; _total=0
        if [ -n "$_line" ]; then
            _rest=${_line#*=}
            _oifs=$IFS; IFS='|'; set -f
            set -- $_rest
            IFS=$_oifs; set +f
            _s=${3:-none}; _ok=${4:-0}; _total=${5:-0}
        fi
        case "$_s" in ok|part|ro|none) ;; *) _s=none ;; esac
        case "$_ok" in ''|*[!0-9]*) _ok=0 ;; esac
        case "$_total" in ''|*[!0-9]*) _total=0 ;; esac
        [ -n "$_body" ] && _body="$_body,"
        _body="$_body{\"k\":\"$_z\",\"on\":$_on,\"t\":$_tt,\"st\":\"$_s\",\"ok\":$_ok,\"total\":$_total}"
    done
    printf '{"ok":1,"run":%s,"zones":[%s]}' "$_run" "$_body"
}

# ---------------- 设置一个部位 ----------------
do_set() {   # $1=zone $2=on/off $3=温度
    # 注意：这里刻意不用 _z/_u 做局部变量，下面的 restore_all/apply_all/discover_nodes
    # 内部会循环重写 _z、_u，用完会串味（历史上就出现过提示「已生效：cam」的乌龙）
    _dz=$1; _don=$2; _dt=$3
    case "$_dz" in batt|cpu|gpu|ddr|cam) ;; *) echo "部位不正确"; return 1 ;; esac
    case "$_don" in 1|on) _don=1 ;; 0|off) _don=0 ;; *) echo "开关不正确"; return 1 ;; esac
    _du=$(echo "$_dz" | tr 'a-z' 'A-Z')
    if [ -n "$_dt" ]; then
        case "$_dt" in ''|*[!0-9]*) echo "温度必须是整数"; return 1 ;; esac
        [ "$_dt" -ge 25 ] && [ "$_dt" -le 65 ] || { echo "温度需在 25~65℃"; return 1; }
        cfg_set "${_du}_T" "$_dt"
    fi
    cfg_set "${_du}_ON" "$_don"

    if any_on; then
        # 先整体还原再重新施加，避免关掉某部位后残留伪造值
        restore_all
        discover_nodes
        if pid_alive; then
            apply_all
        else
            do_start
        fi
        if [ "$_don" = "1" ]; then
            echo "已开启：$_dz → $(cfg_get "${_du}_T" 40)℃（状态见面板）"
        else
            echo "已关闭：$_dz 温度已还原"
        fi
    else
        do_stop
        echo "全部关闭，温度已还原"
    fi
}

# ---------------- 入口 ----------------
conf_init
case "$1" in
    start)  do_start ;;
    stop)   do_stop ;;
    status) out_status ;;
    set)    do_set "$2" "$3" "$4" ;;
    _loop)  _loop ;;
    watch)
        if any_on; then pid_alive || do_start; else pid_alive && do_stop; fi
        ;;
    alloff)
        for _z in $ZONES; do
            _u=$(echo "$_z" | tr 'a-z' 'A-Z')
            cfg_set "${_u}_ON" 0
        done
        do_stop
        echo "已全部关闭，温度已还原"
        ;;
    restore) restore_all ;;
    *) echo "用法: tpspoof.sh {start|stop|status|set <batt|cpu|gpu|ddr|cam> <0|1> [℃]|alloff|restore}" ;;
esac
exit 0
