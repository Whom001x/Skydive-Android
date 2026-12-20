# Skydive Android

[简体中文](README.md) · **English**

Skydive Android is an unofficial Kotlin client for Skydive. Describe a task by voice or text, share your screen, and follow the assistant's replies in a floating bubble. With your permission, the assistant can tap, swipe, drag, and type on your device.

**[Download the 0.8.9 APK](https://github.com/Whom001x/Skydive-Android/releases/download/v0.8.9/Skydive-0.8.9-clean.apk)** · [Release notes and SHA-256](https://github.com/Whom001x/Skydive-Android/releases/tag/v0.8.9) · [MIT license](LICENSE)

Android 8.0 or later is required. The package name is `app.skydive.companion`, so you can install this build alongside the earlier test app. The two apps have separate settings and permissions.

## Device demo

**[Download the reaction test video (MP4, 36 seconds)](https://github.com/Whom001x/Skydive-Android/raw/refs/heads/main/docs/media/skydive-reaction-10.mp4?v=rtt153)** · 10/10 hits, no early taps or misses. Median time from green to touch-down was **755 ms**.

Median **network round-trip time (RTT) was 153 ms** across 292 WebRTC samples taken during this run (151–220 ms). The response time already includes network delay.

<p align="center">
  <a href="docs/images/home-light-0.8.5.png"><img src="docs/images/home-light-0.8.5.png" width="30%" alt="Light home screen with the cloud overlay, a 30 fps cap, and the Fastest gesture setting"></a>
  &nbsp;&nbsp;
  <a href="docs/images/cloud-dark.png"><img src="docs/images/cloud-dark.png" width="30%" alt="Floating Skydive cloud over the home screen in dark mode"></a>
  &nbsp;&nbsp;
  <a href="https://github.com/Whom001x/Skydive-Android/raw/refs/heads/main/docs/media/skydive-reaction-10.mp4?v=rtt153"><img src="docs/images/reaction-10.gif?v=rtt153" width="30%" alt="Reaction test recording. Skydive waits on red and taps on green in all 10 trials."></a>
</p>

The animation on the right shows one run on a ZTE A2023P. The screen turns green at random intervals and Skydive taps the center. The phone measures the time from drawing the green screen to receiving the touch-down event. This run used an Android debug build with a 15 fps cap, Fastest gestures, and low reasoning effort. Results can vary.

The left screenshot shows the 0.8.5 test build with a 30 fps cap. The center screenshot shows the dark cloud overlay on an earlier build. Both were taken on the same phone. The clean release omits the session log entry shown on the left.

## First session

The app interface is in Simplified Chinese. The steps below include the labels you'll see on screen. You'll need your own account with access to Skydive, an access token, and an account ID. This project provides no credentials or sign-in service.

1. **Connect your account.** Open **Skydive 助手** and tap **连接设置** (Connection settings). Enter your **访问令牌** (access token) and **账号 ID** (account ID). Tap **保存设置** (Save).
2. **Enable device control.** Tap **打开无障碍设置** (Open accessibility settings) and enable the service for **Skydive 助手**. To see controls over other apps, choose **云朵** (Cloud) or **胶囊** (Pill) under **悬浮窗** (Overlay) and allow the app to display over other apps.
3. **Try a small task.** Enter “Open Calculator and calculate 12 × 7.” Leave **连接后自动发送** (Send on connect) enabled to submit it when the session starts. If you prefer to review the task first, turn it off and tap **发送任务** (Send task) when you're ready.
4. **Start sharing.** Tap **开始会话** (Start session). Grant microphone access only if you want voice input. Check the screen-sharing scope in the Android prompt before confirming. If you cancel screen sharing, the session won't start.
5. **Stay in control.** Watch the actions as they happen. You can send follow-up instructions in the same session. To stop, tap **结束** (End) in the app or use the overlay's stop button. You can disable the accessibility service in Android settings after use.

## Controls

| On-screen label | What it does |
| --- | --- |
| 画面上限 · Frame rate | Choose **8, 15, or 30 fps** (default 30). You can switch during a session. The app remembers your choice and keeps your existing 15 or 30 fps setting when you upgrade. |
| 推理强度 · Reasoning effort | Before starting a session, choose **原设置** (xhigh, default) or **轻量** (low). Low may reduce delays on some tasks and reduce accuracy on complex tasks. Both modes use the same model and account permissions. |
| 会话开始时的麦克风 · Microphone at startup | Select **静音** to start the next session muted. If you granted microphone access, you can unmute from the overlay during the session. |
| 鼠标速度 · Gesture speed | Choose **慢速** (Deliberate), **默认** (Default), or **最快** (Fastest). This changes local gesture timing. Model speed is controlled separately by the service. |
| 悬浮窗 · Overlay | Switch between the cloud and pill controls, enter text, or view replies. Long-press the microphone in the pill to mute or unmute it during a voice session. |
| Skydive 额度 · Usage | Tap to refresh the remaining Skydive allowance and reset times when available. |

The app checks the WebRTC send queue, packet loss, and available upload bandwidth about every 100 ms. A static screen can use fewer frames. If the network is congested, even the 8 fps setting can drop to 5 fps. As the connection recovers, the frame rate increases in steps up to your selected cap.

## Privacy and limitations

- The client contacts ChatGPT to check usage and establish a WebRTC session. It sends your instructions, shared screen content, and microphone audio when enabled. Keep passwords, payment screens, and private messages out of the shared area.
- The accessibility service can perform gestures and read the focused input field when entering text. After detecting a window change, the client briefly suppresses transition frames, rejects input based on the old window until a fresh frame arrives, keeps static refresh alive, and still accepts release and stop commands. Stale skipped commands report `skipped / stale_context`, succeeded commands use start timestamps, and `telemetry.report` batches are sent asynchronously after command results. Actions can repeat or miss their target. End the session if anything unexpected happens.
- The app encrypts your credentials on the device with a key held in Android Keystore. It keeps local session state in memory. Never include tokens, account details, connection data, or private screenshots in bug reports.
- Use this app only on devices and services you have permission to control. The project is independent of OpenAI. Service access, usage limits, and interface availability can change.

## Build from source

Use JDK 21, Android SDK Platform 36, and Android SDK Build Tools 36.0.0. Set `ANDROID_HOME` or specify `sdk.dir` in a local `local.properties` file. The repository includes the Gradle 8.13 Wrapper.

Run the appropriate command from the repository root.

| Platform | Installable debug APK | Unsigned release APK |
| --- | --- | --- |
| Windows PowerShell | `.\gradlew.bat :app:assembleDebug` | `.\gradlew.bat :app:assembleRelease` |
| macOS or Linux | `./gradlew :app:assembleDebug` | `./gradlew :app:assembleRelease` |

The APKs appear under `app/build/outputs/apk/`. Sign release builds with your own key before distribution. Android requires a matching signing key to update an existing installation of this package.

Run `./gradlew :app:testDebugUnitTest` or `.\gradlew.bat :app:testDebugUnitTest` on Windows to test frame rate adaptation, network counter resets, window changes, and stale input handling.

## Source guide

| Area | Files |
| --- | --- |
| Home screen and overlay | [MainActivity.kt](app/src/main/java/app/skydive/companion/MainActivity.kt) · [FloatingOverlayService.kt](app/src/main/java/app/skydive/companion/FloatingOverlayService.kt) |
| WebRTC sessions and usage | [SkydiveClient.kt](app/src/main/java/app/skydive/companion/SkydiveClient.kt) · [SkydiveUsage.kt](app/src/main/java/app/skydive/companion/SkydiveUsage.kt) |
| Screen capture and frame scheduling | [ScreenCaptureService.kt](app/src/main/java/app/skydive/companion/ScreenCaptureService.kt) · [ScreenFramePump.kt](app/src/main/java/app/skydive/companion/ScreenFramePump.kt) · [VideoAdmission.kt](app/src/main/java/app/skydive/companion/VideoAdmission.kt) |
| Gestures and stale commands | [SkydiveAccessibilityService.kt](app/src/main/java/app/skydive/companion/SkydiveAccessibilityService.kt) · [FreshActionGate.kt](app/src/main/java/app/skydive/companion/FreshActionGate.kt) |
| Credentials and session state | [AccountStore.kt](app/src/main/java/app/skydive/companion/AccountStore.kt) · [SessionMemory.kt](app/src/main/java/app/skydive/companion/SessionMemory.kt) |

## License

The project's original code is available under the [MIT license](LICENSE). The Gradle Wrapper, WebRTC, OkHttp, and other third-party components retain their respective licenses.
