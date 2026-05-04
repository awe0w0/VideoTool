# VideoTool

VideoTool 是一个本地视频处理工具，包含桌面版、命令行版和 Android 移动版。桌面/命令行版本使用 FFmpeg，Android 版使用系统 `MediaCodec`、`MediaExtractor`、`MediaMuxer` 和 GLES，适合在本机快速完成常见剪辑和相似片段处理。

## 功能

- 删除指定时间段视频。
- 批量删除多个视频中的同一时间段。
- 提取指定时间段并保存。
- 横屏视频按原始比例转为竖屏视频。
- 使用片段视频在长视频中查找相似片段，并输出时间段。
- 批量查找并删除多个视频中的同一相似片段。
- 一键识别当前标记片段或样本片段并删除匹配片段。
- Android 版支持视频预览、播放/暂停、时间轴 seek、上一帧/下一帧、一步撤回、暂存后导出、可选导出目录。

## 仓库内容

```text
android/             Android 原生源码和资源
scripts/             构建、安装、测试和依赖下载脚本
tests/               桌面端烟测
videotool/           桌面版和命令行核心逻辑
app.py               桌面界面入口
videotool_cli.py     命令行入口
ANDROID.md           Android 版说明
```

仓库不提交 APK、构建目录、下载的 FFmpeg、输出视频、设备截图和示例视频。需要示例视频时运行下载脚本生成。

## 环境

桌面版：

- Windows PowerShell
- Python 3.10 或更新版本
- FFmpeg / FFprobe

Android 版：

- JDK 17
- Android SDK Platform 35
- Android Build Tools 35.0.0
- Android Debug Bridge（安装和真机自测需要）
- 一个 debug keystore

本项目的 Android 构建脚本不依赖 Gradle。脚本会优先复用本机 `F:\temp\MiPad5ColorSet\dev` 环境；在其他机器上可用环境变量或参数指定 SDK/JDK：

```powershell
$env:ANDROID_HOME="D:\Android\sdk"
$env:JAVA_HOME="D:\Java\jdk-17"
$env:VIDEOTOOL_ANDROID_KEYSTORE="D:\Android\debug.keystore"
$env:ANDROID_ADB="D:\Android\platform-tools\adb.exe"
```

也可以直接给脚本传参：

```powershell
.\scripts\build_android.ps1 -Sdk "D:\Android\sdk" -Jdk "D:\Java\jdk-17" -KeyStore "D:\Android\debug.keystore"
.\scripts\install_android.ps1 -Adb "D:\Android\platform-tools\adb.exe"
```

## 准备示例视频

桌面烟测和 Android 打包都需要 `samples\sample.mp4`。首次 clone 后运行：

```powershell
.\scripts\download_sample.ps1
```

该脚本会下载公开示例视频到 `samples\sample.mp4`。下载的视频不属于本仓库源码，使用时请遵守原视频来源的许可条款。

## 桌面版使用

安装或下载 FFmpeg：

```powershell
.\scripts\install_ffmpeg.ps1
```

启动 GUI：

```powershell
.\run_gui.ps1
```

如果系统已经安装 FFmpeg，也可以将 `ffmpeg.exe` 和 `ffprobe.exe` 加入 `PATH`，或设置：

```powershell
$env:VIDEOTOOL_FFMPEG="D:\ffmpeg\bin\ffmpeg.exe"
$env:VIDEOTOOL_FFPROBE="D:\ffmpeg\bin\ffprobe.exe"
.\run_gui.ps1
```

## 命令行示例

```powershell
.\run_cli.ps1 probe .\samples\sample.mp4
.\run_cli.ps1 extract .\samples\sample.mp4 .\out\clip.mp4 --start 1 --end 3
.\run_cli.ps1 delete .\samples\sample.mp4 .\out\deleted.mp4 --segments "1-2,4-5.5"
.\run_cli.ps1 vertical .\samples\sample.mp4 .\out\vertical.mp4 --width 720 --height 1280
.\run_cli.ps1 find .\samples\sample.mp4 .\out\clip.mp4 --threshold 0.78
.\run_cli.ps1 auto-delete .\samples\sample.mp4 .\out\auto_deleted.mp4 --clip .\out\clip.mp4
```

## Android 构建和安装

先准备示例视频：

```powershell
.\scripts\download_sample.ps1
```

构建 APK：

```powershell
.\scripts\build_android.ps1
```

输出：

```text
android\build\VideoTool-android-debug.apk
```

安装到已连接 Android 设备：

```powershell
.\scripts\install_android.ps1
```

运行真机自测：

```powershell
.\scripts\android_self_test.ps1
```

更多 Android 存储、导出、硬件加速和自测说明见 `ANDROID.md`。

## 测试

桌面烟测：

```powershell
.\scripts\download_sample.ps1
.\scripts\install_ffmpeg.ps1
.\scripts\smoke_test.ps1
```

Android 真机自测：

```powershell
.\scripts\download_sample.ps1
.\scripts\android_self_test.ps1
```

## 开源声明

本项目源码以 MIT License 发布，见 `LICENSE`。

FFmpeg、Android SDK、JDK、示例视频和系统/设备编解码能力不随本仓库分发，各自遵循其原项目或平台许可。脚本只在本机下载或调用这些外部依赖。
