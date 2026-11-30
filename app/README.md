# iQOO充电管理 · 原生 Root 软件版

Android 原生界面，不再使用 WebView。所有充电操作通过 Root 执行，软件版本独立管理。

- 软件版本：**2.0.0 (2)**
- 包名：`com.xuehua.iqoocharge`
- 最低系统：Android 7.0（API 24）
- APK：`app-release/iQOO-Charge-Root-v2.0.0.apk`
- APK SHA-256：`9890720e67723cd0880a4ba280807cd5932b849c6fccceae0597ed151deadd54`

## 界面

底部四页，全部是原生 Android View：

- **首页**：当前功率、功率曲线、系统温度 / 真实温度、保护进程、最近日志
- **功率**：四个档位、电流上限滑块、机型建议值、手动指定机型
- **定时**：常用时长、自定义分钟、本次档位、倒计时、取消
- **设置**：Root 状态、温度伪装、高级参数、FCCC、高级工具、设备信息、日志、软件更新入口、关于

首页右上角显示 `Root 检测中 / Root 已授权 / Root 未授权`，点一下重新检测。

## 启动赞赏码

每次打开软件会弹出赞赏码：

- **永久关闭**：记住选择，以后启动不再自动弹出
- **关闭一次**：本次关闭，下次启动还会弹出

设置 → 关于软件 → 赞赏码，可以手动再次打开。

## 运行方式

1. 首次启动把 `assets/module/` 里的后端脚本释放到应用私有目录。
2. 每次请求通过 `su -c` 执行 `webroot/api.sh`，应用进程不直接读写充电节点。
3. 开机广播在已授权 Root 时执行 `service.sh`，续跑保护进程和定时任务。
4. 没有 Root 只能看界面，不能改充电参数。

旧版脚本发布不再更新，软件内也不再显示旧版本号。软件版本由 `app/build.gradle` 单独管理。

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

没有签名配置也能编译，但产物是未签名的 release APK，不能直接安装。

## 注意

- 必须授予 Root（Magisk / KernelSU / APatch）才能使用功能。
- 温度伪装、电流上限都会真实影响充电，先用小幅度参数试。
- 本项目免费开源。如果你花钱买了它，说明你被骗了。
