import { SocialApiError, SocialSessionError } from './social-client.js';
import { buildQrSvg } from './social-qr.js';
import { acquireGoogleOidcToken, extractAuthApiError, readGoogleWebClientId } from './social-auth.js';

function formatPhoneDisplay(raw) {
  const compact = String(raw || '').replace(/[\s().-]/g, '');
  if (/^\+84\d{9}$/.test(compact)) {
    return `${compact.slice(0, 3)} ${compact.slice(3, 6)} ${compact.slice(6, 9)} ${compact.slice(9)}`;
  }
  if (/^0\d{9}$/.test(compact)) {
    return `${compact.slice(0, 4)} ${compact.slice(4, 7)} ${compact.slice(7)}`;
  }
  return String(raw || '').trim();
}

const ACCOUNT_TEXT = {
  vi: {
    bannerTitle: 'Tài khoản NexaChat đã sẵn sàng',
    bannerBody: 'Bạn vừa tạo tài khoản thống nhất. Liên kết số điện thoại hoặc tải NexaChat Android để nhắn tin riêng tư.',
    bannerLinkBtn: 'Liên kết & Cài đặt',
    bannerDownloadBtn: 'Tải app Android',
    bannerDismiss: 'Đóng thông báo',
    companionEyebrow: 'Ứng dụng di động',
    companionTitle: 'Đồng bộ với NexaChat Android',
    companionBody: 'Dùng chung tài khoản này trên điện thoại Android để nhắn tin mã hóa, gọi video và nhận thông báo tức thì.',
    companionManageBtn: 'Quản lý liên kết tài khoản',
    companionDownloadBtn: 'Tải APK cho Android',
    qrCaption: 'Quét mã để mở trang tải chính thức',
    qrAria: 'Mã QR tải ứng dụng NexaChat Android tại nexachat.io.vn',
    dialogTitle: 'Tài khoản & Liên kết NexaChat',
    dialogSubtitle: 'Thông tin định danh dùng chung giữa NexaChat Social và ứng dụng Android.',
    loadingProfile: 'Đang tải thông tin tài khoản…',
    retryProfile: 'Thử lại',
    profileLoadError: 'Không tải được hồ sơ tài khoản.',
    identitySection: 'Phương thức đăng nhập & liên kết',
    emailLabel: 'Email đăng nhập',
    phoneLabel: 'Số điện thoại',
    googleLabel: 'Tài khoản Google',
    statusVerified: 'Đã xác minh',
    statusLinked: 'Đã liên kết',
    statusUnlinked: 'Chưa liên kết',
    emailUnverifiedValue: '{email} (chưa xác minh)',
    addEmailBtn: 'Liên kết email',
    verifyEmailBtn: 'Xác minh email',
    addPhoneBtn: 'Thêm số',
    replacePhoneBtn: 'Thay đổi',
    googleHelper: 'Đăng nhập một chạm qua Google trên thiết bị đã cấu hình.',
    emailInputLabel: 'Địa chỉ email mới',
    emailInputPlaceholder: 'ban@example.com',
    sendEmailCodeBtn: 'Gửi mã xác minh',
    sending: 'Đang gửi…',
    emailOtpLabel: 'Mã xác minh 6 số',
    emailOtpPlaceholder: 'Nhập mã từ hộp thư',
    verifyCodeBtn: 'Xác nhận email',
    verifying: 'Đang xác minh…',
    emailLinkedSuccess: 'Đã xác minh và liên kết email thành công.',
    phoneInputLabel: 'Số điện thoại mới',
    phoneInputPlaceholder: '0912 345 678 hoặc +84912345678',
    phonePasswordLabel: 'Mật khẩu hiện tại (bắt buộc khi đổi số)',
    savePhoneBtn: 'Lưu số điện thoại',
    saving: 'Đang lưu…',
    phoneLinkedSuccess: 'Đã cập nhật số điện thoại thành công.',
    phoneHelper: 'Dùng để đăng nhập và giúp bạn bè tìm thấy bạn trên NexaChat.',
    cancelAction: 'Hủy',
    appBridgeTitle: 'Tiếp tục trên điện thoại Android',
    appBridgeStepsTitle: 'Cách đồng bộ nhanh:',
    appBridgeStep1: '1. Cài đặt APK NexaChat chính thức trên Android 8.0 trở lên.',
    appBridgeStep2: '2. Đăng nhập bằng đúng email hoặc số điện thoại ở trên.',
    appBridgeStep3: '3. Tự động đồng bộ bảng tin, ghi chú 24 giờ và mở khóa chat riêng tư.',
    closeDialog: 'Đóng',
    errInvalidCredentials: 'Mật khẩu hiện tại chưa đúng.',
    errPhoneRequired: 'Nhập số điện thoại hợp lệ.',
    errEmailRequired: 'Nhập địa chỉ email hợp lệ.',
    errCodeRequired: 'Nhập mã xác minh đã gửi tới email.',
    errPasswordRequired: 'Nhập mật khẩu hiện tại để thay đổi số điện thoại đã liên kết.',
    linkGoogleBtn: 'Liên kết Google',
    unlinkGoogleBtn: 'Hủy liên kết',
    googlePasswordLabel: 'Mật khẩu hiện tại để xác nhận',
    googleLinkSubmitBtn: 'Tiếp tục với Google',
    googleUnlinkSubmitBtn: 'Xác nhận hủy liên kết',
    googleLinking: 'Đang liên kết Google…',
    googleUnlinking: 'Đang hủy liên kết…',
    googleLinkedSuccess: 'Đã liên kết tài khoản Google thành công.',
    googleUnlinkedSuccess: 'Đã hủy liên kết tài khoản Google.',
    googleNeedsPassword: 'Tài khoản cần có mật khẩu trước khi liên kết thêm Google.',
    googleLastMethodHint: 'Đây là phương thức đăng nhập duy nhất của tài khoản nên chưa thể hủy liên kết.',
    errGooglePasswordRequired: 'Nhập mật khẩu hiện tại để xác nhận.',
    errGoogleAlreadyLinked: 'Tài khoản Google này đã liên kết với tài khoản NexaChat khác.',
    errGoogleLastMethod: 'Không thể hủy liên kết phương thức đăng nhập duy nhất.',
    errGoogleNotConfigured: 'Chức năng liên kết Google trên web cần cấu hình Google Web Client ID.',
    errGoogleUnavailable: 'Tính năng Google hiện chưa được bật trên máy chủ.',
    errGoogleFailed: 'Không thể xác thực tài khoản Google. Vui lòng thử lại.',
    errGoogleCancelled: 'Đã hủy liên kết Google.',
    errGooglePopupBlocked: 'Trình duyệt đang chặn popup Google. Hãy cho phép popup rồi thử lại.',
  },
  en: {
    bannerTitle: 'Your NexaChat account is ready',
    bannerBody: 'This unified account works across Social and Android. Link a phone number or install the Android app for private chat.',
    bannerLinkBtn: 'Link account & App',
    bannerDownloadBtn: 'Get Android app',
    bannerDismiss: 'Dismiss banner',
    companionEyebrow: 'Mobile companion',
    companionTitle: 'Sync with NexaChat Android',
    companionBody: 'Sign in with this same account on Android for encrypted private chats, video calls and push alerts.',
    companionManageBtn: 'Manage account linking',
    companionDownloadBtn: 'Get Android APK',
    qrCaption: 'Scan to open the official download page',
    qrAria: 'QR code to download NexaChat Android at nexachat.io.vn',
    dialogTitle: 'NexaChat Account & App Linking',
    dialogSubtitle: 'Unified sign-in methods shared between NexaChat Social and the Android app.',
    loadingProfile: 'Loading account profile…',
    retryProfile: 'Retry',
    profileLoadError: 'Could not load your account profile.',
    identitySection: 'Sign-in & linking methods',
    emailLabel: 'Sign-in email',
    phoneLabel: 'Phone number',
    googleLabel: 'Google account',
    statusVerified: 'Verified',
    statusLinked: 'Linked',
    statusUnlinked: 'Not linked',
    emailUnverifiedValue: '{email} (unverified)',
    addEmailBtn: 'Link email',
    verifyEmailBtn: 'Verify email',
    addPhoneBtn: 'Add phone',
    replacePhoneBtn: 'Change',
    googleHelper: 'One-tap sign-in with Google on configured devices.',
    emailInputLabel: 'New email address',
    emailInputPlaceholder: 'you@example.com',
    sendEmailCodeBtn: 'Send verification code',
    sending: 'Sending…',
    emailOtpLabel: '6-digit verification code',
    emailOtpPlaceholder: 'Enter code from email',
    verifyCodeBtn: 'Verify email',
    verifying: 'Verifying…',
    emailLinkedSuccess: 'Email verified and linked.',
    phoneInputLabel: 'New phone number',
    phoneInputPlaceholder: '0912 345 678 or +84912345678',
    phonePasswordLabel: 'Current password (required when replacing phone)',
    savePhoneBtn: 'Save phone number',
    saving: 'Saving…',
    phoneLinkedSuccess: 'Phone number updated.',
    phoneHelper: 'Used to sign in and help friends find you on NexaChat.',
    cancelAction: 'Cancel',
    appBridgeTitle: 'Continue on NexaChat Android',
    appBridgeStepsTitle: 'Quick sync steps:',
    appBridgeStep1: '1. Install the official NexaChat APK on Android 8.0 or newer.',
    appBridgeStep2: '2. Sign in with the exact email or phone number shown above.',
    appBridgeStep3: '3. Sync your feed, 24-hour notes and unlock private E2EE chats.',
    closeDialog: 'Close',
    errInvalidCredentials: 'Current password is incorrect.',
    errPhoneRequired: 'Enter a valid phone number.',
    errEmailRequired: 'Enter a valid email address.',
    errCodeRequired: 'Enter the verification code sent to your email.',
    errPasswordRequired: 'Enter your current password to replace an existing phone number.',
    linkGoogleBtn: 'Link Google',
    unlinkGoogleBtn: 'Unlink',
    googlePasswordLabel: 'Current password to confirm',
    googleLinkSubmitBtn: 'Continue with Google',
    googleUnlinkSubmitBtn: 'Confirm unlink',
    googleLinking: 'Linking Google…',
    googleUnlinking: 'Unlinking…',
    googleLinkedSuccess: 'Google account linked.',
    googleUnlinkedSuccess: 'Google account unlinked.',
    googleNeedsPassword: 'Set a password before adding another sign-in method.',
    googleLastMethodHint: 'This is your only sign-in method and cannot be unlinked yet.',
    errGooglePasswordRequired: 'Enter your current password to confirm.',
    errGoogleAlreadyLinked: 'This Google account is already linked to another NexaChat account.',
    errGoogleLastMethod: 'The last sign-in method cannot be removed.',
    errGoogleNotConfigured: 'Google linking on web requires configuring a Google Web Client ID.',
    errGoogleUnavailable: 'Google sign-in is currently disabled on the server.',
    errGoogleFailed: 'Could not verify your Google account. Try again.',
    errGoogleCancelled: 'Google linking was cancelled.',
    errGooglePopupBlocked: 'Popup was blocked by the browser. Allow popups and try again.',
  },
};

export function initSocialAccount({
  document: doc,
  window: win = globalThis.window,
  client,
  acquireGoogleIdToken,
  getGoogleWebClientId,
  createAvatarNode,
  onSessionExpired,
  onProfileUpdated,
}) {
  const $ = (id) => doc.getElementById(id);

  let lang = 'vi';
  let accountUser = null;
  let profile = null;
  let linkedIdentities = [];
  let loadingProfile = false;
  let profileError = false;
  let phoneFormOpen = false;
  let emailFormStep = 0; // 0: closed, 1: enter email, 2: verify code
  let googleFormOpen = false;
  let returnFocusEl = null;
  let bannerVisible = false;
  let fetchSeq = 0;

  const els = {
    sessionUserPill: $('session-user-pill'),
    appLinkBanner: $('app-link-banner'),
    appLinkBannerBtn: $('app-link-banner-open'),
    appLinkBannerDownload: $('app-link-banner-download'),
    appLinkBannerDismiss: $('app-link-banner-dismiss'),
    companionCard: $('android-companion-card'),
    companionManageBtn: $('companion-manage-btn'),
    companionDownloadBtn: $('companion-download-btn'),
    companionQrSlot: $('companion-qr-slot'),

    dialog: $('account-dialog'),
    dialogClose: $('account-dialog-close'),
    dialogAvatar: $('account-dialog-avatar'),
    dialogName: $('account-dialog-name'),
    dialogSub: $('account-dialog-sub'),
    dialogLoading: $('account-dialog-loading'),
    dialogErrorBox: $('account-dialog-error-box'),
    dialogRetryBtn: $('account-dialog-retry'),
    dialogBody: $('account-dialog-body'),

    emailValue: $('account-email-value'),
    emailBadge: $('account-email-badge'),
    emailToggleBtn: $('account-email-toggle'),
    emailForm: $('account-email-form'),
    emailStep1: $('account-email-step1'),
    emailStep2: $('account-email-step2'),
    emailInput: $('account-email-input'),
    emailSendBtn: $('account-email-send'),
    emailCodeInput: $('account-email-code'),
    emailVerifyBtn: $('account-email-verify'),
    emailCancelBtn: $('account-email-cancel'),
    emailStatus: $('account-email-status'),

    phoneValue: $('account-phone-value'),
    phoneBadge: $('account-phone-badge'),
    phoneToggleBtn: $('account-phone-toggle'),
    phoneForm: $('account-phone-form'),
    phoneInput: $('account-phone-input'),
    phonePasswordWrap: $('account-phone-password-wrap'),
    phonePasswordInput: $('account-phone-password'),
    phoneSaveBtn: $('account-phone-save'),
    phoneCancelBtn: $('account-phone-cancel'),
    phoneStatus: $('account-phone-status'),

    googleRow: $('account-google-row'),
    googleValue: $('account-google-value'),
    googleBadge: $('account-google-badge'),
    googleToggleBtn: $('account-google-toggle'),
    googleHint: $('account-google-hint'),
    googleForm: $('account-google-form'),
    googlePasswordInput: $('account-google-password'),
    googleSubmitBtn: $('account-google-submit'),
    googleCancelBtn: $('account-google-cancel'),
    googleStatus: $('account-google-status'),

    dialogDownloadBtn: $('account-dialog-download'),
    dialogQrSlot: $('account-dialog-qr-slot'),
  };

  const t = (key, values = {}) => {
    const dict = ACCOUNT_TEXT[lang] || ACCOUNT_TEXT.vi;
    let out = dict[key] || ACCOUNT_TEXT.vi[key] || key;
    for (const [k, v] of Object.entries(values)) {
      out = out.replaceAll(`{${k}}`, String(v));
    }
    return out;
  };

  const setMsg = (el, key, values = {}, tone = '') => {
    if (!el) return;
    el.dataset.accountStatusKey = key || '';
    el.dataset.accountStatusValues = key ? JSON.stringify(values) : '';
    el.textContent = key ? t(key, values) : '';
    const isSuccess = tone === 'success';
    const isInfo = tone === 'info' || tone === true;
    el.classList.toggle('success', Boolean(key && isSuccess));
    el.classList.toggle('info', Boolean(key && !isSuccess && isInfo));
  };

  const downloadTargetUrl = () => (
    lang === 'en'
      ? 'https://nexachat.io.vn/download.html#lang-en'
      : 'https://nexachat.io.vn/download.html#lang-vi'
  );

  const downloadRelativeHref = () => (
    lang === 'en' ? '/download.html#lang-en' : '/download.html#lang-vi'
  );

  const renderQrCodes = () => {
    const url = downloadTargetUrl();
    const label = t('qrAria');
    if (els.companionQrSlot) {
      els.companionQrSlot.replaceChildren(buildQrSvg(doc, url, label));
    }
    if (els.dialogQrSlot) {
      els.dialogQrSlot.replaceChildren(buildQrSvg(doc, url, label));
    }
  };

  const updateDownloadLinks = () => {
    const href = downloadRelativeHref();
    if (els.appLinkBannerDownload) els.appLinkBannerDownload.href = href;
    if (els.companionDownloadBtn) els.companionDownloadBtn.href = href;
    if (els.dialogDownloadBtn) els.dialogDownloadBtn.href = href;
  };

  const renderProfile = () => {
    const active = profile || accountUser;
    if (els.dialogAvatar && active && typeof createAvatarNode === 'function') {
      els.dialogAvatar.replaceChildren(createAvatarNode(active, 'avatar-lg'));
    }
    if (els.dialogName) {
      els.dialogName.textContent = (active && active.displayName) || 'NexaChat';
    }
    if (els.dialogLoading) els.dialogLoading.hidden = !loadingProfile;
    if (els.dialogErrorBox) els.dialogErrorBox.hidden = loadingProfile || !profileError;
    if (els.dialogBody) els.dialogBody.hidden = loadingProfile || profileError || !profile;

    if (!profile) return;

    // Email row
    const hasEmail = Boolean(profile.email);
    const verified = Boolean(profile.emailVerified);
    if (els.emailValue) {
      els.emailValue.textContent = hasEmail
        ? (verified ? profile.email : t('emailUnverifiedValue', { email: profile.email }))
        : t('statusUnlinked');
    }
    if (els.emailBadge) {
      els.emailBadge.textContent = verified ? t('statusVerified') : t('statusUnlinked');
      els.emailBadge.classList.toggle('is-verified', verified);
    }
    if (els.emailToggleBtn) {
      els.emailToggleBtn.hidden = verified;
      els.emailToggleBtn.textContent = hasEmail ? t('verifyEmailBtn') : t('addEmailBtn');
    }
    if (els.emailForm) els.emailForm.hidden = emailFormStep === 0;
    if (els.emailStep1) els.emailStep1.hidden = emailFormStep !== 1;
    if (els.emailStep2) els.emailStep2.hidden = emailFormStep !== 2;

    // Phone row
    const hasPhone = Boolean(profile.phone);
    if (els.phoneValue) {
      els.phoneValue.textContent = hasPhone ? formatPhoneDisplay(profile.phone) : t('statusUnlinked');
    }
    if (els.phoneBadge) {
      els.phoneBadge.textContent = hasPhone ? t('statusLinked') : t('statusUnlinked');
      els.phoneBadge.classList.toggle('is-verified', hasPhone);
    }
    if (els.phoneToggleBtn) {
      els.phoneToggleBtn.textContent = hasPhone ? t('replacePhoneBtn') : t('addPhoneBtn');
    }
    if (els.phoneForm) els.phoneForm.hidden = !phoneFormOpen;
    if (els.phonePasswordWrap) {
      els.phonePasswordWrap.hidden = !(hasPhone && profile.passwordSet);
    }

    // Google identity row: hide redundant "link Google" prompt when email is already verified
    // unless a Google identity is already linked.
    const googleIdentity = linkedIdentities.find((row) => row && row.provider === 'google');
    const hasGoogle = Boolean(googleIdentity);
    const configuredClientId = (typeof getGoogleWebClientId === 'function' ? String(getGoogleWebClientId() || '').trim() : '')
      || readGoogleWebClientId(doc);
    const googleAvailable = Boolean(configuredClientId) || typeof acquireGoogleIdToken === 'function';
    const hideRedundantGoogleRow = !hasGoogle && (!googleAvailable || verified);
    if (els.googleRow) {
      els.googleRow.hidden = hideRedundantGoogleRow;
    }
    if (hideRedundantGoogleRow) {
      googleFormOpen = false;
    }
    const canManageGoogle = Boolean(profile.passwordSet) && !hideRedundantGoogleRow;
    if (els.googleValue) {
      els.googleValue.textContent = hasGoogle ? (googleIdentity.email || t('statusLinked')) : t('statusUnlinked');
    }
    if (els.googleBadge) {
      els.googleBadge.textContent = hasGoogle ? t('statusLinked') : t('statusUnlinked');
      els.googleBadge.classList.toggle('is-verified', hasGoogle);
    }
    if (els.googleToggleBtn) {
      els.googleToggleBtn.hidden = !canManageGoogle;
      els.googleToggleBtn.textContent = hasGoogle ? t('unlinkGoogleBtn') : t('linkGoogleBtn');
    }
    if (els.googleHint) {
      els.googleHint.textContent = !profile.passwordSet
        ? (hasGoogle ? t('googleLastMethodHint') : t('googleNeedsPassword'))
        : t('googleHelper');
    }
    if (els.googleForm) els.googleForm.hidden = !googleFormOpen || !canManageGoogle;
    if (els.googleSubmitBtn) {
      els.googleSubmitBtn.textContent = hasGoogle ? t('googleUnlinkSubmitBtn') : t('googleLinkSubmitBtn');
    }
  };

  const fetchProfile = async () => {
    const seq = ++fetchSeq;
    loadingProfile = true;
    profileError = false;
    renderProfile();
    try {
      const identitiesPromise = typeof client.getLinkedIdentities === 'function'
        ? client.getLinkedIdentities().catch(() => ({ identities: [] }))
        : Promise.resolve({ identities: [] });
      const [data, identitiesRes] = await Promise.all([
        client.getMyProfile(),
        identitiesPromise,
      ]);
      if (seq !== fetchSeq || !accountUser) return;
      profile = data;
      linkedIdentities = Array.isArray(identitiesRes?.identities) ? identitiesRes.identities : [];
      if (typeof onProfileUpdated === 'function' && data) {
        onProfileUpdated(data);
      }
    } catch (error) {
      if (seq !== fetchSeq) return;
      if (error instanceof SocialSessionError) {
        closeDialog();
        if (typeof onSessionExpired === 'function') onSessionExpired();
        return;
      }
      profileError = true;
    } finally {
      if (seq === fetchSeq) {
        loadingProfile = false;
        renderProfile();
      }
    }
  };

  const openDialog = (triggerEl) => {
    if (!accountUser || !els.dialog) return;
    returnFocusEl = triggerEl || doc.activeElement;
    phoneFormOpen = false;
    emailFormStep = 0;
    googleFormOpen = false;
    if (els.googlePasswordInput) els.googlePasswordInput.value = '';
    setMsg(els.emailStatus, '');
    setMsg(els.phoneStatus, '');
    setMsg(els.googleStatus, '');
    if (typeof els.dialog.showModal === 'function') {
      if (!els.dialog.open) els.dialog.showModal();
    } else {
      els.dialog.open = true;
      els.dialog.setAttribute('open', '');
    }
    els.dialogClose?.focus();
    void fetchProfile();
  };

  const closeDialog = () => {
    fetchSeq += 1;
    phoneFormOpen = false;
    emailFormStep = 0;
    if (els.phonePasswordInput) els.phonePasswordInput.value = '';
    if (els.dialog && els.dialog.open) {
      if (typeof els.dialog.close === 'function') {
        els.dialog.close();
      } else {
        els.dialog.open = false;
        els.dialog.removeAttribute('open');
        restoreFocus();
      }
    }
  };

  const restoreFocus = () => {
    if (returnFocusEl && returnFocusEl.isConnected) {
      returnFocusEl.focus();
    }
    returnFocusEl = null;
  };

  const handleSendEmailLink = async () => {
    setMsg(els.emailStatus, '');
    const email = (els.emailInput?.value || '').trim();
    if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email)) {
      setMsg(els.emailStatus, 'errEmailRequired');
      els.emailInput?.focus();
      return;
    }
    els.emailSendBtn.disabled = true;
    els.emailSendBtn.textContent = t('sending');
    try {
      await client.requestEmailLink(email);
      emailFormStep = 2;
      renderProfile();
      els.emailCodeInput?.focus();
    } catch (error) {
      if (error instanceof SocialSessionError) {
        closeDialog();
        onSessionExpired?.();
        return;
      }
      const mapped = extractAuthApiError(error);
      setMsg(els.emailStatus, mapped.key, mapped.values);
    } finally {
      els.emailSendBtn.disabled = false;
      els.emailSendBtn.textContent = t('sendEmailCodeBtn');
    }
  };

  const handleVerifyEmailLink = async (event) => {
    event.preventDefault();
    if (emailFormStep === 1) {
      await handleSendEmailLink();
      return;
    }
    setMsg(els.emailStatus, '');
    const code = (els.emailCodeInput?.value || '').trim();
    if (!code) {
      setMsg(els.emailStatus, 'errCodeRequired');
      els.emailCodeInput?.focus();
      return;
    }
    els.emailVerifyBtn.disabled = true;
    els.emailVerifyBtn.textContent = t('verifying');
    try {
      const result = await client.verifyEmailLink(code);
      profile = {
        ...profile,
        email: result?.email || els.emailInput?.value?.trim() || profile?.email,
        emailVerified: true,
      };
      emailFormStep = 0;
      if (els.emailInput) els.emailInput.value = '';
      if (els.emailCodeInput) els.emailCodeInput.value = '';
      setMsg(els.emailStatus, 'emailLinkedSuccess', {}, 'success');
      renderProfile();
    } catch (error) {
      if (error instanceof SocialSessionError) {
        closeDialog();
        onSessionExpired?.();
        return;
      }
      const mapped = extractAuthApiError(error);
      setMsg(els.emailStatus, mapped.key, mapped.values);
    } finally {
      els.emailVerifyBtn.disabled = false;
      els.emailVerifyBtn.textContent = t('verifyCodeBtn');
    }
  };

  const handleSavePhone = async (event) => {
    event.preventDefault();
    setMsg(els.phoneStatus, '');
    const phone = (els.phoneInput?.value || '').trim();
    const needsPassword = Boolean(profile?.phone && profile?.passwordSet);
    const password = els.phonePasswordInput?.value || '';

    if (!phone || phone.length > 32) {
      setMsg(els.phoneStatus, 'errPhoneRequired');
      els.phoneInput?.focus();
      return;
    }
    if (needsPassword && !password) {
      setMsg(els.phoneStatus, 'errPasswordRequired');
      els.phonePasswordInput?.focus();
      return;
    }

    els.phoneSaveBtn.disabled = true;
    els.phoneSaveBtn.textContent = t('saving');
    try {
      const updated = await client.linkPhone(phone, needsPassword ? password : null);
      profile = updated;
      phoneFormOpen = false;
      if (els.phoneInput) els.phoneInput.value = '';
      if (els.phonePasswordInput) els.phonePasswordInput.value = '';
      setMsg(els.phoneStatus, 'phoneLinkedSuccess', {}, 'success');
      if (typeof onProfileUpdated === 'function' && updated) {
        onProfileUpdated(updated);
      }
      renderProfile();
    } catch (error) {
      if (error instanceof SocialSessionError) {
        closeDialog();
        onSessionExpired?.();
        return;
      }
      if (error instanceof SocialApiError && error.payload?.error?.code === 'INVALID_CREDENTIALS') {
        setMsg(els.phoneStatus, 'errInvalidCredentials');
        els.phonePasswordInput?.focus();
        return;
      }
      const mapped = extractAuthApiError(error);
      setMsg(els.phoneStatus, mapped.key, mapped.values);
    } finally {
      els.phoneSaveBtn.disabled = false;
      els.phoneSaveBtn.textContent = t('savePhoneBtn');
    }
  };

  function setSignedIn(user, options = {}) {
    accountUser = user || null;
    profile = null;
    loadingProfile = false;
    profileError = false;
    phoneFormOpen = false;
    emailFormStep = 0;
    bannerVisible = Boolean(options.justRegistered);
    if (els.appLinkBanner) {
      els.appLinkBanner.hidden = !bannerVisible;
    }
    if (els.companionCard) {
      els.companionCard.hidden = !accountUser;
    }
    renderQrCodes();
  }

  function clear() {
    accountUser = null;
    profile = null;
    linkedIdentities = [];
    bannerVisible = false;
    if (els.appLinkBanner) els.appLinkBanner.hidden = true;
    if (els.companionCard) els.companionCard.hidden = true;
    closeDialog();
  }

  function applyLanguage(nextLang) {
    lang = nextLang === 'en' ? 'en' : 'vi';
    for (const node of doc.querySelectorAll('[data-account-i18n]')) {
      node.textContent = t(node.dataset.accountI18n);
    }
    for (const node of doc.querySelectorAll('[data-account-placeholder]')) {
      node.placeholder = t(node.dataset.accountPlaceholder);
    }
    for (const node of doc.querySelectorAll('[data-account-aria]')) {
      node.setAttribute('aria-label', t(node.dataset.accountAria));
    }
    for (const node of doc.querySelectorAll('[data-account-status-key]')) {
      const k = node.dataset.accountStatusKey;
      if (k) {
        let vals = {};
        try { vals = JSON.parse(node.dataset.accountStatusValues || '{}'); } catch {}
        node.textContent = t(k, vals);
      }
    }
    updateDownloadLinks();
    renderQrCodes();
    renderProfile();
  }

  const handleGoogleSubmit = async (event) => {
    event.preventDefault();
    setMsg(els.googleStatus, '');
    const password = els.googlePasswordInput?.value || '';
    if (!password) {
      setMsg(els.googleStatus, 'errGooglePasswordRequired');
      els.googlePasswordInput?.focus();
      return;
    }
    const isLinked = linkedIdentities.some((row) => row && row.provider === 'google');
    const customAcquirer = typeof acquireGoogleIdToken === 'function' ? acquireGoogleIdToken : null;
    const configuredClientId = (typeof getGoogleWebClientId === 'function' ? String(getGoogleWebClientId() || '').trim() : '')
      || readGoogleWebClientId(doc);
    if (!isLinked && !customAcquirer && !configuredClientId) {
      setMsg(els.googleStatus, 'errGoogleNotConfigured', {}, 'info');
      return;
    }
    if (els.googleSubmitBtn) {
      els.googleSubmitBtn.disabled = true;
      els.googleSubmitBtn.textContent = t(isLinked ? 'googleUnlinking' : 'googleLinking');
    }
    try {
      if (isLinked) {
        await client.unlinkGoogle(password);
        linkedIdentities = linkedIdentities.filter((row) => !row || row.provider !== 'google');
        googleFormOpen = false;
        if (els.googlePasswordInput) els.googlePasswordInput.value = '';
        setMsg(els.googleStatus, 'googleUnlinkedSuccess', {}, 'success');
      } else {
        const nonceRes = await client.requestGoogleLinkNonce();
        const nonce = nonceRes?.nonce;
        if (!nonce) throw new Error('GOOGLE_FAILED');
        const idToken = await acquireGoogleOidcToken({
          document: doc,
          window: win,
          nonce,
          clientId: configuredClientId,
          customAcquirer,
        });
        await client.linkGoogle(idToken, nonce, password);
        const refreshed = typeof client.getLinkedIdentities === 'function'
          ? await client.getLinkedIdentities().catch(() => null)
          : null;
        if (Array.isArray(refreshed?.identities)) {
          linkedIdentities = refreshed.identities;
        } else {
          linkedIdentities = [{ provider: 'google', email: profile?.email || null }];
        }
        googleFormOpen = false;
        if (els.googlePasswordInput) els.googlePasswordInput.value = '';
        setMsg(els.googleStatus, 'googleLinkedSuccess', {}, 'success');
      }
      renderProfile();
    } catch (error) {
      if (error instanceof SocialSessionError) {
        closeDialog();
        onSessionExpired?.();
        return;
      }
      if (error instanceof SocialApiError) {
        const code = error.payload?.error?.code;
        if (code === 'WRONG_PASSWORD' || code === 'INVALID_CREDENTIALS') {
          setMsg(els.googleStatus, 'errInvalidCredentials');
          els.googlePasswordInput?.focus();
          return;
        }
        if (code === 'GOOGLE_ALREADY_LINKED' || code === 'GOOGLE_ACCOUNT_ALREADY_LINKED') {
          setMsg(els.googleStatus, 'errGoogleAlreadyLinked');
          return;
        }
        if (code === 'LAST_SIGN_IN_METHOD') {
          setMsg(els.googleStatus, 'errGoogleLastMethod');
          return;
        }
        if (code === 'NOT_FOUND') {
          setMsg(els.googleStatus, 'errGoogleUnavailable');
          return;
        }
        const mapped = extractAuthApiError(error);
        setMsg(els.googleStatus, mapped.key, mapped.values);
        return;
      }
      const key = error?.message === 'GOOGLE_NOT_CONFIGURED'
        ? 'errGoogleNotConfigured'
        : error?.message === 'GOOGLE_POPUP_BLOCKED'
          ? 'errGooglePopupBlocked'
          : error?.message === 'GOOGLE_CANCELLED'
            ? 'errGoogleCancelled'
            : 'errGoogleFailed';
      setMsg(els.googleStatus, key, {}, key === 'errGoogleCancelled' || key === 'errGoogleNotConfigured' ? 'info' : '');
    } finally {
      if (els.googleSubmitBtn) {
        els.googleSubmitBtn.disabled = false;
        renderProfile();
      }
    }
  };

  els.sessionUserPill?.addEventListener('click', () => openDialog(els.sessionUserPill));
  els.appLinkBannerBtn?.addEventListener('click', () => openDialog(els.appLinkBannerBtn));
  els.companionManageBtn?.addEventListener('click', () => openDialog(els.companionManageBtn));
  els.appLinkBannerDismiss?.addEventListener('click', () => {
    bannerVisible = false;
    if (els.appLinkBanner) els.appLinkBanner.hidden = true;
  });

  els.dialogClose?.addEventListener('click', closeDialog);
  els.dialogRetryBtn?.addEventListener('click', () => void fetchProfile());
  els.dialog?.addEventListener('close', () => {
    fetchSeq += 1;
    restoreFocus();
  });
  els.dialog?.addEventListener('keydown', (event) => {
    if (event.key === 'Escape' && typeof els.dialog.showModal !== 'function') {
      event.preventDefault();
      closeDialog();
    }
  });

  els.emailToggleBtn?.addEventListener('click', () => {
    setMsg(els.emailStatus, '');
    emailFormStep = emailFormStep === 0 ? 1 : 0;
    if (emailFormStep === 1 && profile?.email && els.emailInput && !els.emailInput.value) {
      els.emailInput.value = profile.email;
    }
    renderProfile();
    if (emailFormStep === 1) els.emailInput?.focus();
  });
  els.emailCancelBtn?.addEventListener('click', () => {
    emailFormStep = 0;
    setMsg(els.emailStatus, '');
    renderProfile();
    els.emailToggleBtn?.focus();
  });
  els.emailSendBtn?.addEventListener('click', () => void handleSendEmailLink());
  els.emailForm?.addEventListener('submit', (e) => void handleVerifyEmailLink(e));

  els.phoneToggleBtn?.addEventListener('click', () => {
    setMsg(els.phoneStatus, '');
    phoneFormOpen = !phoneFormOpen;
    renderProfile();
    if (phoneFormOpen) els.phoneInput?.focus();
  });
  els.phoneCancelBtn?.addEventListener('click', () => {
    phoneFormOpen = false;
    if (els.phonePasswordInput) els.phonePasswordInput.value = '';
    setMsg(els.phoneStatus, '');
    renderProfile();
    els.phoneToggleBtn?.focus();
  });
  els.phoneForm?.addEventListener('submit', (e) => void handleSavePhone(e));

  els.googleToggleBtn?.addEventListener('click', () => {
    setMsg(els.googleStatus, '');
    googleFormOpen = !googleFormOpen;
    renderProfile();
    if (googleFormOpen) els.googlePasswordInput?.focus();
  });
  els.googleCancelBtn?.addEventListener('click', () => {
    googleFormOpen = false;
    if (els.googlePasswordInput) els.googlePasswordInput.value = '';
    setMsg(els.googleStatus, '');
    renderProfile();
    els.googleToggleBtn?.focus();
  });
  els.googleForm?.addEventListener('submit', (e) => void handleGoogleSubmit(e));

  return {
    setSignedIn,
    clear,
    openDialog,
    closeDialog,
    applyLanguage,
    syncGoogleVisibility: renderProfile,
  };
}
