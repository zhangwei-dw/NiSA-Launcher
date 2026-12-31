<div align="center">

# NiSA 桌面 · 驾驶舱 2.0

**为老车机而生的车机桌面 —— 纯 Java、无 Gradle、无 AndroidX、无第三方依赖**

面向 HSAE NTDA3 平台车机（Android 9 / 1920×1080，设计空间 1280×720）的社区版 Launcher。
一颗 `HomeActivity` 同时注册 `HOME` 与 `LAUNCHER`，整套 UI 是手写 View 树。

`main` 分支当前为 **v2.0.2**（`versionCode 25`），涵盖驾驶舱 2.0 重设计、无线 ADB、Root 权限检测与 root 应用禁用；逐版本改动见 [CHANGELOG.md](CHANGELOG.md)。

[![Version](https://img.shields.io/badge/version-v2.0.2-blue.svg)](CHANGELOG.md)
[![License](https://img.shields.io/badge/license-GPL--3.0-blue.svg)](LICENSE)
[![Platform](https://img.shields.io/badge/platform-Android%209%20(实测)-green.svg)](#)
[![Size](https://img.shields.io/badge/APK-~580KB-orange.svg)](#)
[![Deps](https://img.shields.io/badge/dependencies-0-brightgreen.svg)](#)

</div>

---

## 驾驶舱 2.0：双主页 + 三态自适应主舞台

v2.0.0 起桌面改为**两页**（旧的卡片式 / 信息页 / 极简模式三套主页仍保留，可回滚，见文末）：

- **第 1 页 · 主页**：顶部常驻仪表条 + 中间三态主舞台 + 底部三张信息卡 + 悬浮 Dock。
- **第 2 页 · 壁纸页**：整屏壁纸 + 左下角大时钟 / 日期；上滑升起壁纸库托盘选图 / 导入，空白处双击切下一张。左右滑动在两页间跟手切换，底部两枚圆点跟随当前页。

### 三态自适应主舞台

由唯一状态入口 `DataHub.navState()` 驱动，260ms 去抖 + 180ms 交叉淡入，三套舞台常驻、切换不重建 View：

| 状态 | 舞台内容 |
|---|---|
| **驾驶态** | 转向大箭头 + 距离 / 路名 + 随后道路 + 车道推荐 + 红绿灯倒计时 + 电子眼 / 路况 + 剩余里程 / ETA；**点左侧转弯区或路名直接进高德** |
| **巡航态** | 路名路牌 + 车道 + 灯组 + 电子眼 + 三目的地（回家 / 公司 / 学校）；点路牌 / 路名进高德 |
| **驻车态** | 时钟 / 日期 + 三目的地 + 车况条 + 透明车模（带接触阴影与夜间尾灯辉光）；**点车模区域进高德** |

无数据的区块整体隐藏，不出现空壳占位。

### 顶栏、Dock 与三卡

- **顶栏仪表条 `DashTopBar`**：左「N」品牌徽标 + 天气迷你行；中车速 + 限速圆牌；右 Wi-Fi / 热点 / 蓝牙连接组（整组一个热区，点开快捷面板）+ 时钟 / 日期。
- **浮动 Dock `DashDock`**（两页共用）：左 **无线 ADB IP 胶囊**（显示 `本机 IP:5555` 与 ADB 开/关，**点按直接切换无线 ADB**）；中 5 个应用入口（电话 / 音乐 / 导航 / 收音机 / 全部应用）；右昼夜切换 + 快捷面板入口。
- **右侧三卡**：媒体卡（曲名 / 进度 / 播放控制 + 蓝牙·USB·FM 三音源芯片）、天气卡（温度 / 天气 / 高低温 / 风向 / 更新时间，无数据可点重试）、快捷应用卡（2×2 四宫格，与快捷面板共用同一份常用应用，空槽可换应用，右上「全部 ›」进应用抽屉）。

### 车模：昼夜双槽 + 纯黑底自动去背

设置 → 车模内页 `DashSettingsCar`：白天 / 夜间**两张照片分开上传**（PNG / JPG / WebP，走系统文件选择器免存储权限，>20MB 或非图片直接拒绝不覆盖旧图）。

「纯黑底自动去背」默认开启：亮度阈值取前景 → 3×3 膨胀封缝 → 从四条边 4 邻域泛洪填背景 → 3×3 腐蚀收边 + 高斯羽化；只吃与画面边界连通的黑色区域，不抠穿夜间侧窗 / 轮胎 / 底盘；源图本身透明的像素保持透明；去背后不透明像素不足 5% 时判定不是黑底图，自动回退按原图保存并提示，绝不产出空白车模。支持「恢复默认」回到内置车模。

## 设置页（7 组 13 项）

左侧 7 组导航（桌面 / 导航与媒体 / 车模 / 常用地址 / 高级 / 原车设置 / 关于），点哪组右侧只显示哪组；点「车模」进入独立内页，返回回到之前选中的组。配色走夜 / 昼两套设计令牌（`DashTokens`），回页 / 回前台时自动重刷极性，不重建页面、不丢滚动位置。

| 分组 | 内容 |
|---|---|
| 桌面 | USB 随机播放 · 天气城市 |
| 导航与媒体 | 原车导航独立音量 · 高德控制包 · USB 歌词（全屏歌词 / 手动选歌词 / 偏移） |
| 车模 | 白天 / 夜间照片、去背开关、恢复默认 |
| 常用地址 | 常用地址（学校） |
| 高级 | 飞行日志 · 系统自检 · **无线 ADB** · **Root 权限** |
| 原车设置 | WLAN / 热点 · 蓝牙 · 显示 · 声音 · 时间 · 行车视频 |
| 关于 | 版本 · 查看更新记录（离线可看） |

**隐藏回滚**：关于 → 2.5 秒内连点「版本」5 次，在驾驶舱主页（`homePage=3`）与旧极简页（`homePage=2`）之间切换；`homePage=0/1` 仍可切回卡片页 / 信息页（`Prefs` 上限 3，老用户首次启动自动落到新桌面）。

## 无线 ADB · Root 权限 · 应用禁用

- **无线 ADB（`WirelessAdb`）**：设置 → 高级开关，或直接点左下角胶囊。后台线程走 `su` 设置 `service.adb.tcp.port` / `persist.adb.tcp.port` 为 5555 并 `stop adbd; start adbd`；以 `127.0.0.1:5555` 端口真实监听为成功判据（不只看 su 退出码），关闭时清空属性并重启 adbd。状态存 `Prefs`，开机由 `BootReceiver` 自动恢复。IP 优先取 `wlan*`，其次热点 `ap*` / `softap*`、有线 `eth*`，兜底 `WifiManager`。
- **Root 权限（`RootAccess`）**：设置 → 高级「Root 权限」，点「检测 root」或整行执行 `su -c id`（后台线程、最长 12 秒）。设备无 su 显示「未检测到 su · 设备未 root」；有 su 未授权由 Magisk / SuperSU 弹窗，允许后返回 `uid=0` 即完成获取（Magisk v31+ 已取消弹窗，需在 Magisk → 超级用户 中手动给本应用授权）；被拒 / 超时显示「未授权 · 点按重新申请」。
- **应用抽屉长按「禁用 / 启用」只走 root**：`AppRepo.setAppDisabled` 在一次 `su` 内依次尝试 `pm disable <pkg>` / `pm disable --user 0` / `pm disable-user --user 0`（启用对应 `pm enable`），以系统真实启用状态翻转作为成功判据；失败不再跳系统「应用详情」页，改为 toast 引导到 设置 → 高级 → Root 权限 授权后重试。已禁用应用仍留在应用列表里，显示「已禁用 · 点击启用」，点一下即可恢复。
- **开机自启最高优先级**：`BootReceiver` 与 `HomeActivity` 的 `HOME` 意图过滤器 `android:priority` 均为 `2147483647`；开机后再由「定时 + 失焦即回抢」把被车机桌面 / 高德顶掉的前台抢回来。无 root 的设备除无线 ADB 与应用禁用外其余功能全部可用（Root 检测仍可运行，只是回报「未 root」）。

> 无线 ADB 与其它进程同时操作、卸载残留等边界情况见下文 [已知限制与注意事项](#已知限制与注意事项)。

## 它到底特别在哪

### 1. 纯手写，一颗 APK 打天下
- **0 依赖**：aapt2 → javac → d8 → zipalign → apksigner 一条 Gradle-free 构建链（`tools/build_apk.py` / `tools/build_apk.ps1`）
- 当前 APK 约 **580 KB**：驾驶舱双主页 + 三态舞台 + 导航 / 音乐 / 天气 / 壁纸 / 应用管理 / 设置全在其中
- `ScalingRoot` 把 1280×720 设计空间等比缩放到实屏（1920×1080 恰好 1.5×）

### 2. 图标运行时绘制，84 种车道状态零位图
车道箭头 / 环岛 / 罗盘 / 天气 / 转向图标全部运行时绘制——`LanePainter`（84 种车道状态参数化拼装）、`RoundaboutPainter`（三点定圆拟合）、`Vec`（path→位图），颜色随昼夜实时变。

### 3. 音乐三音源仲裁 + USB 歌词引擎
蓝牙 A2DP + USB 音乐 + FM 收音三路并存，按音源优先级仲裁显示，切源不串台；USB 歌词支持多编码解析、后台异步匹配、手动选歌词 / 偏移校准与全屏歌词浮层。

### 4. 导航数据全部来自真实协议
解析高德车机版**标准协议广播**（10001 引导 / 13012 车道 / 13011 路况与电子眼 / 60073 红绿灯），与高德车机版的交互只依赖其公开协议；车机服务经平台公开 binder 服务名互操作。
**不包含、不分发任何厂商 SDK 或固件文件**（详见 [NOTICE](NOTICE)）。

`tools/demo_broadcast.py` 把这套协议做成了演示注入器，adb 一条命令注入，不连车机也能看到完整导航 UI：

```bash
python tools/demo_broadcast.py 全要素    # 中文场景名直接可用
```

### 5. 其它功能
| | |
|---|---|
| **天气** | 高德接口：定位 → 逆地理 → 实时天气 + 风力，30 分钟自动刷新；不使用运营商 IP 猜城市 |
| **昼夜切换** | 车灯信号优先 → 设置轮询 → 时间兜底；Dock 太阳/月亮一键翻转，全局令牌换极性 |
| **应用抽屉** | 动态查询 + 安装/卸载广播同步 + 排序 / 隐藏 / 搜索 / 长按禁用·卸载 + 内置「场景助手」瓦片 |
| **快捷面板** | 两侧上滑呼出，与主屏应用卡共用常用应用；支持长按换格 / 清空 |
| **超速提醒** | 高德限速 + 实速超速时整屏边缘红闪（`EdgeFlashView`，60 秒限流一次） |
| **保活** | 前台服务防低内存车机 LMK 杀桌面；后台数据层照收，回前台全量刷新 |
| **飞行日志** | 可开关，写 `/sdcard/nisalog/`，14 天自动清理，U 盘可读；含 BOOT / ROOT / ADB 等事件 |

## 构建

仓库没有 Gradle，只有一条 `aapt2 → javac → d8 → zipalign → apksigner` 的命令行链路：

```bash
python tools/build_apk.py \
  --build-tools <Android SDK>/build-tools/30.0.3 \
  --android-jar <Android SDK>/platforms/android-19/android.jar \
  --java-home <JDK8+ 目录>
```

- **工具链**：Android SDK 的 build-tools **30.0.3** 与 platforms/**android-19**，JDK 8 及以上（JDK 17 实测可用）；Windows 可直接用根目录的 `build.cmd` / `build.ps1`。
- **默认产物**：正式包 `launcher/build/out/NiSA_<version>-local.apk`（`HOME` + `BootReceiver` 都在）。
- **验收 / 共存包**：

  ```bash
  python tools/build_apk.py \
    --build-tools <SDK>/build-tools/30.0.3 --android-jar <SDK>/platforms/android-19/android.jar \
    --java-home <JDK8+ 目录> \
    --preview --preview-suffix cockpit2 --preview-label "NiSA驾驶舱2.0验收版" \
    --keep-home --keep-boot --apk-tag r4
  ```

  - `--preview` 会给包名追加 `.<suffix>`、版本名追加 `-preview`，可与正式版同机共存；**默认会剥掉 `HOME` 分类与 `BootReceiver` / `AccStateReceiver`**，要让验收包也能「设为桌面 / 开机自启」就必须同时给 `--keep-home` 和 `--keep-boot`。
  - `--apk-tag` 只影响输出文件名（如 `NiSA_2.0.2-cockpit2-r4.apk`），同为 `.cockpit2` 包名的各轮验收包直接覆盖安装即可，文件名带代号方便留档对比。
  - 验收包包名与正式包不同（`.cockpit2` 后缀），可在同一台车上共存；系统「默认应用 → 主屏幕应用」里两个都会出现，选哪个哪个就是桌面。
- **签名**：首次构建自动在 `launcher/keystore/debug.keystore` 生成调试密钥（已 `.gitignore`，**不入库**）；多台机器各自构建的包签名不同，装不上时先卸载旧包，或分发同一份基线 APK。
- **更新记录**：`CHANGELOG.md` 在构建时原样写入 APK 内 `assets/changelog.txt` 供「设置 → 关于 → 更新记录」离线查看，改完文案需重新构建才会打包。

## 目录

```
├── launcher/            工程本体(app/src/main/{java,res})
├── docs/                功能设计文档 / 动态壁纸 / 路况与红绿灯说明 / 截图
├── tools/               Gradle-free 构建链 + 演示数据注入器(demo_broadcast.py)
├── build.cmd / build.ps1 / release.ps1   一键构建与发布
├── CHANGELOG.md         更新记录
├── LICENSE              GPL-3.0
└── NOTICE               声明文件
```

## 兼容性

| 项目 | 说明 |
|---|---|
| 目标平台 | HSAE NTDA3 车机（实测 Android 9，1920×1080，设计空间 1280×720 等比缩放） |
| 基线 | `minSdkVersion 16` / `targetSdkVersion 19`，15 条权限，APK 约 580 KB |
| 需要 root 的功能 | 无线 ADB、Root 权限检测、应用列表长按「禁用 / 启用」需要设备具备可用 `su`（Magisk 等）；没有 root 时这三处会明确提示失败，其余功能全部可用 |
| Root 管理器 | Android 9 车机推荐 **Magisk**（非 GKI 内核也可用）；**v31 起取消「调 su 自动弹窗」**，需先在 Magisk → 超级用户 里手动给本应用授权，「检测 root」才会返回 `uid=0`；界面异常可退回 v27.x / v28.x |
| 其它设备 | 手机能装能跑（强制横屏）；车灯 / 车速 / 车辆数据依赖对应平台服务，读不到时相关区块整体隐藏 |

## 已知限制与注意事项

- **无线 ADB 与其他工具共存**：`persist.adb.tcp.port` 全系统只有一个值，后写覆盖先写——若别的脚本 / 电脑端工具把端口改成别的值或切回 USB，最终听谁的看最后一次写入。本应用的成功判据是 `127.0.0.1:5555` 端口在监听：若 5555 碰巧被别的服务占用，可能误判为已开启；另外开机自动恢复线程与手动关闭之间没有加锁，抢在同一时刻点关闭时可能状态与界面不一致，再点一次即可拉平。`stop adbd; start adbd` 由 init 串行调度，不会把 adbd 弄坏。
- **无线 ADB 卸载残留**：`persist.adb.tcp.port=5555` 写在系统属性里，卸载桌面不会自动清；不再需要时请在设置里关闭，或手工 `setprop persist.adb.tcp.port ""` 并重启 adbd。只跑验收的机器请留意这一点。
- **应用禁用只走 root**：没有 root 时不会再把用户带去系统「应用详情」页，只 toast 提示到 设置 → 高级 → Root 权限 授权后重试；首次 `su` 可能弹授权窗（Magisk v31 需手动授权）。
- **设置页极性刷新时机**：设置页只在「回到该页 / 回前台」时比对昼夜极性并就地重刷，正停在设置页不动时车灯翻转不会立刻变色；另三套旧主页（卡片式 / 信息页 / 极简）保留可回滚，但只有有限的回归覆盖，旧主页白昼档唤出快捷面板时为浅底（面板内字色同步，属全局同一极性的取舍）。
- **只能真机确认的项**：导航 72px 中文路名（如「滨海大道」）在窄宽度下是否裁切、`gfxinfo` 帧耗时、`meminfo` PSS 等性能指标需实机采集。

## 免责声明

本项目仅供学习与个人研究使用，按"现状"提供，不含任何保修。请勿在驾驶中操作或调试；
因安装、使用本软件造成的任何车辆功能异常或损失由使用者自行承担。本项目为非官方社区
作品，与东风日产、HSAE、高德等公司无任何隶属或合作关系；NISSAN、QASHQAI、逍客及相关
商标归其权利人所有，项目中出现仅用于描述设备兼容性。

## 许可证

[GPL-3.0](LICENSE)
