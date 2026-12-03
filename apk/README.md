# iQOO GT 独立 APK 版

模块的独立 App 形态：**复用模块同一套界面与后端脚本**，拿到 root 后在 App 里直接调节充电参数，
不依赖 KernelSU / APatch / Magisk 的模块容器；前台服务 + 开机自启常驻，降低被系统后台清理的概率。

## 与模块版的关系

- 界面：`assets/webroot/` 与模块 `webroot/` 同源，不另做一套 UI。
- 后端：`assets/module/` 即模块脚本（`ctl.sh` / `daemon.sh` / `lib.sh` / `ext/` / `profiles/`），
  充电逻辑、温度保护、档位规则一行不改。
- 运行时配置沿用 `/data/adb/iqoo_gt.*`；脚本本体释放到独立目录 `/data/adb/iqoo_gt_app/`，
  与模块目录隔离，互不覆盖脚本文件。

## 工作原理

1. **释放脚本**：首次启动把 `assets/module`、`assets/webroot` 拷到 `/data/adb/iqoo_gt_app/`，
   版本号没变就跳过重复拷贝（`AssetInstaller`）。
2. **root 桥**：WebView 注入 `window.ksu`，提供与 KSU WebUI 一致的
   `exec(cmd, args, ref)` 回调；前端 `app.js` 现有探测逻辑直接识别，无需改界面脚本。
   另提供同步 `checkRoot()` 供右上角盾牌检测 su / uid=0。
3. **常驻保活**：`GuardService` 前台服务常驻通知栏，并通过 root 拉起 `daemon.sh`；
   `BootReceiver` 开机自启服务。守护进程由 `setsid` 独立运行，服务被重建也不会重复拉起。

## 包信息

- 包名：`com.iqoogt.app`
- 版本：1.1.0（versionCode 10100）
- minSdk 26（Android 8.0），targetSdk 33
- 权限：联网（更新检查 / AI 接口）、前台服务、开机自启、唤醒锁、电池优化白名单引导

## 稳定性设计（v1.1.0 起）

| 风险 | 处理 |
|---|---|
| su 授权弹框阻塞主线程 → ANR 被杀（v1.0.0 闪退主因） | 所有 shell 调用移入 HandlerThread / 后台线程 |
| Android 12+ 后台启动前台服务受限 | `startForeground`/`startForegroundService` 全兜底，失败降级普通服务 |
| WebView 被 ROM 裁剪导致白屏退出 | 初始化失败退化为原生文字页 |
| 未知崩溃无法定位 | `CrashHandler` 落盘 `crash_last.txt`，下次启动直接显示 |
| 旧版脚本残留 | 版本标记用 APK versionCode，升级必重刷；内置清理入口 |

## 构建

### 方式一：Android Studio

打开本目录（`apk/`），Gradle 同步后 `Build → Build APK(s)`。

### 方式二：命令行（无 Gradle）

依赖 JDK 11+、Android SDK `build-tools;34.0.0` 与 `platforms;android-34`：

```bash
export ANDROID_HOME=/path/to/sdk
./build.sh
# 产物：apk/iqoo_gt_app_v1.1.0.apk（已 zipalign + 调试签名）
```

`build.sh` 会自检 `build.sh` / `AndroidManifest.xml` / `BuildConfigLike.java` 三处版本号，
不一致直接报错退出，避免打出「装上去版本号不对」的包。

正式发布前请把 `build.sh` 里的调试 keystore 换成自己的 release 签名。

## 目录

```
apk/
  build.sh                     # 命令行手工打包脚本（含版本一致性自检）
  app/src/main/
    AndroidManifest.xml
    java/com/iqoogt/app/
      AppCtx.java              # Application：全局崩溃捕获 + Context
      MainActivity.java        # WebView 装载 + 原生兜底 + 保活服务
      RootBridge.java          # JS ↔ root 执行桥（exec/checkRoot/cleanup/crashInfo）
      GuardService.java        # 前台常驻服务（shell 全在后台线程）
      BootReceiver.java        # 开机自启（异常不外抛）
      AssetInstaller.java      # 脚本释放到 root 目录（按 APK 版本重刷）
      Cleanup.java             # 旧版残留清理（保留用户配置）
      CrashHandler.java        # 崩溃堆栈落盘
      Shell.java               # su / sh 执行封装（su 可用性缓存）
      Json.java                # JSON 转义
      BuildConfigLike.java     # 版本常量（无 Gradle 时的替代）
      App.java                 # 路径常量
    assets/
      webroot/                 # 同源 WebUI
      module/                  # 同源模块脚本
    res/                       # 图标（自适应 + 多密度）、主题、字符串
```

## 清理残留

设置 → 模块 → 清理旧版残留（仅 APK 版显示）。

- 清理：`/data/adb/iqoo_gt_app` 旧脚本、残留守护（校验 cmdline 归属后才 kill）、过期 pid / 交还状态 / 临时文件
- 保留：`iqoo_gt.conf`、`.state`、`.nodes`、`.caps`、AI 配置、日志
- 清理前后比对配置指纹，确认没被误改
- 模块目录只检测报告不删除，模块版与 APK 可共存
