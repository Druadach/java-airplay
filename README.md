# Java AirPlay Server

English | [简体中文](README.zh-CN.md)

[![GitHub release](https://img.shields.io/github/v/release/Druadach/java-airplay)](https://github.com/Druadach/java-airplay/releases)
[![build](https://github.com/Druadach/java-airplay/actions/workflows/build.yaml/badge.svg)](https://github.com/Druadach/java-airplay/actions/workflows/build.yaml)
![ViewCount](https://views.whatilearened.today/views/github/Druadach/java-airplay.svg)
[![License](https://img.shields.io/badge/license-MIT-blue.svg)](http://opensource.org/licenses/MIT)
[![LINUX DO](https://img.shields.io/badge/LINUX-DO-FFB003.svg)](https://linux.do)

This software mirrors iPhone, iPad and Mac screens to a Windows PC, up to 4K @ 60 FPS. It is a Windows-focused fork of [serezhka/java-airplay](https://github.com/serezhka/java-airplay).

Starting with **v1.3.0** the core is rebased onto the upstream 1.1.x code line (modular `protocol / server / client / app-*`, Spring Boot 4, Java 21, GStreamer / FFmpeg / MSE players), while the fork keeps its Windows delivery layer: bilingual launcher GUI, automatic updates, EXE installer, portable ZIP, bundled JRE 21 and GStreamer, tray menu, runtime fullscreen switching and the Windows IPv4 mDNS fix.

---

## What's new in v1.3.2

- **Fix Netty EventLoop deadlock during RTSP `SETUP`** (fixes sudden mid-mirror disconnects showing *"Unable to connect"*):
  - Split media socket registration (`AudioServer`, `AudioControlServer`, `VideoServer`) onto a dedicated `NettyEventLoops.sharedMedia()` group disjoint from the control `sharedWorker()` group, and replaced the legacy `new Thread` + unbounded `wait()` wrapper with direct bounded `bootstrap.bind().await(15s)`. Previously, repeated `AUDIO SETUP` / `VIDEO SETUP` on a control EventLoop could queue media channel registration onto the very same blocked EventLoop thread and hang permanently.
- **Fix mDNS discovery after Windows sleep/resume or network changes**:
  - `MdnsAdvertiser` now watches network interfaces and detects sleep/resume clock jumps, closing stale `JmDNS` sockets and re-registering AirPlay / AirTunes services automatically without needing a manual server restart.

## Download (v1.3.2)

| File | Type | Description |
| --- | --- | --- |
| [AirPlayReceiver_Setup_1.3.2.exe](https://github.com/Druadach/java-airplay/releases/download/v1.3.2/AirPlayReceiver_Setup_1.3.2.exe) | Installer | Guided setup, Start-menu/desktop shortcuts, uninstall from "Settings → Apps"; grants write permission on the install folder |
| [AirPlayReceiver_Portable_1.3.2.zip](https://github.com/Druadach/java-airplay/releases/download/v1.3.2/AirPlayReceiver_Portable_1.3.2.zip) | Portable | Extract anywhere and run `AirPlayReceiver.exe`; settings live in `application.properties` next to the exe. Also the asset used by the in-app updater from 1.3.0 onward |

> **Upgrading from 1.3.0 / 1.3.1:** click **Check for Updates** in the launcher to update automatically.
>
> **Upgrading from 1.2.x:** install manually. The 1.2.x in-app updater only accepts the old runtime file list (`java-airplay-server-fixed.jar`) and rejects this package.

---

<details>
<summary>What's new in v1.3.1</summary>

- **Fullscreen & window stability**:
  - Keep a single undecorated window and `Canvas` peer across fullscreen/windowed switches (no `dispose()` / D3D11 swapchain recreation); all display state changes are serialized on the EDT with an immutable snapshot and bounded IPC timeouts.
  - Custom flat window title bar with crisp painted Minimize, Maximize (fullscreen, plus title-bar double-click), and Close (hides immediately and triggers graceful server shutdown) buttons; clear frozen handoff frames on mode switch and skip desktop capture in windowed mode.
  - Generation-scoped HLS video output registration and teardown so retired items never bind stale handles to a new sink; decoupling `FullscreenController` from `Playback` keeps fullscreen control available even when dump recording is enabled.
- **Configuration & Unicode**:
  - Launcher writes non-ASCII settings (e.g. Chinese / emoji server names) as `\uXXXX` escapes compatible with Spring Boot's ISO-8859-1 properties parser, strips UTF-8 BOMs, aligns boolean/enum validation, and preserves legacy-key fallback (`ExternalPlayerSettings`) even when launched directly via `run_airplay_server.bat`.
- **Reliability & lifecycle**:
  - Single-instance launcher lock per installation directory (second launch raises the existing window); dynamic control-port handshake (`AIRPLAY_CONTROL_PORT=`), 45 s startup timeout, stoppable `STARTING` state, bounded `ControlServer` bind, and unified `ApplicationShutdown` coordination.
  - Stricter update/package verification (`Start-Class`, `Implementation-Version`, entry bytecode, `BOOT-INF/classpath.idx`, `--validate-player`, SHA-256 manifest, Gradle `windowsBootJar` dependency filtering), plus transient directory-move retry in `AirPlayUpdater.exe` for reliable rollback on Windows.

</details>

---

<details>
<summary>What's new in v1.3.0</summary>

- **Rebased onto upstream 1.1.x** (includes the 1.1.0/1.1.1 work and PR #31 `fix/live-audio-lifecycle`):
  - Live audio RTP reorder buffer (~40 ms), sequence wrap-around handling, FLUSH / RECORD RTP-Info, larger UDP receive buffers.
  - Session lifecycle fixes: old music stream stops when a new session starts, unified `stopSessionAudio`, session takeover stops foreign audio/video, `PresentationEndPolicy`.
  - One shared fullscreen stage across mirror and streamed video (HLS / MSE), no window teardown on item or mirror switches.
  - HLS improvements (YouTube and other HLS sources): first-playlist 404 fallback to the highest AVC variant, wall-clock `/playback-info`, FCUP with session ID, loading picture until first frame, Music artwork reception and HTTP serving.
  - FFmpeg player rewritten with its own audio decoding (libav AAC/ALAC → ffplay PCM), process lifecycle hardening.
  - MSE (Chromium) backend is now part of the upstream code base (not exposed in the launcher yet).
- **Kept fork features**
  - Windows launcher GUI (中文 / English), config validation, tray menu, auto start, single-instance control.
  - Automatic updates (GitHub releases, updater transaction with rollback), Inno Setup installer, portable ZIP.
  - Runtime fullscreen toggle for GStreamer: `F11` / `Esc`, tray menu checkbox, launcher `Start fullscreen` setting.
  - `-Djava.net.preferIPv4Stack=true` so mDNS discovery works on Windows dual-stack hosts.
  - Bundled JRE 21 and GStreamer runtime, no system dependencies.
- **Configuration keys renamed** to upstream names: `airplay.serverName` → `airplay.server-name`, `player.gstreamer.fullscreen` → `airplay.fullscreen`. Existing files are migrated automatically on save; old `vlc` / `h264-dump` player values fall back to `gstreamer`.

</details>

---

## 1. Quick Start in 3 Steps

1. **Launch the app** — run `AirPlayReceiver.exe` (installed or portable), or `run_airplay_gui.bat`.
2. **Configure and start** — defaults: 1080p / 60 FPS, GStreamer player, windowed mode, system language. Pick the language at the top, set the AirPlay name / resolution / frame rate, then click **Start**. Status turns to **Running** when AirPlay is ready.
3. **Connect from Apple devices** — same LAN → Control Center → Screen Mirroring → select the AirPlay server name.

> **Note:** On the first run Windows Firewall asks for network access. Click **Allow access**, otherwise AirPlay discovery will not work.

The command-line launcher `run_airplay_server.bat` runs `java-airplay-gstreamer.jar` directly and reads the same `application.properties`.

---

## 2. Configuration (`application.properties`)

| Key | Default | Meaning |
| --- | --- | --- |
| `airplay.server-name` | `AirPlay - PC` | Name shown in the Apple device's AirPlay list |
| `airplay.width` / `airplay.height` | `1920` / `1080` | Advertised video resolution (up to 3840×2160) |
| `airplay.fps` | `60` | Advertised frame rate |
| `airplay.hls-enabled` | `true` | HLS (YouTube etc.) support |
| `airplay.tray-enabled` | `true` | Server-side system tray menu (cast picker, fullscreen toggle, quit) |
| `airplay.fullscreen` | `true` | Start in fullscreen; `false` opens a resizable 1280×720 window |
| `player.implementation` | `gstreamer` | `gstreamer` (built-in) or `ffmpeg` (needs `ffplay.exe`) |
| `launcher.language` | `system` | `system`, `zh-CN` or `en-US` |
| `launcher.autoStart.enabled` | `false` | Start the launcher with Windows |
| `launcher.autoStart.runService` | `false` | Also start the AirPlay service on login |
| `launcher.startMinimized` | `false` | Start minimized to tray |
| `launcher.closeToTray` | `true` | Closing the launcher window hides it to tray |

Launcher-managed keys (`launcher.*`, `player.implementation`) are written by the GUI. `airplay.server-name` and `airplay.fullscreen` changes require a service restart; the launcher does this automatically when you click **Apply & Restart**.

### Fullscreen

- GStreamer: switch between fullscreen and a resizable window at runtime — `F11` or `Esc` in the video window, the tray menu checkbox, or the launcher control. The video pipeline is re-bound to the new window without restarting the server.
- FFmpeg: `airplay.fullscreen` is applied when `ffplay` starts (windowed mode = 1280×720, resizable).

### Player options

- `gstreamer` (default, bundled): hardware-friendly D3D11 sink on Windows, fallback to X11/auto sink; supports runtime fullscreen switching.
- `ffmpeg`: uses `ffplay.exe`; audio is decoded inside the FFmpeg player; requires `ffplay.exe` on the PATH or next to the launcher.

---

## 3. For Developers

Requirements: JDK 21 (Temurin recommended). The Gradle wrapper downloads Gradle 9.9.1.

```bash
./gradlew test                                       # unit tests
./gradlew :app:gstreamer:bootJar :app:ffmpeg:bootJar # server jars
```

Windows build (launcher + native updater + tests + validation):

```powershell
./build_patch.ps1            # builds jars, launcher jar, runs launcher/native tests, validates installation
./packaging/package.ps1      # stages jre + gstreamer + jars, builds AirPlayReceiver.exe, installer and portable zip
```

`build_patch.ps1` expects a JDK in `.\jre\bin` or `JAVA_HOME`; `packaging/package.ps1` takes `-JreDir` / `-GstreamerDir` (defaults: `.\jre`, `.\gstreamer`).

Module layout:

- `protocol/` — AirPlay/RTSP protocol model
- `server/` — Netty control/audio servers, session management, mDNS advertiser, HLS FCUP/playlist HTTP
- `client/` — test client
- `app/common/` — config, tray menu, playback interfaces, launcher control server, HLS helpers
- `app/gstreamer/`, `app/ffmpeg/`, `app/mse/` — player backends
- `launcher/` — Swing launcher (fork)
- `packaging/` — C# receiver/updater, Inno Setup script, icon, packaging script (fork)

---

## Upstream Projects and Licensing

- [serezhka/java-airplay](https://github.com/serezhka/java-airplay) — original project (MIT)
- [GStreamer](https://gstreamer.freedesktop.org/), [FFmpeg](https://ffmpeg.org/), [JmDNS](https://github.com/jmdns/jmdns)

This project is licensed under the MIT License.
