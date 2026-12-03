package com.iqoogt.app;

/** 全局常量：脚本释放目录与运行时标记。 */
public final class App {
    /** root 下脚本本体与 webroot 的释放目录（与模块版 /data/adb/modules 隔离）。 */
    public static final String APP_DIR = "/data/adb/iqoo_gt_app";
    /** 版本标记文件：记录当前释放进去的脚本版本，版本没变就不重复拷贝。 */
    public static final String VER_FILE = APP_DIR + "/.ver";
    /** WebUI 首页（WebView 加载）。 */
    public static final String HOME_URL = "file:///android_asset/webroot/index.html";

    private App() {}
}
