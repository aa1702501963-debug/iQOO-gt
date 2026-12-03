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
 */
public final class AssetInstaller {

    private AssetInstaller() {}

    /** 安装（版本没变就跳过）。返回 APP_DIR 是否就绪可用。 */
    public static synchronized boolean installIfNeeded(Context ctx) {
        if (!Shell.hasSu()) return false;

        AssetManager am = ctx.getAssets();
        String assetVer = readAssetVersion(am);

        // 已释放且版本一致：直接认为就绪
        Shell.Result cur = Shell.run("cat " + App.VER_FILE + " 2>/dev/null", 3000);
        if (cur.rc == 0 && assetVer.equals(cur.out.trim()) && dirReady()) {
            return true;
        }

        File stage = new File(ctx.getCacheDir(), "stage");
        deleteDir(stage);
        stage.mkdirs();

        try {
            copyAssetTree(am, "module", new File(stage, "module"));
            copyAssetTree(am, "webroot", new File(stage, "webroot"));
        } catch (Exception ex) {
            return false;
        }

        String stagePath = stage.getAbsolutePath();
        String script =
                "mkdir -p " + App.APP_DIR + "/webroot && " +
                "cp -rf " + stagePath + "/module/. " + App.APP_DIR + "/ && " +
                "cp -rf " + stagePath + "/webroot/. " + App.APP_DIR + "/webroot/ && " +
                "find " + App.APP_DIR + " -type f \\( -name '*.sh' -o -name 'fanctld' -o -name 'tpoff' -o -name 'fanctld' \\) -exec chmod 755 {} \\; && " +
                "chmod 644 " + App.APP_DIR + "/module.prop && " +
                "echo " + assetVer + " > " + App.VER_FILE;

        Shell.Result r = Shell.run(script, 20000);
        return r.rc == 0 && dirReady();
    }

    private static boolean dirReady() {
        Shell.Result r = Shell.run("test -f " + App.APP_DIR + "/webroot/api.sh && test -f " +
                App.APP_DIR + "/ctl.sh && test -f " + App.APP_DIR + "/lib.sh", 3000);
        return r.rc == 0;
    }

    private static String readAssetVersion(AssetManager am) {
        try (InputStream in = am.open("module/module.prop")) {
            byte[] b = new byte[4096];
            int n = in.read(b);
            String s = new String(b, 0, Math.max(n, 0), StandardCharsets.UTF_8);
            for (String line : s.split("\n")) {
                if (line.startsWith("version=")) return line.substring("version=".length()).trim();
            }
        } catch (Exception ignored) { }
        return "0";
    }

    private static void copyAssetTree(AssetManager am, String path, File out) throws Exception {
        String[] kids = am.list(path);
        if (kids == null || kids.length == 0) {
            File parent = out.getParentFile();
            if (parent != null) parent.mkdirs();
            InputStream in = am.open(path);
            FileOutputStream fos = new FileOutputStream(out);
            byte[] buf = new byte[4096];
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
}
