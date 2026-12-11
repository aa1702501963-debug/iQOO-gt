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
# ★ v2.4：状态快照文件。
#   WebUI 每 0.5 秒要刷新一次状态。旧做法是每次 fork 一个 sh 跑完整的
#   `ctl.sh status`（读取配置、读 8 个 sysfs、跑 dumpsys、拼 60 多个字段），
#   单次进程开销 + 脚本解释在 300ms 以上，是 WebUI 卡顿的最大固定开销。
#   现在改成：daemon 里跑一个轻量快照循环（只 read + printf，不 fork），
#   每 0.5 秒把整块状态写进这个 JSON 文件；WebUI 只读文件（一次 cat）。
#   读取方看到的是「上一次写好的完整快照」，绝不会读到半截 JSON（原子 rename）。
SNAP=${CC_SNAP:-/data/adb/iqoo_gt.snapshot.json}

# ---------------- 节点路径（可被 $NODES 覆盖 ⇒ 适配其它机型，不用改脚本）----------------
#  $NODES 每行 KEY=PATH；PATH 只允许 [A-Za-z0-9_/.-]，含其它字符的整行丢弃。
#  键：VOT DCHG KEEPSOC BAT USB CMS VFCS PROTO（VOT 先算，其余默认值引用 $VOT）
NODES=${CC_NODES:-/data/adb/iqoo_gt.nodes}

# PID 必须同时满足“进程存在 + cmdline 属于本模块”。只看 kill -0 会在 PID
# 被系统回收复用后误判成守护仍在跑，进而挡住新守护或误杀无关进程。
proc_cmdline() {
    case "$1" in ''|*[!0-9]*) return 1 ;; esac
    tr '\0' ' ' < "/proc/$1/cmdline" 2>/dev/null
}
pid_matches() {
    case "$1" in ''|*[!0-9]*) return 1 ;; esac
    kill -0 "$1" 2>/dev/null || return 1
    _pm_cmd=$(proc_cmdline "$1")
    case "$_pm_cmd" in
        *"$2"*) return 0 ;;
        *) return 1 ;;
    esac
}
# 安装/开机时算好的能力缓存。WebUI 只读这个文件，不再每次 status 都探测节点。
CAPS=${CC_CAPS:-/data/adb/iqoo_gt.caps}
POLICY_FILE=${CC_POLICY:-/data/adb/iqoo_gt.policies.json}
AI_CONF=${CC_AI_CONF:-/data/adb/iqoo_gt.ai.conf}
AI_REQ=${CC_AI_REQ:-/data/adb/iqoo_gt.ai-req.json}
AI_KEY_FILE=${CC_AI_KEY:-/data/adb/iqoo_gt.ai.key}   # 单次请求临时 Key，用完即删
# AI 建议的节点通道覆盖文件（独立于自动识别的 $NODES；可一键清除，不污染探测结果）
AI_NODES_CONF=${CC_AI_NODES:-/data/adb/iqoo_gt.ai-nodes.conf}
# AI 通道建议允许使用的键（与 load_nodes 解析键一致；语义值键单独校验）
AI_NODE_KEYS="VOT DCHG KEEPSOC BAT USB CMS VFCS PROTO PWR CHG_OFF CHG_OFF_VAL CHG_ON_VAL PWR_UNIT"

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

# 短超时封装：root/su/settings/dumpsys 等外部命令个别机型可能阻塞，
# 释放流程不能被一条卡住的命令拖过前端 15 秒限制。
run_to() {
    _rt_s=$1; shift
    if command -v timeout >/dev/null 2>&1; then
        timeout "$_rt_s" "$@"
    else
        "$@"
    fi
}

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
    # AI 通道覆盖：仅在自动识别结果之上覆盖命中的键；路径安全校验与 $NODES 同一套。
    # 这个文件由本机「AI 采纳」流程写入，键名/路径都经过白名单与候选清单校验，
    # 清除该文件即回到自动识别（ctl.sh ai-nodes-clear）。
    if [ -f "$AI_NODES_CONF" ]; then
        while IFS='=' read -r _ak _av; do
            case "$_ak" in ''|'#'*) continue ;; esac
            case "$_ak" in
                PWR_UNIT)      case "$_av" in ma|ua|100ma) _n_unit=$_av ;; esac; continue ;;
                CHG_OFF_VAL)   case "$_av" in ''|*[!0-9]*) ;; *) _n_chgv=$_av ;; esac; continue ;;
                CHG_ON_VAL)    case "$_av" in ''|*[!0-9]*) ;; *) _n_chgon=$_av ;; esac; continue ;;
            esac
            case "$_av" in ''|*[!A-Za-z0-9_/.-]*) continue ;; esac
            if [ -z "$CC_ALLOW_ANY_PATH" ]; then
                case "$_av" in /sys/*) ;; *) continue ;; esac
                case "$_av" in *..*) continue ;; esac
            fi
            case "$_ak" in
                VOT)     _n_vot=$_av ;;
                DCHG)    _n_dchg=$_av ;;
                KEEPSOC) _n_keep=$_av ;;
                BAT)     _n_bat=$_av ;;
                USB)     _n_usb=$_av ;;
                CMS)     _n_cms=$_av ;;
                VFCS)    _n_vfcs=$_av ;;
                PROTO)   _n_proto=$_av ;;
                PWR)     _n_pwr=$_av ;;
                CHG_OFF) _n_chg=$_av ;;
            esac
        done < "$AI_NODES_CONF"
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

# ============================================================
#  安装期 / 开机期能力缓存（v3.9.0）
# ------------------------------------------------------------
#  以前 ctl.sh status 每次都要：
#    · boost_nodes_probe 逐个节点 cat
#    · 扫描 /proc/*/mountinfo 数温度挂载
#  WebUI 每进一次、每轮询一次都重复这些探测，首屏慢、CPU 也高。
#  现在刷入模块和每次开机时算一次，写到 /data/adb/iqoo_gt.caps；
#  status 只读缓存，只有缓存缺失时才回退探测。
# ============================================================
caps_load() {
    CAP_FORCE=""; CAP_EXTRA=""; CAP_DUMPSYS=""; CAP_UEVENT=""; CAP_BAT=""
    [ -f "$CAPS" ] || return 1
    while IFS='=' read -r _ck _cv; do
        case "$_ck" in
            FORCE_NODE_OK) case "$_cv" in 0|1) CAP_FORCE=$_cv ;; esac ;;
            EXTRA_NODES)   case "$_cv" in ''|*[!0-9]*) ;; *) CAP_EXTRA=$_cv ;; esac ;;
            DUMPSYS)       case "$_cv" in 0|1) CAP_DUMPSYS=$_cv ;; esac ;;
            UEVENT)        case "$_cv" in 0|1) CAP_UEVENT=$_cv ;; esac ;;
            BAT)           case "$_cv" in /sys/*) CAP_BAT=$_cv ;; esac ;;
        esac
    done < "$CAPS"
    # nodes 文件缺失/被清掉时，至少让 status 的 BAT 路径和刷入时缓存一致，
    # 不要在 bms 机型上退回不存在的 battery 目录。
    if [ -n "$CAP_BAT" ] && [ ! -e "$BAT/capacity" ]; then
        BAT=$CAP_BAT
    fi
    return 0
}

# nodes 不存在时生成；已存在时只在缺少 BAT 时补一行，绝不覆盖用户/AI 写过的键。
caps_init_nodes() {
    # 0 字节的 nodes 视为没有（旧版本可能留下一空文件，导致 BAT/USB 全走默认路径）。
    # 非空文件不覆盖用户/AI 的设置，但旧版只写了温度 zone、没有 BAT=；
    # 这里只在缺 BAT 时补一行，避免 bms/batt 机型升级后仍去读不存在的 battery。
    if [ -s "$NODES" ]; then
        grep -q '^BAT=..*' "$NODES" 2>/dev/null && return 0
        _cin_bat=""
        for _cin_b in battery bms batt; do
            if [ -r "/sys/class/power_supply/$_cin_b/capacity" ]; then
                _cin_bat="/sys/class/power_supply/$_cin_b"
                break
            fi
        done
        [ -n "$_cin_bat" ] && printf '\nBAT=%s\n' "$_cin_bat" >> "$NODES" 2>/dev/null
        load_nodes
        return 0
    fi
    _cin_bat=""
    for _cin_b in battery bms batt; do
        if [ -r "/sys/class/power_supply/$_cin_b/capacity" ]; then
            _cin_bat="/sys/class/power_supply/$_cin_b"
            break
        fi
    done
    [ -n "$_cin_bat" ] || _cin_bat="/sys/class/power_supply/battery"
    {
        echo "# 刷入模块时自动识别的节点；想改可在这里改，CAPS 会在下次开机重算"
        echo "BAT=$_cin_bat"
        [ -d /sys/class/power_supply/usb ] && echo "USB=/sys/class/power_supply/usb"
        [ -d /sys/class/cms_class ] && echo "CMS=/sys/class/cms_class"
        [ -d /sys/class/vfcs_class ] && echo "VFCS=/sys/class/vfcs_class"
        [ -d /sys/kernel/debug/pmic-votable ] && echo "VOT=/sys/kernel/debug/pmic-votable"
        # DCHG 只在 force_val 与 force_active 同时可写时才算「真直驱」。
        # 小米（MTK）的 CHARGER_FCC 只有 force_val/effective_val 可写，
        # force_active/status 是只读的 —— 写 force_val 不会生效，
        # 记进 nodes 只会让界面误报「直驱可用」，所以这里直接跳过。
        if [ -w /sys/kernel/debug/pmic-votable/DCHG_FCC/force_val ] && \
           [ -w /sys/kernel/debug/pmic-votable/DCHG_FCC/force_active ]; then
            echo "DCHG=/sys/kernel/debug/pmic-votable/DCHG_FCC"
        fi
        # KEEP_CHG_SOC 在不同平台大小写不一样：taro（Neo8 等）是小写 keep_soc
        for _cin_ks in KEEP_CHG_SOC keep_soc keep_soc_level keep_chg_soc; do
            [ -d "/sys/kernel/debug/pmic-votable/$_cin_ks" ] || continue
            echo "KEEPSOC=/sys/kernel/debug/pmic-votable/$_cin_ks"
            break
        done
        # 停充通道：小米/MTK 没有 charging_enable，但 input_suspend 可写（1 停 0 恢复）。
        # 没有它时直驱档只能靠限流，不能真正停充。
        # vivo 的 cms_class/disable_charge 最干净（1 停 0 恢复，不动 USB 供电）；
        # 其次才是 input_suspend（小米/MTK，切断整路输入）
        for _cin_off in /sys/class/cms_class/disable_charge "$_cin_bat/input_suspend" /sys/class/power_supply/usb/input_suspend; do
            [ -w "$_cin_off" ] || continue
            echo "CHG_OFF=$_cin_off"
            echo "CHG_OFF_VAL=1"
            echo "CHG_ON_VAL=0"
            break
        done
        # 有 vivo DCHG 通道时，PWR 直接指向 DCHG_FCC/force_val（单位 mA）。
        # 否则 pwrprobe 会退回 usb/input_current_limit 这类「输入限流」节点，
        # 那个节点越写充电越慢（Neo8 实测：写 30000mA 回读还是 2000mA）。
        if [ -d /sys/kernel/debug/pmic-votable/DCHG_FCC ]; then
            echo "PWR=/sys/kernel/debug/pmic-votable/DCHG_FCC/force_val"
            echo "PWR_UNIT=ma"
        fi
        # 通用 PWR 只在没有 DCHG 的机型上补。
        if [ ! -d /sys/kernel/debug/pmic-votable/DCHG_FCC ]; then
            _cin_pw_done=0
            # 优先用刷入时 pwrprobe 真写验证过的节点和单位（cache 第一行）。
            # 只按名字猜 _ma 会把 mA 节点当 µA，电流直接差 1000 倍。
            if [ -s /data/adb/vfcs9run/pwr.cache ]; then
                IFS='|' read -r _cin_pw _cin_pu _cin_pma _cin_porig < /data/adb/vfcs9run/pwr.cache
                case "$_cin_pu" in
                    uA|ua) _cin_unit=ua ;;
                    mA|ma) _cin_unit=ma ;;
                    *)     _cin_unit="" ;;
                esac
                if [ -n "$_cin_pw" ] && [ -n "$_cin_unit" ] && [ -w "$_cin_pw" ]; then
                    echo "PWR=$_cin_pw"
                    echo "PWR_UNIT=$_cin_unit"
                    _cin_pw_done=1
                fi
            fi
            [ "$_cin_pw_done" = "1" ] || for _cin_p in \
                "$_cin_bat/constant_charge_current_max" \
                "$_cin_bat/constant_charge_current" \
                /sys/class/power_supply/primary_chg/constant_charge_current \
                "$_cin_bat/charge_control_limit" \
                /sys/class/cms_class/fchg_fcc_ma; do
                [ -w "$_cin_p" ] || continue
                echo "PWR=$_cin_p"
                # 名字带 _ma 的节点是 mA，其余按 µA；单位写错会把电流放大/缩小 1000 倍。
                case "$_cin_p" in
                    *_ma) echo "PWR_UNIT=ma" ;;
                    *)    echo "PWR_UNIT=ua" ;;
                esac
                break
            done
        fi
    } > "$NODES.tmp" 2>/dev/null && mv -f "$NODES.tmp" "$NODES" 2>/dev/null
    chmod 644 "$NODES" 2>/dev/null
    load_nodes
}

# 快速判断「强制电流 / 强制功率」到底有没有可写入口。
# 不再只看 DCHG：很多新机型 / 非 vivo 机型走标准 current_max，
# pwrprobe 已经验证过能写，但旧逻辑仍把开关锁死。
force_node_ok_probe() {
    if [ -w "$DCHG/force_val" ] && [ -w "$DCHG/force_active" ]; then echo 1; return 0; fi
    if [ -n "$GEN_PWR" ] && [ -w "$GEN_PWR" ]; then echo 1; return 0; fi
    if [ -s /data/adb/vfcs9run/pwr.cache ]; then
        # 缓存可能来自旧版本/已失效节点，必须确认第一行节点现在仍然可写。
        _fop_c=$(awk -F'|' 'NR==1{print $1}' /data/adb/vfcs9run/pwr.cache 2>/dev/null)
        [ -n "$_fop_c" ] && [ -w "$_fop_c" ] && { echo 1; return 0; }
    fi
    for _fop in \
        "$BAT/constant_charge_current_max" \
        "$BAT/constant_charge_current" \
        "$BAT/charge_control_limit" \
        "$CMS/constant_charge_current_max" \
        "$CMS/fchg_fcc_ma" \
        "$VFCS/fchg_fcc_ma"; do
        [ -w "$_fop" ] && { echo 1; return 0; }
    done
    echo 0
}

caps_refresh() {
    _cr_src=${1:-boot}
    caps_init_nodes
    _cr_force=$(force_node_ok_probe 2>/dev/null || echo 0)
    case "$_cr_force" in 0|1) ;; *) _cr_force=0 ;; esac
    _cr_extra=$(boost_nodes_probe 2>/dev/null || echo 0)
    case "$_cr_extra" in ''|*[!0-9]*) _cr_extra=0 ;; esac
    _cr_dump=0
    command -v dumpsys >/dev/null 2>&1 && _cr_dump=1
    _cr_uev=0
    [ -e "$BAT/uevent" ] && _cr_uev=1
    {
        echo "CAP_VER=1"
        echo "CAP_TS=$(date +%s 2>/dev/null || echo 0)"
        echo "CAP_SRC=$_cr_src"
        echo "FORCE_NODE_OK=$_cr_force"
        echo "EXTRA_NODES=$_cr_extra"
        echo "DUMPSYS=$_cr_dump"
        echo "UEVENT=$_cr_uev"
        echo "BAT=$BAT"
    } > "$CAPS.tmp" 2>/dev/null && mv -f "$CAPS.tmp" "$CAPS" 2>/dev/null
    chmod 644 "$CAPS" 2>/dev/null
    return 0
}

# jq 封装：jq 不再随模块分发（zip 里没有 bin/jq），首次用「创造模式」时由
#   ctl.sh ensure-jq 从 CDN 下载到 $JQ_CACHE 并校验 SHA-256；缺失时策略功能自动跳过。
jq_read() {
    [ -x "$JQ" ] || return 1
    "$JQ" "$@" 2>/dev/null
}
jq_ready() { _jq_ok "$JQ"; }

# v4.8.0：power_supply / cms / vfcs 都是普通 sysfs（内存文件系统，不会阻塞），
#   以前统一 `timeout 2 cat` = 每次读节点 fork 两个进程（timeout + cat）。
#   daemon 一拍要读几十个节点，待机时每秒十几个进程全是这里出来的。
#   这几类路径改成 shell 内建 read，零 fork；只有可能阻塞的 debugfs/votable
#   节点还走 timeout 兜底。
rd()  {
    _rd_fast=0
    case "$1" in
        /sys/class/power_supply/*|/sys/class/cms_class/*|/sys/class/vfcs_class/*) _rd_fast=1 ;;
    esac
    # 机型探测出来的 BAT/USB 也在这几类 sysfs 下（bms/batt 等非标准名字），
    # 同样走内建读；长度保护避免 BAT 为空时把 /* 全匹配上。
    if [ "$_rd_fast" = "0" ] && [ "${#BAT}" -gt 1 ] && [ "${#USB}" -gt 1 ]; then
        case "$1" in "$BAT"/*|"$USB"/*) _rd_fast=1 ;; esac
    fi
    if [ "$_rd_fast" = "1" ]; then
        _rd_v=""
        if [ -r "$1" ]; then
            IFS= read -r _rd_v < "$1" 2>/dev/null || true
        fi
        printf '%s\n' "$_rd_v"
    else
        timeout 2 cat "$1" 2>/dev/null
    fi
}
# 日志：只留「时间 + 一句人话」，超过 64KB 自动只保留最后 300 行
log() {
    echo "$(date '+%H:%M:%S') $*" >> "$LOG" 2>/dev/null
    _lsz=$(wc -c < "$LOG" 2>/dev/null)
    if [ "${_lsz:-0}" -gt 65536 ]; then
        tail -n 300 "$LOG" > "$LOG.tmp" 2>/dev/null && mv -f "$LOG.tmp" "$LOG" 2>/dev/null
    fi
}
ts()  { date '+%m-%d %H:%M:%S'; }

# ---------------- 电流硬上限 ----------------
# ★ v4.4.9：模块允许写入的最大电流。
#   旧版是 30000mA（30A），那是按「双电芯 8.4V 下 20A 就能跑 168W」估的；
#   但很多机型 battery/voltage_now 报的是单电芯电压（4.2~4.4V），
#   200W 要 45~48A，30A 会被夹在 130W 左右上不去。
#   这里放到 56000mA（56A）：3.6V 空电时 200W 需要 55556mA，刚好覆盖得到。
#   注意这只是「模块不主动压」的顶，驱动/充电 IC 能吃多少仍由固件决定，
#   写超能力时驱动会拒写或自行 clamp，模块侧不再二次压低。
CUR_HARD_MA=56000

# ---------------- 配置 ----------------
conf_defaults() {
    cat > "$CONF" <<'EOF'
# Vivo iQOO充电管理、温度伪装 配置（网页端可直接改，守护每 3 秒重读一次）
# MODE: 1=低温  5=均衡  2=极致  6=自己调  4=原厂  （3=旧自控，已退役并入 6）
MODE=4
# —— 均衡档 ——
#  ★ 45W 封顶，温度墙 42.0℃ 停 / 39.0℃ 恢复；介于低温慢充和极致快充之间，
#    日常使用想快一点又不想太热时用这一档。
BAL_PWR_W=45
BAL_PWR_W_OFF=45
BAL_T_UP=420
BAL_T_DOWN=390
BAL_T_UP_OFF=420
BAL_T_DOWN_OFF=390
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
# ★ v2.9.1：自控档默认按「功率上限」执行；1 = 强制最大电流（忽略功率）
CUS_FORCE_MAX=0
# v3.8.5：0=关闭；>0 = 强制目标功率（W），按电压换算电流并越过 MAX_FCC 封顶
CUS_FORCE_W=0
# v3.8.6：温度余量冲刺。0=关闭；>0 = 低电量且温度低于停充线 margin 时，
# 临时按这个功率冲高，接近温度线自动回落，不改变硬停线。
CUS_BOOST_W=0
CUS_BOOST_SOC=80
CUS_BOOST_MARGIN=20
# 1 = 冲刺时顺便尝试写 CMS/VFCS/BAT 等额外快充电流节点（写不进自动跳过）
CUS_BOOST_NODES=0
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
# —— 自己调档（MODE=6，原 200W 专用）——
#  ★ 45–200W 无级调节：只调这一个瓦数，目标电流每拍按「瓦数 ÷ 电池电压」
#    自动换算（P×1000000÷V_mV），越过 MAX_FCC 封顶，上限只受 CUR_HARD_MA
#    （56000mA）约束——单电芯 3.6V 也够 200W；温度墙复用极致档
#    （熄屏 45/42℃、亮屏 42/40℃），硬停 47℃ 不变。
#    实际能到多少瓦取决于充电器/电池硬件能不能吃下换算出来的电流。
P200_PWR_W=200
# ★ v4.5.0：功率口径折算（百分数，85~100，默认 93）
#    首页那个「充电功率」读的是充电口（USB 电压×电流），模块写的却是电池侧电流。
#    充电口降到电池要过 buck + 线材，口侧功率天然比电池侧高 5~8%：
#    设 59W 时口侧会显示 63W 左右。这里按转换效率把设定瓦数折算成电池侧目标，
#    让「设定 59W」和「首页显示 59W」对得上。填 100 就是不折算，按电池侧原始功率。
P200_CAL=93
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
# ============================================================
#  ★ v2.8 新增：FCCC 电流策略层（纯 shell，不依赖任何 arm64 二进制）
# ------------------------------------------------------------
#  原来的电流控制只有「MAX_FCC 一个上限 + RAMP 慢抬慢降」，温度一高就整条
#  掉到直驱，属于「要么满要么零」。FCCC 层把「电池侧充电电流」当成一等公民：
#  给定一个目标电流，再按温度分档往下让，温度回落再拾回来，中间用死区防抖。
#  所有判断都发生在 daemon 的 3 秒控制拍里，用的是 shell 算术，没有额外进程。
#
#  FCCC_ENABLE    : 0=关（完全等于 v2.7 行为）1=开
#  FCCC_MODE      : 1=恒流优先（只按目标走，不因温度降档）
#                   2=温度优先（越线逐级降档 100/70/45/30%，跌回恢复线升回）
#                   3=均衡阶梯（100/85/65/45% 四段，带死区记忆）★默认
#  FCCC_TARGET_MA : 目标电流（mA，500~56000）；实际发多少由下面三重封顶决定：
#                   min(目标, MAX_FCC, FCCC_MAX_CLAMP, 当前档位功率上限)
#  FCCC_TEMP_UP   : 降档触发温度（0.1℃，200~1000，默认 430 = 43.0℃）
#                   ★ v2.9：FCCC 开着时，本档位原来的「到线停充」由这条线接管
#                   —— 越线先降电流，只有 HARD_T（硬停温度）才真的停充。
#                   关掉 FCCC 就完全回到旧行为（到 T_UP 直接停充）。
#  FCCC_TEMP_DOWN : 恢复温度（0.1℃，必须低于 TEMP_UP，默认 400 = 40.0℃）
#  FCCC_DEADZONE  : 死区（mA）。目标与上一拍实发的差小于它就不重写节点，
#                   免得每 3 秒都去动 debugfs（写节点本身有开销也会引起电流毛刺）
#  FCCC_MAX_CLAMP : 本层自己的封顶（mA）。0 = 用全局 MAX_FCC；两者都取小，
#                   且再叠一层当前档位的功率上限，所以 FCCC 既不会突破安全上限，
#                   也不会把电流抬过你设的瓦数
FCCC_ENABLE=0
FCCC_MODE=3
FCCC_TARGET_MA=12000
FCCC_TEMP_UP=430
FCCC_TEMP_DOWN=400
FCCC_DEADZONE=200
FCCC_MAX_CLAMP=0
EOF
}
ensure_conf() { [ -f "$CONF" ] || conf_defaults; [ -s "$CONF" ] || conf_defaults; }

# ---------------- 增强层配置（ext/enhance.conf）----------------
# 独立于主 CONF：主模块不依赖增强层存在，增强层缺席时全部返回默认值。
EXT_CONF=${EXT_CONF:-/data/adb/iqoo_gt.ext.conf}
conf_get_ext() {
    # v3.9.0：和 state_get 一样改成内建 read，避免每次 sed+head 两个进程。
    # 守护每 3 秒要读几十个配置，旧实现光这一项就 100+ fork。
    _cge_key=$1
    if [ -f "$EXT_CONF" ]; then
        while IFS='=' read -r _cge_k _cge_v; do
            if [ "$_cge_k" = "$_cge_key" ]; then
                [ -n "$_cge_v" ] && { printf '%s\n' "$_cge_v"; return 0; }
                break
            fi
        done < "$EXT_CONF"
    fi
    echo "${2:-}"
}


conf_get() {
    _cg_key=$1
    if [ -f "$CONF" ]; then
        while IFS='=' read -r _cg_k _cg_v; do
            if [ "$_cg_k" = "$_cg_key" ]; then
                [ -n "$_cg_v" ] && { printf '%s\n' "$_cg_v"; return 0; }
                break
            fi
        done < "$CONF"
    fi
    echo "${2:-}"
}

conf_set() {
    ensure_conf
    # shell 逐行重写（不用 sed 替换）：避免值里的 & / | / \ 被当成反引用或分隔符，
    # 先写临时文件再原子 rename，写配置中途掉电/被强杀也不会留下半截主配置。
    _cs_tmp="$CONF.write.tmp"; : > "$_cs_tmp" 2>/dev/null
    _cs_found=0
    if [ -f "$CONF" ]; then
        while IFS='=' read -r _ck _cv; do
            case "$_ck" in ''|'#') echo "$_ck=$_cv" >> "$_cs_tmp" 2>/dev/null; continue ;; esac
            if [ "$_ck" = "$1" ]; then
                echo "$1=$2" >> "$_cs_tmp" 2>/dev/null; _cs_found=1
            else
                echo "$_ck=$_cv" >> "$_cs_tmp" 2>/dev/null
            fi
        done < "$CONF"
    fi
    [ "$_cs_found" = "0" ] && echo "$1=$2" >> "$_cs_tmp" 2>/dev/null
    mv -f "$_cs_tmp" "$CONF" 2>/dev/null || rm -f "$_cs_tmp" 2>/dev/null
}

# ---------------- 运行态 ----------------
state_get() {
    # ★ v3.9.0：status 一次要读 20 多个 state 键，旧实现每次 fork sed+head，
    #   单次 status 光这里就 40+ 个进程，是 WebUI 首屏慢/CPU 高的隐形大头。
    #   改成 shell 内建 read 遍历；state 文件很小，比 fork 快一个数量级。
    [ -f "$STATE" ] || return 0
    _sg_key=$1
    while IFS='=' read -r _sg_k _sg_v; do
        if [ "$_sg_k" = "$_sg_key" ]; then
            printf '%s\n' "$_sg_v"
            return 0
        fi
    done < "$STATE"
    return 0
}
state_set() {
    # v4.8.0：原来 grep -q + sed -i 每次写两个进程，daemon 一拍写十几次，
    #   待机时这是仅次于 rd 的第二大开销。state 文件很小（几十行），
    #   改成 shell 逐行重写 + 临时文件原子替换，零 fork；顺带避免 sed -i
    #   在写入过程中被强杀留下半截文件。
    [ -f "$STATE" ] || : > "$STATE" 2>/dev/null
    # 值没变就直接返回。daemon 一拍要写十几次 state，绝大多数值在稳态下是不变的，
    # 每次重写文件既费 IO 又磨闪存。
    _ss_hit=0; _ss_cur=""
    while IFS='=' read -r _ss_k _ss_v; do
        if [ "$_ss_k" = "$1" ]; then _ss_cur=$_ss_v; _ss_hit=1; break; fi
    done < "$STATE"
    if [ "$_ss_hit" = "1" ] && [ "$_ss_cur" = "$2" ]; then return 0; fi
    _ss_tmp="$STATE.wtmp"; : > "$_ss_tmp" 2>/dev/null || return 1
    _ss_found=0
    while IFS='=' read -r _ss_k _ss_v; do
        if [ "$_ss_k" = "$1" ]; then
            printf '%s=%s\n' "$1" "$2" >> "$_ss_tmp" 2>/dev/null
            _ss_found=1
        else
            printf '%s=%s\n' "$_ss_k" "$_ss_v" >> "$_ss_tmp" 2>/dev/null
        fi
    done < "$STATE"
    [ "$_ss_found" = "0" ] && printf '%s=%s\n' "$1" "$2" >> "$_ss_tmp" 2>/dev/null
    mv -f "$_ss_tmp" "$STATE" 2>/dev/null || rm -f "$_ss_tmp" 2>/dev/null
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
        # ★ v5.0.7：判定改成「看写入返回码」，不再看 force_val 回读。
        #   vivo 的 force_val 多数是只写属性（read 恒返回 0），旧逻辑
        #   「回读必须 > 0」会把写入成功的一拍判成失败，紧接着写
        #   force_active=0 —— 等于自己把刚开的 force 通道关掉，
        #   电流掉回原厂策略（Neo8 实测卡在 11000mA，界面还显示 0mA）。
        _wr=0
        echo "$1" > "$DCHG/force_val" 2>/dev/null && _wr=1
        # force_active：文件存在就写 1（不看 -w，SELinux 下 -w 可能误判），
        # 不存在就认为「写 force_val 即生效」
        if [ -e "$DCHG/force_active" ]; then
            echo 1 > "$DCHG/force_active" 2>/dev/null
            _active=$(rd "$DCHG/force_active")
            case "$_active" in ''|0) _active=0 ;; *) _active=1 ;; esac
        else
            _active=1
        fi
        # 生效值优先取 effective_val（votable 的最终结果），其次 force_val
        _val=$(rd "$DCHG/effective_val")
        [ -n "$_val" ] || _val=$(rd "$DCHG/force_val")
        case "$_val" in ''|*[!0-9]*) _val=0 ;; esac
        if [ "$_wr" = "1" ] && [ "$_active" = "1" ]; then
            if [ "$_val" -gt 0 ] && [ "$_val" != "$1" ] && \
               [ "$(state_get DCHG_CLAMP_LOG)" != "$1->$_val" ]; then
                state_set DCHG_CLAMP_LOG "$1->$_val"
                log "驱动钳位：请求 ${1}mA，生效 ${_val}mA（这是节点自己的上限，不是模块设的）"
            fi
            return 0
        fi
        echo 0 > "$DCHG/force_active" 2>/dev/null
        # DCHG 存在但驱动拒写时，别再直接失败；有通用 PWR 节点就回退。
        gen_pwr_on "$1"
        return $?
    fi
    gen_pwr_on "$1"
}

force_off() {
    _fo_ok=1
    if [ -d "$DCHG" ]; then
        echo 0 > "$DCHG/force_val" 2>/dev/null || _fo_ok=0
        echo 0 > "$DCHG/force_active" 2>/dev/null || _fo_ok=0
        [ "$(rd "$DCHG/force_active")" = "0" ] || _fo_ok=0
    fi
    gen_pwr_restore || _fo_ok=0
    # v3.8.6：冲刺时可能还写了 CMS/VFCS/BAT 的额外电流节点，一起还原
    boost_nodes_off
    [ "$_fo_ok" = "1" ]
}

force_state() {
    _fs_v=$(rd "$DCHG/effective_val"); [ -n "$_fs_v" ] || _fs_v=$(rd "$DCHG/force_val")
    echo "$(rd $DCHG/force_active)/${_fs_v:-0}"
}

# ---------------- v3.8.6：额外快充电流节点（实验）----------------
# 有些 iQOO 机型 DCHG_FCC 只控制其中一层，CMS/VFCS 还有 fchg_fcc_ma
# 之类的快充目标节点；只在「强制功率/温度余量冲刺」时同步写，正常充电不碰。
# 写之前保存原值，释放/退出时还原；节点不存在或驱动拒写就跳过，不影响主策略。
boost_node_file() { echo "${CC_BOOST_NODE_FILE:-${STATE}.boostnodes}"; }

boost_nodes_count() {
    _bnc_f=$(boost_node_file)
    [ -s "$_bnc_f" ] && wc -l < "$_bnc_f" 2>/dev/null | tr -d ' ' || echo 0
}

# 只探测、不写：本机到底有几个可写的额外快充节点。
# 网页端用这个数把「同步额外快充节点」锁上，避免没有节点时开关看起来能开、实际永远不写。
boost_nodes_probe() {
    _bnp_n=0
    for _bnp_p in \
        "$CMS/fchg_fcc_ma" \
        "$CMS/fastchg_current_max" \
        "$CMS/fchg_curr_max_ma" \
        "$CMS/constant_charge_current_max" \
        "$VFCS/fchg_fcc_ma" \
        "$VFCS/constant_charge_current_max" \
        "$BAT/constant_charge_current_max"; do
        [ -w "$_bnp_p" ] || continue
        _bnp_v=$(rd "$_bnp_p")
        case "$_bnp_v" in ''|*[!0-9]*) continue ;; esac
        [ "$_bnp_v" -gt 0 ] && _bnp_n=$(( _bnp_n + 1 ))
    done
    echo "$_bnp_n"
}

_boost_write_raw() {
    _bwr_p=$1; _bwr_v=$2
    [ -w "$_bwr_p" ] || return 1
    [ -n "$_bwr_v" ] || return 1
    [ "$(rd "$_bwr_p")" = "$_bwr_v" ] && return 0
    printf '%s\n' "$_bwr_v" > "$_bwr_p" 2>/dev/null || return 1
    [ "$(rd "$_bwr_p")" = "$_bwr_v" ]
}

_boost_write_node() {
    _bwn_p=$1; _bwn_ma=$2
    [ -w "$_bwn_p" ] || return 1
    _bwn_cur=$(rd "$_bwn_p")
    case "$_bwn_cur" in ''|*[!0-9]*) return 1 ;; esac
    _bwn_v=$_bwn_ma
    [ "$_bwn_cur" -ge 100000 ] && _bwn_v=$(( _bwn_ma * 1000 ))
    _boost_write_raw "$_bwn_p" "$_bwn_v"
}

boost_nodes_on() {
    _bno_ma=$1
    case "$_bno_ma" in ''|*[!0-9]*) return 1 ;; esac
    [ "$_bno_ma" -le 0 ] && return 1
    [ "$(conf_get CUS_BOOST_NODES 0)" = "1" ] || { boost_nodes_off; return 0; }
    _bno_f=$(boost_node_file)
    _bno_ok=0
    for _bno_p in \
        "$CMS/fchg_fcc_ma" \
        "$CMS/fastchg_current_max" \
        "$CMS/fchg_curr_max_ma" \
        "$CMS/constant_charge_current_max" \
        "$VFCS/fchg_fcc_ma" \
        "$VFCS/constant_charge_current_max" \
        "$BAT/constant_charge_current_max"; do
        [ -w "$_bno_p" ] || continue
        _bno_cur=$(rd "$_bno_p")
        case "$_bno_cur" in ''|*[!0-9]*) continue ;; esac
        [ "$_bno_cur" -le 0 ] && continue
        # 只记录第一次看到的原值，后续目标变化不覆盖
        grep -Fqx "$_bno_p|$_bno_cur" "$_bno_f" 2>/dev/null || \
            printf '%s|%s\n' "$_bno_p" "$_bno_cur" >> "$_bno_f" 2>/dev/null
        _boost_write_node "$_bno_p" "$_bno_ma" && _bno_ok=$(( _bno_ok + 1 ))
    done
    [ "$_bno_ok" -gt 0 ] && log "冲刺节点：已同步 ${_bno_ok} 个额外电流节点到 ${_bno_ma}mA"
    return 0
}

boost_nodes_off() {
    _bxf=$(boost_node_file)
    [ -s "$_bxf" ] || return 0
    _bx_ok=0
    while IFS='|' read -r _bxp _bxv; do
        [ -n "$_bxp" ] && [ -n "$_bxv" ] || continue
        _boost_write_raw "$_bxp" "$_bxv" && _bx_ok=$(( _bx_ok + 1 ))
    done < "$_bxf"
    rm -f "$_bxf" 2>/dev/null
    [ "$_bx_ok" -gt 0 ] && log "冲刺节点：已还原 ${_bx_ok} 个额外电流节点"
    return 0
}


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
        # ★ v3.8.3：KEEP_CHG_SOC 存在但写不进去时，不再直接放弃——
        #   这台机器可能还有通用 charging_enable 通道。先清 active 再走通用通道。
        if echo "$1" > "$KEEPSOC/force_val" 2>/dev/null \
           && echo 1 > "$KEEPSOC/force_active" 2>/dev/null; then
            _val=$(rd "$KEEPSOC/force_val")
            _active=$(rd "$KEEPSOC/force_active")
            if [ "$_active" = "1" ] && [ "$_val" = "$1" ]; then
                return 0
            fi
        fi
        echo 0 > "$KEEPSOC/force_active" 2>/dev/null
        log "KEEP_CHG_SOC 写入失败，改试通用停充通道"
    fi
    gen_chg_stop
}

keep_off() {
    # 两个通道都要放干净：只放其中一个，keep_active 还会认为在停充。
    _ko=1
    if [ -d "$KEEPSOC" ]; then
        echo 0 > "$KEEPSOC/force_active" 2>/dev/null
        echo 0 > "$KEEPSOC/force_val" 2>/dev/null
        [ "$(rd "$KEEPSOC/force_active")" = "0" ] || _ko=0
    fi
    if [ -n "$CHG_OFF" ]; then
        gen_chg_resume || _ko=0
    fi
    [ "$_ko" = "1" ]
}

keep_state() { echo "$(rd $KEEPSOC/force_active)/$(rd $KEEPSOC/force_val)"; }

# ---------------- 充电上限「该不该释放」的纯判断（v3.8.2）----------------
# 为什么单独抽出来：上限停充和温度停充共用同一个 keep 通道，守护内存里的
# DIRECT 只有 1/0。以前关上限时 ctl 直接把 keep 放掉，守护下一拍看到
# DIRECT=1 又以为「停充被别人清掉」，立刻 keep_on 重新停——关不掉、抬上限也
# 不恢复。现在停充时记录 DIRECT_SRC（soc/temp/policy），由守护按来源决定。
#
# 用法：soc_limit_decision <SOC_LIMIT> <SOC> <DIRECT_SRC> <TB> <HARD_T>
# 输出：none          不用动（上限还在，或不是上限造成的停充）
#       release       放开 keep，恢复充电
#       handoff_temp  上限虽然取消，但温度已到硬停线 → keep 不动，改记 temp
soc_limit_decision() {
    _sl=${1:-0}; _soc=${2:-0}; _src=${3:-}; _tb=${4:-0}; _ht=${5:-0}
    case "$_sl"  in ''|*[!0-9]*) _sl=0  ;; esac
    case "$_soc" in ''|*[!0-9]*) _soc=0 ;; esac
    case "$_tb"  in ''|*[!0-9]*) _tb=0  ;; esac
    case "$_ht"  in ''|*[!0-9]*) _ht=0  ;; esac
    [ "$_src" = "soc" ] || { echo none; return 0; }
    # 上限仍在、且电量还没到 → 继续停
    if [ "$_sl" != "0" ] && [ "$_soc" -lt "$_sl" ]; then :; else
        [ "$_sl" = "0" ] || { echo none; return 0; }
    fi
    # 硬停线以上绝不能因为「关上限」而放开，否则会满流充电升温
    if [ "$_ht" -gt 0 ] && [ "$_tb" -ge "$_ht" ]; then
        echo handoff_temp
    else
        echo release
    fi
}

# 执行上面的决策。依赖调用方已有的 keep_off/upper_set/state_set/log 和
# 全局 DIRECT / SOC_HOLD / EV / ORIG。
# 返回：0=没动作  1=已释放  2=交给温度继续停  3=释放失败（下一拍重试）
soc_limit_apply() {
    case "$(soc_limit_decision "$1" "$2" "$3" "$4" "$5")" in
        release)
            if keep_off; then
                upper_set "$ORIG"
                DIRECT=0; state_set DIRECT 0; state_set DIRECT_SRC ""
                SOC_HOLD=0; state_set SOC_HOLD 0
                EV="SOC_LIMIT_OFF"
                return 1
            fi
            EV="SOC_LIMIT_OFF_FAIL"
            return 3
            ;;
        handoff_temp)
            SOC_HOLD=0; state_set SOC_HOLD 0
            state_set DIRECT_SRC temp
            EV="SOC_LIMIT_HANDOFF"
            return 2
            ;;
    esac
    return 0
}

# 直驱是否【真的】在生效：厂家通道或通用 charging_enable 任一被接管
keep_active() {
    [ "$(rd "$KEEPSOC/force_active" 2>/dev/null)" = "1" ] && return 0
    [ -n "$CHG_OFF" ] && [ -r "$CHG_OFF" ] || return 1
    [ "$(rd "$CHG_OFF" 2>/dev/null)" = "$CHG_OFF_VAL" ] && return 0
    return 1
}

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
        # v3.9.0：从 2 秒放宽到 10 秒。控制拍 3 秒，旧值等于每拍都拉一次
        # dumpsys power（ART 进程，单次 0.2~0.5 秒），是常驻 CPU 的另一个大头。
        # ★ v4.4.1：再放宽到 20 秒。亮/熄屏切换本来就带几十秒的调度延迟
        # （SCHED_OFF_DELAY 默认 60 秒），多等 10 秒在体感上无差别，
        # 但能把 dumpsys power 的调用频率再砍一半。
        if [ "$_age" -ge 0 ] && [ "$_age" -lt 20 ] && [ -n "$_cv" ]; then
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
UPPER_CACHE=${CC_UPPER:-/data/adb/iqoo_gt.upper}
upper_cur() {
    if [ -f "$UPPER_CACHE" ]; then
        _t=""; _v=""
        read -r _t _v < "$UPPER_CACHE" 2>/dev/null
        case "$_t" in ''|*[!0-9]*) _t=0 ;; esac
        _age=$(( $(date +%s) - _t ))
        # v3.9.0：原来只有 8 秒缓存，网页每 8 秒就要 `settings get` 拉起一次
        # app_process（实测 0.2~0.4 秒），首屏/轮询都会周期性卡一下。
        # 原厂上限是用户很少改的设置，缓存 5 分钟；模块自己改会立即刷新缓存。
        if [ "$_age" -ge 0 ] && [ "$_age" -lt 300 ] && [ -n "$_v" ]; then
            echo "$_v"; return 0
        fi
    fi
    v=$(run_to 3 settings get secure smart_charge_upper_value 2>/dev/null)
    case "$v" in ''|null) v=95 ;; esac
    printf '%s %s\n' "$(date +%s)" "$v" > "$UPPER_CACHE" 2>/dev/null
    echo "$v"
}

upper_set() {
    # 原厂值未知（非 vivo / 本来没设过上限）⇒ 什么都不写，避免凭空写入 95
    [ -n "$1" ] || return 0
    # ★ 值没变且刚写过 ⇒ 直接跳过。
    #   `settings put` 要拉起 app_process（Java 层），单次 0.2~0.4 秒；
    #   温度在停充线附近抖动时 enter_direct / 恢复分支会每 3 秒调一次，
    #   反复拉起 system_server 是「充电时整机卡顿、严重时软重启」的主要来源。
    if [ -f "$UPPER_CACHE" ]; then
        _us_t=""; _us_v=""
        read -r _us_t _us_v < "$UPPER_CACHE" 2>/dev/null
        case "$_us_t" in ''|*[!0-9]*) _us_t=0 ;; esac
        if [ "$_us_v" = "$1" ] && [ $(( $(date +%s) - _us_t )) -lt 60 ]; then
            return 0
        fi
    fi
    # 写失败（SELinux/权限/系统未就绪）时不能写缓存，否则 status 会在 8 秒内显示「我以为写成功了」的上限
    if run_to 3 settings put secure smart_charge_upper_value "$1" 2>/dev/null; then
        printf '%s %s\n' "$(date +%s)" "$1" > "$UPPER_CACHE" 2>/dev/null
    else
        rm -f "$UPPER_CACHE" 2>/dev/null
        return 1
    fi
    return 0
}


# 只认系统里真实存在的数值；读不到 ⇒ 记空（表示「无原厂上限开关」），不再凭空当 95
capture_orig_upper() {
    v=$(run_to 3 settings get secure smart_charge_upper_value 2>/dev/null)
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
    # ★ v2.9.2：少数平台 battery/temp 直接给 ℃（42），多数给 0.1℃（420）。
    #   0~99 在 0.1℃ 语义下是 0~9.9℃（充电时基本不可能），在 ℃ 语义下却是
    #   20~99℃ 的常见区间，所以小值一律按 ℃ ×10。不修的话 42℃ 会被当成
    #   4.2℃，温度墙（默认 45℃）永远不触发，等于没有保护。
    case "$TB" in ''|*[!0-9]*) ;; *) [ "$TB" -gt 0 ] && [ "$TB" -lt 100 ] && TB=$(( TB * 10 )) ;; esac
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

# 带参考温度的归一化：有些机型的 thermal_zone 直接给 ℃（42），有些给 0.1℃（420）。
# 单独看 42 分不清是 4.2℃ 还是 42℃；拿电池温度（$2，0.1℃）当参照，
# 谁的读数和电池温度更接近就用谁 —— 42 在电池 38.5℃ 时会被判成 42.0℃。
_norm_temp2() {
    _n=$(_norm_temp "$1") || return 1
    _r=$2
    case "$1" in ''|*[!0-9]*) echo "$_n"; return 0 ;; esac
    if [ "$1" -gt 0 ] && [ "$1" -lt 120 ]; then
        _alt=$(( $1 * 10 ))
        if [ "$_alt" -le 1200 ]; then
            if [ -n "$_r" ] && [ "$_r" -gt 0 ]; then
                _d1=$(( _n > _r ? _n - _r : _r - _n ))
                _d2=$(( _alt > _r ? _alt - _r : _r - _alt ))
                [ "$_d2" -lt "$_d1" ] && { echo "$_alt"; return 0; }
            else
                # 拿不到参考温度时的兜底：30~60 在 0.1℃ 语义下是 3~6℃（极少见），
                # 在 ℃ 语义下才是常见的充电温度，按 ℃ 处理。
                [ "$1" -ge 30 ] && [ "$1" -le 60 ] && { echo "$_alt"; return 0; }
            fi
        fi
    fi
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

    # 参考温度：电池自身读数（同一套单位：0.1℃）。用来判断热区给的是 ℃ 还是 0.1℃。
    _rt_ref=""
    _rt_rb=""
    read -r _rt_rb < "$BAT/temp" 2>/dev/null
    case "$_rt_rb" in
        ''|*[!0-9]*) ;;
        *) _rt_ref=$(_norm_temp "$_rt_rb")
           [ "$_rt_rb" -gt 0 ] && [ "$_rt_rb" -lt 100 ] && _rt_ref=$(( _rt_rb * 10 )) ;;
    esac

    # 1) 用户写死了具体路径 → 只认它（读不到就返回空，由上层降级告警）
    if [ "$_rt_src" != "auto" ]; then
        _rv=""
        read -r _rv < "$_rt_src" 2>/dev/null
        _norm_temp2 "$_rv" "$_rt_ref"
        return 0
    fi

    # ★ v3.8.3：没开温度伪装时，电池自己的读数就是真实温度，直接返回。
    #   旧逻辑仍然去扫 thermal_zone，可能挑到 20.1℃ 这种环境/外壳传感器，
    #   于是界面出现「电池 25.0℃ / 真实 20.1℃」这种明显矛盾。
    if [ "$(state_get EXT_TPOFF_ACTIVE 2>/dev/null)" != "1" ] && [ -n "$_rt_ref" ]; then
        # 没有残留挂载：电池节点就是真值，直接返回。
        if [ "$(spoof_mount_count 2>/dev/null || echo 0)" = "0" ]; then
            echo "$_rt_ref"
            return 0
        fi
        # 有残留挂载但状态是「未开启」：电池节点仍可能是假的。优先用伪装前的
        # 原始备份（tpspoof real 文件里的 batt 行），拿不到再去扫热区。
        _rt_rf="${TP_REAL_FILE:-${MODDIR:-/data/adb/modules/iqoo_gt}/ext/run/real}"
        _rt_rc=$(awk -F'|' '$1=="batt"{print $2; exit}' "$_rt_rf" 2>/dev/null)
        case "$_rt_rc" in
            ''|*[!0-9]*) ;;
            *) echo "$_rt_rc"; return 0 ;;
        esac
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
        # 同优先级取最高温：电池可能有多个热区，先扫到的可能是环境/外壳的冷点。
        [ "$_pri" -gt "$_best_pri" ] && [ -n "$_best" ] && continue
        _tv=""
        read -r _tv < "$_z/temp" 2>/dev/null
        _n=$(_norm_temp2 "$_tv" "$_rt_ref") || continue
        if [ -n "$_n" ]; then
            if [ -z "$_best" ] || [ "$_pri" -lt "$_best_pri" ] || [ "$_n" -gt "$_best" ]; then
                _best="$_n"; _best_pri=$_pri
            fi
        fi
    done

    # 3) 补充扫 power_supply 里的温度节点（部分机型电池真温在此）
    if [ -z "$_best" ] || [ "$_best_pri" -gt 1 ]; then
        for _ps in /sys/class/power_supply/*/temp; do
            [ -r "$_ps" ] || continue
            case "$_faked" in *" $_ps "*) continue ;; esac
            _pv=""
            read -r _pv < "$_ps" 2>/dev/null
            _n=$(_norm_temp2 "$_pv" "$_rt_ref") || continue
            if [ -n "$_n" ]; then _best="$_n"; _best_pri=1; break; fi
        done
    fi

    # 4) 合理性兜底：4.2℃ / 3.6℃ 这种「个位数」读数，基本是某平台直接给 ℃
    #    被当成 0.1℃（_norm_temp2 的参照判断偶发失效时兜底）。
    #    ★ v2.9.6：不再只依赖 $BAT/temp 作参照——这台机器上 BAT/temp 本身也可能
    #    是同一套错单位，参照失效时会把 42 原样留下。充电中（电流 >300mA）电池
    #    不可能只有 4℃，所以「10~70 且正在充电」直接按 ℃ 处理。
    if [ -n "$_best" ] && [ "$_best" -ge 10 ] && [ "$_best" -lt 70 ]; then
        _rt_chg=0
        _rt_st=""
        read -r _rt_st < "$BAT/status" 2>/dev/null
        case "$_rt_st" in Charging|Full) _rt_chg=1 ;; esac
        _rt_cur=""
        read -r _rt_cur < "$BAT/current_now" 2>/dev/null
        case "$_rt_cur" in ''|*[!0-9-]*) _rt_cur=0 ;; esac
        [ "$_rt_cur" -lt 0 ] && _rt_cur=$(( -_rt_cur ))
        # current_now 的单位是 µA；300mA = 300000µA，不能拿 300 直接比较。
        [ "$_rt_cur" -gt 300000 ] && _rt_chg=1
        if [ "$_rt_chg" = "1" ]; then
            _best=$(( _best * 10 ))
        elif [ -n "$_rt_ref" ] && [ "$_rt_ref" -gt 150 ] && [ $(( _rt_ref - _best )) -gt 100 ]; then
            _best=$(( _best * 10 ))
        fi
    fi

    # 5) 温度伪装开着时：如果所有电池传感器都被改写，扫到的就是伪装值。
    #    tpspoof 的 real 文件记了伪装前的电池温度（batt|<0.1℃>），
    #    读数贴着伪目标、而原始值明显更高时，用原始值兜底。
    if [ -n "$_best" ] && [ "$(state_get EXT_TPOFF_ACTIVE 2>/dev/null)" = "1" ]; then
        _tp_st="${TP_ST:-/data/adb/iqoo_gt.tpspoof.st}"
        _tp_rc="${TP_REAL_FILE:-${MODDIR:-/data/adb/modules/iqoo_gt}/ext/run/real}"
        _tg=$(sed -n 's/^BATT=[^|]*|\([0-9][0-9]*\)|.*/\1/p' "$_tp_st" 2>/dev/null | head -n1)
        _rc=$(awk -F'|' '$1=="batt"{print $2; exit}' "$_tp_rc" 2>/dev/null)
        case "$_tg" in ''|*[!0-9]*) _tg="" ;; *) _tg=$(( _tg * 10 )) ;; esac
        case "$_rc" in ''|*[!0-9]*) _rc="" ;; esac
        if [ -n "$_tg" ] && [ -n "$_rc" ]; then
            _dd=$(( _best - _tg )); [ "$_dd" -lt 0 ] && _dd=$(( -_dd ))
            if [ "$_dd" -le 10 ] && [ "$_rc" -gt $(( _best + 30 )) ] && [ "$_rc" -le 1200 ]; then
                _best=$_rc
            fi
        fi
    fi

    echo "$_best"
}

# 统计本模块残留的温度 bind mount 数量（不碰系统自带挂载）
# 只认挂载源在 /data/adb/iqoo_gt.tpfs 下的条目；旧版/异常退出留下的也能数出来。
spoof_mount_count() {
    _smfs=${TP_FS:-/data/adb/iqoo_gt.tpfs}
    # ★ v3.9.0：WebUI 的 status 不再扫 /proc/*/mountinfo（几百个进程时单次
    #   0.2~0.5 秒，是首屏慢的主要来源之一）。这里只数「当前进程 + PID 1」
    #   两个必然能看到的 namespace，再补上模块自己的挂载记录。
    #   真正卸载时的全进程扫描仍在 tpspoof.sh 的 restore_all 里，关伪装不受影响。
    _smc=0
    _smseen=""
    for _smf in /proc/self/mounts /proc/1/mounts; do
        [ -r "$_smf" ] || continue
        while read -r _sms _smt _smrest; do
            case "$_sms" in
                "$_smfs"/*)
                    # 同一个挂载会同时出现在 /proc/self 和 /proc/1；不去重会把
                    # 1 处残留报成 2 处，首页提示跟着错。
                    case " $_smseen " in
                        *" $_smt "*) ;;
                        *) _smseen="$_smseen $_smt" ;;
                    esac ;;
            esac
        done < "$_smf"
    done
    for _smt in $_smseen; do _smc=$((_smc + 1)); done
    # 有记录但当前命名空间看不到，也算残留（可能挂在 init/子进程 ns）
    if [ -f "${MODDIR:-/data/adb/modules/iqoo_gt}/ext/run/mounted" ]; then
        while IFS='|' read -r _smp _smsrc; do
            [ -n "$_smp" ] || continue
            case " $_smseen " in *" $_smp "*) continue ;; esac
            _smc=$((_smc + 1))
        done < "${MODDIR:-/data/adb/modules/iqoo_gt}/ext/run/mounted"
    fi
    case "$_smc" in ''|*[!0-9]*) _smc=0 ;; esac
    echo "$_smc"
}

# 卸载失败后的兼容模式标记：伪装源已经被改成真实温度。
spoof_passthrough() {
    [ -f "${MODDIR:-/data/adb/modules/iqoo_gt}/ext/run/passthrough" ] && echo 1 || echo 0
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

# ============================================================
#  状态快照（v2.4）
# ------------------------------------------------------------
#  目的：把「WebUI 每 0.5 秒 fork 一个 sh 跑 ctl.sh status」换成
#        「daemon 每 0.5 秒把状态写进一个 JSON 文件，WebUI 只 cat 它」。
#
#  设计要点：
#   1) 只做 read + printf，不 fork 任何外部命令（日期用 shell 内建不了，
#      所以时间戳由调用方传入，避免每拍一次 date）。
#   2) 先写 .tmp 再 mv（rename 是原子的），读取方永远拿到完整 JSON，
#      不会读到写了一半的内容。
#   3) 字段与 ctl.sh status 完全一致（前端不用改解析逻辑），
#      额外多一个 "snap":1 和 "ts" 方便判断新鲜度。
#   4) 失败（没有权限、目录只读）时静默返回，不影响控制逻辑。
#
#  用法：snapshot_write <unix_ts>
#     依赖全局：MODE MODE_NAME DIRECT DM（daemon 主循环维护）
#     不调用任何会 fork 的函数（$(cmd) 也会 fork 子 shell）。
#
#  ★ 只写「每 1 秒会变」的读数。
#    像 effTUp / effPwrCap / upper / fanOk 这类慢变元数据不放进快照，
#    它们继续由 ctl.sh status 提供，但前端把那种调用的频率从
#    0.5 秒降到 30 秒（降 60 倍），面板需要时再立即查一次。
#    这样既保住了正确性，又把最重的开销压下去。
# ============================================================
snapshot_write() {
    # 内部变量统一加 _sw_ 前缀：
    #   daemon 主循环里已经有 _vm / _ts 等短名字，虽然它们每次都会重新赋值、
    #   理论上是安全的，但共享同名变量在这种长脚本里迟早出问题，加前缀一劳永逸。
    _sw_ts=${1:-0}
    _sw_tmp="$SNAP.tmp"

    # 电池/充电口读数：全部用 shell 内建 read，零 fork
    _sw_soc=""; _sw_tb=""; _sw_vb=""; _sw_ib=""; _sw_st=""; _sw_ub=""; _sw_ui=""; _sw_uon=""
    read -r _sw_soc < "$BAT/capacity"    2>/dev/null
    read -r _sw_tb  < "$BAT/temp"        2>/dev/null
    # 与 read_all 同一套单位修正：小值按 ℃ 处理（见 read_all 注释）
    case "$_sw_tb" in ''|*[!0-9]*) ;; *) [ "$_sw_tb" -gt 0 ] && [ "$_sw_tb" -lt 100 ] && _sw_tb=$(( _sw_tb * 10 )) ;; esac
    read -r _sw_vb  < "$BAT/voltage_now" 2>/dev/null
    read -r _sw_ib  < "$BAT/current_now" 2>/dev/null
    read -r _sw_st  < "$BAT/status"      2>/dev/null
    read -r _sw_ub  < "$USB/voltage_now" 2>/dev/null
    read -r _sw_ui  < "$USB/current_now" 2>/dev/null
    read -r _sw_uon < "$USB/online"      2>/dev/null

    # 单位换算：微伏→毫伏、微安→毫安，与 read_all 保持一致
    _sw_vm=$(( ${_sw_vb:-0} / 1000 ))
    _sw_im=$(( ${_sw_ib:-0} / 1000 )); [ "$_sw_im" -lt 0 ] && _sw_im=$(( -_sw_im ))
    _sw_uim=$(( ${_sw_ui:-0} / 1000 ))

    # ★ 功率口径（与前端 chgPower 对齐）：
    #   pwin = 充电口电压×电流 —— 真正灌进电池的充电功率
    #   pw   = 电池侧电压×电流 —— 含屏幕/CPU 负载的整机功率
    #   两个都写出去，让前端自己按需选，不在后端做取舍。
    _sw_pw=$(( _sw_vm * _sw_im / 1000000 ))
    _sw_pwin=$(( $(( ${_sw_ub:-0} / 1000 )) * _sw_uim / 1000000 ))

    # 温度：0.1℃ → "38.5" 文本
    _sw_tbv=${_sw_tb:-0}
    _sw_sgn=""
    [ "$_sw_tbv" -lt 0 ] && { _sw_sgn="-"; _sw_tbv=$(( -_sw_tbv )); }
    _sw_tempid="${_sw_sgn}${_sw_tbv}"
    _sw_tempc="${_sw_sgn}$(( _sw_tbv / 10 )).$(( _sw_tbv % 10 ))"

    # ★ v3.9.0：快照也带 realTemp。旧版真实温度只在完整 status 里更新，
    #   温度面板每 5 秒刷新时仍可能看到 10~30 秒前的旧值。
    _sw_rt=$_sw_tb
    if [ "${TEMP_REAL:-0}" = "1" ]; then
        case "${TB:-}" in ''|*[!0-9]*) _sw_rt="";; *) _sw_rt=$TB;; esac
    fi

    printf '{"ok":1,"snap":1,"ts":%s,"mode":%s,"modeName":"%s","temp":%s,"tempC":%s,"realTemp":%s,"soc":%s,"vbat":%s,"ibat":%s,"pw":%s,"pwin":%s,"usbOnline":%s,"direct":%s,"daemon":%s,"status":"%s","socLimit":%s,"socHold":%s}' \
        "$_sw_ts" "${MODE:-4}" "${MODE_NAME:-交给手机}" \
        "$_sw_tempid" "$_sw_tempc" "${_sw_rt:-0}" \
        "${_sw_soc:-0}" "$_sw_vm" "$_sw_im" "$_sw_pw" "$_sw_pwin" "${_sw_uon:-0}" \
        "${DIRECT:-0}" "${DM:-0}" "${_sw_st:-Unknown}" \
        "${SOC_LIM:-0}" "${SOC_HOLD:-0}" \
        > "$_sw_tmp" 2>/dev/null && mv -f "$_sw_tmp" "$SNAP" 2>/dev/null
    return 0
}

# ---------------- 精简版一次性迁移：温度线合并 ----------------
# 旧版温度线是「每档一套 + 亮屏/熄屏各一套」：低温 LOW_T_*、极速 EXT_T_*、
# 自控 CUS_T_*、均衡 BAL_T_*，每个还带 _ON / _OFF。
# 精简版只保留 EXT_T_UP / EXT_T_DOWN 一条全局线，所有档位共用。
# 老用户改过的是 CUS_T_*（温度保护页写的就是它），这里搬一次过来，只跑一次。
if [ "$(state_get LITE_TMIG)" != "1" ]; then
    _lt_cu=$(conf_get CUS_T_UP 400)
    _lt_cd=$(conf_get CUS_T_DOWN 380)
    _lt_eu=$(conf_get EXT_T_UP 450)
    _lt_ed=$(conf_get EXT_T_DOWN 420)
    if [ "$_lt_cu" != "400" ] && [ "$_lt_eu" = "450" ]; then
        case "$_lt_cu" in ''|*[!0-9]*) ;; *) conf_set EXT_T_UP "$_lt_cu" ;; esac
        case "$_lt_cd" in ''|*[!0-9]*) ;; *) [ "$_lt_cd" != "380" ] && conf_set EXT_T_DOWN "$_lt_cd" ;; esac
        log "精简版迁移：停充线 $_lt_cu / 起充线 $_lt_cd 已合并为全局温度线"
    fi
    # 硬停线必须高于停充线，否则停充线永远轮不到
    _lt_hu=$(conf_get HARD_T 470)
    _lt_eu2=$(conf_get EXT_T_UP 450)
    case "$_lt_hu" in ''|*[!0-9]*) _lt_hu=470 ;; esac
    case "$_lt_eu2" in ''|*[!0-9]*) _lt_eu2=450 ;; esac
    if [ "$_lt_hu" -le "$_lt_eu2" ]; then
        conf_set HARD_T "$(( _lt_eu2 + 20 ))"
        log "精简版迁移：硬停线 $_lt_hu 低于停充线 $_lt_eu2，已抬到 $(( _lt_eu2 + 20 ))"
    fi
    state_set LITE_TMIG 1
fi

# ---------------- 精简版一次性迁移：电流封顶按机型放宽 ----------------
# 通用骁龙档（qcom.conf）给了 MAX_FCC=8000，vivo 的 120W/200W 机型会被压到
# 8A×8.4V≈67W，档位怎么调都上不去。这里按 modelgear 的机型建议值抬一次。
# 只在「值正好是 8000」时改（说明是平台默认，不是用户自己填的）。
if [ "$(state_get LITE_FCCMIG)" != "1" ]; then
    _lf_mx=$(conf_get MAX_FCC 17600)
    case "$_lf_mx" in ''|*[!0-9]*) _lf_mx=0 ;; esac
    if [ "$_lf_mx" = "8000" ] && [ -f "${MODDIR:-/data/adb/modules/iqoo_gt}/ext/modelgear.sh" ]; then
        _lf_row=$(sh "${MODDIR:-/data/adb/modules/iqoo_gt}/ext/modelgear.sh" detect 2>/dev/null)
        _lf_ma=$(printf '%s' "$_lf_row" | cut -d'|' -f4)
        case "$_lf_ma" in ''|*[!0-9]*) _lf_ma=0 ;; esac
        if [ "$_lf_ma" -gt "$_lf_mx" ] && [ "$_lf_ma" -le "${CUR_HARD_MA:-56000}" ]; then
            conf_set MAX_FCC "$_lf_ma"
            log "电流上限 $_lf_mx → $_lf_ma（按机型建议值放宽，原值是平台默认）"
        fi
    fi
    state_set LITE_FCCMIG 1
fi

# ---------------- 精简版一次性迁移：纠正被误选的 usb 输入限流节点 ----------------
# v5.0.4 之前 pwrprobe 在 Neo8 这类机型上会选中
# /sys/class/power_supply/usb/input_current_limit —— 那是「输入限流」，
# 写它只会让充电更慢（实测写 30000mA 回读还是 2000mA），不是电池充电电流。
# 有 DCHG_FCC 的机型直接改回 pmic-votable/DCHG_FCC/force_val（单位 mA）。
if [ "$(state_get LITE_NODEMIG)" != "1" ]; then
    if [ -s "$NODES" ] && [ -d /sys/kernel/debug/pmic-votable/DCHG_FCC ]; then
        if grep -q '^PWR=/sys/class/power_supply/usb/' "$NODES" 2>/dev/null; then
            _nm_tmp="$NODES.nmtmp"
            grep -v '^PWR=\|^PWR_UNIT=' "$NODES" > "$_nm_tmp" 2>/dev/null
            printf 'PWR=/sys/kernel/debug/pmic-votable/DCHG_FCC/force_val\nPWR_UNIT=ma\n' >> "$_nm_tmp"
            mv -f "$_nm_tmp" "$NODES" 2>/dev/null
            rm -f /data/adb/vfcs9run/pwr.cache 2>/dev/null
            load_nodes 2>/dev/null
            log "节点迁移：PWR 从 usb/input_current_limit 改回 DCHG_FCC/force_val（mA）"
        fi
    fi
    state_set LITE_NODEMIG 1
fi
