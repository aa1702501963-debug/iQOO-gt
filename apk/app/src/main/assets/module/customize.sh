#!/system/bin/sh
# ============================================================
#  Vivo iQOO充电管理、温度伪装  —— 充电控制与温控策略引擎（整合版）
#  作者：雪花
#  ------------------------------------------------------------
#  本文件含 GPLv3 上游代码：Copyright (c) 2026 雪花
#  许可见 README 与 COPYING；本项目完全免费，花钱买到的都是被骗了。
# ============================================================
# 安装时执行（KernelSU / Magisk 用 sh 调用，不依赖可执行位）
#
# ★ 设计原则：全平台通用，不为任何单一机型定制 ★
#   安装流程会先探测「SoC 平台 + 机型 + 实际节点」，再按平台套用保守参数：
#     高通骁龙 / 联发科天玑 / 三星 Exynos / 华为麒麟 / 紫光展锐 / 未知平台
#   探测失败也继续安装（走最保守的通用档），绝不中止。
# ============================================================
ui_print() { echo "$1"; }

MODPATH=${MODPATH:-${0%/*}}
# ============================================================
#  【不要设 SKIPUNZIP=1】
#
#  KernelSU / APatch / Magisk 都会在调用 update-binary 之前，
#  把模块包的完整内容解压到 MODPATH
#  （通常是 /data/adb/modules_update/<id>），并导出 MODPATH。
#
#  历史版本曾在此设 SKIPUNZIP=1 试图阻止 Magisk 删文件，
#  但那会让管理器跳过解包，MODPATH 里只剩 update-binary，
#  profiles/detect.sh 与 webroot/ 全部缺失，收尾时抛出
#  “No such file or directory (os error 2)” 导致刷写失败。
#  因此这里绝不能再设该变量。
# ============================================================
# 注意：ui_print() 只在此处定义一次（见上方第 20 行）。
# 历史版本在 SKIPUNZIP 注释块后又重复定义了一次（v1.0.3 已删除），
# 两处实现完全相同，重复定义只会让后续维护误以为两处可分别改动。
STATE=/data/adb/iqoo_gt.state
CONF=/data/adb/iqoo_gt.conf
LEGACY_STATE=/data/adb/charging_control.state
LEGACY_CONF=/data/adb/charging_control.conf
export MODDIR="$MODPATH" CONF STATE

ui_print "======================================"
ui_print "   Vivo iQOO充电管理、温度伪装  v$(grep '^version=' "$MODPATH/module.prop" 2>/dev/null | cut -d= -f2 | sed "s/^v//")"
ui_print "   作者：雪花"
ui_print "======================================"

# 统一给脚本加可执行位（Windows 打的 zip 会丢 Unix 权限）
chmod 755 "$MODPATH"/*.sh 2>/dev/null
chmod 755 "$MODPATH"/ext/*.sh 2>/dev/null
chmod 755 "$MODPATH"/webroot/*.sh 2>/dev/null
chmod 755 "$MODPATH"/profiles/*.sh 2>/dev/null

# ---------------- 二进制可执行位 + 架构校验 ----------------
for b in tpoff fanctld; do
    [ -f "$MODPATH/ext/$b" ] && chmod 755 "$MODPATH/ext/$b" 2>/dev/null
done
_arch=$(uname -m 2>/dev/null)
if [ "$_arch" != "aarch64" ]; then
    ui_print "- 提示：当前架构 $_arch 不是 aarch64，风扇控制组件用不了；充电保护和温度伪装不受影响"
fi

# ============================================================
#  ① 平台 / 机型检测
# ============================================================
ui_print ""
ui_print "- 正在检测设备平台…"
if [ -f "$MODPATH/profiles/detect.sh" ]; then
    . "$MODPATH/profiles/detect.sh"
    detect_platform
    ui_print "  |- 平台   : ${PLAT_NAME}（${PLAT}）"
    ui_print "  |- SoC    : ${SOC_MODEL:-未识别}"
    ui_print "  |- 机型   : ${BRAND} ${MODEL} / ${DEVICE}"
    ui_print "  |- 厂商档 : ${VENDOR_NAME:-通用}（${VENDOR:-other}）"
    case "${VENDOR:-other}" in
        xiaomi)
            ui_print "  |- 小米适配 : 停充走 input_suspend，限流走 constant_charge_current"
            ui_print "  |            （CHARGER_FCC 的 force_active 只读，不启用真直驱）"
            ;;
        vivo)
            ui_print "  |- vivo 适配 : 具备 pmic-votable 通道，可用真直驱"
            ;;
        *)
            ui_print "  |- 通用适配 : 按标准 power_supply 节点工作，探测到哪个用哪个"
            ;;
    esac
else
    PLAT=unknown; PLAT_NAME="未知平台"; SOC_MODEL=""; BRAND="unknown"; MODEL="unknown"; DEVICE="unknown"
    VENDOR=other; VENDOR_NAME="通用"
    ui_print "  |- 缺少 profiles/detect.sh，按通用模式安装"
fi

# ============================================================
#  ② 从旧模块 charging_control 迁移（幂等）
# ============================================================
migrated=""
for pair in "$LEGACY_CONF:$CONF" "$LEGACY_STATE:$STATE"; do
    old=${pair%%:*}; new=${pair##*:}
    if [ -f "$old" ] && [ ! -f "$new" ]; then
        cp -f "$old" "$new" 2>/dev/null && migrated="$migrated $(basename "$old")"
    fi
done
[ -n "$migrated" ] && ui_print "- 已从旧版 charging_control 迁移:$migrated"

for f in nodes policies.json ai.conf; do
    if [ -f "/data/adb/charging_control.$f" ] && [ ! -f "/data/adb/iqoo_gt.$f" ]; then
        cp -f "/data/adb/charging_control.$f" "/data/adb/iqoo_gt.$f" 2>/dev/null && \
            ui_print "- 已迁移 $f"
    fi
done
if [ -d /data/adb/charging_control/bin ] && [ ! -d /data/adb/iqoo_gt/bin ]; then
    mkdir -p /data/adb/iqoo_gt/bin 2>/dev/null
    cp -f /data/adb/charging_control/bin/jq /data/adb/iqoo_gt/bin/jq 2>/dev/null && \
        ui_print "- 已复用已缓存的 jq 策略引擎"
fi

# ============================================================
#  ③ 按平台写入配置档（不覆盖用户已有值）
# ============================================================
# 安装即生成完整默认配置（非空文件）：后续每次更改都落盘到这份配置，
# 退出重进读回的就是配置里的值，不会回到旧默认。已有用户配置保留不覆盖。
. "$MODPATH/lib.sh" 2>/dev/null
ensure_conf
if command -v apply_profile >/dev/null 2>&1; then
    apply_profile
    _pa=$(sed -n 's/^PROFILE_ADDED=//p' "$STATE" 2>/dev/null | head -n1)
    _pu=$(sed -n 's/^PROFILE_UPDATED=//p' "$STATE" 2>/dev/null | head -n1)
    _pk=$(sed -n 's/^PROFILE_KEPT=//p' "$STATE" 2>/dev/null | head -n1)
    _pp=$(sed -n 's/^PROFILE=//p' "$STATE" 2>/dev/null | head -n1)
    ui_print "- 已套用配置档：${VENDOR:-other}/${_pp:-$PLAT}（新增 ${_pa:-0} / 更新 ${_pu:-0} / 保留自改 ${_pk:-0}）"
    if [ -n "$_pk" ] && [ "$_pk" != "0" ]; then
        ui_print "  你手动改过的 $_pk 项参数已保留，未被平台默认值覆盖。"
    fi
else
    ui_print "- 未加载配置档，使用内置默认值"
fi

# ---- v1.3.0 低温档默认值迁移：只改仍是旧默认值的项 ----
# 旧版本的低温档功率（18/20/30/35/40/45W）统一收到 15W 以内；
# 用户自己填过的其它数值一律保留。
_mig=0
if [ -f "$CONF" ]; then
    for _k in LOW_PWR_W LOW_PWR_W_OFF; do
        _old=$(sed -n "s/^${_k}=//p" "$CONF" 2>/dev/null | head -n1)
        case "$_old" in
            18|20|30|35|40|45)
                sed -i "s/^${_k}=${_old}$/${_k}=15/" "$CONF" 2>/dev/null && _mig=1 ;;
        esac
    done
fi
[ "$_mig" = "1" ] && ui_print "- 低温慢充功率已更新：15W 以内（你手动改过的其它数值不会被覆盖）"

# ---- v2.9.1：「自己调」档改回按功率上限执行 ----
# 旧默认 CUS_FORCE_MAX=1 会让「自定义功率上限」完全失效（永远走最大电流），
# 而这个开关以前在界面上根本不存在，所以现存配置里的 1 基本都是旧默认值。
if ! grep -q '^FORCE_MAX_MIGRATED=' "$STATE" 2>/dev/null; then
    _fm=$(sed -n 's/^CUS_FORCE_MAX=//p' "$CONF" 2>/dev/null | head -n1)
    if [ "$_fm" = "1" ]; then
        sed -i 's/^CUS_FORCE_MAX=1$/CUS_FORCE_MAX=0/' "$CONF" 2>/dev/null
        ui_print "- 「自己调」档已改为按功率上限执行（旧版强制最大电流，功率设置无效）"
    fi
    echo "FORCE_MAX_MIGRATED=1" >> "$STATE" 2>/dev/null
fi

# ============================================================
#  ④ 探测本机实际节点（决定功能可用性，仅记录不阻断）
# ============================================================
if command -v probe_nodes >/dev/null 2>&1; then
    ui_print ""
    ui_print "- 节点探测结果（1=可用 0=不可用）："
    _probe_out=$(probe_nodes 2>/dev/null)
    echo "$_probe_out" | while IFS= read -r _l; do
        [ -n "$_l" ] && ui_print "  |- $_l"
    done
    # 先删旧探测键再写入，避免 state 里堆积重复项
    for _k in BAT VOT DCHG KEEPSOC CMS VFCS CCL CUT ICL COOL TZ CHGSTOP; do
        sed -i "/^$_k=/d" "$STATE" 2>/dev/null
    done
    echo "$_probe_out" >> "$STATE" 2>/dev/null
fi

# ============================================================
#  ④.1 刷入时就把 WebUI 要用的接口缓存好（v3.9.0）
# ------------------------------------------------------------
#  旧版 WebUI 每次进入都要重新跑 status 里的节点探测 / 机型识别，
#  首屏慢，CPU 也高。这里在刷入阶段算一次，之后 WebUI 直接读文件。
# ============================================================
ui_print ""
ui_print "- 正在缓存本机节点与机型接口…"
# 电流节点先真写原值探测一次；caps 再根据 pwr.cache 判断强制电流是否可用。
sh "$MODPATH/ext/pwrprobe.sh" scan >/dev/null 2>&1
sh "$MODPATH/ctl.sh" refreshcaps install >/dev/null 2>&1
sh "$MODPATH/ext/modelgear.sh" refresh >/dev/null 2>&1
if [ -f /data/adb/iqoo_gt.caps ]; then
    ui_print "- 接口缓存完成：$(sed -n 's/^FORCE_NODE_OK=/强制电流可用=/p;s/^EXTRA_NODES=/额外节点=/p' /data/adb/iqoo_gt.caps 2>/dev/null | tr '\n' ' ')"
else
    ui_print "- 接口缓存将在首次开机时自动补全"
fi
# 把最终选中的三个控制节点直接打出来：以后换机型/换内核，一眼能看出用的是哪条通道
_nod=/data/adb/iqoo_gt.nodes
if [ -f "$_nod" ]; then
    _npw=$(sed -n 's|^PWR=||p' "$_nod" 2>/dev/null | head -n1)
    _nchg=$(sed -n 's|^CHG_OFF=||p' "$_nod" 2>/dev/null | head -n1)
    _nrel=$(sed -n 's|^DCHG=||p' "$_nod" 2>/dev/null | head -n1)
    ui_print "- 控制通道：限流 ${_npw:-未找到} / 停充 ${_nchg:-未找到} / 直驱 ${_nrel:-无（仅限流）}"
fi

# ============================================================
#  ⑤ 策略引擎状态提示
# ============================================================
ui_print ""
_js=$(sh "$MODPATH/ctl.sh" jq-status 2>/dev/null)
case "$_js" in
    ready*)  ui_print "- 策略解析组件 jq：已就绪 $(echo "$_js" | sed 's/^ready //;s/ size=.*//')" ;;
    broken*) ui_print "- 策略解析组件 jq：文件存在但无法执行（架构不符？）" ;;
    *)       ui_print "- 策略解析组件 jq：未安装（仅自定义策略文件需要；核心充电/温控功能不依赖它）" ;;
esac

# ============================================================
#  ⑥ 增强层配置（默认全关）
# ============================================================
# 配置放 /data/adb（升级模块不会被覆盖）；已有就保留用户设置
if [ ! -f /data/adb/iqoo_gt.ext.conf ]; then
    # 兼容：若旧版模块目录里有用户改过的 enhance.conf，顺手迁移
    if [ -f /data/adb/modules/iqoo_gt/ext/enhance.conf ]; then
        cp -f /data/adb/modules/iqoo_gt/ext/enhance.conf /data/adb/iqoo_gt.ext.conf 2>/dev/null
    else
        cp -f "$MODPATH/ext/enhance.conf.default" /data/adb/iqoo_gt.ext.conf 2>/dev/null
    fi
fi

# ============================================================
#  ⑦ 记录原厂充电上限（多平台探测，找不到就留空并降级）
# ============================================================
ORIG=$(settings get secure smart_charge_upper_value 2>/dev/null)
# 只认 vivo 的 smart_charge_upper_value；读不到/非数字就留空（卸载/释放时不会往系统设置里写任何值）
case "$ORIG" in ''|null|*[!0-9]*) ORIG="" ;; esac

if grep -q '^ORIG_UPPER=' "$STATE" 2>/dev/null; then
    ui_print "- 保留已有原厂充电上限记录 = $(sed -n 's/^ORIG_UPPER=//p' "$STATE" | head -n1)"
elif [ -n "$ORIG" ]; then
    sed -i '/^ORIG_UPPER=/d' "$STATE" 2>/dev/null
    echo "ORIG_UPPER=$ORIG" >> "$STATE" 2>/dev/null
    ui_print "- 记录到官方充电上限 = $ORIG （切「原厂」时还原此值）"
else
    sed -i '/^ORIG_UPPER=/d' "$STATE" 2>/dev/null
    echo "ORIG_UPPER=" >> "$STATE" 2>/dev/null
    ui_print "- 本机无原厂充电上限开关（非 vivo 系常见）=> 该项功能自动跳过"
fi

# ============================================================
#  ⑧ 平台相关的能力提示（真实可用性，不夸大）
# ============================================================
ui_print ""
case "$PLAT" in
    qcom)
        ui_print "- 骁龙平台：若本机为 vivo/iQOO，将优先使用 pmic-votable 真直驱；"
        ui_print "  其他厂商机型自动改用标准 power_supply 限流通道。" ;;
    mtk)
        ui_print "- 天玑平台：无 pmic-votable，直驱依赖标准停充节点探测；"
        ui_print "  温度墙已适配 mtkts* 热区族，电流上限默认保守（6000mA）。" ;;
    exynos)
        ui_print "- Exynos 平台：使用标准 power_supply 通道，参数取保守值。" ;;
    kirin)
        ui_print "- 麒麟平台：使用标准 power_supply 通道，参数取保守值。" ;;
    *)
        ui_print "- 未识别平台：已套用最保守通用档（4500mA / 43℃ 转直驱）。"
        ui_print "  建议装好后在网页端确认读数正常再自行调整。" ;;
esac

ui_print ""
ui_print "- 默认档位：原厂（不干预任何节点）"
ui_print "- 增强层：全部关闭（温度伪装/风扇/温控服务需手动开启）"
ui_print "- 用法：管理器 -> 模块 -> Vivo iQOO充电管理、温度伪装 -> 打开「网页端」"
ui_print "- 终端： sh $MODPATH/ctl.sh status"
ui_print ""
ui_print "- 免责：修改充电行为有风险，温度保护失效可能导致电池损坏。"
ui_print "        作者 雪花 不对任何硬件损坏承担责任。"