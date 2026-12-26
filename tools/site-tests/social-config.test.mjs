import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fetchSocialConfig, SocialApiError } from '../../site/social/social-client.js';
import { logicalAssetPath, logicalModulePreloads } from './social-assets.mjs';

function jsonResponse(status, payload) {
  return new Response(JSON.stringify(payload), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

const announcement = {
  titleVi: 'Thông báo bảng tin',
  bodyVi: 'Nội dung tiếng Việt',
  titleEn: 'Feed notice',
  bodyEn: 'English body',
};

test('fetchSocialConfig reads the anonymous same-origin config with no credentials or cache', async () => {
  const calls = [];
  const config = await fetchSocialConfig(async (url, init) => {
    calls.push({ url, init });
    return jsonResponse(200, {
      webEnabled: true,
      videoUploadsEnabled: false,
      announcement,
    });
  });

  assert.deepEqual(config, {
    webEnabled: true,
    videoUploadsEnabled: false,
    shortVideosVisible: true,
    announcement,
  });
  assert.equal(calls.length, 1);
  assert.equal(calls[0].url, '/api/social/v1/config');
  assert.equal(calls[0].init.method, 'GET');
  assert.equal(calls[0].init.credentials, 'omit');
  assert.equal(calls[0].init.cache, 'no-store');
  assert.equal(calls[0].init.redirect, 'error');
  assert.equal(calls[0].init.headers, undefined);
  assert.equal(calls[0].init.body, undefined);
});

test('fetchSocialConfig accepts a valid payload without an announcement', async () => {
  const config = await fetchSocialConfig(async () => jsonResponse(200, {
    webEnabled: false,
    videoUploadsEnabled: false,
    shortVideosVisible: false,
    announcement: null,
  }));
  assert.deepEqual(config, {
    webEnabled: false,
    videoUploadsEnabled: false,
    shortVideosVisible: false,
    announcement: null,
  });
});

test('fetchSocialConfig returns trimmed googleWebClientId when provided and rejects non-string values', async () => {
  const configured = await fetchSocialConfig(async () => jsonResponse(200, {
    webEnabled: true,
    videoUploadsEnabled: true,
    shortVideosVisible: true,
    announcement: null,
    googleWebClientId: '  12345-runtime.apps.googleusercontent.com  ',
  }));
  assert.equal(configured.googleWebClientId, '12345-runtime.apps.googleusercontent.com');

  const unconfigured = await fetchSocialConfig(async () => jsonResponse(200, {
    webEnabled: true,
    videoUploadsEnabled: true,
    shortVideosVisible: true,
    announcement: null,
    googleWebClientId: null,
  }));
  assert.equal('googleWebClientId' in unconfigured, false);

  await assert.rejects(
    () => fetchSocialConfig(async () => jsonResponse(200, {
      webEnabled: true,
      videoUploadsEnabled: true,
      shortVideosVisible: true,
      announcement: null,
      googleWebClientId: 12345,
    })),
    (error) => error instanceof SocialApiError && error.status === 200,
  );
});

test('fetchSocialConfig surfaces mapsEnabled only when true and rejects non-boolean', async () => {
  const enabled = await fetchSocialConfig(async () => jsonResponse(200, {
    webEnabled: true, videoUploadsEnabled: true, shortVideosVisible: true, announcement: null, mapsEnabled: true,
  }));
  assert.equal(enabled.mapsEnabled, true);

  const disabled = await fetchSocialConfig(async () => jsonResponse(200, {
    webEnabled: true, videoUploadsEnabled: true, shortVideosVisible: true, announcement: null, mapsEnabled: false,
  }));
  assert.equal('mapsEnabled' in disabled, false);

  await assert.rejects(
    () => fetchSocialConfig(async () => jsonResponse(200, {
      webEnabled: true, videoUploadsEnabled: true, shortVideosVisible: true, announcement: null, mapsEnabled: 'yes',
    })),
    (error) => error instanceof SocialApiError && error.status === 200,
  );
});

test('fetchSocialConfig surfaces trimmed webPushPublicKey and rejects non-string values', async () => {
  const configured = await fetchSocialConfig(async () => jsonResponse(200, {
    webEnabled: true,
    videoUploadsEnabled: true,
    shortVideosVisible: true,
    announcement: null,
    webPushPublicKey: '  BP_valid_vapid_pub  ',
  }));
  assert.equal(configured.webPushPublicKey, 'BP_valid_vapid_pub');

  const absent = await fetchSocialConfig(async () => jsonResponse(200, {
    webEnabled: true,
    videoUploadsEnabled: true,
    shortVideosVisible: true,
    announcement: null,
    webPushPublicKey: null,
  }));
  assert.equal('webPushPublicKey' in absent, false);

  await assert.rejects(
    () => fetchSocialConfig(async () => jsonResponse(200, {
      webEnabled: true,
      videoUploadsEnabled: true,
      shortVideosVisible: true,
      announcement: null,
      webPushPublicKey: 123,
    })),
    (error) => error instanceof SocialApiError && error.status === 200,
  );
});

test('fetchSocialConfig exposes valid appUpdate metadata and ignores malformed update blocks', async () => {
  const configured = await fetchSocialConfig(async () => jsonResponse(200, {
    webEnabled: true,
    videoUploadsEnabled: true,
    shortVideosVisible: true,
    announcement: null,
    appUpdate: {
      latestVersionCode: 1002071,
      latestVersionName: '1.2.71',
      minSupportedVersionCode: 0,
      releasedAt: '2026-12-15T00:00:00Z',
      gracePeriodDays: 15,
      apkUrl: 'https://github.com/JasonTM17/Nexachat_AppJ/releases/download/v1.2.71/nexachat-v1.2.71.apk',
      sha256: 'a'.repeat(64),
      releaseNotes: 'notes',
    },
  }));
  assert.deepEqual(configured, {
    webEnabled: true,
    videoUploadsEnabled: true,
    shortVideosVisible: true,
    announcement: null,
    appUpdate: { latestVersionCode: 1002071, latestVersionName: '1.2.71' },
  });

  for (const appUpdate of [
    null,
    undefined,
    {},
    { latestVersionCode: 1002071 },
    { latestVersionCode: 1002070, latestVersionName: '1.2.71' },
    { latestVersionCode: '1002071', latestVersionName: '1.2.71' },
  ]) {
    const config = await fetchSocialConfig(async () => jsonResponse(200, {
      webEnabled: true,
      videoUploadsEnabled: true,
      shortVideosVisible: true,
      announcement: null,
      appUpdate,
    }));
    assert.equal('appUpdate' in config, false, JSON.stringify(appUpdate));
  }
});

test('fetchSocialConfig fails closed for malformed JSON and missing or non-boolean flags', async () => {
  const malformedBodies = [
    '{not-json',
    JSON.stringify(null),
    JSON.stringify({}),
    JSON.stringify({ webEnabled: true }),
    JSON.stringify({ videoUploadsEnabled: false }),
    JSON.stringify({ webEnabled: 'true', videoUploadsEnabled: false }),
    JSON.stringify({ webEnabled: true, videoUploadsEnabled: 0 }),
    JSON.stringify({ webEnabled: true, videoUploadsEnabled: true, shortVideosVisible: 'false' }),
  ];

  for (const body of malformedBodies) {
    let fetched = 0;
    await assert.rejects(
      () => fetchSocialConfig(async () => {
        fetched += 1;
        return new Response(body, {
          status: 200,
          headers: { 'Content-Type': 'application/json' },
        });
      }),
      (error) => error instanceof SocialApiError && error.status === 200,
      body,
    );
    assert.equal(fetched, 1);
  }
});

test('fetchSocialConfig fails closed for an invalid announcement shape or blank copy', async () => {
  const invalidAnnouncements = [
    'not-an-object',
    {},
    { ...announcement, bodyVi: '   ' },
    { ...announcement, titleEn: undefined },
    { ...announcement, bodyEn: null },
  ];

  for (const invalid of invalidAnnouncements) {
    await assert.rejects(
      () => fetchSocialConfig(async () => jsonResponse(200, {
        webEnabled: true,
        videoUploadsEnabled: true,
        announcement: invalid,
      })),
      (error) => error instanceof SocialApiError && error.status === 200,
      JSON.stringify(invalid),
    );
  }
});

test('fetchSocialConfig propagates non-2xx and transport failures instead of enabling the surface', async () => {
  for (const status of [403, 404, 500]) {
    await assert.rejects(
      () => fetchSocialConfig(async () => jsonResponse(status, { error: { code: 'NOPE' } })),
      (error) => error instanceof SocialApiError && error.status === status,
    );
  }

  const transport = new TypeError('network unavailable');
  await assert.rejects(
    () => fetchSocialConfig(async () => {
      throw transport;
    }),
    (error) => error === transport,
  );
});

test('the social page discovers every eager module before running the entry script', () => {
  const directory = new URL('../../site/social/', import.meta.url);
  const html = readFileSync(new URL('index.html', directory), 'utf8');
  const head = html.slice(0, html.indexOf('</head>'));
  const entry = head.match(/<script type="module" src="([^"]+)"><\/script>/);
  assert.ok(entry, 'Social must have a module script in the document head');
  const entryLogical = logicalAssetPath(entry[1]);
  assert.ok(entryLogical.startsWith('/social/'), 'the entry must be a Social module');
  const entryModule = entryLogical.slice('/social/'.length);
  assert.match(entryModule, /^[^"/]+\.js$/, 'social-app.js remains the module entry');

  const imports = new Set();
  const pending = [entryModule];
  while (pending.length > 0) {
    const importer = new URL(pending.pop(), directory);
    const source = readFileSync(importer, 'utf8');
    for (const [, relative] of source.matchAll(/^import\s+[^;]+?\sfrom\s+['"](\.\.?\/[^'"]+\.js)['"]/gm)) {
      const resolved = new URL(relative, importer);
      assert.ok(resolved.href.startsWith(directory.href), relative);
      const module = resolved.href.slice(directory.href.length);
      if (module !== entryModule && !imports.has(module)) {
        imports.add(module);
        pending.push(module);
      }
    }
  }

  const beforeEntry = head.slice(0, entry.index);
  const preload = logicalModulePreloads(beforeEntry);
  assert.ok(imports.size > 0, 'The module entry must have static imports');
  assert.deepEqual(preload.sort(), [...imports].sort());
});

test('the social page keeps interactive panels behind the config arbiter and wires the video/language gates', () => {
  // tools/site-tests deliberately stays browser-free; the small DOM shim does
  // not implement the full app surface (classList, dialog, media nodes and
  // rendering). These source-level assertions pin the bootstrap contract that
  // the transport tests above cannot execute directly.
  const html = readFileSync(new URL('../../site/social/index.html', import.meta.url), 'utf8');
  const app = readFileSync(new URL('../../site/social/social-app.js', import.meta.url), 'utf8');

  assert.match(html, /<section class="card announcement-card" id="announcement-card"[^>]*hidden>/);
  assert.match(html, /<section class="card unavailable-card" id="unavailable-panel"[^>]*hidden>/);
  assert.match(html, /<section class="card auth-card" id="signed-out-panel"[^>]*hidden>/);
  assert.match(html, /<div class="workspace" id="workspace" hidden>/);
  assert.match(html, /<input [^>]*id="post-media"[^>]*accept="image\/jpeg,image\/png,image\/webp,video\/mp4"[^>]*aria-describedby="media-help">/);

  const extractFunction = (name) => {
    const match = app.match(new RegExp(`function ${name}\\(\\) \\{[\\s\\S]*?\\n\\}`));
    assert.ok(match, `${name} must exist`);
    return match[0];
  };

  const surface = extractFunction('applySurfaceState');
  assert.match(surface, /const member = enabled && Boolean\(account\)/);
  assert.match(surface, /const startupSkeleton = startupHintPending && !member/);
  assert.match(surface, /els\.welcome\.hidden = member \|\| startupSkeleton/);
  assert.match(surface, /els\.workspace\.hidden = !member && !startupSkeleton/);
  assert.match(surface, /els\.workspaceSkeleton\.hidden = !startupSkeleton/);
  assert.match(surface, /els\.signedOut\.hidden = !enabled \|\| member/);
  for (const panel of ['session', 'composer', 'feedPanel']) {
    assert.match(surface, new RegExp(`els\\.${panel}\\.hidden = !member`));
  }
  assert.match(surface, /surfaceState === 'disabled' \? 'socialDisabled'/);
  assert.match(surface, /surfaceState === 'unavailable' \? 'configUnavailable'/);

  assert.match(app, /let surfaceState = 'loading';/);
  assert.match(app, /surfaceState = config\.webEnabled \? 'enabled' : 'disabled';/);
  assert.match(app, /surfaceState = 'unavailable';/);
  assert.match(app, /document\.addEventListener\('visibilitychange', \(\) => \{/);

  const renderAnnouncement = extractFunction('renderAnnouncement');
  assert.match(renderAnnouncement, /lang === 'en' \? announcement\.titleEn : announcement\.titleVi/);
  assert.match(renderAnnouncement, /lang === 'en' \? announcement\.bodyEn : announcement\.bodyVi/);

  const videoGate = extractFunction('applyVideoGate');
  assert.match(videoGate, /'image\/jpeg,image\/png,image\/webp'/);
  assert.match(videoGate, /'image\/jpeg,image\/png,image\/webp,video\/mp4'/);
  assert.match(videoGate, /videoOff \? 'mediaHelpImagesOnly' : 'mediaHelp'/);
});
