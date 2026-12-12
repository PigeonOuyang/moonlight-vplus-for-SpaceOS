# Moonlight V+ for SpaceOS 首版

本分支基于 [qiin2333/moonlight-vplus](https://github.com/qiin2333/moonlight-vplus)
12.18.1，基线 commit 为 `43d726bc96c789969979cce67bc5fa9ceee78ab6`。
新增 `spatial` flavor，使用 PICO Spatial SDK BOM 6.3.4，最低 Android API 35，
仅构建 `arm64-v8a`。

## 首版范围

- 保留原 Android 界面、XML 布局和 Activity 导航，接入 SpaceOS 默认空间容器。
  当前属于基础多窗口适配，主机列表与串流页可能处于不同 task/空间窗口；
  统一单宿主 Activity 的页面导航尚未实现。
- `VideoComponent` 只挂载在 `Game` 串流页原 `StreamView` 区域内。
  主机列表、应用列表和设置页不创建视频平面。
- 使用 `SurfaceRenderTexture.acquireSurface()` 作为原 MediaCodec/PyroWave
  解码输出；窗口或视频视口调整复用同一个有效 Surface。
- 按实际串流分辨率更新窗口尺寸、视频网格和原生视口。切换分辨率后恢复
  100% 缩放与基础位置，避免超宽留白、旧布局偏移和半幅裁剪。
- 保留系统窗口圆角与 Caption Bar。视频平面使用零深度、后对齐，避免透视放大；
  spatial 串流主题移除背景 Drawable，二维 UI 窗口仍保留透明合成。
- 串流右上提供空间内菜单入口，复用原 GameMenu。原 StreamView 继续接收触控；
  眼手与控制器绝对 hover 同步主机鼠标位置和本地光标，不合成点击。
- 退出串流页时先停止解码，再释放视频输出。普通 Android 变体保留原导航、
  黑色串流背景与 `Game` 的 `singleTask` 启动模式。

## 构建

需要 JDK 17、Android SDK、NDK `28.2.13676358`、CMake `3.22.1`、
`platforms;android-36`、`platforms;android-36.1` 和 `build-tools;36.0.0`。
PICO 依赖从 `settings.gradle` 中限定为 `com.pico.*` 的 Maven 仓库获取。

初始化子模块，并准备与上游 CI 相同版本的音频触觉 SDK：

```bash
git submodule update --init --recursive
git clone https://github.com/AlkaidLab/moonlight-audio-haptics.git .deps/moonlight-audio-haptics
git -C .deps/moonlight-audio-haptics checkout b3f97c3bb7500ea7b1985aea568e5c7b40308d3b
```

在 `local.properties` 设置 `sdk.dir`、`audioHapticsSdkDir`，或使用
`ANDROID_HOME` 和 `AUDIO_HAPTICS_SDK_DIR` 环境变量。SDK 路径、构建缓存和
安装包均不提交到 Git。

Linux/macOS：

```bash
export AUDIO_HAPTICS_SDK_DIR="$PWD/.deps/moonlight-audio-haptics"
./gradlew :app:assembleSpatialDebug :app:assembleSpatialDebugAndroidTest
```

Windows PowerShell：

```powershell
.\tools\spatial\build.ps1 -Tasks @(':app:assembleSpatialDebug', ':app:assembleSpatialDebugAndroidTest')
```

Windows 辅助脚本处理非 ASCII 工作区路径的 AIDL、NDK 路径元数据和测试 classpath；
不改变原 native makefile 或应用界面。普通路径使用标准 Gradle 构建。

产物：

| 产物 | 路径 |
|---|---|
| SpaceOS 调试 APK | `app/build/outputs/apk/spatial/debug/app-spatial-debug.apk` |
| 设备回归测试 APK | `app/build/outputs/apk/androidTest/spatial/debug/app-spatial-debug-androidTest.apk` |

调试包 ID 为 `com.limelight.spatial.vplus_debug`；发布包 ID 为
`com.limelight.spatial.qiin`，可以与原 Android 版本同时安装。

## CI

新增 [SpaceOS CI](.github/workflows/spaceos-ci.yml)，在 `spaceos` 的 push、
目标为 `spaceos` 或 `master` 的 PR 以及手动执行时运行。`spaceos` 承载本分支的
适配，`master` 保留上游跟踪。上游 Android CI 保留。

CI 使用 GitHub 托管 Ubuntu runner、固定版本音频触觉 SDK 和 Android 构建环境：

1. 运行 `StreamSessionCoordinatorTest`、`StreamPositionMappingTest`、
   `PyrowaveDecoderSessionTest`。
2. 编译普通 Android 变体，构建 spatial 应用及 Android instrumentation 测试包。
3. 验证两个 APK 的签名及应用的 ARM64 原生库。
4. 上传调试安装包、设备测试包、单测报告与混淆映射，保留 14 天。

此 CI 不要求发布签名密钥或 Firebase 配置。PICO 模拟器、设备输入和真实串流
不在 GitHub 托管 runner 执行；这些项目需要以下独立设备验证。

## 同步上游与维护 SpaceOS 分支

新增 [Sync upstream master](.github/workflows/upstream-sync.yml)，每天约北京时间
06:23 执行，也可在 Actions 中选择此工作流、选择 `spaceos` 分支后手动运行。
定时工作流位于默认分支 `spaceos`，只更新本 Fork 的 `master`。

- 上游固定为 `qiin2333/moonlight-vplus` 的 `master`。
- 只接受 fast-forward；已是最新时不推送，分支分叉时停止并报告。
- 使用 GitHub 自带的 `GITHUB_TOKEN`，仅此工作流声明 `contents: write`。
  无需把整个仓库的默认工作流权限改成写入，也无需保存个人 Token。
- 不创建 PR、不推送标签、不修改 `spaceos`。
- `GITHUB_TOKEN` 发起的 push 不会自动触发其他 push 工作流，因此不会因为同步
  master 而运行继承的 Android CI 或 USB/IP 构建。
- 如 GitHub 拒绝同步，查看 Actions 日志并手动处理；工作流不会覆盖分支历史。

`master` 更新后，按需要手动将主线合入 `spaceos`。在干净工作区执行：

```bash
git fetch upstream
git fetch origin
git switch master
git merge --ff-only origin/master
git merge --ff-only upstream/master
git push origin master
git switch spaceos
git merge --ff-only origin/spaceos
git merge upstream/master
```

合并冲突需要人工处理。先按上述构建与 PICO 验证步骤完成检查，再执行
`git push origin spaceos`，触发现有 SpaceOS CI；CI 构建调试安装包与报告。
此维护方式不需要向上游提交 PR，也不自动发布正式 Release。

工作流仅在本 Fork 的默认 `spaceos` 分支运行；如果未来更改默认分支或仓库名，
同时更新工作流的仓库与分支条件。

## PICO 环境验证

安装官方 PICO 模拟器并启动测试实例。Windows 可以使用：

```powershell
pico-cli emulator install --yes
.\tools\spatial\start-emulator.ps1
```

该启动脚本默认实例名为 `Moonlight_Spatial_Test`，可以通过 `-Avd` 改名；
也可以直接使用已经运行的模拟器或实体设备。

模拟器在线、两个 APK 构建完成后：

```powershell
.\tools\spatial\test-emulator.ps1 -Device emulator-5554
```

脚本安装应用和测试包，执行 `SpaceOsResizeTest` 与 `SpaceOsInputTest`，
并检查 `OK (8 tests)`、失败/跳过状态及远端退出码。日志保存在系统临时目录。
自动化不连接主机或启动视频解码器。

八项回归覆盖：

- 主机页面在窗口缩放后保持存活。
- VideoComponent 初始化、关闭及窗口缩放期间的有效 Surface 复用。
- 原 Game 进入/退出、`singleTask`、主题背景和窗口缩放策略恢复。
- 连续分辨率切换后的窗口、StreamView、原生视频视口、裁剪与缩放复位。
- 两种指针来源的 hover 坐标与不合成点击。
- 原 StreamView 的触控坐标和完整左键点击。
- 手写笔、相对鼠标与未捕获输入保持原处理。
- 禁用返回键菜单的设置下，空间内按钮仍能打开原串流菜单。

`SpaceOsRayProbeTest` 是单独的人工射线探针，需要在观察窗口内向模拟器提供
控制器和眼手输入，不属于上述八项自动回归。

## 已验证结果与边界

本地应用与测试 APK 构建及 APK v2 签名验证通过。最新八项回归全部通过，
耗时 33.486 秒；三个相关普通单测套件共 42 项曾通过。

官方 PICO 模拟器已确认提供 H.264/HEVC 解码器，并实际串流出画。真实 Desktop
验证完成两轮 `5120×1440 → 2560×1440`，另确认 `1920×1080` 出画。原生系统
发布的完整裁剪范围分别为：

| 视频尺寸 | SpaceViewAttributes 裁剪范围 |
|---|---|
| 1920×1080 | `Rect(960, 540 - 960, 540)` |
| 2560×1440 | `Rect(1280, 720 - 1280, 720)` |
| 5120×1440 | `Rect(2560, 720 - 2560, 720)` |

四项值是从视频中心向左、上、右、下的可见距离，不是普通 Rect 的边界坐标。
2560×1440 的旧半幅裁剪和 5120×1440 的透明留白已在这些实际串流中确认修复。
主机编码内容中的黑边与空间窗口透明留白应分别判断。

同一视频输出的几何更新复用 Surface；热切重连如果创建新的 Game/串流会话，
则不属于跨会话 Surface 复用。模拟器测试中出现过网络丢帧和等待关键帧，
这些现象不作为显示几何修复或性能提升的证据。

实体设备上的眼追精度、纯眼手连续 hover、实体手柄触摸面仍需验证。
本版本没有帧率、延迟或功耗 A/B 测量，不承诺透明背景精简会产生可测提速。

## 实现说明

`Application` 注册默认容器，`PcView` 的平台基类负责启动适配。普通 Android
由 `app/src/android` 提供无 Spatial SDK 的适配实现；`app/src/spatial` 提供
SpaceOS 平台基类、窗口和视频实现。SpatialStubActivity 要求匹配的 DSL 容器，
不能直接替换原 XML 页面的 Activity；当前串流页沿用 ComponentActivity。

`SpaceOsVideoOutput` 等待窗口、StreamView 和 ComposeView 的最终布局后挂载
原生 SpatialView；分辨率变化时重新绑定视口及 Compose owner，保留视频 Entity、
VideoComponent、纹理和解码 Surface。

SpaceContentView 只在自己的布局回调中发布裁剪，外层 Compose 布局可能随后才完成。
`SpaceOsViewportLayout` 在预绘制阶段比较预期几何与系统实际缓存，必要时执行
`forceLayout()`、精确尺寸 `measure()`、原位置 `layout()`，由系统自身更新裁剪。
仅 `forceLayout()` 不会设置同尺寸 `layout()` 所检查的 LAYOUT_REQUIRED 标志，
因此测量步骤不可省略。只同步视频视图、SDK SpatialView 和 AndroidViewHolder，
不强制布局 Compose 的 AndroidViewsHandler，也不直接修改系统缓存。

`SurfaceRenderTexture.toGlobal()` 用于显式管理纹理生命周期，不表示视频全局显示。
空间窗口 resize 只影响呈现；主机/应用列表和设置仍为原二维界面。
