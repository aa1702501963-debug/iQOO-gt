#!/system/bin/sh
# =============================================================
# Vivo iQOO充电管理、温度伪装 WebUI API 后端
# 作者：雪花
# 含 GPLv3 上游代码：Copyright (c) 2026 雪花（许可见 COPYING）
# 说明：KernelSU / APatch / Magisk WebUI 统一入口。
#       仅做参数白名单校验 + 转发 ctl.sh，不做任何写节点动作。
#       任何异常都返回 JSON，绝不输出裸文本，避免前端解析崩溃。
# =============================================================
# 用 cd/pwd 解析绝对路径：相对路径调用（sh webroot/api.sh）时 ${0%/*} 推不出模块目录
MODDIR=$(cd "${0%/*}/.." 2>/dev/null && pwd)
[ -f "$MODDIR/lib.sh" ] || MODDIR=/data/adb/modules/iqoo_gt
CTL="$MODDIR/ctl.sh"
LOGF="$MODDIR/webroot/webui.log"
STFILE=${CC_STATE:-/data/adb/iqoo_gt.state}
sget() { sed -n "s/^$1=//p" "$STFILE" 2>/dev/null | head -n1; }

# ---------- 小工具 ----------
urldec() {
    # 纯 shell 的 URL 解码（支持 %XX 与 +）
    _s=$1
    _o=
    while [ -n "$_s" ]; do
        _c=${_s%"${_s#?}"}
        _s=${_s#?}
        case "$_c" in
            '+') _o="$_o " ;;
            '%')
                _h=${_s%"${_s#??}"}
                _s=${_s#??}
                case "$_h" in
                    [0-9A-Fa-f][0-9A-Fa-f])
                        _o="$_o$(printf "\\$(printf '%03o' "0x$_h")")" ;;
                    *) _o="$_o%$_h" ;;
                esac ;;
            *) _o="$_o$_c" ;;
        esac
    done
    printf '%s' "$_o"
}

# JSON 字符串转义
jstr() {
    printf '%s' "$1" | sed -e 's/\\/\\\\/g' -e 's/"/\\"/g' -e 's/\r//g' -e 's/\t/\\t/g' \
        | awk 'NR>1{printf "\\n"} {printf "%s",$0}'
}

# 读 query string：优先 CGI 变量，其次命令行参数（KSU WebUI 经 ksu.exec 调用），最后 POST body
get_qs() {
    if [ -n "$QUERY_STRING" ]; then
        printf '%s' "$QUERY_STRING"
        return
    fi
    # 命令行形式：sh api.sh 'act=status' 或 sh api.sh '?act=status'
    _a1="${1:-}"
    if [ -n "$_a1" ]; then
        case "$_a1" in
            *'='*)
                # 去掉可选的前导问号（注意：不能用 ${_a1#?}，那会被当成通配符剔掉首字符）
                case "$_a1" in
                    '?'*) printf '%s' "${_a1#\?}" ;;
                    *)    printf '%s' "$_a1" ;;
                esac
                return ;;
        esac
    fi
    _l=$(printf '%s' "${CONTENT_LENGTH:-0}" | tr -cd '0-9')
    [ -n "$_l" ] || _l=0
    # v1.0.4：ksu.exec 环境下 stdin 是一个打开的管道，dd 会一直等 EOF 而永久阻塞
    #   （表现为前端「API 超时（15s）」，且只在某些管理器/POST 残留 CONTENT_LENGTH
    #   时触发）。这里加两重保险：
    #     ① 用 timeout 兜底（有 busybox/coreutils 时生效，没有则忽略）
    #     ② 从 /dev/stdin 读并在 count 满足后立即结束，避免等 EOF
    if [ "$_l" -gt 0 ] && [ "$_l" -le 65536 ]; then
        if command -v timeout >/dev/null 2>&1; then
            timeout 3 dd bs=1 count="$_l" 2>/dev/null
        else
            dd bs=1 count="$_l" 2>/dev/null
        fi
    fi
}

# 从 "a=1&b=2" 中取 key 的值（已解码）
qget() {
    _qs=$1
    _key=$2
    _oldifs=$IFS
    IFS='&'
    for _kv in $_qs; do
        case "$_kv" in
            "$_key"=*) IFS=$_oldifs; urldec "${_kv#*=}"; return 0 ;;
        esac
    done
    IFS=$_oldifs
    printf ''
}

# 统一输出
out_ok()   { printf '{"ok":1,"data":%s}' "$1"; }
out_err()  { printf '{"ok":0,"err":"%s"}' "$(jstr "$1")"; }

# ---------- 白名单 ----------
is_int() {
    # shell 的 [0-9]* 只约束首字符，像 12abc 也会被误判为整数。
    _iv=$1
    case "$_iv" in -*) _iv=${_iv#-} ;; esac
    case "$_iv" in ''|*[!0-9]*) return 1 ;; esac
    return 0
}

in_list() {
    # in_list 值 候选1 候选2 ...
    _v=$1; shift
    for _c in "$@"; do [ "$_v" = "$_c" ] && return 0; done
    return 1
}

# 参数白名单 + 量纲校验（set / setall 共用）
vcheck() {   # $1=键 $2=值；合法返回 0，非法打印原因并返回 1
    case "$1" in
        LOW_PWR_W|LOW_PWR_W_OFF|FAIR_SCHED|LOW_T_UP_OFF|LOW_T_DOWN_OFF|CUS_PWR_W_OFF|\
        CUS_T_UP_OFF|CUS_T_DOWN_OFF|LOW_T_UP|LOW_T_DOWN|EXT_T_UP|EXT_T_DOWN|\
        EXT_T_UP_ON|EXT_T_DOWN_ON|CUS_PWR_W|CUS_T_UP|CUS_T_DOWN|CUS_FORCE_MAX|CUS_FORCE_W|HARD_T|\
        CUS_BOOST_W|CUS_BOOST_SOC|CUS_BOOST_MARGIN|CUS_BOOST_NODES|P200_PWR_W|P200_CAL|\
        BAL_PWR_W|BAL_PWR_W_OFF|BAL_T_UP|BAL_T_DOWN|BAL_T_UP_OFF|BAL_T_DOWN_OFF|\
        MAX_FCC|BOOST_MAX_SOC|SCHED_OFF_DELAY|SCHED_ON_DELAY|RAMP_STEP_MA|PROTO_MASK|MODE|\
        FCCC_ENABLE|FCCC_MODE|FCCC_TARGET_MA|FCCC_TEMP_UP|FCCC_TEMP_DOWN|FCCC_DEADZONE|FCCC_MAX_CLAMP)
            ;;
        *) echo "键不在白名单"; return 1 ;;
    esac
    is_int "$2" || { echo "值必须是整数"; return 1; }
    case "$1" in
        LOW_T_UP|LOW_T_DOWN|EXT_T_UP|EXT_T_DOWN|CUS_T_UP|CUS_T_DOWN|\
        LOW_T_UP_OFF|LOW_T_DOWN_OFF|EXT_T_UP_ON|EXT_T_DOWN_ON|CUS_T_UP_OFF|CUS_T_DOWN_OFF)
            [ "$2" -ge 200 ] && [ "$2" -le 1000 ] || { echo "温度需在 20.0~100.0℃"; return 1; } ;;
        HARD_T)
            [ "$2" -ge 300 ] && [ "$2" -le 600 ] || { echo "最高保护温度需在 30~60℃"; return 1; } ;;
        LOW_PWR_W|LOW_PWR_W_OFF|CUS_PWR_W|CUS_PWR_W_OFF)
            [ "$2" -ge 0 ] && [ "$2" -le 2000 ] || { echo "功率需在 0~2000W"; return 1; } ;;
        CUS_FORCE_W)
            [ "$2" -ge 0 ] && [ "$2" -le 300 ] || { echo "强制功率需在 0~300W"; return 1; } ;;
        CUS_BOOST_W)
            [ "$2" -ge 0 ] && [ "$2" -le 300 ] || { echo "冲刺功率需在 0~300W"; return 1; } ;;
        CUS_BOOST_SOC)
            [ "$2" -ge 0 ] && [ "$2" -le 100 ] || { echo "冲刺截止电量需在 0~100"; return 1; } ;;
        CUS_BOOST_MARGIN)
            [ "$2" -ge 0 ] && [ "$2" -le 50 ] || { echo "冲刺温度余量需在 0~5.0℃"; return 1; } ;;
        CUS_BOOST_NODES)
            in_list "$2" 0 1 || { echo "同步节点只能填 0 或 1"; return 1; } ;;
        MAX_FCC)
            [ "$2" -ge 0 ] && [ "$2" -le 56000 ] || { echo "最大电流需在 0~56000mA"; return 1; } ;;
        RAMP_STEP_MA)
            [ "$2" -ge 0 ] && [ "$2" -le 3000 ] || { echo "电流爬升需在 0~3000mA"; return 1; } ;;
        SCHED_OFF_DELAY|SCHED_ON_DELAY)
            [ "$2" -ge 0 ] && [ "$2" -le 3600 ] || { echo "延迟需在 0~3600 秒"; return 1; } ;;
        BOOST_MAX_SOC)
            [ "$2" -ge 0 ] && [ "$2" -le 100 ] || { echo "电量阈值需在 0~100"; return 1; } ;;
        PROTO_MASK)
            [ "$2" -ge 0 ] && [ "$2" -le 63 ] || { echo "协议编号需在 0~63"; return 1; } ;;
        FAIR_SCHED|CUS_FORCE_MAX)
            in_list "$2" 0 1 || { echo "只能填 0 或 1"; return 1; } ;;
        FCCC_TEMP_UP|FCCC_TEMP_DOWN|BAL_T_UP|BAL_T_DOWN|BAL_T_UP_OFF|BAL_T_DOWN_OFF)
            [ "$2" -ge 200 ] && [ "$2" -le 1000 ] || { echo "温度需在 20.0~100.0℃"; return 1; } ;;
        BAL_PWR_W|BAL_PWR_W_OFF)
            [ "$2" -ge 0 ] && [ "$2" -le 300 ] || { echo "功率需在 0~300W"; return 1; } ;;
        FCCC_TARGET_MA|FCCC_MAX_CLAMP)
            [ "$2" -ge 0 ] && [ "$2" -le 56000 ] || { echo "电流需在 0~56000mA"; return 1; } ;;
        FCCC_DEADZONE)
            [ "$2" -ge 0 ] && [ "$2" -le 3000 ] || { echo "死区需在 0~3000mA"; return 1; } ;;
        FCCC_ENABLE)
            in_list "$2" 0 1 || { echo "只能填 0 或 1"; return 1; } ;;
        FCCC_MODE)
            in_list "$2" 1 2 3 || { echo "策略模式需在 1~3"; return 1; } ;;
        MODE)
            in_list "$2" 1 2 3 4 5 6 || { echo "档位需在 1~6"; return 1; } ;;
        P200_PWR_W)
            [ "$2" -ge 45 ] && [ "$2" -le 200 ] || { echo "200W 档功率需在 45~200W"; return 1; } ;;
        P200_CAL)
            [ "$2" -ge 85 ] && [ "$2" -le 100 ] || { echo "功率折算需在 85~100%"; return 1; } ;;
    esac
    return 0
}

# 新版 ctl.sh status 已经把完整 JSON 放在 {ok:1, ...} 里；
# 旧版 call_ctl 会再包一层 {"ok":1,"data":{...}}，前端 parse 后
# 拿到的是外层对象，读 o.pw / o.mode 全是 undefined（界面一片「—」）。
# 这里统一：已经是 {"ok":...} 就直接透传，否则才补包装。
pass_status() {
    _j=$(sh "$CTL" status 2>/dev/null)
    case "$_j" in
        '') out_err "ctl 无输出（可能需要 root 权限）"; return ;;
    esac
    case "$_j" in
        *'"ok"'*) printf '%s' "$_j" ;;
        '{'*)     printf '{"ok":1,"data":%s}' "$_j" ;;
        *)        out_err "状态输出不是 JSON" ;;
    esac
}

# ★ v2.4：状态快照路径（与 lib.sh 的 $SNAP 保持一致）
SNAP=/data/adb/iqoo_gt.snapshot.json
# 快照新鲜度上限（秒）。daemon 每 1 秒重写一次，这里留 3 秒余量：
# 超过就认为 daemon 没在跑（或刚启动），回退到完整的 ctl.sh status。
SNAP_MAX_AGE=3

# 读快照：新鲜就直接吐出去（一次 cat，比跑整个 ctl.sh status 便宜一个数量级）；
# 不新鲜 / 不存在 / 内容不合法 → 返回 1，让调用方走回退路径。
snap_get() {
    [ -f "$SNAP" ] || return 1
    _body=$(cat "$SNAP" 2>/dev/null)
    [ -n "$_body" ] || return 1
    # 必须是完整 JSON（有 ok 且有收尾大括号）
    case "$_body" in
        *'"ok":1'*) ;;
        *) return 1 ;;
    esac
    case "$_body" in
        *'}') ;;
        *) return 1 ;;
    esac
    # 新鲜度：取 ts 字段与当前时间比较
    _ts=$(printf '%s' "$_body" | sed -n 's/.*"ts":\([0-9][0-9]*\).*/\1/p' | head -n1)
    case "$_ts" in ''|*[!0-9]*) return 1 ;; esac
    _now=$(date +%s 2>/dev/null || echo 0)
    _age=$(( _now - _ts ))
    # 允许小幅时钟回拨（_age < 0 视为刚写）
    if [ "$_age" -lt 0 ]; then _age=0; fi
    [ "$_age" -le "$SNAP_MAX_AGE" ] || return 1
    printf '%s' "$_body"
    return 0
}

# 调用 ctl.sh，失败也必须回合法 JSON
call_ctl() {
    _r=$(sh "$CTL" "$@" 2>/dev/null)
    if [ -z "$_r" ]; then
        out_err "ctl 无输出（可能需要 root 权限）"
    else
        printf '%s' "$_r"
    fi
}

# v1.0.3：写操作统一出口。
# 旧实现把 _r（ctl/enhance 的返回值）赋了值却直接丢弃，只 call_ctl status，
# 于是「写入失败 / 越界被跳过 / 二进制缺失」这类错误在网页上完全看不到，
# 用户以为设置成功、实际节点没动。现在把 ctl 的文本结果作为 msg 一并返回。
write_then_status() {
    _msg=$1
    _st=$(sh "$CTL" status 2>/dev/null)
    if [ -z "$_st" ]; then
        out_err "ctl 无输出（可能需要 root 权限）"
        return
    fi
    printf '{"ok":1,"msg":"%s","data":%s}' "$(jstr "$_msg")" "$_st"
}

# ★ v2.8：机型识别结果 → JSON 片段（modelgear / modelgearset 共用）
#   modelgear.sh detect 现在输出 5 段："代码|机型名|功率|电流|代码类型"
#   代码类型：vivo型号 / 自造标识（社区自造的代码，未验证）/ 通用 / 手工指定
mg_json() {
    _g=$(sh "$MODDIR/ext/modelgear.sh" detect 2>/dev/null)
    [ -n "$_g" ] || _g="GEN|未适配机型|120|15600|通用"
    _code=$(printf '%s' "$_g" | cut -d'|' -f1)
    _name=$(printf '%s' "$_g" | cut -d'|' -f2)
    _pw=$(printf '%s' "$_g" | cut -d'|' -f3)
    _ma=$(printf '%s' "$_g" | cut -d'|' -f4)
    _ty=$(printf '%s' "$_g" | cut -d'|' -f5)
    case "$_pw" in ''|*[!0-9]*) _pw=0 ;; esac
    case "$_ma" in ''|*[!0-9]*) _ma=0 ;; esac
    [ -n "$_ty" ] || _ty="未知"
    # 是否处于「手动指定」状态（存在覆盖文件）
    _mf=0
    [ -f /data/adb/iqoo_gt.model ] && _mf=1
    printf '"code":"%s","name":"%s","pw":%s,"ma":%s,"type":"%s","manual":%s' \
        "$(jstr "$_code")" "$(jstr "$_name")" "$_pw" "$_ma" "$(jstr "$_ty")" "$_mf"
}

# ---------- 主分发 ----------
QS=$(get_qs "$1")
ACT=$(qget "$QS" "act")
[ -n "$ACT" ] || ACT=$(qget "$QS" "action")
[ -n "$ACT" ] || ACT="status"

# CGI 模式（有 QUERY_STRING 或 CONTENT_LENGTH）才输出 HTTP 头；
# 命令行模式（KSU WebUI 经 ksu.exec 调用）只输出纯 JSON，否则前端 parse() 解析会失败
if [ -n "${QUERY_STRING:-}" ] || [ -n "${CONTENT_LENGTH:-}" ]; then
    printf 'Content-Type: application/json; charset=utf-8\n'
    printf 'Cache-Control: no-store\n'
    printf '\n'
fi

case "$ACT" in
    status)
        pass_status
        ;;
    snap)
        # ★ v2.4：高频状态读数的快速路径。
        #   快照新鲜就直接返回（一次 cat），否则回退到完整 status。
        #   前端仍然拿得到全部字段：快照里的字段会覆盖到缓存的状态对象上。
        if snap_get; then
            exit 0
        fi
        pass_status
        ;;
    ping)
        printf '{"ok":1,"pong":1,"ts":%s}' "$(date +%s 2>/dev/null || echo 0)"
        ;;
    rootcheck)
        # 右上角 root 检测：当前进程是否 uid=0、su 是否在 PATH、/data/adb 是否可访问
        _rid=$(id 2>/dev/null)
        _rsu=$(command -v su 2>/dev/null || echo none)
        _radb=no; [ -d /data/adb ] && _radb=ok
        _rroot=0; case "$_rid" in *uid=0*) _rroot=1 ;; esac
        printf '{"ok":1,"root":%s,"id":"%s","su":"%s","adb":"%s"}' \
            "$_rroot" "$(jstr "$_rid")" "$(jstr "$_rsu")" "$_radb"
        exit 0
        ;;
    reward)
        # v3.8：赞赏弹窗是否被永久关闭。
        #   标记写到 /data/adb（模块升级会整目录替换，写在模块里会丢），
        #   同时兼容 v3.7 写在模块目录里的旧标记。
        if [ -f /data/adb/iqoo_gt.reward_off ] || [ -f "$MODDIR/.reward_off" ]; then
            printf '{"ok":1,"off":1}'
        else
            printf '{"ok":1,"off":0}'
        fi
        exit 0
        ;;
    rewardoff)
        # 注意：`:` 是特殊内建命令，重定向失败会把整个脚本直接退出，
        #       所以这里必须放进子 shell 里试，失败才能安全回退到模块目录。
        _rf=/data/adb/iqoo_gt.reward_off
        if ! ( : > "$_rf" ) 2>/dev/null; then
            _rf="$MODDIR/.reward_off"
            ( : > "$_rf" ) 2>/dev/null
        fi
        if [ -f "$_rf" ]; then
            printf '{"ok":1,"off":1}'
        else
            printf '{"ok":0,"off":0,"msg":"标记写入失败"}'
        fi
        exit 0
        ;;
    mode)
        V=$(qget "$QS" "v")
        [ -n "$V" ] || V=$(qget "$QS" "mode")
        in_list "$V" 1 2 3 4 5 6 || { out_err "非法档位"; exit 0; }
        _r=$(sh "$CTL" mode "$V" 2>/dev/null)
        write_then_status "${_r:-（无返回）}"; exit 0
        ;;
    soclimit)
        # ★ v3.6：单次充电上限（按电量停充）
        V=$(qget "$QS" "v")
        case "$V" in ''|*[!0-9]*) out_err "电量上限必须是整数"; exit 0 ;; esac
        if [ "$V" != "0" ] && { [ "$V" -lt 50 ] || [ "$V" -gt 100 ]; }; then
            out_err "电量上限需填 0 或 50~100%"; exit 0
        fi
        _r=$(sh "$CTL" soclimit "$V" 2>/dev/null); _rc=$?
        if [ "$_rc" -ne 0 ]; then
            # ★ v3.8.2：ctl 失败不能再回 ok:1，否则界面弹「成功」但其实没设置成功
            printf '{"ok":0,"msg":"%s"}' "$(jstr "${_r:-设置失败}")"
            exit 0
        fi
        write_then_status "${_r:-（无返回）}"; exit 0
        ;;

    timer)
        # v2.9.5：充电定时状态
        _on=$(sget TIMER_ON); case "$_on" in 0|1) ;; *) _on=0 ;; esac
        _done=$(sget TIMER_DONE); case "$_done" in 0|1) ;; *) _done=0 ;; esac
        _end=$(sget TIMER_END); case "$_end" in ''|*[!0-9]*) _end=0 ;; esac
        _mode=$(sget TIMER_MODE); case "$_mode" in 0|1|2|3|4) ;; *) _mode=0 ;; esac
        _fail=$(sget TIMER_FAIL); case "$_fail" in 0|1) ;; *) _fail=0 ;; esac
        _now=$(date +%s)
        _rem=$(( _end - _now )); [ "$_rem" -lt 0 ] && _rem=0
        # v4.4.7：定时改为「只在充电时计时」，remain 用累计剩余秒数，run 标记是否正在走
        _left=$(sget TIMER_LEFT); case "$_left" in ''|*[!0-9]*) _left=$_rem ;; esac
        _run=$(sget TIMER_RUN); case "$_run" in 0|1) ;; *) _run=0 ;; esac
        [ "$_on" = "1" ] || _run=0
        printf '{"ok":1,"on":%s,"done":%s,"fail":%s,"end":%s,"remain":%s,"left":%s,"run":%s,"mode":%s}' \
            "$_on" "$_done" "$_fail" "$_end" "$_rem" "$_left" "$_run" "$_mode"
        ;;
    timerstart)
        _min=$(qget "$QS" "minutes")
        _mode=$(qget "$QS" "mode")
        is_int "$_min" || { out_err "定时分钟数必须是整数"; exit 0; }
        [ "$_min" -ge 1 ] && [ "$_min" -le 1440 ] || { out_err "定时需在 1~1440 分钟"; exit 0; }
        is_int "$_mode" || _mode=0
        [ "$_mode" -ge 0 ] && [ "$_mode" -le 4 ] || _mode=0
        _r=$(sh "$MODDIR/ext/timer.sh" start "$_min" "$_mode" 2>/dev/null)
        _end=$(sget TIMER_END); case "$_end" in ''|*[!0-9]*) _end=0 ;; esac
        printf '{"ok":1,"msg":"%s","end":%s}' "$(jstr "${_r:-定时已开始}")" "$_end"
        exit 0
        ;;
    timercancel)
        _r=$(sh "$MODDIR/ext/timer.sh" cancel 2>/dev/null)
        printf '{"ok":1,"msg":"%s"}' "$(jstr "${_r:-已取消}")"
        exit 0
        ;;

    set)
        # 走 ctl.sh saveparams：写参数 + 自动切到「自控」档（3）
        K=$(qget "$QS" "k")
        V=$(qget "$QS" "v")
        [ -n "$K" ] || { out_err "缺少 k"; exit 0; }
        _e=$(vcheck "$K" "$V") || { out_err "$_e"; exit 0; }
        if [ "$K" = "MODE" ]; then
            # MODE 不走 saveparams：那个入口的语义是「写参数 + 自动切自控档」，
            # 用它改档位会把用户刚选的档位又改成 3。这里直连 ctl.sh mode。
            _r=$(sh "$CTL" mode "$V" 2>/dev/null)
        else
            _r=$(sh "$CTL" saveparams "$K=$V" 2>/dev/null)
        fi
        write_then_status "${_r:-（无返回）}"; exit 0
        ;;
    release)
        # v4.1.0：交还改成后台执行。ksu.exec 只有 15 秒，停守护 + 还原温度挂载
        # 在个别机型上会超时；这里立刻返回，前端轮询 releasestatus 看结果。
        _rst=${CC_REL_ST:-/data/adb/iqoo_gt.release.st}
        rm -f "$_rst" 2>/dev/null
        _rsz=0
        if [ -f "$MODDIR/release-bg.sh" ]; then
            if command -v setsid >/dev/null 2>&1; then
                setsid sh "$MODDIR/release-bg.sh" >/dev/null 2>&1 &
                _rsz=1
            fi
            if [ "$_rsz" = "0" ]; then
                ( sh "$MODDIR/release-bg.sh" >/dev/null 2>&1 & ) 2>/dev/null
                _rsz=1
            fi
        fi
        if [ "$_rsz" = "1" ]; then
            printf '{"ok":1,"async":1,"msg":"已开始交还，请稍候"}'
        else
            _r=$(sh "$CTL" release 2>/dev/null); _rc=$?
            if [ "$_rc" -ne 0 ]; then out_err "${_r:-交还失败}"; else printf '{"ok":1,"msg":"%s"}' "$(jstr "${_r:-已交还手机}")"; fi
        fi
        exit 0
        ;;
    releasestatus)
        _rst=${CC_REL_ST:-/data/adb/iqoo_gt.release.st}
        _state=""; _stage=""; _rc=""; _start=""; _end=""
        if [ -f "$_rst" ]; then
            while IFS='=' read -r _k _v; do
                case "$_k" in
                    state) _state=$_v ;;
                    stage) _stage=$_v ;;
                    rc)    _rc=$_v ;;
                    start) _start=$_v ;;
                    end)   _end=$_v ;;
                esac
            done < "$_rst"
        fi
        # 状态文件丢了 / 进程被系统杀掉：开始时间太久还停在 running 就当失败，允许用户重试。
        _now=$(date +%s 2>/dev/null || echo 0)
        case "$_start" in ''|*[!0-9]*) _start=0 ;; esac
        if [ "$_state" = "running" ] && [ "$_start" -gt 0 ] && [ $(( _now - _start )) -gt 120 ]; then
            _state="done"; _rc="124"; _stage="timeout"
        fi
        [ -n "$_state" ] || _state="idle"
        printf '{"ok":1,"state":"%s","stage":"%s","rc":"%s","start":%s,"end":%s}' \
            "$(jstr "$_state")" "$(jstr "$_stage")" "$(jstr "$_rc")" "${_start:-0}" "${_end:-0}"
        exit 0
        ;;
    daemon)
        V=$(qget "$QS" "v")
        case "$V" in
            start) _r=$(sh "$CTL" start 2>/dev/null); write_then_status "${_r:-（无返回）}"; exit 0 ;;
            stop)  _r=$(sh "$CTL" stop  2>/dev/null); write_then_status "${_r:-（无返回）}"; exit 0 ;;
            *)     out_err "v 需为 start/stop" ;;
        esac
        ;;
    fan)
        V=$(qget "$QS" "v")
        in_list "$V" on off auto || { out_err "v 需为 on/off/auto"; exit 0; }
        # on/auto → EXT_FAN=1（auto 由守护巡检保活）；off → EXT_FAN=0
        case "$V" in off) _fv=0 ;; *) _fv=1 ;; esac
        _r=$(sh "$MODDIR/ext/enhance.sh" set EXT_FAN "$_fv" 2>/dev/null)
        [ -n "$_r" ] || _r="enhance.sh 未返回（EXT_FAN=$_fv）"
        write_then_status "$_r"; exit 0
        ;;
    tpoff)
        V=$(qget "$QS" "v")
        in_list "$V" on off || { out_err "v 需为 on/off"; exit 0; }
        # 必须经 enhance.sh：它负责拉起二进制并写 EXT_TPOFF_ACTIVE（守护据此改用真实热区温度）
        case "$V" in on) _tv=1 ;; *) _tv=0 ;; esac
        _r=$(sh "$MODDIR/ext/enhance.sh" set EXT_TPOFF "$_tv" 2>/dev/null)
        [ -n "$_r" ] || _r="enhance.sh 未返回（EXT_TPOFF=$_tv）"
        write_then_status "$_r"; exit 0
        ;;
    setall)
        # 网页「自控参数」一次性保存（一次请求写多个键，避免多次往返）
        _pairs=""
        _badk=""; _badmsg=""
        for _k in HARD_T CUS_T_UP CUS_T_DOWN CUS_PWR_W CUS_FORCE_MAX CUS_FORCE_W CUS_BOOST_W CUS_BOOST_SOC CUS_BOOST_MARGIN CUS_BOOST_NODES P200_PWR_W P200_CAL MAX_FCC RAMP_STEP_MA SCHED_OFF_DELAY BOOST_MAX_SOC \
                  FCCC_ENABLE FCCC_MODE FCCC_TARGET_MA FCCC_TEMP_UP FCCC_TEMP_DOWN FCCC_DEADZONE FCCC_MAX_CLAMP; do
            _v=$(qget "$QS" "$_k")
            [ -n "$_v" ] || continue
            # ★ v4.4.3：单个字段越界只跳过该项，不再让整批保存失败。
            #   旧实现一项非法就 out_err 直接返回，用户看到的是「保存不了」，
            #   其余本来合法的参数也一起没写进去。
            if ! _e=$(vcheck "$_k" "$_v"); then
                _badk="${_badk}${_badk:+, }$_k"
                _badmsg="${_badmsg}${_badmsg:+；}${_e:-$_k 超出范围}"
                continue
            fi
            _pairs="$_pairs$_k=$_v "
        done
        [ -n "$_pairs" ] || { out_err "没有可保存的参数${_badmsg:+（$_badmsg）}"; exit 0; }
        # 注意：$_pairs 故意不加引号，让 shell 按空格拆成多个 KEY=VALUE 参数；
        # 旧实现前置空格 + 依赖分词，某些 shell 下会把整个串当成一个参数传给 ctl.sh
        _r=$(sh "$CTL" saveparams $_pairs 2>/dev/null)
        if [ -n "$_badk" ]; then
            _r="${_r:+$_r；}已跳过越界项：$_badmsg"
        fi
        write_then_status "${_r:-（无返回）}"; exit 0
        ;;

    tpget)
        _tp=$(sh "$MODDIR/ext/tpspoof.sh" status 2>/dev/null)
        case "$_tp" in
            \{*) printf '%s' "$_tp" ;;
            *) out_err "温度伪装引擎没有响应" ;;
        esac
        exit 0
        ;;

    tpset)
        Z=$(qget "$QS" "z")
        O=$(qget "$QS" "on")
        T=$(qget "$QS" "t")
        case "$Z" in batt|cpu|gpu|ddr|cam) ;; *) out_err "部位不正确"; exit 0 ;; esac
        in_list "$O" 0 1 || { out_err "开关只能填 0 或 1"; exit 0; }
        if [ -n "$T" ]; then
            is_int "$T" || { out_err "温度必须是整数"; exit 0; }
            [ "$T" -ge 25 ] && [ "$T" -le 65 ] || { out_err "温度需在 25~65℃"; exit 0; }
        fi
        _r=$(sh "$MODDIR/ext/tpspoof.sh" set "$Z" "$O" "$T" 2>/dev/null)
        _rc=$?
        _tp=$(sh "$MODDIR/ext/tpspoof.sh" status 2>/dev/null)
        case "$_tp" in \{*) ;; *) _tp='{"ok":1,"run":0,"zones":[]}' ;; esac
        if [ "$_rc" -ne 0 ]; then
            printf '{"ok":0,"err":"%s","data":%s}' "$(jstr "${_r:-温度开关保存失败}")" "$_tp"
        else
            printf '{"ok":1,"msg":"%s","data":%s}' "$(jstr "${_r:-已处理}")" "$_tp"
        fi
        exit 0
        ;;

    tpalloff)
        _r=$(sh "$MODDIR/ext/tpspoof.sh" alloff 2>/dev/null)
        _rc=$?
        _tp=$(sh "$MODDIR/ext/tpspoof.sh" status 2>/dev/null)
        case "$_tp" in \{*) ;; *) _tp='{"ok":1,"run":0,"zones":[]}' ;; esac
        if [ "$_rc" -ne 0 ]; then
            printf '{"ok":0,"err":"%s","data":%s}' "$(jstr "${_r:-关闭未完成，还有温度挂载残留}")" "$_tp"
        else
            printf '{"ok":1,"msg":"%s","data":%s}' "$(jstr "${_r:-已全部关闭}")" "$_tp"
        fi
        exit 0
        ;;

    tpsafe)
        # ★ v2.6：强制还原（从原值保险副本）
        #   用于温度卡在伪装值、或关闭后没还原干净时抢救。
        _r=$(sh "$MODDIR/ext/tpspoof.sh" restoresafe 2>/dev/null)
        _rc=$?
        _tp=$(sh "$MODDIR/ext/tpspoof.sh" status 2>/dev/null)
        case "$_tp" in \{*) ;; *) _tp='{"ok":1,"run":0,"zones":[]}' ;; esac
        if [ "$_rc" -ne 0 ]; then
            printf '{"ok":0,"err":"%s","data":%s}' "$(jstr "${_r:-强制还原未完成，还有温度挂载残留}")" "$_tp"
        else
            printf '{"ok":1,"msg":"%s","data":%s}' "$(jstr "${_r:-已强制还原}")" "$_tp"
        fi
        exit 0
        ;;

    modelgear)
        # ★ v2.7：按机型匹配充电档位；v2.8 增加 type（代码类型）与 manual（是否手动指定）
        printf '{"ok":1,%s}' "$(mg_json)"
        exit 0
        ;;

    modelgearlist)
        # ★ v2.8：一次吐出整张机型表（35 行）+ 当前识别结果，
        #   网页端不用为了 35 行发 35 次请求。
        _j=$(sh "$MODDIR/ext/modelgear.sh" json 2>/dev/null)
        case "$_j" in
            \{*) printf '%s' "$_j" ;;
            *)   out_err "机型表读取失败" ;;
        esac
        exit 0
        ;;

    modelgearset)
        # ★ v2.8：手动指定机型（v=型号代码）或恢复自动识别（v=auto）
        #   自动识别错了就手动覆盖；覆盖优先级高于所有自动探测。
        V=$(qget "$QS" "v")
        case "$V" in
            ''|auto|reset|clear) _r=$(sh "$MODDIR/ext/modelgear.sh" clear 2>/dev/null) ;;
            *)
                case "$V" in
                    *[!A-Za-z0-9_]*) out_err "型号代码只能是字母/数字/下划线"; exit 0 ;;
                esac
                _r=$(sh "$MODDIR/ext/modelgear.sh" set "$V" 2>/dev/null)
                ;;
        esac
        printf '{"ok":1,"msg":"%s",%s}' "$(jstr "${_r:-已处理}")" "$(mg_json)"
        exit 0
        ;;

    pwrscan)
        # v3.9.0：优先读刷入/开机时写好的 pwr.cache，不在每次打开功率页时重扫。
        _g=$(sh "$MODDIR/ext/pwrprobe.sh" get 2>/dev/null)
        case "$_g" in
            ""|"|")
                _r=$(sh "$MODDIR/ext/pwrprobe.sh" scan 2>/dev/null)
                _g=$(sh "$MODDIR/ext/pwrprobe.sh" get 2>/dev/null)
                ;;
            *) _r="使用已缓存的可写电流节点" ;;
        esac
        _cur=0; _node=""; _unit=""
        if [ -n "$_g" ] && [ "$_g" != "|" ]; then
            _node=$(printf '%s' "$_g" | cut -d'|' -f1)
            _unit=$(printf '%s' "$_g" | cut -d'|' -f2)
            _cur=$(printf '%s' "$_g" | cut -d'|' -f3)
            case "$_cur" in ''|*[!0-9]*) _cur=0 ;; esac
        fi
        printf '{"ok":1,"msg":"%s","node":"%s","unit":"%s","cur":%s}' \
            "$(jstr "$_r")" "$(jstr "$_node")" "$(jstr "$_unit")" "$_cur"
        exit 0
        ;;

    pwrlimit)
        # ★ v2.7：设置充电电流上限（mA）
        V=$(qget "$QS" "v")
        [ -n "$V" ] || { out_err "缺少 v"; exit 0; }
        is_int "$V" || { out_err "电流必须是整数"; exit 0; }
        [ "$V" -ge 500 ] && [ "$V" -le 56000 ] || { out_err "电流需在 500~56000mA"; exit 0; }
        # ★ v2.9.2：只写节点的话，守护进程每 2 秒会用自己的目标覆盖回去，
        #   表现就是「调了没反应 / 一会儿又变回去」。这里把电流上限和对应功率
        #   一起写进模块配置，让守护进程按同一个目标执行。
        # ★ v2.9.3：①改走 ctl.sh pwrconf（只写配置、不重启守护）；
        #   ②即使直写节点失败也照样写配置 —— 有的机型节点被驱动锁死，
        #   但守护进程走 pmic-votable/DCHG_FCC 仍然能限流。
        _r=$(sh "$MODDIR/ext/pwrprobe.sh" set "$V" 2>/dev/null); _ok=$?
        _w=$(( (V * 5 + 999) / 1000 ))
        _s=$(sh "$CTL" pwrconf "$V" "$_w" 2>/dev/null)
        if [ "$_ok" -eq 0 ]; then
            printf '{"ok":1,"msg":"%s"}' "$(jstr "${_r}${_s:+ · $_s}")"
        else
            if [ -n "$_r" ]; then _m="直写节点失败：$_r"; else _m="没有可直接写的电流节点"; fi
            # ★ v3.8.2：节点没写成，但配置已生效（守护会按配置限流）——
            #   回 ok:1 让界面照常刷新，另带 warn:1 让前端用警示色说明「部分生效」
            printf '{"ok":1,"warn":1,"msg":"%s"}' "$(jstr "${_m}${_s:+ · $_s}")"
        fi
        exit 0
        ;;

    pwrrelease)
        # ★ v2.7：还原充电电流上限
        # ★ v2.9.3：同时把配置里的 MAX_FCC / CUS_PWR_W 还原成改之前的值，
        #   否则守护进程下一拍又会按「新上限」写回去，看起来像没还原。
        _r=$(sh "$MODDIR/ext/pwrprobe.sh" restore 2>/dev/null)
        _s=$(sh "$CTL" pwrrestore 2>/dev/null)
        printf '{"ok":1,"msg":"%s"}' "$(jstr "${_r:-已还原}${_s:+ · $_s}")"
        exit 0
        ;;

    logclear)
        _r=$(sh "$CTL" logclear 2>/dev/null)
        printf '{"ok":1,"msg":"%s"}' "$(jstr "${_r:-日志已清空}")"
        exit 0
        ;;

    log)
        N=$(qget "$QS" "n")
        is_int "$N" || N=40
        [ "$N" -ge 1 ] && [ "$N" -le 500 ] || N=40
        # 走 ctl.sh log：与守护写日志用同一个 $LOG（/data/adb/iqoo_gt.log）
        BODY=$(sh "$CTL" log "$N" 2>/dev/null)
        printf '{"ok":1,"data":"%s"}' "$(jstr "$BODY")"
        ;;
    meta)
        # 模块自身版本（前端不再写死版本号）
        _v=$(grep '^version=' "$MODDIR/module.prop" 2>/dev/null | head -n1 | cut -d= -f2)
        _c=$(grep '^versionCode=' "$MODDIR/module.prop" 2>/dev/null | head -n1 | cut -d= -f2)
        _n=$(grep '^name=' "$MODDIR/module.prop" 2>/dev/null | head -n1 | cut -d= -f2)
        case "$_c" in ''|*[!0-9]*) _c=0 ;; esac
        printf '{"ok":1,"version":"%s","versionCode":%s,"name":"%s"}' \
            "$(jstr "${_v:-未知}")" "$_c" "$(jstr "${_n:-iQOO GT}")"
        exit 0
        ;;
    update)
        # 检查更新：转发 ctl.sh update（对接 GitHub 仓库）
        # force=1 绕过 30 分钟缓存（用户手动点「重新检查」时用）
        if [ "$(qget "$QS" force)" = "1" ]; then
            _u=$(sh "$CTL" update force 2>/dev/null)
        else
            _u=$(sh "$CTL" update 2>/dev/null)
        fi
        case "$_u" in
            \{*) printf '%s' "$_u" ;;
            *) out_err "检查更新失败，稍后再试" ;;
        esac
        exit 0
        ;;
    # ---- AI 助手：配置 / 快照 / 分析 / 采纳 ----
    aiconf)
        sub=$(qget "$QS" "sub"); [ -n "$sub" ] || sub=get
        if [ "$sub" = "set" ]; then
            _args=""
            for _ak in API_URL API_KEY MODEL AI_TIMEOUT; do
                _av=$(qget "$QS" "$_ak")
                [ -n "$_av" ] && _args="$_args $_ak=$_av"
            done
            _r=$(sh "$CTL" ai-config set $_args 2>/dev/null)
            printf '%s' "${_r:-{\"ok\":0,\"err\":\"保存失败\"}}"
        else
            _r=$(sh "$CTL" ai-config get 2>/dev/null)
            printf '%s' "${_r:-{\"ok\":0,\"err\":\"读取失败\"}}"
        fi
        exit 0
        ;;
    aisnap)
        _r=$(sh "$CTL" ai-snap 2>/dev/null)
        case "$_r" in
            \{*) printf '%s' "$_r" ;;
            *)   out_err "快照采集失败（可能需要 root）" ;;
        esac
        exit 0
        ;;
    aianalyze)
        # 长耗时请求：后端按 AI_TIMEOUT 等待；前端需用单独的长超时通道调用。
        _r=$(sh "$CTL" ai-analyze 2>/dev/null)
        case "$_r" in
            \{*) printf '%s' "$_r" ;;
            *)   out_err "AI 分析无响应，检查接口地址/Key/网络" ;;
        esac
        exit 0
        ;;
    aiapply)
        apply=$(qget "$QS" "apply"); [ -n "$apply" ] || apply=params
        if [ "$apply" = "channels" ]; then
            _wl="VOT DCHG KEEPSOC BAT USB CMS VFCS PROTO PWR CHG_OFF CHG_OFF_VAL CHG_ON_VAL PWR_UNIT"
            _args=""
            for _wk in $_wl; do
                _wv=$(qget "$QS" "c_$_wk")
                [ -n "$_wv" ] && _args="$_args $_wk=$_wv"
            done
            [ -n "$_args" ] || { out_err "没有要采纳的通道建议"; exit 0; }
            _r=$(sh "$CTL" ai-apply-channels $_args 2>/dev/null)
        else
            _wl="LOW_PWR_W LOW_PWR_W_OFF LOW_T_UP LOW_T_DOWN LOW_T_UP_OFF LOW_T_DOWN_OFF CUS_PWR_W CUS_T_UP CUS_T_DOWN CUS_PWR_W_OFF CUS_T_UP_OFF CUS_T_DOWN_OFF CUS_FORCE_MAX CUS_FORCE_W CUS_BOOST_W CUS_BOOST_SOC CUS_BOOST_MARGIN CUS_BOOST_NODES BAL_PWR_W BAL_PWR_W_OFF BAL_T_UP BAL_T_DOWN BAL_T_UP_OFF BAL_T_DOWN_OFF MAX_FCC BOOST_MAX_SOC SCHED_OFF_DELAY SCHED_ON_DELAY RAMP_STEP_MA PROTO_MASK FCCC_ENABLE FCCC_MODE FCCC_TARGET_MA FCCC_TEMP_UP FCCC_TEMP_DOWN FCCC_DEADZONE FCCC_MAX_CLAMP"
            _args=""
            for _wk in $_wl; do
                _wv=$(qget "$QS" "p_$_wk")
                [ -n "$_wv" ] && _args="$_args $_wk=$_wv"
            done
            [ -n "$_args" ] || { out_err "没有要采纳的参数建议"; exit 0; }
            _r=$(sh "$CTL" ai-apply-params $_args 2>/dev/null)
        fi
        printf '%s' "${_r:-{\"ok\":0,\"err\":\"采纳失败\"}}"
        exit 0
        ;;
    ainodesclear)
        _r=$(sh "$CTL" ai-nodes-clear 2>/dev/null)
        printf '%s' "${_r:-{\"ok\":0,\"err\":\"清除失败\"}}"
        exit 0
        ;;

    device)
        # 纯设备信息（不依赖 root）
        pass_status
        ;;
    *)
        out_err "未知 act: $ACT"
        ;;
esac

exit 0
