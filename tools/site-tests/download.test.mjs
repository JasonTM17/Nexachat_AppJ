import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { runInNewContext } from 'node:vm';

const SITE = new URL('../../site/', import.meta.url);
const RELEASES = 'https://github.com/JasonTM17/Nexachat_AppJ/releases';
const API = 'https://api.github.com/repos/JasonTM17/Nexachat_AppJ/releases/latest';
const APK = 'nexachat-latest.apk';
const CHECKSUM = APK + '.sha256';
const FALLBACK = {
  apk: RELEASES + '/latest',
  checksum: RELEASES + '/latest',
  notes: RELEASES + '/latest',
};

function stableRelease(tag, names = [APK, CHECKSUM]) {
  return {
    tag_name: tag,
    draft: false,
    prerelease: false,
    assets: names.map((name) => ({
      name,
      state: 'uploaded',
      size: 128,
      browser_download_url: RELEASES + '/download/' + tag + '/' + name,
    })),
  };
}

async function runDownloadPage(fetchRelease, scheduleTimeout = setTimeout, navigator) {
  const script = readFileSync(new URL('download.js', SITE), 'utf8');
  const locales = ['vi', 'en'].map((lang) => ({
    version: { textContent: '' },
    label: { hidden: true },
    webAppLink: { hidden: true },
    desktopOptionsLink: { hidden: true, href: '#desktop-electron-' + lang, closest: () => ({ lang }) },
    desktopAndroidLink: {
      dataset: { releaseReadyLabel: 'Direct APK' },
      href: FALLBACK.apk,
      hidden: true,
      textContent: 'Latest release',
    },
    links: Object.entries(FALLBACK).map(([kind, href]) => ({
      dataset: { releaseLink: kind, releaseReadyLabel: kind === 'apk' ? 'Direct APK' : undefined },
      href,
      hidden: false,
      textContent: 'Latest release',
    })),
  }));
  const desktopLinks = Object.fromEntries(['mac-arm64', 'mac-x64', 'mac', 'win', 'linux'].map((kind) => [
    kind, { dataset: { desktopLink: kind }, href: '', hidden: true },
  ]));
  const selectors = {
    '[data-release-version]': locales.map(({ version }) => version),
    '[data-release-version-label]': locales.map(({ label }) => label),
    '[data-release-link], [data-desktop-android]': locales.flatMap(({ links, desktopAndroidLink }) => [...links, desktopAndroidLink]),
    '[data-release-link="apk"]': locales.map(({ links }) => links[0]),
    '[data-ios-web-app]': locales.map(({ webAppLink }) => webAppLink),
    '[data-desktop-options]': locales.map(({ desktopOptionsLink }) => desktopOptionsLink),
    '[data-desktop-android]': locales.map(({ desktopAndroidLink }) => desktopAndroidLink),
    '[data-desktop-link]': Object.values(desktopLinks),
  };
  const requests = [];
  await runInNewContext(script, {
    AbortController,
    setTimeout: scheduleTimeout,
    clearTimeout,
    navigator,
    document: { querySelectorAll: (selector) => selectors[selector] },
    fetch(url, options) {
      requests.push({ url, options });
      return fetchRelease(url, options, locales);
    },
  });
  return { locales, requests, desktopLink: desktopLinks.win, desktopLinks };
}

function response(release) {
  return { ok: true, json: async () => release };
}

function linkMap({ links }) {
  return Object.fromEntries(links.map(({ dataset, href }) => [dataset.releaseLink, href]));
}

test('the bilingual download HTML provides latest links without hard-coded version metadata', () => {
  const html = readFileSync(new URL('download.html', SITE), 'utf8');
  assert.doesNotMatch(html, /\bv\d+\.\d+\.\d+\b/);
  assert.match(html, /<script defer src="\/download\.js"><\/script>/);
  for (const lang of ['vi', 'en']) {
    const section = html.split('<section id="lang-' + lang + '"')[1].split('</section>')[0];
    assert.match(section, /data-release-version-label hidden/);
    for (const [kind, url] of Object.entries(FALLBACK)) {
      assert.ok(section.includes('href="' + url + '" data-release-link="' + kind + '"'), lang + ' ' + kind);
    }
  }
});

test('download hero labels and the release meta block stay stable before and after metadata arrives', () => {
  const html = readFileSync(new URL('download.html', SITE), 'utf8');
  for (const lang of ['vi', 'en']) {
    const section = html.split('<section id="lang-' + lang + '"')[1].split('</section>')[0];
    const hero = section.match(/<div class="page-actions">([\s\S]*?)<\/div>/)[1];
    const apk = hero.match(/<a\b[^>]*data-release-link="apk"[^>]*>([^<]+)<\/a>/);
    assert.ok(apk, `${lang} hero APK link`);
    const ready = apk[0].match(/data-release-ready-label="([^"]+)"/)?.[1];
    assert.equal(apk[1], ready, `${lang} hero APK label must already equal its metadata-ready label`);
    // The version line reserves its own row so it never reflows the grid below.
    assert.match(
      section,
      /<p class="install-hint release-meta">\s*<span class="release-meta__version"><span data-release-version-label hidden>[^<]+<strong data-release-version><\/strong><\/span><\/span>\s*<span class="release-meta__links">/,
    );
  }
  const css = readFileSync(new URL('../../site/style.css', import.meta.url), 'utf8');
  assert.match(css, /\.language-section > \.page-actions\s*\{\s*justify-content:\s*flex-start;\s*\}/);
  assert.match(css, /\.prose \.release-meta\s*\{[^}]*display:\s*flex;[^}]*flex-direction:\s*column;/);
  assert.match(css, /\.release-meta__version\s*\{[^}]*min-height:\s*1\.55em;/);
});

test('the desktop shortcut label stays short and localized so metadata never reflows the hero action', async () => {
  const tag = 'v1.2.118';
  for (const [ua, expected, suffix] of [
    ['Windows NT 10.0; Win64; x64', 'Windows x64', 'win-x64.exe'],
    ['Linux x86_64', 'Linux x64', 'linux-x64.AppImage'],
  ]) {
    const file = `NexaChat-1.2.118-${suffix}`;
    const { locales } = await runDownloadPage(
      () => response(stableRelease(tag, [file, file + '.sha256'])),
      setTimeout,
      { userAgent: ua },
    );
    assert.equal(locales[0].desktopOptionsLink.textContent, 'Tải bản ' + expected);
    assert.equal(locales[1].desktopOptionsLink.textContent, 'Download for ' + expected);
    for (const locale of locales) {
      assert.equal(/\(\./.test(locale.desktopOptionsLink.textContent), false, 'file extensions stay in the desktop card');
    }
  }
});

test('desktop banners point to the action button instead of a stale release-page step', () => {
  const script = readFileSync(new URL('download.js', SITE), 'utf8');
  assert.equal(script.includes('từ trang phát hành'), false);
  assert.equal(script.includes('from the release page'), false);
  for (const phrase of [
    'tải gói macOS (.dmg) qua nút bên dưới.',
    'tải gói Windows (.exe) qua nút bên dưới.',
    'tải gói Linux (.AppImage) qua nút bên dưới.',
    'get the macOS (.dmg) installer with the button below.',
    'get the Windows (.exe) installer with the button below.',
    'get the Linux (.AppImage) build with the button below.',
  ]) {
    assert.ok(script.includes(phrase), phrase);
  }
});

test('the download hero has a localized Web App link for each iOS visitor, hidden without platform detection', () => {
  const html = readFileSync(new URL('download.html', SITE), 'utf8');
  for (const [lang, label] of [['vi', 'Mở NexaChat Web App'], ['en', 'Open NexaChat Web App']]) {
    const section = html.split('<section id="lang-' + lang + '"')[1].split('</section>')[0];
    const hero = section.match(/<div class="page-actions">([\s\S]*?)<\/div>/)[1];
    assert.match(hero, new RegExp(`<a class="btn btn-lg" href="/social/#lang-${lang}" data-ios-web-app hidden>${label}</a>`));
  }
});

test('the iPhone and iPad guide gives localized Safari steps and one relevant action', () => {
  const html = readFileSync(new URL('download.html', SITE), 'utf8');
  const cards = [...html.matchAll(/<article class="platform-card" data-platform-card="ios">([\s\S]*?)<\/article>/g)];
  assert.equal(cards.length, 2);
  assert.match(cards[0][1], /Thêm vào Màn hình chính[\s\S]*Mở dưới dạng ứng dụng web/);
  assert.match(cards[1][1], /Add to Home Screen[\s\S]*Open as Web App/);
  for (const [index, lang] of ['vi', 'en'].entries()) {
    assert.match(cards[index][1], new RegExp(`href="/social/#lang-${lang}"`));
    assert.equal((cards[index][1].match(/<a class="btn"/g) || []).length, 1);
    assert.doesNotMatch(cards[index][1], /\.apk|Electron|desktop-electron/);
  }
});

test('iPhone and iPad choose the Web App before release metadata arrives and keep it after success or failure', async () => {
  const iosDevices = [
    { userAgent: 'Mozilla/5.0 (iPhone; CPU iPhone OS 18_2 like Mac OS X)', platform: 'iPhone', maxTouchPoints: 5 },
    { userAgent: 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15)', platform: 'MacIntel', maxTouchPoints: 5 },
  ];
  for (const navigator of iosDevices) {
    for (const getRelease of [() => response(stableRelease('v1.2.46')), () => { throw new TypeError('network unavailable'); }]) {
      let beforeRelease;
      const { locales } = await runDownloadPage((_url, _options, current) => {
        beforeRelease = current.map(({ webAppLink, links }) => [webAppLink.hidden, links[0].hidden]);
        return getRelease();
      }, setTimeout, navigator);
      assert.deepEqual(beforeRelease, [[false, true], [false, true]]);
      for (const { webAppLink, desktopAndroidLink, links } of locales) {
        assert.equal(webAppLink.hidden, false);
        assert.equal(desktopAndroidLink.hidden, true);
        assert.equal(links[0].hidden, true);
      }
    }
  }
});

test('Android and undetected devices retain the primary Android release link', async () => {
  const otherDevices = [
    { userAgent: 'Mozilla/5.0 (Linux; Android 14)', platform: 'Linux armv8l', maxTouchPoints: 5 },
    { userAgent: '', platform: '' },
  ];
  for (const navigator of otherDevices) {
    const tag = 'v1.2.46';
    const { locales } = await runDownloadPage(() => response(stableRelease(tag)), setTimeout, navigator);
    for (const { webAppLink, desktopOptionsLink, desktopAndroidLink, links } of locales) {
      assert.equal(webAppLink.hidden, true);
      assert.equal(desktopOptionsLink.hidden, true);
      assert.equal(desktopAndroidLink.hidden, true);
      assert.equal(links[0].hidden, false);
      assert.equal(links[0].href, `${RELEASES}/download/${tag}/${APK}`);
    }
  }
});

test('the desktop shortcut requires a matching x64 platform, version and checksum asset', async () => {
  const tag = 'v1.2.70';
  for (const [ua, suffix] of [
    ['Windows NT 10.0; Win64; x64', 'win-x64.exe'],
    ['Linux x86_64', 'linux-x86_64.AppImage'],
    // desktop/package.json publishes electron-builder's linux-${arch} token (x64).
    ['Linux x86_64', 'linux-x64.AppImage'],
  ]) {
    const file = 'NexaChat-1.2.70-' + suffix;
    const pair = [file, file + '.sha256'];
    const { locales } = await runDownloadPage(() => response(stableRelease(tag, pair)), setTimeout, { userAgent: ua });
    for (const { desktopOptionsLink: link } of locales) {
      assert.equal(link.href, RELEASES + '/download/' + tag + '/' + file);
      assert.match(link.textContent, /x64/);
    }
    assert.match(locales[0].desktopOptionsLink.textContent, /^Tải/);
    assert.match(locales[1].desktopOptionsLink.textContent, /^Download/);
    for (const [agent, names] of [[ua, [file]], [ua, pair.map(n => n.replace('1.2.70', '1.2.69'))],
      ['Linux aarch64', pair], ['Macintosh', pair]]) {
      const result = await runDownloadPage(() => response(stableRelease(tag, names)), setTimeout, { userAgent: agent });
      assert.equal(result.locales[0].desktopOptionsLink.href, '#desktop-electron-vi');
    }
  }
});

test('Linux x64 shortcut prefers the published linux-x64 AppImage and falls back to x86_64', async () => {
  const tag = 'v2.3.0';
  const linux = { userAgent: 'Mozilla/5.0 (X11; Linux x86_64)', platform: 'Linux x86_64' };
  const published = 'NexaChat-2.3.0-linux-x64.AppImage';
  const legacy = 'NexaChat-2.3.0-linux-x86_64.AppImage';
  const both = await runDownloadPage(
    () => response(stableRelease(tag, [published, published + '.sha256', legacy, legacy + '.sha256'])),
    setTimeout, linux,
  );
  for (const { desktopOptionsLink } of both.locales) {
    assert.equal(desktopOptionsLink.href, `${RELEASES}/download/${tag}/${published}`);
  }
  const onlyLegacy = await runDownloadPage(
    () => response(stableRelease(tag, [legacy, legacy + '.sha256'])),
    setTimeout, linux,
  );
  assert.equal(onlyLegacy.locales[0].desktopOptionsLink.href, `${RELEASES}/download/${tag}/${legacy}`);
  const noChecksum = await runDownloadPage(
    () => response(stableRelease(tag, [published, legacy + '.sha256'])),
    setTimeout, linux,
  );
  assert.equal(noChecksum.locales[0].desktopOptionsLink.href, '#desktop-electron-vi');
  assert.equal(noChecksum.desktopLinks.linux.href, `${RELEASES}/download/${tag}/${published}`,
    'the desktop card still offers the installer without a checksum');
});

test('desktop opens the localized installer options even when release metadata is unavailable', async () => {
  const html = readFileSync(new URL('download.html', SITE), 'utf8');
  for (const lang of ['vi', 'en']) {
    const section = html.split('<section id="lang-' + lang + '"')[1].split('</section>')[0];
    assert.match(section, new RegExp(`href="#desktop-electron-${lang}" data-desktop-options hidden`));
    assert.match(section, new RegExp(`id="desktop-electron-${lang}" tabindex="-1"`));
    const androidCard = section.match(/<article[^>]*data-platform-card="android"[^>]*>([\s\S]*?)<\/article>/)[1];
    assert.ok(androidCard.includes(`href="${FALLBACK.apk}" data-desktop-android`));
    assert.match(androidCard, /data-desktop-android[^>]*\bhidden\b/);
  }
  const platforms = [
    { userAgent: 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15)', platform: 'MacIntel' },
    { userAgent: 'Mozilla/5.0 (Windows NT 10.0; Win64; x64)', platform: 'Win32' },
    { userAgent: 'Mozilla/5.0 (X11; Linux x86_64)', platform: 'Linux x86_64' },
  ];
  for (const navigator of platforms) {
    let beforeRelease;
    const { locales, desktopLinks } = await runDownloadPage((_url, _options, current) => {
      beforeRelease = current.map(({ desktopOptionsLink, links }) => [desktopOptionsLink.hidden, links[0].hidden]);
      throw new TypeError('network unavailable');
    }, setTimeout, navigator);
    assert.deepEqual(beforeRelease, [[false, true], [false, true]]);
    for (const { webAppLink, desktopOptionsLink, desktopAndroidLink, links } of locales) {
      assert.equal(webAppLink.hidden, true);
      assert.equal(desktopOptionsLink.hidden, false);
      assert.equal(desktopAndroidLink.hidden, false);
      assert.equal(desktopAndroidLink.href, FALLBACK.apk);
      assert.equal(links[0].hidden, true);
    }
    assert.ok(Object.values(desktopLinks).every(({ hidden }) => hidden));
  }
});

test('a desktop Android card links to the verified APK while the desktop hero stays active', async () => {
  const tag = 'v2.1.0';
  const navigator = { userAgent: 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15)', platform: 'MacIntel' };
  const { locales } = await runDownloadPage(() => response(stableRelease(tag)), setTimeout, navigator);
  for (const { desktopOptionsLink, desktopAndroidLink, links } of locales) {
    assert.equal(desktopOptionsLink.hidden, false);
    assert.equal(desktopAndroidLink.hidden, false);
    assert.equal(desktopAndroidLink.href, `${RELEASES}/download/${tag}/${APK}`);
    assert.equal(desktopAndroidLink.textContent, 'Direct APK');
    assert.equal(links[0].hidden, true);
  }
});

test('macOS exposes only verified architecture choices or one unlabelled legacy installer', async () => {
  const tag = 'v2.1.0';
  const arm = 'NexaChat-2.1.0-mac-arm64.dmg';
  const intel = 'NexaChat-2.1.0-mac-x64.dmg';
  const legacy = 'NexaChat-2.1.0.dmg';
  for (const [names, expected] of [
    [[arm, intel, legacy], { 'mac-arm64': arm, 'mac-x64': intel }],
    [[arm], { 'mac-arm64': arm }],
    [[intel], { 'mac-x64': intel }],
    [[legacy], { mac: legacy }],
  ]) {
    const { desktopLinks } = await runDownloadPage(() => response(stableRelease(tag, names)));
    const visible = Object.fromEntries(Object.entries(desktopLinks).filter(([, link]) => !link.hidden)
      .map(([kind, { href }]) => [kind, href]));
    assert.deepEqual(visible, Object.fromEntries(Object.entries(expected).map(([kind, name]) => [
      kind, `${RELEASES}/download/${tag}/${name}`,
    ])));
  }
  const invalid = stableRelease(tag, [arm, intel, legacy]);
  invalid.assets[0].browser_download_url = 'https://example.org/' + arm;
  invalid.assets[1].state = 'starter';
  invalid.assets[2].size = 0;
  const { desktopLinks } = await runDownloadPage(() => response(invalid));
  assert.ok(Object.values(desktopLinks).every(({ hidden }) => hidden));
});

test('only the download page can connect to the public GitHub release endpoint', () => {
  const { headers } = JSON.parse(readFileSync(new URL('vercel.json', SITE), 'utf8'));
  const githubPolicies = headers.flatMap(({ source, headers: entries }) =>
    entries.filter(({ key, value }) =>
      key === 'Content-Security-Policy' && value.includes('api.github.com')
    ).map(({ value }) => ({ source, value }))
  );
  assert.equal(githubPolicies.length, 1);
  assert.equal(githubPolicies[0].source, '/download.html');
  const [, connectSrc] = githubPolicies[0].value.match(/(?:^|; )connect-src ([^;]+);/);
  assert.equal(connectSrc, API);
});

test('both locales show each stable tag and pin the official APK, checksum and notes to that tag', async () => {
  for (const tag of ['v1.2.32', 'v2.0.0']) {
    const { locales, requests } = await runDownloadPage(async () => response(stableRelease(tag)));
    assert.equal(requests.length, 1);
    const [{ url, options }] = requests;
    assert.equal(url, API);
    assert.equal(options.credentials, 'omit');
    assert.equal(options.redirect, 'error');
    assert.equal(options.referrerPolicy, 'no-referrer');
    for (const locale of locales) {
      assert.equal(locale.version.textContent, tag);
      assert.equal(locale.label.hidden, false);
      assert.deepEqual(linkMap(locale), {
        apk: RELEASES + '/download/' + tag + '/' + APK,
        checksum: RELEASES + '/download/' + tag + '/' + CHECKSUM,
        notes: RELEASES + '/tag/' + tag,
      });
    }
  }
});

test('a stable release with only versioned Android files still offers both direct downloads', async () => {
  const tag = 'v1.2.44';
  const file = `nexachat-${tag}.apk`;
  const { locales, desktopLink } = await runDownloadPage(async () => (
    response(stableRelease(tag, [file, `${file}.sha256`]))
  ));
  assert.equal(desktopLink.hidden, true);
  for (const locale of locales) {
    assert.deepEqual(linkMap(locale), {
      apk: `${RELEASES}/download/${tag}/${file}`,
      checksum: `${RELEASES}/download/${tag}/${file}.sha256`,
      notes: `${RELEASES}/tag/${tag}`,
    });
    assert.equal(locale.version.textContent, tag);
    assert.equal(locale.links.find(({ dataset }) => dataset.releaseLink === 'apk').textContent, 'Direct APK');
  }
});

test('a desktop installer is linked even when an Android APK and checksum pair is incomplete', async () => {
  const tag = 'v2.1.0';
  const installer = 'NexaChat-2.1.0-win-x64.exe';
  const { locales, desktopLink } = await runDownloadPage(async () => (
    response(stableRelease(tag, [APK, `nexachat-${tag}.apk.sha256`, installer]))
  ));
  assert.equal(desktopLink.href, `${RELEASES}/download/${tag}/${installer}`);
  assert.equal(desktopLink.hidden, false);
  for (const locale of locales) {
    assert.deepEqual(linkMap(locale), FALLBACK);
    assert.equal(locale.label.hidden, true);
  }
});

test('unavailable or unverified metadata leaves the official fallbacks usable', async (t) => {
  const tag = 'v2.0.0';
  const base = stableRelease(tag);
  const scenarios = {
    draft: () => response({ ...base, draft: true }),
    prerelease: () => response({ ...base, prerelease: true }),
    invalidTag: () => response({ ...base, tag_name: 'v2.0.0-rc.1' }),
    trailingLine: () => response(stableRelease('v2.0.0\n')),
    missingChecksum: () => response({ ...base, assets: [base.assets[0]] }),
    incompleteUpload: () => response({ ...base, assets: [{ ...base.assets[0], size: 0 }, base.assets[1]] }),
    otherHost: () => response({
      ...base,
      assets: [{ ...base.assets[0], browser_download_url: 'https://example.org/' + APK }, base.assets[1]],
    }),
    otherRelease: () => response({ ...base, assets: stableRelease('v1.2.32').assets }),
    rateLimit: () => ({ ok: false, status: 429 }),
    invalidJson: () => ({ ok: true, json: async () => { throw new SyntaxError('invalid JSON'); } }),
    networkError: () => { throw new TypeError('network unavailable'); },
  };
  for (const [name, fetchRelease] of Object.entries(scenarios)) {
    await t.test(name, async () => {
      const { locales } = await runDownloadPage(fetchRelease);
      for (const locale of locales) {
        assert.equal(locale.label.hidden, true);
        assert.equal(locale.version.textContent, '');
        assert.deepEqual(linkMap(locale), FALLBACK);
      }
    });
  }
});

test('a slow request is aborted while both locales retain the latest download links', async () => {
  let expire;
  const { locales } = await runDownloadPage(
    (_url, { signal }) => new Promise((_resolve, reject) => {
      signal.addEventListener('abort', () => reject(signal.reason), { once: true });
      expire();
    }),
    (onTimeout, delay) => {
      assert.equal(delay, 6000);
      expire = onTimeout;
    },
  );
  for (const locale of locales) {
    assert.equal(locale.label.hidden, true);
    assert.deepEqual(linkMap(locale), FALLBACK);
  }
});

test('download page detects iOS/Desktop OS, highlights platform card, and pins Electron installers when attached', async () => {
  const html = readFileSync(new URL('download.html', SITE), 'utf8');
  assert.match(html, /Desktop Electron/);
  assert.match(html, /Add to Home Screen/);
  assert.match(html, /Thêm vào Màn hình chính/);
  assert.match(html, /data-platform-card="ios"/);

  const script = readFileSync(new URL('download.js', SITE), 'utf8');
  const tag = 'v2.1.0';
  const release = {
    tag_name: tag,
    draft: false,
    prerelease: false,
    assets: [
      APK,
      CHECKSUM,
      'NexaChat-2.1.0-mac-arm64.dmg',
      'NexaChat-2.1.0-win-x64.exe',
      'NexaChat-2.1.0-linux-x64.AppImage',
    ].map((name) => ({
      name,
      state: 'uploaded',
      size: 2048,
      browser_download_url: `${RELEASES}/download/${tag}/${name}`,
    })),
  };

  const makeCard = (name) => {
    const classes = new Set();
    const badge = { hidden: true };
    return {
      dataset: { platformCard: name },
      classList: {
        toggle: (cls, force) => (force ? classes.add(cls) : classes.delete(cls)),
        contains: (cls) => classes.has(cls),
      },
      querySelector: (sel) => (sel === '[data-platform-badge]' ? badge : null),
      badge,
    };
  };

  const makeBanner = (lang) => {
    const titleEl = { textContent: '' };
    const bodyEl = { textContent: '' };
    return {
      dataset: { platformBanner: lang },
      hidden: true,
      querySelector: (sel) => (sel === '[data-platform-banner-title]' ? titleEl : bodyEl),
      titleEl,
      bodyEl,
    };
  };

  const cards = ['android', 'desktop', 'ios'].map(makeCard);
  const banners = ['vi', 'en'].map(makeBanner);
  const desktopLinks = ['mac-arm64', 'win', 'linux'].map((os) => ({
    dataset: { desktopLink: os },
    href: `${RELEASES}/latest`,
  }));

  await runInNewContext(script, {
    AbortController,
    setTimeout,
    clearTimeout,
    navigator: {
      userAgent: 'Mozilla/5.0 (iPhone; CPU iPhone OS 18_2 like Mac OS X)',
      platform: 'iPhone',
      maxTouchPoints: 5,
    },
    document: {
      querySelectorAll: (sel) => ({
        '[data-platform-card]': cards,
        '[data-platform-banner]': banners,
        '[data-desktop-link]': desktopLinks,
        '[data-release-link], [data-desktop-android]': [],
        '[data-release-version]': [],
        '[data-release-version-label]': [],
      })[sel] || [],
    },
    fetch: async () => response(release),
  });

  const iosCard = cards.find((c) => c.dataset.platformCard === 'ios');
  const androidCard = cards.find((c) => c.dataset.platformCard === 'android');
  assert.equal(iosCard.classList.contains('is-recommended'), true);
  assert.equal(iosCard.badge.hidden, false);
  assert.equal(androidCard.classList.contains('is-recommended'), false);
  assert.equal(banners[0].hidden, false);
  assert.equal(banners[0].titleEl.textContent, 'NexaChat trên iPhone và iPad');
  assert.match(banners[0].bodyEl.textContent, /Màn hình chính từ Safari/);
  assert.equal(desktopLinks[0].href, `${RELEASES}/download/${tag}/NexaChat-2.1.0-mac-arm64.dmg`);
  assert.equal(desktopLinks[1].href, `${RELEASES}/download/${tag}/NexaChat-2.1.0-win-x64.exe`);
  assert.equal(desktopLinks[2].href, `${RELEASES}/download/${tag}/NexaChat-2.1.0-linux-x64.AppImage`);
});

test('download page resolves -linux-x86_64.AppImage desktop link when x86_64 asset is published', async () => {
  const tag = 'v2.2.0';
  const release = stableRelease(tag, [APK, CHECKSUM, 'NexaChat-2.2.0-linux-x86_64.AppImage']);
  const { desktopLinks } = await runDownloadPage(async () => response(release));
  assert.equal(desktopLinks.linux.hidden, false);
  assert.equal(desktopLinks.linux.href, `${RELEASES}/download/${tag}/NexaChat-2.2.0-linux-x86_64.AppImage`);
});

test('ChromeOS and Android desktop-mode are not misdetected as Linux desktop', async () => {
  const release = stableRelease('v1.2.3', [APK, CHECKSUM]);
  for (const navigator of [
    { userAgent: 'Mozilla/5.0 (X11; CrOS x86_64 14541.0.0)', platform: 'Linux x86_64', maxTouchPoints: 10 },
    {
      userAgent: 'Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/131.0 Safari/537.36',
      platform: 'Linux x86_64',
      maxTouchPoints: 5,
      userAgentData: { platform: 'Android' },
    },
  ]) {
    const { locales } = await runDownloadPage(async () => response(release), setTimeout, navigator);
    for (const locale of locales) {
      assert.equal(locale.links[0].hidden, false, 'official APK link stays visible');
      assert.equal(locale.desktopOptionsLink.hidden, true, 'Linux desktop chooser stays hidden');
      assert.equal(locale.webAppLink.hidden, true, 'iOS web app link stays hidden');
    }
  }
});

function statusHarness() {
  const notices = ['vi', 'en'].map((lang) => {
    const text = { textContent: '' };
    return {
      dataset: { downloadStatus: lang },
      hidden: true,
      querySelector: (selector) => (selector === '[data-download-status-text]' ? text : null),
      text,
    };
  });
  const retries = ['vi', 'en'].map((lang) => ({
    dataset: { downloadRetry: lang },
    attributes: {},
    setAttribute(name, value) { this.attributes[name] = value; },
  }));
  const versions = ['vi', 'en'].map(() => ({ textContent: '' }));
  const labels = ['vi', 'en'].map(() => ({ hidden: true }));
  const links = ['vi', 'en'].map(() => ['apk', 'checksum', 'notes'].map((kind) => ({
    dataset: { releaseLink: kind, releaseReadyLabel: kind === 'apk' ? 'Direct APK' : undefined },
    href: FALLBACK[kind],
    hidden: false,
    textContent: 'Latest release',
  })));
  const selectors = {
    '[data-download-status]': notices,
    '[data-download-retry]': retries,
    '[data-release-version]': versions,
    '[data-release-version-label]': labels,
    '[data-release-link], [data-desktop-android]': links.flat(),
  };
  const clicks = [];
  return {
    notices,
    retries,
    versions,
    labels,
    links,
    clicks,
    document: {
      querySelectorAll: (selector) => selectors[selector] ?? [],
      addEventListener: (type, handler) => { if (type === 'click') clicks.push(handler); },
    },
  };
}

async function runRetryPage(fetchRelease) {
  const script = readFileSync(new URL('download.js', SITE), 'utf8');
  const harness = statusHarness();
  const requests = [];
  await runInNewContext(script, {
    AbortController,
    setTimeout,
    clearTimeout,
    navigator: { userAgent: '', platform: '' },
    document: harness.document,
    fetch(url, options) {
      requests.push({ url, options });
      return fetchRelease(url, options, requests.length);
    },
  });
  const clickRetry = () => {
    for (const handler of harness.clicks) {
      handler({ target: { closest: (selector) => (selector === '[data-download-retry]' ? harness.retries[0] : null) } });
    }
  };
  return { ...harness, requests, clickRetry };
}

test('a failed release check shows a notice and its Retry button re-fetches without reloading', async () => {
  const tag = 'v4.0.0';
  const page = await runRetryPage(async (_url, _options, call) => {
    if (call === 1) return { ok: false, status: 503 };
    return response(stableRelease(tag));
  });
  assert.equal(page.requests.length, 1);
  for (const notice of page.notices) {
    assert.equal(notice.hidden, false);
    assert.match(notice.text.textContent, /Chưa kiểm tra được|Couldn't check/);
  }
  for (const retry of page.retries) {
    assert.equal(retry.disabled, undefined, 'Retry is never disabled so focus stays on it');
    assert.equal(retry.attributes['aria-disabled'], 'false');
  }
  assert.equal(page.clicks.length, 1, 'a delegated click listener drives Retry');

  page.clickRetry();
  await new Promise((resolve) => setImmediate(resolve));
  assert.equal(page.requests.length, 2);
  for (const notice of page.notices) assert.equal(notice.hidden, true, 'success hides the notice');
  for (const retry of page.retries) {
    assert.equal(retry.attributes['aria-disabled'], 'false');
  }
  for (const version of page.versions) assert.equal(version.textContent, tag);
  for (const label of page.labels) assert.equal(label.hidden, false);
  for (const locale of page.links) {
    assert.equal(locale[0].href, `${RELEASES}/download/${tag}/${APK}`);
    assert.equal(locale[0].textContent, 'Direct APK');
  }

  // Unrelated clicks do not start another request.
  for (const handler of page.clicks) handler({ target: { closest: () => null } });
  await new Promise((resolve) => setImmediate(resolve));
  assert.equal(page.requests.length, 2);
});

test('Retry announces progress, blocks duplicate clicks while pending and reports a second failure', async () => {
  let finish;
  const page = await runRetryPage(async (_url, _options, call) => {
    if (call === 1) throw new TypeError('offline');
    if (call === 2) return new Promise((resolve) => { finish = resolve; });
    return { ok: false, status: 429 };
  });
  for (const notice of page.notices) {
    assert.equal(notice.hidden, false);
    assert.match(notice.text.textContent, /Chưa kiểm tra được|Couldn't check/);
  }
  page.clickRetry();
  for (const notice of page.notices) {
    assert.equal(notice.hidden, false);
    assert.match(notice.text.textContent, /Đang kiểm tra bản mới nhất|Checking the latest release/);
  }
  for (const retry of page.retries) {
    assert.equal(retry.attributes['aria-disabled'], 'true');
    assert.equal(retry.disabled, undefined, 'busy Retry keeps focusable');
  }
  page.clickRetry();
  assert.equal(page.requests.length, 2, 'clicks while a retry is pending are ignored');
  finish({ ok: false, status: 503 });
  await new Promise((resolve) => setImmediate(resolve));
  for (const notice of page.notices) {
    assert.equal(notice.hidden, false);
    assert.match(notice.text.textContent, /Chưa kiểm tra được|Couldn't check/);
  }
  for (const retry of page.retries) {
    assert.equal(retry.attributes['aria-disabled'], 'false');
  }
});
