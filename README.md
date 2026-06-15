# RunSim 跑步模拟器

一个基于 Android 的 GPS 位置模拟应用，支持航点导航和摇杆控制两种模式，可以模拟跑步轨迹、步频等运动数据。

## 功能特性

- 🏃 **航点模式** - 在地图上长按设置多个航点，应用按顺序在航点间移动，支持设定每段的配速和圈数
- 🕹️ **摇杆模式** - 悬浮窗摇杆手动控制移动方向和速度，支持方向锁定
- 📍 **GPS 模拟** - 通过 Android Mock Location 机制模拟 GPS 位置，自动处理 GCJ-02 到 WGS-84 坐标转换
- 👣 **步频模拟** - 支持配置步频，模拟真实跑步节奏
- 🔧 **预设系统** - 保存和加载多组航点/摇杆配置，方便切换不同路线
- 🗺️ **高德地图** - 基于高德地图 SDK，支持中文地图和精准定位

## 系统要求

- Android 6.0 (API 23) 及以上
- 需要开启「开发者选项 → 选择模拟位置信息应用」
- 需要授予精确定位权限和悬浮窗权限（摇杆模式）

## 构建步骤

### 1. 申请高德地图 API Key

1. 访问 [高德开放平台](https://console.amap.com/)，注册账号
2. 控制台 → 应用管理 → 创建新应用 → 添加 Key
3. 平台选择「Android」，填入包名 `com.runsim`
4. 获取发布版 SHA1：在命令行运行 `keytool -list -v -keystore ~/.android/debug.keystore -alias androiddebugkey`（密码默认 `android`）
5. 复制生成的 Key

### 2. 替换 API Key

打开 `app/src/main/AndroidManifest.xml`，将第 32 行的 `your_amap_api_key_here` 替换为你申请到的 Key：

```xml
<meta-data
    android:name="com.amap.api.v2.apikey"
    android:value="你的高德地图API Key" />
```

### 3. 编译 APK

使用 Android Studio 打开项目，或在命令行执行：

```bash
# Windows (PowerShell)
.\gradlew.bat assembleDebug

# macOS / Linux
./gradlew assembleDebug
```

编译成功后，APK 位于 `app/build/outputs/apk/debug/app-debug.apk`

## 使用说明

### 安装与权限设置

1. 安装 APK 到手机
2. 打开手机「设置 → 开发者选项 → 选择模拟位置信息应用」，选择「RunSim 跑步模拟器」
3. 打开 RunSim，授予精确定位权限
4. （摇杆模式）授予悬浮窗权限

### 航点模式

1. 在地图上长按添加航点（最多 20 个）
2. 点击 ⚙️ 设置配速（默认 5 分/公里）、步频、圈数
3. 点击底部「开始」按钮启动模拟
4. 地图上的蓝点会沿航点移动，通知栏显示实时位置

### 摇杆模式

1. 点击顶部右侧按钮切换到「摇杆」模式
2. 在地图上点击设定起始位置
3. 点击「开始」，屏幕出现悬浮摇杆
4. 拖动摇杆控制方向和速度，推到最大持续 5 秒自动锁定方向
5. 点击摇杆中心的红色按钮解锁方向

### 预设管理

1. 点击顶部「存」按钮打开预设管理
2. 可以保存当前航点/摇杆配置并命名
3. 随时加载已保存的预设，一键恢复完整配置

## 技术栈

- **语言**：Kotlin
- **构建工具**：Gradle 8.7 + AGP
- **最低 SDK**：23 (Android 6.0)
- **目标 SDK**：34 (Android 14)
- **地图 SDK**：高德地图 3D Map 9.7.0
- **架构**：单 Activity + Foreground Service

## 核心文件说明

| 文件 | 说明 |
|------|------|
| `MainActivity.kt` | 主界面，处理地图交互、模式切换、参数设置 |
| `GpsSimulator.kt` | 航点模式 GPS 模拟引擎，坐标转换、速度计算 |
| `JoystickSimulator.kt` | 摇杆模式 GPS 模拟引擎 |
| `JoystickOverlay.kt` | 悬浮窗摇杆 UI，触摸事件处理 |
| `RunSimService.kt` | 前台服务，保持模拟在后台持续运行 |
| `PresetActivity.kt` | 预设管理界面，保存/加载/删除配置 |
| `Waypoint.kt` | 航点数据类 |

## 注意事项

⚠️ 本项目仅供学习和测试使用。请勿用于欺骗运动类 App 获取虚假成绩，也不要在需要真实位置的场景（如考勤、打车）中使用模拟位置。

## 许可证

本项目为开源项目，仅供学习交流。使用高德地图 SDK 需遵守其服务条款。
