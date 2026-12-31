package com.silencelee.agent;

/**
 * UsbCSpec 的纯 Java 测试。
 */
public final class UsbCSpecTest {
    private static int passed;
    private static int failed;

    public static void main(String[] args) {
        check(UsbCSpec.isValidType(3), "type 3 (视频画质优先)");
        check(UsbCSpec.isValidType(4), "type 4 (外设数据优先)");
        check(!UsbCSpec.isValidType(0), "type 0 invalid");
        check(!UsbCSpec.isValidType(5), "type 5 invalid");
        check(!UsbCSpec.isValidType(-1), "type -1 invalid");

        check(UsbCSpec.isValidPower(5), "power 5 (90W)");
        check(UsbCSpec.isValidPower(6), "power 6 (65W)");
        check(UsbCSpec.isValidPower(7), "power 7 (仅数据传输)");
        check(!UsbCSpec.isValidPower(3), "power 3 invalid");
        check(!UsbCSpec.isValidPower(8), "power 8 invalid");

        check("current_usb_c_type".equals(UsbCSpec.keyForType()), "type settings key");
        check("current_usb_power_supply".equals(UsbCSpec.keyForPower()), "power settings key");
        check(UsbCSpec.HAL_SUCCESS == 1, "HAL success code");

        check(UsbCSpec.hasValue(true, false), "字段存在且非 null 视为有效");
        check(!UsbCSpec.hasValue(true, true), "字段为 JSON null 视为缺失");
        check(!UsbCSpec.hasValue(false, false), "字段缺失视为缺失");
        UsbCSpec.requireSingleField(false, false);
        UsbCSpec.requireSingleField(true, false);
        UsbCSpec.requireSingleField(false, true);
        check(true, "单字段/空字段校验不抛错");
        try {
            UsbCSpec.requireSingleField(true, true);
            check(false, "双字段同传应抛异常");
        } catch (IllegalArgumentException e) {
            check("usbCSet accepts only one field per request".equals(e.getMessage()),
                    "双字段同传错误文案");
        }

        if (failed > 0) {
            throw new AssertionError(failed + " test(s) failed, " + passed + " passed");
        }
        System.out.println("OK: " + passed + " USB-C spec tests passed");
    }

    private static void check(boolean condition, String message) {
        if (condition) {
            passed++;
        } else {
            failed++;
            System.err.println("FAIL: " + message);
        }
    }
}
