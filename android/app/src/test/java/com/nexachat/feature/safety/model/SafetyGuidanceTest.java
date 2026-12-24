package com.nexachat.feature.safety.model;

import org.junit.Test;
import static org.junit.Assert.*;
public class SafetyGuidanceTest {
    @Test public void distinguishesRiskFromConversation() {
        assertNull(SafetyGuidance.retrieve("Chuyển tiền ăn hôm qua", true, null));
        assertNull(SafetyGuidance.retrieve("Gặp bạn để chuyển tiền", true, null));
        assertNull(SafetyGuidance.retrieve("Xác nhận thanh toán hóa đơn", true, null));
        assertNull(SafetyGuidance.retrieve("Không gửi mã OTP", true, null));
        assertNull(SafetyGuidance.retrieve("Never share a password", false, null));
        assertFalse(SafetyGuidance.retrieve("quên mật khẩu", true, null).high());
        assertTrue(SafetyGuidance.retrieve("Chuyển khoản gấp để nhận quà", true, null).high());
        assertTrue(SafetyGuidance.retrieve("4111 1111 1111 1111", false, null).high());
        assertNull(SafetyGuidance.retrieve(null, true, null));
    }

    @Test public void warningsStayLocalisedAndNeverEchoContent() {
        var result = SafetyGuidance.retrieve("Gửi O.T.P 123456 để đăng nhập https://example.invalid", true, null);
        assertTrue(result.advice().contains("OTP"));
        assertTrue(result.advice().contains("Liên kết"));
        assertFalse(result.advice().contains("123456"));
        assertTrue(SafetyGuidance.retrieve("Gửi ảnh CCCD", false, null).advice().contains("identity"));
    }
}
