#!/bin/bash
# 跑纯 Java 的设备端单元测试（协议 v3 握手、会话状态机、凭据存储、白名单、daemon）。
# 不依赖 Android SDK/JUnit。
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT

AGENT="$ROOT/src/com/silencelee/agent"
TEST="$ROOT/test/com/silencelee/agent"

javac --release 11 -d "$OUT" \
    "$AGENT/AgentAuth.java" \
    "$AGENT/JsonFields.java" \
    "$AGENT/PrivateFile.java" \
    "$AGENT/TokenStore.java" \
    "$AGENT/DeviceIdentity.java" \
    "$AGENT/LineTransport.java" \
    "$AGENT/SocketLineTransport.java" \
    "$AGENT/SessionRegistry.java" \
    "$AGENT/AgentSession.java" \
    "$AGENT/BacklightRampCurve.java" \
    "$AGENT/BacklightRampGate.java" \
    "$AGENT/UnmuteRestore.java" \
    "$AGENT/BootActionPolicy.java" \
    "$AGENT/LanKeepAliveSpec.java" \
    "$AGENT/LanDiscoverySpec.java" \
    "$AGENT/StateSubscriptionSpec.java" \
    "$AGENT/DesktopProbeCacheSpec.java" \
    "$AGENT/MtkDaemonRequestSpec.java" \
    "$TEST/BacklightRampGateTest.java" \
    "$TEST/UnmuteRestoreTest.java" \
    "$TEST/BootActionPolicyTest.java" \
    "$TEST/LanKeepAliveSpecTest.java" \
    "$TEST/LanDiscoverySpecTest.java" \
    "$TEST/StateSubscriptionSpecTest.java" \
    "$TEST/DesktopProbeCacheSpecTest.java" \
    "$TEST/MtkDaemonRequestSpecTest.java" \
    "$AGENT/JniWriteWhitelist.java" \
    "$AGENT/SoundEffectSpec.java" \
    "$AGENT/UsbCSpec.java" \
    "$AGENT/VideoSignalSpec.java" \
    "$AGENT/FrontSightRefreshSpec.java" \
    "$AGENT/PowerSleepSpec.java" \
    "$AGENT/AgentFeatureFlags.java" \
    "$TEST/SoundEffectSpecTest.java" \
    "$TEST/UsbCSpecTest.java" \
    "$TEST/VideoSignalSpecTest.java" \
    "$TEST/FrontSightRefreshSpecTest.java" \
    "$TEST/PowerSleepSpecTest.java" \
    "$TEST/AgentFeatureFlagsTest.java" \
    "$AGENT/mtk/MtkDaemonArgs.java" \
    "$AGENT/mtk/HostApkWatch.java" \
    "$AGENT/mtk/ColorfulLedSpec.java" \
    "$AGENT/mtk/SourceSwitchSpec.java" \
    "$TEST/mtk/ColorfulLedSpecTest.java" \
    "$TEST/mtk/HostApkWatchTest.java" \
    "$AGENT/mtk/ProcNetTcp.java" \
    "$TEST/AgentAuthTest.java" \
    "$TEST/JsonFieldsTest.java" \
    "$TEST/TokenStoreTest.java" \
    "$TEST/DeviceIdentityTest.java" \
    "$TEST/SessionRegistryTest.java" \
    "$TEST/FakeTransport.java" \
    "$TEST/AgentSessionTest.java" \
    "$TEST/BacklightRampCurveTest.java" \
    "$TEST/JniWriteWhitelistTest.java" \
    "$TEST/mtk/MtkDaemonArgsTest.java" \
    "$TEST/mtk/ProcNetTcpTest.java" \
    "$TEST/mtk/SourceSwitchSpecTest.java"

java -cp "$OUT" com.silencelee.agent.AgentAuthTest
java -cp "$OUT" com.silencelee.agent.JsonFieldsTest
java -cp "$OUT" com.silencelee.agent.TokenStoreTest
java -cp "$OUT" com.silencelee.agent.DeviceIdentityTest
java -cp "$OUT" com.silencelee.agent.SessionRegistryTest
java -cp "$OUT" com.silencelee.agent.AgentSessionTest
java -cp "$OUT" com.silencelee.agent.BacklightRampCurveTest
java -cp "$OUT" com.silencelee.agent.BacklightRampGateTest
java -cp "$OUT" com.silencelee.agent.UnmuteRestoreTest
java -cp "$OUT" com.silencelee.agent.BootActionPolicyTest
java -cp "$OUT" com.silencelee.agent.LanKeepAliveSpecTest
java -cp "$OUT" com.silencelee.agent.LanDiscoverySpecTest
java -cp "$OUT" com.silencelee.agent.StateSubscriptionSpecTest
java -cp "$OUT" com.silencelee.agent.DesktopProbeCacheSpecTest
java -cp "$OUT" com.silencelee.agent.MtkDaemonRequestSpecTest
java -cp "$OUT" com.silencelee.agent.JniWriteWhitelistTest
java -cp "$OUT" com.silencelee.agent.SoundEffectSpecTest
java -cp "$OUT" com.silencelee.agent.UsbCSpecTest
java -cp "$OUT" com.silencelee.agent.VideoSignalSpecTest
java -cp "$OUT" com.silencelee.agent.FrontSightRefreshSpecTest
java -cp "$OUT" com.silencelee.agent.PowerSleepSpecTest
java -cp "$OUT" com.silencelee.agent.AgentFeatureFlagsTest
java -cp "$OUT" com.silencelee.agent.mtk.MtkDaemonArgsTest
java -cp "$OUT" com.silencelee.agent.mtk.HostApkWatchTest
java -cp "$OUT" com.silencelee.agent.mtk.ProcNetTcpTest
java -cp "$OUT" com.silencelee.agent.mtk.ColorfulLedSpecTest
java -cp "$OUT" com.silencelee.agent.mtk.SourceSwitchSpecTest
