(async function () {
  'use strict';

  const releasesUrl = 'https://github.com/JasonTM17/Nexachat_AppJ/releases';
  const latestApi = 'https://api.github.com/repos/JasonTM17/Nexachat_AppJ/releases/latest';

  const DOWNLOAD_STATUS = {
    vi: {
      checking: 'Đang kiểm tra bản mới nhất…',
      failed: 'Chưa kiểm tra được bản mới nhất. Mở trang phát hành để tải trực tiếp.',
      loaded: 'Đã tải thông tin bản ',
      copied: 'Đã sao chép lệnh kiểm tra.',
      copyFailed: 'Không thể sao chép tự động. Hãy chọn và sao chép thủ công.',
      copy: 'Sao chép',
      copiedBtn: 'Đã sao chép',
    },
    en: {
      checking: 'Checking the latest release…',
      failed: "Couldn't check the latest downloads. Use the release page to download directly.",
      loaded: 'Loaded release ',
      copied: 'Verification command copied.',
      copyFailed: 'Could not copy automatically. Select and copy manually.',
      copy: 'Copy',
      copiedBtn: 'Copied',
    },
  };

  function announceLoaded(tag) {
    for (const node of document.querySelectorAll?.('[data-download-live]') || []) {
      const lang = node.dataset?.downloadLive === 'en' ? 'en' : 'vi';
      node.textContent = (DOWNLOAD_STATUS[lang]?.loaded || '') + tag;
    }
  }

  function restoreFocusAfterRetry() {
    const active = document.activeElement;
    if (!active) return;
    const statusBox = active.closest?.('[data-download-status]');
    if (!statusBox) return;
    const pane = statusBox.closest?.('.language-section') || document;
    const primary = Array.from(pane.querySelectorAll?.('[data-ios-web-app], [data-desktop-options], [data-release-link="apk"]') || [])
      .find((el) => !el.hidden);
    primary?.focus?.();
  }

  // state: 'checking', 'failed', or null to hide the notice.
  function setDownloadStatus(state) {
    for (const node of document.querySelectorAll?.('[data-download-status]') || []) {
      if (!state) {
        node.hidden = true;
        continue;
      }
      const copy = DOWNLOAD_STATUS[node.dataset?.downloadStatus === 'en' ? 'en' : 'vi']?.[state];
      if (!copy) continue;
      const text = node.querySelector?.('[data-download-status-text]');
      if (text) text.textContent = copy;
      else node.textContent = copy;
      node.hidden = false;
    }
  }

  // aria-disabled instead of disabled keeps keyboard focus on Retry while the
  // check is in flight; the click handler ignores repeated presses.
  function setRetryBusy(busy) {
    for (const button of document.querySelectorAll?.('[data-download-retry]') || []) {
      button.setAttribute?.('aria-disabled', busy ? 'true' : 'false');
    }
  }

  function detectClientPlatform(nav) {
    const ua = String(nav?.userAgent || '').toLowerCase();
    const platform = String(nav?.platform || '').toLowerCase();
    const uaDataPlatform = String(nav?.userAgentData?.platform || '').toLowerCase();
    const maxTouchPoints = Number(nav?.maxTouchPoints || 0);

    if (/iphone|ipad|ipod/.test(ua) || (platform === 'macintel' && maxTouchPoints > 1)) {
      return 'ios';
    }
    if (uaDataPlatform === 'android' || /android/.test(ua)) {
      return 'android';
    }
    if (/cros|chrome os/.test(ua) || uaDataPlatform.includes('chrome os')) {
      // Chromebooks present a Linux-like UA; don't steer them to a Linux installer.
      return 'unknown';
    }
    if (uaDataPlatform === 'macos' || /mac os x|macintosh/.test(ua) || platform.includes('mac')) {
      return 'macos';
    }
    if (uaDataPlatform === 'windows' || /windows|win32|win64/.test(ua) || platform.includes('win')) {
      return 'windows';
    }
    if (uaDataPlatform === 'linux' || /linux|x11/.test(ua) || platform.includes('linux')) {
      return 'linux';
    }
    return 'unknown';
  }

  const BANNER_COPY = {
    vi: {
      ios: {
        title: 'NexaChat trên iPhone và iPad',
        body: 'Dùng ngay trong trình duyệt. Để mở nhanh lần sau, thêm NexaChat vào Màn hình chính từ Safari.',
      },
      android: {
        title: 'Khuyên dùng cho thiết bị Android của bạn',
        body: 'Dùng nút bên dưới để mở hoặc tải bản Android chính thức.',
      },
      macos: {
        title: 'Khuyên dùng cho máy Mac (Electron Desktop)',
        body: 'Mở NexaChat trên web hoặc tải gói macOS (.dmg) qua nút bên dưới.',
      },
      windows: {
        title: 'Khuyên dùng cho Windows (Electron Desktop)',
        body: 'Mở NexaChat trên web hoặc tải gói Windows (.exe) qua nút bên dưới.',
      },
      linux: {
        title: 'Khuyên dùng cho Linux (Electron Desktop)',
        body: 'Mở NexaChat trên web hoặc tải gói Linux (.AppImage) qua nút bên dưới.',
      },
    },
    en: {
      ios: {
        title: 'NexaChat on iPhone and iPad',
        body: 'Use NexaChat in your browser. For quick access next time, add it to your Home Screen from Safari.',
      },
      android: {
        title: 'Recommended for your Android device',
        body: 'Use the button below to get the official Android app.',
      },
      macos: {
        title: 'Recommended for macOS (Electron Desktop)',
        body: 'Open NexaChat on the web or get the macOS (.dmg) installer with the button below.',
      },
      windows: {
        title: 'Recommended for Windows (Electron Desktop)',
        body: 'Open NexaChat on the web or get the Windows (.exe) installer with the button below.',
      },
      linux: {
        title: 'Recommended for Linux (Electron Desktop)',
        body: 'Open NexaChat on the web or get the Linux (.AppImage) build with the button below.',
      },
    },
  };

  function applyDetectedPlatform(detected) {
    if (detected === 'unknown') return;
    const cardTarget = (detected === 'macos' || detected === 'windows' || detected === 'linux')
      ? 'desktop'
      : detected;
    if (detected === 'ios' || cardTarget === 'desktop') {
      for (const link of document.querySelectorAll('[data-release-link="apk"]')) {
        link.hidden = true;
      }
      const primarySelector = detected === 'ios' ? '[data-ios-web-app]' : '[data-desktop-options]';
      for (const link of document.querySelectorAll(primarySelector)) {
        link.hidden = false;
      }
    }
    if (cardTarget === 'desktop') {
      for (const link of document.querySelectorAll('[data-desktop-android]')) {
        link.hidden = false;
      }
    }

    for (const card of document.querySelectorAll?.('[data-platform-card]') || []) {
      const match = card.dataset?.platformCard === cardTarget;
      card.classList?.toggle?.('is-recommended', match);
      const badge = card.querySelector?.('[data-platform-badge]');
      if (badge) badge.hidden = !match;
    }

    for (const banner of document.querySelectorAll?.('[data-platform-banner]') || []) {
      const lang = banner.dataset?.platformBanner === 'en' ? 'en' : 'vi';
      const copy = BANNER_COPY[lang]?.[detected];
      if (!copy) continue;
      const titleEl = banner.querySelector?.('[data-platform-banner-title]');
      const bodyEl = banner.querySelector?.('[data-platform-banner-body]');
      if (titleEl) titleEl.textContent = copy.title;
      if (bodyEl) bodyEl.textContent = copy.body;
      banner.hidden = false;
    }
  }

  const client = typeof navigator !== 'undefined' ? navigator : null;
  const detected = detectClientPlatform(client);
  applyDetectedPlatform(detected);

  let releaseCheckPending = false;

  async function loadLatestRelease({ announce = false } = {}) {
    if (releaseCheckPending) return;
    releaseCheckPending = true;
    setRetryBusy(true);
    if (announce) setDownloadStatus('checking');
    const controller = new AbortController();
    const timeout = setTimeout(() => controller.abort(), 6000);

    let release;
    try {
      const response = await fetch(latestApi, {
        credentials: 'omit',
        redirect: 'error',
        referrerPolicy: 'no-referrer',
        signal: controller.signal,
      });
      if (!response.ok) {
        setDownloadStatus('failed');
        return;
      }
      release = await response.json();
    } catch {
      // The HTML links still work if release metadata cannot be loaded.
      setDownloadStatus('failed');
      return;
    } finally {
      clearTimeout(timeout);
      releaseCheckPending = false;
      setRetryBusy(false);
    }

    const tag = release?.tag_name;
    if (release?.draft !== false || release.prerelease !== false
        || typeof tag !== 'string' || !/^v\d+\.\d+\.\d+$/.test(tag)
        || !Array.isArray(release.assets)) {
      setDownloadStatus('failed');
      return;
    }
    if (announce) {
      restoreFocusAfterRetry();
      announceLoaded(tag);
    }
    setDownloadStatus(null);

    const assetBase = releasesUrl + '/download/' + tag + '/';
    const hasAsset = (name) => release.assets.some((asset) =>
      asset?.name === name && asset.state === 'uploaded'
      && Number.isInteger(asset.size) && asset.size > 0
      && asset.browser_download_url === assetBase + name
    );
    // Keep the installer chooser for ambiguous architectures and partial releases.
    if ((detected === 'windows' || detected === 'linux')
        && /\b(?:x64|x86_64|amd64)\b/i.test(client.userAgent)) {
      const windows = detected === 'windows';
      // electron-builder publishes linux-${arch} (linux-x64); accept the older
      // x86_64 spelling too, like the desktop card links below.
      const suffixes = windows ? ['win-x64.exe'] : ['linux-x64.AppImage', 'linux-x86_64.AppImage'];
      const installer = suffixes
        .map((suffix) => `NexaChat-${tag.slice(1)}-${suffix}`)
        .find((name) => hasAsset(name) && hasAsset(name + '.sha256'));
      if (installer) {
        // Keep the label short enough to stay on one line at 320px so the
        // metadata swap never changes the hero action height.
        const label = windows ? 'Windows x64' : 'Linux x64';
        for (const link of document.querySelectorAll('[data-desktop-options]')) {
          link.href = assetBase + installer;
          link.textContent = link.closest?.('[lang]')?.lang === 'vi' ? 'Tải bản ' + label : 'Download for ' + label;
        }
      }
    }
    const apkName = ['nexachat-latest.apk', `nexachat-${tag}.apk`].find((name) =>
      hasAsset(name) && hasAsset(name + '.sha256')
    );
    if (apkName) {
      const links = {
        apk: assetBase + apkName,
        checksum: assetBase + apkName + '.sha256',
        notes: releasesUrl + '/tag/' + tag,
      };
      // Pin both downloads to the displayed tag even if GitHub publishes a new release.
      for (const link of document.querySelectorAll?.('[data-release-link], [data-desktop-android]') || []) {
        const { releaseLink, releaseReadyLabel } = link.dataset;
        link.href = links[releaseLink ?? 'apk'];
        if (releaseReadyLabel) link.textContent = releaseReadyLabel;
      }
      for (const version of document.querySelectorAll?.('[data-release-version]') || []) {
        version.textContent = tag;
      }
      for (const label of document.querySelectorAll?.('[data-release-version-label]') || []) {
        label.hidden = false;
      }
      for (const code of document.querySelectorAll?.('[data-checksum-cmd]') || []) {
        code.textContent = code.dataset?.checksumCmd === 'ps'
          ? `Get-FileHash .\\${apkName} -Algorithm SHA256`
          : `sha256sum -c ${apkName}.sha256`;
      }
    }

    const findDesktopAsset = (suffix) => release.assets.find((asset) =>
      typeof asset?.name === 'string'
      && asset.name.endsWith(suffix)
      && asset.state === 'uploaded'
      && Number.isInteger(asset.size) && asset.size > 0
      && asset.browser_download_url === assetBase + asset.name
    );
    const macArm = findDesktopAsset('-mac-arm64.dmg');
    const macIntel = findDesktopAsset('-mac-x64.dmg');
    const macLegacy = macArm || macIntel ? undefined : findDesktopAsset('.dmg');
    const winAsset = findDesktopAsset('-win-x64.exe') || findDesktopAsset('.exe');
    const linuxAsset = findDesktopAsset('-linux-x64.AppImage')
      || findDesktopAsset('-linux-x86_64.AppImage')
      || findDesktopAsset('.AppImage');
    const desktopUrls = {
      'mac-arm64': macArm?.browser_download_url,
      'mac-x64': macIntel?.browser_download_url,
      mac: macLegacy?.browser_download_url,
      win: winAsset?.browser_download_url,
      linux: linuxAsset?.browser_download_url,
    };
    for (const link of document.querySelectorAll?.('[data-desktop-link]') || []) {
      const matched = desktopUrls[link.dataset?.desktopLink];
      if (matched) {
        const key = link.dataset?.desktopLink;
        // Visual emphasis only: keep the detected platform's installer ahead of the other variants.
        const preferred = (detected === 'windows' && key === 'win')
          || (detected === 'linux' && key === 'linux')
          || (detected === 'macos' && typeof key === 'string' && key.startsWith('mac'));
        link.classList?.toggle?.('is-preferred', Boolean(preferred));
        link.href = matched;
        link.hidden = false;
      }
    }
    const allDesktopResolved = Boolean((macArm || macIntel || macLegacy) && winAsset && linuxAsset);
    for (const fb of document.querySelectorAll?.('[data-desktop-fallback]') || []) {
      fb.hidden = allDesktopResolved;
    }
  }

  if (typeof document.addEventListener === 'function') {
    document.addEventListener('click', (event) => {
      const copyBtn = event.target?.closest?.('[data-copy-checksum]');
      if (copyBtn) {
        const kind = copyBtn.dataset?.copyChecksum;
        const lang = copyBtn.dataset?.copyLang === 'en' ? 'en' : 'vi';
        const copy = DOWNLOAD_STATUS[lang];
        const cmdEl = copyBtn.closest?.('.checksum-cmd')?.querySelector?.(`[data-checksum-cmd="${kind}"]`);
        const text = cmdEl?.textContent || '';
        const statusEl = copyBtn.closest?.('.language-section')?.querySelector?.(`[data-copy-status="${lang}"]`);
        if (text && navigator?.clipboard?.writeText) {
          navigator.clipboard.writeText(text).then(() => {
            copyBtn.textContent = copy.copiedBtn;
            if (statusEl) statusEl.textContent = copy.copied;
            setTimeout(() => { copyBtn.textContent = copy.copy; }, 2000);
          }).catch(() => {
            if (statusEl) statusEl.textContent = copy.copyFailed;
          });
        } else if (statusEl) {
          statusEl.textContent = copy.copyFailed;
        }
        return;
      }
      const trigger = event.target?.closest?.('[data-download-retry]');
      if (!trigger || releaseCheckPending) return;
      void loadLatestRelease({ announce: true });
    });
  }

  await loadLatestRelease();
})();
