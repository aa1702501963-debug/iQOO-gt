package com.iqoogt.app;

/**
 * 旧版残留清理。
 *
 * 会清的：
 *   · 旧版 APK 释放的脚本目录 /data/adb/iqoo_gt_app（含旧 webroot、旧 ctl/daemon）
 *   · 旧守护进程（先按 pid 校验 cmdline 确实是本模块 daemon.sh 才 kill）
 *   · 过期运行标记：pid / release.st / actions.tmp / restore_req / 更新缓存
 *
 * 绝不动：/data/adb/iqoo_gt.conf、iqoo_gt.state、iqoo_gt.nodes、iqoo_gt.caps、
 *         iqoo_gt.ai.conf、iqoo_gt.ai-nodes.conf、日志 —— 这些是用户的配置和历史，
 *         清掉等于把用户调好的档位/电流/温度线全部还原，属于误伤。
 *
 * 模块目录（/data/adb/modules/iqoo_gt）只检测并报告，不自动删：
 * 用户可能是模块版 + APK 双装，删了会破坏模块。
 */
public final class Cleanup {

    private Cleanup() {}

    /** 执行清理。reinstallAfter=true 时清理完立刻重新释放脚本。 */
    public static String run(boolean reinstallAfter) {
        StringBuilder log = new StringBuilder();

        // 1) 先停旧守护，避免清理过程中它继续写节点
        stopOldDaemon(log);

        // 2) 备份配置指纹（仅用于事后确认配置没被动过）
        String confBefore = fingerprint();

        // 3) 删脚本目录
        Shell.Result r = Shell.run("rm -rf " + App.APP_DIR + " 2>/dev/null; test -d " + App.APP_DIR, 20000);
        if (r.rc != 0) log.append("脚本目录已清除；");
        else log.append("脚本目录清除失败（权限或占用）；");

        // 4) 删过期运行标记
        Shell.run("rm -f /data/adb/iqoo_gt.pid /data/adb/iqoo_gt.release.st " +
                "/data/adb/iqoo_gt.actions.tmp /data/adb/iqoo_gt.restore_req " +
                "/data/adb/iqoo_gt.update.cache 2>/dev/null; true", 10000);
        log.append("过期运行标记已清；");

        // 5) 检测模块目录残留（只报告）
        Shell.Result mod = Shell.run(
                "for d in /data/adb/modules/iqoo_gt /data/adb/modules_update/iqoo_gt; do " +
                "[ -d \"$d\" ] && echo -n \"$d \"; done; true", 8000);
        String modPaths = mod.out.trim();

        // 6) 配置指纹比对
        boolean confKept = confBefore.equals(fingerprint());

        // 7) 按需重新释放
        boolean reinstalled = false;
        if (reinstallAfter) {
            reinstalled = AssetInstaller.forceInstall(AppCtx.get());
        }

        return "{\"ok\":1" +
                ",\"reinstalled\":" + (reinstalled ? 1 : 0) +
                ",\"confKept\":" + (confKept ? 1 : 0) +
                ",\"modules\":" + Json.q(modPaths) +
                ",\"detail\":" + Json.q(log.toString()) +
                "}";
    }

    /** 停守护：先走 ctl.sh stop，再按 pid 兜底 kill（必须校验 cmdline 确实是 daemon.sh）。 */
    private static void stopOldDaemon(StringBuilder log) {
        if (Shell.run("test -d " + App.APP_DIR, 4000).rc == 0) {
            Shell.run("sh " + App.APP_DIR + "/ctl.sh stop 2>/dev/null", 15000);
        }
        Shell.Result p = Shell.run("cat /data/adb/iqoo_gt.pid 2>/dev/null", 5000);
        String pid = p.out.trim();
        if (pid.matches("\\d+")) {
            Shell.Result c = Shell.run("tr '\\0' ' ' < /proc/" + pid + "/cmdline 2>/dev/null", 5000);
            if (c.out.contains("daemon.sh")) {
                Shell.run("kill " + pid + " 2>/dev/null; sleep 1; kill -9 " + pid + " 2>/dev/null; true", 10000);
                log.append("已停止旧守护 ").append(pid).append("；");
            }
        }
    }

    /** 配置指纹：只读关键文件的大小，用于确认清理没碰它们。 */
    private static String fingerprint() {
        Shell.Result r = Shell.run(
                "for f in /data/adb/iqoo_gt.conf /data/adb/iqoo_gt.state /data/adb/iqoo_gt.nodes; do " +
                "[ -f \"$f\" ] && echo \"$f:$(wc -c < \"$f\" 2>/dev/null)\"; done; true", 8000);
        return r.out.trim();
    }
}
