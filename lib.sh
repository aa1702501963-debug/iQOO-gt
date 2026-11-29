#!/system/bin/sh
# ============================================================
#  Vivo iQOO充电管理、温度伪装
#  Copyright (c) 2026 雪花
#  License: GPLv3 + 禁止商业售卖/禁止加密闭源
#  本项目完全免费，如果你花钱购买了此模块，说明你被骗了！
# ============================================================
# ============================================================
#  Vivo iQOO充电管理、温度伪装 共用库（被 ctl.sh / daemon.sh / action.sh 引用）
#  设计要点（全部来自本机实测教训）：
#   · 节点读取一律加 timeout —— debugfs 的 votable status 会间歇性阻塞
#   · 真直驱 = 厂家 pmic-votable/KEEP_CHG_SOC（force_val=SOC + force_active=1）；
#     旧的「伪直驱」= 官方设置项 smart_charge_upper_value，2026-10-16 实测已失效，
#     现在 smart_charge_upper_value 只在释放/恢复时用来还原原厂值
#   · 功率/电流控制 = pmic-votable/DCHG_FCC 的 force_val/force_active
#   · /sys/kernel/debug 默认是空的（vivo 把 debugfs 挂在别处）⇒ 需自己挂
# ============================================================

MODDIR=${MODDIR:-${0%/*}}
# 路径可用环境变量覆盖（仅供离线测试；正式运行用 /data/adb 下的默认值）
CONF=${CC_CONF:-/data/adb/iqoo_gt.conf}
STATE=${CC_STATE:-/data/adb/iqoo_gt.state}
PIDF=${CC_PIDF:-/data/adb/iqoo_gt.pid}
LOG=${CC_LOG:-/data/adb/iqoo_gt.log}
CSV=${CC_CSV:-/data/adb/iqoo_gt.csv}

# ---------------- 节点路径（可被 $NODES 覆盖 ⇒ 适配其它机型，不用改脚本）----------------
#  $NODES 每行 KEY=PATH；PATH 只允许 [A-Za-z0-9_/.-]，含其它字符的整行丢弃。
#  键：VOT DCHG KEEPSOC BAT USB CMS VFCS PROTO（VOT 先算，其余默认值引用 $VOT）
NODES=${CC_NODES:-/data/adb/iqoo_gt.nodes}
POLICY_FILE=${CC_POLICY:-/data/adb/iqoo_gt.policies.json}
AI_CONF=/data/adb/iqoo_gt.ai.conf
AI_REQ=/data/adb/iqoo_gt.ai-req.json
AI_KEY_FILE=/data/adb/iqoo_gt.ai.key   # Key 只在单次请求期间存在，ctl.sh ai 用完即删

# ---------------- 策略引擎 jq（首次使用时从 CDN 下载并缓存，不进模块 zip） ----------------
#  固定 SHA-256 + 大小，下载后先校验再 chmod 755；缓存放 /data/adb 下，
#  这样模块升级/覆盖不会把已下载的 jq 冲掉。
JQ_CACHE_DIR=/data/adb/iqoo_gt/bin
JQ_CACHE=$JQ_CACHE_DIR/jq
JQ_SHA256=8b85c817833814ddca00a144c33705546355afccf0cf39b188f3cdb48b852309
JQ_SIZE=1797688
# 可被 /data/adb/iqoo_gt.jq.conf 的 JQ_URLS 覆盖（空格分隔）
JQ_URLS=${JQ_URLS:-"https://ghfast.top/https://github.com/jqlang/jq/releases/download/jq-1.8.2/jq-linux-arm64 https://gh-proxy.com/https://github.com/jqlang/jq/releases/download/jq-1.8.2/jq-linux-arm64 https://github.com/jqlang/jq/releases/download/jq-1.8.2/jq-linux-arm64"}
JQ_CONF=/data/adb/iqoo_gt.jq.conf

# curl：优先标准路径，其次 PATH（有的机型在 /system/xbin/curl 或 busybox 里）
CURL=${CC_CURL:-/system/bin/curl}
[ -x "$CURL" ] || CURL=$(command -v curl 2>/dev/null)

# jq 实际路径：CC_JQ（测试）> 缓存 > 旧的「随模块分发」位置。
# 注意用「能否 --version」判断，而不是只看 [ -x ]：架构不符的文件也是可执行的。
_jq_ok() { [ -x "$1" ] && "$1" --version >/dev/null 2>&1; }
JQ="$JQ_CACHE"
if [ -n "$CC_JQ" ]; then
    JQ="$CC_JQ"
elif ! _jq_ok "$JQ"; then
    _jq_ok "$MODDIR/bin/jq" && JQ="$MODDIR/bin/jq"
fi

load_nodes() {
    _n_vot=""; _n_dchg=""; _n_keep=""; _n_bat=""; _n_usb=""; _n_cms=""; _n_vfcs=""; _n_proto=""
    _n_pwr=""; _n_unit=""; _n_chg=""; _n_chgv=""; _n_chgon=""
    if [ -f "$NODES" ]; then
        while IFS='=' read -r _k _v; do
            case "$_k" in ''|'#'*) continue ;; esac
            # 语义型键单独校验：单位只接受 ma/ua，取值只接受数字
            case "$_k" in
                PWR_UNIT)      case "$_v" in ma|ua|100ma) _n_unit=$_v ;; esac; continue ;;
                CHG_OFF_VAL)   case "$_v" in ''|*[!0-9]*) ;; *) _n_chgv=$_v ;; esac; continue ;;
                CHG_ON_VAL)    case "$_v" in ''|*[!0-9]*) ;; *) _n_chgon=$_v ;; esac; continue ;;
            esac
            case "$_v" in ''|*[!A-Za-z0-9_/.-]*) continue ;; esac
            # 安全加固：守护以 root 写这些路径，只允许 /sys/ 下且不含 ..（离线测试可用 CC_ALLOW_ANY_PATH=1 放开）
            if [ -z "$CC_ALLOW_ANY_PATH" ]; then
                case "$_v" in /sys/*) ;; *) continue ;; esac
                case "$_v" in *..*) continue ;; esac
            fi
            case "$_k" in
                VOT)     _n_vot=$_v ;;
                DCHG)    _n_dchg=$_v ;;
                KEEPSOC) _n_keep=$_v ;;
                BAT)     _n_bat=$_v ;;
                USB)     _n_usb=$_v ;;
                CMS)     _n_cms=$_v ;;
                VFCS)    _n_vfcs=$_v ;;
                PROTO)   _n_proto=$_v ;;
                # —— 通用后备（其它厂商机型，由 AI 逆向适配发现）——
                PWR)     _n_pwr=$_v ;;      # 功率/电流上限节点（如 charge_control_limit）
                CHG_OFF) _n_chg=$_v ;;      # 停充节点（如 charging_enable，写 CHG_OFF_VAL 停、CHG_ON_VAL 恢复）
            esac
        done < "$NODES"
    fi
    VOT=${_n_vot:-/sys/kernel/debug/pmic-votable}
    DCHG=${_n_dchg:-$VOT/DCHG_FCC}
    KEEPSOC=${_n_keep:-$VOT/KEEP_CHG_SOC}
    BAT=${_n_bat:-/sys/class/power_supply/battery}
    USB=${_n_usb:-/sys/class/power_supply/usb}
    CMS=${_n_cms:-/sys/class/cms_class}
    GEN_PWR=$_n_pwr
    GEN_PWR_UNIT=${_n_unit:-ua}
    CHG_OFF=$_n_chg
    CHG_OFF_VAL=${_n_chgv:-1}
    CHG_ON_VAL=${_n_chgon:-0}
    VFCS=${_n_vfcs:-/sys/class/vfcs_class}
    PROTO=${_n_proto:-$VFCS/debug_chg_protocol_support}     # 协议位图（0 = 不干预）
}
load_nodes

# jq 封装：jq 不再随模块分发（zip 里没有 bin/jq），首次用「创造模式」时由
#   ctl.sh ensure-jq 从 CDN 下载到 $JQ_CACHE 并校验 SHA-256；缺失时策略功能自动跳过。
jq_read() {
    [ -x "$JQ" ] || return 1
    "$JQ" "$@" 2>/dev/null
}
jq_ready() { _jq_ok "$JQ"; }

rd()  { timeout 2 cat "$1" 2>/dev/null; }
# 日志：只留「时间 + 一句人话」，超过 64KB 自动只保留最后 300 行
log() {
    echo "$(date '+%H:%M:%S') $*" >> "$LOG" 2>/dev/null
    _lsz=$(wc -c < "$LOG" 2>/dev/null)
    if [ "${_lsz:-0}" -gt 65536 ]; then
        tail -n 300 "$LOG" > "$LOG.tmp" 2>/dev/null && mv -f "$LOG.tmp" "$LOG" 2>/dev/null
    fi
}
ts()  { date '+%m-%d %H:%M:%S'; }

# ---------------- 配置 ----------------
conf_defaults() {
    cat > "$CONF" <<'EOF'
# Vivo iQOO充电管理、温度伪装 配置（网页端可直接改，守护每 3 秒重读一次）
# MODE: 1=低温  2=极致  3=自控  4=原厂
MODE=4
# —— 低温档 ——
#  ★ 15W 上限（15 瓦以下慢充）、40.0℃ 转直驱、37.0℃ 恢复。
#    功率压到 15W 以下是为了让充电更凉、更稳；功率过小时部分充电器会判成
#    电流太小而停充，守护会自动放开限流 30 秒重新握手，之后再按设定接管。
LOW_PWR_W=15
LOW_T_UP=400
LOW_T_DOWN=370
# —— 极致档 ——
#  ★ 2026-10-16 机主要求：45.0℃ 转直驱 / 42.0℃ 恢复（原 42/40）
#  ⚠️ 注意 HARD_T（全局硬上限）必须高于 EXT_T_UP，否则会先被硬上限接管
EXT_T_UP=450
EXT_T_DOWN=420
# —— 自控档 ——
CUS_PWR_W=45
CUS_T_UP=400
CUS_T_DOWN=380
CUS_FORCE_MAX=1
# 全局硬上限：任何档位下超过此温度（0.1C）立刻转直驱
#  ★ 2026-10-16：从 450 提到 470 —— 因为极致档的转直驱线已抬到 450，
#    硬上限必须更高（否则极致档的 45℃ 永远达不到）。0 = 关闭此闸。
HARD_T=470
# —— 充电协议位图（0 = 不干预，交给官方；非 0 = 写 vfcs_class/debug_chg_protocol_support）——
#  ⚠️ 逐位 ↔ 协议 的映射尚未标定，且「限制允许 / 强制指定」语义未区分 ⇒ 只做原样写入，
#     效果以网页端「当前协议」显示为准。数值范围 0–63（十进制）。
PROTO_MASK=0
# —— 亮/熄屏双方案（2026-10-21 新增）——
# 低温档：亮屏用 LOW_PWR_W，熄屏用 LOW_PWR_W_OFF（两态都在 15W 以内）
LOW_PWR_W_OFF=15
# 极致档：熄屏用 EXT_T_UP/DOWN（45/42），亮屏用更早的 42/40
EXT_T_UP_ON=420
EXT_T_DOWN_ON=400
# —— 不公平调度：开关 + 亮/熄屏两套参数（2026-10-21）——
# 1 = 亮/熄屏用两套参数（默认）；0 = 两态同一套（旧行为）
FAIR_SCHED=1
# 低温档：亮屏用 LOW_T_UP/LOW_T_DOWN，熄屏用 *_OFF（功率见 LOW_PWR_W / LOW_PWR_W_OFF）
LOW_T_UP_OFF=400
LOW_T_DOWN_OFF=370
# 自控档：亮屏用 CUS_*，熄屏用 CUS_*_OFF
CUS_PWR_W_OFF=50
CUS_T_UP_OFF=400
CUS_T_DOWN_OFF=380
# 峰值抬升的 SOC 上限：0=不限制（机主 2026-10-21 选择 C）；80=80% 以上回落厂家渐降
BOOST_MAX_SOC=0
# 峰值电流硬上限（mA）；也是「极致」档写入的强制值
MAX_FCC=17600
# —— 不公平调度：延迟 + 慢抬慢降（2026-10-21）——
# 熄屏后等多少秒才把功率目标抬高；亮屏后等多少秒才降回
SCHED_OFF_DELAY=60
SCHED_ON_DELAY=20
# 每 3 秒控制拍最多变化多少 mA（500 = 约 28 秒从 20W 爬到 40W）
RAMP_STEP_MA=500
EOF
}
ensure_conf() { [ -f "$CONF" ] || conf_defaults; }

# ---------------- 增强层配置（ext/enhance.conf）----------------
# 独立于主 CONF：主模块不依赖增强层存在，增强层缺席时全部返回默认值。
EXT_CONF=${EXT_CONF:-/data/adb/iqoo_gt.ext.conf}
conf_get_ext() {
    v=$(sed -n "s/^$1=//p" "$EXT_CONF" 2>/dev/null | head -n1)
    [ -n "$v" ] && { echo "$v"; return; }
    echo "${2:-}"
}


conf_get() {
    v=$(sed -n "s/^$1=//p" "$CONF" 2>/dev/null | head -n1)
    [ -n "$v" ] && { echo "$v"; return; }
    echo "${2:-}"
}

conf_set() {
    ensure_conf
    if grep -q "^$1=" "$CONF" 2>/dev/null; then
        sed -i "s|^$1=.*|$1=$2|" "$CONF"
    else
        echo "$1=$2" >> "$CONF"
    fi
}

# ---------------- 运行态 ----------------
state_get() { sed -n "s/^$1=//p" "$STATE" 2>/dev/null | head -n1; }
state_set() {
    touch "$STATE"
    if grep -q "^$1=" "$STATE" 2>/dev/null; then
        sed -i "s|^$1=.*|$1=$2|" "$STATE"
    else
        echo "$1=$2" >> "$STATE"
    fi
}

# ---------------- 通用后备通道（2026-11-09 新增，其它厂商机型 / AI「逆向适配」发现）----------------
#  PWR     = 电流/功率上限节点（例：battery/charge_control_limit，单位 µA 或 mA）
#  CHG_OFF = 停充节点（例：battery/charging_enable，写 CHG_OFF_VAL 停、CHG_ON_VAL 恢复）
#  这两条是「机型适配」的兜底：没有 vivo 的 pmic-votable 时靠它们实现限流/直驱。
gen_pwr_on() {   # $1 = 目标 mA
    [ -n "$GEN_PWR" ] && [ -w "$GEN_PWR" ] || return 1
    _v=$1
    case "$_v" in ''|*[!0-9]*) return 1 ;; esac
    case "$GEN_PWR_UNIT" in
        ma)   ;;
        100ma) _v=$(( _v / 100 )); [ "$_v" -lt 1 ] && _v=1 ;;   # 100mA 步进：向下取整，避免超过目标；低于硬件最小档时取最小档
        *)    _v=$(( _v * 1000 )) ;;                                     # ua
    esac
    echo "$_v" > "$GEN_PWR" 2>/dev/null || return 1
    # sysfs 节点写入成功不代表驱动接受；若节点可读则回读确认。
    _got=$(rd "$GEN_PWR")
    case "$_got" in ''|*[!0-9]*) return 1 ;; esac
    [ "$_got" = "$_v" ] || return 1
    return 0
}

gen_pwr_restore() {
    [ -n "$GEN_PWR" ] && [ -w "$GEN_PWR" ] || return 0
    _o=$(state_get GEN_PWR_ORIG)
    case "$_o" in ''|*[!0-9]*) ;; *) echo "$_o" > "$GEN_PWR" 2>/dev/null ;; esac
    return 0
}

gen_chg_stop() {
    [ -n "$CHG_OFF" ] && [ -w "$CHG_OFF" ] || return 1
    echo "$CHG_OFF_VAL" > "$CHG_OFF" 2>/dev/null || return 1
    _got=$(rd "$CHG_OFF")
    [ -n "$_got" ] && [ "$_got" = "$CHG_OFF_VAL" ]
}

gen_chg_resume() {
    [ -n "$CHG_OFF" ] && [ -w "$CHG_OFF" ] || return 0
    echo "$CHG_ON_VAL" > "$CHG_OFF" 2>/dev/null || return 1
    _got=$(rd "$CHG_OFF")
    [ -n "$_got" ] && [ "$_got" = "$CHG_ON_VAL" ]
}

# ---------------- debugfs / votable ----------------
ensure_votable() {
    [ -d "$DCHG" ] && return 0
    [ -n "$GEN_PWR" ] && return 1          # 通用通道：不需要 debugfs
    grep -q " /sys/kernel/debug " /proc/mounts 2>/dev/null || \
        mount -t debugfs none /sys/kernel/debug 2>/dev/null
    [ -d "$DCHG" ]
}

force_on() {
    case "$1" in ''|*[!0-9]*) return 1 ;; esac
    if [ -d "$DCHG" ]; then
        echo "$1" > "$DCHG/force_val" 2>/dev/null || return 1
        echo 1 > "$DCHG/force_active" 2>/dev/null || return 1
        _val=$(rd "$DCHG/force_val")
        _active=$(rd "$DCHG/force_active")
        [ "$_active" = "1" ] && [ "$_val" = "$1" ] || {
            echo 0 > "$DCHG/force_active" 2>/dev/null
            return 1
        }
        return 0
    fi
    gen_pwr_on "$1"
}

force_off() {
    if [ -d "$DCHG" ]; then
        echo 0 > "$DCHG/force_val" 2>/dev/null || return 1
        echo 0 > "$DCHG/force_active" 2>/dev/null || return 1
        [ "$(rd "$DCHG/force_active")" = "0" ] || return 1
    fi
    gen_pwr_restore
    return 0
}

force_state() { echo "$(rd $DCHG/force_active)/$(rd $DCHG/force_val)"; }

# ---------------- 「直驱」= 厂家 KEEP_CHG_SOC（保持电量）通道 ----------------
#  ★★ 2026-10-16 改法：原来的「伪直驱」是把官方设置项 smart_charge_upper_value 设成当前电量，
#     赌 vivo 会照做 —— 实测 2026-10-16 已【失效】（SOC 30→35 照充、电流由 USER_FCC_EVENT 主导）。
#     四步受控测试结论（见交接文档 16.2.16）：
#        A settings_battery_charge_director=1 → 电流 3.2A→2.0A（只降一半）
#        B vfcs_class/debug_force_bypass=1    → 完全无效
#        C DCHG_FCC force_val=100             → 4.1A→1.9A（不彻底）
#        D KEEP_CHG_SOC force_val=<SOC>       → ★ 电池电流归零（±8mA）、SOC 冻结、系统吃适配器 = 真直驱
#     ⇒ 现在「转直驱」用 D；官方那个 upper 设置只在释放时还原成原厂值，避免留残留。
keep_on() {
    # SOC 读不到时绝不乱写（旧版回退 50%：实际 80% 时会让系统去放电）
    case "$1" in ''|*[!0-9]*) log "电量读数不对，这次先不接管停充"; return 1 ;; esac
    if [ -d "$KEEPSOC" ]; then
        echo "$1" > "$KEEPSOC/force_val" 2>/dev/null || return 1
        echo 1 > "$KEEPSOC/force_active" 2>/dev/null || {
            echo 0 > "$KEEPSOC/force_active" 2>/dev/null
            return 1
        }
        _val=$(rd "$KEEPSOC/force_val")
        _active=$(rd "$KEEPSOC/force_active")
        [ "$_active" = "1" ] && [ "$_val" = "$1" ] || {
            echo 0 > "$KEEPSOC/force_active" 2>/dev/null
            return 1
        }
        return 0
    fi
    gen_chg_stop
}

keep_off() {
    if [ -d "$KEEPSOC" ]; then
        echo 0 > "$KEEPSOC/force_active" 2>/dev/null || return 1
        echo 0 > "$KEEPSOC/force_val" 2>/dev/null || return 1
        [ "$(rd "$KEEPSOC/force_active")" = "0" ] || return 1
    fi
    gen_chg_resume
}

keep_state() { echo "$(rd $KEEPSOC/force_active)/$(rd $KEEPSOC/force_val)"; }

# 直驱是否【真的】在生效：厂家通道已被我们接管
keep_active() { [ "$(rd $KEEPSOC/force_active)" = "1" ]; }

# 一键释放所有我们写过的控制（直驱 + 功率墙 + 充电上限 + 协议位图）
release_all() {
    keep_off
    force_off
    proto_off
    upper_set "$(orig_upper)"
}

# ---------------- 充电协议位图（vfcs_class/debug_chg_protocol_support）----------------
#  ★ 2026-10-16 新增。语义（据节点名）＝「驱动允许尝试哪些协议」，0 = 用硬件默认(0x3f)。
#  ⚠️ 未标定：逐位 ↔ 协议 的对应关系**尚未实验确认**（实测写 0x04 时驱动内部报 prot=0x8），
#     且「限制允许」与「强制指定」两种语义也还没区分。
#     ⇒ 所以实现上不做任何预设映射，只按配置的十进制位图原样写；实际效果看
#       网页端显示的「当前协议」（读 battery/debug_info，如 online:PD_PPS）。
#     另外实测：即使位图不匹配当前充电头（写 0x04 插 DCP 头），驱动会**优雅回退**照常充电。
proto_on() {
    [ -w "$PROTO" ] || return 1
    echo "$1" > "$PROTO" 2>/dev/null
    return 0
}

proto_off() {
    [ -w "$PROTO" ] || return 0
    echo 0 > "$PROTO" 2>/dev/null
    return 0
}

proto_state() { echo "$(rd $PROTO)"; }

# 当前实际协商到的协议（真正的判据）
proto_online() {
    v=$(rd "$BAT/debug_info")
    echo "${v#online:}"
}

# ---------------- 亮屏 / 熄屏 ----------------
# 权威判据 = PowerManagerService 的 mWakefulness（详见 HANDOFF/reports/亮屏熄屏判定方法-20261021.md）
#   Awake / Dreaming -> on
#   Asleep / Dozing / DozingSuspend -> off   （Dozing = AOD，按熄屏处理）
# ★ v2.3 性能：WebUI 每 0.5 秒调一次 status，每调一次都跑 dumpsys power 太重
#   （dumpsys 会拉起 binder 往返，200~400ms，是 WebUI 卡顿的大头）。
#   这里加 1.5 秒缓存：开关屏状态不可能在 1.5 秒内反复变化而需要更细粒度。
SCREEN_CACHE=${SCREEN_CACHE:-/data/adb/iqoo_gt.screen}
screen_state() {
    _now=$(date +%s)
    if [ -f "$SCREEN_CACHE" ]; then
        _ct=""; _cv=""
        read -r _ct _cv < "$SCREEN_CACHE" 2>/dev/null
        case "$_ct" in ''|*[!0-9]*) _ct=0 ;; esac
        _age=$(( _now - _ct ))
        if [ "$_age" -ge 0 ] && [ "$_age" -lt 2 ] && [ -n "$_cv" ]; then
            echo "$_cv"
            [ "$_cv" = "on" ] && return 0
            [ "$_cv" = "off" ] && return 1
            return 2
        fi
    fi
    w=$(timeout 3 dumpsys power 2>/dev/null | sed -n 's/.*mWakefulness=\([A-Za-z]*\).*/\1/p' | head -n1)
    case "$w" in
        Awake|Dreaming) printf '%s on\n' "$_now" > "$SCREEN_CACHE" 2>/dev/null; echo on; return 0 ;;
        Asleep|Dozing|DozingSuspend) printf '%s off\n' "$_now" > "$SCREEN_CACHE" 2>/dev/null; echo off; return 1 ;;
    esac
    echo unknown; return 2
}

# 厂家自己想要的电池电流（**三级回退**：即使我们正在强制，也要能读到）
#   ① DCHG_FCC/USER_FCC_EVENT  ② USER_IBAT/NORMAL_CHG_EVENT  ③ dmesg 里的 normal_chg_current
natural_fcc() {
    v=$(timeout 2 cat "$DCHG/status" 2>/dev/null | grep -m1 'USER_FCC_EVENT' | sed 's/.*v=//')
    case "$v" in ''|*[!0-9]*|0) ;; *) echo "$v"; return 0 ;; esac

    v=$(timeout 2 cat "$VOT/USER_IBAT/status" 2>/dev/null | grep -m1 'NORMAL_CHG_EVENT' | sed 's/.*v=//')
    case "$v" in ''|*[!0-9]*|0) ;; *) echo "$v"; return 0 ;; esac

    # ③ dmesg 兜底：`timeout` 截断时最后一行可能不完整，所以只接受
    #    「能解析出数字且在合理区间」的值；解析不出就返回 0（上层当作未知、不设目标）。
    v=$(timeout 2 dmesg 2>/dev/null | grep 'normal_chg_current' | tail -n1 | sed 's/.*ibat_ma:\([0-9]*\).*/\1/')
    case "$v" in ''|*[!0-9]*) echo 0; return 0 ;; esac
    # 合理区间 100mA~20A；被截断成 "12" 这类残值会被这个门槛挡掉
    if [ "$v" -lt 100 ] || [ "$v" -gt 20000 ]; then echo 0; return 0; fi
    echo "$v"
}

# ---------------- 官方「充电上限」= 伪直驱开关 ----------------
#  ★ 性能：网页端每秒调 status，`settings get` 每次都要拉一个 ART 进程（0.2~0.4s）。
#    这里做 8 秒 mtime 缓存（文件内容 = "时间戳 值"），自己写的时候同步刷新。
UPPER_CACHE=/data/adb/iqoo_gt.upper
upper_cur() {
    if [ -f "$UPPER_CACHE" ]; then
        _t=""; _v=""
        read -r _t _v < "$UPPER_CACHE" 2>/dev/null
        case "$_t" in ''|*[!0-9]*) _t=0 ;; esac
        _age=$(( $(date +%s) - _t ))
        if [ "$_age" -ge 0 ] && [ "$_age" -lt 8 ] && [ -n "$_v" ]; then
            echo "$_v"; return 0
        fi
    fi
    v=$(settings get secure smart_charge_upper_value 2>/dev/null)
    case "$v" in ''|null) v=95 ;; esac
    printf '%s %s\n' "$(date +%s)" "$v" > "$UPPER_CACHE" 2>/dev/null
    echo "$v"
}

upper_set() {
    # 原厂值未知（非 vivo / 本来没设过上限）⇒ 什么都不写，避免凭空写入 95
    [ -n "$1" ] || return 0
    # 写失败（SELinux/权限/系统未就绪）时不能写缓存，否则 status 会在 8 秒内显示「我以为写成功了」的上限
    if settings put secure smart_charge_upper_value "$1" 2>/dev/null; then
        printf '%s %s\n' "$(date +%s)" "$1" > "$UPPER_CACHE" 2>/dev/null
    else
        rm -f "$UPPER_CACHE" 2>/dev/null
        return 1
    fi
    return 0
}

# 只认系统里真实存在的数值；读不到 ⇒ 记空（表示「无原厂上限开关」），不再凭空当 95
capture_orig_upper() {
    v=$(settings get secure smart_charge_upper_value 2>/dev/null)
    case "$v" in ''|null|*[!0-9]*) v="" ;; esac
    state_set ORIG_UPPER "$v"
    echo "$v"
}

orig_upper() {
    # state 里已有 ORIG_UPPER= 这一行（哪怕是空）就直接用，不再每次拉起 settings
    if grep -q '^ORIG_UPPER=' "$STATE" 2>/dev/null; then
        state_get ORIG_UPPER
    else
        capture_orig_upper
    fi
}

# ---------------- 读数 ----------------
# ★ 性能：power_supply 这几个节点是普通 sysfs（不会像 debugfs 的 votable status 那样阻塞），
#   用 shell 内建 read 直接读文件，省掉「每个节点 2 次 fork（子 shell + cat）」——
#   网页端每秒轮询 ctl.sh status 时这一步原本要 16 次 fork。
read_all() {
    SOC=""; TB=""; VB=""; IB=""; ST=""; UB=""; UI=""; UON=""
    read -r SOC < "$BAT/capacity"    2>/dev/null
    read -r TB  < "$BAT/temp"        2>/dev/null
    read -r VB  < "$BAT/voltage_now" 2>/dev/null
    read -r IB  < "$BAT/current_now" 2>/dev/null
    read -r ST  < "$BAT/status"      2>/dev/null
    read -r UB  < "$USB/voltage_now" 2>/dev/null
    read -r UI  < "$USB/current_now" 2>/dev/null
    read -r UON < "$USB/online"      2>/dev/null
    VM=$(( ${VB:-0} / 1000 ))
    IM=$(( ${IB:-0} / 1000 )); [ "$IM" -lt 0 ] && IM=$((-IM))
    UIM=$(( ${UI:-0} / 1000 ))
    PW=$(( VM * IM / 1000000 ))
    PWI=$(( $(( ${UB:-0} / 1000 )) * UIM / 1000000 ))
}

# ============================================================
#  真实热区温度探测（Vivo iQOO充电管理、温度伪装 增强层 · 全平台通用版）
#  作者：雪花
# ============================================================
# 存在意义：
#   tpoff（温度伪装）运行时会把 battery/temp 与部分 cms_class 温度节点写成伪造值。
#   若不处理，daemon.sh 里所有温度墙判断都基于假数据 ⇒ HARD_T 永久失效，
#   这是最危险的失败模式（"假保护"）。enhance.sh 启停 tpoff 时写
#   state 的 EXT_TPOFF_ACTIVE=1|0，daemon.sh 每拍发现为 1 就用本函数
#   取【未被伪造的真传感器】覆盖 TB。
#
# ★ 全平台通用（不针对任何单一机型 / 单一 SoC）★
#   不同厂商的 thermal_zone type 命名差异极大，这里用「优先级分层 + 关键词族」
#   匹配，而不是硬编码某平台节点：
#
#   P1 — 电池/充电器温度（语义最接近 TB，优先用）
#        骁龙:  battery  batt  btb  chg  charger  batt_therm  vbat
#        天玑:  mtktsbattery  mtktscharger  mtk_btb  bts  BATTERY
#        其他:  battery_temp  charger_temp  usb-therm  pm8150b
#   P2 — 整机/核心温度（P1 全无时兜底）
#        骁龙:  soc  gpu  cpu  apc  tsens  xo-therm  quiet-therm
#        天玑:  mtktscpu  mtktsgpu  mtktsAP  mtktswmt  mtk_ts_cpu
#        其他:  soc_thermal  gpu-thermal  cpu-thermal  board  ap
#   P3 — 任意可用热区（只要求读数合理，最后兜底）
#
#   另外：
#   - EXT_REAL_TEMP_SRC 写死路径时优先使用，且不做启发式猜测
#   - 会额外扫 /sys/class/power_supply/*/temp（部分机型电池真温在这里，
#     如 bms / batt_therm / main_batt）
#   - 单位自适应：|v| > 1000 视为毫摄氏度(/1000℃)，否则视为 0.1℃
#
# 返回：0.1℃ 整数；读不到输出空串（上层据此降级并告警，不静默）。
# ============================================================

# 归一化任意温度读数到 0.1℃。$1=原始串，无输出表示不可用
_norm_temp() {
    _raw=$1
    case "$_raw" in ''|*[!0-9]*)
        # 允许负号（部分平台低温会输出 -50）
        case "$_raw" in -[0-9]*) ;; *) return 1 ;; esac ;;
    esac
    _n=$_raw
    [ "$_n" -gt 1000 ] || [ "$_n" -lt -1000 ] && _n=$(( _n / 100 ))
    # 合理性区间 -20.0℃ ~ 120.0℃
    [ "$_n" -lt -200 ] || [ "$_n" -gt 1200 ] && return 1
    echo "$_n"
}

# 按 type 关键词给出优先级（1 最高）。无匹配输出 0
_temp_prio() {
    case "$1" in
        # ---- P1: 电池/充电器 ----
        # 只收「电池本体」热区；充电 IC / 电荷泵(chg/smb/charger/pm81xx)温度与电池温度不是一回事，降到 P2
        *batt*|*BATT*|*btb*|*BTB*|*bts*|*BTS*|*vbat*|*VBAT*|*mtktsbatt*|*main_batt*)
            echo 1; return 0 ;;
        # ---- P2: 充电 IC / 整机 / 核心 ----
        *chg*|*CHG*|*charger*|*CHARGER*|*pm8150b*|*pm8350b*|*smb*|\
        *soc*|*SOC*|*gpu*|*GPU*|*cpu*|*CPU*|*apc*|*APC*|*tsens*|*TSENS*|\
        *mtkts*|*mtk_ts*|*therm*|*THERM*|*board*|*BOARD*|*tsx*|*quiet*|*xo-*)
            echo 2; return 0 ;;
    esac
    echo 0
}

real_temp() {
    _rt_src=$(conf_get_ext EXT_REAL_TEMP_SRC auto 2>/dev/null)
    [ -n "$_rt_src" ] || _rt_src=auto

    # 1) 用户写死了具体路径 → 只认它（读不到就返回空，由上层降级告警）
    if [ "$_rt_src" != "auto" ]; then
        _rv=""
        read -r _rv < "$_rt_src" 2>/dev/null
        _norm_temp "$_rv"
        return 0
    fi

    _best=""; _best_pri=99

    # 已被温度伪装改写的节点清单（tpspoof 成功写入后维护）：判断真实温度时必须绕开，
    # 否则「开着伪装 → 真实温度读到假值 → 温度墙失效」就变成了假保护。
    _faked=""
    _fn=${CC_TPNODES:-/data/adb/iqoo_gt.tpspoof.nodes}
    [ -r "$_fn" ] && _faked=$(tr '\n' ' ' < "$_fn" 2>/dev/null)
    _faked=" $_faked "

    # 2) 扫 thermal_zone，按优先级取最优
    for _z in /sys/class/thermal/thermal_zone*; do
        [ -r "$_z/temp" ] || continue
        case "$_faked" in *" $_z/temp "*) continue ;; esac
        _ty=""
        if [ -r "$_z/type" ]; then read -r _ty < "$_z/type" 2>/dev/null; fi
        _pri=$(_temp_prio "$_ty")
        # pri 0 = 不认识的命名 → 归入 P3 兜底
        [ "$_pri" = "0" ] && _pri=3
        # 已经拿到更高优先级的，跳过
        [ "$_pri" -ge "$_best_pri" ] && [ -n "$_best" ] && continue
        _tv=""
        read -r _tv < "$_z/temp" 2>/dev/null
        _n=$(_norm_temp "$_tv") || continue
        if [ -n "$_n" ]; then
            _best="$_n"; _best_pri=$_pri
            [ "$_pri" = "1" ] && break   # P1 命中立刻收手
        fi
    done

    # 3) 补充扫 power_supply 里的温度节点（部分机型电池真温在此）
    if [ -z "$_best" ] || [ "$_best_pri" -gt 1 ]; then
        for _ps in /sys/class/power_supply/*/temp; do
            [ -r "$_ps" ] || continue
            case "$_faked" in *" $_ps "*) continue ;; esac
            _pv=""
            read -r _pv < "$_ps" 2>/dev/null
            _n=$(_norm_temp "$_pv") || continue
            if [ -n "$_n" ]; then _best="$_n"; _best_pri=1; break; fi
        done
    fi

    echo "$_best"
}

# 带 8 秒缓存的 real_temp（网页端每秒轮询 status，避免每次遍历全部 thermal_zone）
RT_CACHE=${CC_RT_CACHE:-/data/adb/iqoo_gt.rt}
real_temp_cached() {
    _t=""; _v=""
    if [ -f "$RT_CACHE" ]; then
        read -r _t _v < "$RT_CACHE" 2>/dev/null
        case "$_t" in ''|*[!0-9]*) _t=0 ;; esac
        _age=$(( $(date +%s) - _t ))
        if [ "$_age" -ge 0 ] && [ "$_age" -lt 8 ]; then echo "$_v"; return 0; fi
    fi
    _v=$(real_temp)
    printf '%s %s\n' "$(date +%s)" "$_v" > "$RT_CACHE" 2>/dev/null
    echo "$_v"
}
