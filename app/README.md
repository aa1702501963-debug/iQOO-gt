# iQOO 充电管理 · 原生软件

软件版本：`4.0`（versionCode `40000`）

- 原生 Android 界面，不使用 WebView，避免旧 WebUI 卡顿
- 内置星月夜背景与背景音乐，可在顶栏开关音乐
- 首页未充电时隐藏功率与功率曲线
- 底部导航为纯文字
- 设置内所有弹层统一为模块版底部弹层样式
- 检查更新只读取 APK 发布包，不再检查旧版脚本包
- Root 未授权时不执行后端请求

## 构建

```bash
export JAVA_HOME=/usr/lib/jvm/java-11-openjdk-amd64
export ANDROID_HOME=/tmp/android-sdk
/tmp/android-build/gradle-7.6.4/bin/gradle --no-daemon -p . assembleRelease
```

签名信息只保存在本地 `signing/` 与 `signing.properties`，不提交到 Git。
