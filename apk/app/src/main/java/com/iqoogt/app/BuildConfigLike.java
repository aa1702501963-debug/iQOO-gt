package com.iqoogt.app;

/**
 * 版本常量。
 * 手工 aapt2 + javac 构建不会生成 Gradle 的 BuildConfig，这里自己维护一份，
 * 同时用于脚本释放的版本比对（APK 升级后必须重刷 assets，不能只看模块版本号）。
 */
public final class BuildConfigLike {
    public static final String VERSION_NAME = "2.0.5-lite";
    public static final int VERSION_CODE = 20006;
    /** 释放标记用的版本串：只要这份值变了，就会重新覆盖 /data/adb/iqoo_gt_app。 */
    public static final String ASSET_TAG = VERSION_NAME + "-" + VERSION_CODE;

    private BuildConfigLike() {}
}
