#!/system/bin/sh
# v3.8.2 充电上限释放回归测试（不需要 root / 手机）
# 只验证纯逻辑 + 释放动作，不碰真实 sysfs。

HERE=$(cd "${0%/*}" && pwd)
LIB="$HERE/../lib.sh"
[ -f "$LIB" ] || LIB="$HERE/lib.sh"
T=$(mktemp -d /tmp/iqoo_test.XXXXXX) || exit 1
trap 'rm -rf "$T"' EXIT
CC_CONF=$T/conf; CC_STATE=$T/state; CC_PIDF=$T/pid; CC_LOG=$T/log; CC_CSV=$T/csv
export CC_CONF CC_STATE CC_PIDF CC_LOG CC_CSV
. "$LIB" || exit 1

# 覆盖真实节点操作，全部记到内存
KEEP_RC=0; KEEP_CALLS=0; UPPER_CALLED=""
keep_off() { KEEP_CALLS=$((KEEP_CALLS+1)); return "$KEEP_RC"; }
upper_set() { UPPER_CALLED=$1; }
state_set() { printf '%s' "${2-}" > "$T/st.$1"; }
state_get() { cat "$T/st.$1" 2>/dev/null; }
log() { :; }

PASS=0; FAIL=0
ok() { PASS=$((PASS+1)); printf 'PASS  %s\n' "$1"; }
ng() { FAIL=$((FAIL+1)); printf 'FAIL  %s（%s）\n' "$1" "$2"; }

# run <名称> <上限> <电量> <来源> <温度> <硬停线> <keep返回> <期望rc> <期望DIRECT> <期望来源> <期望SOC_HOLD> <期望keep调用>
run() {
    _name=$1; _sl=$2; _soc=$3; _src=$4; _tb=$5; _ht=$6; _krc=$7
    _want_rc=$8; _want_dir=$9; _want_src=${10}; _want_hold=${11}; _want_keep=${12}
    DIRECT=1; SOC_HOLD=1; EV=""; ORIG=100; KEEP_RC=$_krc; KEEP_CALLS=0; UPPER_CALLED=""
    printf '%s' "$_src" > "$T/st.DIRECT_SRC"
    soc_limit_apply "$_sl" "$_soc" "$_src" "$_tb" "$_ht"; _rc=$?
    _src_now=$(cat "$T/st.DIRECT_SRC" 2>/dev/null)
    _err="rc=$_rc direct=$DIRECT src=$_src_now hold=$SOC_HOLD keep=$KEEP_CALLS upper=$UPPER_CALLED"
    [ "$_rc" = "$_want_rc" ] && [ "$DIRECT" = "$_want_dir" ] && [ "$_src_now" = "$_want_src" ] && \
    [ "$SOC_HOLD" = "$_want_hold" ] && [ "$KEEP_CALLS" = "$_want_keep" ] && ok "$_name" || ng "$_name" "$_err"
}

# 场景 1：80% 停充，42℃，关闭上限 → 立即释放
run "关上限·42℃应释放"        0  80 soc 420 470 0 1 0 ""  0 1
# 场景 2：80% 停充，48℃（≥硬停线），关闭上限 → keep 不动，交给温度
run "关上限·48℃交给温度"      0  80 soc 480 470 0 2 1 temp 0 0
# 场景 3：80% 停充，42℃，上限抬到 90 → 释放
run "抬上限·42℃应释放"       90 80 soc 420 470 0 1 0 ""  0 1
# 场景 4：上限 90，电量 95 → 继续停
run "到点仍停充"              90 95 soc 420 470 0 0 1 soc 1 0
# 场景 5：释放失败 → 保持原状，下一拍重试
run "释放失败保持原状"         0  80 soc 420 470 1 3 1 soc 1 1
# 场景 6：温度停充，关上限不误放
run "温度停充不受上限影响"     0  80 temp 420 470 0 0 1 temp 1 0
# 场景 7：没有硬停线（HARD_T=0），关上限应释放
run "无硬停线·关上限释放"      0  80 soc 380 0   0 1 0 ""  0 1

printf '\n%d passed, %d failed\n' "$PASS" "$FAIL"
[ "$FAIL" = "0" ]
