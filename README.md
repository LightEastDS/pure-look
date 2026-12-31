# Pure Look

> **100% 开源原创、零广告、零跟踪、零危险权限的 Wi-Fi 可视掏耳勺 Android 客户端。**

Pure Look 是一款采用纯 Kotlin 从零重写的 Android 原生应用，专为支持本地 Wi-Fi 热点的可视掏耳勺（如 `AIR-ES-*`、`JesHome-*`、`MZ Endoscope-*`、`Otoscopia-*`、`Z10/Z40-*` 等常见方案）打造。不包含任何第三方广告/统计 SDK，也不包含任何专有 `.so` 二进制库。

## 核心特性

- **极致隐私与最小权限**：仅声明 **4 项普通安装期网络权限**，**零弹窗权限**（不申请定位、蓝牙、相机、麦克风、存储、通话或广告 ID 等任何敏感权限）：
  - `android.permission.INTERNET`
  - `android.permission.ACCESS_NETWORK_STATE`
  - `android.permission.CHANGE_NETWORK_STATE`
  - `android.permission.ACCESS_WIFI_STATE`
- **零 `.so` 原生库**：MJPEG 帧解码与 H.264 MP4 录像全部采用 Android 系统原生 `BitmapFactory` + `MediaCodec`/`MediaMuxer`，APK 体积仅约 2~3 MB，全架构通用。
- **全协议自动兼容**：
  - **UDP 50000**：自动探测设备 IP（`192.168.0.10`、Wi-Fi 网关、`192.168.10.123`、`192.168.1.1` 及自定义 IP），获取实时电量、充电状态、预估续航及主板型号。
  - **UDP 8032**：同时兼容 U1（`0x66` 头）、U2（1472 字节包）和 U3（51 字节头双缓冲乱序重组 + 自动去扰）三种常见视频流格式。
  - **TCP 7060**：同时兼容 `BoundaryS`/`BoundaryE` 分隔帧流及原始 MJPEG 流，连接后自动锁定活跃通道。
- **实用观察体验**：
  - Wi-Fi 路由自动锁定（`ConnectivityManager.requestNetwork` + `bindProcessToNetwork`），开着移动数据也能直连无外网掏耳勺热点。
  - 陀螺仪三轴防抖自动旋转 + 一键锁定方向 + 手动 90° 校准偏移。
  - 左耳/右耳水平镜像翻转、圆形/全画幅视野切换、双指缩放与拖动。
  - 拍照（保存至系统相册 `Pictures/PureLook`）与 MP4 录像（保存至 `Movies/PureLook`），Android 10+ 零存储权限。
  - 内置纯本地离线诊断面板（支持查看连接协议、帧率、原始陀螺仪数值并一键复制日志，绝不联网上传）。

## 使用说明

1. 从 [Releases](https://github.com/LightEastDS/pure-look/releases) 下载最新版 `Pure-Look-v1.0.0.apk` 并安装。
2. 打开掏耳勺电源，点击首页「连接掏耳勺 Wi-Fi」，在系统设置中连接设备热点（例如 `AIR-ES-xxxx`）。
3. 如果 Android 弹出「此 WLAN 无法上网，是否保持连接？」，请选择 **保持连接**。
4. 返回 Pure Look，首页自动识别电量和型号后点击「开始观察」（也可直接点击「直接进入画面」强制直连视频流）。

## 本地编译与测试

需要 **JDK 21** 与 **Android SDK (API 35)**：

```bash
# 运行协议层单元测试（含 UDP U1/U2/U3 重组、TCP 分帧、陀螺仪解算）
./gradlew testDebugUnitTest

# 编译 Debug / Release APK
./gradlew assembleDebug assembleRelease
```

如需使用自定义签名密钥编译 Release 包，可在项目根目录创建 gitignored 的 `keystore.properties`：

```properties
storeFile=/path/to/release.jks
storePassword=your_store_password
keyAlias=your_alias
keyPassword=your_key_password
```

## 开源协议

本项目基于 [MIT License](LICENSE) 开源，所有源代码与图标资源均为洁净室原创实现，仅供设备所有者合法自用与学习交流。
