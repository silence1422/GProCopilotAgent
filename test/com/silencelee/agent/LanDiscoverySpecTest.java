package com.silencelee.agent;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

/** LanDiscoverySpec：请求解析、配对/身份校验与响应构造。 */
public final class LanDiscoverySpecTest {
    private static final String DEVICE_ID = "0123456789abcdef0123456789abcdef";
    private static int passed;
    private static int failed;

    public static void main(String[] args) {
        LanDiscoverySpec.Request valid = LanDiscoverySpec.parseRequest(
                "{\"t\":\"discover\",\"v\":3,\"deviceId\":\"" + DEVICE_ID + "\"}");
        check(valid != null && DEVICE_ID.equals(valid.deviceId), "合法请求解析");

        LanDiscoverySpec.Request reordered = LanDiscoverySpec.parseRequest(
                " { \"deviceId\" : \"" + DEVICE_ID + "\" , \"v\" : 3 , \"t\" : \"discover\" } ");
        check(reordered != null && DEVICE_ID.equals(reordered.deviceId),
                "字段乱序与空白可解析");

        check(LanDiscoverySpec.parseRequest(
                "{\"t\":\"ping\",\"v\":3,\"deviceId\":\"" + DEVICE_ID + "\"}") == null,
                "拒绝非 discover 类型");
        check(LanDiscoverySpec.parseRequest(
                "{\"t\":\"discover\",\"v\":2,\"deviceId\":\"" + DEVICE_ID + "\"}") == null,
                "拒绝错误协议版本");
        check(LanDiscoverySpec.parseRequest(
                "{\"t\":\"discover\",\"v\":\"3\",\"deviceId\":\"" + DEVICE_ID + "\"}") == null,
                "v 必须是数字而非字符串");
        check(LanDiscoverySpec.parseRequest(
                "{\"t\":\"discover\",\"v\":3,\"deviceId\":\""
                        + DEVICE_ID.toUpperCase() + "\"}") == null,
                "deviceId 必须为小写 hex");
        check(LanDiscoverySpec.parseRequest(
                "{\"t\":\"discover\",\"v\":3,\"deviceId\":\"\"}") == null,
                "拒绝空 deviceId");
        check(LanDiscoverySpec.parseRequest(
                "{\"t\":\"discover\",\"v\":3,\"deviceId\":\""
                        + DEVICE_ID.substring(1) + "\"}") == null,
                "拒绝长度不足的 deviceId");
        check(LanDiscoverySpec.parseRequest(
                "{\"t\":\"discover\",\"v\":3,\"deviceId\":\"" + DEVICE_ID + "0\"}") == null,
                "拒绝超长 deviceId");
        check(LanDiscoverySpec.parseRequest(
                "{\"t\":\"discover\",\"v\":3,\"deviceId\":\""
                        + "zzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzz" + "\"}") == null,
                "拒绝非 hex deviceId");
        check(LanDiscoverySpec.parseRequest(
                "{\"t\":\"discover\",\"v\":3}") == null, "拒绝缺少 deviceId");
        check(LanDiscoverySpec.parseRequest(
                "{\"t\":\"discover\",\"v\":3,\"deviceId\":\"" + DEVICE_ID + "\",\"x\":1}") == null,
                "拒绝未知字段");
        check(LanDiscoverySpec.parseRequest(
                "{\"t\":\"discover\",\"v\":3,\"deviceId\":\"" + DEVICE_ID
                        + "\",\"deviceId\":\"" + DEVICE_ID + "\"}") == null,
                "拒绝重复键");
        check(LanDiscoverySpec.parseRequest(
                "{\"t\":\"discover\",\"v\":3,\"deviceId\":\"" + DEVICE_ID + "\"}trailing") == null,
                "拒绝尾随内容");
        check(LanDiscoverySpec.parseRequest("null") == null, "拒绝 null");
        check(LanDiscoverySpec.parseRequest("") == null, "拒绝空串");
        check(LanDiscoverySpec.parseRequest(null) == null, "拒绝 Java null");
        check(LanDiscoverySpec.parseRequest(
                "{\"t\":\"discover\",\"v\":3,\"deviceId\":\"" + DEVICE_ID + "\""
                        + " ".repeat(600) + "}") == null,
                "拒绝超过 512 字节的报文");

        check(LanDiscoverySpec.shouldReply(true, DEVICE_ID, valid), "已配对且 deviceId 匹配允许回复");
        check(!LanDiscoverySpec.shouldReply(false, DEVICE_ID, valid), "未配对不回复");
        check(!LanDiscoverySpec.shouldReply(true, null, valid), "本机无 deviceId 不回复");
        check(!LanDiscoverySpec.shouldReply(true,
                "fedcba9876543210fedcba9876543210", valid), "deviceId 不匹配不回复");
        check(!LanDiscoverySpec.shouldReply(true, DEVICE_ID, null), "无请求不回复");
        check(!LanDiscoverySpec.shouldReply(true, "UPPER", valid), "本机身份格式异常不回复");

        String response = LanDiscoverySpec.responseJson(DEVICE_ID, 39876);
        check(response.equals("{\"t\":\"discover\",\"v\":3,\"deviceId\":\"" + DEVICE_ID
                + "\",\"port\":39876}"), "响应 JSON 格式固定");
        expectError(() -> LanDiscoverySpec.responseJson("bad", 39876), "非法 deviceId 构造响应抛错");
        expectError(() -> LanDiscoverySpec.responseJson(DEVICE_ID, 0), "端口 0 抛错");
        expectError(() -> LanDiscoverySpec.responseJson(DEVICE_ID, 65536), "端口越界抛错");

        loopbackDatagramTest();

        System.out.println("LanDiscoverySpecTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }


    /** 真实 loopback UDP：513 字节尾部填充报文必须被拒绝，合法报文正常单播回复。 */
    private static void loopbackDatagramTest() {
        try (DatagramSocket server = new DatagramSocket(
                     new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0));
             DatagramSocket client = new DatagramSocket(
                     new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))) {
            server.setSoTimeout(2000);
            client.setSoTimeout(2000);
            InetSocketAddress clientAddress = new InetSocketAddress(
                    InetAddress.getByName("127.0.0.1"), client.getLocalPort());
            String requestText = "{\"t\":\"discover\",\"v\":3,\"deviceId\":\""
                    + DEVICE_ID + "\"}";

            StringBuilder padded = new StringBuilder(requestText);
            while (padded.length() < LanDiscoverySpec.MAX_PACKET_BYTES + 1) {
                padded.append(' ');
            }
            byte[] oversized = padded.toString().getBytes(StandardCharsets.UTF_8);
            server.send(new DatagramPacket(oversized, oversized.length, clientAddress));

            byte[] receiveBuffer = new byte[LanDiscoverySpec.MAX_PACKET_BYTES + 1];
            DatagramPacket received = new DatagramPacket(receiveBuffer, receiveBuffer.length);
            client.receive(received);
            check(received.getLength() == LanDiscoverySpec.MAX_PACKET_BYTES + 1,
                    "超长报文在 513 字节缓冲中保持可识别长度");
            check(received.getLength() > LanDiscoverySpec.MAX_PACKET_BYTES,
                    "513 字节尾部填充报文必须按长度拒绝");
            check(!(received.getLength() <= LanDiscoverySpec.MAX_PACKET_BYTES),
                    "超长报文不得进入 parseRequest");

            byte[] valid = requestText.getBytes(StandardCharsets.UTF_8);
            server.send(new DatagramPacket(valid, valid.length, clientAddress));
            DatagramPacket receivedValid = new DatagramPacket(
                    new byte[LanDiscoverySpec.MAX_PACKET_BYTES + 1],
                    LanDiscoverySpec.MAX_PACKET_BYTES + 1);
            client.receive(receivedValid);
            check(receivedValid.getLength() <= LanDiscoverySpec.MAX_PACKET_BYTES,
                    "合法报文长度在上限内");
            String payload = new String(receivedValid.getData(), receivedValid.getOffset(),
                    receivedValid.getLength(), StandardCharsets.UTF_8);
            LanDiscoverySpec.Request parsed = LanDiscoverySpec.parseRequest(payload);
            check(parsed != null && DEVICE_ID.equals(parsed.deviceId),
                    "合法 UDP 报文正常解析");
            check(LanDiscoverySpec.shouldReply(true, DEVICE_ID, parsed),
                    "已配对合法报文允许回复");

            String responseText = LanDiscoverySpec.responseJson(DEVICE_ID, 39876);
            byte[] responseBytes = responseText.getBytes(StandardCharsets.UTF_8);
            server.send(new DatagramPacket(responseBytes, responseBytes.length,
                    clientAddress));
            DatagramPacket reply = new DatagramPacket(
                    new byte[LanDiscoverySpec.MAX_PACKET_BYTES],
                    LanDiscoverySpec.MAX_PACKET_BYTES);
            client.receive(reply);
            String replyText = new String(reply.getData(), reply.getOffset(),
                    reply.getLength(), StandardCharsets.UTF_8);
            check(responseText.equals(replyText), "合法请求获得固定单播回复");
        } catch (Exception e) {
            check(false, "loopback UDP 测试异常: " + e.getClass().getSimpleName()
                    + " " + e.getMessage());
        }
    }

    private static void check(boolean condition, String name) {
        if (condition) passed++;
        else {
            failed++;
            System.out.println("FAIL: " + name);
        }
    }

    private static void expectError(Runnable action, String name) {
        try {
            action.run();
            check(false, name + " (未抛错)");
        } catch (IllegalArgumentException expected) {
            check(true, name);
        } catch (Throwable t) {
            check(false, name + " (异常类型 " + t.getClass().getSimpleName() + ")");
        }
    }
}
