# Moonlight V+ for SpaceOS 适配说明

本仓库基于 [qiin2333/moonlight-vplus](https://github.com/qiin2333/moonlight-vplus) 12.19.1-rc.4（上游 `f7e27fb9`），为 PICO SpaceOS 提供 `spatial` 构建变体。仓库保留 `master` 跟踪上游，并在以下适配分支提供 SpaceOS 版本：

- `spaceos`：SpaceOS 原版适配，可直接配合上游 Foundation Sunshine 与上游 ZakoVDD 使用。
- `feature/spaceos-window-streaming`：在 `spaceos` 基础上增加 Windows 单窗口串流，需配合本 fork 的 Foundation Sunshine 和带独立虚拟显示器控制接口的 ZakoVDD 使用。目前想使用单窗口串流，只能安装带该接口的 ZakoVDD 驱动，并配合 Moonlight SpaceOS 单窗口串流版客户端使用；ZakoVDD 的该能力是通用改动，不绑定 SpaceOS，后续会提 PR 到上游。

## 功能范围

- **空间串流**：使用 `VideoComponent` 承载串流画面，保留原 Android 界面与 Activity 导航，支持基础空间多窗口、同窗设置、共享背景、背景遮罩层级、窗口模糊与原生 Z 轴浮层。
- **性能面板与抖动监控**：性能面板与抖动图表支持画面内 Z 轴浮层或独立空间窗口，支持四侧吸附、原生拖放、位置恢复与独立显示项配置，保留原样式、设置、手势与采样逻辑。
- **PICO 音频触觉**：左右声道分别映射到左右 PICO 手柄，支持线性包络与自适应输出；支持仅 PICO 手柄、仅外接手柄、同时输出与自动路由（自动优先支持音频振动的外接手柄），同时保留外接手柄音频振动。
- **头显交互**：串流左侧提供增强控制栏（性能面板开关、V+ Game Menu 入口、退出串流）；分辨率使用 18 档折叠选择列表，默认 `2560x1440@90Hz`；默认触控操作并关闭悬浮球。
- **单窗口串流（仅 `feature/spaceos-window-streaming`）**：支持从主串流画面边缘向外拖出 Windows 窗口，最多 8 个窗口槽位，窗口标题/图标同步到 dock 与任务中心，支持最小化/恢复、关闭回桌面及主串流结束/暂停时静默关闭；每个窗口拥有独立性能面板与抖动监控偏好。

## 构建

需要 JDK 17、Android SDK 36、Build Tools `36.0.0`、NDK `28.2.13676358`、CMake `3.22.1`；`spatial` 变体最低 API 35，仅构建 `arm64-v8a`。

准备子模块和与 CI 一致的音频触觉 SDK：

```bash
git submodule update --init --recursive
git clone https://github.com/AlkaidLab/moonlight-audio-haptics.git .deps/moonlight-audio-haptics
git -C .deps/moonlight-audio-haptics checkout b3f97c3bb7500ea7b1985aea568e5c7b40308d3b
```

在 `local.properties` 设置 `sdk.dir`、`audioHapticsSdkDir`，或设置 `ANDROID_HOME`、`AUDIO_HAPTICS_SDK_DIR` 环境变量。

Linux/macOS：

```bash
export AUDIO_HAPTICS_SDK_DIR="$PWD/.deps/moonlight-audio-haptics"
./gradlew :app:assembleSpatialDebug :app:assembleSpatialDebugAndroidTest
```

Windows PowerShell（辅助脚本处理非 ASCII 工作区路径）：

```powershell
.\tools\spatial\build.ps1 -Tasks @(':app:assembleSpatialDebug', ':app:assembleSpatialDebugAndroidTest')
```

产物位于 `app/build/outputs/apk/spatial/debug/` 与 `app/build/outputs/apk/androidTest/spatial/debug/`。

## 自动化与验证

- **SpaceOS CI**（`.github/workflows/spaceos-ci.yml`）：运行串流会话、性能面板、控制栏、音频触觉、单窗口拖出与主机窗口接口单测；编译普通 Android 变体并运行音频触觉兼容性测试；构建并校验 SpaceOS 调试 APK 与设备测试 APK。
- **SpaceOS Release**（`.github/workflows/spaceos-release.yml`）：手动确认发布；同时构建两个分支 APK、生成 `SHA256SUMS.txt` 并发布到本 fork；内置更新检测已重定位到本 fork Releases。
- **上游同步**（`.github/workflows/upstream-sync.yml`）：自动同步 `master`，并对两个适配分支尝试无冲突合并；冲突时中止且不推送。
- **设备验证**：可使用 `tools/spatial/start-emulator.ps1` 与 `test-emulator.ps1` 在 PICO 模拟器/设备上运行设备回归；实体设备上的眼追精度、连续眼手 hover、手柄触摸面等仍需实机复核。没有帧率、延迟或功耗 A/B 结论。

## 实现要点

- 平台差异隔离在 `app/src/spatial` 与 `app/src/android`：`src/android` 为普通 Android 变体提供无 Spatial SDK 的兼容实现。`SpatialPresentation` 保持原弹窗与菜单，`SpatialStreamControlBar`、`SpatialPerformanceOverlay`、`SpatialAudioHaptics` 返回空实现或禁用 PICO 输出，`SpatialPlatform` 不创建空间浮层、单窗口拖出或 `VideoComponent`。普通 Android 变体（如 `nonRoot`）仍完整保留原有串流、界面、导航、独立设置 Activity、主题与启动行为，可正常作为普通 Android 客户端使用，只是不启用 SpaceOS 专属空间界面、PICO 音频触觉和 SpaceOS Stage 能力。
- 串流页通过 `VideoComponent` / `SurfaceRenderTexture.acquireSurface()` 输出解码画面，只挂载在 `Game` 串流页；窗口或分辨率变化时更新窗口、视口与裁剪，复用有效 Surface。
- 空间浏览宿主复用原设置控制器与 Fragment，通过 `SpatialPresentation` / `NativeSpatialWindows` 配置原生层级、模态与浮出属性，保留原 XML/Compose 内容和输入逻辑。
- PICO 音频触觉由 `SpatialAudioHaptics` 的 PICO 实现驱动，左右声道经 `StereoAudioHaptics` 混合后映射到左右手柄；普通 Android 变体不启用 PICO 专用输出，保留外接手柄路径。
- 单窗口串流的主机端通过 `winid:<HWND>` 识别窗口，拖出时由 Foundation Sunshine 按需通过 `IOCTL_VDD_DISPLAY_CONTROL`（`0x806`）创建 SpaceOS Stage（主机当前选取 `5400x3600@90Hz`），最后一个窗口结束或暂停/结束主串流时释放；驱动不硬编码该屏幕。
