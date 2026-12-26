import { resolveCopy } from './i18n/registry.js';
import { SocialApiError } from './social-client.js';

const utf8Encoder = new TextEncoder();

const AUTH_TEXT = {
  vi: {
    accountAccess: 'Tài khoản NexaChat',
    authTabs: 'Đăng nhập và đăng ký',
    methodTabs: 'Cách đăng ký',
    tabLogin: 'Đăng nhập',
    tabRegister: 'Đăng ký',
    signinTitle: 'Đăng nhập NexaChat',
    registerTitle: 'Tạo tài khoản NexaChat',
    resetTitle: 'Khôi phục mật khẩu',
    methodEmail: 'Email (Mã OTP)',
    methodPhone: 'Số điện thoại',
    displayName: 'Tên hiển thị',
    displayNamePlaceholder: 'Ví dụ: Minh Anh',
    email: 'Địa chỉ email',
    emailPlaceholder: 'ban@example.com',
    phone: 'Số điện thoại',
    phonePlaceholder: '0912 345 678',
    phoneHint: 'Dùng số Việt Nam (09...) hoặc định dạng quốc tế (+84...).',
    phoneNoSmsHint: 'NexaChat chưa hỗ trợ gửi mã SMS. Sau khi tạo tài khoản bằng số điện thoại, hãy thêm và xác minh email trong Tài khoản để có thể khôi phục mật khẩu hoặc xóa tài khoản trên web khi mất thiết bị.',
    password: 'Mật khẩu',
    newPassword: 'Mật khẩu mới',
    confirmPassword: 'Nhập lại mật khẩu',
    passwordPlaceholder: 'Ít nhất 8 ký tự',
    passwordRule: 'Tối thiểu 8 ký tự; tối đa 72 byte (dấu tiếng Việt dùng 2-3 byte mỗi ký tự).',
    showPassword: 'Hiện mật khẩu',
    hidePassword: 'Ẩn mật khẩu',
    forgotLink: 'Quên mật khẩu?',
    backToLogin: 'Quay lại đăng nhập',
    sendCode: 'Gửi mã xác minh',
    sendingCode: 'Đang gửi mã…',
    codeSentTitle: 'Mã 6 số đã được gửi tới {email}',
    otpLabel: 'Mã xác minh (OTP)',
    otpPlaceholder: 'Nhập mã 6 số',
    verifyAndRegister: 'Xác nhận và tạo tài khoản',
    creatingAccount: 'Đang tạo tài khoản…',
    resendCode: 'Gửi lại mã',
    resendCooldown: 'Gửi lại sau {seconds}s',
    changeEmail: 'Đổi email',
    createAccountPhone: 'Tạo tài khoản',
    switchToPhoneFallback: 'Đăng ký bằng số điện thoại',
    sendResetCode: 'Gửi mã khôi phục',
    resetNeutralSent: 'Nếu tài khoản có email đã xác minh, mã khôi phục đã được gửi tới email đó (không gửi SMS).',
    resetIdentifierLabel: 'Email đã xác minh hoặc số điện thoại',
    resetNoSmsHint: 'Mã khôi phục 6 số chỉ được gửi tới email đã xác minh (chưa hỗ trợ gửi SMS).',
    resetConfirmBtn: 'Đặt lại mật khẩu',
    resetting: 'Đang cập nhật…',
    resetSuccess: 'Đã đặt lại mật khẩu. Hãy đăng nhập bằng mật khẩu mới.',
    changeAccount: 'Đổi tài khoản',
    errNameRequired: 'Nhập tên hiển thị từ 1 đến 60 ký tự.',
    errEmailRequired: 'Nhập địa chỉ email hợp lệ.',
    errPhoneRequired: 'Nhập số điện thoại hợp lệ.',
    errPasswordLength: 'Mật khẩu cần tối thiểu 8 ký tự và tối đa 72 byte (dấu tiếng Việt dùng 2-3 byte mỗi ký tự).',
    errPasswordMismatch: 'Mật khẩu nhập lại chưa khớp.',
    errCodeRequired: 'Nhập mã xác minh.',
    errIdentifierRequired: 'Nhập email đã xác minh hoặc số điện thoại.',
    errEmailInUse: 'Email này đã được đăng ký. Hãy đăng nhập hoặc khôi phục mật khẩu.',
    errPhoneExists: 'Số điện thoại này đã được đăng ký. Hãy đăng nhập hoặc khôi phục mật khẩu.',
    errInvalidCode: 'Mã xác minh không đúng hoặc đã hết hạn.',
    errMailUnavailable: 'Dịch vụ gửi email đang tạm gián đoạn. Bạn có thể đăng ký bằng số điện thoại.',
    errResetMailUnavailable: 'Chưa gửi được mã khôi phục qua email. Hãy thử lại sau.',
    errRateLimited: 'Bạn thao tác quá nhanh. Vui lòng thử lại sau {seconds} giây.',
    errSignInLocked: 'Tài khoản tạm khóa đăng nhập do thử sai nhiều lần. Vui lòng thử lại sau.',
    errSuspended: 'Tài khoản này đang bị tạm khóa.',
    errWrongPassword: 'Mật khẩu chưa đúng. Hãy kiểm tra rồi thử lại.',
    errGoogleLastMethod: 'Không thể bỏ phương thức đăng nhập duy nhất.',
    errValidation: 'Thông tin chưa hợp lệ. Kiểm tra lại các trường bên trên.',
    errGeneric: 'Không hoàn tất được yêu cầu. Kiểm tra kết nối rồi thử lại.',
    codeResent: 'Đã gửi lại mã xác minh mới.',
    orDivider: 'hoặc',
    continueWithGoogle: 'Tiếp tục với Google',
    googleSigningIn: 'Đang kết nối Google…',
    googleCancelAction: 'Hủy đăng nhập',
    errGoogleNotConfigured: 'Chưa hỗ trợ đăng nhập bằng Google trên web. Hãy dùng số điện thoại hoặc email.',
    errGoogleUnavailable: 'Hiện chưa đăng nhập được bằng Google. Hãy dùng số điện thoại hoặc email.',
    errGoogleFailed: 'Chưa đăng nhập được bằng Google. Hãy thử lại hoặc dùng số điện thoại hay email.',
    errGoogleEmailInUse: 'Email Google này đã được dùng bởi tài khoản NexaChat khác. Hãy đăng nhập và liên kết Google trong Cài đặt.',
    errGoogleAlreadyLinked: 'Tài khoản Google này đã liên kết với tài khoản NexaChat khác.',
    errGoogleNotLinked: 'Tài khoản Google này chưa được liên kết với tài khoản NexaChat nào.',
    errGooglePasswordRequired: 'Nhập mật khẩu hiện tại để xác nhận.',
    errGoogleCancelled: 'Đã hủy đăng nhập Google.',
    errGooglePopupBlocked: 'Trình duyệt đang chặn cửa sổ bật lên. Hãy cho phép popup rồi thử lại.',
  },
  en: {
    accountAccess: 'NexaChat account',
    authTabs: 'Sign in and registration',
    methodTabs: 'Registration method',
    tabLogin: 'Sign in',
    tabRegister: 'Create account',
    signinTitle: 'Sign in to NexaChat',
    registerTitle: 'Create NexaChat account',
    resetTitle: 'Reset password',
    methodEmail: 'Email (OTP code)',
    methodPhone: 'Phone number',
    displayName: 'Display name',
    displayNamePlaceholder: 'e.g. Minh Anh',
    email: 'Email address',
    emailPlaceholder: 'you@example.com',
    phone: 'Phone number',
    phonePlaceholder: '0912 345 678',
    phoneHint: 'Use a local number (09...) or international format (+84...).',
    phoneNoSmsHint: 'NexaChat does not send SMS codes yet. After creating an account with a phone number, add and verify an email in Account settings so you can reset your password or delete your account on the web if you lose your device.',
    password: 'Password',
    newPassword: 'New password',
    confirmPassword: 'Confirm password',
    passwordPlaceholder: 'At least 8 characters',
    passwordRule: 'At least 8 characters; maximum 72 bytes (Vietnamese diacritics use 2-3 bytes each).',
    showPassword: 'Show password',
    hidePassword: 'Hide password',
    forgotLink: 'Forgot password?',
    backToLogin: 'Back to sign in',
    sendCode: 'Send verification code',
    sendingCode: 'Sending code…',
    codeSentTitle: 'A 6-digit code was sent to {email}',
    otpLabel: 'Verification code (OTP)',
    otpPlaceholder: 'Enter 6-digit code',
    verifyAndRegister: 'Verify and create account',
    creatingAccount: 'Creating account…',
    resendCode: 'Resend code',
    resendCooldown: 'Resend in {seconds}s',
    changeEmail: 'Change email',
    createAccountPhone: 'Create account',
    switchToPhoneFallback: 'Register with phone number instead',
    sendResetCode: 'Send recovery code',
    resetNeutralSent: 'If this account has a verified email, a recovery code was sent to that email (no SMS is sent).',
    resetIdentifierLabel: 'Verified email or phone number',
    resetNoSmsHint: 'The 6-digit recovery code is only sent to a verified email address (SMS is not supported yet).',
    resetConfirmBtn: 'Reset password',
    resetting: 'Updating…',
    resetSuccess: 'Password updated. Sign in with your new password.',
    changeAccount: 'Change account',
    errNameRequired: 'Enter a display name between 1 and 60 characters.',
    errEmailRequired: 'Enter a valid email address.',
    errPhoneRequired: 'Enter a valid phone number.',
    errPasswordLength: 'Password must be at least 8 characters and at most 72 bytes (Vietnamese diacritics use 2-3 bytes each).',
    errPasswordMismatch: 'Passwords do not match.',
    errCodeRequired: 'Enter the verification code.',
    errIdentifierRequired: 'Enter your verified email or phone number.',
    errEmailInUse: 'This email is already registered. Sign in or reset your password.',
    errPhoneExists: 'This phone number is already registered. Sign in or reset your password.',
    errInvalidCode: 'The verification code is invalid or expired.',
    errMailUnavailable: 'Email delivery is temporarily unavailable. You can register with a phone number.',
    errResetMailUnavailable: 'Could not send the recovery code by email. Try again later.',
    errRateLimited: 'Too many requests. Try again in {seconds} seconds.',
    errSignInLocked: 'Sign-in is temporarily locked after too many attempts. Try again later.',
    errSuspended: 'This account is suspended.',
    errWrongPassword: 'Incorrect password. Check it and try again.',
    errGoogleLastMethod: 'The last sign-in method cannot be removed.',
    errValidation: 'Check the information you entered and try again.',
    errGeneric: 'Could not complete the request. Check your connection and try again.',
    codeResent: 'Sent a fresh verification code.',
    orDivider: 'or',
    continueWithGoogle: 'Continue with Google',
    googleSigningIn: 'Connecting to Google…',
    googleCancelAction: 'Cancel sign-in',
    errGoogleNotConfigured: 'Google sign-in is unavailable on the web. Sign in with your phone number or email.',
    errGoogleUnavailable: 'Google sign-in is currently unavailable. Sign in with your phone number or email.',
    errGoogleFailed: 'Could not sign in with Google. Try again or use your phone number or email.',
    errGoogleEmailInUse: 'This Google email belongs to another NexaChat account. Sign in there to link Google.',
    errGoogleAlreadyLinked: 'This Google account is already linked to another NexaChat account.',
    errGoogleNotLinked: 'This Google account is not linked to a NexaChat account yet.',
    errGooglePasswordRequired: 'Enter your current password to confirm.',
    errGoogleCancelled: 'Google sign-in was cancelled.',
    errGooglePopupBlocked: 'Popup was blocked by the browser. Allow popups and try again.',
  },
};

function fitsPasswordPolicy(password) {
  if (typeof password !== 'string' || password.includes('\0')) {
    return false;
  }
  const trimmedBytes = utf8Encoder.encode(password).length;
  return password.length >= 8 && trimmedBytes <= 72;
}

function isLikelyEmail(value) {
  return /^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(String(value || '').trim());
}

export function formatAuthCopy(language, key, values = {}) {
  const dict = resolveCopy(AUTH_TEXT, language, 'auth');
  let output = dict?.[key] ?? AUTH_TEXT.en[key] ?? AUTH_TEXT.vi[key];
  if (typeof output !== 'string') return null;
  for (const [name, value] of Object.entries(values)) {
    output = output.replaceAll(`{${name}}`, String(value));
  }
  return output;
}

export function authRetryAfterSeconds(error) {
  const seconds = Math.ceil(Number(error?.payload?.error?.details?.retryAfterSeconds));
  return Number.isSafeInteger(seconds) && seconds > 0 ? seconds : null;
}

export function extractAuthApiError(error) {
  if (!(error instanceof SocialApiError) || !error.payload || !error.payload.error) {
    return { key: 'errGeneric', values: {}, code: null };
  }
  const err = error.payload.error;
  const code = err.code || null;
  switch (code) {
    case 'EMAIL_ALREADY_IN_USE':
      return { key: 'errEmailInUse', values: {}, code };
    case 'PHONE_EXISTS':
      return { key: 'errPhoneExists', values: {}, code };
    case 'INVALID_OR_EXPIRED_CODE':
      return { key: 'errInvalidCode', values: {}, code };
    case 'MAIL_UNAVAILABLE':
      return { key: 'errMailUnavailable', values: {}, code };
    case 'RATE_LIMITED':
      return { key: 'errRateLimited', values: { seconds: authRetryAfterSeconds(error) ?? 60 }, code };
    case 'SIGN_IN_LOCKED':
      return { key: 'errSignInLocked', values: {}, code };
    case 'ACCOUNT_SUSPENDED':
      return { key: 'errSuspended', values: {}, code };
    case 'GOOGLE_SIGN_IN_FAILED':
      return { key: 'errGoogleFailed', values: {}, code };
    case 'GOOGLE_EMAIL_IN_USE':
      return { key: 'errGoogleEmailInUse', values: {}, code };
    case 'GOOGLE_ALREADY_LINKED':
    case 'GOOGLE_ACCOUNT_ALREADY_LINKED':
      return { key: 'errGoogleAlreadyLinked', values: {}, code };
    case 'GOOGLE_ACCOUNT_NOT_LINKED':
      return { key: 'errGoogleNotLinked', values: {}, code };
    case 'NO_PASSWORD_SET':
    case 'PASSWORD_REQUIRED':
      return { key: 'errGooglePasswordRequired', values: {}, code };
    case 'LAST_SIGN_IN_METHOD':
      return { key: 'errGoogleLastMethod', values: {}, code };
    case 'WRONG_PASSWORD':
    case 'INVALID_CREDENTIALS':
      return { key: 'errWrongPassword', values: {}, code };
    case 'NOT_FOUND':
      return { key: 'errGeneric', values: {}, code };
    case 'VALIDATION_FAILED':
      return { key: 'errValidation', values: {}, code };
    default:
      return { key: 'errGeneric', values: {}, code };
  }
}

const GOOGLE_OAUTH_URL = 'https://accounts.google.com/o/oauth2/v2/auth';
const GOOGLE_OAUTH_ENDPOINT = new URL(GOOGLE_OAUTH_URL);

export function readGoogleWebClientId(doc) {
  const meta = typeof doc?.querySelector === 'function'
    ? doc.querySelector('meta[name="nexachat-google-web-client-id"]')
    : null;
  return String(meta?.getAttribute?.('content') || meta?.content || '').trim();
}

function googleCallback(hash) {
  if (!hash?.startsWith('#')) return null;
  const params = new URLSearchParams(hash.slice(1));
  if (!params.has('id_token') && !params.has('error')) return null;
  return {
    state: params.get('state') || '',
    idToken: params.get('id_token') || '',
    error: params.get('error') || '',
  };
}

function clearGoogleFragment(win) {
  win.history?.replaceState?.(null, '', `${win.location.pathname || '/social/'}${win.location.search || ''}`);
}

export async function acquireGoogleOidcToken({
  document: doc,
  window: win = globalThis.window,
  nonce,
  clientId: overrideClientId,
  customAcquirer,
  signal,
}) {
  if (typeof customAcquirer === 'function') {
    return customAcquirer(nonce);
  }
  const clientId = String(overrideClientId || '').trim() || readGoogleWebClientId(doc);
  if (!clientId) {
    throw new Error('GOOGLE_NOT_CONFIGURED');
  }
  if (!win || !win.location?.origin) {
    throw new Error('GOOGLE_UNAVAILABLE');
  }
  const redirectUri = `${win.location.origin}/social/`;
  if (typeof win.nexachatDesktop?.acquireGoogleOidcToken === 'function') {
    return win.nexachatDesktop.acquireGoogleOidcToken({ clientId, nonce, redirectUri });
  }
  if (typeof win.open !== 'function') {
    throw new Error('GOOGLE_UNAVAILABLE');
  }
  if (typeof globalThis.crypto?.getRandomValues !== 'function') {
    throw new Error('GOOGLE_UNAVAILABLE');
  }
  const stateBytes = new Uint8Array(16);
  globalThis.crypto.getRandomValues(stateBytes);
  const state = Array.from(stateBytes, (b) => b.toString(16).padStart(2, '0')).join('');
  const url = new URL(GOOGLE_OAUTH_URL);
  url.searchParams.set('client_id', clientId);
  url.searchParams.set('redirect_uri', redirectUri);
  url.searchParams.set('response_type', 'id_token');
  url.searchParams.set('scope', 'openid email profile');
  url.searchParams.set('nonce', nonce);
  url.searchParams.set('state', state);
  url.searchParams.set('prompt', 'select_account');

  const popup = win.open(url.toString(), '_blank', 'width=500,height=620,menubar=no,toolbar=no');
  if (!popup) {
    throw new Error('GOOGLE_POPUP_BLOCKED');
  }
  return new Promise((resolve, reject) => {
    let settled = false;
    let pollTimer = null;
    let timeoutTimer = null;
    const finish = (data) => {
      if (settled) return;
      settled = true;
      win.removeEventListener('message', onMessage);
      signal?.removeEventListener('abort', cancel);
      if (pollTimer) clearInterval(pollTimer);
      if (timeoutTimer) clearTimeout(timeoutTimer);
      try { popup.close?.(); } catch { /* The provider may have detached the window. */ }
      if (!data?.error && typeof data?.idToken === 'string' && data.idToken) {
        resolve(data.idToken);
      } else {
        reject(new Error('GOOGLE_CANCELLED'));
      }
    };
    const cancel = () => finish(null);
    const onMessage = (event) => {
      if (event.origin !== win.location.origin || event.source !== popup
          || event.data?.type !== 'nexachat-google-oidc' || event.data.state !== state) {
        return;
      }
      finish(event.data);
    };
    win.addEventListener('message', onMessage);
    if (signal?.aborted) return cancel();
    signal?.addEventListener('abort', cancel, { once: true });
    pollTimer = setInterval(() => {
      if (settled) return;
      if (popup.closed) return cancel();
      // The callback can arrive before the popup finishes loading the Social bundle.
      // Accept only this window's own redirect and the pending, single-use state.
      try {
        const location = popup.location;
        if (location.origin !== win.location.origin || location.pathname !== '/social/') return;
        const data = googleCallback(location.hash);
        if (!data || data.state !== state) return;
        clearGoogleFragment(popup);
        finish(data);
      } catch {
        // The browser denies access while the user is still at Google.
      }
    }, 400);
    timeoutTimer = setTimeout(cancel, 120000);
  });
}

const DESKTOP_START_HASH_PREFIX = '#nexachat-desktop-oauth=';
const DESKTOP_PENDING_STATE_KEY = 'nexachat.desktopOauthPendingState';

function desktopStatePort(state) {
  const match = /^desk\.([0-9]{4,5})\.([0-9a-f]{32})\.([0-9a-f]{32})$/.exec(state || '');
  if (!match) return null;
  const port = Number(match[1]);
  return Number.isInteger(port) && port >= 1024 && port <= 65535 ? port : null;
}

function decodeBase64UrlUtf8(value) {
  if (typeof globalThis.atob !== 'function') return null;
  const normalized = String(value || '').replace(/-/g, '+').replace(/_/g, '/');
  const binary = globalThis.atob(normalized + '='.repeat((4 - (normalized.length % 4)) % 4));
  const bytes = Uint8Array.from(binary, (ch) => ch.charCodeAt(0));
  return new TextDecoder().decode(bytes);
}

/**
 * Desktop opens the system browser on this start URL first. The page records the
 * pending flow state in that tab's sessionStorage and immediately replaces itself
 * with Google's authorization URL; the callback page relays to loopback only when
 * the pending state matches, then clears it.
 */
function startDesktopGoogleOAuth(win) {
  try {
    const hash = win?.location?.hash;
    if (typeof hash !== 'string' || !hash.startsWith(DESKTOP_START_HASH_PREFIX)) return false;
    if (!win?.location?.origin || typeof win.location?.replace !== 'function') return false;
    const raw = decodeBase64UrlUtf8(hash.slice(DESKTOP_START_HASH_PREFIX.length));
    if (!raw) return false;
    const googleUrl = new URL(raw);
    if (googleUrl.protocol !== GOOGLE_OAUTH_ENDPOINT.protocol
        || googleUrl.origin !== GOOGLE_OAUTH_ENDPOINT.origin
        || googleUrl.pathname !== GOOGLE_OAUTH_ENDPOINT.pathname) {
      return false;
    }
    const state = googleUrl.searchParams.get('state') || '';
    if (desktopStatePort(state) === null) return false;
    if (googleUrl.searchParams.get('redirect_uri') !== `${win.location.origin}/social/`) return false;
    const storage = win.sessionStorage;
    if (!storage || typeof storage.setItem !== 'function') return false;
    storage.setItem(DESKTOP_PENDING_STATE_KEY, state);
    win.location.replace(googleUrl.toString());
    return true;
  } catch {
    return false;
  }
}

function completeGooglePopupCallback(win) {
  try {
    const data = googleCallback(win?.location?.hash);
    if (!data) return false;
    const { state, idToken, error } = data;
    clearGoogleFragment(win);
    if (win.opener && typeof win.opener.postMessage === 'function') {
      win.opener.postMessage({ type: 'nexachat-google-oidc', idToken, state, error }, win.location.origin);
      win.close?.();
      return true;
    }
    const port = desktopStatePort(state);
    if (port === null || typeof win.location?.replace !== 'function') return false;
    const storage = win.sessionStorage;
    if (!storage || typeof storage.getItem !== 'function') return false;
    let pending = null;
    try {
      pending = storage.getItem(DESKTOP_PENDING_STATE_KEY) || null;
    } catch {
      pending = null;
    }
    // Unsolicited desk.<port> fragments must never navigate an ordinary web tab
    // to loopback; only the flow started in this tab/session can be relayed, once.
    if (!pending || pending !== state) return false;
    try {
      if (typeof storage.removeItem === 'function') storage.removeItem(DESKTOP_PENDING_STATE_KEY);
    } catch {
      // The one-shot state is still consumed by the navigation below.
    }
    const relay = new URLSearchParams();
    relay.set('state', state);
    if (idToken) relay.set('id_token', idToken);
    if (error) relay.set('error', error);
    win.location.replace(`http://127.0.0.1:${port}/oauth/callback#${relay.toString()}`);
    return true;
  } catch {
    return false;
  }
}

export function initSocialAuth({
  document: doc,
  window: win = globalThis.window,
  client,
  acquireGoogleIdToken,
  getGoogleWebClientId,
  onSignedIn,
  onAuthIntent,
  onFeatureDisabled,
  getLoginStatusEl,
}) {
  const startedDesktopOAuth = startDesktopGoogleOAuth(win);
  const handledPopupCallback = startedDesktopOAuth ? false : completeGooglePopupCallback(win);
  const $ = (id) => doc.getElementById(id);

  let lang = 'vi';
  let mode = 'login'; // 'login' | 'register' | 'reset'
  let registerMethod = 'email'; // 'email' | 'phone'
  let emailStep = 1;
  let emailCodeRecipient = '';
  let emailCodeRequest = null;
  let resetStep = 1;
  let resetAttempt = 0;
  let resendTimer = null;
  let resendRemaining = 0;
  let googleAuthInFlight = false;
  let googlePopupController = null;

  const els = {
    tabBar: $('auth-tablist'),
    tabLogin: $('auth-tab-login'),
    tabRegister: $('auth-tab-register'),
    panelLogin: $('auth-panel-login'),
    panelRegister: $('auth-panel-register'),
    panelReset: $('auth-panel-reset'),
    forgotLink: $('auth-forgot-link'),
    resetBackLogin: $('reset-back-login'),

    methodEmailBtn: $('reg-method-email'),
    methodPhoneBtn: $('reg-method-phone'),
    emailPanel: $('reg-panel-email'),
    emailForm: $('reg-email-form'),
    emailStep1: $('reg-email-step1'),
    emailStep2: $('reg-email-step2'),
    emailName: $('reg-email-name'),
    emailAddress: $('reg-email-address'),
    emailPassword: $('reg-email-password'),
    emailConfirm: $('reg-email-confirm'),
    emailSendBtn: $('reg-email-send'),
    emailStatus: $('reg-email-status'),
    mailFallbackBtn: $('reg-mail-fallback-btn'),
    emailTargetText: $('reg-email-target'),
    emailCode: $('reg-email-code'),
    emailSubmitBtn: $('reg-email-submit'),
    emailResendBtn: $('reg-email-resend'),
    emailChangeBtn: $('reg-email-change'),
    emailStep2Status: $('reg-email-step2-status'),

    phonePanel: $('reg-panel-phone'),
    phoneForm: $('reg-phone-form'),
    phoneName: $('reg-phone-name'),
    phoneNumber: $('reg-phone-number'),
    phonePassword: $('reg-phone-password'),
    phoneConfirm: $('reg-phone-confirm'),
    phoneSubmitBtn: $('reg-phone-submit'),
    phoneStatus: $('reg-phone-status'),

    resetForm: $('reset-form'),
    resetStep1: $('reset-step1'),
    resetStep2: $('reset-step2'),
    resetIdentifier: $('reset-identifier'),
    resetSendBtn: $('reset-send'),
    resetStep1Status: $('reset-step1-status'),
    resetCode: $('reset-code'),
    resetPassword: $('reset-password'),
    resetConfirm: $('reset-confirm'),
    resetSubmitBtn: $('reset-submit'),
    resetChangeBtn: $('reset-change-id'),
    resetStep2Status: $('reset-step2-status'),

    loginGoogleBtn: $('login-google-btn'),
    loginGoogleDivider: $('login-google-divider'),
    registerGoogleBtn: $('register-google-btn'),
    registerGoogleDivider: $('register-google-divider'),
    registerGoogleStatus: $('register-google-status'),
  };

  const syncGoogleVisibility = () => {
    const configuredClientId = (typeof getGoogleWebClientId === 'function' ? String(getGoogleWebClientId() || '').trim() : '')
      || readGoogleWebClientId(doc);
    const available = Boolean(configuredClientId) || typeof acquireGoogleIdToken === 'function';
    if (els.loginGoogleBtn) els.loginGoogleBtn.hidden = !available;
    if (els.loginGoogleDivider) els.loginGoogleDivider.hidden = !available;
    if (els.registerGoogleBtn) els.registerGoogleBtn.hidden = !available;
    if (els.registerGoogleDivider) els.registerGoogleDivider.hidden = !available;
    if (els.registerGoogleStatus) els.registerGoogleStatus.hidden = !available;
  };

  const t = (key, values = {}) => formatAuthCopy(lang, key, values) ?? formatAuthCopy(lang, 'errGeneric') ?? key;

  const setMsg = (el, key, values = {}, info = false) => {
    if (!el) return;
    el.removeAttribute('data-status-key');
    el.removeAttribute('data-status-values');
    el.dataset.authStatusKey = key || '';
    el.dataset.authStatusValues = key ? JSON.stringify(values) : '';
    el.textContent = key ? t(key, values) : '';
    el.classList.toggle('info', Boolean(info));
  };

  const clearInvalid = (...inputs) => {
    for (const input of inputs) {
      if (input) input.removeAttribute('aria-invalid');
    }
  };

  const markInvalid = (input) => {
    if (!input) return;
    input.setAttribute('aria-invalid', 'true');
    input.focus();
  };

  const stopResendTimer = () => {
    if (resendTimer) {
      clearInterval(resendTimer);
      resendTimer = null;
    }
    resendRemaining = 0;
  };

  const updateResendButton = () => {
    if (!els.emailResendBtn) return;
    if (resendRemaining > 0) {
      els.emailResendBtn.disabled = true;
      els.emailResendBtn.textContent = t('resendCooldown', { seconds: resendRemaining });
    } else {
      els.emailResendBtn.disabled = Boolean(emailCodeRequest);
      els.emailResendBtn.textContent = t(emailCodeRequest ? 'sendingCode' : 'resendCode');
    }
  };

  const updateEmailCodeControls = () => {
    if (els.emailAddress) els.emailAddress.readOnly = Boolean(emailCodeRequest) || emailStep === 2;
    if (els.emailSendBtn) {
      els.emailSendBtn.disabled = Boolean(emailCodeRequest);
      els.emailSendBtn.textContent = t(emailCodeRequest ? 'sendingCode' : 'sendCode');
    }
    updateResendButton();
  };

  // Invalidating the request identity also prevents stale finally blocks from unlocking a newer request.
  const cancelEmailCodeRequest = () => {
    if (emailCodeRequest?.resend && els.emailSubmitBtn) els.emailSubmitBtn.disabled = false;
    emailCodeRequest = null;
    updateEmailCodeControls();
  };

  const startResendCooldown = (seconds = 60) => {
    stopResendTimer();
    resendRemaining = seconds;
    updateResendButton();
    resendTimer = setInterval(() => {
      resendRemaining -= 1;
      if (resendRemaining <= 0) {
        stopResendTimer();
      }
      updateResendButton();
    }, 1000);
  };

  const setTabSelected = (tab, selected) => {
    tab?.setAttribute('aria-selected', String(selected));
    tab?.setAttribute('tabindex', selected ? '0' : '-1');
  };

  const renderMode = () => {
    const isLogin = mode === 'login';
    const isRegister = mode === 'register';
    const isReset = mode === 'reset';

    if (els.tabBar) els.tabBar.hidden = isReset;
    setTabSelected(els.tabLogin, isLogin);
    setTabSelected(els.tabRegister, isRegister);

    if (els.panelLogin) els.panelLogin.hidden = !isLogin;
    if (els.panelRegister) els.panelRegister.hidden = !isRegister;
    if (els.panelReset) els.panelReset.hidden = !isReset;

    setTabSelected(els.methodEmailBtn, registerMethod === 'email');
    setTabSelected(els.methodPhoneBtn, registerMethod === 'phone');
    if (els.emailPanel) els.emailPanel.hidden = registerMethod !== 'email';
    if (els.phonePanel) els.phonePanel.hidden = registerMethod !== 'phone';

    if (els.emailStep1) els.emailStep1.hidden = emailStep !== 1;
    if (els.emailStep2) els.emailStep2.hidden = emailStep !== 2;
    if (els.emailTargetText) {
      els.emailTargetText.textContent = t('codeSentTitle', { email: emailCodeRecipient });
    }

    if (els.resetStep1) els.resetStep1.hidden = resetStep !== 1;
    if (els.resetStep2) els.resetStep2.hidden = resetStep !== 2;
  };

  const switchMode = (nextMode, focusTarget) => {
    if (nextMode !== 'login') onAuthIntent?.();
    if (mode === 'register' && nextMode !== 'register' && emailCodeRequest) cancelEmailCodeRequest();
    mode = nextMode;
    renderMode();
    if (focusTarget) focusTarget.focus();
  };

  const registerFocusTarget = () => {
    if (registerMethod === 'email') return emailStep === 2 ? els.emailCode : els.emailName;
    if (els.phoneNumber && (!els.phoneName || els.phoneName.value.trim())) return els.phoneNumber;
    return els.phoneName;
  };

  const switchRegisterMethod = (method, focusPanel = true) => {
    const prevMethod = registerMethod;
    if (prevMethod === 'email' && method !== 'email' && emailCodeRequest) cancelEmailCodeRequest();
    registerMethod = method;
    if (prevMethod === 'email' && method === 'phone') {
      if (els.phoneName && els.emailName && !els.phoneName.value) {
        els.phoneName.value = els.emailName.value;
      }
      if (els.phonePassword && els.emailPassword && !els.phonePassword.value) {
        els.phonePassword.value = els.emailPassword.value;
      }
      if (els.phoneConfirm && els.emailConfirm && !els.phoneConfirm.value) {
        els.phoneConfirm.value = els.emailConfirm.value;
      }
    }
    renderMode();
    if (focusPanel) registerFocusTarget()?.focus();
  };

  const bindTabs = (entries) => {
    const tabs = entries.filter(([button]) => button);
    tabs.forEach(([button, activate], index) => {
      button.addEventListener('click', () => activate(true));
      button.addEventListener('keydown', (event) => {
        if (event.altKey || event.ctrlKey || event.metaKey || event.shiftKey) return;
        let nextIndex;
        switch (event.key) {
          case 'ArrowLeft': nextIndex = (index - 1 + tabs.length) % tabs.length; break;
          case 'ArrowRight': nextIndex = (index + 1) % tabs.length; break;
          case 'Home': nextIndex = 0; break;
          case 'End': nextIndex = tabs.length - 1; break;
          default: return;
        }
        event.preventDefault();
        const [nextButton, activateNext] = tabs[nextIndex];
        activateNext(false);
        nextButton.focus();
      });
    });
  };

  const setPasswordVisibility = (input, btn, visible) => {
    input.type = visible ? 'text' : 'password';
    if (!btn) return;
    btn.setAttribute('aria-pressed', String(visible));
    btn.setAttribute('aria-label', t(visible ? 'hidePassword' : 'showPassword'));
    const eyeOpen = btn.querySelector('.eye-open');
    const eyeClosed = btn.querySelector('.eye-closed');
    if (eyeOpen) eyeOpen.hidden = visible;
    if (eyeClosed) eyeClosed.hidden = !visible;
  };

  const bindPasswordToggles = () => {
    const buttons = doc.querySelectorAll('.password-toggle');
    for (const btn of buttons) {
      btn.addEventListener('click', () => {
        const targetId = btn.dataset.target;
        const input = targetId ? $(targetId) : null;
        if (!input) return;
        setPasswordVisibility(input, btn, input.type === 'password');
      });
    }
  };

  const handleRequestEmailCode = async () => {
    if (mode !== 'register' || registerMethod !== 'email' || emailStep !== 1 || emailCodeRequest) return;
    clearInvalid(els.emailName, els.emailAddress, els.emailPassword, els.emailConfirm);
    if (els.mailFallbackBtn) els.mailFallbackBtn.hidden = true;
    setMsg(els.emailStatus, '');

    const displayName = (els.emailName?.value || '').trim();
    const email = (els.emailAddress?.value || '').trim();
    const password = els.emailPassword?.value || '';
    const confirm = els.emailConfirm?.value || '';

    if (!displayName || displayName.length > 60) {
      setMsg(els.emailStatus, 'errNameRequired');
      markInvalid(els.emailName);
      return;
    }
    if (!isLikelyEmail(email) || email.length > 254) {
      setMsg(els.emailStatus, 'errEmailRequired');
      markInvalid(els.emailAddress);
      return;
    }
    if (!fitsPasswordPolicy(password)) {
      setMsg(els.emailStatus, 'errPasswordLength');
      markInvalid(els.emailPassword);
      return;
    }
    if (password !== confirm) {
      setMsg(els.emailStatus, 'errPasswordMismatch');
      markInvalid(els.emailConfirm);
      return;
    }

    const request = { resend: false };
    emailCodeRequest = request;
    updateEmailCodeControls();
    try {
      await client.requestEmailSignupCode(email);
      if (emailCodeRequest !== request) return;
      emailCodeRecipient = email;
      els.emailAddress.value = email;
      emailStep = 2;
      setMsg(els.emailStep2Status, '');
      renderMode();
      startResendCooldown(60);
      els.emailCode?.focus();
    } catch (error) {
      if (emailCodeRequest !== request) return;
      const mapped = extractAuthApiError(error);
      setMsg(els.emailStatus, mapped.key, mapped.values);
      if (mapped.code === 'MAIL_UNAVAILABLE' && els.mailFallbackBtn) {
        els.mailFallbackBtn.hidden = false;
      }
    } finally {
      if (emailCodeRequest === request) cancelEmailCodeRequest();
    }
  };

  const handleResendEmailCode = async () => {
    if (mode !== 'register' || registerMethod !== 'email' || emailStep !== 2
        || resendRemaining > 0 || emailCodeRequest || els.emailSubmitBtn.disabled) return;
    const email = emailCodeRecipient;
    if (!email) return;
    const request = { resend: true };
    emailCodeRequest = request;
    els.emailSubmitBtn.disabled = true;
    updateEmailCodeControls();
    setMsg(els.emailStep2Status, '');
    try {
      await client.requestEmailSignupCode(email);
      if (emailCodeRequest !== request) return;
      startResendCooldown(60);
      setMsg(els.emailStep2Status, 'codeResent', {}, true);
    } catch (error) {
      if (emailCodeRequest !== request) return;
      const mapped = extractAuthApiError(error);
      setMsg(els.emailStep2Status, mapped.key, mapped.values);
    } finally {
      if (emailCodeRequest === request) cancelEmailCodeRequest();
    }
  };

  const handleSubmitEmailRegister = async (event) => {
    event.preventDefault();
    if (mode !== 'register' || registerMethod !== 'email' || emailCodeRequest || els.emailSubmitBtn.disabled) return;
    if (emailStep === 1) {
      await handleRequestEmailCode();
      return;
    }
    clearInvalid(els.emailCode);
    setMsg(els.emailStep2Status, '');
    const code = (els.emailCode?.value || '').trim();
    if (!code || code.length > 12) {
      setMsg(els.emailStep2Status, 'errCodeRequired');
      markInvalid(els.emailCode);
      return;
    }

    const displayName = (els.emailName?.value || '').trim();
    const email = emailCodeRecipient;
    if (!email) return;
    const password = els.emailPassword?.value || '';

    els.emailSubmitBtn.disabled = true;
    els.emailSubmitBtn.textContent = t('creatingAccount');
    try {
      const payload = await client.registerWithEmail({ displayName, email, code, password });
      resetFormStates();
      await onSignedIn(payload, { justRegistered: true, method: 'email' });
    } catch (error) {
      if (error instanceof SocialApiError && error.payload?.error?.code === 'SOCIAL_FEATURE_DISABLED') {
        await onFeatureDisabled(error, els.emailStep2Status);
        return;
      }
      const mapped = extractAuthApiError(error);
      setMsg(els.emailStep2Status, mapped.key, mapped.values);
      if (mapped.code === 'INVALID_OR_EXPIRED_CODE') {
        markInvalid(els.emailCode);
      }
    } finally {
      els.emailSubmitBtn.disabled = false;
      els.emailSubmitBtn.textContent = t('verifyAndRegister');
    }
  };

  const handleSubmitPhoneRegister = async (event) => {
    event.preventDefault();
    clearInvalid(els.phoneName, els.phoneNumber, els.phonePassword, els.phoneConfirm);
    setMsg(els.phoneStatus, '');

    const displayName = (els.phoneName?.value || '').trim();
    const phone = (els.phoneNumber?.value || '').trim();
    const password = els.phonePassword?.value || '';
    const confirm = els.phoneConfirm?.value || '';

    if (!displayName || displayName.length > 60) {
      setMsg(els.phoneStatus, 'errNameRequired');
      markInvalid(els.phoneName);
      return;
    }
    if (!phone || phone.length > 32) {
      setMsg(els.phoneStatus, 'errPhoneRequired');
      markInvalid(els.phoneNumber);
      return;
    }
    if (!fitsPasswordPolicy(password)) {
      setMsg(els.phoneStatus, 'errPasswordLength');
      markInvalid(els.phonePassword);
      return;
    }
    if (password !== confirm) {
      setMsg(els.phoneStatus, 'errPasswordMismatch');
      markInvalid(els.phoneConfirm);
      return;
    }

    els.phoneSubmitBtn.disabled = true;
    els.phoneSubmitBtn.textContent = t('creatingAccount');
    try {
      const payload = await client.registerWithPhone({ displayName, phone, password });
      resetFormStates();
      await onSignedIn(payload, { justRegistered: true, method: 'phone' });
    } catch (error) {
      if (error instanceof SocialApiError && error.payload?.error?.code === 'SOCIAL_FEATURE_DISABLED') {
        await onFeatureDisabled(error, els.phoneStatus);
        return;
      }
      const mapped = extractAuthApiError(error);
      setMsg(els.phoneStatus, mapped.key, mapped.values);
    } finally {
      els.phoneSubmitBtn.disabled = false;
      els.phoneSubmitBtn.textContent = t('createAccountPhone');
    }
  };

  const clearRecovery = (identifier = '') => {
    resetAttempt += 1;
    resetStep = 1;
    if (els.resetIdentifier) {
      els.resetIdentifier.value = identifier;
      els.resetIdentifier.readOnly = false;
    }
    for (const input of [els.resetCode, els.resetPassword, els.resetConfirm]) {
      if (input) input.value = '';
    }
    for (const input of [els.resetPassword, els.resetConfirm]) {
      if (input) setPasswordVisibility(input, doc.querySelector(`[data-target="${input.id}"]`), false);
    }
    clearInvalid(els.resetIdentifier, els.resetCode, els.resetPassword, els.resetConfirm);
    setMsg(els.resetStep1Status, '');
    setMsg(els.resetStep2Status, '');
    if (els.resetSendBtn) {
      els.resetSendBtn.disabled = false;
      els.resetSendBtn.textContent = t('sendResetCode');
    }
    if (els.resetSubmitBtn) {
      els.resetSubmitBtn.disabled = false;
      els.resetSubmitBtn.textContent = t('resetConfirmBtn');
    }
  };

  const handleResetSend = async () => {
    if (mode !== 'reset' || els.resetSendBtn.disabled) return;
    clearInvalid(els.resetIdentifier);
    setMsg(els.resetStep1Status, '');
    const id = (els.resetIdentifier?.value || '').trim();
    if (!id) {
      setMsg(els.resetStep1Status, 'errIdentifierRequired');
      markInvalid(els.resetIdentifier);
      return;
    }
    const body = id.includes('@') ? { email: id } : { phone: id };
    const attempt = resetAttempt;
    els.resetIdentifier.readOnly = true;
    els.resetSendBtn.disabled = true;
    els.resetSendBtn.textContent = t('sendingCode');
    try {
      await client.requestPasswordReset(body);
      if (attempt !== resetAttempt) return;
      resetStep = 2;
      setMsg(els.resetStep2Status, 'resetNeutralSent', {}, true);
      renderMode();
      els.resetCode?.focus();
    } catch (error) {
      if (attempt === resetAttempt) {
        const mapped = extractAuthApiError(error);
        setMsg(els.resetStep1Status, mapped.code === 'MAIL_UNAVAILABLE' ? 'errResetMailUnavailable' : mapped.key, mapped.values);
      }
    } finally {
      if (attempt === resetAttempt) {
        els.resetIdentifier.readOnly = false;
        els.resetSendBtn.disabled = false;
        els.resetSendBtn.textContent = t('sendResetCode');
      }
    }
  };

  const handleResetConfirm = async (event) => {
    event.preventDefault();
    if (mode !== 'reset' || els.resetSubmitBtn.disabled) return;
    if (resetStep === 1) {
      await handleResetSend();
      return;
    }
    clearInvalid(els.resetCode, els.resetPassword, els.resetConfirm);
    setMsg(els.resetStep2Status, '');
    const id = (els.resetIdentifier?.value || '').trim();
    const code = (els.resetCode?.value || '').trim();
    const newPassword = els.resetPassword?.value || '';
    const confirm = els.resetConfirm?.value || '';

    if (!code) {
      setMsg(els.resetStep2Status, 'errCodeRequired');
      markInvalid(els.resetCode);
      return;
    }
    if (!fitsPasswordPolicy(newPassword)) {
      setMsg(els.resetStep2Status, 'errPasswordLength');
      markInvalid(els.resetPassword);
      return;
    }
    if (newPassword !== confirm) {
      setMsg(els.resetStep2Status, 'errPasswordMismatch');
      markInvalid(els.resetConfirm);
      return;
    }

    const body = {
      ...(id.includes('@') ? { email: id } : { phone: id }),
      code,
      newPassword,
    };
    const attempt = resetAttempt;
    els.resetSubmitBtn.disabled = true;
    els.resetSubmitBtn.textContent = t('resetting');
    try {
      await client.confirmPasswordReset(body);
      if (attempt !== resetAttempt) return;
      const loginIdInput = $('login-identifier');
      const loginPwInput = $('login-password');
      if (loginIdInput) loginIdInput.value = id;
      if (loginPwInput) loginPwInput.value = '';
      clearRecovery();
      switchMode('login', loginPwInput);
      const loginStatus = typeof getLoginStatusEl === 'function' ? getLoginStatusEl() : $('login-status');
      if (loginStatus) {
        loginStatus.removeAttribute('data-auth-status-key');
        loginStatus.removeAttribute('data-auth-status-values');
        loginStatus.dataset.statusKey = 'resetSuccess';
        loginStatus.textContent = t('resetSuccess');
        loginStatus.classList.add('info');
      }
    } catch (error) {
      if (attempt === resetAttempt) {
        const mapped = extractAuthApiError(error);
        setMsg(els.resetStep2Status, mapped.key, mapped.values);
      }
    } finally {
      if (attempt === resetAttempt) {
        els.resetSubmitBtn.disabled = false;
        els.resetSubmitBtn.textContent = t('resetConfirmBtn');
      }
    }
  };

  const handleGoogleAuth = async (statusTarget, activeBtn) => {
    const desktopCancel = typeof win.nexachatDesktop?.cancelGoogleOAuth === 'function'
      ? () => win.nexachatDesktop.cancelGoogleOAuth()
      : null;
    if (googleAuthInFlight) {
      if (desktopCancel) void desktopCancel();
      else googlePopupController?.abort();
      return;
    }
    const loginStatus = typeof getLoginStatusEl === 'function' ? getLoginStatusEl() : $('login-status');
    const outEl = statusTarget || loginStatus;
    setMsg(outEl, '');

    const customAcquirer = typeof acquireGoogleIdToken === 'function' ? acquireGoogleIdToken : null;
    const configuredClientId = (typeof getGoogleWebClientId === 'function' ? String(getGoogleWebClientId() || '').trim() : '')
      || readGoogleWebClientId(doc);
    if (!customAcquirer && !configuredClientId) {
      setMsg(outEl, 'errGoogleNotConfigured', {}, true);
      return;
    }

    onAuthIntent?.();
    googleAuthInFlight = true;
    const labelSpan = typeof activeBtn?.querySelector === 'function'
      ? activeBtn.querySelector('[data-auth-i18n]')
      : null;
    // Desktop can abort the loopback wait; keep the button clickable as Cancel.
    if (activeBtn) activeBtn.disabled = !desktopCancel;
    if (labelSpan) labelSpan.textContent = t(desktopCancel ? 'googleCancelAction' : 'googleSigningIn');
    try {
      const nonceRes = await client.requestGoogleSignInNonce();
      const nonce = nonceRes?.nonce;
      if (!nonce) {
        throw new Error('GOOGLE_FAILED');
      }
      if (!customAcquirer && !win.nexachatDesktop && typeof AbortController === 'function') {
        googlePopupController = new AbortController();
        if (activeBtn) activeBtn.disabled = false;
        if (labelSpan) labelSpan.textContent = t('googleCancelAction');
      }
      const idToken = await acquireGoogleOidcToken({
        document: doc,
        window: win,
        nonce,
        clientId: configuredClientId,
        customAcquirer,
        signal: googlePopupController?.signal,
      });
      googlePopupController = null;
      if (activeBtn) activeBtn.disabled = true;
      if (labelSpan) labelSpan.textContent = t('googleSigningIn');
      const result = await client.signInWithGoogle(idToken, nonce);
      resetFormStates();
      await onSignedIn(result, { justRegistered: Boolean(result?.newAccount) });
    } catch (error) {
      if (error instanceof SocialApiError) {
        if (error.payload?.error?.code === 'SOCIAL_FEATURE_DISABLED') {
          await onFeatureDisabled?.(error, outEl);
          return;
        }
        if (error.payload?.error?.code === 'NOT_FOUND') {
          setMsg(outEl, 'errGoogleUnavailable');
          return;
        }
        const mapped = extractAuthApiError(error);
        setMsg(outEl, mapped.key, mapped.values);
        return;
      }
      const key = error?.message === 'GOOGLE_NOT_CONFIGURED'
        ? 'errGoogleNotConfigured'
        : error?.message === 'GOOGLE_POPUP_BLOCKED'
          ? 'errGooglePopupBlocked'
          : error?.message === 'GOOGLE_CANCELLED'
            ? 'errGoogleCancelled'
            : 'errGoogleFailed';
      setMsg(outEl, key, {}, key === 'errGoogleCancelled' || key === 'errGoogleNotConfigured');
    } finally {
      googlePopupController = null;
      googleAuthInFlight = false;
      if (activeBtn) activeBtn.disabled = false;
      if (labelSpan) labelSpan.textContent = t('continueWithGoogle');
    }
  };

  function resetFormStates() {
    stopResendTimer();
    emailStep = 1;
    emailCodeRecipient = '';
    cancelEmailCodeRequest();
    clearRecovery();
    mode = 'login';
    for (const input of [
      els.emailName, els.emailAddress, els.emailPassword, els.emailConfirm, els.emailCode,
      els.phoneName, els.phoneNumber, els.phonePassword, els.phoneConfirm,
    ]) {
      if (input) {
        input.value = '';
        input.removeAttribute('aria-invalid');
      }
    }
    for (const btn of doc.querySelectorAll('.password-toggle')) {
      const targetId = btn.dataset.target;
      const input = targetId ? $(targetId) : null;
      if (input) setPasswordVisibility(input, btn, false);
    }
    if (els.mailFallbackBtn) els.mailFallbackBtn.hidden = true;
    setMsg(els.emailStatus, '');
    setMsg(els.emailStep2Status, '');
    setMsg(els.phoneStatus, '');
    renderMode();
  }

  function applyLanguage(nextLang) {
    lang = nextLang === 'en' ? 'en' : 'vi';
    for (const node of doc.querySelectorAll('[data-auth-i18n]')) {
      node.textContent = t(node.dataset.authI18n);
    }
    for (const node of doc.querySelectorAll('[data-auth-aria-label]')) {
      node.setAttribute('aria-label', t(node.dataset.authAriaLabel));
    }
    for (const node of doc.querySelectorAll('[data-auth-placeholder]')) {
      node.placeholder = t(node.dataset.authPlaceholder);
    }
    for (const node of doc.querySelectorAll('[data-auth-status-key]')) {
      const k = node.dataset.authStatusKey;
      if (k) {
        let vals = {};
        try { vals = JSON.parse(node.dataset.authStatusValues || '{}'); } catch {}
        node.textContent = t(k, vals);
      }
    }
    for (const btn of doc.querySelectorAll('.password-toggle')) {
      const pressed = btn.getAttribute('aria-pressed') === 'true';
      btn.setAttribute('aria-label', t(pressed ? 'hidePassword' : 'showPassword'));
    }
    updateEmailCodeControls();
    renderMode();
  }

  // Wire UI listeners cleanly (guard missing nodes if rendered in partial DOM)
  bindTabs([
    [els.tabLogin, (focusPanel) => switchMode('login', focusPanel && $('login-identifier'))],
    [els.tabRegister, (focusPanel) => switchMode('register', focusPanel && registerFocusTarget())],
  ]);
  els.forgotLink?.addEventListener('click', () => {
    clearRecovery($('login-identifier')?.value?.trim() || '');
    switchMode('reset', els.resetIdentifier);
  });
  els.resetBackLogin?.addEventListener('click', () => {
    clearRecovery();
    switchMode('login', $('login-identifier'));
  });

  bindTabs([
    [els.methodEmailBtn, (focusPanel) => switchRegisterMethod('email', focusPanel)],
    [els.methodPhoneBtn, (focusPanel) => switchRegisterMethod('phone', focusPanel)],
  ]);
  els.emailSendBtn?.addEventListener('click', () => void handleRequestEmailCode());
  els.emailForm?.addEventListener('submit', (e) => void handleSubmitEmailRegister(e));
  els.emailResendBtn?.addEventListener('click', () => void handleResendEmailCode());
  els.emailChangeBtn?.addEventListener('click', () => {
    stopResendTimer();
    emailStep = 1;
    emailCodeRecipient = '';
    cancelEmailCodeRequest();
    if (els.emailCode) els.emailCode.value = '';
    clearInvalid(els.emailCode);
    setMsg(els.emailStep2Status, '');
    renderMode();
    els.emailAddress?.focus();
  });
  els.mailFallbackBtn?.addEventListener('click', () => switchRegisterMethod('phone'));
  els.phoneForm?.addEventListener('submit', (e) => void handleSubmitPhoneRegister(e));

  els.resetSendBtn?.addEventListener('click', () => void handleResetSend());
  els.resetForm?.addEventListener('submit', (e) => void handleResetConfirm(e));
  els.resetChangeBtn?.addEventListener('click', () => {
    clearRecovery(els.resetIdentifier?.value || '');
    renderMode();
    els.resetIdentifier?.focus();
  });

  els.loginGoogleBtn?.addEventListener('click', () => {
    const loginStatus = typeof getLoginStatusEl === 'function' ? getLoginStatusEl() : $('login-status');
    void handleGoogleAuth(loginStatus, els.loginGoogleBtn);
  });
  els.registerGoogleBtn?.addEventListener('click', () => {
    void handleGoogleAuth(els.registerGoogleStatus, els.registerGoogleBtn);
  });

  bindPasswordToggles();
  renderMode();
  syncGoogleVisibility();

  return {
    applyLanguage,
    resetFormStates,
    getAuthCopy: (key, values) => t(key, values),
    switchMode,
    syncGoogleVisibility,
    isGooglePopupCallback: () => handledPopupCallback,
  };
}
