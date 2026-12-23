# GProCopilotAgent

REDMI G Pro 27U 2026 显示器端原生 Android 控制守护进程，配合 [silence1422/GProCopilot](https://github.com/silence1422/GProCopilot) 使用。

## 架构概览

- **`AgentService`**：常驻 `specialUse` 前台服务，在局域网内提供协议 v3 的 JSON Lines over TCP 接口（Release 端口 `39876`，Debug 端口 `39877`）。连接建立后服务端先发 `hello`（`deviceId`、随机 `nonce`、能力位 `caps`），客户端回 `HMAC-SHA256(token, nonce)` 挑战响应，认证通过后使用 `req` / `res` / `ev` 帧交互。
- **`MtkDaemon` 侧车**：由 `AgentService` 通过系统服务拉起并以 `app_process` 常驻，仅在本地 loopback 监听；通过 `/proc/net/tcp` 与 `/proc/net/tcp6` 反查对端 UID，仅接受本应用连接，执行受控的硬件 / HAL / JNI 调用。侧车带有空闲回收与宿主 APK 巡检自愈机制。

```text
GProCopilot (macOS)
        │  TCP JSON Lines v3 + HMAC 鉴权
        ▼
AgentService (Android 前台服务)
        ├─ AudioManager / Settings / ContentObserver / 状态轮询
        └─ MtkDaemon 侧车（本机 loopback，仅本应用 UID）
                └─ TvService / HAL / JNI 白名单调用
```

## 核心能力

- **音量与静音**：`volume.set`、`volume.mute`；取消静音时短轮询等待系统音频栈恢复真实音量（15ms 步进、上限 250ms），避免返回 `(muted=false, volume=0)` 中间态。
- **背光控制**：`backlight.set` 与设备端 60Hz 缓动渐变的 `backlight.ramp`（时长 0–2000ms），通过 `ContentObserver` 监听背光设置变化。
- **系统设置**：`setting.get`、`setting.getBatch`、`setting.set`，支持 `global` 与 `system` 命名空间。
- **画质与 JNI**：`jni.get`、`jni.batchGet`、`jni.set`、`jni.colorGains`、`jni.hdrToneMapping`、`pq.refresh`，读写均经过白名单校验。
- **音效与音频路由**：`soundEffectGet`、`soundEffectSet`，覆盖音效模式、均衡器自定义与音频输出路由。
- **USB-C 控制**：`usbCSet`（USB-C 类型与供电模式）。
- **视频信号**：`video.info` 查询输入信号真实 HDR 域。
- **游戏准星刷新**：`frontsight.refresh` 通过固定目标广播刷新准星悬浮层，避免切换画面模式造成黑屏。
- **氛围灯与输入源**：`light.set`（Colorful LED 模式/亮度/色温/颜色）与 `source.switch`（输入源切换）。
- **状态订阅**：`subscribe` / `unsubscribe` 及 `state` 快照/事件推送（音量、静音、背光；音量轮询仅在存在订阅者时执行）。

## 安全与保活

### 安全边界

- **会话鉴权**：协议 v3 使用 HMAC-SHA256 挑战-响应，Token 为 32 字节随机值，仅保存在应用私有目录（`TokenStore`，原子写入且 0600 权限）；握手超时 5 秒，单行报文上限 1 MiB，最大并发连接数 4，同一来源 60 秒内认证失败 3 次后拒绝新连接。
- **原生配对**：`PairingReceiver` 受 `android.permission.DUMP` 保护，只有 ADB shell 可投递；从外部 `pairing.json` 读取 Token 后立即删除文件，不读取 Intent Extra，也不记录 Token 或凭据材料；配对后会失效已有会话与内存 Token 缓存。
- **写入白名单**：`JniWriteWhitelist` 在 Agent 与侧车两侧对 JNI key、数值范围和 update 参数做双重校验；侧车协议只接受固定 op 枚举，不提供 shell 或任意反射能力。
- **通信范围**：无外网依赖，仅通过局域网内 TCP 提供受控通信；会话认证后使用明文 JSON Lines 交互。

### 保活机制

- 使用 `specialUse` 前台服务并保持常驻通知，`onStartCommand` 返回 `START_STICKY`。
- 通过 Mac 端 ADB 配置流程授予 `WRITE_SECURE_SETTINGS`、`POST_NOTIFICATIONS`，并配置 Doze 白名单与 `RUN_IN_BACKGROUND` / `RUN_ANY_IN_BACKGROUND` AppOps 豁免。
- `BootReceiver` 监听 `BOOT_COMPLETED`、`MY_PACKAGE_REPLACED` 与厂商私有 `mitv.action.STR_BOOT_COMPLETED`，在开机、升级或 STR 唤醒后自动拉起前台服务。
- 不依赖 Root、无障碍服务或通知监听权限。

## 目录结构

```text
src/com/silencelee/agent/        核心服务、协议会话、鉴权/凭据、存储与纯 Java 规格类
src/com/silencelee/agent/mtk/    MtkDaemon 侧车与硬件/HAL/音频/氛围灯桥接
test/com/silencelee/agent/       纯 Java 单元测试（不依赖 JUnit / Android SDK）
test/release_scripts_test.sh     发版脚本凭据预检测试
Scripts/                         发版构建、APK 校验与发布证书指纹
AndroidManifest.xml              组件、权限与前台服务声明
version.properties               版本号来源（VERSION_CODE / VERSION_NAME）
build.sh                         无 Gradle 构建脚本（javac / d8 / aapt2 / apksigner）
test.sh                          单元测试编译与执行入口
.github/workflows/               CI 与 Release 工作流
```

## 本地测试与构建

依赖 JDK 17（单元测试不需要 Android SDK）。构建另需 Android SDK 的 `platforms;android-34`、`build-tools;34.0.0` 和 `cmdline-tools;latest`；可通过 `ANDROID_HOME` 指定 SDK。

```bash
./test.sh
./build.sh --variant debug
```

Debug APK 输出到 `build/debug/GProCopilotAgent.apk`，包名为 `com.silencelee.agent.debug`（端口 `39877`），不会替代正式版。可进一步校验包名、签名及源码版本：

```bash
sed -n 's/^VERSION_CODE=//p' version.properties > build/debug/agent_version.txt
./Scripts/verify_agent.sh debug build/debug
```

发版脚本的无凭据/不完整凭据拒绝测试（不需要签名材料）：

```bash
bash test/release_scripts_test.sh
```

## Release

Release 使用正式包名 `com.silencelee.agent`，只接受 `Scripts/release-cert-sha256.txt` 固定的正式证书，不提供预编译回退包。

在 GitHub 的 `release` Environment 中配置以下 Secrets 后，才可推送与 `version.properties` 中 `VERSION_NAME` 一致的 `v<VERSION_NAME>` Tag：

- `AGENT_KEYSTORE_P12_BASE64`
- `AGENT_KEYSTORE_PASSWORD`
- `AGENT_KEY_ALIAS`

`VERSION_CODE` 必须为正整数。也可手动运行 Release 工作流，但必须选择相同的版本 Tag，不能选择 `main`。工作流先运行测试，再构建、校验并发布以下三个附件：

- `GProCopilotAgent.apk`
- `agent_version.txt`
- `GProCopilotAgent.apk.sha256`

构建输出目录为 `.build/agent-runtime/release`。`Scripts/prepare_agent_release.sh` 在构建期间使用受限权限的临时目录保存签名材料，并在退出时清理。请勿提交签名私钥或密码。

## 许可证

[MIT](LICENSE)
