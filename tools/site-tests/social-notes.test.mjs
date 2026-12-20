import { readFileSync } from 'node:fs';
import assert from 'node:assert/strict';
import test from 'node:test';
import { createSocialClient, SocialSessionError } from '../../site/social/social-client.js';
import {
  countNoteCharacters, noteImageRequestPath, noteImageVariantPath, readNotesSnapshot,
} from '../../site/social/social-notes.js';

const id = 'c3b077cc-04a5-45ab-91c6-ae90865aeb7c';
const serverNow = '2026-11-29T09:00:00Z';
const peer = {
  id, text: '<strong>plain note text</strong>', displayName: 'Lan',
  expiresAt: '2026-11-29T09:00:05Z', audience: 'CLOSE_FRIENDS', revision: 4,
};

test('note deadlines use server deltas and cannot be extended by a slow fetch', () => {
  const snapshot = { serverNow, own: null, notes: [peer] };
  const ready = readNotesSnapshot(snapshot, 100, 2200);
  assert.equal(ready.notes[0].deadline, 5100);
  assert.equal(ready.notes[0].text, peer.text);
  assert.equal(ready.notes[0].imagePath, null);
  assert.equal(ready.notes[0].audience, undefined);
  assert.equal(ready.notes[0].revision, undefined);
  assert.deepEqual(readNotesSnapshot(snapshot, 100, 5100).notes, []);
  assert.deepEqual(readNotesSnapshot(snapshot, 100, 9000).notes, []);
});

test('malformed snapshots fail closed and invalid Notes rows supply no content', () => {
  assert.throws(() => readNotesSnapshot({ serverNow: 'unknown', notes: [] }, 0, 0), TypeError);
  assert.throws(() => readNotesSnapshot({ serverNow, notes: null }, 0, 0), TypeError);
  const rows = [null, { ...peer, id: 'odd/path' }, { ...peer, expiresAt: '' }];
  assert.deepEqual(readNotesSnapshot({ serverNow, own: { ...peer, audience: null }, notes: rows }, 0, 0),
    { own: null, notes: [] });
  assert.equal(readNotesSnapshot({ serverNow, own: peer, notes: [] }, 0, 0).own.audience, 'CLOSE_FRIENDS');
  assert.equal(readNotesSnapshot({ serverNow, own: peer, notes: [] }, 0, 0).own.revision, 4);
  assert.equal(readNotesSnapshot({ serverNow, own: { ...peer, revision: undefined }, notes: [] }, 0, 0).own, null);
});

test('note character limit counts Vietnamese combining marks and emoji as graphemes', () => {
  assert.equal(countNoteCharacters('e\u0301'), 1);
  assert.equal(countNoteCharacters('👩🏽‍🚀'.repeat(80)), 80);
  assert.equal(countNoteCharacters('👩🏽‍🚀'.repeat(81)), 81);
});

test('only the author sees the moderated state and a suppressed note is never rendered as a peer note', () => {
  const suppressed = { ...peer, moderationHidden: true, canReply: false };
  const data = readNotesSnapshot({ serverNow, own: suppressed, notes: [suppressed] }, 0, 0);
  assert.equal(data.own.moderationHidden, true);
  assert.equal(data.own.canReply, false);
  assert.deepEqual(data.notes, []);
});

test('Notes expose the opaque report version to eligible readers without exposing an edit revision', () => {
  const reportVersion = 'c1b21033-0942-4509-aded-231123db8adb';
  const note = { ...peer, reportVersion };
  const data = readNotesSnapshot({ serverNow, own: note, notes: [note] }, 0, 0);
  assert.equal(data.own.reportVersion, null);
  assert.equal(data.notes[0].reportVersion, reportVersion);
  assert.equal(data.notes[0].revision, undefined);
  const malformed = readNotesSnapshot({ serverNow, own: null, notes: [{ ...note, reportVersion: '7' }] }, 0, 0);
  assert.equal(malformed.notes[0].reportVersion, null);
});

test('Notes requests require the current Social session and omit browser credentials and caches', async () => {
  const requests = [];
  const social = createSocialClient(async (path, init) => {
    requests.push({ path, init });
    if (path.endsWith('/login')) {
      return Response.json({
        accessToken: 'test-bearer',
        refreshToken: 'test-refresh',
        accessTokenExpiresIn: 300,
        user: { displayName: 'Lan' },
      });
    }
    return Response.json({ serverNow, own: null, notes: [] });
  });
  await assert.rejects(social.request('/notes'), SocialSessionError);
  assert.equal(requests.length, 0);
  await social.login('lan@example.test', 'fixture-input');
  await social.request('/notes');
  assert.deepEqual(requests[1], {
    path: '/api/social/v1/notes',
    init: {
      method: 'GET', headers: { Authorization: 'Bearer test-bearer' },
      credentials: 'omit', cache: 'no-store', redirect: 'error',
    },
  });
});

test('Social proxy includes exactly scoped Notes routes and keeps origin cache headers with edge no-store', () => {
  const config = JSON.parse(readFileSync(new URL('../../site/vercel.json', import.meta.url), 'utf8'));
  const notes = config.rewrites.filter((row) => row.source.startsWith('/api/social/v1/notes'));
  assert.deepEqual(notes, ['/api/social/v1/notes', '/api/social/v1/notes/:path*'].map((source) => ({
    source, destination: 'https://api.nexachat.io.vn' + source,
  })));
  const policy = config.headers.find((row) => row.source === '/api/social/v1/(.*)');
  const headers = Object.fromEntries(policy.headers.map(({ key, value }) => [key, value]));
  assert.equal(Object.hasOwn(headers, 'Cache-Control'), false,
    'the API decides no-store for JSON and private max-age for media');
  assert.equal(headers['X-Robots-Tag'], 'noindex, nofollow, noai, noimageai');
  assert.equal(headers['CDN-Cache-Control'], 'no-store');
  assert.equal(headers['Vercel-CDN-Cache-Control'], 'no-store');
});

test('readNotesSnapshot preserves optional avatarUrl cleanly', () => {
  const withAvatar = { ...peer, avatarUrl: 'https://cdn.example.test/a.jpg' };
  const data = readNotesSnapshot({ serverNow, own: withAvatar, notes: [withAvatar] }, 0, 0);
  assert.equal(data.own.avatarUrl, 'https://cdn.example.test/a.jpg');
  assert.equal(data.notes[0].avatarUrl, 'https://cdn.example.test/a.jpg');
  const bare = readNotesSnapshot({ serverNow, own: null, notes: [peer] }, 0, 0);
  assert.equal(bare.notes[0].avatarUrl, null);
});

test('Notes parse only the canonical authenticated image path for the same note and drop unsafe image URLs', () => {
  assert.equal(noteImageRequestPath(`/api/v1/notes/${id}/image?v=4`, id), `/notes/${id}/image?v=4`);
  assert.equal(noteImageRequestPath(`/api/social/v1/notes/${id}/image?v=12`, id), `/notes/${id}/image?v=12`);
  assert.equal(noteImageRequestPath(`/api/v1/notes/${id}/image`, id), `/notes/${id}/image`);
  // Width parameters on both API shapes are accepted and stripped from the stable base path.
  assert.equal(noteImageRequestPath(`/api/v1/notes/${id}/image?v=4&w=320`, id), `/notes/${id}/image?v=4`);
  assert.equal(noteImageRequestPath(`/api/social/v1/notes/${id}/image?v=12&w=640`, id), `/notes/${id}/image?v=12`);
  assert.equal(noteImageRequestPath(`/api/v1/notes/${id}/image?w=320`, id), `/notes/${id}/image`);
  assert.equal(noteImageRequestPath(`/api/social/v1/notes/${id}/image?w=640&v=9`, id), `/notes/${id}/image?v=9`);
  const other = '11111111-1111-4111-8111-111111111111';
  const unsafe = [
    null,
    undefined,
    '',
    `/api/v1/notes/${other}/image?v=4`,
    `https://evil.example/api/v1/notes/${id}/image?v=4`,
    `//evil.example/api/v1/notes/${id}/image?v=4`,
    `/api/v1/notes/${id}/image?v=4&x=1`,
    `/api/v1/notes/${id}/image?v=4&w=`,
    `/api/v1/notes/${id}/image?w=abc`,
    `/api/v1/notes/${id}/image?w=320&w=640`,
    `/api/v1/notes/${id}/image?v=4&v=5`,
    `/api/v1/notes/${id}/image?v=4&w=320&w=640`,
    `/api/v1/notes/${id}/image?next=/x`,
    `/api/v1/notes/${id}/image#w=320`,
    `/api/v1/files/avatars/${id}.png`,
    `/api/social/v1/notes/${id}/image/../x`,
    `../api/v1/notes/${id}/image`,
  ];
  for (const url of unsafe) {
    assert.equal(noteImageRequestPath(url, id), null, `rejects ${String(url)}`);
  }

  const photo = { ...peer, imageUrl: `/api/v1/notes/${id}/image?v=4` };
  const data = readNotesSnapshot({ serverNow, own: photo, notes: [photo] }, 0, 0);
  assert.equal(data.own.imagePath, `/notes/${id}/image?v=4`);
  assert.equal(data.notes[0].imagePath, `/notes/${id}/image?v=4`);

  // A server-supplied width is stripped from the base path so each slot picks its own width.
  const widthPhoto = { ...peer, imageUrl: `/api/social/v1/notes/${id}/image?v=4&w=640` };
  const widthData = readNotesSnapshot({ serverNow, own: widthPhoto, notes: [widthPhoto] }, 0, 0);
  assert.equal(widthData.own.imagePath, `/notes/${id}/image?v=4`);
  assert.equal(widthData.notes[0].imagePath, `/notes/${id}/image?v=4`);

  const malformed = { ...peer, imageUrl: 'https://evil.example/photo.png' };
  const safe = readNotesSnapshot({ serverNow, own: null, notes: [malformed] }, 0, 0);
  assert.equal(safe.notes.length, 1, 'a dropped image URL must not drop the text note');
  assert.equal(safe.notes[0].imagePath, null);
  assert.equal(safe.notes[0].text, peer.text);
});

test('noteImageVariantPath appends only allowlisted widths to a canonical base path', () => {
  const base = `/notes/${id}/image`;
  assert.equal(noteImageVariantPath(`${base}?v=4`, 320), `${base}?v=4&w=320`);
  assert.equal(noteImageVariantPath(`${base}?v=4`, 640), `${base}?v=4&w=640`);
  assert.equal(noteImageVariantPath(`${base}?v=4`, 960), `${base}?v=4&w=960`);
  assert.equal(noteImageVariantPath(base, 320), `${base}?w=320`);
  for (const width of [0, 160, 480, 641, 1080, -320, '320', null, undefined, 320.5]) {
    assert.equal(noteImageVariantPath(`${base}?v=4`, width), null, `rejects width ${String(width)}`);
  }
  for (const path of [
    null,
    undefined,
    '',
    `/api/v1/notes/${id}/image?v=4`,
    `/notes/${id}/image?v=4&w=320`,
    `/notes/${id}/image?x=1`,
    `/notes/${id}/image?v=`,
    `/notes/${id}/image?v=4&next=/x`,
    `/notes/odd/image?v=4`,
    `/notes/${id}/image/../x`,
  ]) {
    assert.equal(noteImageVariantPath(path, 320), null, `rejects path ${String(path)}`);
  }
});
