# viq 充电控制 · 原生软件

软件版本：`4.1`（versionCode `41000`）

- 原生 Android 界面，不使用 WebView
- 液态玻璃卡片质感，支持浅色 / 深色主题切换
- 可从相册选择自定义背景，也可恢复内置壁纸
- 底部导航上抬并适配沉浸式状态栏
- 首页右上角 Root 入口，点击后重新检测 Root 权限
- 首页温度卡片右上角进入温度伪装
- 首页功率监测卡片右上角为保护进程开关
- 高级参数与电流策略 FCCC 放在功率页
- 检查更新只读取 APK 发布包，不检查旧版脚本包
- Root 未授权时不执行后端请求

## 构建

```bash
export JAVA_HOME=/usr/lib/jvm/java-11-openjdk-amd64
export ANDROID_HOME=/tmp/android-sdk
./gradlew --no-daemon assembleRelease
```

签名信息只保存在本地 `signing/` 与 `signing.properties`，不提交到 Git。
