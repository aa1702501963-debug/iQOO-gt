#!/system/bin/sh
# ============================================================
#  Vivo iQOO充电管理、温度伪装 —— 卸载脚本
#  作者：雪花
#  ------------------------------------------------------------
#  原则：
#   1) 先停守护进程，再把被我们改过的节点恢复原值（安全第一）。
#   2) 默认**保留**用户配置（/data/adb/iqoo_gt.conf 等），
#      以便重装后延续用户的调参；只有用户手动删除才清空。
#   3) 任何一步失败都不阻断其余步骤。
# ============================================================
MODDIR=${0%/*}
[ -f "$MODDIR/module.prop" ] || MODDIR=/data/adb/modules/iqoo_gt

LOG=/data/adb/iqoo_gt.log
log() {
    echo "$(date '+%H:%M:%S') $*" >> "$LOG" 2>/dev/null
    _lsz=$(wc -c < "$LOG" 2>/dev/null)
    if [ "${_lsz:-0}" -gt 65536 ]; then
        tail -n 300 "$LOG" > "$LOG.tmp" 2>/dev/null && mv -f "$LOG.tmp" "$LOG" 2>/dev/null
    fi
}

log "开始卸载模块"

# ---------------- 1) 停止守护进程 ----------------
_pid=$(cat /data/adb/iqoo_gt.pid 2>/dev/null)
if [ -n "$_pid" ] && [ -d "/proc/$_pid" ]; then
    _cmd=$(tr '\0' ' ' < "/proc/$_pid/cmdline" 2>/dev/null)
    case "$_cmd" in
        *daemon.sh*) kill "$_pid" 2>/dev/null ;;
    esac
fi
# 兜底：扫一遍全部 daemon.sh（只杀指向本模块目录的）
for _p in /proc/[0-9]*; do
    _pp=${_p#/proc/}
    _cc=$(tr '\0' ' ' < "$_p/cmdline" 2>/dev/null)
    case "$_cc" in
        *iqoo_gt*daemon.sh*) kill "$_pp" 2>/dev/null ;;
    esac
done
rm -f /data/adb/iqoo_gt.pid 2>/dev/null
log "守护进程已停止"
# ---------------- 2) 停止增强层（tpoff 会自行还原温度、fanctld 停转） ----------------
if [ -f "$MODDIR/ext/enhance.sh" ]; then
    sh "$MODDIR/ext/enhance.sh" stop >/dev/null 2>&1
    log "温度伪装/风扇等增强功能已停止"
fi

# 守护被 TERM 后要等一拍才执行清理；这里不依赖它，直接释放内核里的接管项
if [ -f "$MODDIR/ctl.sh" ]; then
    sh "$MODDIR/ctl.sh" stop >/dev/null 2>&1
    log "已放开停充、限流、协议接管，充电上限恢复原厂"
fi

# ---------------- 3) 恢复被改写的节点 ----------------
# 有备份值就写回，没有就跳过（绝不做猜测性写入）
STATE=/data/adb/iqoo_gt.state
NODES=/data/adb/iqoo_gt.nodes
BAK=/data/adb/iqoo_gt.restore

if [ -f "$BAK" ]; then
    while IFS='=' read -r _path _val; do
        case "$_path" in
            ''|'#'*) continue ;;
        esac
        # 路径白名单校验，防止恢复任意文件
        case "$_path" in
            /sys/*) ;;
            *) continue ;;
        esac
        case "$_path" in
            *[!A-Za-z0-9_/.-]*) continue ;;
        esac
        [ -w "$_path" ] || continue
        echo "$_val" > "$_path" 2>/dev/null && log "已还原一个充电设置"
    done < "$BAK"
fi

# vivo 系：把充电上限还原成安装时记录的原厂值
_orig=$(sed -n 's/^ORIG_UPPER=//p' "$STATE" 2>/dev/null | head -n1)
case "$_orig" in
    ''|*[!0-9]*) ;;
    *)
        if command -v settings >/dev/null 2>&1; then
            settings put secure smart_charge_upper_value "$_orig" 2>/dev/null && \
                log "已还原原厂充电上限（${_orig} 毫安）"
        fi
        ;;
esac

# ---------------- 4) 清理运行时文件（保留用户配置） ----------------
# 保留：iqoo_gt.conf / iqoo_gt.state / iqoo_gt.nodes / iqoo_gt.ai.conf / bin/
# 清理：快照、临时合并表、pid
rm -f /data/adb/iqoo_gt.conf.snapshot 2>/dev/null
rm -f /data/adb/.iqoogt_merged.* 2>/dev/null

log "你的设置已保留；要彻底清除请删除模块数据"
log "卸载完成"
exit 0