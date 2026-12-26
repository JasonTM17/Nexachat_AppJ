import { resolveCopy } from './i18n/registry.js';
import { SocialApiError, SocialSessionError } from './social-client.js';
import { acquireGoogleOidcToken, extractAuthApiError, formatAuthCopy, readGoogleWebClientId } from './social-auth.js';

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
    bannerBody: 'Bạn có thể bổ sung hoặc xem lại các phương thức đăng nhập của tài khoản.',
    bannerBodyPhone: 'NexaChat chưa hỗ trợ gửi mã SMS. Hãy thêm và xác minh email trong Quản lý tài khoản để khôi phục mật khẩu hoặc xóa tài khoản trên web khi mất thiết bị.',
    bannerLinkBtn: 'Quản lý tài khoản',
    bannerDismiss: 'Đóng thông báo',
    companionTitle: 'NexaChat Android',
    companionManageBtn: 'Quản lý liên kết',
    companionDownloadBtn: 'Tải APK',
    botsSection: 'Bot & tự động hóa',
    botsCardTitle: 'Bot của tôi',
    botsCardBody: 'Tạo bot, quản lý token, danh sách lệnh và webhook.',
    botsOpenBtn: 'Mở Bot của tôi',
    deleteAccountLink: 'Xóa tài khoản',
    qrCaption: 'Quét mã để mở trang tải chính thức',
    qrAria: 'Mã QR tải ứng dụng NexaChat Android tại nexachat.io.vn',
    dialogTitle: 'Tài khoản & Liên kết NexaChat',
    dialogSubtitle: 'Thông tin định danh dùng chung giữa NexaChat Social và ứng dụng Android.',
    loadingProfile: 'Đang tải thông tin tài khoản…',
    loadingLinks: 'Đang tải liên kết Google…', failedLinks: 'Chưa tải được liên kết Google.',
    retryProfile: 'Thử lại',
    dialogRetryBtn: 'Thử lại',
    profileLoadError: 'Không tải được hồ sơ tài khoản.',
    profileSection: 'Hồ sơ công khai',
    profileNameLabel: 'Tên hiển thị',
    profileBioLabel: 'Tiểu sử',
    profileBioPlaceholder: 'Giới thiệu ngắn về bạn (tối đa 280 ký tự)…',
    profileSaveBtn: 'Lưu hồ sơ',
    profileSaving: 'Đang lưu…',
    profileSavedSuccess: 'Đã cập nhật hồ sơ.',
    errProfileNameRequired: 'Tên hiển thị không được để trống.',
    errProfileSaveFailed: 'Không lưu được hồ sơ. Thử lại sau.',
    identitySection: 'Phương thức đăng nhập & liên kết',
    emailLabel: 'Email đăng nhập',
    phoneLabel: 'Số điện thoại',
    googleLabel: 'Tài khoản Google',
    statusVerified: 'Đã xác minh',
    statusLinked: 'Đã liên kết',
    statusUnlinked: 'Chưa liên kết',
    emailUnverifiedValue: '{email} (chưa xác minh)',
    addEmailBtn: 'Liên kết email',
    replaceEmailBtn: 'Đổi email',
    verifyEmailBtn: 'Xác minh email',
    addPhoneBtn: 'Thêm số',
    replacePhoneBtn: 'Thay đổi',
    googleHelper: 'Đăng nhập một chạm qua Google trên thiết bị đã cấu hình.',
    emailInputLabel: 'Địa chỉ email mới',
    emailInputPlaceholder: 'ban@example.com',
    emailPasswordLabel: 'Mật khẩu hiện tại (bắt buộc khi đổi email)',
    emailPasswordlessHint: 'Tài khoản này không dùng mật khẩu. Hãy xác nhận bằng tài khoản Google đã liên kết để đổi email.',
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
    closeDialog: 'Đóng',
    errInvalidCredentials: 'Mật khẩu hiện tại chưa đúng.',
    errPhoneRequired: 'Nhập số điện thoại hợp lệ.',
    errEmailRequired: 'Nhập địa chỉ email hợp lệ.',
    errEmailPasswordRequired: 'Nhập mật khẩu hiện tại để đổi email.',
    errEmailReauthRequired: 'Tài khoản này không dùng mật khẩu. Hãy xác nhận bằng tài khoản Google đã liên kết để đổi email.',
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
    errMailUnavailable: 'Chưa gửi được mã xác minh qua email. Hãy thử lại sau.',
    errGoogleNotConfigured: 'Chưa hỗ trợ liên kết Google trên web.',
    errGoogleUnavailable: 'Hiện chưa quản lý được liên kết Google. Hãy thử lại sau.',
    errGoogleFailed: 'Không thể xác thực tài khoản Google. Vui lòng thử lại.',
    errGoogleCancelled: 'Đã hủy liên kết Google.',
    errGooglePopupBlocked: 'Trình duyệt đang chặn popup Google. Hãy cho phép popup rồi thử lại.',
  },
  en: {
    bannerTitle: 'Your NexaChat account is ready',
    bannerBody: 'Review or add ways to sign in to your account.',
    bannerBodyPhone: 'NexaChat does not send SMS codes yet. Add and verify an email in Manage account so you can reset your password or delete your account on the web if you lose your device.',
    bannerLinkBtn: 'Manage account',
    bannerDismiss: 'Dismiss banner',
    companionTitle: 'NexaChat for Android',
    companionManageBtn: 'Manage sign-in methods',
    companionDownloadBtn: 'Get APK',
    botsSection: 'Bots & automation',
    botsCardTitle: 'My bots',
    botsCardBody: 'Create bots, manage tokens, slash commands, and webhooks.',
    botsOpenBtn: 'Open My bots',
    deleteAccountLink: 'Delete account',
    qrCaption: 'Scan to open the official download page',
    qrAria: 'QR code to download NexaChat Android at nexachat.io.vn',
    dialogTitle: 'NexaChat Account & App Linking',
    dialogSubtitle: 'Unified sign-in methods shared between NexaChat Social and the Android app.',
    loadingProfile: 'Loading account profile…',
    loadingLinks: 'Loading Google connection…', failedLinks: 'Could not load Google connection.',
    retryProfile: 'Retry',
    dialogRetryBtn: 'Retry',
    profileLoadError: 'Could not load your account profile.',
    profileSection: 'Public profile',
    profileNameLabel: 'Display name',
    profileBioLabel: 'Bio',
    profileBioPlaceholder: 'A short intro about you (max 280 chars)…',
    profileSaveBtn: 'Save profile',
    profileSaving: 'Saving…',
    profileSavedSuccess: 'Profile updated.',
    errProfileNameRequired: 'Display name cannot be blank.',
    errProfileSaveFailed: 'Could not save your profile. Try again later.',
    identitySection: 'Sign-in & linking methods',
    emailLabel: 'Sign-in email',
    phoneLabel: 'Phone number',
    googleLabel: 'Google account',
    statusVerified: 'Verified',
    statusLinked: 'Linked',
    statusUnlinked: 'Not linked',
    emailUnverifiedValue: '{email} (unverified)',
    addEmailBtn: 'Link email',
    replaceEmailBtn: 'Change email',
    verifyEmailBtn: 'Verify email',
    addPhoneBtn: 'Add phone',
    replacePhoneBtn: 'Change',
    googleHelper: 'One-tap sign-in with Google on configured devices.',
    emailInputLabel: 'New email address',
    emailInputPlaceholder: 'you@example.com',
    emailPasswordLabel: 'Current password (required to change email)',
    emailPasswordlessHint: 'This account does not use a password. Confirm with your linked Google account to change your email.',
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
    closeDialog: 'Close',
    errInvalidCredentials: 'Current password is incorrect.',
    errPhoneRequired: 'Enter a valid phone number.',
    errEmailRequired: 'Enter a valid email address.',
    errEmailPasswordRequired: 'Enter your current password to change your email.',
    errEmailReauthRequired: 'This account does not use a password. Confirm with your linked Google account to change your email.',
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
    errMailUnavailable: 'Could not send the email verification code. Try again later.',
    errGoogleNotConfigured: 'Google linking is unavailable on the web.',
    errGoogleUnavailable: 'Could not manage your Google connection right now. Try again later.',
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
  onOpenBots,
}) {
  const $ = (id) => doc.getElementById(id);

  let lang = 'vi';
  let accountUser = null;
  let profile = null;
  // Public fields only, kept in memory for this signed-in session.
  let profileDraft = null;
  let backdropPress = null;
  let linkedIdentities = [];
  let linkStatus = null;
  let loadingProfile = false;
  let profileError = false;
  let phoneFormOpen = false;
  let emailFormStep = 0; // 0: closed, 1: enter email, 2: verify code
  let googleFormOpen = false;
  let returnFocusEl = null;
  let bannerVisible = false;
  let bannerMethod = '';
  let fetchSeq = 0;
  let emailFlowSeq = 0;
  let phoneFlowSeq = 0;
  let googleFlowSeq = 0;
  let sessionEpoch = 0;
  let dialogSeq = 0;
  let emailSending = false;
  let phoneSaving = false;
  let googleSaving = false;
  let profileSaving = false;

  const els = {
    sessionUserPill: $('session-user-pill'),
    appLinkBanner: $('app-link-banner'),
    appLinkBannerBtn: $('app-link-banner-open'),
    appLinkBannerDismiss: $('app-link-banner-dismiss'),
    settingsDisclosure: $('settings-disclosure'),
    settingsTrigger: $('settings-trigger'),
    companionManageBtn: $('companion-manage-btn'),
    companionDownloadBtn: $('companion-download-btn'),
    deleteAccountLink: $('settings-delete-account'),
    companionQrSlot: $('companion-qr-slot'),
    botsOpenBtn: $('account-bots-open'),

    dialog: $('account-dialog'),
    dialogClose: $('account-dialog-close'),
    dialogAvatar: $('account-dialog-avatar'),
    dialogName: $('account-dialog-name'),
    dialogSub: $('account-dialog-sub'),
    dialogLoading: $('account-dialog-loading'),
    dialogErrorBox: $('account-dialog-error-box'),
    dialogRetryBtn: $('account-dialog-retry'),
    dialogBody: $('account-dialog-body'),

    profileForm: $('account-profile-form'),
    profileNameInput: $('account-profile-name'),
    profileBioInput: $('account-profile-bio'),
    profileBioCounter: $('account-bio-counter'),
    profileSaveBtn: $('account-profile-save'),
    profileStatus: $('account-profile-status'),

    emailValue: $('account-email-value'),
    emailBadge: $('account-email-badge'),
    emailToggleBtn: $('account-email-toggle'),
    emailForm: $('account-email-form'),
    emailStep1: $('account-email-step1'),
    emailStep2: $('account-email-step2'),
    emailInput: $('account-email-input'),
    emailPasswordWrap: $('account-email-password-wrap'),
    emailPasswordInput: $('account-email-password'),
    emailPasswordlessHint: $('account-email-passwordless-hint'),
    emailSendBtn: $('account-email-send'),
    emailCodeInput: $('account-email-code'),
    emailVerifyBtn: $('account-email-verify'),
    emailBackBtn: $('account-email-back'),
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
  };

  const t = (key, values = {}) => {
    const dict = resolveCopy(ACCOUNT_TEXT, lang, 'account');
    let out = dict[key] || ACCOUNT_TEXT.vi[key];
    if (!out) return formatAuthCopy(lang, key, values) ?? formatAuthCopy(lang, 'errGeneric');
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

  let qrModuleLoad = null;
  let qrRenderSeq = 0;
  const renderAndroidQr = () => {
    if (!els.companionQrSlot) return;
    // The QR encoder is a separate lazy chunk: the idle-prefetched account
    // shell must not pull it until the Account dialog (its only home) opens.
    const url = 'https://nexachat.io.vn/download.html#lang-' + lang;
    const aria = t('qrAria');
    const seq = ++qrRenderSeq;
    if (!qrModuleLoad) {
      qrModuleLoad = import('./social-qr.js')
        .then(({ buildQrSvg }) => buildQrSvg)
        .catch((error) => { qrModuleLoad = null; throw error; });
    }
    void qrModuleLoad.then((buildQrSvg) => {
      if (seq !== qrRenderSeq || !els.companionQrSlot) return;
      try {
        els.companionQrSlot.replaceChildren(buildQrSvg(doc, url, aria));
      } catch {
        // The download URL is a fixed same-origin path within the QR limit.
      }
    }).catch(() => {});
  };
  const renderAndroidDownload = () => {
    const href = '/download.html#lang-' + lang;
    if (els.companionDownloadBtn) els.companionDownloadBtn.href = href;
    if (els.deleteAccountLink) els.deleteAccountLink.href = '/delete-account.html#lang-' + lang;
    if (els.dialog?.open) renderAndroidQr();
  };

  // Unconditionally re-enable every submit button whose saving flag is false,
  // so a cancelled/closed dialog never leaves a button permanently disabled.
  const syncSavingButtons = () => {
    if (!emailSending) {
      if (els.emailInput) els.emailInput.disabled = false;
      if (els.emailSendBtn) {
        els.emailSendBtn.disabled = false;
        els.emailSendBtn.textContent = t('sendEmailCodeBtn');
      }
      if (els.emailVerifyBtn) {
        els.emailVerifyBtn.disabled = false;
        els.emailVerifyBtn.textContent = t('verifyCodeBtn');
      }
    }
    if (!phoneSaving && els.phoneSaveBtn) {
      els.phoneSaveBtn.disabled = false;
      els.phoneSaveBtn.textContent = t('savePhoneBtn');
    }
    if (!googleSaving && els.googleSubmitBtn) {
      els.googleSubmitBtn.disabled = false;
    }
    if (!profileSaving && els.profileSaveBtn) {
      els.profileSaveBtn.disabled = false;
      els.profileSaveBtn.textContent = t('profileSaveBtn');
    }
  };

  const resetDialogSaves = () => {
    dialogSeq += 1;
    fetchSeq += 1;
    emailFlowSeq += 1;
    phoneFlowSeq += 1;
    googleFlowSeq += 1;
    emailSending = false;
    phoneSaving = false;
    googleSaving = false;
    profileSaving = false;
    syncSavingButtons();
  };

  const renderProfile = () => {
    syncSavingButtons();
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

    if (els.profileNameInput && doc.activeElement !== els.profileNameInput) {
      els.profileNameInput.value = profileDraft?.displayName ?? profile.displayName ?? '';
    }
    if (els.profileBioInput && doc.activeElement !== els.profileBioInput) {
      els.profileBioInput.value = profileDraft?.bio ?? profile.bio ?? '';
    }
    if (els.profileBioCounter && els.profileBioInput) {
      els.profileBioCounter.textContent = `${els.profileBioInput.value.length}/280`;
    }
    if (els.profileSaveBtn) {
      els.profileSaveBtn.disabled = profileSaving;
      els.profileSaveBtn.textContent = profileSaving ? t('profileSaving') : t('profileSaveBtn');
    }

    // Email row
    const hasEmail = Boolean(profile.email);
    const verified = Boolean(profile.emailVerified);
    if (els.emailValue) {
      els.emailValue.textContent = hasEmail
        ? (verified ? profile.email : t('emailUnverifiedValue', { email: profile.email }))
        : t('statusUnlinked');
    }
    if (els.emailBadge) {
      els.emailBadge.hidden = !verified;
      els.emailBadge.textContent = verified ? t('statusVerified') : t('statusUnlinked');
      els.emailBadge.classList.toggle('is-verified', verified);
    }
    if (els.emailToggleBtn) {
      els.emailToggleBtn.setAttribute('aria-expanded', String(emailFormStep !== 0));
      els.emailToggleBtn.hidden = false;
      els.emailToggleBtn.textContent = verified ? t('replaceEmailBtn') : hasEmail ? t('verifyEmailBtn') : t('addEmailBtn');
    }
    if (els.emailForm) els.emailForm.hidden = emailFormStep === 0;
    if (els.emailStep1) els.emailStep1.hidden = emailFormStep !== 1;
    if (els.emailStep2) els.emailStep2.hidden = emailFormStep !== 2;
    if (els.emailPasswordWrap) els.emailPasswordWrap.hidden = !profile.passwordSet;
    if (els.emailPasswordlessHint) els.emailPasswordlessHint.hidden = Boolean(profile.passwordSet);

    // Phone row
    const hasPhone = Boolean(profile.phone);
    if (els.phoneValue) {
      els.phoneValue.textContent = hasPhone ? formatPhoneDisplay(profile.phone) : t('statusUnlinked');
    }
    if (els.phoneBadge) {
      els.phoneBadge.hidden = !hasPhone;
      els.phoneBadge.textContent = hasPhone ? t('statusLinked') : t('statusUnlinked');
      els.phoneBadge.classList.toggle('is-verified', hasPhone);
    }
    if (els.phoneToggleBtn) {
      els.phoneToggleBtn.setAttribute('aria-expanded', String(phoneFormOpen));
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
    if ($('identities-state')) {
      $('identities-state').hidden = !linkStatus;
      $('identities-message').textContent = linkStatus ? t(linkStatus) : '';
      $('identities-retry').hidden = linkStatus !== 'failedLinks';
    }
    const hideRedundantGoogleRow = Boolean(linkStatus) || (!hasGoogle && (!googleAvailable || verified));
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
      els.googleBadge.hidden = !(hasGoogle && googleIdentity.email);
      els.googleBadge.textContent = hasGoogle ? t('statusLinked') : t('statusUnlinked');
      els.googleBadge.classList.toggle('is-verified', hasGoogle);
    }
    if (els.googleToggleBtn) {
      els.googleToggleBtn.setAttribute('aria-expanded', String(googleFormOpen && canManageGoogle));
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

  const loadLinks = async (seq) => {
    linkStatus = 'loadingLinks';
    if (profile) renderProfile();
    try {
      const result = await client.getLinkedIdentities();
      if (seq !== fetchSeq || !accountUser) return;
      if (!Array.isArray(result?.identities)) throw new Error('identities');
      linkedIdentities = result.identities;
      linkStatus = null;
    } catch (error) {
      if (seq !== fetchSeq || !accountUser) return;
      if (error instanceof SocialSessionError) {
        closeDialog();
        onSessionExpired?.();
        return;
      }
      linkStatus = 'failedLinks';
    }
    if (profile) renderProfile();
  };
  $('identities-retry')?.addEventListener('click', () => void loadLinks(fetchSeq));

  const fetchProfile = async () => {
    const seq = ++fetchSeq;
    loadingProfile = true;
    profileError = false;
    renderProfile();
    try {
      linkStatus = null;
      linkedIdentities = [];
      if (typeof client.getLinkedIdentities === 'function') void loadLinks(seq);
      const data = await client.getMyProfile();
      if (seq !== fetchSeq || !accountUser) return;
      profile = data;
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
    if (els.emailPasswordInput) els.emailPasswordInput.value = '';
    if (els.googlePasswordInput) els.googlePasswordInput.value = '';
    setMsg(els.emailStatus, '');
    setMsg(els.phoneStatus, '');
    setMsg(els.googleStatus, '');
    setMsg(els.profileStatus, '');
    if (typeof els.dialog.showModal === 'function') {
      if (!els.dialog.open) els.dialog.showModal();
    } else {
      els.dialog.open = true;
      els.dialog.setAttribute('open', '');
    }
    els.dialog.scrollTop = 0;
    renderAndroidQr();
    els.dialogClose?.focus({ preventScroll: true });
    void fetchProfile();
  };

  const resetSensitiveFields = () => {
    backdropPress = null;
    phoneFormOpen = false;
    emailFormStep = 0;
    googleFormOpen = false;
    if (els.emailPasswordInput) els.emailPasswordInput.value = '';
    if (els.emailCodeInput) els.emailCodeInput.value = '';
    if (els.phonePasswordInput) els.phonePasswordInput.value = '';
    if (els.googlePasswordInput) els.googlePasswordInput.value = '';
  };

  const closeDialog = () => {
    fetchSeq += 1;
    emailFlowSeq += 1;
    dialogSeq += 1;
    emailSending = false;
    phoneSaving = false;
    googleSaving = false;
    profileSaving = false;
    resetSensitiveFields();
    syncSavingButtons();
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
    if (emailSending) return;
    const seq = ++emailFlowSeq;
    const dlg = dialogSeq;
    setMsg(els.emailStatus, '');
    const email = (els.emailInput?.value || '').trim();
    if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email)) {
      setMsg(els.emailStatus, 'errEmailRequired');
      els.emailInput?.focus();
      return;
    }
    const requiresPassword = Boolean(profile?.passwordSet);
    const password = requiresPassword ? (els.emailPasswordInput?.value || '') : '';
    if (requiresPassword && !password) {
      setMsg(els.emailStatus, 'errEmailPasswordRequired');
      els.emailPasswordInput?.focus();
      return;
    }
    emailSending = true;
    els.emailSendBtn.disabled = true;
    els.emailSendBtn.textContent = t('sending');
    if (els.emailInput) els.emailInput.disabled = true;
    const epoch = sessionEpoch;
    const active = () => epoch === sessionEpoch && seq === emailFlowSeq && dlg === dialogSeq;
    try {
      const clientId = (typeof getGoogleWebClientId === 'function' ? String(getGoogleWebClientId() || '').trim() : '')
        || readGoogleWebClientId(doc);
      let proof;
      if (profile?.passwordSet === false && (clientId || typeof acquireGoogleIdToken === 'function')) {
        const challenge = await client.requestGoogleLinkNonce(email);
        if (!active()) return;
        const nonce = challenge?.nonce;
        if (!nonce) throw new Error('GOOGLE_FAILED');
        const idToken = await acquireGoogleOidcToken({
          document: doc,
          window: win,
          nonce,
          clientId,
          customAcquirer: acquireGoogleIdToken,
        });
        if (!active()) return;
        if (!idToken) throw new Error('GOOGLE_FAILED');
        proof = { googleIdToken: idToken, googleNonce: nonce };
      }
      await client.requestEmailLink(email, requiresPassword ? password : undefined, proof);
      if (seq !== emailFlowSeq || dlg !== dialogSeq) return;
      if (els.emailPasswordInput) els.emailPasswordInput.value = '';
      emailFormStep = 2;
      renderProfile();
      els.emailCodeInput?.focus();
    } catch (error) {
      if (seq !== emailFlowSeq || dlg !== dialogSeq) return;
      if (error instanceof SocialSessionError) {
        closeDialog();
        onSessionExpired?.();
        return;
      }
      if (!requiresPassword && !(error instanceof SocialApiError)) {
        const key = error?.message === 'GOOGLE_POPUP_BLOCKED'
          ? 'errGooglePopupBlocked'
          : error?.message === 'GOOGLE_CANCELLED'
            ? 'errGoogleCancelled'
            : 'errGoogleFailed';
        setMsg(els.emailStatus, key, {}, key === 'errGoogleCancelled' ? 'info' : '');
        return;
      }
      const code = error instanceof SocialApiError ? error.payload?.error?.code : null;
      if (code === 'REAUTH_REQUIRED' || code === 'PASSWORD_REQUIRED' || code === 'NO_PASSWORD_SET') {
        if (els.emailPasswordInput) els.emailPasswordInput.value = '';
        setMsg(els.emailStatus, 'errEmailReauthRequired', {}, 'info');
        return;
      }
      if (code === 'WRONG_PASSWORD' || code === 'INVALID_CREDENTIALS') {
        setMsg(els.emailStatus, 'errInvalidCredentials');
        els.emailPasswordInput?.focus();
        return;
      }
      const mapped = extractAuthApiError(error);
      setMsg(els.emailStatus, mapped.key, mapped.values);
    } finally {
      if (seq === emailFlowSeq && dlg === dialogSeq) {
        emailSending = false;
        if (els.emailInput) els.emailInput.disabled = false;
        if (els.emailSendBtn) {
          els.emailSendBtn.disabled = false;
          els.emailSendBtn.textContent = t('sendEmailCodeBtn');
        }
      }
    }
  };

  const handleVerifyEmailLink = async (event) => {
    event.preventDefault();
    if (emailSending) return;
    if (emailFormStep === 1) {
      await handleSendEmailLink();
      return;
    }
    const seq = emailFlowSeq;
    const dlg = dialogSeq;
    setMsg(els.emailStatus, '');
    const code = (els.emailCodeInput?.value || '').trim();
    if (!code) {
      setMsg(els.emailStatus, 'errCodeRequired');
      els.emailCodeInput?.focus();
      return;
    }
    emailSending = true;
    els.emailVerifyBtn.disabled = true;
    els.emailVerifyBtn.textContent = t('verifying');
    try {
      const result = await client.verifyEmailLink(code);
      if (seq !== emailFlowSeq || dlg !== dialogSeq) return;
      profile = {
        ...profile,
        email: result?.email || els.emailInput?.value?.trim() || profile?.email,
        emailVerified: true,
      };
      emailFormStep = 0;
      if (els.emailInput) els.emailInput.value = '';
      if (els.emailCodeInput) els.emailCodeInput.value = '';
      if (els.emailPasswordInput) els.emailPasswordInput.value = '';
      setMsg(els.emailStatus, 'emailLinkedSuccess', {}, 'success');
      renderProfile();
    } catch (error) {
      if (seq !== emailFlowSeq || dlg !== dialogSeq) return;
      if (error instanceof SocialSessionError) {
        closeDialog();
        onSessionExpired?.();
        return;
      }
      const mapped = extractAuthApiError(error);
      setMsg(els.emailStatus, mapped.key, mapped.values);
    } finally {
      if (seq === emailFlowSeq && dlg === dialogSeq) {
        emailSending = false;
        if (els.emailVerifyBtn) {
          els.emailVerifyBtn.disabled = false;
          els.emailVerifyBtn.textContent = t('verifyCodeBtn');
        }
      }
    }
  };

  const handleSavePhone = async (event) => {
    event.preventDefault();
    if (phoneSaving) return;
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

    const epoch = sessionEpoch;
    const seq = dialogSeq;
    const formSeq = ++phoneFlowSeq;
    phoneSaving = true;
    els.phoneSaveBtn.disabled = true;
    els.phoneSaveBtn.textContent = t('saving');
    try {
      const updated = await client.linkPhone(phone, needsPassword ? password : null);
      if (epoch !== sessionEpoch || seq !== dialogSeq || formSeq !== phoneFlowSeq) return;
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
      if (epoch !== sessionEpoch || seq !== dialogSeq || formSeq !== phoneFlowSeq) return;
      if (error instanceof SocialSessionError) {
        closeDialog();
        onSessionExpired?.();
        return;
      }
      const phoneErrCode = error instanceof SocialApiError ? error.payload?.error?.code : null;
      if (phoneErrCode === 'INVALID_CREDENTIALS' || phoneErrCode === 'WRONG_PASSWORD') {
        setMsg(els.phoneStatus, 'errInvalidCredentials');
        els.phonePasswordInput?.focus();
        return;
      }
      const mapped = extractAuthApiError(error);
      setMsg(els.phoneStatus, mapped.key, mapped.values);
    } finally {
      if (epoch === sessionEpoch && seq === dialogSeq && formSeq === phoneFlowSeq) {
        phoneSaving = false;
        if (els.phoneSaveBtn) {
          els.phoneSaveBtn.disabled = false;
          els.phoneSaveBtn.textContent = t('savePhoneBtn');
        }
      }
    }
  };

  function setSignedIn(user, options = {}) {
    sessionEpoch += 1;
    profileDraft = null;
    resetDialogSaves();
    accountUser = user || null;
    profile = null;
    loadingProfile = false;
    profileError = false;
    phoneFormOpen = false;
    emailFormStep = 0;
    if (els.emailPasswordInput) els.emailPasswordInput.value = '';
    bannerVisible = Boolean(options.justRegistered);
    bannerMethod = bannerVisible && options.method === 'phone' ? 'phone' : '';
    renderBannerCopy();
    if (els.appLinkBanner) {
      els.appLinkBanner.hidden = !bannerVisible;
    }
    if (els.companionManageBtn) els.companionManageBtn.hidden = !accountUser;
  }

  function clear() {
    sessionEpoch += 1;
    profileDraft = null;
    if (els.profileNameInput) els.profileNameInput.value = '';
    if (els.profileBioInput) els.profileBioInput.value = '';
    resetDialogSaves();
    profileSaving = false;
    phoneSaving = false;
    googleSaving = false;
    fetchSeq += 1;
    emailFlowSeq += 1;
    accountUser = null;
    profile = null;
    linkedIdentities = [];
    phoneFormOpen = false;
    emailFormStep = 0;
    googleFormOpen = false;
    bannerVisible = false;
    bannerMethod = '';
    renderBannerCopy();
    if (els.emailInput) els.emailInput.value = '';
    if (els.emailPasswordInput) els.emailPasswordInput.value = '';
    if (els.emailCodeInput) els.emailCodeInput.value = '';
    if (els.phoneInput) els.phoneInput.value = '';
    if (els.phonePasswordInput) els.phonePasswordInput.value = '';
    if (els.googlePasswordInput) els.googlePasswordInput.value = '';
    if (els.appLinkBanner) els.appLinkBanner.hidden = true;
    if (els.companionManageBtn) els.companionManageBtn.hidden = true;
    closeDialog();
  }

  function renderBannerCopy() {
    const bodyNode = typeof els.appLinkBanner?.querySelector === 'function'
      ? els.appLinkBanner.querySelector('[data-account-i18n="bannerBody"]')
      : null;
    if (bodyNode) {
      bodyNode.textContent = t(bannerMethod === 'phone' ? 'bannerBodyPhone' : 'bannerBody');
    }
  }

  function applyLanguage(nextLang) {
    lang = nextLang === 'en' ? 'en' : 'vi';
    for (const node of doc.querySelectorAll('[data-account-i18n]')) {
      node.textContent = t(node.dataset.accountI18n);
    }
    renderBannerCopy();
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
    renderAndroidDownload();
    renderProfile();
  }

  const handleGoogleSubmit = async (event) => {
    event.preventDefault();
    if (googleSaving || linkStatus) return;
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
    const epoch = sessionEpoch;
    const seq = dialogSeq;
    const formSeq = ++googleFlowSeq;
    googleSaving = true;
    if (els.googleSubmitBtn) {
      els.googleSubmitBtn.disabled = true;
      els.googleSubmitBtn.textContent = t(isLinked ? 'googleUnlinking' : 'googleLinking');
    }
    try {
      if (isLinked) {
        await client.unlinkGoogle(password);
        if (epoch !== sessionEpoch || seq !== dialogSeq || formSeq !== googleFlowSeq) return;
        linkedIdentities = linkedIdentities.filter((row) => !row || row.provider !== 'google');
        googleFormOpen = false;
        if (els.googlePasswordInput) els.googlePasswordInput.value = '';
        setMsg(els.googleStatus, 'googleUnlinkedSuccess', {}, 'success');
      } else {
        const nonceRes = await client.requestGoogleLinkNonce();
        if (epoch !== sessionEpoch || seq !== dialogSeq || formSeq !== googleFlowSeq) return;
        const nonce = nonceRes?.nonce;
        if (!nonce) throw new Error('GOOGLE_FAILED');
        const idToken = await acquireGoogleOidcToken({
          document: doc,
          window: win,
          nonce,
          clientId: configuredClientId,
          customAcquirer,
        });
        if (epoch !== sessionEpoch || seq !== dialogSeq || formSeq !== googleFlowSeq) return;
        await client.linkGoogle(idToken, nonce, password);
        if (epoch !== sessionEpoch || seq !== dialogSeq || formSeq !== googleFlowSeq) return;
        const refreshed = typeof client.getLinkedIdentities === 'function'
          ? await client.getLinkedIdentities().catch(() => null)
          : null;
        if (epoch !== sessionEpoch || seq !== dialogSeq || formSeq !== googleFlowSeq) return;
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
      if (epoch !== sessionEpoch || seq !== dialogSeq || formSeq !== googleFlowSeq) return;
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
      if (epoch === sessionEpoch && seq === dialogSeq && formSeq === googleFlowSeq) {
        googleSaving = false;
        if (els.googleSubmitBtn) {
          els.googleSubmitBtn.disabled = false;
          renderProfile();
        }
      }
    }
  };

  els.sessionUserPill?.addEventListener('click', () => openDialog(els.sessionUserPill));
  els.appLinkBannerBtn?.addEventListener('click', () => openDialog(els.appLinkBannerBtn));
  els.companionManageBtn?.addEventListener('click', () => {
    if (!accountUser) return;
    if (els.settingsDisclosure) els.settingsDisclosure.open = false;
    openDialog(els.settingsTrigger || els.companionManageBtn);
  });
  els.appLinkBannerDismiss?.addEventListener('click', () => {
    bannerVisible = false;
    bannerMethod = '';
    renderBannerCopy();
    if (els.appLinkBanner) els.appLinkBanner.hidden = true;
  });

  els.dialogClose?.addEventListener('click', closeDialog);
  // Native dialogs retarget backdrop events to the dialog itself, as they
  // do for the scrollbar. Require both ends of a click outside its bounds.
  const onBackdrop = event => {
    if (event.target !== els.dialog) return false;
    const r = els.dialog.getBoundingClientRect();
    return event.clientX < r.left || event.clientX >= r.right
      || event.clientY < r.top || event.clientY >= r.bottom;
  };
  els.dialog?.addEventListener('pointerdown', event => {
    backdropPress = event.isPrimary && event.button === 0 && onBackdrop(event) ? event : null;
  });
  els.dialog?.addEventListener('pointercancel', () => { backdropPress = null; });
  els.dialog?.addEventListener('click', event => {
    const start = backdropPress;
    backdropPress = null;
    if (start && onBackdrop(event)
        && Math.hypot(start.clientX - event.clientX, start.clientY - event.clientY) <= 10) {
      closeDialog();
    }
  });
  els.dialogRetryBtn?.addEventListener('click', () => void fetchProfile());
  els.dialog?.addEventListener('cancel', () => {
    resetDialogSaves();
    resetSensitiveFields();
  });
  els.dialog?.addEventListener('close', event => {
    // Native close is queued. Never tear down a newly reopened session.
    if (event.isTrusted && els.dialog.open) return;
    resetDialogSaves();
    resetSensitiveFields();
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
    if (els.emailPasswordInput) els.emailPasswordInput.value = '';
    if (emailFormStep === 0) {
      emailFlowSeq += 1;
      emailSending = false;
    } else if (!profile?.emailVerified && profile?.email && els.emailInput && !els.emailInput.value) {
      els.emailInput.value = profile.email;
    }
    renderProfile();
    if (emailFormStep === 1) els.emailInput?.focus();
  });
  const cancelEmailForm = () => {
    emailFlowSeq += 1;
    emailSending = false;
    emailFormStep = 0;
    if (els.emailPasswordInput) els.emailPasswordInput.value = '';
    if (els.emailCodeInput) els.emailCodeInput.value = '';
    setMsg(els.emailStatus, '');
    renderProfile();
    els.emailToggleBtn?.focus();
  };
  els.emailCancelBtn?.addEventListener('click', cancelEmailForm);
  els.emailBackBtn?.addEventListener('click', cancelEmailForm);
  els.emailSendBtn?.addEventListener('click', () => void handleSendEmailLink());
  els.emailForm?.addEventListener('submit', (e) => void handleVerifyEmailLink(e));

  els.phoneToggleBtn?.addEventListener('click', () => {
    setMsg(els.phoneStatus, '');
    phoneFormOpen = !phoneFormOpen;
    if (!phoneFormOpen) {
      phoneFlowSeq += 1;
      phoneSaving = false;
    }
    renderProfile();
    if (phoneFormOpen) els.phoneInput?.focus();
  });
  els.phoneCancelBtn?.addEventListener('click', () => {
    phoneFlowSeq += 1;
    phoneSaving = false;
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
    if (!googleFormOpen) {
      googleFlowSeq += 1;
      googleSaving = false;
    }
    renderProfile();
    if (googleFormOpen) els.googlePasswordInput?.focus();
  });
  els.googleCancelBtn?.addEventListener('click', () => {
    googleFlowSeq += 1;
    googleSaving = false;
    googleFormOpen = false;
    if (els.googlePasswordInput) els.googlePasswordInput.value = '';
    setMsg(els.googleStatus, '');
    renderProfile();
    els.googleToggleBtn?.focus();
  });
  const handleSaveProfile = async (event) => {
    event.preventDefault();
    if (profileSaving || !profile || typeof client.updateMyProfile !== 'function') return;
    const epoch = sessionEpoch;
    const seq = dialogSeq;
    const nextName = (els.profileNameInput?.value || '').trim();
    const nextBio = (els.profileBioInput?.value || '').trim();
    const submittedDraft = profileDraft;
    if (!nextName) {
      setMsg(els.profileStatus, 'errProfileNameRequired');
      els.profileNameInput?.focus();
      return;
    }
    profileSaving = true;
    setMsg(els.profileStatus, '');
    renderProfile();
    try {
      const updated = await client.updateMyProfile({ displayName: nextName, bio: nextBio });
      if (epoch !== sessionEpoch || seq !== dialogSeq) return;
      profile = { ...profile, ...(updated || {}), displayName: updated?.displayName ?? nextName, bio: updated?.bio ?? (nextBio || null) };
      if (profileDraft === submittedDraft) profileDraft = null;
      accountUser = { ...accountUser, displayName: profile.displayName };
      setMsg(els.profileStatus, 'profileSavedSuccess', {}, 'success');
      if (typeof onProfileUpdated === 'function') {
        onProfileUpdated(profile);
      }
    } catch (error) {
      if (epoch !== sessionEpoch || seq !== dialogSeq) return;
      if (error instanceof SocialSessionError) {
        closeDialog();
        onSessionExpired?.();
        return;
      }
      setMsg(els.profileStatus, 'errProfileSaveFailed');
    } finally {
      if (epoch === sessionEpoch && seq === dialogSeq) {
        profileSaving = false;
        renderProfile();
      }
    }
  };

  const rememberProfile = () => {
    if (!profile || !els.dialog?.open) return;
    const displayName = els.profileNameInput.value;
    const bio = els.profileBioInput.value;
    profileDraft = displayName === (profile.displayName || '') && bio === (profile.bio || '')
      ? null : { displayName, bio };
  };
  els.profileNameInput?.addEventListener('input', rememberProfile);
  els.profileBioInput?.addEventListener('input', () => {
    rememberProfile();
    if (els.profileBioCounter) {
      els.profileBioCounter.textContent = `${els.profileBioInput.value.length}/280`;
    }
  });
  els.profileForm?.addEventListener('submit', (e) => void handleSaveProfile(e));

  els.googleForm?.addEventListener('submit', (e) => void handleGoogleSubmit(e));
  els.botsOpenBtn?.addEventListener('click', (e) => {
    // The Account dialog closes first, so its own opener is the only connected
    // element the Bots dialog can restore focus to when it closes.
    const trigger = returnFocusEl || e.currentTarget;
    closeDialog();
    onOpenBots?.(trigger);
  });

  return {
    setSignedIn,
    clear,
    openDialog,
    closeDialog,
    applyLanguage,
    updatePhotos(patch) {
      if (!profile || !accountUser) return;
      profile = { ...profile, ...patch };
      onProfileUpdated?.(profile);
      renderProfile();
    },
    syncGoogleVisibility: renderProfile,
  };
}
