# Android 打包说明

移动版位于 `android/`，使用纯 Android SDK/JDK 构建，不依赖 Gradle。

## 构建

```powershell
.\scripts\build_android.ps1
```

输出 APK：

```text
android\build\VideoTool-android-debug.apk
```

## 安装到已连接手机

```powershell
.\scripts\install_android.ps1
```

## 真机自测

```powershell
.\scripts\android_self_test.ps1
```

自测会在手机上运行内置 `sample.mp4`，覆盖：

- 提取 1s-3s，并保存提取片段。
- 删除 1s-2s。
- 批量删除同一时间段的暂存处理结果。
- 720x1280 竖屏转码。
- 用提取片段查找相似片段。
- 根据识别结果自动删除。
- 导出暂存结果到 `/storage/emulated/0/VideoTool/`。

## 移动端实现策略

Android 版没有照搬桌面 Tkinter 程序。它使用：

- `VideoView/MediaPlayer` 做硬件解码预览、播放暂停和时间轴 seek。
- `MediaExtractor + MediaMuxer` 做区间提取和删除拼接。
- `MediaCodec + GLES` 做竖屏重编码，优先走设备暴露的硬件编解码能力。
- `MediaMetadataRetriever + 64-bit 感知哈希` 做相似片段识别。

当前环境只提供 Android SDK Platform 35，所以 APK 的 `targetSdkVersion` 为 35；已经按 Android 16 设备兼容路径实现，并在 Android 16 / API 36 / arm64-v8a 手机上测试通过。

## 暂存、预览与撤回

普通剪辑操作不会立即写到公开目录，而是先保存到 app 私有缓存作为待导出结果。

- 每次提取、删除、批量删除、竖屏转换、识别并删除完成后，预览会自动切换到新生成的视频。
- `撤回` 只保留一步：会回到上一个预览视频，再次剪辑后会替换这一步撤回记录。
- `提取区间` 生成待保存片段，点 `保存片段` 后按片段名前缀导出。
- `删除区间`、`识别并删除`、`横屏按原比例转竖屏`、批量处理生成待导出结果，点 `导出结果` 后按导出前缀批量导出。
- 批量处理先点 `选择批量` 多选视频，再用 `批删时间` 或 `批删相似`。

## 导出目录

默认导出目录是：

```text
/storage/emulated/0/VideoTool/
```

点击 `编辑目录` 会弹出 Android 系统目录选择界面，选择后通过 SAF 授权写入该目录。Android 16 对直接写入公开顶层目录限制更严格；如果没有授予“所有文件访问”权限，建议使用 `编辑目录` 选择目录，稳定性更好。

真机自测脚本为了验证默认目录，会通过 ADB 给调试包授予 `MANAGE_EXTERNAL_STORAGE` app-op。

## 加速取舍

视频预览和转码使用 Android 标准 `MediaCodec` 能力，让系统选择高通设备上的厂商硬件 codec。没有接入高通私有 SDK：目前公开可用的高通 SDK 更偏 AI 推理、CV、游戏或相机能力，直接用于这个视频剪辑链路收益不明确，兼容和维护风险更高。
