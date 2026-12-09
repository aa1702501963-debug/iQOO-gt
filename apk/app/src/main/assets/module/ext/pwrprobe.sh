#!/system/bin/sh
# ============================================================
#  pwrprobe.sh —— 充电节点自动探测（v2.7 新增）
# ------------------------------------------------------------
#  思路借鉴「满血充电 9」的 adapt_probe.sh：
#    不预设哪个节点能写，而是逐个真写一次、回读比对，
#    哪个能改就锁定哪个。这样换机型不用改代码。
#
#  与 adapt_probe 的区别：
#    · 不写「原值 90%」这种危险值，只做「写原值本身」的幂等探测
#      （写原值一定合法，不会触发内核范围校验，也不会改变实际状态）
#    · 不做充电电流 A/B 实测（那需要插着充电器等很久），
#      只确认「节点接受写入」，把实际效果交给用户观察
#    · 结果缓存到 $PWR_CACHE，不每次重新扫
#
#  用法：
#    pwrprobe.sh scan      重新扫描并缓存
#    pwrprobe.sh get       输出当前选中的节点（path|unit|cur_ma）
#    pwrprobe.sh set <mA>  向选中节点写入电流（mA）
#    pwrprobe.sh restore   还原成原值
# ============================================================

RUN=${TP_RUN:-/data/adb/vfcs9run}
CACHE=$RUN/pwr.cache
ORIGF=$RUN/pwr.orig
mkdir -p "$RUN" 2>/dev/null

rd() { [ -r "$1" ] && cat "$1" 2>/dev/null | tr -d ' \r\n'; }
is_num() { case "$1" in ''|*[!0-9-]*) return 1 ;; *) return 0 ;; esac; }

# 单位判断：值 >= 100000 认为是 µA，否则 mA
unit_of() {
    if [ "$1" -ge 100000 ]; then echo uA; else echo mA; fi
}

# 写一个值并回读确认
#   $1 = 节点  $2 = 要写的值
try_write() {
    _tp=$1; _tv=$2
    [ -n "$_tp" ] && [ -n "$_tv" ] || return 1
    printf '%s\n' "$_tv" > "$_tp" 2>/dev/null || return 1
    _tb=$(rd "$_tp")
    [ "$_tb" = "$_tv" ] || return 1
    # 立刻还原（写原值本身，等于没改）
    return 0
}

# 候选节点（按优先级）
CANDS="
/sys/kernel/debug/pmic-votable/DCHG_FCC/force_val
/sys/class/power_supply/battery/constant_charge_current_max
/sys/class/power_supply/battery/constant_charge_current
/sys/class/power_supply/battery/charge_control_limit
/sys/class/cms_class/constant_charge_current_max
/sys/class/cms_class/fastchg_current_max
/sys/class/cms_class/fchg_curr_max_ma
/sys/class/cms_class/fchg_fcc_ma
/sys/class/cms_class/input_current_max
/sys/class/cms_class/adapter_power_max
/sys/class/vfcs_class/fchg_fcc_ma
/sys/class/power_supply/bms/constant_charge_current_max
/sys/class/qcom-battery/constant_charge_current_max
/sys/class/power_supply/primary_chg/constant_charge_current
/sys/class/power_supply/mtk_battery/constant_charge_current
/sys/class/power_supply/charger/current_max
/sys/class/oplus_chg/battery/constant_charge_current_max
/sys/class/xm_power/charger/charge_interface/ichg_limit
"

do_scan() {
    # votable 节点在 debugfs 里，没挂载时 /sys/kernel/debug/pmic-votable 根本不存在
    if [ ! -d /sys/kernel/debug/pmic-votable ]; then
        mount -t debugfs none /sys/kernel/debug 2>/dev/null
    fi
    : > "$CACHE" 2>/dev/null
    : > "$CACHE.tmp" 2>/dev/null
    _found=0

    # ---- 第一轮：固定候选表 ----
    for _p in $CANDS; do
        [ -e "$_p" ] || continue
        # vivo 的 DCHG_FCC/force_val 单位固定 mA，初始值是 0 属正常（还没接管过）。
        # 这里不做写测试：写非 0 会真的改充电电流，写 0 又测不出单位。
        # 只判 force_val 可写就用 —— force_active 缺失/只读的机型（Neo8 就可能是）
        # 光靠「两个都要可写」会把它判死，最后退到 usb/input_current_limit，
        # 那个节点只是限制输入电流，越写功率越低。
        case "$_p" in
            */pmic-votable/DCHG_FCC/force_val)
                if [ -w "$_p" ]; then
                    echo "$_p|ma|0|0" >> "$CACHE.tmp"
                    _found=1
                fi
                continue ;;
        esac
        _v=$(rd "$_p")
        is_num "$_v" || continue
        [ "$_v" -le 0 ] && continue
        # 写原值做幂等探测
        if try_write "$_p" "$_v"; then
            _u=$(unit_of "$_v")
            if [ "$_u" = "uA" ]; then _ma=$(( _v / 1000 )); else _ma=$_v; fi
            # 电流合理范围：500mA ~ 56000mA（v4.4.9 放开 30A 硬顶，200W 单电芯要 45A+）
            [ "$_ma" -lt 500 ] && continue
            [ "$_ma" -gt 56000 ] && continue
            echo "$_p|$_u|$_ma|$_v" >> "$CACHE.tmp"
            _found=$(( _found + 1 ))
        fi
    done

    # ---- 第二轮：动态扫（固定表全不中时的兜底）----
    if [ "$_found" = "0" ]; then
        for _d in /sys/class/power_supply /sys/class/cms_class /sys/class/vfcs_class /sys/class/qcom-battery; do
            [ -d "$_d" ] || continue
            for _f in "$_d"/*; do
                [ -f "$_f" ] || continue
                case "${_f##*/}" in
                    *current*max*|*curr*max*|*fcc*|*constant_charge*) ;;
                    *) continue ;;
                esac
                # 排除容量/电量类（写它们会改电量估算）
                case "${_f##*/}" in
                    *capacity*|*soc*|*health*|*temp*|*voltage*|*suspend*) continue ;;
                esac
                _v=$(rd "$_f")
                is_num "$_v" || continue
                [ "$_v" -le 0 ] && continue
                if try_write "$_f" "$_v"; then
                    _u=$(unit_of "$_v")
                    if [ "$_u" = "uA" ]; then _ma=$(( _v / 1000 )); else _ma=$_v; fi
                    [ "$_ma" -lt 500 ] && continue
                    [ "$_ma" -gt 56000 ] && continue
                    echo "$_f|$_u|$_ma|$_v" >> "$CACHE.tmp"
                    _found=$(( _found + 1 ))
                    [ "$_found" -ge 3 ] && break 2
                fi
            done
        done
    fi

    if [ -s "$CACHE.tmp" ]; then
        mv -f "$CACHE.tmp" "$CACHE" 2>/dev/null
        echo "找到 $_found 个可写电流节点"
        awk -F'|' '{print "  " $1 " (" $2 ", 当前 " $3 "mA)"}' "$CACHE"
    else
        rm -f "$CACHE.tmp" 2>/dev/null
        : > "$CACHE" 2>/dev/null
        echo "没有找到可写电流节点"
    fi
}

do_get() {
    [ -s "$CACHE" ] || do_scan >/dev/null 2>&1
    [ -s "$CACHE" ] || { echo "|"; return 1; }
    head -n1 "$CACHE"
}

do_set() {
    _want=$1
    is_num "$_want" || { echo "电流必须是整数"; return 1; }
    [ "$_want" -ge 500 ] && [ "$_want" -le 56000 ] || { echo "电流需在 500~56000mA"; return 1; }

    _line=$(do_get) || return 1
    [ -n "$_line" ] && [ "$_line" != "|" ] || { echo "没有可写节点"; return 1; }

    _p=$(echo "$_line" | cut -d'|' -f1)
    _u=$(echo "$_line" | cut -d'|' -f2)
    _cur=$(echo "$_line" | cut -d'|' -f3)
    _raw=$(echo "$_line" | cut -d'|' -f4)

    # 首次写入时记录原值
    if [ ! -s "$ORIGF" ]; then
        echo "$_p|$_raw" > "$ORIGF" 2>/dev/null
    fi

    if [ "$_u" = "uA" ]; then _v=$(( _want * 1000 )); else _v=$_want; fi
    printf '%s\n' "$_v" > "$_p" 2>/dev/null
    _back=$(rd "$_p")
    if [ "$_back" = "$_v" ]; then
        echo "已设为 ${_want}mA（$_p）"
        return 0
    fi
    echo "写入失败（节点拒绝了 $_v）"
    return 1
}

do_restore() {
    [ -s "$ORIGF" ] || { echo "没有记录原值"; return 0; }
    _p=$(cut -d'|' -f1 "$ORIGF")
    _v=$(cut -d'|' -f2 "$ORIGF")
    if [ -n "$_p" ] && [ -n "$_v" ]; then
        printf '%s\n' "$_v" > "$_p" 2>/dev/null
        _back=$(rd "$_p")
        if [ "$_back" = "$_v" ]; then
            echo "已还原为原值 $_v"
            rm -f "$ORIGF" 2>/dev/null
            return 0
        fi
        echo "还原失败（当前 $_back）"
        return 1
    fi
    return 0
}

case "$1" in
    scan)    do_scan ;;
    get)     do_get ;;
    set)     do_set "$2" ;;
    restore) do_restore ;;
    *) echo "用法: pwrprobe.sh {scan|get|set <mA>|restore}" ;;
esac
# 把 scan/get/set/restore 的真实结果传给 WebUI；旧版固定 exit 0 会把写入失败当成功。
_rc=$?
exit "$_rc"
