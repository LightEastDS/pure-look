# Pure Look

**Pure Look** 是针对无线可视掏耳勺配套 App（原版 `AIR-Look 3.0` / `com.air.airlook`）打造的**极简权限、零敏感权限、无广告纯净版**。

原版 App 实际业务仅有 293 个类与 1 个画面库（`libmlcamera-2.5.so`），却捆绑了 15+ 家广告与统计追踪 SDK，并索要包括**后台定位、精确定位、全套蓝牙、存储读写、读取手机状态**在内的 26 项权限。本项目通过自动化逆向修补脚本去除全部多余权限与广告组件，仅保留连接耳勺局域网 Wi-Fi 所需的 4 项普通网络权限。

> **直接下载安装包**：前往 [Releases 最新版本](https://github.com/LightEastDS/pure-look/releases/latest) 下载 `Pure-Look_3.0.apk`（单 APK 通用包，Android 10+ 适用，包名 `com.air.airlook.pure`，可与原版共存）。

---

## 原版 vs Pure Look 对比

| 项目 | 原版 (`com.air.airlook`) | Pure Look (`com.air.airlook.pure`) |
| --- | --- | --- |
| **敏感 / 运行时权限** | 后台定位、精确/粗略定位、蓝牙扫描/连接/广播、外部存储读写、读取手机状态等 | **0 项**（全程零权限弹窗） |
| **权限声明总数** | 26 项 + `<queries>`（探测 Root 工具及已安装应用列表） | **仅 4 项普通网络权限**（`INTERNET`、`ACCESS_NETWORK_STATE`、`CHANGE_NETWORK_STATE`、`ACCESS_WIFI_STATE`） |
| **原生动态库 (`.so`)** | 12 个（含 11 个广告/崩溃/风控追踪库） | **仅 1 个**（`libmlcamera-2.5.so`） |
| **广告与追踪组件** | 穿山甲、AppLovin、Mintegral、Bigo、Yandex、Facebook 隐藏 dex、AppMetrica、Unity Ads、Vungle、InMobi、TopOn、阿里云 SLS 等 | **彻底移除**（移除全部广告 Provider / Service / Receiver / Activity 与开屏广告，秒进主页） |
| **连接耳勺流程** | 强行索要定位 + GPS + 蓝牙权限（手动连上 Wi-Fi 后仍拦截） | 未连接时点击按钮**直接跳转系统 Wi-Fi 设置**；连上耳勺热点返回即自动绑定 Wi-Fi 并识别设备，点“开始”直接看画面 |
| **网络安全配置** | 全局允许明文 HTTP + 30 个穿山甲/拼多多域名 + 信任用户证书 | 全局禁止明文 HTTP，仅放行耳勺局域网 `192.168.10.123` / `192.168.1.1` |
| **拍照与录像** | 申请传统外置存储权限 | Android 10+ 使用应用专属目录 + `MediaStore` 自动存入系统相册（`DCIM/AIRLookPhoto`、`Movies/AIRLookVideo`），无需任何存储权限 |

---

## 安装与使用说明

1. 从 [Releases](https://github.com/LightEastDS/pure-look/releases/latest) 下载 `Pure-Look_3.0.apk` 并直接安装（包名为 `com.air.airlook.pure`，桌面名称为 **Pure Look**，可与原版共存对比）。
2. 开启耳勺电源，打开 **Pure Look**，点击首页**未连接 / 点击连接设备**按钮，将自动打开手机系统 Wi-Fi 列表。
3. 连接耳勺发出的 Wi-Fi 热点（若系统弹出“当前 WLAN 不可上网，是否切换可用网络”，请选择**保持连接 / 不切换**）。
4. 切回 **Pure Look**，App 会自动通过局域网检测耳勺电量与型号，点击**开始**即可进入实时画面。

---

## 本地自行复现构建

本仓库不分发原版 XAPK/APK 源码或二进制，你可自行准备原版 `AIR-Look_3.0_APKPure.xapk` 后用脚本一键复现构建与完整校验：

### 环境要求
- Python 3.10+（仅使用标准库，无需额外安装 pip 包）
- JDK（需包含 `java` 与 `keytool`）

### 构建命令
```bash
python build_pure_look.py \
  --input AIR-Look_3.0_APKPure.xapk \
  --output Pure-Look_3.0.apk
```

脚本会自动下载所需工具（`APKEditor`、`apktool`、`baksmali`、`smali`、`uber-apk-signer`）至本地 `tools/` 目录，完成拆包合并、清单清理、字节码修补、冗余动态库/广告资源剔除、重新打包、zipalign 对齐、v2/v3 签名，并自动运行全套签名、权限、对齐与字节码断言校验。

---

## 免责声明

本项目仅用于个人合法拥有硬件的隐私保护与权限最小化学习研究，不提供任何原版商业软件分发。
