package com.silencelee.agent;

import java.nio.charset.StandardCharsets;

/**
 * 只读 UDP IP 漂移发现协议（纯 Java 规格）。
 *
 * <p>请求与响应均为单个 JSON 对象，仅用于已配对设备定位 IP 变化：
 * 请求 {@code {"t":"discover","v":3,"deviceId":"<32位小写hex>"}}，
 * 响应 {@code {"t":"discover","v":3,"deviceId":"...","port":<PORT>}}。
 * 未配对或 deviceId 不匹配时必须静默丢弃，避免未知扫描器枚举设备。
 */
public final class LanDiscoverySpec {
    public static final int VERSION = 3;
    public static final int MAX_PACKET_BYTES = 512;
    public static final int DEVICE_ID_BYTES = 16;

    private LanDiscoverySpec() {
    }

    /** 已校验的发现请求；deviceId 保证为 32 位小写 hex。 */
    public static final class Request {
        public final String deviceId;

        Request(String deviceId) {
            this.deviceId = deviceId;
        }
    }

    /**
     * 严格解析发现请求；格式非法、字段类型不符或超长返回 null。
     * 只接受 t / v / deviceId 三个顶层字段，重复键与未知字段一律拒绝。
     */
    public static Request parseRequest(String json) {
        if (json == null) return null;
        if (json.getBytes(StandardCharsets.UTF_8).length > MAX_PACKET_BYTES) return null;
        Cursor cursor = new Cursor(json);
        cursor.skipWhitespace();
        if (!cursor.consume('{')) return null;
        cursor.skipWhitespace();
        if (cursor.consume('}')) return null;

        String t = null;
        String version = null;
        String deviceId = null;
        while (true) {
            cursor.skipWhitespace();
            String key = cursor.readString();
            if (key == null) return null;
            cursor.skipWhitespace();
            if (!cursor.consume(':')) return null;
            cursor.skipWhitespace();
            if ("t".equals(key)) {
                if (t != null) return null;
                t = cursor.readString();
                if (!"discover".equals(t)) return null;
            } else if ("v".equals(key)) {
                if (version != null) return null;
                version = cursor.readLiteral();
                if (!"3".equals(version)) return null;
            } else if ("deviceId".equals(key)) {
                if (deviceId != null) return null;
                deviceId = cursor.readString();
                if (!AgentAuth.isLowerHex(deviceId, DEVICE_ID_BYTES)) return null;
            } else {
                return null;
            }
            cursor.skipWhitespace();
            if (cursor.consume('}')) break;
            if (!cursor.consume(',')) return null;
        }
        if (!cursor.atEnd() || t == null || version == null || deviceId == null) return null;
        return new Request(deviceId);
    }

    /** 仅已配对且请求 deviceId 与本机 deviceId 常量时间相等时才允许回复。 */
    public static boolean shouldReply(boolean paired, String localDeviceId, Request request) {
        if (!paired || request == null || localDeviceId == null) return false;
        if (!AgentAuth.isLowerHex(localDeviceId, DEVICE_ID_BYTES)) return false;
        if (!AgentAuth.isLowerHex(request.deviceId, DEVICE_ID_BYTES)) return false;
        return AgentAuth.constantTimeEquals(
                request.deviceId.getBytes(StandardCharsets.UTF_8),
                localDeviceId.getBytes(StandardCharsets.UTF_8));
    }

    /** 构造固定字段顺序的发现响应 JSON。 */
    public static String responseJson(String deviceId, int port) {
        if (!AgentAuth.isLowerHex(deviceId, DEVICE_ID_BYTES)) {
            throw new IllegalArgumentException("invalid deviceId");
        }
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("invalid port");
        }
        return "{\"t\":\"discover\",\"v\":" + VERSION + ",\"deviceId\":\""
                + deviceId + "\",\"port\":" + port + "}";
    }

    private static final class Cursor {
        private final String text;
        private int index;

        Cursor(String text) {
            this.text = text;
        }

        boolean atEnd() {
            skipWhitespace();
            return index == text.length();
        }

        void skipWhitespace() {
            while (index < text.length()) {
                char c = text.charAt(index);
                if (c == ' ' || c == '\t' || c == '\r' || c == '\n') index++;
                else break;
            }
        }

        boolean consume(char expected) {
            if (index < text.length() && text.charAt(index) == expected) {
                index++;
                return true;
            }
            return false;
        }

        String readString() {
            if (!consume('"')) return null;
            StringBuilder out = new StringBuilder();
            while (index < text.length()) {
                char c = text.charAt(index++);
                if (c == '"') return out.toString();
                if (c < 0x20) return null;
                if (c != '\\') {
                    out.append(c);
                    continue;
                }
                if (index >= text.length()) return null;
                char escape = text.charAt(index++);
                switch (escape) {
                    case '"': out.append('"'); break;
                    case '\\': out.append('\\'); break;
                    case '/': out.append('/'); break;
                    case 'b': out.append('\b'); break;
                    case 'f': out.append('\f'); break;
                    case 'n': out.append('\n'); break;
                    case 'r': out.append('\r'); break;
                    case 't': out.append('\t'); break;
                    case 'u':
                        if (index + 4 > text.length()) return null;
                        try {
                            out.append((char) Integer.parseInt(
                                    text.substring(index, index + 4), 16));
                        } catch (NumberFormatException e) {
                            return null;
                        }
                        index += 4;
                        break;
                    default:
                        return null;
                }
            }
            return null;
        }

        String readLiteral() {
            int start = index;
            while (index < text.length()) {
                char c = text.charAt(index);
                if (c == ',' || c == '}' || c == ' ' || c == '\t'
                        || c == '\r' || c == '\n') {
                    break;
                }
                index++;
            }
            if (start == index) return null;
            return text.substring(start, index);
        }
    }
}
