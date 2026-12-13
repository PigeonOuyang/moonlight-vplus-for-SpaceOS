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

脚本安装应用和测试包，执行 `SpaceOsResizeTest`、`SpaceOsInputTest` 与
`SpaceOsBrowseTest`，并检查 `OK (19 tests)`、失败/跳过状态及远端退出码。
日志保存在 `app/build/reports/spatial-emulator/`，可用 `-ReportName` 指定目录名。
自动化不连接主机或启动视频解码器。

八项既有视频窗口与输入回归覆盖：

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

十一项浏览回归覆盖设置入口与旧 Intent 复用、同窗设置与详情、搜索逐级返回、resize 后身份与状态保持、
关于父子层级、EasyTier 浮层、不可取消任务、非交互图片外延、设置子内容、
主题提交及文件选择结果恢复。原设置业务回归可单独运行：

```powershell
.\tools\spatial\test-emulator.ps1 -SkipInstall -ExpectedTests 25 -ReportName spatial-business -TestClasses @(
    'com.limelight.preferences.SettingsActionSheetSelectionTest',
    'com.limelight.preferences.StreamSettingsDisplayChoiceTest',
    'com.limelight.preferences.AddComputerManuallyFocusTest',
    'com.limelight.binding.input.advance_setting.element.CrownOfflineEditorTest'
)
```

## 已验证结果与边界

本地首批浏览交互改造的最终应用与测试 APK 构建及 APK v2 签名验证通过。
本轮 19 项 Spatial 与 25 项原设置业务用例最终全部完成验证，共 44 个不同用例。
整组分别通过 18 项与 24 项，修正测试输入、SDK 实例调用和 ActivityScenario
Intent 追踪后，最后 2 项补测通过（12.669 秒）。完整失败与补测原文均保留，
结果见工作区 `SpaceOS首批改造结果.md` 和 `PICO模拟器测试状态.md`。

此前视频视口修复的八项回归全部通过，耗时 33.486 秒；
三个相关普通单测套件共 42 项曾通过。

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

`Application` 注册默认容器，SpaceOS 系统为原 XML 宿主创建空间窗口。普通 Android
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

## 浏览窗口与空间浮层（改造第一批）

PCView 与设置页使用同一个 Activity、task 和 SpaceOS 容器。spatial 的
`PcViewActivity` 复用原 `StreamSettings` 控制器和 `SettingsFragment`，将原设置
XML 放入主页的内容层。进入设置隐藏主页交互，返回时恢复原主机列表；普通
Android 的 `PcViewActivity` 仍继承原 `ThemedActivity` 并启动独立设置 Activity。
AppView 的设置按钮通过 `StreamSettings.createIntent` 返回 PCView 同窗设置；
其余 AppView 与 Game 的平台基类及启动模式保持原路径。

最新要求恢复共用后方背景，四周扩大并向外渐隐到透明；透明全页不再浮起。
设置页不创建 `settingsBackgroundImage`，不启动第二套图像解码或租约；
图片由唯一后方装饰 View 显示，原 `pcBackgroundImage` 保留输入入口。
源图保持上游屏幕尺寸解码和 `DownsampleStrategy.CENTER_INSIDE`；
主体保留 `centerCrop`，PCView 与设置分别使用原滤镜和遮罩。
后方装饰的尺寸、输入穿透及生命周期见下文。背景配色变化同时
刷新设置控件；设置返回、窗口 resize 和主题刷新保留主页背景 View。设置
分类、搜索、详情导航与列表位置保存于浏览宿主，文件选择仍经原 Fragment
ActivityResult 通道返回。

关于及生态项目、EasyTier、主题、右上菜单、设置选择与原编辑弹窗通过
`SpatialPresentation` 统一配置原生空间属性。`NativeSpatialWindows` 调用 SDK
6.3.4 的 `applySpatialProperties` JVM 接口，设置原生层级、模态和浮出效果，
并关闭材料背景，保留原完整 XML/Compose 内容。窗口类型在显示前配置，
已显示窗口只更新属性。适配层不改变原 gravity、x/y、宽高，也不启用原生强制居中；
菜单使用上游锚点位置，选择列表和普通弹窗沿用上游各自的定位。多选仍保留草稿、确认和取消，
动态能力过滤及 Int 类型帧队列继续使用原 Preference 逻辑。

新增 `SpaceOsBrowseTest` 验证同窗导航、搜索返回、resize、背景复用、原生
父子弹层、不可取消弹窗、上游位置保持和主题提交。现有设置选择与自定义显示
选项测试继续作为业务回归，执行结果见本轮测试记录。

手动添加主机、诊断、手柄鼠标、摇杆校准、Crown 管理与离线编辑、手册、
开源声明的原内容抽为 `SettingsContentController`。普通 Android 由原命名的
Activity 包装器驱动；SpaceOS 浏览页通过 `SettingsContentLauncher` 将同一
内容放入原生嵌套窗口。没有把 Activity 的 decorView 嵌入其他 Activity，
也不为这些内容新建 task 或 Dock 项。浮层关闭释放控制器的生命周期、
ViewModel、服务及异步任务；系统文件选择仍使用原 Intent，由浏览宿主的
ActivityResultRegistry 把结果交回内容控制器。手动添加主机的结果仍交回
PCView 原请求处理逻辑。

透明全页设置详情保留原列表和返回按钮，直接在宿主窗口原内容框显示，
不创建浮层、窗口压暗或第二次模糊。HDR、画面适配、音频、手柄与输入等
详情共用此路径；隐藏原主设置控件，返回时恢复原列表容器。
普通弹窗、菜单、下拉与设置子 Activity 内容仍使用原生 Z 层级及上游位置。

PCView 唯一加载未压暗的背景图源，`SpatialBrowseBackdrop` 在原生
后方装饰层中向后偏移 16dp，四周扩大 32dp 并连续渐隐到透明，不增加外围模糊。
图片使用整个后方背景区域的宽高计算上游 `CENTER_CROP`，等比缩放、
居中裁切并按 ImageView 规则取整平移，再应用外围 alpha 渐隐；
不以可交互矩形缩放图像，避免上下外圈重复边缘像素形成拉伸条纹。
设置主体沿用 2/3 的原背景模糊，PCView 保留原最终滤镜效果；只有一个后方绘制 View，
前景 ImageView 只保留原输入入口。PCView 使用原 120/255 黑色压暗，
进入同窗设置后移除该压暗，设置保留原浅/深色半透明遮罩和卡片。
每页遮罩仅在后方图片的原交互矩形内合成一次，外围保留图源颜色。
浏览启动主题为透明窗口，前景使用零 alpha Drawable 和透明像素格式，
解除启动时的 Activity 遮挡并清除旧控件残影。
后方装饰无输入、焦点和模态遮罩，随主窗口 resize/隐藏/销毁；
无图片时保留原页面背景。普通 Android 继续使用原 ImageView 实现。

后方窗口保留 Android 的 `TYPE_APPLICATION_MEDIA` 父 token，
不重复指定 Spatial 父容器；设备框架在 `parentContainerId > 0` 时会重置 x/y。
装饰使用明确负 Z、四周负向偏移、`isExtensionWindow=false`，
不影响主窗口尺寸与系统 Caption Bar。模拟器主窗口为 2160×1440，
背景实际 frame 为 `[-64,-64]→[2224,1504]`；
同相机有图、无图、恢复图三次的 Caption 图标中心均为 `(1009,914.5)`。

EasyTier 提示保留原 Tooltip 内容与取消
语义，仅更新原生层级。主题外观切换刷新当前资源和主页，保留背景 View、
主机列表位置与 EasyTier 会话。

空间浏览宿主继承 `FragmentActivity`，保留平台列表与 support Preferences 的
两套 Fragment API；避免 `SpatialStubActivity` 对 XML 页面注入 DSL 内容以及
在旧独立设置入口使用系统默认容器时的异常。`PcView` 在冷启动和 `onNewIntent`
接收设置请求，复用已有窗口；旧显式 `StreamSettings` Intent 也转回该入口。
同窗横竖切换保存多选草稿和来源行焦点，再重建原设置列表与浮层，确认前不写入。
原业务测试使用同一设置入口，普通 Android 继续测试 Activity 旋转，SpaceOS
改测原生窗口 resize 与宿主身份保持。

Windows 构建统一 Gradle daemon 的 UTF-8 编码，原生元数据修复使用真实
工作区路径。8.3 别名只用于原有测试 classpath，不作为原生输出目标。

2026-12-12 的上一轮 Z 轴与上游位置修订已重新构建、签名并安装：
19 项 Spatial 与 25 项原设置业务用例逐项通过，七张空间截图已核对。
整组因系统停止应用中断的原始记录和五项补跑记录均保留；
当轮产物、哈希和完整清单见工作区根目录 `SpaceOS首批改造结果.md`
与 `SpaceOS-Z浮出修订验证/`。真机眼手交互与性能 A/B 仍需另行验证。

此前透明设置详情背景修正单独记录于工作区根目录
`SpaceOS设置背景修正.md`：21 项 SpaceOS 与 25 项原设置业务用例全部通过，
合计 46 个不同用例，无失败或跳过；该数量与哈希属于上一版。
2026-12-13 的背景完整区域裁切修正通过 22 项 SpaceOS 回归；
新增用例用上游 ImageView 绘制结果核对横图、竖图、方图与 resize，
并在旧包复现底部采样差异。当前根目录 APK 与该修复包哈希一致，
详见工作区根目录 `SpaceOS背景裁切缩放修正.md`。
