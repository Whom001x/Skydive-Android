# Skydive Android

**简体中文** · [English](README.en.md)

An unofficial Android client for Skydive. Give instructions by voice or text, watch replies appear over your apps, and stop the session at any time. [Read the English setup guide →](README.en.md#first-session)

一个用 Kotlin 编写的非官方 Android 客户端。你可以通过文字或语音描述任务，实时查看模型回复，并在授权后让助手操作手机。

**[下载 0.8.9 干净版 APK](https://github.com/Whom001x/Skydive-Android/releases/download/v0.8.9/Skydive-0.8.9-clean.apk)** · [版本记录](https://github.com/Whom001x/Skydive-Android/releases) · [MIT 许可证](LICENSE)

支持 Android 8.0 及以上。包名为 `app.skydive.companion`，可以与早期测试版共存。安装包不含账号、访问令牌或签名私钥。

## 真机演示

**[下载变色反应测试视频（MP4，36 秒）](https://github.com/Whom001x/Skydive-Android/raw/refs/heads/main/docs/media/skydive-reaction-10.mp4?v=rtt153)** · 10 次全部命中，0 次抢点，0 次漏点，从变绿到点击的中位数为 **755 毫秒**。

本轮 **网络往返延迟（RTT）中位数为 153 毫秒**。测试期间共采集了 292 个 WebRTC 样本，范围为 151–220 毫秒。网络耗时已包含在总反应时间内。

<p align="center">
  <a href="docs/images/home-light-0.8.5.png"><img src="docs/images/home-light-0.8.5.png" width="30%" alt="浅色首页上的云朵悬浮窗，画面上限已选 30 帧，鼠标速度已选最快"></a>
  &nbsp;&nbsp;
  <a href="docs/images/cloud-dark.png"><img src="docs/images/cloud-dark.png" width="30%" alt="深色模式下的 Skydive 云朵悬浮窗"></a>
  &nbsp;&nbsp;
  <a href="https://github.com/Whom001x/Skydive-Android/raw/refs/heads/main/docs/media/skydive-reaction-10.mp4?v=rtt153"><img src="docs/images/reaction-10.gif?v=rtt153" width="30%" alt="变色反应测试录像预览，红色等待，绿色点击，连续命中 10 次"></a>
</p>

右侧动图是中兴 ZTE A2023P 上的一轮实测。屏幕随机变绿后，Skydive 点击屏幕中央。手机从绘制绿色画面开始计时，到收到触屏按下事件为止。录像使用安卓调试版，画面上限为 15 帧，手势速度为「最快」，推理强度为「轻量」。结果仅代表本轮。

左图是同一手机上 0.8.5 测试版的浅色首页，画面上限设为 30 帧。中图是早期测试版的深色云朵悬浮窗。干净版已移除左图中的「会话日志」入口。

## 主要功能

- **画面上限** 可选每秒 **8、15 或 30 帧**，默认 30 帧。会话中可以切换，应用会记住上次选择。升级后会保留原有的 15 或 30 帧设置。
- **网络自适应** 应用约每 100 毫秒检查 WebRTC 发送队列、丢包和可用上行带宽。画面静止时实际帧率可能更低。网络拥堵时，即使选了 8 帧，也可以降到 5 帧。网络恢复后，帧率逐档回升，最高到所选上限。
- **连续操作** 画面采集和手势执行分开处理。检测到窗口切换后，应用跳过短暂过渡帧并拒绝基于旧窗口画面的输入，同时保持静止画面心跳不断流；停止和抬手指令始终可用。
- **协议对齐** 过期被拒指令改为上报 `skipped / stale_context`；成功动作使用开始执行时的单调时间戳；批量后台上报 `telemetry.report`（启动与动作耗时），不阻塞动作回执。
- **推理强度** 开始会话前，可选「原设置 · xhigh」或「轻量 · low」。默认沿用 xhigh。轻量模式可能缩短部分任务的等待，也可能影响复杂任务的准确率。两个选项都使用同一模型，不改变账号权限。
- **启动静音** 在「会话开始时的麦克风」一栏选择「静音」，下次会话将以静音状态开始。若已授权麦克风，可在会话中通过悬浮窗切换。
- **悬浮窗** 可选云朵和胶囊两种样式，支持文字输入、麦克风控制和模型回复气泡。
- **速度和额度** 提供三档本机手势速度，查询 Skydive 额度。手势速度只影响手机上的动作耗时。

## 开始使用

1. 安装 APK，打开「Skydive 助手」。进入「连接设置」，填写你自己有权使用的访问令牌和账号 ID。项目不提供账号或登录服务。
2. 在系统设置中开启本应用的无障碍服务。如需在其他应用上显示云朵或胶囊，请允许悬浮窗。
3. 输入一个简单任务，点「开始会话」。按需授予麦克风权限，确认屏幕共享范围。首次测试建议只在计算器等无敏感信息的页面进行。
4. 操作期间请保持观察，遇到误操作立即结束会话。使用完毕后可在系统设置中关闭无障碍服务。

## 隐私和限制

- 应用会向 ChatGPT 服务请求额度并建立实时会话。会话会传输共享画面、任务内容，以及启用麦克风时的音频。请勿在会话中打开支付页面、密码管理器等敏感内容。
- 无障碍服务可执行手势并读取当前输入框以输入文字。自动操作可能重复或偏离目标，请仅在你有权控制的设备和应用中使用。
- 账号凭据经 Android Keystore 密钥加密后保存在本机。会话状态在内存中处理。请勿将令牌、账号信息、原始连接数据或私人截图提交到 Issue。
- 本项目与 OpenAI 无官方关联。服务接口、账号权限和额度可能变化，客户端无法保证所有账号均可用。使用前请确认你有相应的服务访问权限。

## 从源码构建

准备 JDK 21、Android SDK Platform 36 和 Build Tools 36.0.0。设置 `ANDROID_HOME` 或在本地 `local.properties` 中指定 `sdk.dir`。仓库已包含 Gradle 8.13 Wrapper。

| 平台 | 构建可安装的调试包 | 构建未签名的正式包 |
| --- | --- | --- |
| Windows PowerShell | `.\gradlew.bat :app:assembleDebug` | `.\gradlew.bat :app:assembleRelease` |
| macOS / Linux | `./gradlew :app:assembleDebug` | `./gradlew :app:assembleRelease` |

构建产物在 `app/build/outputs/apk/`。自行分发正式包时需使用自己的密钥签名。不同签名的安装包无法覆盖安装。

运行 `./gradlew :app:testDebugUnitTest` 可检查帧率调整、网络计数器重置、窗口切换和过期指令处理。Windows 下使用 `.\gradlew.bat :app:testDebugUnitTest`。

## 代码入口

源码位于 [app/src/main/java/app/skydive/companion](app/src/main/java/app/skydive/companion)。

| 模块 | 入口 |
| --- | --- |
| 界面、悬浮窗 | `MainActivity.kt`、`FloatingOverlayService.kt` |
| 实时连接、额度 | `SkydiveClient.kt`、`SkydiveUsage.kt` |
| 屏幕采集、帧调度 | `ScreenCaptureService.kt`、`ScreenFramePump.kt`、`VideoAdmission.kt` |
| 动作执行、过期检查 | `SkydiveAccessibilityService.kt`、`FreshActionGate.kt` |
| 本机凭据、会话状态 | `AccountStore.kt`、`SessionMemory.kt` |

本项目原创代码采用 [MIT 许可证](LICENSE)。Gradle Wrapper、WebRTC、OkHttp 和其他第三方组件保留各自的许可证。
