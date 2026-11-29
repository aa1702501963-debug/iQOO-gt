# iQOO GT —— 充电控制与温控策略引擎（整合二改版）

> 作者：雪花  |  版本：v1.1.2 (10012)
>
> 本项目完全免费，如果你花钱购买了此模块，说明你被骗了！

---

## 一、这个模块是什么

以 vivo `pmic-votable` **真直驱**为核心，融合**通用通道兜底**与**可选增强**（温度伪装 / 风扇 / 温控服务）的一套充电与温控策略引擎。

**默认安装后不干预任何节点**（原厂档），只有你主动切档才会接管。

### 三条硬约束（设计红线）

| 约束 | 含义 |
|---|---|
| **真直驱唯一通道** | 真直驱只走 `charging_control` 那一套 votable 路径，不旁生第二套 |
| **全平台通用** | 不写死任何机型。安装期探测平台 → 选档 → 写入 → 回读验证，探测失败也照常安装（落最保守通用档） |
| **天玑不删** | 联发科天玑通道完整保留，不做任何裁剪或降级特判 |

---

## 二、安装流程（自动检测）

安装时执行「**检测 → 选档 → 写入 → 探测 → 提示**」五步链路，把「功能降级」前移到安装阶段。

```
update-binary（解包）
   └─> customize.sh
         ├─ ① profiles/detect.sh  detect_platform   识别 SoC 平台
         ├─ ② 迁移旧 charging_control 配置（幂等）
         ├─ ③ apply_profile()  平台档优先 + common 补齐 + snapshot 比对
         ├─ ④ probe_nodes      能力探测
         └─ ⑤ 打印结果摘要
```

### 支持识别的平台

| 平台 | 标识 | 识别依据 |
|---|---|---|
| 高通骁龙 | `qcom` | `ro.board.platform` / `ro.hardware` / `ro.soc.model` 等 |
| 联发科天玑 | `mtk` | 同上，含 `mt` 前缀匹配 |
| 三星 Exynos | `exynos` | `exynos` / `universal` 系列 |
| 华为麒麟 | `kirin` | `kirin` / `hi3xxx` |
| 紫光展锐 | `unisoc` | `ums` / `spreadtrum` / `sprd` |
| 未知 | `generic` | 兜底，最保守参数 |

> 可用 `IQOO_GT_FORCE_PLAT=qcom|mtk|exynos|kirin|unisoc|generic` 强制指定平台（调试用）。

### 各平台默认参数表

| 参数 | 含义 | qcom | mtk | exynos | kirin | unisoc | common 兜底 |
|---|---|---|---|---|---|---|---|
| `MAX_FCC` | 最大充电电流 (mA) | 8000 | 6000 | 6000 | 6000 | 4500 | 6000 |
| `HARD_T` | 硬温保护阈值 (×0.1℃) | 470 | 450 | 450 | 450 | 430 | 470 |
| `CUS_PWR_W` | 自控档功率上限 (W) | 45 | 30 | 30 | 30 | 18 | 45 |
| `RAMP_STEP_MA` | 电流爬升步进 (mA) | 500 | 300 | 300 | 300 | 200 | 500 |

对应的 `profiles/*.conf` 文件：`qcom.conf`、`mtk.conf`、`exynos.conf`、`kirin.conf`、`unisoc.conf`，均以 `common.conf` 补齐缺失项。

---

## 三、安装期能力探测

`probe_nodes` 会实测下列节点是否存在且可读，结果写入 `/data/adb/iqoo_gt.state` 与 `ctl.sh status` 的 JSON：

| 探测项 | 含义 |
|---|---|
| `BAT` | 标准电池节点 `battery/capacity` 可读 |
| `VOT` / `DCHG` / `KEEPSOC` | vivo pmic-votable 入口 / `DCHG_FCC` / `KEEP_CHG_SOC`（探测前会先尝试挂载 debugfs） |
| `CMS` / `VFCS` | vivo `cms_class` / `vfcs_class` |
| `CCL` / `CUT` / `ICL` | 标准限流 / 截止 / 输入电流节点是否可写 |
| `COOL` / `TZ` | 是否存在 cooling_device / thermal_zone 数量 |

> **vivo 机型**上 `VOT` / `DCHG` / `KEEPSOC` / `CMS` / `VFCS` 通常应为 `1`。若为 `0`，说明该 ROM 未暴露对应节点，模块会自动降级到通用通道，不影响其它功能。
>
> 所有 vivo 专有节点一律遵循「**存在则用、缺失则静默降级 + 记日志**」原则，绝不因节点缺失而报错或中止。

---

## 四、snapshot 机制（重要）

`apply_profile()` 采用**三态写入**，通过在 `/data/adb/iqoo_gt.conf.snapshot` 中记录「上次写入的默认值」来区分两种情况：

- **值仍是默认值** → 视为未改过 → 跟随新平台档**更新**
- **值被用户改过** → **永久保留**，不覆盖
- **首次安装** → 直接**新增**

安装结束会打印统计，例如：

```
  |- 配置写入 : 新增 12 项 / 更新 0 项 / 保留用户值 3 项
```

### ⚠ 注意事项

- **不要**在删了 `.snapshot` 的情况下重装：此时无法判断「旧默认值」和「用户改过的值」，模块会保守地把它们**当作用户改过而永久保留**。
- **恢复平台默认参数**的正确做法：
  ```sh
  rm -f /data/adb/iqoo_gt.conf /data/adb/iqoo_gt.conf.snapshot
  # 然后重装模块
  ```

---

## 五、四种档位

| 档位 | 名称 | 说明 |
|---|---|---|
| `1` | 低温 | 最保守，控温优先 |
| `2` | 极致 | 激进充电，需散热良好 |
| `3` | 自控 | 按 `CUS_*` 参数自定义（改 `CUS_*` 参数会自动切到此档；改其它参数不换档） |
| `4` | 原厂 | **默认**。交还官方策略，不干预任何节点 |

```sh
sh ctl.sh mode 1|2|3|4       # 切档
sh ctl.sh release            # 一键交还官方：写 MODE=4、停守护、还原节点与原厂充电上限
```

---

## 六、命令行（ctl.sh）

脚本位于模块目录（`/data/adb/modules/iqoo_gt/ctl.sh`），需 **root** 权限。

```sh
sh ctl.sh status                  # 单行 JSON（WebUI 轮询用，68 字段）
sh ctl.sh mode 1|2|3|4            # 切换档位
sh ctl.sh saveparams KEY=VALUE..  # 改参数并强制切到自控档
sh ctl.sh conf KEY=VALUE [...]    # 只写参数，不切档
sh ctl.sh start|stop|restart      # 守护进程启停
sh ctl.sh release                 # 立即交还官方
sh ctl.sh capture                 # 重新记录「官方原厂充电上限」
sh ctl.sh log [N]                 # 日志尾部
sh ctl.sh csv [N]                 # CSV 尾部（含 temp_real 列）
sh ctl.sh nodes | nodes-reset     # 节点映射（其它机型适配）
sh ctl.sh policy-reload           # 通知守护重读策略 JSON
sh ctl.sh jq-status | ensure-jq   # jq 依赖状态 / 自动安装
sh ctl.sh ai                      # AI 代理（curl 转发，规避 WebView CORS）
```

### 可写参数白名单

```
LOW_PWR_W  FAIR_SCHED  LOW_T_UP  LOW_T_DOWN  LOW_T_UP_OFF  LOW_T_DOWN_OFF
EXT_T_UP  EXT_T_DOWN  EXT_T_UP_ON  EXT_T_DOWN_ON
CUS_PWR_W  CUS_PWR_W_OFF  CUS_T_UP  CUS_T_DOWN  CUS_T_UP_OFF  CUS_T_DOWN_OFF
CUS_FORCE_MAX  HARD_T  MAX_FCC  BOOST_MAX_SOC
SCHED_OFF_DELAY  SCHED_ON_DELAY  RAMP_STEP_MA  PROTO_MASK
```

### 量纲校验（越界会被拒绝，命令行与 WebUI 同样生效）

| 参数 | 合法范围 |
|---|---|
| 温度类（`*_T_*`） | 200 – 1000（×0.1℃） |
| `HARD_T` | 300 – 600（×0.1℃，不能关闭；旧配置里的 0 会按 470 处理） |
| 功率（`*_PWR_W*`） | 0 – 2000 (W) |
| `MAX_FCC` | 0 – 30000 (mA) |
| `RAMP_STEP_MA` | 0 – 3000 |
| 延迟类（`*_DELAY`） | 0 – 3600 (s) |
| `BOOST_MAX_SOC` | 0 – 100 |
| 布尔类（`*_SCHED`、`CUS_FORCE_MAX`） | 0 / 1 |

---

## 七、WebUI

模块自带 Web 管理界面（`webroot/`）。在 **KernelSU / APatch 管理器**中安装后，模块卡片会出现「打开」按钮，点击即可直接进入 WebUI，无需自建服务器。

- `webroot/index.html` + `theme.css` + `app.js` —— 界面
- `webroot/api.sh` —— 后端桥接（`act=status|mode|set|setall|tpget|tpset|tpalloff|log|logclear|daemon|fan|release|device`）

**v1.1.0 界面为白色科技风**：浅色玻璃卡片、青蓝渐变、背景粒子流动效，手机竖屏重新排布（实时状态 → 功率曲线 → 档位 → 参数 → 温度伪装 → 进程 → 设备 → 日志）。

功能一览：

- **实时状态**：电量 / 电池温度 / 充电功率 / 充电电流四宫格，另有电压、屏幕状态、系统上限、真实温度、保护进程状态。
- **充电功率曲线**：Canvas 绘制，**0.5 秒刷新**，蓝线为电池实际功率、紫虚线为充电器输入功率，横轴保留近 60 秒，右上角显示当前值与峰值。
- **四档位**：慢充护电池 / 极速快充 / 自己调 / 交给手机，点一下立刻切换，下面实时显示「正在生效」的温度与功率。
- **自己调参数（大白话）**：每个参数都带一句「这是干什么用的」+ 建议安全范围，保存时前端先校验，后端再按量纲白名单校验一遍，越界直接退回并说明原因；保存后自动切「自己调」档并重启保护进程，守护每 3 秒重读配置，改动立刻生效。
- **温度伪装（二级面板）**：点「打开温度伪装面板」弹出底部面板，可分别开关并拖动设置 **电池 / 处理器 / 图形芯片 / 运行内存 / 摄像头** 五路「想让系统看到的温度」；每一路写完立即回读校验，面板上直接显示「已生效 / 部分生效 / 本机不让改」，绝不谎报成功。支持「全部关闭并还原」。
- **保护进程与附加功能**：守护启停、风扇增强、一键交还手机（停止一切干预）。
- **设备信息**：芯片型号、平台徽章、配置档、新增/更新/保留统计、能力标签（直充通道 / 停充控制 / 快充协议 / 温度来源 / 风扇）。
- **运行日志**：只保留「时间 + 一句中文」，例如 `22:47:03 保护已启动`；支持清空。

后端接口：`act=status|mode|set|setall|tpget|tpset|tpalloff|log|logclear|daemon|fan|release|device`。

### KSU 与普通 Web 服务器的差异（重要）

`module.prop` 中已声明 `webui=webroot/index.html`，管理器据此渲染「打开」按钮。但管理器内置 WebView **不是**普通 HTTP 服务器，不提供 CGI 环境，两者取数路径完全不同：

| 运行环境 | 前端取数方式 | 后端入参 |
| --- | --- | --- |
| KernelSU / APatch 内置 WebView | `ksu.exec` 执行 shell，读 stdout | `api.sh` 的 `$1` 位置参数 |
| Magisk / PC 本地 Web 服务器 | `fetch` HTTP 请求 | `QUERY_STRING` / POST body |

为让同一份前端在两种环境都能工作：

- `app.js` 启动时自动探测 `window.ksu` / 全局 `ksu`，命中则走 `ksu.exec`，否则退回 `fetch`；
- 调用前会 `cd` 到模块目录并用**绝对路径**执行 `api.sh`，因为 KSU 下的工作目录不确定；
- `api.sh` 的 `get_qs()` 兼容三种入参：`$QUERY_STRING` → `$1`（`act=status` 或 `?act=status` 均可）→ 从 stdin 读 POST body；
- `api.sh` 只有在检测到 CGI 环境变量（`QUERY_STRING` / `CONTENT_LENGTH`）时才输出 `Content-Type` 等 HTTP 头，命令行模式（KSU 走这条）输出**纯 JSON**，否则前端 `JSON.parse` 会失败。

> 若 KernelSU 下状态卡全部显示 `—` 或提示「API 超时（15s）」，请查看 `webroot/webui.log`；通常是没有 root 权限，或管理器版本过旧不支持 `ksu.exec`。

> Magisk 不支持 `webui` 字段（会被忽略，无副作用），需自行用 `python3 -m http.server` 之类的方式指向 `webroot/`。

---

## 八、真机验证清单

安装后请逐项确认（**需要真实 root 环境**）：

### 安装期
- [ ] 安装日志中「平台」与你机器实际 SoC 一致（天玑机应显示 `mtk`）
- [ ] 「SoC」「机型」信息正确
- [ ] `iqoo_gt.conf` 按所选平台生成，参数与本文档表格一致
- [ ] 若此前手改过参数，日志中「保留用户值 N 项」与你的修改项数吻合
- [ ] `probe_nodes` 结果与真实能力吻合（vivo 机 `VOT`/`DCHG`/`KEEPSOC`/`CMS`/`VFCS` 应为 `1`）

### 运行期
- [ ] `sh ctl.sh status` 的 `directReal` 与 `DIRECT` 一致
- [ ] `status` 中 `plat` / `profile` 字段与安装日志一致
- [ ] **天玑设备必验**：`realTemp` 不为 `-1`；开启温度伪装后 `tpoffActive=1` 且界面出现红色警示
- [ ] 无 `/dev/fanpwm` 的机型上 `fanctld` 自动跳过（不报错）
- [ ] 四档位切换后实际电流/温度行为符合预期
- [ ] 日志 `iqoo_gt.log` 与 CSV 正常增长，CSV 含 `temp_real` 列
- [ ] **KSU WebUI**：管理器模块卡片点「打开」能进界面，状态卡显示实时数据而非 `—`，且无「API 超时（15s）」提示

### 卸载后
- [ ] 温度伪装已关闭
- [ ] keep / force / 协议位图已释放（`ctl.sh status` 中 `keepSoc` 为 `0/0`，`stale` 为 0）
- [ ] 原厂充电上限已还原（`ORIG_UPPER` → `settings put secure smart_charge_upper_value`）
- [ ] 守护进程已退出、无残留

### WebUI
- [ ] 管理器内置 WebView 中 `api.sh` 能正常返回 JSON（KSU 走 `ksu.exec`，无 HTTP 头）
- [ ] 权限正常：`ls -l webroot/api.sh` 为 `-rwxr-xr-x`
- [ ] 六种平台徽章配色与设备实际平台一致
- [ ] 四档位切换、参数保存、守护启停、温度伪装、一键交还、日志加载均可用

---

## 九、文件结构

```
iqoo_gt/
├── module.prop                 # 模块信息
├── customize.sh                # 安装脚本（含检测 → 选档 → 写入）
├── service.sh                  # 开机服务（启守护、节点校验）
├── uninstall.sh                # 卸载恢复
├── ctl.sh                      # 控制入口
├── lib.sh                      # 公共函数库
├── daemon.sh                   # 守护进程主体
├── policies.jq                 # 策略解析
├── COPYING                     # GPLv3 全文
├── profiles/
│   ├── detect.sh               # 平台探测
│   ├── common.conf             # 通用兜底
│   ├── qcom.conf  mtk.conf  exynos.conf  kirin.conf  unisoc.conf
├── ext/
│   ├── enhance.sh / enhance.conf.default（实际配置在 /data/adb/iqoo_gt.ext.conf）
│   ├── tpspoof.sh              # 分区温度伪装引擎（电池/处理器/图形芯片/内存/摄像头，写后回读）
│   ├── tpoff                   # 旧版整体温度伪装二进制（保留，已不被调用）
│   ├── fanctld / fan.conf(.orig)
├── webroot/
│   ├── index.html  theme.css  app.js  api.sh  bgm.mp3
└── META-INF/com/google/android/
    ├── update-binary           # 解包器（自实现，含 SKIPUNZIP 配合）
    └── updater-script          # 占位（#MAGISK）
```

运行时文件：

| 路径 | 用途 |
|---|---|
| `/data/adb/iqoo_gt.conf` | 用户配置 |
| `/data/adb/iqoo_gt.conf.snapshot` | 默认值快照（三态写入用） |
| `/data/adb/iqoo_gt.state` | 运行状态 / 探测结果 |
| `/data/adb/iqoo_gt.ext.conf` | 增强层配置（温度伪装 / 风扇 / 温控服务开关、真实热区路径） |
| `/data/adb/iqoo_gt.log` / `.csv` | 日志 / 数据 |
| `/data/adb/iqoo_gt.policies.json` | 策略 |
| `/data/adb/iqoo_gt.pid` | 守护 PID |
| `/data/adb/iqoo_gt.tpspoof.conf` | 五路温度伪装开关与目标温度 |
| `/data/adb/iqoo_gt.tpspoof.st` | 每路伪装结果（ok / part / ro / none） |
| `/data/adb/iqoo_gt.tpspoof.orig` | 伪装前原值（关闭时按此还原） |
| `/data/adb/iqoo_gt.tpspoof.nodes` | 已被改写的节点清单（守护读真实温度时绕开） |

---

## 十、常见问题

**Q：安装时平台显示 `generic` / 未知？**
A：说明 `getprop` 未暴露可识别的平台字段。模块会落最保守参数并正常安装，功能不受影响。可用 `IQOO_GT_FORCE_PLAT=你的平台` 重装来手动指定。

**Q：天玑机型温度读数异常？**
A：天玑温度节点单位可能是 `0.1℃` 或 `m℃`，`real_temp()` 会按量级自动判别（`PLAT_MTK_TEMP_UNIT_NOTE`）。若仍不对，请提 issue 附上节点原始值。

**Q：改了参数但重装后没生效？**
A：这是 snapshot 机制在保护你的修改。若要恢复默认，删除 `iqoo_gt.conf` 与 `iqoo_gt.conf.snapshot` 后重装。

**Q：换了新机型想复用配置？**
A：直接装。安装期会重新探测平台，未被你手改过的参数自动跟随新平台档更新。

---

## 十一、许可

本二改版沿用原项目许可：**GPLv3 + 附加条款**（禁止商业售卖 / 禁止加密闭源 / 必须保留版权声明 / 修改需注明）。完整条款见随包 `COPYING`。

模块内含上游 `charging_control` 与 `ExtremeGT` 组件，其版权归各自原作者所有；完整版权声明保留在相关源文件头部与 `COPYING` 中（GPL 要求，不能删除或改写为他人）。

再次提醒：**本项目完全免费**，如果你花钱购买了此模块，说明你被骗了。

---

## 十一乙、v1.1.2 更新（WebUI 背景音乐 + 署名统一）

- 打开 WebUI 自动播放 `Axel F`（`webroot/bgm.mp3`，64kbps 单声道，约 1.36MB，循环，音量 35%）。
- 右上角新增 ♪ 按钮：随时开关背景音乐，选择记在本机，下次打开保持。
- 浏览器/WebView 若拦截「有声自动播放」，第一次点屏幕任意位置就会开始，并弹一条提示；页面切到后台自动暂停，回来续播。
- 全模块对外署名统一为「雪花」（界面、`module.prop`、安装横幅、README）；上游 GPL 版权声明按许可要求保留在源文件头部与 `COPYING`。
- 顺手修掉两处窄屏问题：320px 宽时顶栏第三个按钮被挤出屏幕；「系统充电上限」文字与右侧「真实温度源」重叠。

---

## 十一甲、v1.1.1 修复说明（曲线冻结 + 交还漏停 + 若干误报）

**功率曲线**

- 没在充电时不再往曲线里塞 0：状态不是 `Charging` 且电流/功率都很低时，曲线冻结、提示「没在充电，曲线已暂停」。
- 拔掉超过 15 秒再插上，会清掉上一段重新记录，避免把中间的空档画成一条「连续充电」的假曲线。
- 画布不再每 0.5 秒重建（只在尺寸变化时重建），少闪、少耗电。

**一键交还的漏洞（重要）**

- 旧版 `ctl.sh release` 只停守护进程，**温度伪装和风扇仍在跑**，交还后系统看到的还是假温度。现在交还会：关掉五路伪装并还原 → 关风扇 → 恢复系统温控服务 → 清空这些开关，重启也不会自己再开起来。
- 开机服务补了一步：即使用户当前是「交给手机」档（守护没开），上次开过的温度伪装/风扇也会在开机后恢复，不再重启即失效。

**其他修掉的 bug**

- 正常充电时必弹的「停充控制没确认生效」误报：旧条件只看 `directReal=0 && 电流>500`，而正常充电本来就没接管停充。现在只在「模块要求停充（direct=1）但节点没接管」时才报。
- 非 aarch64 机器永远开不了温度伪装：`enhance.sh` 还留着旧二进制时代的架构门禁，而新引擎是纯 shell。已去掉。
- 状态文件不存在时 `EXT_TPOFF_ACTIVE` 写不进去，守护会用被伪造的温度做判断（假保护）。现在会自动创建状态文件。
- 小数格式节点（如 `38.50`）被写成 `38.0`，回读不一致被误判成「不可写」；现在保持原小数位。
- 快速连点温度伪装开关会丢操作（上一个请求没回来就 return）；改成队列，按顺序全部执行。
- 放电时把放电数据标成「充电功率/充电电流」；现在标题会跟着充放电状态切换。
- 原厂档/不限功率时「正在生效 0.0℃」；现在显示「不限」。
- 温度伪装后台没跑时摘要仍显示「已生效」；现在显示「后台没在跑」。
- 面板打开时背景还能滚、只能点 ✕ 关；现在锁背景滚动，点遮罩也能关。
- 屏幕状态/电压/电量读不到时显示英文 `Unknown` 或 `0.00 V`；统一显示「读不到 / —」。

---

## 十一半、v1.1.0 更新说明（大白话 + 白色科技风 + 分区温度伪装）

**1. 日志只留「时间 + 一句中文」**

- 所有日志写入统一为 `HH:MM:SS 一句话`，去掉了 `[svc]`、`[uninstall]`、`====` 分隔线、`pid`、`MODE=`、`HARD_DIRECT`、`jq`、节点路径等技术词。
- 示例：`22:47:03 保护已启动`、`22:50:11 温度偏高（42.5），已暂停充电降温（电量 63%）`、`23:01:20 快充协议已交回手机`。
- 日志文件超过 64KB 自动保留最后 300 行，不会无限长大。WebUI 日志卡新增「清空」。

**2. 自控参数全部改成人话，并「实质性生效」**

| 界面名称 | 后台键 | 作用（界面同款说明） | 建议范围 |
|---|---|---|---|
| 最高保护温度 | `HARD_T` | 电池热到这个温度，任何模式都暂停充电 | 30~60℃ |
| 「自己调」停充温度 | `CUS_T_UP` | 到这个温度暂停充电 | 20~60℃ |
| 「自己调」恢复充电温度 | `CUS_T_DOWN` | 降到这个温度继续充，需比停充低 2℃ 以上 | 20~59℃ |
| 充电功率上限 | `CUS_PWR_W` | 最多允许多少瓦，0 = 不限制 | 0~150W |
| 最大充电电流 | `MAX_FCC` | 电流上限，越大越快也越热 | 500~20000mA |
| 电流爬升速度 | `RAMP_STEP_MA` | 每 3 秒允许多加多少电流，调小更平顺 | 0~2000mA |
| 熄屏后多久切省电 | `SCHED_OFF_DELAY` | 熄屏后等多少秒再降功率 | 0~600 秒 |

- 新增 `act=setall`：一次请求批量写 7 个参数，避免 7 次往返。
- 前端先做范围与「恢复线必须低于停充线 2℃」校验，后端 `vcheck` 再按量纲校验一次；越界会明确提示，不再静默跳过。
- 保存后自动切「自己调」档并重启保护进程；守护本身每 3 秒重读配置，即使不重启也会在一个周期内生效。
- 0.5 秒轮询不再覆写输入框（只有首次进入、手动刷新、保存后回读才回填），避免打字被冲掉。

**3. WebUI 改白色科技风，允许整体重排**

- 浅色底（`#eef4fd`）+ 玻璃拟态卡片 + 青蓝渐变，背景为 Canvas 粒子流（40 个粒子、近邻连线），并在系统开启「减少动态效果」时自动关闭。
- 手机竖屏顺序：实时状态 → 功率曲线 → 档位 → 参数 → 温度伪装 → 进程/风扇 → 设备 → 日志。
- 功率曲线改为浅色网格 + 蓝色实线（电池功率）+ 紫色虚线（输入功率）+ 线下渐变填充 + 末端光点。

**4. 温度伪装：二级面板 + 五路独立可调 + 写后回读**

- 新增 `ext/tpspoof.sh` 分区温度伪装引擎，取代原来只能整体开关的 `tpoff` 二进制（文件仍保留，不再调用）。
- 五路：电池（`batt`）、处理器（`cpu`）、图形芯片（`gpu`）、运行内存（`ddr`）、摄像头（`cam`），每路独立开关 + 目标温度（25~65℃）。
- 电池路写 `/sys/class/cms_class/{fixed_temp,primary_board_temp,main_batt_temp,bat_btb_temp}` 与可写的 `power_supply/battery/temp`；其余四路扫 `/sys/class/thermal/thermal_zone*` 按 `type` 关键词匹配（gpu/kgsl/mali、ddr/dram、cam/camera、cpu/cluster/core/soc/tsens 等）。
- 单位自适应：按节点原值判断是 ℃ / 0.1℃ / 0.01℃ / 毫℃，写入后立刻 `cat` 回读比对：一致才算生效（`ok`），只读记 `ro`，部分可写记 `part`，找不到节点记 `none`。
- 首次写前备份原值到 `/data/adb/iqoo_gt.tpspoof.orig`，关闭或停止时按原值还原；守护进程每 1 秒重新施加一次，防止被系统改回。
- 面板状态文案直接给结论：`已生效：38℃（12 个温度节点全部校验通过）` / `部分生效：8/12 个节点可写，其余内核只读` / `本机不让改：找到 10 个节点都是只读的`。
- 接口：`act=tpget`（读状态）/ `tpset&z=cpu&on=1&t=46`（设置）/ `tpalloff`（全部关闭并还原）。

> 说明：本容器没有真机的 `/sys/class/cms_class` 与可写 `thermal_zone`，只能验证「写不进去会如实报 ro/none，不会谎报 ok」；是否真正生效需在手机上开面板看状态文字。

---

## 十二、v1.0.1 修复说明

- debugfs：开机与守护启动时都会确保已挂载，不再出现「没挂载 ⇒ 直驱/限流静默失效」。
- WebUI：守护启停、风扇、温度伪装、日志、释放全部改为真正可用并返回合法 JSON；日志路径与多行转义已修。
- 释放：`release` 现在会切到原厂档并停守护，不会被守护 3 秒内抢回。
- 改参数：只有改 `CUS_*` 才切自控档，不再因调一个温度线就跳到「强制最大电流」。
- 增强层：随守护自动拉起并巡检，配置移到 `/data/adb/iqoo_gt.ext.conf`；温度伪装开启时温度墙取「电池节点 / 真实热区」较大者。
- 安全：`HARD_T` 限 300–600；`nodes` 路径限 `/sys/` 且禁 `..`；CLI 与 WebUI 统一量纲校验；恢复线必须低于转直驱线。
- 原厂档不再每 3 秒无条件写节点；没有原厂充电上限的机型不再被写入 `smart_charge_upper_value=95`。
---
## 十三、v1.0.2 修复说明（摘要）
详见随包 `PATCH_NOTES_v1.0.2.txt`，六项：
- `TEMP_INVALID` 时完全交还原厂，不再带着「温度无效」继续限流。
- 温度伪装开启但真实热区读不到 → 判定温度无效（不再用假的伪装值做决策）。
- 直驱必须写入并回读确认才算 `DIRECT=1`。
- 限流写入回读失败 → 清 `APPLIED` 并下拍重试。
- `GEN_PWR` 的 100mA 档位向下取整（不再静默四舍五入到上一档）。
- 仅回读值一致才认定为写入成功。
---
## 十四、v1.0.3 修复说明
> 同 v1.0.2：以下改动全部为**静态审阅 + 语法校验**，**未在真实 iQOO 设备上验证节点语义**。
> 涉及节点读写的改动（`fanOk`、`DR` 宽限）请在真机确认后再长期使用。

### 1. 版本号三处不同步（已修）
升级前 `module.prop` 写 `v1.0.2`、`README.md` 写 `v1.0.1`、`webroot/index.html` 页脚写 `v1.0.0`。
管理器和网页显示的版本号互不一致，用户无法确认自己刷的是哪个版本。现已统一为 `v1.0.3 (10003)`。

### 2. 「风扇」能力徽章永远灰显（已修）
WebUI 读 `fanOk` 判断风扇徽章，但 **整个后端从未产出过该字段**（`api.sh` / `ctl.sh` / `daemon.sh` 均无）。
⇒ 即使 `EXT_FAN=1` 且 `fanctld` 正常运行，徽章也一直显示关闭。
现由 `ctl.sh status` 按三条件计算并输出 `fanOk` / `fanCap`：
- `fanCap=1`：存在 `/dev/fanpwm`（真有风扇硬件）
- 配置 `EXT_FAN=1`（读 `/data/adb/iqoo_gt.ext.conf`）
- `ext/run/fanctld.pid` 对应进程存活
三者全满足才是 `fanOk=1`。新增 `fanCap` 便于区分「没硬件」与「有硬件但没开」。

### 3. 写操作结果被静默丢弃（已修）
`api.sh` 的 `set` / `release` / `daemon` / `fan` / `tpoff` 分支都把 `ctl.sh`（或 `enhance.sh`）的返回值存进 `_r`，
然后**直接丢弃**，只返回 `status`。结果：越界被跳过、写入失败、二进制缺失等错误在网页上完全看不到，
用户以为设置成功、其实节点没动。
现新增 `write_then_status()`，返回体带上 `msg`（后端实际文本结果）；前端 toast 通过 `withMsg()` 把它一并显示。

### 4. `api.sh` 的 `set` 白名单缺 `MODE`（已修）
`ctl.sh conf` 接受 `MODE`，但 `api.sh set` 的白名单没有它，网页无法改档位。
现补入 `MODE`，并加独立量纲校验（1–4）；且 `MODE` 走 `ctl.sh mode` 而非 `saveparams`
——后者语义是「写参数 + 自动切自控档」，用它改档位会把用户选的档位又改回 3。

### 5. 直驱判定误报（已修）
`DR`（`directReal`）原来只认「电流 < 300mA」。刚进直驱的首拍/次拍电流尚未收敛，
会误报「直驱未生效」，前端随即弹「直驱未确认生效且电流偏高」的假告警。
现拆成两档：
- `directReal=1`：keep 已接管 **且** 电流已收敛（<300mA）
- 宽限：keep 已接管 **且** 守护在跑 → 也判 `directReal=1`（等电流自然收敛）
通用通道（`CHG_OFF`）同理。

### 6. Exynos / 麒麟平台档键不全（已修）
`profiles/mtk.conf`、`unisoc.conf` 是全量键；`exynos.conf`、`kirin.conf` 只写了 11 个键。
缺失的 `LOW_T_UP/LOW_T_DOWN/EXT_T_UP_ON/EXT_T_DOWN_ON/CUS_T_UP_OFF/CUS_T_DOWN_OFF/FAIR_SCHED/BOOST_MAX_SOC/PROTO_MASK/SCHED_*` 
全部落到 `daemon.sh` / `ctl.sh` 的**硬编码缺省**（骁龙口径）上。
⇒ Exynos / 麒麟机型实际跑的是代码默认值，而不是 README 宣称的「平台保守档」。
现已补齐全部键，让平台档真正生效，UI「参数」卡也显示真实值。

### 7. 平台名映射不一致（已修）
`detect.sh` 无法识别平台时返回 `unknown`，而 `app.js` 的 `PLAT_LABEL` / `PLAT_CLASS` 只登记了 `generic`。
⇒ 未知平台时徽章 class 与名称双双回退（显示「未知平台」）。现已同时接受 `unknown` / `generic`，
并把麒麟的平台名统一为 `华为麒麟`（与 `detect.sh` 的 `plat_display_name` 一致，此前 app.js 写的是「海思麒麟」）。

### 8. 过期告警文案 + 缩进（已修）
`daemon.sh` 在 `battery/capacity` 读不到时提示「直驱保持会退回 50% 兜底」，
但 `keep_on` 早已改为「SOC 无效直接跳过本拍」，**兜底已不存在**。
文案会误导用户以为有保护，实际是没有。现已改为「本拍直驱保持跳过（无兜底保护）」并补回缩进。

### 9. `customize.sh` 的 `ui_print()` 重复定义（已修）
第 20 行与第 37 行各定义一次（实现完全相同），中间只隔一段 SKIPUNZIP 注释块。
属删改遗留：两处可分别改动会造成「改了没生效」的困惑。已删除第二次定义并加注释锚点。

---
### 未改动 / 已知限制
- `ext/fan.conf` 的 `batt_src=/sys/class/cms_class/main_batt_temp` 是 vivo 专有节点。
  非 vivo 机型该路径不存在，但 `fanctld` 在无 `/dev/fanpwm` 时整体跳过，故实际影响有限；
  若你的机型有风扇但温度源不对，请改 `fan.conf` 的 `batt_src`。
- `tpoff` / `fanctld` 二进制**未做任何修改**（原样调用），其内部行为不在本版修复范围内。
- 所有节点语义仍未经真机验证，见文首免责说明。
