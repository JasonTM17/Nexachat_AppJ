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
  const locales = ['vi', 'en'].map(() => ({
    version: { textContent: '' },
    label: { hidden: true },
    webAppLink: { hidden: true },
    links: Object.entries(FALLBACK).map(([kind, href]) => ({
      dataset: { releaseLink: kind, releaseReadyLabel: kind === 'apk' ? 'Direct APK' : undefined },
      href,
      hidden: false,
      textContent: 'Latest release',
    })),
  }));
  const desktopLink = { dataset: { desktopLink: 'win' }, href: '', hidden: true };
  const selectors = {
    '[data-release-version]': locales.map(({ version }) => version),
    '[data-release-version-label]': locales.map(({ label }) => label),
    '[data-release-link]': locales.flatMap(({ links }) => links),
    '[data-release-link="apk"]': locales.map(({ links }) => links[0]),
    '[data-ios-web-app]': locales.map(({ webAppLink }) => webAppLink),
    '[data-desktop-link]': [desktopLink],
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
  return { locales, requests, desktopLink };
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

test('the download hero has a localized Web App link for each iOS visitor, hidden without platform detection', () => {
  const html = readFileSync(new URL('download.html', SITE), 'utf8');
  for (const [lang, label] of [['vi', 'Mở NexaChat Web App'], ['en', 'Open NexaChat Web App']]) {
    const section = html.split('<section id="lang-' + lang + '"')[1].split('</section>')[0];
    const hero = section.match(/<div class="page-actions">([\s\S]*?)<\/div>/)[1];
    assert.match(hero, new RegExp(`<a class="btn btn-lg" href="/social/#lang-${lang}" data-ios-web-app hidden>${label}</a>`));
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
      for (const { webAppLink, links } of locales) {
        assert.equal(webAppLink.hidden, false);
        assert.equal(links[0].hidden, true);
      }
    }
  }
});

test('Android and desktop retain the existing primary release link', async () => {
  const otherDevices = [
    { userAgent: 'Mozilla/5.0 (Linux; Android 14)', platform: 'Linux armv8l', maxTouchPoints: 5 },
    { userAgent: 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15)', platform: 'MacIntel', maxTouchPoints: 0 },
    { userAgent: 'Mozilla/5.0 (Windows NT 10.0; Win64; x64)', platform: 'Win32', maxTouchPoints: 5 },
  ];
  for (const navigator of otherDevices) {
    const tag = 'v1.2.46';
    const { locales } = await runDownloadPage(() => response(stableRelease(tag)), setTimeout, navigator);
    for (const { webAppLink, links } of locales) {
      assert.equal(webAppLink.hidden, true);
      assert.equal(links[0].hidden, false);
      assert.equal(links[0].href, `${RELEASES}/download/${tag}/${APK}`);
    }
  }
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
  const desktopLinks = ['mac', 'win', 'linux'].map((os) => ({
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
        '[data-release-link]': [],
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
  assert.ok(banners[0].titleEl.textContent.includes('iOS'));
  assert.equal(desktopLinks[0].href, `${RELEASES}/download/${tag}/NexaChat-2.1.0-mac-arm64.dmg`);
  assert.equal(desktopLinks[1].href, `${RELEASES}/download/${tag}/NexaChat-2.1.0-win-x64.exe`);
  assert.equal(desktopLinks[2].href, `${RELEASES}/download/${tag}/NexaChat-2.1.0-linux-x64.AppImage`);
});
