#!/system/bin/sh
# ============================================================
#  modelgear.sh —— 按机型匹配充电档位（v2.7 新增，v2.8 扩展）
# ------------------------------------------------------------
#  v2.8 新增：
#    ① 每项多一个「代码类型」字段：vivo型号 / 自造标识。
#       「自造标识」是社区自己造的型号代码（例如 Redmi Turbo 5 写成 A2S），
#       不是 vivo 官方型号，匹配成功率没有保证 —— 网页端会标「未验证」。
#    ② 支持手动指定机型（写 /data/adb/iqoo_gt.model），
#       自动识别错了可以手动覆盖，也可以清除覆盖回到自动识别。
#    ③ 新增 json 子命令，一次把「35 行机型表 + 当前识别结果」吐成 JSON，
#       网页端不用为 35 行发 35 次请求。
#
#  匹配顺序（越靠前越准）：
#    0) 手动指定（/data/adb/iqoo_gt.model，文件里是型号代码）
#    1) ro.product.vendor.model   （vivo 的 V2505A 这类）
#    2) ro.product.model
#    3) ro.product.vendor.marketname / ro.vivo.product.marketname
#    4) /proc/device-tree/model
#    5) 都没中 → 用「通用」档
#
#  用法：
#    modelgear.sh detect        输出 "代码|机型名|功率|电流|代码类型"
#    modelgear.sh list          输出全部机型（每行一项，含类型）
#    modelgear.sh json          {"ok":1,"source":..,"auto":{..},"count":35,"models":[..]}
#    modelgear.sh set <代码>    手动指定机型（写入覆盖文件）
#    modelgear.sh clear         清除手动指定，回到自动识别
#    modelgear.sh has <代码>    代码是否存在（0=存在）
# ============================================================

MODELS="V2407|iQOO 15|100|13000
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
V2301A|iQOO Neo8|120|15000
V2425|iQOO Neo10|120|15600
NEO10S|iQOO Neo10S Pro|120|15600
NEO9|iQOO Neo9|120|15000
Z9T|iQOO Z9 Turbo|80|11000"

# 自造标识（社区自己造的型号代码，不是 vivo 官方型号）：匹配成功率没有保证
NONVIVO="A2SL A2S NEO11 NEO10S NEO9 Z9T"

# 手动指定的落盘位置（和主配置放同一目录，卸载脚本会一并清掉）
MGFILE=${MG_OVERRIDE:-/data/adb/iqoo_gt.model}
# v3.9.0：刷入模块时把自动识别结果写进缓存，WebUI 不再每次开机/进页面都 getprop + 遍历 35 行。
#  手动指定（MGFILE）仍然优先；缓存只是「自动识别」的答案。
MGCACHE=${MG_CACHE:-/data/adb/iqoo_gt.modelcache}

gp() {
    _v=$(getprop "$1" 2>/dev/null)
    [ -n "$_v" ] || _v=$(/system/bin/getprop "$1" 2>/dev/null)
    printf '%s' "$_v"
}

norm() {
    printf '%s' "$1" | tr -d ' \r\n' | tr 'a-z' 'A-Z'
}

# 型号代码的类型：vivo型号 / 自造标识
code_type() {
    case "$1" in
        '') printf '未知' ;;
        *)  for _nv in $NONVIVO; do
                [ "$_nv" = "$1" ] && { printf '自造标识'; return 0; }
            done
            printf 'vivo型号' ;;
    esac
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

# 按代码取一行：输出 "代码|机型名|功率|电流|类型"
row_of() {
    printf '%s\n' "$MODELS" | while IFS='|' read -r _code _name _w _ma; do
        [ -n "$_code" ] || continue
        if [ "$_code" = "$1" ]; then
            printf '%s|%s|%s|%s|%s\n' "$_code" "$_name" "$_w" "$_ma" "$(code_type "$_code")"
            break
        fi
    done
}

has_code() {
    printf '%s\n' "$MODELS" | while IFS='|' read -r _code _name _w _ma; do
        [ -n "$_code" ] || continue
        if [ "$_code" = "$1" ]; then echo 1; break; fi
    done
}

manual_code() {
    [ -f "$MGFILE" ] || return 1
    _m=$(norm "$(cat "$MGFILE" 2>/dev/null)")
    [ -n "$_m" ] || return 1
    [ -n "$(has_code "$_m")" ] || return 1
    printf '%s' "$_m"
}

do_detect() {
    # ① 手动指定优先
    _man=$(manual_code)
    if [ -n "$_man" ] && [ "$MG_IGNORE_MANUAL" != "1" ]; then
        _row=$(row_of "$_man")
        [ -n "$_row" ] && { printf '%s\n' "$_row"; return 0; }
    fi

    # 自动识别缓存：安装时/首次检测时写入；没有缓存才现场 getprop。
    if [ "$MG_NO_CACHE" != "1" ] && [ -s "$MGCACHE" ]; then
        _row=$(head -n1 "$MGCACHE" 2>/dev/null)
        case "$_row" in
            *'|'*'|'*'|'*'|'*) printf '%s\n' "$_row"; return 0 ;;
        esac
    fi

    _m1=$(norm "$(gp ro.product.vendor.model)")
    _m2=$(norm "$(gp ro.product.model)")
    _m3=$(norm "$(gp ro.product.vendor.marketname)")
    _m4=$(norm "$(gp ro.vivo.product.marketname)")
    _m5=$(norm "$(cat /proc/device-tree/model 2>/dev/null | tr -d '\000')")

    for _cand in "$_m1" "$_m2" "$_m3" "$_m4" "$_m5"; do
        [ -n "$_cand" ] || continue
        _hit=$(printf '%s\n' "$MODELS" | while IFS='|' read -r _code _name _w _ma; do
            [ -n "$_code" ] || continue
            if match_code "$_cand" "$_code"; then
                printf '%s|%s|%s|%s|%s\n' "$_code" "$_name" "$_w" "$_ma" "$(code_type "$_code")"
                break
            fi
        done)
        if [ -n "$_hit" ]; then
            printf '%s\n' "$_hit"
            return 0
        fi
    done

    printf 'GEN|未适配机型|120|15600|通用\n'
    return 0
}

do_json() {
    _src=auto
    _cur=$(manual_code)
    [ -n "$_cur" ] && _src=manual
    _row=$(do_detect)
    _c=$(printf '%s' "$_row" | cut -d'|' -f1)
    _n=$(printf '%s' "$_row" | cut -d'|' -f2)
    _w=$(printf '%s' "$_row" | cut -d'|' -f3)
    _ma=$(printf '%s' "$_row" | cut -d'|' -f4)
    _t=$(printf '%s' "$_row" | cut -d'|' -f5)
    case "$_w" in ''|*[!0-9]*) _w=0 ;; esac
    case "$_ma" in ''|*[!0-9]*) _ma=0 ;; esac

    _cnt=0
    _items=""
    while IFS='|' read -r _code _name _pw _cma; do
        [ -n "$_code" ] || continue
        _ct=$(code_type "$_code")
        _cnt=$(( _cnt + 1 ))
        _items="$_items,{\"code\":\"$_code\",\"name\":\"$_name\",\"pw\":$_pw,\"ma\":$_cma,\"type\":\"$_ct\"}"
    done <<EOF
$MODELS
EOF

    printf '{"ok":1,"source":"%s","manual":"%s","count":%s,"auto":{"code":"%s","name":"%s","pw":%s,"ma":%s,"type":"%s"},"models":[%s]}' \
        "$_src" "$_cur" "$_cnt" "$_c" "$_n" "$_w" "$_ma" "$_t" "$(printf '%s' "$_items" | cut -c2-)"
}

# 重新计算自动识别并写入缓存。安装器 / 开机时调用一次即可。
do_refresh() {
    # 手动指定不写进自动缓存，否则用户点「恢复自动」后仍会读到手动那一行。
    _r=$(MG_NO_CACHE=1 MG_IGNORE_MANUAL=1 do_detect)
    case "$_r" in
        *'|'*'|'*'|'*'|'*) printf '%s\n' "$_r" > "$MGCACHE.tmp" 2>/dev/null && mv -f "$MGCACHE.tmp" "$MGCACHE" 2>/dev/null ;;
        *) return 1 ;;
    esac
    chmod 644 "$MGCACHE" 2>/dev/null
    printf '%s\n' "$_r"
}

case "$1" in
    detect)
        do_detect
        ;;
    list)
        printf '%s\n' "$MODELS" | while IFS='|' read -r _c _n _w _m; do
            [ -n "$_c" ] || continue
            printf '%s  %s  %sW  %smA  %s\n' "$_c" "$_n" "$_w" "$_m" "$(code_type "$_c")"
        done
        ;;
    json)
        do_json
        ;;
    refresh)
        do_refresh
        ;;
    has)
        [ -n "$(has_code "$(norm "$2")")" ] && echo 1 || echo 0
        ;;
    set)
        _code=$(norm "$2")
        if [ -z "$(has_code "$_code")" ]; then
            echo "没有这个型号代码：$2"
            exit 1
        fi
        printf '%s\n' "$_code" > "$MGFILE" 2>/dev/null || { echo "写不进 $MGFILE"; exit 1; }
        echo "已手动指定机型：$_code"
        ;;
    clear)
        rm -f "$MGFILE" 2>/dev/null
        echo "已恢复自动识别"
        ;;
    *)
        echo "用法: modelgear.sh {detect|list|json|refresh|has <代码>|set <代码>|clear}"
        ;;
esac
exit 0
