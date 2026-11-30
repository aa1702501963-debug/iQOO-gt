package com.xuehua.iqoocharge;

import android.content.Context;
import android.content.res.AssetManager;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/** 将模块后端原样释放到应用私有目录，所有执行仍由 RootShell 通过 su 完成。 */
final class AssetInstaller {
    private static final String ASSET_ROOT = "module";
    private static final String DIR_NAME = "iqoo_gt_backend";

    private AssetInstaller() {}

    static File backendDir(Context context) {
        return new File(context.getFilesDir(), DIR_NAME);
    }

    static synchronized void sync(Context context) throws IOException {
        File base = backendDir(context);
        File marker = new File(base, ".app-version");
        String expected = String.valueOf(BuildConfig.VERSION_CODE);
        if (base.isDirectory() && marker.isFile() && expected.equals(readSmall(marker))) {
            return;
        }
        if (!base.exists() && !base.mkdirs()) {
            throw new IOException("无法创建后端目录: " + base);
        }
        copyTree(context.getAssets(), ASSET_ROOT, base);
        writeSmall(marker, expected);
    }

    private static void copyTree(AssetManager assets, String assetPath, File target) throws IOException {
        String[] children = assets.list(assetPath);
        if (children != null && children.length > 0) {
            if (!target.exists() && !target.mkdirs()) {
                throw new IOException("无法创建目录: " + target);
            }
            for (String child : children) {
                copyTree(assets, assetPath + "/" + child, new File(target, child));
            }
            return;
        }
        File parent = target.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("无法创建目录: " + parent);
        }
        try (InputStream in = assets.open(assetPath, AssetManager.ACCESS_STREAMING);
             OutputStream out = new FileOutputStream(target, false)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) >= 0) {
                if (n > 0) out.write(buf, 0, n);
            }
        }
        target.setReadable(true, false);
        String name = target.getName();
        if (name.endsWith(".sh") || name.equals("tpoff") || name.equals("fanctld")
                || name.equals("jq")) {
            target.setExecutable(true, false);
        }
    }

    private static String readSmall(File file) {
        try (InputStream in = new FileInputStream(file)) {
            byte[] data = new byte[64];
            int n = in.read(data);
            return n > 0 ? new String(data, 0, n, StandardCharsets.UTF_8).trim() : "";
        } catch (IOException e) {
            return "";
        }
    }

    private static void writeSmall(File file, String text) throws IOException {
        try (OutputStream out = new FileOutputStream(file, false)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }
}
