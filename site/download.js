(async function () {
  'use strict';

  const releasesUrl = 'https://github.com/JasonTM17/Nexachat_AppJ/releases';
  const latestApi = 'https://api.github.com/repos/JasonTM17/Nexachat_AppJ/releases/latest';
  const apkName = 'nexachat-latest.apk';
  const checksumName = apkName + '.sha256';

  function detectClientPlatform(nav) {
    const ua = String(nav?.userAgent || '').toLowerCase();
    const platform = String(nav?.platform || '').toLowerCase();
    const maxTouchPoints = Number(nav?.maxTouchPoints || 0);

    if (/iphone|ipad|ipod/.test(ua) || (platform === 'macintel' && maxTouchPoints > 1)) {
      return 'ios';
    }
    if (/android/.test(ua)) {
      return 'android';
    }
    if (/mac os x|macintosh/.test(ua) || platform.includes('mac')) {
      return 'macos';
    }
    if (/windows|win32|win64/.test(ua) || platform.includes('win')) {
      return 'windows';
    }
    if (/linux|x11/.test(ua) || platform.includes('linux')) {
      return 'linux';
    }
    return 'unknown';
  }

  const BANNER_COPY = {
    vi: {
      ios: {
        title: 'Bạn đang dùng iPhone / iPad (iOS)',
        body: 'iOS không cài được APK hoặc tệp Electron trực tiếp. Hãy mở NexaChat Web App bằng Safari rồi chọn Chia sẻ -> Thêm vào Màn hình chính (hoặc tải Electron bản macOS khi dùng máy Mac).',
      },
      android: {
        title: 'Khuyên dùng cho thiết bị Android của bạn',
        body: 'Nhấn "Tải APK NexaChat" bên dưới để cài ứng dụng Android chính thức.',
      },
      macos: {
        title: 'Khuyên dùng cho máy Mac (Electron Desktop)',
        body: 'Chọn gói macOS (.dmg) ở phần Máy tính để cài app NexaChat độc lập hoặc mở trực tiếp trên web.',
      },
      windows: {
        title: 'Khuyên dùng cho Windows (Electron Desktop)',
        body: 'Chọn gói Windows (.exe) ở phần Máy tính để cài app NexaChat trên desktop.',
      },
      linux: {
        title: 'Khuyên dùng cho Linux (Electron Desktop)',
        body: 'Chọn gói Linux (.AppImage) ở phần Máy tính để chạy NexaChat Desktop.',
      },
    },
    en: {
      ios: {
        title: 'Detected iPhone / iPad (iOS)',
        body: 'iOS cannot install Android APKs or Desktop Electron binaries. Open NexaChat Web App in Safari and tap Share -> Add to Home Screen, or pick the macOS Electron build on a Mac.',
      },
      android: {
        title: 'Recommended for your Android device',
        body: 'Tap "Download NexaChat APK" below to install the official Android app.',
      },
      macos: {
        title: 'Recommended for macOS (Electron Desktop)',
        body: 'Choose the macOS (.dmg) Electron installer under Desktop below or use Web Messenger directly.',
      },
      windows: {
        title: 'Recommended for Windows (Electron Desktop)',
        body: 'Choose the Windows (.exe) Electron installer under Desktop below.',
      },
      linux: {
        title: 'Recommended for Linux (Electron Desktop)',
        body: 'Choose the Linux (.AppImage) Electron build under Desktop below.',
      },
    },
  };

  function applyDetectedPlatform(detected) {
    if (detected === 'unknown') return;
    const cardTarget = (detected === 'macos' || detected === 'windows' || detected === 'linux')
      ? 'desktop'
      : detected;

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

  applyDetectedPlatform(detectClientPlatform(typeof navigator !== 'undefined' ? navigator : null));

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
    if (!response.ok) return;
    release = await response.json();
  } catch {
    // The HTML links still work if release metadata cannot be loaded.
    return;
  } finally {
    clearTimeout(timeout);
  }

  const tag = release?.tag_name;
  if (release?.draft !== false || release.prerelease !== false
      || typeof tag !== 'string' || !/^v\d+\.\d+\.\d+$/.test(tag)
      || !Array.isArray(release.assets)) return;

  const assetBase = releasesUrl + '/download/' + tag + '/';
  const hasAsset = (name) => release.assets.some((asset) =>
    asset?.name === name && asset.state === 'uploaded'
    && Number.isInteger(asset.size) && asset.size > 0
    && asset.browser_download_url === assetBase + name
  );
  if (!hasAsset(apkName) || !hasAsset(checksumName)) return;

  const links = {
    apk: assetBase + apkName,
    checksum: assetBase + checksumName,
    notes: releasesUrl + '/tag/' + tag,
  };
  // Pin both downloads to the displayed tag even if GitHub publishes a new release.
  for (const link of document.querySelectorAll?.('[data-release-link]') || []) {
    link.href = links[link.dataset.releaseLink];
  }
  for (const version of document.querySelectorAll?.('[data-release-version]') || []) {
    version.textContent = tag;
  }
  for (const label of document.querySelectorAll?.('[data-release-version-label]') || []) {
    label.hidden = false;
  }

  const findDesktopAsset = (suffix) => release.assets.find((asset) =>
    typeof asset?.name === 'string'
    && asset.name.endsWith(suffix)
    && asset.state === 'uploaded'
    && Number.isInteger(asset.size) && asset.size > 0
    && asset.browser_download_url === assetBase + asset.name
  );
  const desktopUrls = {
    mac: (findDesktopAsset('-mac-arm64.dmg') || findDesktopAsset('.dmg'))?.browser_download_url,
    win: (findDesktopAsset('-win-x64.exe') || findDesktopAsset('.exe'))?.browser_download_url,
    linux: (findDesktopAsset('-linux-x64.AppImage') || findDesktopAsset('.AppImage'))?.browser_download_url,
  };
  for (const link of document.querySelectorAll?.('[data-desktop-link]') || []) {
    const matched = desktopUrls[link.dataset?.desktopLink];
    if (matched) link.href = matched;
  }
})();
