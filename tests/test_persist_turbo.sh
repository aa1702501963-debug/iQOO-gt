#!/system/bin/sh
# 持久化 + 极速快充满档 离线回归测试（不需要 root / 手机 / 联网）
# 验证：
#   · 安装/空配置时 ensure_conf 生成完整默认配置；写入多键后从配置回读一致，注释与其它键不丢
#   · 切到极速快充（MODE=2）可拉满项写到最大；温度软墙 / FCCC 降档线 / 硬停温度保持不动

HERE=$(cd "${0%/*}" && pwd)
CTL="$HERE/../ctl.sh"
LIB="$HERE/../lib.sh"
[ -f "$CTL" ] || { echo "找不到 ctl.sh"; exit 1; }

T=$(mktemp -d /tmp/iqoo_pt.XXXXXX) || exit 1
trap 'rm -rf "$T"' EXIT
export CC_CONF=$T/conf CC_STATE=$T/state CC_NODES=$T/nodes CC_CAPS=$T/caps \
       CC_SNAP=$T/snap.json CC_LOG=$T/log CC_AI_NODES=$T/ai-nodes.conf \
       CC_AI_CONF=$T/ai.conf CC_AI_REQ=$T/ai-req.json CC_AI_KEY=$T/ai.key

PASS=0; FAIL=0
ok() { PASS=$((PASS+1)); printf 'PASS  %s\n' "$1"; }
ng() { FAIL=$((FAIL+1)); printf 'FAIL  %s（%s）\n' "$1" "$2"; }

run() { sh "$CTL" "$@" 2>/dev/null; }
# 从配置文件直接取键值
cget() { sed -n "s/^$1=//p" "$CC_CONF" 2>/dev/null | head -n1; }

# ---------- 一、持久化 ----------
# 1. 空配置 → ensure_conf 生成完整默认（关键键都在，文件非空）
. "$LIB" || exit 1
ensure_conf
[ -s "$CC_CONF" ] && ok "默认配置已生成（非空）" || ng "默认配置已生成" "CONF 为空"
for _k in MODE MAX_FCC HARD_T CUS_PWR_W FCCC_ENABLE CUS_BOOST_NODES; do
    [ -n "$(cget "$_k")" ] && continue
    ng "默认配置含 $_k" "缺失"
done
ok "默认配置关键键齐全"

# 2. saveparams 多键写入后回读一致
run saveparams CUS_PWR_W=35 MAX_FCC=20000 HARD_T=480 CUS_T_UP=420
[ "$(cget CUS_PWR_W)" = "35" ]   && ok "功率上限写盘回读一致" || ng "功率上限写盘回读" "$(cget CUS_PWR_W)"
[ "$(cget MAX_FCC)" = "20000" ] && ok "最大电流写盘回读一致" || ng "最大电流写盘回读" "$(cget MAX_FCC)"
[ "$(cget HARD_T)" = "480" ]    && ok "硬停温度写盘回读一致" || ng "硬停温度写盘回读" "$(cget HARD_T)"
[ "$(cget CUS_T_UP)" = "420" ]  && ok "停充温度写盘回读一致" || ng "停充温度写盘回读" "$(cget CUS_T_UP)"

# 3. 写入不丢其它既有键、注释行保留
[ -n "$(cget MODE)" ] && ok "写入后其它既有键未丢失" || ng "既有键未丢失" "MODE 丢了"
[ "$(grep -c '^#' "$CC_CONF" 2>/dev/null)" -gt 0 ] && ok "配置注释行保留" || ng "注释行保留" "无注释"

# ---------- 二、极速快充（MODE=2）满档 ----------
run mode 2
[ "$(cget MODE)" = "2" ] && ok "已切到极速快充档" || ng "切档" "MODE=$(cget MODE)"

# 4. 可拉满项全部写到最大值（极速档就是要拉满）
_turbo="MAX_FCC=30000 FCCC_ENABLE=1 FCCC_TARGET_MA=30000 FCCC_MAX_CLAMP=0 FCCC_DEADZONE=0 CUS_BOOST_W=300 CUS_BOOST_SOC=100 BOOST_MAX_SOC=100 CUS_BOOST_NODES=1"
for _kv in $_turbo; do
    _tk=${_kv%%=*}; _tv=${_kv#*=}
    [ "$(cget "$_tk")" = "$_tv" ] || ng "满档 $_tk" "实际=$(cget "$_tk") 期望=$_tv"
done
ok "极速快充可拉满项已全部写到最大值"

# 5. 温度保护未被满档改动：硬停温度保留进入极速档前的值（第 2 步写的 480），不被重置
[ "$(cget HARD_T)" = "480" ]    && ok "硬停温度保留原值未被满档改动" || ng "硬停温度未动" "$(cget HARD_T)"
[ "$(cget EXT_T_UP)" = "450" ]  && ok "极速档软温度墙未动" || ng "软温度墙未动" "$(cget EXT_T_UP)"
[ "$(cget EXT_T_DOWN)" = "420" ] && ok "极速档恢复温度未动" || ng "恢复温度未动" "$(cget EXT_T_DOWN)"
[ "$(cget FCCC_TEMP_UP)" = "430" ]   && ok "FCCC 降档温度线未动" || ng "FCCC 降档线未动" "$(cget FCCC_TEMP_UP)"
[ "$(cget FCCC_TEMP_DOWN)" = "400" ] && ok "FCCC 恢复温度线未动" || ng "FCCC 恢复线未动" "$(cget FCCC_TEMP_DOWN)"
[ "$(cget FCCC_MODE)" = "3" ]   && ok "FCCC 策略模式未动" || ng "FCCC 模式未动" "$(cget FCCC_MODE)"

# 5.1 同一批里有一项越界时，其余合法项仍要写进去（不能整批保存失败）
run saveparams CUS_PWR_W=42 MAX_FCC=999999 CUS_T_UP=430 >/dev/null
[ "$(cget CUS_PWR_W)" = "42" ] && ok "同批非法项不影响合法项落盘" || ng "同批落盘" "CUS_PWR_W=$(cget CUS_PWR_W)"
[ "$(cget MAX_FCC)" = "30000" ] && ok "越界电流被跳过、未写入脏值" || ng "越界电流" "$(cget MAX_FCC)"

# 6. 切回原厂档，MODE 落盘为 4
run mode 4
[ "$(cget MODE)" = "4" ] && ok "切回原厂档落盘 MODE=4" || ng "切回原厂" "MODE=$(cget MODE)"

printf '\n%d passed, %d failed\n' "$PASS" "$FAIL"
[ "$FAIL" = "0" ]
