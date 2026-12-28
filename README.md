<div align="center">

# NiSA 桌面

**为老车机而生的车机桌面 —— 474 KB，无 Gradle、无 AndroidX、无第三方依赖**

适配 HSAE NTDA3 平台车机（Android 4.4.3 / API 19 / armeabi-v7a / 1920×1080）的社区版 Launcher。
一颗 `HomeActivity` 同时注册 `HOME` 与 `LAUNCHER`，整个应用就是一棵手写 View 树。

[![License](https://img.shields.io/badge/license-GPL--3.0-blue.svg)](LICENSE)
[![Platform](https://img.shields.io/badge/platform-Android%204.4.3%20(API%2019)-green.svg)](#)
[![Size](https://img.shields.io/badge/APK-474KB-orange.svg)](#)
[![Deps](https://img.shields.io/badge/dependencies-0-brightgreen.svg)](#)

</div>

---

## 三套主页，每套都放得下一整块屏幕的信息

**左滑右滑，三种完全不同的信息密度** —— 不是换壁纸换配色，是三套从零设计的布局。
下面每张图都是真实运行时的"满配"状态：导航、车道、红绿灯、电子眼、音乐、歌词、天气全部同时在场。

### 卡片式 —— 全家福一屏看完

| <img src="docs/screenshots/home-cards-full.jpg" width="88%" /> |
|---|
| 导航悬浮卡（红灯 36 秒倒计时 + 左转 180m + 剩余 8.6km + 电子眼 340m 限速 60）叠在 5 车道推荐（蓝底白箭头 = 推荐第 3 道）与彩色路况条上；底部三卡 = 天气（9° 晴 南风 4-5 级）· 音乐（《夜空中最亮的星》曲名/进度/播放控制）· 应用快捷；顶栏时钟/日期/城市/导航中/WiFi/热点/蓝牙全量常驻 |

### 信息页 —— 大时钟坐镇，导航要素环绕

| <img src="docs/screenshots/home-info-full.jpg" width="88%" /> |
|---|
| 左上大时钟 + 天气（温度/风向/更新时间）；沿用同一套导航悬浮卡与车道面板布局；底部音乐条：曲名/歌手《逃跑计划》+ 当前行歌词"能否听清" + 上一首/播放/下一首 + 回家/公司快捷，导航中顶栏挂绿色「导航中」徽标 |

### 极简模式 —— 车模与导航各得其所

| <img src="docs/screenshots/home-minim-full.jpg" width="88%" /> |
|---|
| 三张全高竖卡：左卡 = 导航（左转 180 米后 + 5 车道推荐 + 红灯 35 秒 + 限速 60/实速 45/电子眼 340m + 剩余 8.6km 与路况条）；车模住在**弹性空档**里——车道/红绿灯/限速面板弹出时空档自动收缩、车模让位，**布局结构上不可能重叠**；右卡 = 蓝牙/USB/FM 三音源音乐面板 |

**夜呢？** 极简页整页换暗色皮肤，车模换成**亮尾灯版**，跟车灯信号自动走：

| <img src="docs/screenshots/home-minim-night.jpg" width="88%" /> |
|---|
| 夜间极简导航中：暗色纸底 + 尾灯亮起的车模 + 同一套满配导航卡 |

## 壁纸页：昼夜两套预设 + 自己的图片

顶栏相框图标进入。**昼间/夜间各一份壁纸槽**，互不打架：

| 预设渐变（昼 3 款 / 夜 2 款） | 内置文件选择器 |
|---|---|
| <img src="docs/screenshots/wallpaper-presets.jpg" width="88%" /> | ![](docs/screenshots/wallpaper-picker.jpg) |
| 点缩略图设为昼间，长按设为夜间；右上角「恢复默认」一键回退 | 自动扫描 U 盘/车机，150 张图缩略图直出；相册/相机/下载/存储根目录四个入口；多选后「加入壁纸列表」批量导入 |
| **我的图片**：导入本地化（存车机内部存储，拔 U 盘不影响）+ 缩略图 LRU 缓存 + 右上角 × 删除 | |

## 它到底特别在哪

### 1. 纯手写，一颗 APK 打天下
- **0 依赖**：API 19 + Dalvik 装不上 AndroidX / Gradle，于是 aapt2 → javac → d8 → zipalign → apksigner 一条 Gradle-free 构建链全部手搓（见 `tools/build_apk.ps1`）
- **~474 KB** 的完整桌面：三主页 + 导航卡 + 音乐三音源 + 天气 + 壁纸管理 + 应用管理 + 设置
- `ScalingRoot` 把 1280×720 设计空间等比缩放到实屏（1920×1080 恰好 1.5×），一套代码多种分辨率

### 2. 图标运行时绘制，84 种车道状态零位图
车道箭头 / 环岛 / 罗盘 / 天气 / 转向图标全部运行时绘制——
`LanePainter`（84 种车道状态参数化拼装）、`RoundaboutPainter`（三点定圆拟合）、`Vec`（path→位图）三个绘制器取代位图槽位，
颜色随昼夜主题实时变，整个应用只保留 117 张必要的 PNG。

### 3. 音乐三音源仲裁
蓝牙 A2DP + USB 音乐 + FM 收音三路并存：歌名/歌手/进度/上一下一曲三槽同时持有，
按音源优先级仲裁显示，切源不串台——歌词逐行刷新（见上面信息页与卡片页截图）。

### 4. 导航数据全部来自真实协议
解析高德车机版**标准协议广播**（10001 引导 / 13012 车道 / 13011 路况与电子眼 / 60073 红绿灯），
与高德车机版的交互只依赖其公开协议；车机服务经平台公开 binder 服务名互操作。
**不包含、不分发任何厂商 SDK 或固件文件**（详见 [NOTICE](NOTICE)）。

`tools/demo_broadcast.py` 把这套协议做成了演示注入器——22 个场景（转向/环岛/车道/红灯/电子眼/路况/巡航/音乐）
adb 一条命令注入，**不连车机也能看到完整导航 UI**：

```bash
python tools/demo_broadcast.py 全要素    # 中文场景名直接可用
```

### 5. 设置也有面子

| 颜色自定义 |
|---|
| <img src="docs/screenshots/settings-colors.jpg" width="88%" /> |
| 10 槽位 × 27 色板，昼/夜两套独立配置；桌面开关（导航时压暗壁纸 / 卡片页·信息页显示导航信息）+ 飞行日志 + 天气城市，全在这一页 |

### 6. 功能细到你想不到
| | |
|---|---|
| **天气** | 高德官网接口：高德车位或系统定位 → 逆地理 → 实时天气 + 风力，30 分钟自动刷新；不使用运营商 IP 猜城市 |
| **昼夜切换** | 车灯信号(ILL)优先 → 设置轮询 → 时间兜底，顶栏太阳/月亮一键翻转 |
| **应用页** | PackageManager 动态查询 + 安装/卸载/更新广播实时同步 + 长按卸载 + 搜索过滤 |
| **保活** | 前台服务防低内存车机 LMK 杀桌面；后台数据层照收，回前台全量刷新 |
| **飞行日志** | 可开关，写 /sdcard/nisalog/，14 天自动清理，U 盘可读 |
| **防误触** | 应用卡内滑动选应用不翻页；滑到尽头继续同向滑才翻页——两个动作不打架 |

动态壁纸使用和验证见 [动态壁纸说明](docs/dynamic-wallpaper.md)。当前源码已同步上游 v1.0.6（版本历史见 [CHANGELOG](CHANGELOG.md)）。

## 构建

```cmd
build.cmd
```

- 需要 Android SDK（build-tools **30.0.3**、platforms/**android-19**）与 JDK 8+（JDK 17 可用），
  路径用 `-SDKPath` / `-JDKPath` 参数或 `ANDROID_SDK` / `JAVA_HOME` 环境变量传入
- 首次构建自动生成 debug 签名密钥（`launcher\keystore\`，**不入库**）；平台密钥用 `-KeyDir` 指定
- 产物：`launcher\build\out\NisaLauncher_v<版本>.apk`

## 目录

```
├── launcher/            工程本体(app/src/main/{java,res})
├── docs/screenshots/    README 截图
├── tools/               Gradle-free 构建链 + 演示数据注入器(demo_broadcast.py)
├── build.cmd / build.ps1 / release.ps1   一键构建与发布
├── CHANGELOG.md         更新记录
├── LICENSE              GPL-3.0
└── NOTICE               声明文件
```

## 兼容性

| 项目 | 说明 |
|---|---|
| 目标平台 | HSAE NTDA3 车机（Android 4.4.3，API 19，armeabi-v7a，1920×1080） |
| 竖屏手机 | 可装可跑，UI 强制横屏 |
| 其它车机 | 理论上 Android 4.1+ 可跑，车机相关功能（车灯信号/车辆数据/空调）依赖对应平台服务 |

## 免责声明

本项目仅供学习与个人研究使用，按"现状"提供，不含任何保修。请勿在驾驶中操作或调试；
因安装、使用本软件造成的任何车辆功能异常或损失由使用者自行承担。本项目为非官方社区
作品，与东风日产、HSAE、高德等公司无任何隶属或合作关系；NISSAN、QASHQAI、逍客及相关
商标归其权利人所有，项目中出现仅用于描述设备兼容性。

## 许可证

[GPL-3.0](LICENSE)
