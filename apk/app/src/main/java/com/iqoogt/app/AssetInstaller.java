package com.iqoogt.app;

import android.content.Context;
import android.content.res.AssetManager;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * 把 APK 内置的脚本与 WebUI 释放到 root 目录。
 * 脚本本体与模块版保持一致，这里只做“拷过去 + 给执行权限”，不改任何充电逻辑。
 *
 * ★ 版本比对用 APK 自己的 versionCode，而不是 module.prop 的版本：
 *   旧实现只看模块版本，APK 升了但模块版本号没动时不会重刷，用户就会继续跑旧脚本，
 *   表现是“装了新版但问题还在”。
 */
public final class AssetInstaller {

    private AssetInstaller() {}

    /** 安装（APK 版本没变就跳过）。返回 APP_DIR 是否就绪可用。 */
    public static synchronized boolean installIfNeeded(Context ctx) {
        if (AppDir.ensure()) {
            String cur = readRemote(App.VER_FILE);
            if (BuildConfigLike.ASSET_TAG.equals(cur) && dirReady()) return true;
        }
        return forceInstall(ctx);
    }

    /** 强制重新释放（清理残留后 / 用户手动修复时用）。 */
    public static synchronized boolean forceInstall(Context ctx) {
        AssetManager am = ctx.getAssets();
        File stage = new File(ctx.getCacheDir(), "stage");
        deleteDir(stage);
        if (!stage.mkdirs() && !stage.isDirectory()) return false;

        try {
            copyAssetTree(am, "module", new File(stage, "module"));
            copyAssetTree(am, "webroot", new File(stage, "webroot"));
        } catch (Throwable ex) {
            return false;
        }

        String sp = stage.getAbsolutePath();
        // 先建目录，再整目录覆盖；chmod 只给脚本与二进制，其余保持 644
        String script =
                "mkdir -p " + App.APP_DIR + "/webroot 2>/dev/null; " +
                "cp -rf " + sp + "/module/. " + App.APP_DIR + "/ 2>/dev/null; " +
                "cp -rf " + sp + "/webroot/. " + App.APP_DIR + "/webroot/ 2>/dev/null; " +
                "chmod 755 " + App.APP_DIR + "/*.sh " + App.APP_DIR + "/ext/*.sh " +
                App.APP_DIR + "/ext/fanctld " + App.APP_DIR + "/ext/tpoff " +
                App.APP_DIR + "/webroot/api.sh " + App.APP_DIR + "/profiles/*.sh 2>/dev/null; " +
                "chmod 644 " + App.APP_DIR + "/module.prop " + App.APP_DIR + "/policies.jq 2>/dev/null; " +
                "echo " + BuildConfigLike.ASSET_TAG + " > " + App.VER_FILE;

        Shell.Result r = Shell.run(script, 30000);
        deleteDir(stage);
        return r.rc == 0 && dirReady();
    }

    private static boolean dirReady() {
        Shell.Result r = Shell.run("test -f " + App.APP_DIR + "/webroot/api.sh && test -f " +
                App.APP_DIR + "/ctl.sh && test -f " + App.APP_DIR + "/lib.sh", 4000);
        return r.rc == 0;
    }

    private static String readRemote(String path) {
        Shell.Result r = Shell.run("cat " + path + " 2>/dev/null", 3000);
        return r.rc == 0 ? r.out.trim() : "";
    }

    private static void copyAssetTree(AssetManager am, String path, File out) throws Exception {
        String[] kids;
        try {
            kids = am.list(path);
        } catch (Exception e) {
            kids = null;
        }
        if (kids == null || kids.length == 0) {
            File parent = out.getParentFile();
            if (parent != null) parent.mkdirs();
            InputStream in = am.open(path);
            FileOutputStream fos = new FileOutputStream(out);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) fos.write(buf, 0, n);
            fos.flush();
            fos.close();
            in.close();
            return;
        }
        out.mkdirs();
        for (String k : kids) {
            copyAssetTree(am, path + "/" + k, new File(out, k));
        }
    }

    private static void deleteDir(File f) {
        if (f == null || !f.exists()) return;
        File[] cs = f.listFiles();
        if (cs != null) for (File c : cs) deleteDir(c);
        f.delete();
    }

    /** /data/adb 是否真的可写（非 root 设备上不存在）。 */
    static final class AppDir {
        static boolean ensure() {
            Shell.Result r = Shell.run("mkdir -p " + App.APP_DIR + " 2>/dev/null && test -d " + App.APP_DIR, 4000);
            return r.rc == 0;
        }
    }

    /** 读释放标记（清理逻辑要用）。 */
    public static String currentTag() {
        return readRemote(App.VER_FILE);
    }
}
