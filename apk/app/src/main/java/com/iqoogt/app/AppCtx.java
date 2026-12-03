package com.iqoogt.app;

import android.app.Application;
import android.content.Context;

/**
 * 进程入口：全局崩溃捕获 + 全局 Context（后台线程里取 assets / 目录用）。
 * 这里只做最小初始化，任何耗时动作都放到后台，避免拖慢首帧甚至触发 ANR。
 */
public class AppCtx extends Application {

    private static Context sCtx;

    public static Context get() {
        return sCtx;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        sCtx = this;
        try {
            CrashHandler.install(this);
        } catch (Throwable ignored) { }
    }
}
