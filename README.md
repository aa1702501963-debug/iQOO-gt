# Vivo iQOO充电管理、温度伪装

> 作者：雪花 ｜ 版本：v1.3.2 (10032)
>
> 本项目完全免费，开源在 github.com/aa1702501963-debug/iQOO-gt。如果你花钱买了它，说明你被骗了。

一个跑在 KernelSU / APatch 里的充电与温控模块：按功率和温度管理充电、分区温度伪装、不用装 App 的 WebUI，以及直接对接本仓库的在线检查更新。

默认「交给手机」：模块不主动改充电节点，只有你切档或打开温度伪装才会接管。

---

## 一、功能

### 1. 四种充电模式

| 档位 | 名称 | 做什么 |
|---|---|---|
| 1 | 低温慢充 | 功率压在 **15W 以内**，40℃ 停充 / 37℃ 恢复；温度低、充得稳 |
| 2 | 极速快充 | 不锁功率，温度到线才停；电池会热，不建议边充边玩大型游戏 |
| 3 | 自己调 | 功率、停充温度、恢复温度、电流都按你的参数 |
| 4 | 交给手机 | 默认；不主动改充电节点，只保留温度保护 |

低温慢充的功率很小，个别充电器会判成电流太小而停充；模块检测到「插着电却没在充」时会自动放开限流 30 秒重新握手，再按设定功率接管。日志里出现相关提示属于保护在工作。

### 2. 温度伪装

五路温度（电池 / 处理器 / 图形芯片 / 运行内存 / 摄像头）可以分别设目标值，用「tmpfs 造替身文件 + `mount --bind` 盖到真实节点」的方式做读取层伪装，系统、游戏、温控 HAL、监控软件打开原路径读到的就是目标值。

- 五路温度统一显示在面板最上方，0.5 秒刷新；逐路还能看开启前的真实温度、接管方式（读取层伪装 / 直接写节点 / 只读）、成功节点数；
- 内核不允许 bind mount 时，自动退回直接写可写节点；
- 关闭时 bind 只卸载，直接写的节点回写原值；
- 模块自身的温度保护始终读真实热区，不拿假温度做保护判断。

> 注意：bind mount 需要内核允许、SELinux 放行；不同机型/内核结果可能不同。不要把目标温度设得比真实温度低太多，系统会以为很凉而放开充电，建议只低 5–10℃。

### 3. 功率与温度保护

- 功率上限按「功率 W ÷ 电池电压」换算成电流写入，慢抬慢降，避免阶跃；
- 亮屏 / 熄屏可以各用一套参数（不公平调度），熄屏后延迟抬高、亮屏后延迟降回；
- 全局硬上限 `HARD_T` 独立于各档，超过立刻转为直驱降温，不允许关闭；
- 到线停充、温度回落自动恢复；
- 保护进程单独启停，停了只保留原厂策略。

### 4. WebUI

不用装 App，打开模块卡片的 WebUI 就能用：

- 首页顶部状态卡：当前功率圆环（放电时显示负功率）、电量、电池温度、电流、电压、生效的停充温度/功率上限、真实温度、保护进程；
- 四个大按钮：充电模式 / 温度伪装 / 功率曲线 / 高级工具，二级列表 → 三级详情 → 四级节点说明；
- 功率曲线：最近 60 秒整机功率与充电功率双实线；放电时不显示曲线，插上充电自动开始记录；
- 状态、温度面板、日志、曲线统一 0.5 秒刷新；
- 背景音乐内嵌，打开页面自动播放；浏览器不允许有声自动播放时先静音播放，第一次触屏自动恢复声音；
- 液态玻璃界面：卡片、按钮、面板用「磨砂 + 边缘折射」的玻璃质感（SVG 位移滤镜 + backdrop-filter），设备不支持时自动退回普通样式；
- 一键交还手机：停止保护进程、关闭温度伪装、还原充电限制和原厂充电上限。

### 5. 在线检查更新

模块内置检查更新，直接对接本仓库：

- WebUI「高级工具 → 检查更新」点一下就能读到仓库里的最新版本、更新内容和下载地址；
- 命令行 `sh ctl.sh update` 返回同样信息（JSON）；
- `module.prop` 带 `updateJson`，管理器本身也能读到版本信息；
- 版本号比对用 `versionCode`，只提示不自动安装。

### 6. 其它

- 风扇增强：检测到 `/dev/fanpwm` 的机型可以开风扇保活；
- 设备信息：品牌、型号、设备代号、芯片平台、SoC 型号、温控档；
- 运行日志：最近 200 行，可一键清空；
- 自动识别平台：高通骁龙 `qcom`、联发科天玑 `mtk`、三星 Exynos `exynos`、华为麒麟 `kirin`、紫光展锐 `unisoc`，识别失败落到通用保守档。

---

## 二、安装

1. 在 KernelSU / APatch 管理器里安装 `iqoo_gt_v1.3.2.zip`。
2. 重启手机（首次安装必须重启，`service.sh` 才会跑）。
3. 打开管理器里的模块卡片 →「打开」进入 WebUI。

升级安装不会覆盖 `/data/adb/iqoo_gt.conf` 里你手动改过的值；仍是旧默认值的低温档功率会被迁到 15W 以内。

---

## 三、命令行

```sh
sh ctl.sh status                  # 单行 JSON
sh ctl.sh mode 1|2|3|4            # 切档
sh ctl.sh saveparams KEY=VALUE..  # 改参数并切到自控档
sh ctl.sh conf KEY=VALUE [...]    # 只写参数，不切档
sh ctl.sh start|stop|restart      # 保护进程
sh ctl.sh release                 # 交还官方
sh ctl.sh update                  # 检查仓库里的新版本
sh ctl.sh log [N]                 # 日志尾部
sh ctl.sh nodes | nodes-reset     # 节点映射
```

温度伪装单独控制：

```sh
sh ext/tpspoof.sh status
sh ext/tpspoof.sh set batt 1 38   # 电池路开启，目标 38℃
sh ext/tpspoof.sh set cpu 0       # 处理器路关闭并还原
sh ext/tpspoof.sh alloff          # 五路全关并还原
```

可写参数白名单：

```
LOW_PWR_W  LOW_PWR_W_OFF  LOW_T_UP  LOW_T_DOWN  LOW_T_UP_OFF  LOW_T_DOWN_OFF
EXT_T_UP  EXT_T_DOWN  EXT_T_UP_ON  EXT_T_DOWN_ON
CUS_PWR_W  CUS_PWR_W_OFF  CUS_T_UP  CUS_T_DOWN  CUS_T_UP_OFF  CUS_T_DOWN_OFF
CUS_FORCE_MAX  HARD_T  MAX_FCC  BOOST_MAX_SOC
SCHED_OFF_DELAY  SCHED_ON_DELAY  RAMP_STEP_MA  PROTO_MASK
```

温度类参数单位是 0.1℃，例如 `400` = 40.0℃。`HARD_T` 不允许关闭，低于 300 按 470 处理。

---

## 四、目录结构

```
ctl.sh            控制入口（档位 / 参数 / 进程 / 检查更新）
daemon.sh         保护进程：读温度、限功率、到线停充
lib.sh            共用库：节点路径、配置、默认值
service.sh        开机拉起
customize.sh      安装脚本
profiles/         平台默认参数
ext/              温度伪装、风扇增强
webroot/          WebUI（index.html / theme.css / app.js / api.sh / bgm.js / glass.js）
module.prop       模块信息（含 updateJson）
update.json       检查更新用的版本信息
```

---

## 五、许可

GPLv3+，见 `COPYING`。当前维护与界面作者：雪花。
