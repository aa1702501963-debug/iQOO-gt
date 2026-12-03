#!/system/bin/sh
# ============================================================
#  release-bg.sh —— 一键交还的后台执行器（v4.1.0）
# ------------------------------------------------------------
#  为什么单独一个脚本：
#    KernelSU / APatch 的 WebUI 用 ksu.exec 调 api.sh，前端 15 秒收不到
#    返回就报「请求超时」。交还要停守护（最多几秒）+ 还原温度挂载 +
#    还原温控服务，在个别机型上确实会超过 15 秒。
#    这里把真正的交还放到 setsid 起来的后台进程里，api.sh 立刻返回，
#    前端改成轮询 /data/adb/iqoo_gt.release.st，不会再被 15 秒硬超时打断。
#
#  状态文件（每行 key=value，读的是最后一次出现的值）：
#    state=running|done
#    stage=<当前阶段>
#    start=<开始时间戳>  end=<结束时间戳>  rc=<ctl.sh 退出码>
# ============================================================

MODDIR=$(cd "${0%/*}" 2>/dev/null && pwd)
[ -f "$MODDIR/ctl.sh" ] || MODDIR=/data/adb/modules/iqoo_gt
ST=${CC_REL_ST:-/data/adb/iqoo_gt.release.st}
LOG=${CC_LOG:-/data/adb/iqoo_gt.log}

T0=$(date +%s 2>/dev/null || echo 0)
{
    echo "state=running"
    echo "start=$T0"
    echo "stage=starting"
} > "$ST" 2>/dev/null

rel_stage() {
    printf 'stage=%s\nts=%s\n' "$1" "$(date +%s 2>/dev/null || echo 0)" >> "$ST" 2>/dev/null
}

rel_stage stop_daemon
# ctl.sh 自己也会往这个文件追加 stage（CC_REL_ST 传下去），阶段更细。
CC_REL_ST="$ST" sh "$MODDIR/ctl.sh" release >> "$LOG" 2>&1
RC=$?

T1=$(date +%s 2>/dev/null || echo 0)
{
    echo "state=done"
    echo "end=$T1"
    echo "rc=$RC"
    echo "stage=finished"
} >> "$ST" 2>/dev/null

exit 0
