#!/system/bin/sh
# ============================================================
#  Vivo iQOO充电管理 · 精简版 —— 一键诊断
#  用法：sh /data/adb/modules/iqoo_gt/ext/diag.sh
#  把输出整段发回来，就能定位"哪条路没通"
# ============================================================
MODDIR=${MODDIR:-/data/adb/modules/iqoo_gt}
VOT=/sys/kernel/debug/pmic-votable

echo "===== 1. 机型 ====="
for k in ro.product.model ro.product.vendor.model ro.product.vendor.marketname \
         ro.vivo.product.marketname ro.board.platform ro.hardware ro.soc.model \
         ro.product.manufacturer ro.build.version.release; do
    printf '%-30s %s\n' "$k" "$(getprop $k 2>/dev/null)"
done
printf '%-30s %s\n' '/proc/device-tree/model' "$(cat /proc/device-tree/model 2>/dev/null | tr -d '\000')"

echo ""
echo "===== 2. 模块认的机型 ====="
sh "$MODDIR/ext/modelgear.sh" detect 2>/dev/null
echo "（cache: $(cat /data/adb/iqoo_gt.modelcache 2>/dev/null | head -n1)）"
echo "（手动: $(cat /data/adb/iqoo_gt.model 2>/dev/null)）"

echo ""
echo "===== 3. nodes 落盘 ====="
cat /data/adb/iqoo_gt.nodes 2>/dev/null || echo "（没有 nodes 文件）"

echo ""
echo "===== 4. pmic-votable ====="
ls -l "$VOT" 2>/dev/null | head -40 || echo "（没有 $VOT，不是 vivo 通道机型）"

echo ""
echo "===== 4b. DCHG_FCC / keep_soc 目录明细（驱动上限就看这里）====="
for _d in "$VOT/DCHG_FCC" "$VOT/keep_soc" "$VOT/KEEP_CHG_SOC"; do
    [ -d "$_d" ] || continue
    echo "--- $_d ---"
    for _f in "$_d"/*; do
        [ -e "$_f" ] || continue
        if [ -f "$_f" ]; then
            printf '  %-22s %-10s %s\n' "${_f##*/}" "$(cat "$_f" 2>/dev/null | head -c 20)" \
                "$([ -w "$_f" ] && echo 可写 || echo 只读)"
        fi
    done
done

echo ""
echo "===== 4c. cms_class 目录（vivo 快充节点在这一层）====="
ls /sys/class/cms_class 2>/dev/null | head -40 || echo "（没有 cms_class）"

echo ""
echo "===== 5. 关键节点可写性 ====="
chk() {
    if [ -e "$1" ]; then
        if [ -w "$1" ]; then _w="可写"; else _w="只读"; fi
        printf '%-62s %-4s %s\n' "$1" "$_w" "$(cat "$1" 2>/dev/null | head -c 40)"
    else
        printf '%-62s 不存在\n' "$1"
    fi
}
chk "$VOT/DCHG_FCC/force_val"
chk "$VOT/DCHG_FCC/force_active"
chk "$VOT/keep_soc/force_val"
chk "$VOT/keep_soc/force_active"
chk "$VOT/KEEP_CHG_SOC/force_val"
chk "$VOT/keep_soc"
chk /sys/class/cms_class/disable_charge
chk /sys/class/cms_class/fchg_fcc_ma
chk /sys/class/cms_class/fchg_curr_max_ma
chk /sys/class/power_supply/battery/constant_charge_current_max
chk /sys/class/power_supply/battery/input_suspend

echo ""
echo "===== 6. 配置关键项 ====="
for k in MODE MAX_FCC P200_PWR_W P200_CAL EXT_T_UP EXT_T_DOWN HARD_T FCCC_ENABLE CUR_HARD_MA; do
    printf '%-14s %s\n' "$k" "$(sed -n "s/^$k=//p" /data/adb/iqoo_gt.conf 2>/dev/null | head -n1)"
done
echo "--- state ---"
for k in P200_TRIM CV_CEIL LITE_TMIG LITE_FCCMIG; do
    printf '%-14s %s\n' "$k" "$(sed -n "s/^$k=//p" /data/adb/iqoo_gt.state 2>/dev/null | head -n1)"
done

echo ""
echo "===== 7. 实时读数 ====="
for p in battery/current_now battery/voltage_now battery/temp usb/current_now usb/voltage_now battery/capacity battery/status; do
    printf '%-26s %s\n' "$p" "$(cat "/sys/class/power_supply/$p" 2>/dev/null | head -c 40)"
done

echo ""
echo "===== 8. 守护进程 ====="
if [ -f /data/adb/iqoo_gt.pid ]; then
    _p=$(cat /data/adb/iqoo_gt.pid 2>/dev/null)
    printf 'pid=%s ' "$_p"
    if [ -d "/proc/$_p" ]; then echo "运行中"; else echo "已退出"; fi
else
    echo "（没有 pid 文件）"
fi
echo "--- 最近日志 ---"
tail -n 25 /data/adb/iqoo_gt.log 2>/dev/null || echo "（没有日志）"

echo ""
echo "===== DONE ====="
