# Java AirPlay Server

[English](README.md) | 简体中文

[![GitHub release](https://img.shields.io/github/v/release/Druadach/java-airplay)](https://github.com/Druadach/java-airplay/releases)
[![build](https://github.com/Druadach/java-airplay/actions/workflows/build.yaml/badge.svg)](https://github.com/Druadach/java-airplay/actions/workflows/build.yaml)
![ViewCount](https://views.whatilearened.today/views/github/Druadach/java-airplay.svg)
[![License](https://img.shields.io/badge/license-MIT-blue.svg)](http://opensource.org/licenses/MIT)
[![LINUX DO](https://img.shields.io/badge/LINUX-DO-FFB003.svg)](https://linux.do)

本软件用于将 iPhone、iPad、Mac 投屏到 Windows 电脑上，最高支持 4K 60 帧。本项目是 [serezhka/java-airplay](https://github.com/serezhka/java-airplay) 的 Windows 向分支（fork）。

从 **v1.3.0** 起，核心已改为跟随上游 1.1.x 代码线（`protocol / server / client / app-*` 模块化结构、Spring Boot 4、Java 21、GStreamer / FFmpeg / MSE 三种播放后端），同时保留本分支的 Windows 交付层：双语启动器 GUI、自动更新、EXE 安装包、便携 ZIP、内置 JRE 21 与 GStreamer、托盘菜单、运行时全屏切换，以及 Windows 下的 IPv4 mDNS 修复。

---

## v1.3.2 更新内容

- **修复 RTSP `SETUP` 触发 Netty EventLoop 死锁**（修复投屏过程中突然断连并提示 *Unable to connect*）：
  - 将媒体端口（`AudioServer`、`AudioControlServer`、`VideoServer`）绑定切到独立的 `NettyEventLoops.sharedMedia()` 线程池，与控制通道 `sharedWorker()` 完全隔离；移除旧的 `new Thread` + 无超时 `wait()` 包装，改为直接有期限 `bootstrap.bind().await(15s)`。此前连续收到 `AUDIO SETUP` / `VIDEO SETUP` 时，Netty 轮询可能将媒体 channel 注册派发回当前阻塞中的控制 EventLoop 线程，导致永久死锁。
- **修复 Windows 睡眠唤醒或网络变更后 mDNS 失联**：
  - `MdnsAdvertiser` 新增后台监听，自动检测网卡变化与系统睡眠唤醒时钟跳变，关闭失效的 `JmDNS` 套接字并重新注册 AirPlay / AirTunes 服务，无需手动重启接收器。

## 下载（v1.3.2）

| 文件 | 类型 | 说明 |
| --- | --- | --- |
| [AirPlayReceiver_Setup_1.3.2.exe](https://github.com/Druadach/java-airplay/releases/download/v1.3.2/AirPlayReceiver_Setup_1.3.2.exe) | 安装版 | 向导式安装，创建开始菜单/桌面快捷方式，可在“设置 → 应用”卸载；安装目录授予普通用户写权限 |
| [AirPlayReceiver_Portable_1.3.2.zip](https://github.com/Druadach/java-airplay/releases/download/v1.3.2/AirPlayReceiver_Portable_1.3.2.zip) | 便携版 | 解压到任意目录，双击 `AirPlayReceiver.exe`；配置保存在同目录 `application.properties`。1.3.0 起应用内自动更新也使用该包 |

> **从 1.3.0 / 1.3.1 升级：** 在启动器内点击「检查更新」即可自动更新。
>
> **从 1.2.x 升级：** 请手动下载安装。1.2.x 自带更新器只识别旧的运行文件清单（`java-airplay-server-fixed.jar`），会拒绝本版本安装包。

---

<details>
<summary>v1.3.1 更新内容</summary>

- **全屏与窗口稳定性**：
  - 全屏/窗口切换全程复用同一个无边框窗口与渲染 `Canvas` peer，不再销毁重建导致 Windows D3D11 画面失效；显示状态变更全部串行在 EDT 执行，对外发布不可变状态快照并给控制通道加超时保护，消除死锁。
  - 窗口模式自绘扁平标题栏，提供最小化、最大化（即全屏，亦支持双击标题栏）和关闭（立即隐藏窗口并优雅停止服务）三个按钮；切换模式自动清理交接冻结帧，窗口模式不再抓取桌面遮挡内容。
  - HLS 输出改为按代次（generation）注册与退役，避免旧条目把句柄绑到新 sink；解耦 `FullscreenController` 与 `Playback`，开启 dump 录屏时全屏控制仍可用。
- **中文配置与兼容性**：
  - 启动器保存非 ASCII 值（中文、emoji 等）自动转义为 `\uXXXX` 以兼容 Spring Boot ISO-8859-1 解析，读写剥离 UTF-8 BOM，对齐布尔/枚举校验；新增 `ExternalPlayerSettings`，直接通过 `run_airplay_server.bat` 启动也支持 UTF-8 配置与旧键兼容。
- **进程生命周期与更新完整性**：
  - 按安装目录单实例互斥（二次启动自动唤起已有窗口）；控制端口改为动态握手（`AIRPLAY_CONTROL_PORT=`），支持 45 秒启动超时与启动中取消，`ControlServer` 绑定改为有期限等待，统一退出协调（`ApplicationShutdown`）。
  - 加固构建与自动更新校验（`Start-Class`、`Implementation-Version`、入口类魔数、`BOOT-INF/classpath.idx`、`--validate-player`、SHA-256 清单、Gradle `windowsBootJar` 依赖裁剪）；Windows 更新助手 `AirPlayUpdater.exe` 增加瞬时目录锁重试，确保失败时可完整回滚。

</details>

---

<details>
<summary>v1.3.0 更新内容</summary>

- **核心切换到上游 1.1.x**（含 1.1.0 / 1.1.1 的改动与 PR #31 `fix/live-audio-lifecycle`）：
  - 实时音频 RTP 重排窗口（约 40 ms）、序号回绕处理、FLUSH / RECORD RTP-Info、加大 UDP 接收缓冲。
  - 会话生命周期修复：新会话开始前停掉旧的 Music 音频、统一的 `stopSessionAudio`、会话接管时停掉其他会话的音视频、`PresentationEndPolicy`。
  - 镜像与流媒体（HLS / MSE）共用同一全屏舞台，切条目或 mirror 接管时不再拆掉窗口。
  - HLS（YouTube 等）改进：首条 playlist 404 时回退到最大 AVC 档、`/playback-info` 跟随墙钟、FCUP 带 sessionID、首帧前保持 loading、Music artwork 接收与 HTTP 提供。
  - FFmpeg 播放器重写：自带音频解码（libav AAC/ALAC → ffplay PCM），视频进程生命周期加固。
  - MSE（Chromium）后端随上游进入代码库（启动器暂未提供该选项）。
- **保留本分支功能**
  - Windows 启动器 GUI（中文 / English）、配置校验、托盘菜单、开机自启、单实例控制。
  - 自动更新（GitHub Release，事务式替换并支持回滚）、Inno Setup 安装包、便携 ZIP。
  - GStreamer 运行时全屏切换：`F11` / `Esc`、托盘勾选、启动器“投屏时默认全屏”设置。
  - `-Djava.net.preferIPv4Stack=true`，避免 Windows 双栈环境下 mDNS 发现失效。
  - 内置 JRE 21 与 GStreamer，无需系统依赖。
- **配置键改用上游名称**：`airplay.serverName` → `airplay.server-name`，`player.gstreamer.fullscreen` → `airplay.fullscreen`。旧配置文件在保存时自动迁移；旧的 `vlc` / `h264-dump` 播放方式会回退为 `gstreamer`。

</details>

---

## 一、3 步开始使用

1. **启动程序**：运行 `AirPlayReceiver.exe`（安装版或便携版），或 `run_airplay_gui.bat`。
2. **配置并启动**：默认 1080p / 60 帧、GStreamer 播放器、窗口模式、跟随系统语言。顶部选择语言，设置投屏名称/分辨率/帧率后点击“启动”，状态变为“运行中”即可投屏。
3. **在苹果设备上连接**：同一局域网 → 控制中心 → 屏幕镜像 → 选择 AirPlay 服务器名字。

> 第一次启动时 Windows 防火墙会弹提示，请点“允许访问”，否则 AirPlay 搜不到这台电脑。

`run_airplay_server.bat` 是命令行方式，直接运行 `java-airplay-gstreamer.jar`，读取同一个 `application.properties`。

---

## 二、配置项（`application.properties`）

| 键 | 默认值 | 说明 |
| --- | --- | --- |
| `airplay.server-name` | `AirPlay - PC` | 在苹果设备 AirPlay 列表中显示的名称 |
| `airplay.width` / `airplay.height` | `1920` / `1080` | 对外声明的视频分辨率（最高 3840×2160） |
| `airplay.fps` | `60` | 对外声明的帧率 |
| `airplay.hls-enabled` | `true` | 是否启用 HLS（YouTube 等） |
| `airplay.tray-enabled` | `true` | 服务端托盘菜单（投屏选择、全屏切换、退出） |
| `airplay.fullscreen` | `true` | 是否全屏启动；`false` 时以 1280×720 可调窗口启动 |
| `player.implementation` | `gstreamer` | `gstreamer`（内置）或 `ffmpeg`（需 `ffplay.exe`） |
| `launcher.language` | `system` | `system`、`zh-CN` 或 `en-US` |
| `launcher.autoStart.enabled` | `false` | 开机启动启动器 |
| `launcher.autoStart.runService` | `false` | 登录后同时启动 AirPlay 服务 |
| `launcher.startMinimized` | `false` | 启动时最小化到托盘 |
| `launcher.closeToTray` | `true` | 关闭启动器窗口时隐藏到托盘 |

`launcher.*` 与 `player.implementation` 由 GUI 写入。修改 `airplay.server-name`、`airplay.fullscreen` 需要重启服务，启动器会在点击“应用并重启”时自动完成。

### 全屏

- GStreamer：运行时可切换全屏/可调窗口——视频窗口按 `F11` 或 `Esc`、托盘菜单勾选、启动器控制；切换时把视频管线重新绑定到新窗口，不重启服务。
- FFmpeg：`airplay.fullscreen` 在 `ffplay` 启动时生效（窗口模式为 1280×720 可调窗口）。

### 播放器选项

- `gstreamer`（默认，内置）：Windows 下优先 D3D11 sink，回退 X11/自动 sink；支持运行时全屏切换。
- `ffmpeg`：使用 `ffplay.exe`，音频由 FFmpeg 播放器内部解码；需要 PATH 或启动器目录下有 `ffplay.exe`。

---

## 三、给开发者

需要 JDK 21（推荐 Temurin）。Gradle wrapper 会自动下载 Gradle 9.9.1。

```bash
./gradlew test                                       # 单元测试
./gradlew :app:gstreamer:bootJar :app:ffmpeg:bootJar # 生成服务端 jar
```

Windows 构建（启动器 + 原生更新器 + 测试 + 校验）：

```powershell
./build_patch.ps1            # 构建 jar、启动器 jar，运行启动器/原生测试，校验安装目录
./packaging/package.ps1      # 组装 jre + gstreamer + jar，生成 AirPlayReceiver.exe、安装包和便携 zip
```

`build_patch.ps1` 需要 `.\jre\bin` 下的 JDK 或 `JAVA_HOME`；`packaging/package.ps1` 支持 `-JreDir` / `-GstreamerDir`（默认 `.\jre`、`.\gstreamer`）。

模块结构：

- `protocol/` — AirPlay/RTSP 协议模型
- `server/` — Netty 控制/音频服务、会话管理、mDNS 广播、HLS FCUP/playlist HTTP
- `client/` — 测试客户端
- `app/common/` — 配置、托盘菜单、播放接口、启动器控制服务、HLS 辅助
- `app/gstreamer/`、`app/ffmpeg/`、`app/mse/` — 播放后端
- `launcher/` — Swing 启动器（本分支）
- `packaging/` — C# 接收器/更新器、Inno Setup 脚本、图标、打包脚本（本分支）

---

## 上游项目与许可

- [serezhka/java-airplay](https://github.com/serezhka/java-airplay) — 原项目（MIT）
- [GStreamer](https://gstreamer.freedesktop.org/)、[FFmpeg](https://ffmpeg.org/)、[JmDNS](https://github.com/jmdns/jmdns)

许可证：MIT，见 [LICENSE](LICENSE)。
