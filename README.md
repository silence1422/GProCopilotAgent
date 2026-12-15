# GProCopilotAgent

REDMI G Pro 27U 2026 显示器端原生 Android 控制守护进程，配合 [silence1422/GProCopilot](https://github.com/silence1422/GProCopilot) 使用。

## 本地测试与构建

依赖 JDK 17（单元测试不需要 Android SDK）。构建另需 Android SDK 的 `platforms;android-34`、`build-tools;34.0.0` 和 `cmdline-tools;latest`；可通过 `ANDROID_HOME` 指定 SDK。

```bash
./test.sh
./build.sh --variant debug
```

Debug APK 输出到 `build/debug/GProCopilotAgent.apk`，包名为 `com.silencelee.agent.debug`，不会替代正式版。可进一步校验包名、签名及源码版本：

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

构建输出目录为 `.build/agent-runtime/release`。请勿提交签名私钥或密码。

## 许可证

[MIT](LICENSE)
