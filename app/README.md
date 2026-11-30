# iQOO充电管理 · Root 软件版

把 iQOO GT 模块的完整后端封装成独立 Android 应用，不依赖 KernelSU / Magisk 的 WebUI。模块版本仍为 **v2.9.6 (20906)**，软件版本独立为 **v1.0.0 (1)**。

- 包名：`com.xuehua.iqoocharge`
- 最低系统：Android 7.0（API 24）
- 目标系统：Android 13（API 33）
- APK：[`app-release/iQOO-Charge-Root-v1.0.0.apk`](../app-release/iQOO-Charge-Root-v1.0.0.apk)
- APK SHA-256：`9df094b03e515b32c98cd2857702e337529bc6ff8be40f1c22705b84338e6ce9`

## 它是怎么跑的

1. 首次启动把 `assets/module/` 里的模块后端释放到应用私有目录 `files/iqoo_gt_backend`。
2. WebUI 的每一次请求都通过 `IqooRoot.exec()` → `su -c` 执行 `webroot/api.sh`，应用进程本身不直接读写充电节点。
3. 开机广播触发后，已授权 Root 的情况下用 `su` 执行 `service.sh`，续跑保护进程和定时任务；未授权则静默跳过。
4. 首页右上角徽章显示 **Root 已授权 / Root 未授权 / Root 检测中**，点一下可重新申请。

## 版本关系

| 项目 | 版本 |
|---|---|
| 软件（APK） | 1.0.0 (1) |
| 模块后端 | v2.9.6 (20906) |

App 额外内置了 arm64 静态 `jq`（`assets/module/bin/jq`），FCCC 策略引擎首次使用不需要联网下载；模块后端逻辑与版本号没有改动。软件后续升级只改 `app/build.gradle` 里的 `versionCode` / `versionName`。

## 自己编译

需要 JDK 11、Android SDK Platform 33、Build-Tools 33.0.2。

```bash
cd app
echo "sdk.dir=/path/to/android-sdk" > local.properties
./gradlew assembleRelease
```

正式包需要在项目根目录提供 `signing.properties`（已被 .gitignore 忽略）：

```properties
storeFile=/absolute/path/to/your.jks
storePassword=******
keyAlias=******
keyPassword=******
```

没有签名配置时也能编译，但产物是未签名的 release APK，不能直接安装。

## 注意

- 必须授予 Root（Magisk / KernelSU / APatch 的 su）才能使用功能；没有 Root 只能打开界面。
- 温度伪装、电流上限都会真实影响充电，先用小幅度参数试，别一上来拉满。
- 本项目免费开源。如果你花钱买了它，说明你被骗了。
