#!/system/bin/sh
# ============================================================
#  Vivo iQOO充电管理、温度伪装 —— 分区温度伪装引擎（读取层伪装版）
#  作者：雪花
# ------------------------------------------------------------
#  老做法是直接往 /sys 里写温度，但多数内核把这些节点设成只读，
#  于是出现「1/4 个节点可写」——看起来开了，系统读到的还是真温度。
#
#  新做法：先造一个内容可控的小文件，再用 bind mount 把它盖在
#  真实温度节点上。之后所有进程（系统、游戏、温控 HAL、监控软件）
#  打开这个路径，读到的都是我们写的值，不需要节点本身可写。
#  如果内核连 bind mount 都不允许，才回退到原来的「直接写节点」。
#
#  配置：/data/adb/iqoo_gt.tpspoof.conf
#  状态：/data/adb/iqoo_gt.tpspoof.st
#  原值：/data/adb/iqoo_gt.tpspoof.orig
#  节点：ext/run/nodes（zone|path|label）
#  挂载：ext/run/mounted（path|src）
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
# v2.6：原值保险副本。
#   orig 文件在异常退出/被清空时可能丢失，导致「关不掉伪装、温度卡住」。
#   这里额外存一份只增不改的备份（ORIG 第二列是原值，格式完全相同），
#   还原时如果 orig 里找不到某条，就从备份里找。
ORIG_BAK=${TP_ORIG_BAK:-/data/adb/iqoo_gt.tpspoof.orig.bak}
NODEF=${TP_NODES:-/data/adb/iqoo_gt.tpspoof.nodes}
PIDF=$RUN/tpspoof.pid
LOG=/data/adb/iqoo_gt.log
MODSTATE=${TP_STATE:-/data/adb/iqoo_gt.state}
# 总开关 EXT_TPOFF 存在 enhance 的配置文件里；分项开关一变就同步它，
# 否则 enhance.sh watch 会以为「总开关关着」并把刚打开的分项 alloff 掉。
EXT_CONF_FILE=${EXT_CONF:-/data/adb/iqoo_gt.ext.conf}

NODES=$RUN/nodes
MOUNTED=$RUN/mounted
REALC=$RUN/real
# v2.3: 记录挂载所在的命名空间模式（nsenter / nsenter-f / su-nsenter / local）
NSMODE=$RUN/nsmode
# v2.4: 跨命名空间回读验证结果（全局可见 / 仅本地可见 / 无法判定 三个计数）
NSTEST=$RUN/nstest
# v2.5: 方案 A 的「待拉起」标记。
#   WebUI 点开关时只写配置 + 建这个标记，真正的 do_start 交给 daemon——
#   daemon 是 service.sh 在 late_start（全局 mount ns）里拉起的，它再调
#   enhance.sh watch 起 tpspoof，天然就在全局命名空间，不依赖 nsenter。
#   这样即使设备既没有可用的 su --mount-master、也没有 nsenter，也能全局生效。
PENDING=$RUN/pending
# v3.8.7：WebUI 可能和真正的挂载不在同一个 mount namespace。
#   do_stop 只写这个请求文件，由运行在全局命名空间的 daemon 执行真正的 unmount。
RESTORE_REQ=${TP_RESTORE_REQ:-/data/adb/iqoo_gt.restore_req}
TPFS=${TP_FS:-/data/adb/iqoo_gt.tpfs}
SYS=${TP_SYS:-/sys}

# 跨命名空间命令单独限时：个别 Root 后端/SELinux 阻塞时，不能拖垮交还流程。
tp_to() {
    _tt_s=$1; shift
    if command -v timeout >/dev/null 2>&1; then
        timeout "$_tt_s" "$@"
    else
        "$@"
    fi
}

# ============================================================
#  v3.9.0：Android framework 同步（借鉴 Extreme GT Plus 的接口）
# ------------------------------------------------------------
#  只 bind mount battery/temp 时，Android 的 BatteryService 仍然缓存着
#  上一次 dumpsys battery set 的假值：主页、通知栏、第三方 App 读
#  BatteryManager 看到的是旧值，和本模块面板对不上。
#  这里补两件事：
#    ① battery/uevent 也 bind 一份，替换 POWER_SUPPLY_TEMP=；
#    ② 开/关/改温度/插拔时执行 dumpsys battery set/reset。
#  不是高频轮询：只在状态变化和 60 秒 keepalive 时调用，CPU 很低。
# ============================================================
BATT_SYS=${TP_BATT:-$SYS/class/power_supply/battery}
# 少数机型电池目录叫 bms/batt，不是 battery；默认路径不存在时自动换一个，
# 否则整个温度伪装会挂到一个不存在的节点上，界面显示成功、系统完全没变。
if [ -z "$TP_BATT" ] && [ ! -d "$BATT_SYS" ]; then
    for _tb in battery bms batt; do
        if [ -d "$SYS/class/power_supply/$_tb" ]; then
            BATT_SYS="$SYS/class/power_supply/$_tb"
            break
        fi
    done
fi
UEVENT=${TP_UEVENT:-$BATT_SYS/uevent}
FW_STATE=$RUN/fw.state       # 上一次 dumpsys 的 temp/status/level/ac/usb
FW_HOLD=$RUN/fw.hold         # 插枪后等快充握手的截止时间
FW_REAL_UEVENT=$RUN/uevent.real
FW_FAIL=$RUN/fw.fail          # dumpsys 被 SELinux/系统拒绝时冷却 60 秒，避免反复卡顿
FW_BOOT=$RUN/fw.boot          # 记录写入 framework 时的 boot_id，重启后强制先 reset
FW_RFAIL=$RUN/fw.rfail        # dumpsys reset 失败冷却，避免关闭后每 5 秒卡一次

# ★ v2.7：温度伪装只保留电池一路。
#   原来有 batt/cpu/gpu/ddr/cam 五路，实测：
#     · 除电池外，其他四路对充电速度和温度保护没有直接作用
#     · 每多一路就多一批 bind 挂载，启动更慢、出错面更大
#   现在只做电池温度，减少复杂度，专注把这一路做稳。
ZONES="batt"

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
    # v3.9.0：和 lib.sh 的 conf_get 一样改成 shell 内建 read。
    # 旧版 sed|head 每次 2 个 fork；温度循环每 5 秒要读 2~3 次，白烧 CPU。
    _cg_v=""
    if [ -f "$CONF" ]; then
        while IFS='=' read -r _cg_k _cg_val; do
            if [ "$_cg_k" = "$1" ]; then _cg_v=$_cg_val; break; fi
        done < "$CONF"
    fi
    case "$_cg_v" in ''|*[!0-9]*) _cg_v=$2 ;; esac
    echo "$_cg_v"
}

cfg_set() {   # $1=键 $2=值
    conf_init
    _cg_tmp="$CONF.write.tmp"
    if grep -q "^$1=" "$CONF" 2>/dev/null; then
        sed "s/^$1=.*/$1=$2/" "$CONF" > "$_cg_tmp" 2>/dev/null && \
            mv -f "$_cg_tmp" "$CONF" 2>/dev/null || rm -f "$_cg_tmp" 2>/dev/null
    else
        echo "$1=$2" >> "$CONF" 2>/dev/null
    fi
}

# 把「是否还有任意一路开启」同步成 enhance 的总开关 EXT_TPOFF。
# v3.8.5：旧 tpset 只写 BATT_ON=1，EXT_TPOFF 仍是 0；daemon 每 6 秒的
# watch 看到总开关 0 就 alloff，表现就是「温度伪装开了几秒又自动关闭」。
sync_master() {
    _sym_v=0
    any_on && _sym_v=1
    if [ -f "$EXT_CONF_FILE" ]; then
        if grep -q '^EXT_TPOFF=' "$EXT_CONF_FILE" 2>/dev/null; then
            sed -i "s/^EXT_TPOFF=.*/EXT_TPOFF=$_sym_v/" "$EXT_CONF_FILE" 2>/dev/null
        else
            echo "EXT_TPOFF=$_sym_v" >> "$EXT_CONF_FILE" 2>/dev/null
        fi
    else
        printf 'EXT_TPOFF=%s\n' "$_sym_v" > "$EXT_CONF_FILE" 2>/dev/null
    fi
    return 0
}

# ---------------- 节点发现 ----------------
canon() { readlink -f "$1" 2>/dev/null || echo "$1"; }

discover_nodes() {
    _tmp=$NODES.tmp
    : > "$_tmp" 2>/dev/null
    _add() {   # $1=zone $2=路径 $3=说明
        [ -e "$2" ] || return 0
        _p=$(canon "$2")
        [ -r "$_p" ] || return 0
        grep -qF "|$_p|" "$_tmp" 2>/dev/null && return 0
        echo "$1|$_p|$3" >> "$_tmp" 2>/dev/null
    }
    # 电池：vivo 私有 cms 节点 + 标准 power_supply + 名字像电池的热区
    for _dn in fixed_temp primary_board_temp main_batt_temp bat_btb_temp; do
        _add batt "$SYS/class/cms_class/$_dn" "cms:$_dn"
    done
    for _b in battery bms batt; do
        _add batt "$SYS/class/power_supply/$_b/temp" "power_supply:$_b"
    done

    for _z in $SYS/class/thermal/thermal_zone*; do
        [ -e "$_z/temp" ] || continue
        _ty=$(cat "$_z/type" 2>/dev/null | tr 'A-Z' 'a-z')
        case "$_ty" in
            *batt*|*btb*|*battery*|*chg*|*charger*) _add batt "$_z/temp" "tz:$_ty" ;;
            *gpu*|*kgsl*|*mali*)                    _add gpu  "$_z/temp" "tz:$_ty" ;;
            *ddr*|*dram*)                           _add ddr  "$_z/temp" "tz:$_ty" ;;
            *cam*|*camera*)                         _add cam  "$_z/temp" "tz:$_ty" ;;
            *cpu*|*cluster*|*core*|*soc*|*tsens*|*apc*|*little*|*big*|*gold*|*silver*)
                                                    _add cpu  "$_z/temp" "tz:$_ty" ;;
        esac
    done
    mv -f "$_tmp" "$NODES" 2>/dev/null || : > "$NODES"
}

nodes_for() {   # $1=zone，输出路径
    awk -F'|' -v z="$1" '$1==z {print $2}' "$NODES" 2>/dev/null
}

first_node() {
    nodes_for "$1" | head -n1
}

# ---------------- 单位换算 ----------------
calc_val() {   # $1=原值 $2=目标℃
    _cur=$1; _t=$2
    case "$_cur" in
        *.*)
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

to_dc() {   # 原始读数 → 0.1℃
    _v=$1
    case "$_v" in
        *.*) awk -v v="$_v" 'BEGIN{printf "%d", v*10}' 2>/dev/null; return ;;
    esac
    case "$_v" in ''|*[!0-9]*) echo ""; return ;; esac
    if [ "$_v" -ge 10000 ]; then echo $(( _v / 100 ))
    elif [ "$_v" -ge 1000 ]; then echo $(( _v / 10 ))
    elif [ "$_v" -ge 100 ]; then echo "$_v"
    else echo $(( _v * 10 ))
    fi
}

# ---------------- 原值 / 挂载记录 ----------------
orig_val() {
    awk -F'|' -v p="$1" '$1==p {print $2; exit}' "$ORIG" 2>/dev/null
}
orig_method() {
    awk -F'|' -v p="$1" '$1==p {print $3; exit}' "$ORIG" 2>/dev/null
}
orig_has() {
    awk -F'|' -v p="$1" '$1==p {f=1} END{exit !f}' "$ORIG" 2>/dev/null
}
save_orig() {   # $1=path $2=value $3=method
    orig_has "$1" && return 0
    echo "$1|$2|$3" >> "$ORIG" 2>/dev/null
    # v2.6：同时写一份保险副本（只增不改，永不删除）
    #   这样即使 ORIG 被异常清空，还原时还能从备份里找回真实原值。
    if [ -n "$2" ]; then
        grep -qF "$1|" "$ORIG_BAK" 2>/dev/null || echo "$1|$2|$3" >> "$ORIG_BAK" 2>/dev/null
    fi
}
orig_del() {
    [ -f "$ORIG" ] || return 0
    awk -F'|' -v p="$1" '$1!=p' "$ORIG" > "$ORIG.tmp" 2>/dev/null && mv -f "$ORIG.tmp" "$ORIG" 2>/dev/null
}

mounted_src() {
    awk -F'|' -v p="$1" '$1==p {print $2; exit}' "$MOUNTED" 2>/dev/null
}
is_mounted() {
    grep -qF " $1 " /proc/mounts 2>/dev/null
}
mark_mounted() {
    is_mounted "$1" && return 0
    grep -qF "$1|" "$MOUNTED" 2>/dev/null && return 0
    echo "$1|$2" >> "$MOUNTED" 2>/dev/null
}
unmark_mounted() {
    [ -f "$MOUNTED" ] || return 0
    awk -F'|' -v p="$1" '$1!=p' "$MOUNTED" > "$MOUNTED.tmp" 2>/dev/null && mv -f "$MOUNTED.tmp" "$MOUNTED" 2>/dev/null
}

umount_node() {
    _p=$1
    _i=0
    _seen=0
    _recorded=0
    is_mounted "$_p" && _seen=1
    grep -qF "$_p|" "$MOUNTED" 2>/dev/null && _recorded=1
    # 即使当前命名空间看不到，也尝试一次 umount：如果调用者恰好在 init ns
    # （daemon / _restore_only），这一步才会真正把挂载卸掉。
    if [ "$_seen" = "1" ] || [ "$_recorded" = "1" ]; then
        while [ "$_i" -lt 3 ]; do
            umount "$_p" 2>/dev/null || umount -l "$_p" 2>/dev/null
            is_mounted "$_p" || break
            _i=$(( _i + 1 ))
        done
    fi
    if is_mounted "$_p"; then
        return 1
    fi
    # 有记录但当前 ns 看不见：可能挂在 init ns，不能删记录，否则重启前永远失联。
    if [ "$_recorded" = "1" ] && [ "$_seen" = "0" ]; then
        return 2
    fi
    unmark_mounted "$_p"
    return 0
}

# ---------------- 伪装源文件 ----------------
ensure_fs() {
    [ -d "$TPFS" ] || mkdir -p "$TPFS" 2>/dev/null
    is_mounted "$TPFS" && return 0
    mount -t tmpfs -o size=256k,mode=0755,context=u:object_r:sysfs:s0 tmpfs "$TPFS" 2>/dev/null || \
    mount -t tmpfs -o size=256k,mode=0755 tmpfs "$TPFS" 2>/dev/null || true
}

src_for() {
    echo "$TPFS/$(echo "$1" | tr '/' '_')"
}

write_src() {   # $1=文件 $2=内容
    chmod 644 "$1" 2>/dev/null
    printf '%s\n' "$2" > "$1" 2>/dev/null || return 1
    chmod 444 "$1" 2>/dev/null
    chcon u:object_r:sysfs:s0 "$1" 2>/dev/null
    return 0
}

mount_one() {   # $1=src $2=target
    mount --bind "$1" "$2" 2>/dev/null || mount -o bind "$1" "$2" 2>/dev/null
}

# ============================================================
# 读 EXT_TPOFF_ACTIVE：tpspoof 自己维护的运行态，避免把“配置开着、
# 但节点没接管成功”当成已经伪装，从而错误地改 framework。
active_on() {
    [ -f "$MODSTATE" ] || return 1
    while IFS='=' read -r _act_k _act_v; do
        [ "$_act_k" = "EXT_TPOFF_ACTIVE" ] && [ "$_act_v" = "1" ] && return 0
    done < "$MODSTATE"
    return 1
}

#  framework 同步（v3.9.0）
# ============================================================
fw_can_dumpsys() {
    command -v dumpsys >/dev/null 2>&1
}

fw_batt_status_int() {
    _fbs=$(cat "$BATT_SYS/status" 2>/dev/null | tr -d ' \r\n')
    case "$_fbs" in
        Charging)     echo 2 ;;
        Full)         echo 5 ;;
        "Not charging") echo 4 ;;
        Discharging)  echo 3 ;;
        *)            echo 1 ;;
    esac
}

fw_reset() {
    # v3.9.0：状态干净时不要每次关闭/启动都白跑一次 dumpsys。
    # FW_STATE/FW_FAIL/FW_RFAIL/FW_HOLD 都不存在，说明没有模拟值或待处理失败，
    # 直接返回；有任何一个存在就必须真复位/重试。
    if [ ! -s "$FW_STATE" ] && [ ! -f "$FW_FAIL" ] && [ ! -f "$FW_RFAIL" ] && [ ! -f "$FW_HOLD" ] && ! active_on; then
        return 0
    fi
    rm -f "$FW_HOLD" 2>/dev/null
    if ! fw_can_dumpsys; then
        # 没有 dumpsys 就没有 framework 模拟可退，清掉状态即可。
        rm -f "$FW_STATE" "$FW_BOOT" "$FW_FAIL" "$FW_RFAIL" 2>/dev/null
        return 0
    fi
    # reset 失败时不能先把 FW_STATE 删掉：删了以后 fw_maybe 会以为已经干净，
    # 系统里的模拟值就永远留着。保留状态并冷却 60 秒，之后自动再试。
    if [ -f "$FW_RFAIL" ]; then
        _fr_ft=$(cat "$FW_RFAIL" 2>/dev/null | tr -cd '0-9')
        case "$_fr_ft" in ''|*[!0-9]*) _fr_ft=0 ;; esac
        [ $(( $(date +%s) - _fr_ft )) -lt 60 ] && return 1
    fi
    if command -v timeout >/dev/null 2>&1; then
        timeout 8 dumpsys battery reset >/dev/null 2>&1
        _fr_rc=$?
    else
        dumpsys battery reset >/dev/null 2>&1
        _fr_rc=$?
    fi
    if [ "$_fr_rc" -eq 0 ]; then
        rm -f "$FW_STATE" "$FW_BOOT" "$FW_FAIL" "$FW_RFAIL" 2>/dev/null
        log "framework 已重置（dumpsys battery reset）"
        return 0
    fi
    date +%s > "$FW_RFAIL" 2>/dev/null
    log "framework 复位失败（dumpsys 被拒绝或超时），60 秒后再试"
    return 1
}

# 把当前真实充电状态 + 目标温度写进 Android framework。
# 只在开/关/改温度/插拔/60 秒 keepalive 时调用，不在 0.5 秒循环里。
fw_apply() {
    _fwa_t=${1:-0}
    case "$_fwa_t" in ''|*[!0-9]*) return 1 ;; esac
    [ "$_fwa_t" -ge 250 ] || _fwa_t=250
    [ "$_fwa_t" -le 650 ] || _fwa_t=650
    fw_can_dumpsys || return 1
    # 上一次 dumpsys 失败：60 秒内不再重试，避免每 5 秒卡 12 秒。
    if [ -f "$FW_FAIL" ]; then
        _fwa_ft=$(cat "$FW_FAIL" 2>/dev/null | tr -cd '0-9')
        case "$_fwa_ft" in ''|*[!0-9]*) _fwa_ft=0 ;; esac
        [ $(( $(date +%s) - _fwa_ft )) -lt 60 ] && return 1
        rm -f "$FW_FAIL" 2>/dev/null
    fi
    _fwa_st=$(fw_batt_status_int)
    _fwa_lv=$(cat "$BATT_SYS/capacity" 2>/dev/null | tr -cd '0-9')
    [ -n "$_fwa_lv" ] || _fwa_lv=50
    # 0 在开机早期通常表示节点还没就绪，不是真的空电；写 0 会让系统弹低电量。
    [ "$_fwa_lv" -ge 1 ] && [ "$_fwa_lv" -le 100 ] || _fwa_lv=50
    _fwa_ac=0; _fwa_usb=0
    [ "$(cat "$SYS/class/power_supply/ac/online" 2>/dev/null | tr -cd '0-9')" = "1" ] && _fwa_ac=1
    [ "$(cat "$SYS/class/power_supply/usb/online" 2>/dev/null | tr -cd '0-9')" = "1" ] && _fwa_usb=1
    if [ "$_fwa_usb" = "1" ] || [ "$_fwa_ac" = "1" ]; then _fwa_ac=1; _fwa_usb=0; else _fwa_ac=0; _fwa_usb=0; fi
    _fwa_tmo=""
    command -v timeout >/dev/null 2>&1 && _fwa_tmo="timeout 12"
    # 只有第一次（或刚结束 15 秒插枪握手）才 reset。
    # 旧写法每次 60 秒 keepalive 都 reset 再 set，系统会周期性收到“电池复位”广播，
    # 主界面电量和充电图标会闪，还多一次 dumpsys 往返。
    _fwa_cmd="dumpsys battery set temp $_fwa_t && dumpsys battery set status $_fwa_st && dumpsys battery set level $_fwa_lv && dumpsys battery set ac $_fwa_ac && dumpsys battery set usb $_fwa_usb && dumpsys battery set present 1"
    # 重启后 framework 自己已经恢复真实值，旧 state 不能当作“已经 set 过”，
    # 否则会跳过 reset 直接 set，部分 ROM 会拒绝并一直失败。
    _fwa_boot=$(cat /proc/sys/kernel/random/boot_id 2>/dev/null)
    _fwa_need_reset=0
    [ -s "$FW_STATE" ] || _fwa_need_reset=1
    [ "$_fwa_boot" = "$(cat "$FW_BOOT" 2>/dev/null)" ] || _fwa_need_reset=1
    [ "$_fwa_need_reset" = "0" ] || _fwa_cmd="dumpsys battery reset && $_fwa_cmd"
    # 整条命令只给一个 12 秒上限，避免个别 dumpsys 卡住时把守护拖死。
    if ! $_fwa_tmo sh -c "$_fwa_cmd" >/dev/null 2>&1; then
        date +%s > "$FW_FAIL" 2>/dev/null
        log "framework 温度同步失败（dumpsys 被拒绝或超时），温度节点伪装仍继续"
        return 1
    fi
    rm -f "$FW_FAIL" "$FW_RFAIL" 2>/dev/null
    printf '%s %s %s %s %s %s\n' "$_fwa_t" "$_fwa_st" "$_fwa_lv" "$_fwa_ac" "$_fwa_usb" "$(date +%s)" > "$FW_STATE" 2>/dev/null
    printf '%s\n' "$_fwa_boot" > "$FW_BOOT" 2>/dev/null
    log "framework 温度已同步：${_fwa_t}（0.1℃） status=${_fwa_st} level=${_fwa_lv} ac=${_fwa_ac} usb=${_fwa_usb}"
    return 0
}

# 低频检查：目标温度/充电状态/插拔变化时才碰 dumpsys。
fw_maybe() {
    if ! active_on || [ "$(cfg_get BATT_ON 0)" != "1" ]; then
        # 温度开关关了但守护还因为别的分项活着时，framework 里的模拟值也必须退出。
        # 旧版这里直接 return，会出现“面板关了、系统还是假温度”。
        [ -s "$FW_STATE" ] && fw_reset >/dev/null 2>&1
        return 0
    fi
    _fwm_t=$(cfg_get BATT_T 38)
    case "$_fwm_t" in ''|*[!0-9]*) _fwm_t=38 ;; esac
    [ "$_fwm_t" -ge 25 ] || _fwm_t=25
    [ "$_fwm_t" -le 65 ] || _fwm_t=65
    _fwm_t=$(( _fwm_t * 10 ))
    _fwm_now=$(date +%s)

    # 快充握手保护：刚插枪先 reset，15 秒内不要伪装 framework，
    # 否则部分机型会以为电池很凉/很热，握手拿不到高功率。
    if [ -f "$FW_HOLD" ]; then
        _fwm_until=$(cat "$FW_HOLD" 2>/dev/null | tr -cd '0-9')
        case "$_fwm_until" in ''|*[!0-9]*) _fwm_until=0 ;; esac
        if [ "$_fwm_now" -lt "$_fwm_until" ]; then return 0; fi
        rm -f "$FW_HOLD" 2>/dev/null
    fi

    _fwm_ac=0; _fwm_usb=0
    [ "$(cat "$SYS/class/power_supply/ac/online" 2>/dev/null | tr -cd '0-9')" = "1" ] && _fwm_ac=1
    [ "$(cat "$SYS/class/power_supply/usb/online" 2>/dev/null | tr -cd '0-9')" = "1" ] && _fwm_usb=1
    if [ "$_fwm_usb" = "1" ] || [ "$_fwm_ac" = "1" ]; then _fwm_online=1; else _fwm_online=0; fi

    _fwm_line=$(cat "$FW_STATE" 2>/dev/null)
    if [ -n "$_fwm_line" ]; then
        set -- $_fwm_line
        _fwm_old_t=${1:-0}; _fwm_old_st=${2:-0}; _fwm_old_lv=${3:-0}; _fwm_old_ac=${4:-0}; _fwm_old_usb=${5:-0}; _fwm_old_ts=${6:-0}
        _fwm_old_online=0
        [ "$_fwm_old_ac" = "1" ] || [ "$_fwm_old_usb" = "1" ] && _fwm_old_online=1
        if [ "$_fwm_old_online" != "$_fwm_online" ]; then
            if [ "$_fwm_online" = "1" ]; then
                # 插枪：退出模拟，等 15 秒快充握手
                fw_reset
                printf '%s\n' "$(( _fwm_now + 15 ))" > "$FW_HOLD" 2>/dev/null
                log "检测到插入充电器：framework 先 reset，15 秒后恢复温度伪装"
                return 0
            fi
            # 拔枪：立即恢复伪装（放电时也保持系统看到的温度一致）
            fw_apply "$_fwm_t"
            return 0
        fi
    else
        fw_apply "$_fwm_t"
        return 0
    fi

    _fwm_st=$(fw_batt_status_int)
    _fwm_lv=$(cat "$BATT_SYS/capacity" 2>/dev/null | tr -cd '0-9')
    # capacity 读不到/为 0（开机早期）时不要和旧值比较：否则每 5 秒都判定
    # “电量变了”，反复 dumpsys battery set level 50，CPU 和系统广播都白涨。
    case "$_fwm_lv" in ''|*[!0-9]*) _fwm_lv=$_fwm_old_lv ;; esac
    [ "$_fwm_lv" -ge 1 ] || _fwm_lv=$_fwm_old_lv
    _fwm_age=$(( _fwm_now - _fwm_old_ts ))
    if [ "$_fwm_t" != "$_fwm_old_t" ] || [ "$_fwm_st" != "$_fwm_old_st" ] || [ "$_fwm_lv" != "$_fwm_old_lv" ] || [ "$_fwm_age" -ge 60 ]; then
        fw_apply "$_fwm_t"
    fi
    return 0
}

# ---------------- battery/uevent 伪装 ----------------
uevent_save_real() {
    [ -e "$UEVENT" ] || return 1
    # 已经挂着伪装时，target 读到的是假值，必须保留上一次的真实备份。
    if is_mounted "$UEVENT"; then
        [ -s "$FW_REAL_UEVENT" ] && return 0
        return 1
    fi
    # 没挂载时每次都重新抓一份：关机/关闭一段时间后 status、level 会变，
    # 旧实现只在第一次抓，uevent 里的电量/充电状态会一直停在旧值。
    cat "$UEVENT" > "$FW_REAL_UEVENT.tmp" 2>/dev/null && mv -f "$FW_REAL_UEVENT.tmp" "$FW_REAL_UEVENT" 2>/dev/null
    [ -s "$FW_REAL_UEVENT" ]
}

uevent_write_fake() {   # $1=0.1℃
    _uwf_t=$1
    [ -s "$FW_REAL_UEVENT" ] || return 1
    ensure_fs
    _uwf_src=$(src_for "$UEVENT")
    chmod 644 "$_uwf_src" 2>/dev/null
    awk -v t="$_uwf_t" '
        BEGIN { done=0 }
        /^POWER_SUPPLY_TEMP=/ { print "POWER_SUPPLY_TEMP=" t; done=1; next }
        { print }
        END { if (!done) print "POWER_SUPPLY_TEMP=" t }
    ' "$FW_REAL_UEVENT" > "$_uwf_src" 2>/dev/null || return 1
    chmod 444 "$_uwf_src" 2>/dev/null
    chcon u:object_r:sysfs:s0 "$_uwf_src" 2>/dev/null
    return 0
}

uevent_mount() {   # $1=0.1℃
    [ -e "$UEVENT" ] || return 0
    uevent_save_real || { log "uevent 原值备份失败，跳过 uevent 伪装"; return 1; }
    uevent_write_fake "$1" || return 1
    _um_src=$(src_for "$UEVENT")
    if is_mounted "$UEVENT"; then
        _um_cur=$(mounted_src "$UEVENT")
        # 没有我们的挂载记录时不要想当然认为它是我们的源；可能被别的模块/系统
        # 挂了 uevent，继续写会破坏别人的伪装。
        [ -n "$_um_cur" ] || return 1
        case "$_um_cur" in "$TPFS"/*) return 0 ;; esac
        return 1
    fi
    mount_one "$_um_src" "$UEVENT" && mark_mounted "$UEVENT" "$_um_src"
}

uevent_write_real() {
    [ -s "$FW_REAL_UEVENT" ] || return 0
    _uwr_dc=$(awk -F'|' '$1=="batt"{print $2; exit}' "$REALC" 2>/dev/null)
    case "$_uwr_dc" in ''|*[!0-9]*) _uwr_dc=0 ;; esac
    # REALC 还没有（开机早期/daemon 未跑）时，若 temp 没被挂载，target 就是真实
    # 电池温度，可以临时拿来还原 uevent；若 temp 正被伪装，读到的还是假值，
    # 这时必须如实返回失败，不能把假温度写回 uevent 还谎报已还原。
    if [ "$_uwr_dc" -le 0 ] && ! is_mounted "$BAT/temp"; then
        _uwr_t=$(cat "$BAT/temp" 2>/dev/null | tr -d ' \r\n')
        case "$_uwr_t" in
            ''|*[!0-9]*) ;;
            *) [ "$_uwr_t" -gt 0 ] && _uwr_dc=$_uwr_t ;;
        esac
    fi
    [ "$_uwr_dc" -gt 0 ] || return 1
    uevent_write_fake "$_uwr_dc"
}

# ============================================================
#  跨命名空间回读验证（v2.4 新增）
# ------------------------------------------------------------
#  问题：bind mount 只在「执行挂载的那个 mount namespace」里可见。
#        旧代码挂完之后只在自己进程里 cat 一次，读到的是自己的挂载，
#        所以永远「成功」—— 但系统、游戏、温控 HAL 走 init 命名空间，
#        读到的还是真实温度。这就是「只有自己读到伪装值」的真相。
#
#  做法：挂载完成后，另外开一个进程，用 nsenter 进入 PID 1 的
#        mount namespace 去 cat 同一个路径：
#          · 读到 == 目标值   → 全局生效，标记 ns_ok=1
#          · 读到 != 目标值   → 只对自己生效，标记 ns_ok=0
#          · nsenter 不可用   → unknown，不判定（不误导用户）
#
#  注意：这个验证本身要 fork（nsenter 是外部命令），所以只在
#        do_start / do_set 时做一次，绝不放进 0.5 秒循环里。
# ============================================================
# 返回：0 = 全局生效；1 = 只在本地；2 = 无法判定
verify_global() {
    _vp=$1      # 节点路径
    _vwant=$2   # 期望的原始值（与 cat 出来的字符串逐字比较）
    [ -n "$_vp" ] || return 2
    [ -n "$_vwant" ] || return 2

    # 本命名空间先确认一下（如果本进程都读不到目标值，那肯定没成功）
    _vlocal=$(cat "$_vp" 2>/dev/null)
    [ "$_vlocal" = "$_vwant" ] || return 1

    # 取一个样本用：能进 init ns 就一定能反映系统视角
    _vns=""
    if command -v nsenter >/dev/null 2>&1; then
        _vns=$(nsenter -t 1 -m cat "$_vp" 2>/dev/null)
        [ -z "$_vns" ] && _vns=$(nsenter -t 1 -m -U -i -p -f cat "$_vp" 2>/dev/null)
    fi
    if [ -z "$_vns" ] && command -v su >/dev/null 2>&1; then
        _vns=$(su -c "nsenter -t 1 -m cat '$_vp'" 2>/dev/null)
    fi

    # 完全拿不到 init ns 的读数 ⇒ 无法判定（不要谎报成功，也不要谎报失败）
    [ -n "$_vns" ] || return 2

    [ "$_vns" = "$_vwant" ] && return 0
    return 1
}

# 一次性验证「全部已接管节点」是否对所有命名空间可见。
# 输出：gk=全局可见节点数  lk=只在本地可见节点数  uk=无法判定数
# 结果写进 $NSTEST，供 out_status 报给界面。
verify_all_global() {
    _gk=0; _lk=0; _uk=0
    _sample=""
    [ -f "$MOUNTED" ] || { printf '0 0 0\n' > "$NSTEST" 2>/dev/null; return 0; }
    while IFS='|' read -r _p _s; do
        [ -n "$_p" ] || continue
        is_mounted "$_p" || continue
        _cur=$(cat "$_p" 2>/dev/null)
        [ -n "$_cur" ] || continue
        [ -z "$_sample" ] && _sample="$_p|$_cur"
        verify_global "$_p" "$_cur"
        case $? in
            0) _gk=$(( _gk + 1 )) ;;
            1) _lk=$(( _lk + 1 )) ;;
            *) _uk=$(( _uk + 1 )) ;;
        esac
    done < "$MOUNTED"
    printf '%s %s %s\n' "$_gk" "$_lk" "$_uk" > "$NSTEST" 2>/dev/null
    return 0
}

# ---------------- 单节点伪装 ----------------
# 返回：0=成功  1=只读/失败  2=挂上但回读不一致
put_node() {   # $1=路径 $2=目标℃
    _p=$1; _t=$2
    _cur=$(cat "$_p" 2>/dev/null)
    [ -n "$_cur" ] || return 1
    _base=$_cur
    if orig_has "$_p"; then
        _o=$(orig_val "$_p")
        [ -n "$_o" ] && _base=$_o
    fi
    _want=$(calc_val "$_base" "$_t") || return 1

    # =========================================================
    # v2.3 修复「必须再调一次目标温度才生效」
    # ---------------------------------------------------------
    # 旧逻辑：只有值不匹配才重挂。但第一次挂载如果用错了基准值（例如
    # 用已经被别的进程改过的当前值当基准），挂上去的是「错的值」，
    # 用户再拖一次目标温度才碰巧对上，于是看起来像「要调一下才生效」。
    # 现在：只要当前读数已经等于目标值，直接返回成功，不做任何挂载动作，
    #       既快又不会因为反复 umount/mount 造成读取方看到 0 或空值。
    # =========================================================
    if [ "$_cur" = "$_want" ]; then
        # 值已经对了，但确认一下是不是我们挂的（保证关闭时能还原）
        if is_mounted "$_p"; then
            orig_has "$_p" || save_orig "$_p" "$_base" bind
            return 0
        fi
        if [ -w "$_p" ]; then
            orig_has "$_p" || save_orig "$_p" "$_base" write
            return 0
        fi
        # 既不是我们挂的，也不可写 → 仍然是「真实节点但读数刚好相同」，
        # 继续走下面的挂载流程，确保它稳定在目标值上。
    fi

    # 已经走「直接写节点」这条路：不要再重新挂载/重记原值，否则原值会被
    # 第二次读到的伪装值覆盖，关闭时还原不回去。
    if [ "$(orig_method "$_p")" = "write" ]; then
        printf '%s\n' "$_want" > "$_p" 2>/dev/null
        _back=$(cat "$_p" 2>/dev/null)
        [ "$_back" = "$_want" ] && return 0
        return 2
    fi
    if is_mounted "$_p"; then
        _src=$(mounted_src "$_p")
        [ -n "$_src" ] || _src=$(src_for "$_p")
        write_src "$_src" "$_want" || return 2
        _back=$(cat "$_p" 2>/dev/null)
        [ "$_back" = "$_want" ] && return 0
        umount_node "$_p"
        return 2
    fi
    save_orig "$_p" "$_cur" bind
    ensure_fs
    _src=$(src_for "$_p")
    write_src "$_src" "$_want" || return 2
    if mount_one "$_src" "$_p"; then
        mark_mounted "$_p" "$_src"
        _back=$(cat "$_p" 2>/dev/null)
        if [ "$_back" = "$_want" ]; then
            return 0
        fi
        umount_node "$_p"
        return 2
    fi
    # bind 不行 → 回退直接写节点（少数内核允许）
    if [ -w "$_p" ]; then
        orig_del "$_p"
        save_orig "$_p" "$_cur" write
        printf '%s\n' "$_want" > "$_p" 2>/dev/null
        _back=$(cat "$_p" 2>/dev/null)
        [ "$_back" = "$_want" ] && return 0
    fi
    return 1
}

restore_node() {   # $1=路径
    _p=$1
    _m=""
    orig_has "$_p" && _m=$(orig_method "$_p")
    if is_mounted "$_p"; then
        umount_node "$_p"
    fi
    if [ "$_m" = "write" ]; then
        _o=$(orig_val "$_p")
        # v2.6 安全修正：原来用 [ -w ] 判断，但这些节点权限位是 -r--r--r--，
        #   -w 返回假 → 还原被静默跳过 → 用户看到「关了伪装但温度没回来」。
        #   现在直接尝试写入，写不进去也只会失败一次，没有副作用。
        [ -n "$_o" ] && printf '%s\n' "$_o" > "$_p" 2>/dev/null
    fi
    orig_del "$_p"
}

# ---------------- 应用一轮 ----------------
apply_all() {
    _stfile="$ST.tmp"
    _ndfile="$NODEF.tmp"
    _rcal="$REALC.tmp"
    : > "$_stfile" 2>/dev/null
    : > "$_ndfile" 2>/dev/null
    : > "$_rcal" 2>/dev/null
    _batt_ok=0

    for _z in $ZONES; do
        _u=$(echo "$_z" | tr 'a-z' 'A-Z')
        _on=$(cfg_get "${_u}_ON" 0)
        _tt=$(cfg_get "${_u}_T" 40)
        [ "$_tt" -ge 25 ] || _tt=25
        [ "$_tt" -le 65 ] || _tt=65
        _total=0; _ok=0; _method=""
        _fn0=$(first_node "$_z")
        _dc0=""
        if [ -n "$_fn0" ]; then
            _dc0=$(to_dc "$(cat "$_fn0" 2>/dev/null)")
        fi

        if [ "$_on" = "1" ]; then
            _has_mount=0
            while IFS= read -r _p; do
                [ -n "$_p" ] || continue
                [ -e "$_p" ] || continue
                _total=$(( _total + 1 ))
                put_node "$_p" "$_tt"
                _rc=$?
                if [ "$_rc" = "0" ]; then
                    _ok=$(( _ok + 1 ))
                    echo "$_p" >> "$_ndfile" 2>/dev/null
                    if is_mounted "$_p"; then
                        _has_mount=1
                        case "$_method" in ""|write) _method=bind ;; esac
                    else
                        case "$_method" in "") _method=write ;; esac
                    fi
                fi
            done <<EOF
$(nodes_for "$_z")
EOF
            _old=$(awk -F'|' -v z="$_z" '$1==z {print $2; exit}' "$REALC" 2>/dev/null)
            if [ -n "$_old" ] && { [ "$_has_mount" = "1" ] || [ "$_method" = "write" ]; }; then
                _before=$_old
            else
                _before=$_dc0
            fi
        else
            while IFS= read -r _p; do
                [ -n "$_p" ] || continue
                [ -e "$_p" ] && _total=$(( _total + 1 ))
                restore_node "$_p"
            done <<EOF
$(nodes_for "$_z")
EOF
            _before=$_dc0
            _s=none
        fi

        if [ "$_on" != "1" ]; then _s=none
        elif [ "$_total" = "0" ]; then _s=none
        elif [ "$_ok" = "$_total" ]; then _s=ok
        elif [ "$_ok" -gt 0 ]; then _s=part
        else _s=ro
        fi
        [ "$_z" = "batt" ] && [ "$_ok" -gt 0 ] && _batt_ok=1

        _cur=""
        _fn=$(first_node "$_z")
        [ -n "$_fn" ] && _cur=$(to_dc "$(cat "$_fn" 2>/dev/null)")
        echo "$_z|${_before:-0}" >> "$_rcal" 2>/dev/null
        echo "$_u=$_on|$_tt|$_s|$_ok|$_total|${_method:-none}|${_cur:-0}|${_before:-0}" >> "$_stfile" 2>/dev/null
    done

    mv -f "$_rcal" "$REALC" 2>/dev/null
    mv -f "$_stfile" "$ST" 2>/dev/null
    mv -f "$_ndfile" "$NODEF" 2>/dev/null
    # v3.9.0：battery/temp 与 battery/uevent 一起伪装。
    # 只盖 temp 时，部分 App/框架读 uevent 还是真实值。
    if [ "$_batt_ok" = "1" ]; then
        _ue_t=$(cfg_get BATT_T 38)
        case "$_ue_t" in ''|*[!0-9]*) _ue_t=38 ;; esac
        [ "$_ue_t" -ge 25 ] || _ue_t=25
        [ "$_ue_t" -le 65 ] || _ue_t=65
        uevent_mount "$(( _ue_t * 10 ))" >/dev/null 2>&1
    else
        if is_mounted "$UEVENT"; then
            _ue_src=$(mounted_src "$UEVENT")
            # 只卸自己挂的，别把别的模块/系统的 uevent 挂载一起卸掉。
            case "$_ue_src" in
                "$TPFS"/*) umount_node "$UEVENT" >/dev/null 2>&1 ;;
            esac
        else
            # 已经不在挂载表里，记录也要清掉；否则 status 会把一条旧记录
            # 当成“还有残留”，首页一直提示温度可能还是假值。
            unmark_mounted "$UEVENT" 2>/dev/null
        fi
    fi
    set_active "$_batt_ok"
}

set_active() {
    _v=$1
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
    _left=0
    _unsure=0
    if [ -f "$MOUNTED" ]; then
        while IFS='|' read -r _p _s; do
            [ -n "$_p" ] || continue
            umount_node "$_p"
            _rc=$?
            [ "$_rc" -ne 0 ] && _unsure=1
        done < "$MOUNTED"
        while IFS='|' read -r _p _s; do
            [ -n "$_p" ] || continue
            is_mounted "$_p" && _left=1
        done < "$MOUNTED"
    fi
    # init ns 里还有挂载时，不能删记录/源目录，否则当前 ns 永远找不到它，
    # 用户只能重启。这里把“看不见但记录还在”的情况一律当作未完成。
    _all_mounts=$(mount_count_all 2>/dev/null || echo 1)
    case "$_all_mounts" in ''|*[!0-9]*) _all_mounts=1 ;; esac
    [ "$_all_mounts" -gt 0 ] && _left=1
    if [ "$_left" = "0" ] && [ "$_unsure" = "0" ]; then
        rm -f "$MOUNTED" "$NODEF" "$ST" "$REALC" 2>/dev/null
    fi
    if [ -f "$ORIG" ]; then
        while IFS='|' read -r _p _v _m; do
            case "$_p" in "$SYS"/*) ;; *) continue ;; esac
            case "$_p" in *[!A-Za-z0-9_/.-]*) continue ;; esac
            if [ "$_m" = "write" ]; then
                # v2.6 安全修正：去掉 [ -w ] 判断，直接尝试还原
                printf '%s\n' "$_v" > "$_p" 2>/dev/null
            elif [ "$_m" = "bind" ]; then
                umount_node "$_p"
                _rc=$?
                [ "$_rc" -ne 0 ] && _unsure=1
            fi
        done < "$ORIG"
    fi
    _all_mounts=$(mount_count_all 2>/dev/null || echo 1)
    case "$_all_mounts" in ''|*[!0-9]*) _all_mounts=1 ;; esac
    [ "$_all_mounts" -gt 0 ] && _left=1
    if [ "$_left" = "0" ] && [ "$_unsure" = "0" ]; then
        rm -f "$ORIG" 2>/dev/null
        if is_mounted "$TPFS"; then
            umount "$TPFS" 2>/dev/null || umount -l "$TPFS" 2>/dev/null
        fi
        rm -rf "$TPFS" 2>/dev/null
    fi
    # ★ v3.8.4：MOUNTED/ORIG 可能丢了，最后按挂载源再扫一遍
    purge_spoof_mounts
    # v3.8.8：当前进程看不到的 init ns 挂载，再从 /proc/1/mountinfo 捞一遍
    purge_init_mounts
    # 真实温度有 8 秒缓存，还原后必须清掉，否则界面还要假 8 秒
    rm -f /data/adb/iqoo_gt.rt 2>/dev/null
    # 以 init ns + 当前 ns 的实际挂载点数为最终判据；purge 可能刚清掉最后几个，
    # 不能再拿前面的 _left/_unsure 把“其实已经干净”误判成残留。
    _all_mounts=$(mount_count_all 2>/dev/null || echo 1)
    case "$_all_mounts" in ''|*[!0-9]*) _all_mounts=1 ;; esac
    if [ "$_all_mounts" = "0" ]; then
        rm -f "$MOUNTED" "$NODEF" "$ST" "$REALC" "$ORIG" 2>/dev/null
        if is_mounted "$TPFS"; then
            umount "$TPFS" 2>/dev/null || umount -l "$TPFS" 2>/dev/null
        fi
        rm -rf "$TPFS" 2>/dev/null
        rm -f "$RUN/passthrough" 2>/dev/null
        set_active 0
        return 0
    fi
    # 还有挂载没卸掉：保持 ACTIVE=1，让守护继续按真实温度保护；
    # 同时把记录留下，下次关闭/守护巡检还能继续清理。
    set_active 1
    log "温度还原未完成：仍有 ${_all_mounts} 处挂载残留（记录保留，等待守护重试）"
    return 1
}

# ============================================================
#  强制还原（v2.6 新增）
# ------------------------------------------------------------
#  正常还原走 restore_all（靠 ORIG）。但如果 ORIG 丢了/被清空，
#  或者上一次还原中途失败，节点就会卡在伪装值上。
#
#  这个函数用「保险副本 ORIG_BAK」再还原一遍：
#    · 只处理 method=write 的条目（bind 的靠 restore_all 的 umount）
#    · 逐条写入，写完回读确认
#    · 输出成功/失败条数，方便排查
#
#  用途：
#    ① alloff 时在 restore_all 之后再跑一次（双保险）
#    ② 用户可以手动执行 `tpspoof.sh restoresafe` 抢救
# ============================================================
restore_all_force() {
    _rf_ok=0; _rf_fail=0
    [ -f "$ORIG_BAK" ] || { echo "没有原值备份，无法强制还原"; return 1; }
    while IFS='|' read -r _rf_p _rf_v _rf_m; do
        [ -n "$_rf_p" ] || continue
        [ -e "$_rf_p" ] || continue
        case "$_rf_p" in *[!A-Za-z0-9_/.-]*) continue ;; esac

        # v2.6：这里只做「把原值写回节点」。
        #   umount 替身的职责留给 restore_all（它按 $MOUNTED 精确卸载），
        #   在这里重复 umount 会因为 mount 仍被引用而阻塞，实测会卡住 30 秒以上。
        #
        #   对 bind 方式的节点：如果还挂着，写入会落到替身文件上（无害）；
        #   restore_all 卸载后，真实节点上就是我们刚写回的原值。
        printf '%s\n' "$_rf_v" > "$_rf_p" 2>/dev/null
        _rf_back=$(cat "$_rf_p" 2>/dev/null)
        if [ "$_rf_back" = "$_rf_v" ]; then
            _rf_ok=$(( _rf_ok + 1 ))
        else
            _rf_fail=$(( _rf_fail + 1 ))
        fi
    done < "$ORIG_BAK"
    echo "强制还原：写回成功 $_rf_ok 个，失败 $_rf_fail 个"
    return 0
}

# 清理所有由本模块制造的 bind mount。
# 不依赖 MOUNTED / ORIG 还在：只看 /proc/mounts 的挂载源是否在我们的 TPFS 下。
# 这样即使上次被 kill -9、状态文件被删、或旧版没记全，也能把残留卸掉。
purge_spoof_mounts() {
    _psc=0
    if [ -r /proc/mounts ]; then
        while read -r _pss _pst _psr; do
            case "$_pss" in "$TPFS"/*) ;; *) continue ;; esac
            [ -n "$_pst" ] || continue
            umount_node "$_pst"
            _psc=$(( _psc + 1 ))
        done < /proc/mounts
    fi
    [ "$_psc" -gt 0 ] && log "清理残留温度挂载 $_psc 处"
    return 0
}

# 针对 init ns 中、当前进程看不到的挂载点做最后一轮清理。
# 先 direct umount（如果调用者恰好就在 init ns），再走普通 su / nsenter。
still_anywhere() {
    all_mount_points 2>/dev/null | grep -qxF "$1"
}

purge_init_mounts() {
    all_mount_points 2>/dev/null | while read -r _pim_p; do
        [ -n "$_pim_p" ] || continue
        case "$_pim_p" in /sys/*|/proc/*|/dev/*) ;; *) continue ;; esac
        umount "$_pim_p" 2>/dev/null || umount -l "$_pim_p" 2>/dev/null
        # 还在 init mountinfo 里，说明 direct umount 没生效；试 su/nsenter。
        if still_anywhere "$_pim_p"; then
            if command -v su >/dev/null 2>&1; then
                tp_to 2 su -c "umount '$_pim_p' 2>/dev/null || umount -l '$_pim_p' 2>/dev/null" >/dev/null 2>&1
            fi
        fi
        if still_anywhere "$_pim_p"; then
            if command -v nsenter >/dev/null 2>&1; then
                tp_to 2 nsenter -t 1 -m sh -c "umount '$_pim_p' 2>/dev/null || umount -l '$_pim_p' 2>/dev/null" >/dev/null 2>&1
            fi
        fi
        if still_anywhere "$_pim_p"; then
            if command -v su >/dev/null 2>&1 && command -v nsenter >/dev/null 2>&1; then
                tp_to 2 su -c "nsenter -t 1 -m sh -c \"umount '$_pim_p' 2>/dev/null || umount -l '$_pim_p' 2>/dev/null\"" >/dev/null 2>&1
            fi
        fi
        # 有的 Root 方案把挂载留在某个子进程的 mount ns 里（不是 PID 1）。
        # 扫 /proc/*/mountinfo 找 owner，再进它的 ns 卸载；这是旧版完全没做的。
        if still_anywhere "$_pim_p"; then
            for _pim_mi in /proc/[0-9]*/mountinfo; do
                [ -r "$_pim_mi" ] || continue
                _pim_pid=${_pim_mi#/proc/}; _pim_pid=${_pim_pid%/mountinfo}
                [ "$_pim_pid" = "$$" ] && continue
                awk -v t="$_pim_p" '$5==t {f=1} END{exit !f}' "$_pim_mi" 2>/dev/null || continue
                if command -v nsenter >/dev/null 2>&1; then
                    tp_to 2 nsenter -t "$_pim_pid" -m sh -c "umount '$_pim_p' 2>/dev/null || umount -l '$_pim_p' 2>/dev/null" >/dev/null 2>&1
                fi
                if command -v su >/dev/null 2>&1 && command -v nsenter >/dev/null 2>&1; then
                    tp_to 2 su -c "nsenter -t $_pim_pid -m sh -c \"umount '$_pim_p' 2>/dev/null || umount -l '$_pim_p' 2>/dev/null\"" >/dev/null 2>&1
                fi
                still_anywhere "$_pim_p" || break
            done
        fi
    done
}

# 读取 init 命名空间（PID 1）里属于本模块的挂载点。
# 不依赖 nsenter：/proc/1/mountinfo 在任何命名空间都能读到，字段 5 是挂载点。
init_mount_points() {
    for _imp_f in /proc/1/mountinfo /proc/1/mounts; do
        [ -r "$_imp_f" ] || continue
        if [ "$_imp_f" = "/proc/1/mountinfo" ]; then
            awk -v p="$TPFS/" 'index($0,p){print $5}' "$_imp_f" 2>/dev/null
        else
            awk -v p="$TPFS/" 'index($0,p){print $2}' "$_imp_f" 2>/dev/null
        fi
    done | sort -u
}

# 扫描所有进程的 mountinfo。v3.8.7 只看 self + PID 1，漏掉了
# “挂载留在某个子进程 mount namespace”的情况；那种情况下系统服务读得到、
# 模块自己却以为已经干净了。
all_mount_points() {
    for _amp_f in /proc/[0-9]*/mountinfo; do
        [ -r "$_amp_f" ] || continue
        awk -v p="$TPFS/" 'index($0,p){print $5}' "$_amp_f" 2>/dev/null
    done | sort -u
}

mount_count_all() {
    {
        if [ -r /proc/self/mountinfo ]; then
            awk -v p="$TPFS/" 'index($0,p){print $5}' /proc/self/mountinfo 2>/dev/null
        fi
        all_mount_points
    } | sort -u | wc -l | tr -d ' '
}

# 部分设备（尤其老 KernelSU/APatch + 某些厂商 SELinux）死活卸不掉
# init ns 里的 bind mount。此时只报“失败”用户仍然看到假温度；
# 最后一招：把伪装源文件的内容改成真实温度。这样即使挂载还在，
# 系统、第三方 App 读到的也是真实温度，只是模块内部仍保留一条挂载记录。
passthrough_real_temp() {
    _pt_c=""; _pt_best=0
    _pt_nodes="$NODEF"
    [ -f "$_pt_nodes" ] || _pt_nodes="$NODES"
    # 优先找没被挂载的 batt 节点，读它当前的真实温度。
    # 取其中最高温：固定温度节点常是 25℃，热区才是电池真实热点。
    for _pt_p in $(awk -F'|' '$1=="batt"{print $2}' "$_pt_nodes" 2>/dev/null); do
        [ -e "$_pt_p" ] || continue
        grep -q "^$_pt_p|" "$MOUNTED" 2>/dev/null && continue
        _pt_v=$(cat "$_pt_p" 2>/dev/null)
        _pt_dc=$(to_dc "$_pt_v")
        case "$_pt_dc" in ''|*[!0-9]*) continue ;; esac
        [ "$_pt_dc" -gt "$_pt_best" ] && _pt_best=$_pt_dc
    done
    if [ "$_pt_best" -gt 0 ]; then
        _pt_dc=$_pt_best
        _pt_c=$(awk -v d="$_pt_dc" 'BEGIN{printf "%.1f", d/10}')
    fi
    if [ -z "$_pt_c" ]; then
        _pt_dc=$(awk -F'|' '$1=="batt"{print $2; exit}' "$REALC" 2>/dev/null)
        case "$_pt_dc" in ''|*[!0-9]*) _pt_dc=0 ;; esac
        [ "$_pt_dc" -gt 0 ] && _pt_c=$(awk -v d="$_pt_dc" 'BEGIN{printf "%.1f", d/10}')
    fi
    [ -n "$_pt_c" ] || return 1
    _pt_dc=$(awk -v d="$_pt_c" 'BEGIN{printf "%d", d*10}')

    _pt_ok=0
    [ -f "$MOUNTED" ] || return 1
    while IFS='|' read -r _pt_t _pt_s; do
        [ -n "$_pt_t" ] || continue
        [ -n "$_pt_s" ] || continue
        awk -F'|' -v p="$_pt_t" '$1=="batt" && $2==p {f=1} END{exit !f}' "$_pt_nodes" 2>/dev/null || continue
        [ -e "$_pt_s" ] || continue
        _pt_cur=$(cat "$_pt_s" 2>/dev/null)
        [ -n "$_pt_cur" ] || continue
        # 不能直接用 calc_val：它按整数℃ 算，透传温度可能有 0.1℃ 小数。
        # 这里沿用源文件原来的量纲（1℃ / 0.1℃ / 0.01℃ / 0.001℃）。
        _pt_new=$(awk -v cur="$_pt_cur" -v dc="$_pt_dc" 'BEGIN{
            if (cur ~ /\./) {
                n=split(cur,a,"."); d=length(a[2]); if (d>3) d=3;
                if (d==1) printf "%.1f", dc/10;
                else if (d==2) printf "%.2f", dc/10;
                else if (d==3) printf "%.3f", dc/10;
                else printf "%d", dc/10;
            } else {
                v=cur+0;
                if (v>=10000) f=1000;
                else if (v>=1000) f=100;
                else if (v>=100) f=10;
                else f=1;
                printf "%d", (dc*f)/10
            }
        }' 2>/dev/null)
        [ -n "$_pt_new" ] || continue
        [ "$_pt_new" = "$_pt_cur" ] && { _pt_ok=$((_pt_ok+1)); continue; }
        chmod 644 "$_pt_s" 2>/dev/null
        printf '%s\n' "$_pt_new" > "$_pt_s" 2>/dev/null
        chmod 444 "$_pt_s" 2>/dev/null
        [ "$(cat "$_pt_s" 2>/dev/null)" = "$_pt_new" ] && _pt_ok=$((_pt_ok+1))
    done < "$MOUNTED"
    # 只挂 uevent、temp 已经卸掉的情况：把 uevent 源改成真实值也算还原；
    # 旧逻辑只在 _pt_ok>0 时处理 uevent，会永远报“还有残留”。
    _pt_ue=0
    if is_mounted "$UEVENT"; then
        _pt_usrc=$(mounted_src "$UEVENT")
        case "$_pt_usrc" in
            "$TPFS"/*)
                uevent_write_fake "$_pt_dc" >/dev/null 2>&1 || return 1
                _pt_ue=1 ;;
        esac
    fi
    [ "$_pt_ok" -eq 0 ] && [ "$_pt_ue" = "1" ] && _pt_ok=1
    if [ "$_pt_ok" -gt 0 ]; then
        # 同步更新 real 备份，否则伪装面板的 real_temp() 还会读旧的原值。
        if [ -f "$REALC" ]; then
            awk -F'|' -v d="$_pt_dc" 'BEGIN{f=0} $1=="batt"{print "batt|"d; f=1; next} {print} END{if(!f) print "batt|"d}' \
                "$REALC" > "$REALC.tmp" 2>/dev/null && mv -f "$REALC.tmp" "$REALC" 2>/dev/null
        else
            echo "batt|$_pt_dc" > "$REALC" 2>/dev/null
        fi
        rm -f /data/adb/iqoo_gt.rt 2>/dev/null
        : > "$RUN/passthrough" 2>/dev/null
        log "温度还原：挂载卸不掉，已切换为透传模式（$_pt_ok 个节点跟随真实 ${_pt_c}℃）"
        return 0
    fi
    return 1
}

# 请求 daemon 在它自己的（全局）命名空间里执行一次还原。
# WebUI 所在进程常常和 init ns 不在一起，直接 umount 看不到挂载点；
# daemon 是 service.sh 在 late_start 拉起的，天然在全局 ns。
request_global_restore() {
    [ "$TP_IN_DAEMON" = "1" ] && return 0
    daemon_running || return 1
    : > "$RESTORE_REQ" 2>/dev/null || return 1
    _rq_i=0
    while [ -f "$RESTORE_REQ" ] && [ "$_rq_i" -lt 20 ]; do
        sleep 0.25
        _rq_i=$(( _rq_i + 1 ))
    done
    [ ! -f "$RESTORE_REQ" ]
}

# ---------------- 全局命名空间还原 ----------------
# 旧版 stop 只在自己所在的 mount ns 里 umount；如果引擎当初是在 init ns
# 挂的（daemon watch / su --mount-master），杀掉进程后当前 ns 看不到那份
# 挂载，就会出现「界面显示未开启、电池温度还停在 25℃」。
# 这里先让 init ns 里的自己执行一次只还原，再在当前 ns 兜底。
restore_global() {
    # v3.9.0：先让 framework 退出模拟。只 unmount 不 reset 时，
    # BatteryService 仍保留上一次 dumpsys battery set 的假温度，
    # 表现就是「模块面板真了，主页/第三方还是假的」。
    fw_reset >/dev/null 2>&1
    # 先请全局 ns 里的 daemon 动手；它能看到并卸载真正的挂载。
    request_global_restore >/dev/null 2>&1 || true
    _rg=0
    # 没有残留挂载、也没有运行态时，不再试 su/nsenter；避免干净关闭也被命名空间命令卡住。
    _rg_left=$(mount_count_all 2>/dev/null || echo 1)
    if [ "$_rg_left" != "0" ] || active_on; then
        if command -v su >/dev/null 2>&1; then
            tp_to 3 su --mount-master -c "sh '$SELF' _restore_only" >/dev/null 2>&1 && _rg=1
            if [ "$_rg" = "0" ]; then
                tp_to 3 su -M -c "sh '$SELF' _restore_only" >/dev/null 2>&1 && _rg=1
            fi
            # 某些 KernelSU/APatch 的 su 默认就在 init mount ns，但既不认
            # --mount-master 也不认 -M。旧版漏了这条最普通的路径。
            if [ "$_rg" = "0" ]; then
                tp_to 3 su -c "sh '$SELF' _restore_only" >/dev/null 2>&1 && _rg=1
            fi
        fi
        if [ "$_rg" = "0" ] && command -v nsenter >/dev/null 2>&1; then
            # 不同 toybox/busybox 对 nsenter 参数顺序支持不一样，全部试一遍
            tp_to 3 nsenter -t 1 -m sh "$SELF" _restore_only >/dev/null 2>&1 && _rg=1
            if [ "$_rg" = "0" ]; then
                tp_to 3 nsenter -m -t 1 sh "$SELF" _restore_only >/dev/null 2>&1 && _rg=1
            fi
            if [ "$_rg" = "0" ]; then
                tp_to 3 nsenter --mount=/proc/1/ns/mnt sh "$SELF" _restore_only >/dev/null 2>&1 && _rg=1
            fi
            if [ "$_rg" = "0" ]; then
                tp_to 3 nsenter -t 1 -m -U -i -p -f sh "$SELF" _restore_only >/dev/null 2>&1 && _rg=1
            fi
        fi
        # 再不行：让 init 命名空间里的 su 自己执行 nsenter（部分 KernelSU 版本
        # 直接调用 nsenter 会被 SELinux 拦，但 su -c 可以）
        if [ "$_rg" = "0" ] && command -v su >/dev/null 2>&1 && command -v nsenter >/dev/null 2>&1; then
            tp_to 3 su -c "nsenter -t 1 -m sh '$SELF' _restore_only" >/dev/null 2>&1 && _rg=1
        fi
    fi
    restore_all >/dev/null 2>&1
    restore_all_force >/dev/null 2>&1
    purge_spoof_mounts >/dev/null 2>&1
    # 不要只看 su/nsenter 的退出码：它们可能成功返回但什么都没做。
    # 用 init ns 的 mountinfo 实际数一遍，还有残留就明确报失败，保留记录下次再试。
    _rg_left=$(mount_count_all 2>/dev/null || echo 1)
    [ "$_rg_left" = "0" ] && _rg=1
    log "温度还原：init_ns=$_rg，残留挂载=${_rg_left:-未知}"
    if [ "$_rg_left" = "0" ]; then
        rm -f "$RUN/passthrough" 2>/dev/null
        # framework 的 dumpsys reset 失败时 FW_STATE 会被保留，不能在这里
        # 谎报“已还原”；否则用户看到开关关了，主页还是假温度。
        if [ -s "$FW_STATE" ]; then
            log "温度节点已还原，但 framework 模拟未退出，等待下一次重试"
            return 1
        fi
        set_active 0
        return 0
    fi
    # 卸载确实没成功：退一步，把伪装源改成真实温度，至少让主页/第三方读到真值。
    if passthrough_real_temp; then
        # 节点挂载还在，但源码已改成真实温度；framework 若没 reset 成功仍算未完成。
        [ -s "$FW_STATE" ] && return 1
        set_active 0
        return 0
    fi
    return 1
}

# ---------------- 运行控制 ----------------
_pid_cmdline() {
    case "$1" in ''|*[!0-9]*) return 1 ;; esac
    tr '\0' ' ' < "/proc/$1/cmdline" 2>/dev/null
}
_pid_matches() {
    kill -0 "$1" 2>/dev/null || return 1
    case "$(_pid_cmdline "$1")" in *tpspoof.sh*) return 0 ;; *) return 1 ;; esac
}
pid_matches_cmd() {
    kill -0 "$1" 2>/dev/null || return 1
    case "$(_pid_cmdline "$1")" in *"$2"*) return 0 ;; *) return 1 ;; esac
}
pid_alive() {
    _p=$(cat "$PIDF" 2>/dev/null)
    _pid_matches "$_p"
}

# v2.5: daemon.sh 是否在跑（决定了「方案 A」能不能用）
#   daemon 的 pid 文件在模块根目录，tpspoof.sh 在 ext/ 下，所以是 ../ 
daemon_running() {
    _dp=""
    for _cand in "$MODDIR/../iqoo_gt.pid" "/data/adb/iqoo_gt.pid"; do
        [ -f "$_cand" ] || continue
        _dp=$(cat "$_cand" 2>/dev/null)
        [ -n "$_dp" ] && pid_matches_cmd "$_dp" daemon.sh && return 0
    done
    # pid 文件不可靠时兜底：直接找进程名
    ps 2>/dev/null | grep -q '[d]aemon\.sh' && return 0
    return 1
}

any_on() {
    for _z in $ZONES; do
        _u=$(echo "$_z" | tr 'a-z' 'A-Z')
        [ "$(cfg_get "${_u}_ON" 0)" = "1" ] && return 0
    done
    return 1
}

do_start() {
    pid_alive && return 0
    # 总开关可能被单独打开而分项全关（旧配置/脚本调用）：没有要伪装的部位时
    # 不要再起一个每 5 秒空转的守护，白白吃 CPU。
    if ! any_on; then
        log "没有开启的温度部位，跳过启动"
        restore_global >/dev/null 2>&1
        return 0
    fi
    # 直接 start（非 WebUI）时也把总开关对齐，避免下一拍 watch 把它清掉
    sync_master
    if restore_global >/dev/null 2>&1 && [ ! -f "$RUN/passthrough" ]; then
        discover_nodes
        rm -f "$ST" "$NODEF" "$REALC" "$MOUNTED" "$RUN/passthrough" 2>/dev/null
    else
        # 还原没完成（通常是有挂载卡在别的命名空间）时不能删记录：
        # 删了以后本次启动会看不到旧挂载，关闭时也没法按记录清理。
        log "启动前还原未完成，保留旧挂载记录继续启动"
        discover_nodes
    fi

    # =========================================================
    # v2.3 修复「只有自己读到伪装值」
    # ---------------------------------------------------------
    # bind mount 是「命名空间内可见」的。如果 WebUI/su 在一个私有 mount
    # namespace 里执行，挂上去的替身只有那个命名空间能看到 —— 系统、游戏、
    # 温控 HAL 走 init 命名空间，读到的还是真实温度。
    # 所以必须让「挂载」和「守护循环」都跑在 PID 1 的 mount namespace 里。
    # 旧代码的问题：只试了一次 nsenter，失败就静默退回当前命名空间，
    # 界面显示「已生效」但实际只对自己生效。
    # 现在按优先级尝试，并且用「能不能在 init ns 里读到目标值」来验证：
    #   1) nsenter -t 1 -m       （util-linux，最标准）
    #   2) nsenter -t 1 -m -U -i -p -f（部分内核需要全进）
    #   3) su -c ... 提交到 init ns（KernelSU 提供）
    #   4) 全部失败 → 才退回当前命名空间，并在状态里标记 ns=local
    # =========================================================
    _ns_ok=0
    _ns_mode=local

    # ---- 方案 B：su --mount-master（v2.5 新增，优先级最高）----
    #  KernelSU / Magisk 的 su 都支持 --mount-master（旧别名 -M）：
    #  它会让命令在 init 的 mount namespace 里执行，是「官方提供」的全局挂载通道，
    #  比 nsenter 可靠得多（不需要内核有 nsenter，也不受 SELinux 对 nsenter 的限制）。
    #  注意：不同版本参数名不一样（--mount-master / -M），两个都试。
    if command -v su >/dev/null 2>&1; then
        if su --mount-master -c "sh '$SELF' _apply" >/dev/null 2>&1; then
            _ns_ok=1; _ns_mode=su-mount-master
        elif su -M -c "sh '$SELF' _apply" >/dev/null 2>&1; then
            _ns_ok=1; _ns_mode=su-m
        fi
    fi

    if [ "$_ns_ok" = "0" ] && command -v nsenter >/dev/null 2>&1; then
        if nsenter -t 1 -m sh "$SELF" _apply >/dev/null 2>&1; then
            _ns_ok=1; _ns_mode=nsenter
        elif nsenter -t 1 -m -U -i -p -f sh "$SELF" _apply >/dev/null 2>&1; then
            _ns_ok=1; _ns_mode=nsenter-f
        fi
    fi
    if [ "$_ns_ok" = "0" ] && command -v su >/dev/null 2>&1; then
        # 某些 KernelSU 版本，su 默认就在 init 的 mount namespace
        if su -c "nsenter -t 1 -m sh '$SELF' _apply" >/dev/null 2>&1; then
            _ns_ok=1; _ns_mode=su-nsenter
        fi
    fi

    case "$_ns_mode" in
        su-mount-master) su --mount-master -c "setsid sh '$SELF' _loop" >/dev/null 2>&1 & ;;
        su-m)            su -M -c "setsid sh '$SELF' _loop" >/dev/null 2>&1 & ;;
        nsenter)         nsenter -t 1 -m setsid sh "$SELF" _loop >/dev/null 2>&1 & ;;
        nsenter-f)       nsenter -t 1 -m -U -i -p -f setsid sh "$SELF" _loop >/dev/null 2>&1 & ;;
        su-nsenter)      su -c "nsenter -t 1 -m setsid sh '$SELF' _loop" >/dev/null 2>&1 & ;;
        *)
            # 退路：当前命名空间（只对自己可见，状态里会标出来）
            apply_all
            setsid sh "$SELF" _loop >/dev/null 2>&1 &
            ;;
    esac
    sleep 1
    if ! pid_alive; then
        apply_all
        setsid sh "$SELF" _loop >/dev/null 2>&1 &
        sleep 1
        _ns_mode=local
    fi
    echo "$_ns_mode" > "$NSMODE" 2>/dev/null
    if pid_alive; then
        _n=$(wc -l < "$NODEF" 2>/dev/null)

        # ★ v2.4：启动后做一次「跨命名空间回读验证」。
        #   之前只看 ns_mode 猜是否全局生效，现在实际去 init ns 里读一遍，
        #   用读数说话。这一步会 fork nsenter（每个节点一次），
        #   但只在启动/改设置时做，不在 0.5 秒循环里，成本可以接受。
        verify_all_global
        _gk=0; _lk=0; _uk=0
        if [ -f "$NSTEST" ]; then
            read -r _gk _lk _uk < "$NSTEST" 2>/dev/null
            case "$_gk" in ''|*[!0-9]*) _gk=0 ;; esac
            case "$_lk" in ''|*[!0-9]*) _lk=0 ;; esac
            case "$_uk" in ''|*[!0-9]*) _uk=0 ;; esac
        fi

        if [ "$_lk" -gt 0 ]; then
            # 明确测到「只能在本地读到」⇒ 一定是局部命名空间
            _ns_mode=local
            echo "$_ns_mode" > "$NSMODE" 2>/dev/null
            log "温度伪装已启动，但只在本命名空间可见（$_gk 全局 / $_lk 仅本地 / $_uk 未知）"
            echo "注意：已接管 ${_n:-0} 个节点，但只有本进程读到伪装值，系统/游戏仍是真实温度"
        elif [ "$_gk" -gt 0 ]; then
            log "温度伪装已启动，已验证全局生效（$_gk 个节点在系统视角可见），接管 ${_n:-0} 个节点"
        elif [ "$_uk" -gt 0 ]; then
            # 拿不到 init ns 读数（没有 nsenter / SELinux 拦截）—— 不能谎报全局
            log "温度伪装已启动（$_ns_mode），接管 ${_n:-0} 个节点；无法验证是否全局可见"
        else
            log "温度伪装已启动（$_ns_mode），接管 ${_n:-0} 个节点"
        fi
    else
        log "温度伪装启动失败"
    fi
    # v3.9.0：让 Android framework 也看到伪装温度。放在最后，避免挂载失败时
    # 系统先被改了、模块面板却显示未生效。
    # 只有「温度节点真的接管成功」才同步 framework；
    # 否则会出现面板显示启动失败、系统却已经被改成假温度的反向不一致。
    if pid_alive && active_on; then
        _fst=$(cfg_get BATT_T 38)
        case "$_fst" in ''|*[!0-9]*) _fst=38 ;; esac
        fw_apply "$(( _fst * 10 ))" >/dev/null 2>&1
    fi
}

do_stop() {
    _had=0
    if pid_alive; then
        _had=1
        _p=$(cat "$PIDF" 2>/dev/null)
        kill -TERM "$_p" 2>/dev/null
        _w=0
        while kill -0 "$_p" 2>/dev/null && [ "$_w" -lt 10 ]; do sleep 0.5; _w=$(( _w + 1 )); done
        kill -0 "$_p" 2>/dev/null && kill -9 "$_p" 2>/dev/null
    fi
    rm -f "$PIDF" 2>/dev/null
    # ★ v3.8.3：不再只依赖守护的 trap。trap 可能来不及跑（kill -9）、
    #   或者挂载在 init ns 而当前 ns 看不到。统一做一次全局还原。
    if restore_global; then
        # 停止就是停止：不要再 apply_all，否则配置里 BATT_ON 还是 1 时
        # 会刚还原完又把伪装挂回去，用户看到「关了但温度没变」。
        # restore_global 开头已经 reset 过；只有它失败、state 还留着时才补一次，
        # 避免“正常关闭也要跑两次 dumpsys”拖慢速度。
        [ -s "$FW_STATE" ] && fw_reset >/dev/null 2>&1
        set_active 0
        log "温度伪装已关闭，温度已还原"
        return 0
    fi
    # 还原不完整时保持 ACTIVE=1，让守护继续按真实温度保护；记录也保留。
    set_active 1
    log "温度伪装关闭失败：还有挂载没卸掉，已保留记录等待重试"
    return 1
}

_loop() {
    echo $$ > "$PIDF" 2>/dev/null
    # 不在 trap 里 fw_reset：do_stop / restore_global 会统一复位。
    # 旧写法关闭时先跑一遍 trap reset，再跑 restore_global reset，
    # dumpsys 串行两遍，用户看到的就是“关温度要等好几秒”。
    # 外部直接 kill 守护时，下一次开启/关闭/开机会再复位，不会永久留假值。
    trap 'restore_all; rm -f "$PIDF"; set_active 0; log "温度伪装已停止"; exit 0' TERM INT HUP
    echo $$ > "$PIDF" 2>/dev/null
    _lc=0
    # ★ v3.9.0：旧版每 0.5 秒跑一次 apply_all（读配置、遍历节点、写状态、mount 检查），
    #   这是温度伪装开启后 CPU 飙高的主因。现在改成：
    #     · 配置变了（WebUI 写 tpspoof.conf）→ 立刻 apply
    #     · 平时每 30 秒补挂一次，防止系统/其它模块把挂载冲掉
    #     · framework dumpsys 只在状态变化/60 秒 keepalive 时执行
    #   CPU 从「每秒两次全量」降到「每 5 秒一次轻量检查」。
    while :; do
        _lc=$(( _lc + 1 ))
        if [ "$CONF" -nt "$RUN/applied" ] || [ "$RUN/applied" -ot "$CONF" ] 2>/dev/null; then
            apply_all
            : > "$RUN/applied" 2>/dev/null
            # 温度/开关刚改完立即同步 framework，不等下一次 5 秒 fw_maybe；
            # 否则面板已经显示新温度，主页/第三方还要再等最多 5 秒。
            fw_maybe
        elif [ $(( _lc % 6 )) -eq 1 ]; then
            apply_all
            : > "$RUN/applied" 2>/dev/null
        fi
        [ $(( _lc % 60 )) -eq 1 ] && discover_nodes
        fw_maybe
        sleep 5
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
        # 旧配置可能留下 20℃ 之类的值：do_start/fw_apply 会夹到 25~65，
        # 面板如果照原样显示 20，就会和系统实际读到的 25 对不上。
        case "$_tt" in ''|*[!0-9]*) _tt=38 ;; esac
        [ "$_tt" -ge 25 ] || _tt=25
        [ "$_tt" -le 65 ] || _tt=65
        _line=$(grep "^$_u=" "$ST" 2>/dev/null | head -n1)
        _s=none; _ok=0; _total=0; _m=none; _cur=0; _before=0
        if [ -n "$_line" ]; then
            _rest=${_line#*=}
            _oifs=$IFS; IFS='|'; set -f
            set -- $_rest
            IFS=$_oifs; set +f
            _s=${3:-none}; _ok=${4:-0}; _total=${5:-0}
            _m=${6:-none}; _cur=${7:-0}; _before=${8:-0}
        else
            _total=$(nodes_for "$_z" | wc -l | tr -d ' ')
            _fn=$(first_node "$_z")
            if [ -n "$_fn" ]; then
                _cur=$(to_dc "$(cat "$_fn" 2>/dev/null)")
                _before=$_cur
            fi
        fi
        case "$_s" in ok|part|ro|none) ;; *) _s=none ;; esac
        case "$_m" in bind|write|ro|none) ;; *) _m=none ;; esac
        case "$_ok" in ''|*[!0-9]*) _ok=0 ;; esac
        case "$_total" in ''|*[!0-9]*) _total=0 ;; esac
        case "$_cur" in ''|*[!0-9]*) _cur=0 ;; esac
        case "$_before" in ''|*[!0-9]*) _before=0 ;; esac
        [ -n "$_body" ] && _body="$_body,"
        _body="$_body{\"k\":\"$_z\",\"on\":$_on,\"t\":$_tt,\"st\":\"$_s\",\"ok\":$_ok,\"total\":$_total,\"m\":\"$_m\",\"cur\":$_cur,\"before\":$_before}"
    done
    # v2.3: 把挂载所在命名空间一起报给界面，用来区分「全局生效」和「只有自己可见」
    _ns=$(cat "$NSMODE" 2>/dev/null)
    [ -n "$_ns" ] || _ns=local
    # v2.4: 跨命名空间回读验证计数（gk=全局可见 lk=仅本地 uk=无法判定）
    _gk=0; _lk=0; _uk=0
    if [ -f "$NSTEST" ]; then
        read -r _gk _lk _uk < "$NSTEST" 2>/dev/null
        case "$_gk" in ''|*[!0-9]*) _gk=0 ;; esac
        case "$_lk" in ''|*[!0-9]*) _lk=0 ;; esac
        case "$_uk" in ''|*[!0-9]*) _uk=0 ;; esac
    fi
    printf '{"ok":1,"run":%s,"ns":"%s","gk":%s,"lk":%s,"uk":%s,"zones":[%s]}' \
        "$_run" "$_ns" "$_gk" "$_lk" "$_uk" "$_body"
}

# ---------------- 设置 ----------------
do_set() {   # $1=zone $2=on/off $3=温度
    _dz=$1; _don=$2; _dt=$3
    case "$_dz" in batt|cpu|gpu|ddr|cam) ;; *) echo "部位不正确"; return 1 ;; esac
    case "$_don" in 1|on) _don=1 ;; 0|off) _don=0 ;; *) echo "开关不正确"; return 1 ;; esac
    _du=$(echo "$_dz" | tr 'a-z' 'A-Z')
    if [ -n "$_dt" ]; then
        case "$_dt" in ''|*[!0-9]*) echo "温度必须是整数"; return 1 ;; esac
        [ "$_dt" -ge 25 ] && [ "$_dt" -le 65 ] || { echo "温度需在 25~65℃"; return 1; }
        cfg_set "${_du}_T" "$_dt" || { echo "温度配置写入失败"; return 1; }
    fi
    cfg_set "${_du}_ON" "$_don" || { echo "开关配置写入失败"; return 1; }
    # 分项一开就同步总开关，避免 watch 把刚开的这一路当残留清掉
    sync_master
    # 让 5 秒循环下一拍立刻重读（mtime 只有 1 秒精度，不删标记可能等到 30 秒补挂）
    rm -f "$RUN/applied" 2>/dev/null

    # =========================================================
    # 方案 A（v2.5）：把「真正启动」这件事交给 daemon。
    # ---------------------------------------------------------
    #  为什么：do_start 里的挂载只在「调用它的进程所在的 mount ns」可见。
    #  daemon 是 service.sh 在 late_start（全局 mount ns）里 setsid 起来的，
    #  它每 10 拍会调一次 enhance.sh watch → tpspoof.sh watch，
    #  由它来 do_start，天然就落进全局命名空间，完全不需要 nsenter。
    #
    #  所以 WebUI 这条路改成：只写配置 + 建 pending 标记，然后
    #    · daemon 在跑 → 让它的 watch 立刻拉起（最多 3 秒）
    #    · daemon 没跑 → 才自己 do_start（方案 B 的 su --mount-master 兜底）
    # =========================================================
    if any_on && ! pid_alive; then
        if daemon_running; then
            # 建 pending 标记即可，daemon 下一拍（≤3 秒）就会在全局 ns 里拉起。
            # 关掉其中一路但还有别的路开着时也要走这里：否则会在 WebUI 的局部
            # mount ns 里 do_start，挂载只有当前进程看得到，等于没生效。
            mkdir -p "$RUN" 2>/dev/null
            : > "$PENDING" 2>/dev/null
            echo "已同步：$_dz → $(cfg_get "${_du}_T" 40)℃（已交给守护进程，最多 3 秒内全局生效）"
            return 0
        fi
    fi

    if any_on; then
        # 引擎已经在跑：只改配置，让守护进程在它自己的（全局）命名空间里应用。
        if pid_alive; then
            _nsnow=$(cat "$NSMODE" 2>/dev/null)
            # v2.3：如果上次启动只挂在了局部命名空间（只有自己读得到），
            # 这次改动就顺手重启一次，争取进入 init 命名空间做到全局生效。
            if [ "$_nsnow" = "local" ] || [ -z "$_nsnow" ]; then
                _p=$(cat "$PIDF" 2>/dev/null)
                kill -TERM "$_p" 2>/dev/null
                _w=0
                while kill -0 "$_p" 2>/dev/null && [ "$_w" -lt 8 ]; do sleep 0.5; _w=$(( _w + 1 )); done
                kill -0 "$_p" 2>/dev/null && kill -9 "$_p" 2>/dev/null
                rm -f "$PIDF" 2>/dev/null
                restore_all >/dev/null 2>&1
                discover_nodes
                do_start
                echo "已重新启动：$_dz → $(cfg_get "${_du}_T" 40)℃"
            else
                echo "已开启：$_dz → $(cfg_get "${_du}_T" 40)℃（守护进程 5 秒内应用）"
            fi
        else
            restore_all
            discover_nodes
            do_start
            echo "已开启：$_dz → $(cfg_get "${_du}_T" 40)℃（状态见面板）"
        fi
    else
        if pid_alive; then
            _p=$(cat "$PIDF" 2>/dev/null)
            kill -TERM "$_p" 2>/dev/null
            _w=0
            while kill -0 "$_p" 2>/dev/null && [ "$_w" -lt 8 ]; do sleep 0.5; _w=$(( _w + 1 )); done
            kill -0 "$_p" 2>/dev/null && kill -9 "$_p" 2>/dev/null
            rm -f "$PIDF" 2>/dev/null
        fi
        if restore_global; then
            set_active 0
            echo "全部关闭，温度已还原"
        else
            set_active 1
            echo "关闭未完成：还有温度挂载残留，已保留记录，请再点一次或重启前先点强制还原"
            return 1
        fi
    fi
}

# ---------------- 入口 ----------------
conf_init
[ -f "$NODES" ] || discover_nodes
case "$1" in
    start)  do_start ;;
    stop)   do_stop ;;
    status) out_status ;;
    set)    do_set "$2" "$3" "$4" ;;
    _apply) discover_nodes; apply_all ;;
    _restore_only)
        restore_all
        _ro_rc=$?
        restore_all_force >/dev/null 2>&1
        # 卸载失败但能把伪装值改成真实温度时，也算“用户看到的温度已还原”。
        if [ "$_ro_rc" != "0" ] && passthrough_real_temp; then _ro_rc=0; fi
        exit "$_ro_rc"
        ;;
    passthrough)
        passthrough_real_temp
        ;;
    _loop)  _loop ;;
    watch)
        # 单次巡检（由 daemon 调起，此时本进程就在全局 mount ns）
        # v2.5 方案 A：WebUI 只写 pending 标记，真正的启动在这里完成。
        if [ -f "$PENDING" ]; then
            rm -f "$PENDING" 2>/dev/null
            if any_on; then
                # 先清掉可能在局部 ns 里挂的那份，避免两份挂载互相干扰
                if pid_alive; then
                    _p=$(cat "$PIDF" 2>/dev/null)
                    kill -TERM "$_p" 2>/dev/null
                    _w=0
                    while kill -0 "$_p" 2>/dev/null && [ "$_w" -lt 6 ]; do sleep 0.5; _w=$(( _w + 1 )); done
                    kill -0 "$_p" 2>/dev/null && kill -9 "$_p" 2>/dev/null
                    rm -f "$PIDF" 2>/dev/null
                fi
                restore_all >/dev/null 2>&1
                discover_nodes
                do_start
                log "温度伪装由守护进程在全局命名空间启动"
            fi
        fi
        # 常规保活
        if any_on; then pid_alive || do_start; else pid_alive && do_stop; fi
        ;;
    alloff)
        _ao_cfg=0
        for _z in $ZONES; do
            _u=$(echo "$_z" | tr 'a-z' 'A-Z')
            cfg_set "${_u}_ON" 0 || _ao_cfg=1
        done
        _ao_rc=$_ao_cfg
        do_stop || _ao_rc=1
        # v2.6：do_stop 已经调过 restore_all，这里再用备份兜底一次，
        #   确保「关掉伪装」一定把值还回去，不留残留。
        restore_all_force >/dev/null 2>&1
        # restore_all_force 会往伪装源里写回“原值”；如果当前是透传模式，
        # 必须再刷一次真实温度，否则系统又读回旧的 25℃。
        [ -f "$RUN/passthrough" ] && passthrough_real_temp >/dev/null 2>&1
        sync_master
        if [ "$_ao_rc" = "0" ]; then
            echo "已全部关闭，温度已还原"
        else
            echo "关闭未完成：还有温度挂载残留，已保留记录，请再点一次或点强制还原"
        fi
        exit "$_ao_rc"
        ;;
    restoresafe)
        # v2.6：手动强制还原（从保险副本）。用于「温度卡在伪装值」时抢救。
        # v3.9.0：先按 alloff 停掉循环并关掉分项，否则刚还原完，
        # 5 秒后的 apply_all 又会把挂载挂回去，用户看到「强制还原没用」。
        # daemon 开机异步清理带 --if-off：如果用户在这几百毫秒里刚好打开
        # 温度伪装，就跳过清理，避免把刚开的开关又关掉；WebUI 手动强制还原
        # 不带参数，仍然无条件执行。
        if [ "$2" = "--if-off" ] && any_on; then
            echo "温度伪装仍在开启，跳过残留清理"
            exit 0
        fi
        alloff
        ;;
    restore) restore_all; fw_reset >/dev/null 2>&1 ;;
    *) echo "用法: tpspoof.sh {start|stop|status|set <batt|cpu|gpu|ddr|cam> <0|1> [℃]|alloff|restore|restoresafe}" ;;
esac
exit $?
