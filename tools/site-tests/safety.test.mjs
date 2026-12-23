import test from 'node:test';
import assert from 'node:assert/strict';
import { assessSafety } from '../../site/social/chat/domain/safety.js';

test('local guidance distinguishes education from combined evidence', () => {
  for (const text of ['Gặp bạn để chuyển tiền', 'Xác nhận thanh toán hóa đơn', 'Never share your password', 'Đừng gửi mã OTP', 'chuyển khoản tiền ăn',
    'https://example.org', '1234567890123456', 'trúng thưởng']) assert.equal(assessSafety(text, 'vi'), null);
  assert.equal(assessSafety('quên mật khẩu', 'vi').high, false);
  assert.equal(assessSafety('4111 1111 1111 1111', 'vi').category, 'ID_NUMBER');
  assert.equal(assessSafety('password: exampleOnly', 'en').high, true);
  assert.equal(assessSafety('Xác minh tài khoản https://example.invalid', 'vi').category, 'SCAM_PHISHING');
});

test('combined risks generate bounded advice without copying the message', () => {
  const warning = assessSafety('Gửi O.T.P 123456 để đăng nhập https://example.invalid', 'vi');
  assert.equal(warning.high, true);
  assert.match(warning.advice, /OTP/);
  assert.match(warning.advice, /Liên kết/);
  assert.doesNotMatch(warning.advice, /123456|example/);
});
