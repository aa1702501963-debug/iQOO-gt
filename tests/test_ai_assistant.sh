#!/system/bin/sh
# v4.3.0 AI 助手离线回归测试（不需要 root / 手机 / 联网）
# 验证：快照采集、配置读写掩码、参数白名单拒绝档位/硬停温度、
#       通道路径候选清单校验、清除通道覆盖。

HERE=$(cd "${0%/*}" && pwd)
CTL="$HERE/../ctl.sh"
[ -f "$CTL" ] || { echo "找不到 ctl.sh"; exit 1; }

T=$(mktemp -d /tmp/iqoo_ai.XXXXXX) || exit 1
trap 'rm -rf "$T"' EXIT
export CC_CONF=$T/conf CC_STATE=$T/state CC_NODES=$T/nodes CC_CAPS=$T/caps \
       CC_SNAP=$T/snap.json CC_AI_NODES=$T/ai-nodes.conf CC_AI_CONF=$T/ai.conf \
       CC_AI_REQ=$T/ai-req.json CC_AI_KEY=$T/ai.key CC_LOG=$T/log

PASS=0; FAIL=0
ok() { PASS=$((PASS+1)); printf 'PASS  %s\n' "$1"; }
ng() { FAIL=$((FAIL+1)); printf 'FAIL  %s（%s）\n' "$1" "$2"; }

run() { sh "$CTL" "$@" 2>/dev/null; }
field() { printf '%s' "$1" | sed -n "s/.*\"$2\":[\"']\?\([^,\"'}]*\)[\"']\?,.*/\1/p"; }
count() { printf '%s' "$1" | sed -n "s/.*\"$2\":\([0-9][0-9]*\).*/\1/p"; }

# 1. 快照：含设备/读数/节点/参数四段，且候选数组存在
SNAP=$(run ai-snap)
case "$SNAP" in
    *'"device"'*'"reading"'*'"nodes"'*'"params"'*) ok "快照四段齐全" ;;
    *) ng "快照四段齐全" "$(printf '%s' "$SNAP" | cut -c1-120)" ;;
esac
case "$SNAP" in *'"candidates"') ;; *) case "$SNAP" in *'"candidates":['*) ok "快照候选表存在" ;; *) ng "快照候选表存在" "缺 candidates" ;; esac ;; esac

# 2. 配置写入与回显（Key 只回掩码，不回明文）
run ai-config set API_URL=https://api.example.com/v1 MODEL=test-model AI_TIMEOUT=30 'API_KEY=sk-abcd1234efgh' >/dev/null
CFG=$(run ai-config get)
[ "$(field "$CFG" url)" = "https://api.example.com/v1" ] && ok "配置回显接口地址" || ng "配置回显接口地址" "$CFG"
[ "$(field "$CFG" model)" = "test-model" ] && ok "配置回显模型" || ng "配置回显模型" "$CFG"
[ "$(count "$CFG" timeout)" = "30" ] && ok "配置回显超时" || ng "配置回显超时" "$CFG"
case "$CFG" in *'"hasKey":1'*) ok "Key 已设置标记" ;; *) ng "Key 已设置标记" "$CFG" ;; esac
case "$CFG" in *"efgh"*) ok "Key 仅显示后四位掩码" ;; *) ng "Key 仅显示后四位掩码" "$CFG" ;; esac
case "$CFG" in *"sk-abcd1234"*) ng "Key 明文泄漏" "$CFG" ;; *) ok "Key 明文未泄漏" ;; esac

# 3. 参数采纳：合法项采纳；档位 MODE / 硬停温度 HARD_T 必须拒绝
PR=$(run ai-apply-params CUS_PWR_W=35 MAX_FCC=20000 HARD_T=500 MODE=2)
[ "$(count "$PR" appliedCount)" = "2" ] && ok "合法参数采纳 2 项" || ng "合法参数采纳 2 项" "$PR"
[ "$(count "$PR" rejectedCount)" = "2" ] && ok "越权参数拒绝 2 项" || ng "越权参数拒绝 2 项" "$PR"
case "$PR" in *'"key":"HARD_T"'*'"key":"MODE"'*) ok "拒绝项为硬停温度与档位" ;; *) ng "拒绝项为硬停温度与档位" "$PR" ;; esac

# 4. 通道采纳：离线环境候选清单为空，任何 /sys 路径都应被拒（不在候选清单）
CR=$(run ai-apply-channels BAT=/sys/class/power_supply/battery)
[ "$(count "$CR" appliedCount)" = "0" ] && ok "通道未越权采纳" || ng "通道未越权采纳" "$CR"
case "$CR" in *"路径不在本机候选清单"*) ok "通道候选清单校验生效" ;; *) ng "通道候选清单校验生效" "$CR" ;; esac

# 5. 清除通道覆盖：不报错且移除覆盖文件
run ai-nodes-clear >/dev/null 2>&1
[ -f "$CC_AI_NODES" ] && ng "清除后覆盖文件仍在" "$CC_AI_NODES" || ok "清除通道覆盖成功"

printf '\n%d passed, %d failed\n' "$PASS" "$FAIL"
[ "$FAIL" = "0" ]
