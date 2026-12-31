package com.silencelee.agent;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** LanKeepAliveSpec：LRU、IP 过滤与亮屏/连接触发判定。 */
public final class LanKeepAliveSpecTest {
    private static int passed;
    private static int failed;

    public static void main(String[] args) {
        // 非法 / 回环地址过滤
        check(LanKeepAliveSpec.normalizeIpv4("192.168.36.241").equals("192.168.36.241"),
                "正常局域网 IPv4");
        check("192.168.36.241".equals(LanKeepAliveSpec.normalizeIpv4(" 192.168.36.241 ")),
                "允许首尾空白");
        check("192.168.36.241".equals(LanKeepAliveSpec.normalizeIpv4("::ffff:192.168.36.241")),
                "剥离 IPv4-mapped IPv6 小写前缀");
        check("192.168.36.241".equals(LanKeepAliveSpec.normalizeIpv4("::FFFF:192.168.36.241")),
                "剥离 IPv4-mapped IPv6 大写前缀");
        check("192.168.36.241".equals(
                        LanKeepAliveSpec.normalizeIpv4("0:0:0:0:0:ffff:192.168.36.241")),
                "剥离 IPv4-mapped IPv6 展开前缀");
        check(LanKeepAliveSpec.normalizeIpv4("::ffff:127.0.0.1") == null,
                "过滤映射回环 ::ffff:127.0.0.1");
        check(LanKeepAliveSpec.normalizeIpv4("::ffff:0.0.0.0") == null,
                "过滤映射未指定地址");
        check(LanKeepAliveSpec.normalizeIpv4("::ffff:999.1.1.1") == null,
                "过滤映射非法 IPv4");
        check(LanKeepAliveSpec.normalizeIpv4("127.0.0.1") == null, "过滤回环 127.0.0.1");
        check(LanKeepAliveSpec.normalizeIpv4("127.1.2.3") == null, "过滤整个 127/8");
        check(LanKeepAliveSpec.normalizeIpv4("::1") == null, "过滤 IPv6 回环");
        check(LanKeepAliveSpec.normalizeIpv4("0.0.0.0") == null, "过滤未指定地址");
        check(LanKeepAliveSpec.normalizeIpv4(null) == null, "null 过滤");
        check(LanKeepAliveSpec.normalizeIpv4("") == null, "空串过滤");
        check(LanKeepAliveSpec.normalizeIpv4("999.1.1.1") == null, "越界过滤");
        check(LanKeepAliveSpec.normalizeIpv4("1.2.3") == null, "段数不足过滤");
        check(LanKeepAliveSpec.normalizeIpv4("1.2.3.4.5") == null, "段数过多过滤");
        check(LanKeepAliveSpec.normalizeIpv4("1.2.3.a") == null, "非数字过滤");
        check(LanKeepAliveSpec.normalizeIpv4("1.2.3.4x") == null, "尾随字符过滤");
        check(LanKeepAliveSpec.normalizeIpv4("192.168.1.256") == null, "单段越界过滤");

        // LRU 淘汰与置顶
        List<String> recent = new ArrayList<>();
        recent = LanKeepAliveSpec.recordRecentClient(recent, "192.168.36.10");
        recent = LanKeepAliveSpec.recordRecentClient(recent, "192.168.36.20");
        recent = LanKeepAliveSpec.recordRecentClient(recent, "192.168.36.30");
        check(recent.equals(Arrays.asList("192.168.36.30", "192.168.36.20", "192.168.36.10")),
                "新客户端置顶");
        recent = LanKeepAliveSpec.recordRecentClient(recent, "192.168.36.40");
        check(recent.equals(Arrays.asList("192.168.36.40", "192.168.36.30", "192.168.36.20")),
                "超过 3 个淘汰最久未用");
        recent = LanKeepAliveSpec.recordRecentClient(recent, "192.168.36.20");
        check(recent.equals(Arrays.asList("192.168.36.20", "192.168.36.40", "192.168.36.30")),
                "重复客户端刷新置顶");
        recent = LanKeepAliveSpec.recordRecentClient(recent, "127.0.0.1");
        check(recent.equals(Arrays.asList("192.168.36.20", "192.168.36.40", "192.168.36.30")),
                "回环地址不污染列表");
        recent = LanKeepAliveSpec.recordRecentClient(recent, "not-an-ip");
        check(recent.size() == 3, "非法地址不改变列表长度");

        // 持久化编解码与损坏数据过滤
        String encoded = LanKeepAliveSpec.encode(Arrays.asList(
                "192.168.36.30", "127.0.0.1", "192.168.36.10", "192.168.36.20", "192.168.36.40"));
        check("192.168.36.30,192.168.36.10,192.168.36.20".equals(encoded),
                "编码过滤回环并截断到 3 个");
        List<String> parsed = LanKeepAliveSpec.parseStored(
                "bad, 192.168.36.30,127.0.0.1,192.168.36.30,192.168.36.10,192.168.36.20,192.168.36.40");
        check(parsed.equals(Arrays.asList("192.168.36.30", "192.168.36.10", "192.168.36.20")),
                "解析损坏存储去重截断");
        check(LanKeepAliveSpec.parseStored("").isEmpty(), "空存储解析为空列表");
        check(LanKeepAliveSpec.parseStored(null).isEmpty(), "null 存储解析为空列表");
        check(LanKeepAliveSpec.encode(null).isEmpty(), "null 编码为空串");

        // 触发判定
        check(LanKeepAliveSpec.shouldProbe(true, 0, 1), "亮屏空闲且有记录应探测");
        check(!LanKeepAliveSpec.shouldProbe(false, 0, 1), "熄屏不应探测");
        check(!LanKeepAliveSpec.shouldProbe(true, 1, 1), "有活跃连接不应探测");
        check(!LanKeepAliveSpec.shouldProbe(true, 0, 0), "无记录不应探测");
        check(!LanKeepAliveSpec.shouldProbe(true, 2, 2), "多个活跃连接不应探测");
        check(!LanKeepAliveSpec.shouldProbe(false, 0, 0), "熄屏且无记录不应探测");
        check(LanKeepAliveSpec.PROBE_PORT == 39881, "探测端口 39881");
        check(LanKeepAliveSpec.PROBE_INTERVAL_MS == 40_000L, "探测周期 40 秒");
        check(LanKeepAliveSpec.MAX_RECENT_CLIENTS == 3, "最多 3 个最近客户端");

        System.out.println("LanKeepAliveSpecTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }

    private static void check(boolean condition, String name) {
        if (condition) {
            passed++;
        } else {
            failed++;
            System.out.println("FAIL: " + name);
        }
    }
}
