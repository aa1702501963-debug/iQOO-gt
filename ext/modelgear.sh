#!/system/bin/sh
# ============================================================
#  modelgear.sh —— 按机型匹配充电档位（v2.7 新增）
# ------------------------------------------------------------
#  机型表参考常见 vivo / iQOO 机型的适配数据，
#  每项是：型号代码|机型名|功率(W)|电流(mA)
#
#  匹配顺序（越靠前越准）：
#    1) ro.product.vendor.model   （vivo 的 V2505A 这类）
#    2) ro.product.model
#    3) ro.product.vendor.marketname / ro.vivo.product.marketname
#    4) /proc/device-tree/model
#    5) 都没中 → 用「通用」档
#
#  用法：
#    modelgear.sh detect   输出 "代码|机型名|功率|电流"
#    modelgear.sh list     列出全部机型
# ============================================================

MODELS="
V2407|iQOO 15|100|13000
V2365|iQOO 12|120|15600
V2405|vivo X200 Pro|90|12000
A2SL|Redmi Turbo 5 Max|120|15600
V2437|iQOO Z11 Turbo|100|13000
V2350|iQOO 11|120|15600
V2404|iQOO Z10 Turbo+|90|12000
V2332|iQOO Z9 Turbo+|80|11000
V2403A|iQOO Neo9S Pro+|120|15600
V2403|iQOO Neo9S Pro+|120|15600
V2353|iQOO Z8|120|14000
V2372|iQOO Z6|80|11000
V2505|iQOO 15|100|13000
V2417|iQOO Z9 Turbo+|80|11000
V2307|iQOO 12|120|15600
V2502|vivo X300 Pro|90|12000
V2546|iQOO 15 Ultra|100|13000
V2536|iQOO Z11 Turbo|100|13000
V2408|iQOO 13|120|15600
V2509|vivo X300|90|12000
V2441|iQOO Z10 Turbo|90|12000
V2507|vivo Y500|90|12000
A2S|Redmi Turbo 5|90|12000
V2307P|iQOO 12 Pro|120|15600
V2337|vivo X Fold3 Pro|100|13000
NEO11|iQOO Neo11|120|15600
V2406|vivo Y300 Pro+|90|12000
V2426|iQOO Neo10 Pro|120|15600
V2463|iQOO Neo10 Pro+|120|15600
V2339|iQOO Neo9S Pro|120|15600
V2363|iQOO Neo8|120|15000
V2425|iQOO Neo10|120|15600
NEO10S|iQOO Neo10S Pro|120|15600
NEO9|iQOO Neo9|120|15000
Z9T|iQOO Z9 Turbo|80|11000
"

gp() {
    _v=$(getprop "$1" 2>/dev/null)
    [ -n "$_v" ] || _v=$(/system/bin/getprop "$1" 2>/dev/null)
    printf '%s' "$_v"
}

norm() {
    printf '%s' "$1" | tr -d ' \r\n' | tr 'a-z' 'A-Z'
}

# 判断设备型号 $1 是否匹配代码 $2
#   精确相等，或设备型号以代码开头（V2505A 匹配 V2505）
match_code() {
    _mc_have=$1; _mc_want=$2
    [ -n "$_mc_have" ] && [ -n "$_mc_want" ] || return 1
    [ "$_mc_have" = "$_mc_want" ] && return 0
    case "$_mc_have" in "$_mc_want"*) return 0 ;; esac
    return 1
}

do_detect() {
    _m1=$(norm "$(gp ro.product.vendor.model)")
    _m2=$(norm "$(gp ro.product.model)")
    _m3=$(norm "$(gp ro.product.vendor.marketname)")
    _m4=$(norm "$(gp ro.vivo.product.marketname)")
    _m5=$(norm "$(cat /proc/device-tree/model 2>/dev/null | tr -d '\000')")

    for _cand in "$_m1" "$_m2" "$_m3" "$_m4" "$_m5"; do
        [ -n "$_cand" ] || continue
        _hit=$(echo "$MODELS" | grep . | while IFS='|' read -r _code _name _w _ma; do
            [ -n "$_code" ] || continue
            if match_code "$_cand" "$_code"; then
                echo "$_code|$_name|$_w|$_ma"
                break
            fi
        done)
        if [ -n "$_hit" ]; then
            echo "$_hit"
            return 0
        fi
    done

    echo "GEN|未适配机型|120|15600"
    return 0
}

case "$1" in
    detect)
        do_detect
        ;;
    list)
        echo "$MODELS" | grep . | while IFS='|' read -r _c _n _w _m; do
            [ -n "$_c" ] || continue
            echo "$_c  $_n  ${_w}W  ${_m}mA"
        done
        ;;
    *)
        echo "用法: modelgear.sh {detect|list}"
        ;;
esac
exit 0