#!/system/bin/sh
# ============================================================
#  Vivo iQOO充电管理、温度伪装 —— 平台检测库（platform detection）
#  作者：雪花
#
#  设计目标：**不针对任何单一机型**
#  本模块面向所有 Android 机型，安装与运行时按下面顺序探测：
#     1) SoC 厂商 / 平台代号（高通 / 天玑 / 三星 / 麒麟 / 紫光 / 未知）
#     2) 机型（厂商 / 品牌 / 型号 / device），仅用于「选择预设 + 界面显示」
#     3) 实际节点可用性（真正决定功能是否可用，探测不到就干净降级）
#  ★ 关键原则：任何一项探测失败都必须**降级继续**，绝不中止安装或运行。
#    机型未知 ≠ 不能用；节点未知 ≠ 不能用（通用 power_supply 仍然存在）。
#
#  用法（在其它脚本里）：
#     . "$MODDIR/profiles/detect.sh"
#     detect_platform          # → 设置 PLAT / PLAT_NAME / SOC_MODEL / BRAND / MODEL / DEVICE
#     apply_profile            # → 按 PLAT 把 profiles/<plat>.conf 里的键写进 CONF（只填空缺）
#
#  输出变量：
#    PLAT        qcom | mtk | exynos | kirin | unisoc | unknown
#    PLAT_NAME   人类可读平台名（高通骁龙 / 联发科天玑 / …）
#    SOC_MODEL   SoC 型号串（如 SM8850 / MT6989 / 空）
#    BRAND       厂商（vivo / xiaomi / OPPO / …）
#    MODEL       型号（如 V2505A）
#    DEVICE      设备代号（如 PD2505）
# ============================================================

# ---------------- 小工具 ----------------
_gp() { getprop "$1" 2>/dev/null; }

# 取第一个非空值
_first_nonempty() {
    for _v in "$@"; do
        [ -n "$_v" ] && { echo "$_v"; return 0; }
    done
    echo ""
}

# ============================================================
#  1) 平台检测
# ============================================================
# 优先级说明（从可靠到不可靠）：
#   a. ro.soc.manufacturer —— Android 12+ 上多数机型的标准字段，值域稳定
#      （Qualcomm / MediaTek / Samsung / Google / HiSilicon / Unisoc / Spreadtrum）
#   b. ro.hardware / ro.board.platform —— 平台代号，高通为 sm8xxx/qcom/canoe 等，
#      天玑为 mt6xxx/mt8xxx，三星为 exynosXXX，麒麟为 kirinXXX
#   c. /sys/class/thermal 里是否存在 mtkts* 热区 —— 天玑强特征
#   d. 全失败 → unknown（仍然继续安装，用通用配置）
detect_soc_vendor() {
    _m=$(_gp ro.soc.manufacturer)
    case "$_m" in
        Qualcomm|QTI|qualcomm|qti) echo "qcom"; return 0 ;;
        MediaTek|mediatek|MTK|mtk) echo "mtk";  return 0 ;;
        Samsung|samsung|Exynos|exynos) echo "exynos"; return 0 ;;
        HiSilicon|hisilicon|Hi3660|Kirin|kirin) echo "kirin"; return 0 ;;
        Unisoc|unisoc|Spreadtrum|spreadtrum) echo "unisoc"; return 0 ;;
    esac

    # b. 平台代号关键字
    _p="$(_gp ro.board.platform)"; _h="$(_gp ro.hardware)"; _c="$(_gp ro.hardware.chipname)"
    _blob="$_p $_h $_c"
    case "$_blob" in
        *mt[0-9]*|*MT[0-9]*) echo "mtk"; return 0 ;;
        # 高通：SM/MSM 系列 + 已公开的平台代号（按整词/数字后缀匹配，避免误判）
        *sm[0-9]*|*SM[0-9]*|*msm[0-9]*|*MSM[0-9]*|*sdm[0-9]*|\
        *qcom*|*QCOM*|\
        *canoe*|*kalama*|*taro*|*pineapple*|*blair*|*crow*|*vienna*|\
        *sun[0-9]*|*parrot*|*moon*|*kapok*|*tuna*|*waipio*|*lahaina*|\
        *holi*|*alor*|*lito*|*shima*|*yupik*|*capsule*)
            echo "qcom"; return 0 ;;
        *exynos*|*Exynos*|*universal*) echo "exynos"; return 0 ;;
        *kirin*|*Kirin*|*hi3[0-9]*) echo "kirin"; return 0 ;;
        *ums[0-9]*|*sc[0-9]*|*spreadtrum*) echo "unisoc"; return 0 ;;
    esac

    # c. 热区特征：天玑平台的 thermal_zone type 普遍带 mtkts 前缀
    for _z in /sys/class/thermal/thermal_zone*/type; do
        [ -r "$_z" ] || continue
        _t=""; read -r _t < "$_z" 2>/dev/null
        case "$_t" in
            *mtkts*|*mtk_wifi*|*mtk_cpu*) echo "mtk"; return 0 ;;
        esac
    done

    echo "unknown"
}

# 人类可读平台名
plat_display_name() {
    case "$1" in
        qcom)    echo "高通骁龙" ;;
        mtk)     echo "联发科天玑" ;;
        exynos)  echo "三星 Exynos" ;;
        kirin)   echo "华为麒麟" ;;
        unisoc)  echo "紫光展锐" ;;
        *)       echo "未知平台（通用模式）" ;;
    esac
}

# SoC 型号（尽量给个能认的串）
detect_soc_model() {
    _s="$(_gp ro.soc.model)"
    [ -n "$_s" ] || _s="$(_gp ro.board.platform)"
    [ -n "$_s" ] || _s="$(_gp ro.hardware.chipname)"
    echo "$_s"
}

# ============================================================
#  2) 一次性探测入口
# ============================================================
detect_platform() {
    PLAT=$(detect_soc_vendor)
    PLAT_NAME=$(plat_display_name "$PLAT")
    SOC_MODEL=$(detect_soc_model)

    BRAND=$(_first_nonempty "$(_gp ro.product.manufacturer)" "$(_gp ro.product.brand)" "unknown")
    MODEL=$(_first_nonempty "$(_gp ro.product.model)" "$(_gp ro.product.vendor.model)" "unknown")
    DEVICE=$(_first_nonempty "$(_gp ro.product.device)" "$(_gp ro.product.vendor.device)" "unknown")

    # 统一小写品牌便于匹配
    BRAND_LC=$(echo "$BRAND" | tr 'A-Z' 'a-z')
    VENDOR=$(detect_vendor "$BRAND_LC")
    VENDOR_NAME=$(vendor_display_name "$VENDOR")

    export PLAT PLAT_NAME SOC_MODEL BRAND BRAND_LC MODEL DEVICE VENDOR VENDOR_NAME
}

# ============================================================
#  2.1) 厂商档（决定用哪套节点映射和品牌默认值）
# ============================================================
#  平台（SoC）和厂商是两件事：小米既有骁龙也有天玑，充电节点写法完全不同。
#  这里只做归类，不改任何节点；具体节点在 lib.sh 里按「存在且可写」再确认。
detect_vendor() {
    case "$1" in
        *xiaomi*|*redmi*|*poco*)        echo "xiaomi" ;;
        *vivo*|*iqoo*)                  echo "vivo" ;;
        *oppo*|*oneplus*|*realme*|*oplus*) echo "oplus" ;;
        *huawei*|*honor*)               echo "huawei" ;;
        *samsung*)                      echo "samsung" ;;
        *)                              echo "other" ;;
    esac
}

vendor_display_name() {
    case "$1" in
        xiaomi)  echo "小米 / Redmi / POCO" ;;
        vivo)    echo "vivo / iQOO" ;;
        oplus)   echo "OPPO / 一加 / realme" ;;
        huawei)  echo "华为 / 荣耀" ;;
        samsung) echo "三星" ;;
        *)       echo "通用" ;;
    esac
}

# ============================================================
#  3) 节点可用性探测（真正决定功能开关）
# ============================================================
# 这些探测结果写进 state，供 UI 显示「本机支持情况」，也让守护知道该不该启用某功能。
# 全部返回 0/1，绝不报错退出。
probe_nodes() {
    # 标准 power_supply 电池节点（全 Android 通用）
    if [ -r "/sys/class/power_supply/battery/capacity" ]; then echo "BAT=1"; else echo "BAT=0"; fi

    # vivo 系私有：pmic-votable（KEEP_CHG_SOC / DCHG_FCC）
    # 只探测 lib.sh 实际会用的路径（默认 debugfs，或 nodes 文件里的 VOT）；
    # debugfs 常常没挂载，探测前先尝试挂一次，否则 vivo 机会被误报 VOT=0
    _vot=$(sed -n 's/^VOT=//p' /data/adb/iqoo_gt.nodes 2>/dev/null | head -n1)
    [ -n "$_vot" ] || _vot=/sys/kernel/debug/pmic-votable
    case "$_vot" in
        /sys/kernel/debug*)
            grep -q " /sys/kernel/debug " /proc/mounts 2>/dev/null || \
                mount -t debugfs none /sys/kernel/debug 2>/dev/null ;;
    esac
    [ -d "$_vot" ] && echo "VOT=1" || echo "VOT=0"
    [ -d "$_vot/DCHG_FCC" ] && echo "DCHG=1" || echo "DCHG=0"
    [ -d "$_vot/KEEP_CHG_SOC" ] && echo "KEEPSOC=1" || echo "KEEPSOC=0"

    # vivo 系私有：cms_class（电池真温/电流）
    [ -d "/sys/class/cms_class" ] && echo "CMS=1" || echo "CMS=0"

    # vivo 系私有：vfcs_class（快充状态）
    [ -d "/sys/class/vfcs_class" ] && echo "VFCS=1" || echo "VFCS=0"

    # 标准充电电流限制（多数非 vivo 机型走这里）
    _cc="0"
    for _n in /sys/class/power_supply/battery/constant_charge_current_max \
              /sys/class/power_supply/battery/current_max \
              /sys/class/power_supply/battery/charge_control_limit_max; do
        [ -w "$_n" ] && { _cc="1"; break; }
    done
    echo "CCL=$_cc"

    # 标准充电截止（部分机型）
    _ccv="0"
    for _n in /sys/class/power_supply/battery/charge_control_end_threshold \
              /sys/class/power_supply/battery/voltage_max_design; do
        [ -w "$_n" ] && { _ccv="1"; break; }
    done
    echo "CUT=$_ccv"

    # 输入电流限制（USB/DC）
    _icl="0"
    for _n in /sys/class/power_supply/usb/current_max /sys/class/power_supply/usb/input_current_limit; do
        [ -w "$_n" ] && { _icl="1"; break; }
    done
    echo "ICL=$_icl"

    # 冷却设备（风扇/温控）
    _cd=0
    for _c in /sys/class/thermal/cooling_device*; do [ -d "$_c" ] && { _cd=1; break; }; done
    echo "COOL=$_cd"

    # 停充通道（小米/MTK 常用 input_suspend；没有时为空）
    _cs=0
    for _n in /sys/class/power_supply/battery/input_suspend \
              /sys/class/power_supply/usb/input_suspend; do
        [ -w "$_n" ] && { _cs=1; break; }
    done
    echo "CHGSTOP=$_cs"

    # thermal_zone 数量
    _tz=0
    for _z in /sys/class/thermal/thermal_zone*; do [ -d "$_z" ] && _tz=$((_tz+1)); done
    echo "TZ=$_tz"
}

# 把 probe_nodes 的结果写入 state（key=value 逐行）
probe_to_state() {
    [ -n "$STATE" ] || return 0
    probe_nodes >> "$STATE"
}

# ============================================================
#  4) 按平台应用配置档
# ============================================================
# 逻辑：
#   <PLAT>.conf = 平台默认值（差异项）
#   common.conf = 公共基线（平台档未提到的键才用这里的值）
#   合并顺序：先读平台档，再读 common，**平台档优先**（不能被 common 盖掉）。
#
# 写 CONF 的规则（真正的"保护用户"）：
#   1) CONF 里没有这个键        → 写入平台默认值
#   2) CONF 里已有，且值 == 平台默认值 → 保持（等于没改）
#   3) CONF 里已有，值 != 平台默认值   → 视为用户改过 → 保留不动
#      ★ 例外：若该键在 $CONF.snapshot 里记录的"上次写入的默认值"与当前 CONF 值相同，
#        说明用户没动过、只是平台默认值变了（如换平台/升级档位），此时更新为新默认值。
#
# 用法：
#   MODDIR=/path/to/module CONF=/data/adb/iqoo_gt.conf
#   . "$MODDIR/profiles/detect.sh"
#   detect_platform
#   apply_profile            # 自动按 PLAT 选文件
#   apply_profile mtk        # 强制用某个平台档
apply_profile() {
    _force="$1"
    [ -n "$_force" ] && PLAT="$_force"
    [ -n "$PLAT" ] || PLAT=unknown

    _pdir="${MODDIR:-${0%/*}}/profiles"
    _common="$_pdir/common.conf"
    _platf="$_pdir/$PLAT.conf"
    _brandf=""
    # 厂商档：只有小米单独成档（节点写法和 vivo 完全不同），其余走平台档 + 通用档
    [ -n "$VENDOR" ] && [ -f "$_pdir/brand-$VENDOR.conf" ] && _brandf="$_pdir/brand-$VENDOR.conf"

    # 未知平台 → 用 unisoc.conf（最保守的一套）
    case "$PLAT" in
        qcom|mtk|exynos|kirin|unisoc) ;;
        *) [ -f "$_pdir/unisoc.conf" ] && _platf="$_pdir/unisoc.conf" ;;
    esac
    # 平台档缺失 → 只用 common
    [ -f "$_platf" ] || _platf=""

    [ -n "$CONF" ] || { echo "apply_profile: CONF 未设置" >&2; return 1; }
    touch "$CONF" 2>/dev/null

    _SNAP="$CONF.snapshot"      # 记录"上次我们写入的默认值"
    touch "$_SNAP" 2>/dev/null

    _added=0
    _kept=0
    _updated=0

    # ---- 生成合并后的平台默认值表（平台档优先，common 补齐）----
    # 合并表放在 CONF 同目录，保证 sed -i / 重命名的原子性。
    # 若该目录不可写（沙箱 / 只读挂载），退回 $TMPDIR，再不行就跳过合并，绝不因此让安装失败。
    _mdir="$(dirname "$CONF")"
    [ -d "$_mdir" ] && [ -w "$_mdir" ] || _mdir="${TMPDIR:-/tmp}"
    _merged="$_mdir/.iqoogt_merged.$$"
    if ! (: > "$_merged") 2>/dev/null; then
        _merged="$_mdir/iqoogt_merged.$$"
        if ! (: > "$_merged") 2>/dev/null; then
            _merged=""
        fi
    fi
    if [ -n "$_merged" ]; then
        # 顺序：厂商档 → 平台档 → 通用档；先出现的优先（厂商档最贴近这台机器）
        for _f in "$_brandf" "$_platf" "$_common"; do
            [ -f "$_f" ] || continue
            while IFS= read -r _line || [ -n "$_line" ]; do
                case "$_line" in ''|'#'*) continue ;; esac
                case "$_line" in *=*) ;; *) continue ;; esac
                _k=${_line%%=*}
                case "$_k" in ''|*[!A-Z0-9_]*) continue ;; esac
                # 已在合并表里（即平台档已定义）→ 跳过 common 的同名键
                grep -q "^$_k=" "$_merged" 2>/dev/null && continue
                echo "$_line" >> "$_merged"
            done < "$_f"
        done
    fi

    # ---- 逐键比对写入 ----
    while IFS= read -r _line; do
        _k=${_line%%=*}
        _def=${_line#*=}
        _cur=$(sed -n "s/^$_k=//p" "$CONF" 2>/dev/null | head -n1)

        if [ -z "$_cur" ]; then
            # 1) 键不存在（注意：空值也算"未设置"，会被默认值填上；这是期望行为）
            echo "$_line" >> "$CONF"
            _added=$((_added + 1))
            sed -i "/^$_k=/d" "$_SNAP" 2>/dev/null
            echo "$_line" >> "$_SNAP"
        elif [ "$_cur" = "$_def" ]; then
            # 2) 值与默认值一致 → 无需改动
            sed -i "/^$_k=/d" "$_SNAP" 2>/dev/null
            echo "$_line" >> "$_SNAP"
        else
            # 3) 值与默认值不同 → 判断是"用户改的"还是"旧默认值"
            _old=$(sed -n "s/^$_k=//p" "$_SNAP" 2>/dev/null | head -n1)
            if [ -n "$_old" ] && [ "$_old" = "$_cur" ]; then
                # 用户没动过，只是平台默认值变了 → 更新为新默认值
                sed -i "/^$_k=/d" "$CONF" 2>/dev/null
                echo "$_line" >> "$CONF"
                sed -i "/^$_k=/d" "$_SNAP" 2>/dev/null
                echo "$_line" >> "$_SNAP"
                _updated=$((_updated + 1))
            else
                # 真的被用户改过 → 保留用户值，快照也保持"用户值"以外不覆盖
                _kept=$((_kept + 1))
            fi
        fi
    done < "$_merged"
    rm -f "$_merged" 2>/dev/null

    # 记录平台信息到 state（UI 显示用）
    # ★ 先删同名旧键再写，避免反复安装导致 state 里堆积重复项
    if [ -n "$STATE" ]; then
        _pbase=""
        [ -n "$_platf" ] && _pbase=$(basename "$_platf" .conf)
        [ -n "$_pbase" ] || _pbase="common"
        for _pk in PLAT PLAT_NAME SOC_MODEL BRAND MODEL DEVICE VENDOR VENDOR_NAME PROFILE \
                   PROFILE_ADDED PROFILE_UPDATED PROFILE_KEPT; do
            sed -i "/^$_pk=/d" "$STATE" 2>/dev/null
        done
        {
            echo "PLAT=$PLAT"
            echo "PLAT_NAME=$PLAT_NAME"
            echo "SOC_MODEL=$SOC_MODEL"
            echo "BRAND=$BRAND"
            echo "MODEL=$MODEL"
            echo "DEVICE=$DEVICE"
            echo "VENDOR=${VENDOR:-other}"
            echo "VENDOR_NAME=${VENDOR_NAME:-通用}"
            echo "PROFILE=$_pbase"
            echo "PROFILE_ADDED=$_added"
            echo "PROFILE_UPDATED=$_updated"
            echo "PROFILE_KEPT=$_kept"
        } >> "$STATE" 2>/dev/null
    fi
    return 0
}

# ============================================================
#  5) 平台信息汇总串（安装时 ui_print / 网页显示用）
# ============================================================
platform_summary() {
    echo "平台: ${PLAT_NAME:-未知} (${SOC_MODEL:-N/A})"
    echo "机型: ${BRAND:-?} ${MODEL:-?} (${DEVICE:-?})"
    echo "厂商档: ${VENDOR_NAME:-通用}"
    echo "配置档: ${PLAT:-unknown}"
}
