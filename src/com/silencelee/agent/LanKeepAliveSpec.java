package com.silencelee.agent;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * 亮屏空闲期定向反向 UDP 探测的纯 Java 规格。
 *
 * <p>仅记录成功鉴权的局域网 IPv4 客户端（最多 3 个，最近使用的排最前），
 * 过滤回环、未指定、非法地址与 IPv6 地址；用于在亮屏且无活跃连接时
 * 周期性向最近客户端发送 1 字节 UDP 单播包，维持 AP/ARP 可达性。
 */
public final class LanKeepAliveSpec {
    /** 最多保留的最近客户端 IPv4 数量。 */
    public static final int MAX_RECENT_CLIENTS = 3;
    /** 反向 UDP 探测目标端口（对端无需监听）。 */
    public static final int PROBE_PORT = 39881;
    /** 亮屏空闲期探测周期。 */
    public static final long PROBE_INTERVAL_MS = 40_000L;
    /** 探测异常 debug 日志的最小输出间隔。 */
    public static final long ERROR_LOG_MIN_INTERVAL_MS = 60_000L;

    private LanKeepAliveSpec() {
    }

    /** 严格解析并规范化单个 IPv4 地址；非法、回环或未指定地址返回 null。 */
    public static String normalizeIpv4(String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return null;
        String lower = trimmed.toLowerCase(java.util.Locale.ROOT);
        if (lower.startsWith("::ffff:")) {
            trimmed = trimmed.substring(7);
        } else if (lower.startsWith("0:0:0:0:0:ffff:")) {
            trimmed = trimmed.substring(15);
        }
        if (trimmed.length() > 15) return null;
        String[] parts = trimmed.split("\\.", -1);
        if (parts.length != 4) return null;
        int[] octets = new int[4];
        for (int i = 0; i < 4; i++) {
            String part = parts[i];
            if (part.isEmpty() || part.length() > 3) return null;
            for (int j = 0; j < part.length(); j++) {
                char c = part.charAt(j);
                if (c < '0' || c > '9') return null;
            }
            int value;
            try {
                value = Integer.parseInt(part);
            } catch (NumberFormatException e) {
                return null;
            }
            if (value < 0 || value > 255) return null;
            octets[i] = value;
        }
        if (octets[0] == 127) return null; // 回环 127.0.0.0/8
        if (octets[0] == 0 && octets[1] == 0 && octets[2] == 0 && octets[3] == 0) {
            return null; // 未指定地址
        }
        return octets[0] + "." + octets[1] + "." + octets[2] + "." + octets[3];
    }

    /** 将新鉴权客户端记为最近使用（LRU 置顶），过滤非法地址并限制最多 3 个。 */
    public static List<String> recordRecentClient(List<String> existing, String rawIp) {
        List<String> candidates = new ArrayList<>();
        if (rawIp != null) {
            candidates.add(rawIp);
        }
        if (existing != null) {
            candidates.addAll(existing);
        }
        return normalizeUniqueLimited(candidates);
    }

    /** 解析持久化的逗号分隔 IP 列表，过滤损坏/回环/重复项并截断到 3 个。 */
    public static List<String> parseStored(String stored) {
        if (stored == null || stored.trim().isEmpty()) {
            return Collections.emptyList();
        }
        return normalizeUniqueLimited(Arrays.asList(stored.split(",")));
    }

    /** 编码为 SharedPreferences 可持久化的逗号分隔字符串。 */
    public static String encode(List<String> ips) {
        if (ips == null || ips.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        List<String> result = normalizeUniqueLimited(ips);
        for (int i = 0; i < result.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(result.get(i));
        }
        return sb.toString();
    }

    /** 规范化、按首次出现去重并截断到 MAX_RECENT_CLIENTS，保持输入顺序。 */
    private static List<String> normalizeUniqueLimited(Iterable<String> raws) {
        List<String> result = new ArrayList<>();
        if (raws == null) {
            return Collections.unmodifiableList(result);
        }
        for (String raw : raws) {
            String valid = normalizeIpv4(raw);
            if (valid != null && !result.contains(valid)) {
                result.add(valid);
            }
            if (result.size() >= MAX_RECENT_CLIENTS) break;
        }
        return Collections.unmodifiableList(result);
    }

    /**
     * 是否应启动/保持周期探测：亮屏、当前无活跃连接、且存在最近客户端 IP。
     */
    public static boolean shouldProbe(boolean screenOn,
                                      int activeConnections,
                                      int recentClientCount) {
        return screenOn && activeConnections == 0 && recentClientCount > 0;
    }
}
