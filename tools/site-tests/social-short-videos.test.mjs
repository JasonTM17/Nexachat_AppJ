import assert from 'node:assert/strict';
import test from 'node:test';
import { clipIdFromPath, clipShareUrl, shortVideo } from '../../site/social/social-short-videos.js';

const postId = 'c1b21033-0942-4509-aded-231123db8adb';
const mediaId = '5b5317e1-d3e3-4c08-8c01-18aa369a813a';
const url = `/api/v1/feed/videos/${mediaId}`;

test('a clip share uses the owned HTTPS path and an exact post identifier', () => {
  assert.equal(clipShareUrl(postId.toUpperCase()), `https://nexachat.io.vn/social/clip/${postId}`);
  assert.equal(clipIdFromPath(`/social/clip/${postId.toUpperCase()}/`), postId);
  for (const path of [
    `/social/clip/${postId}?version=old`, `/social/clip/${postId}/other`,
    `https://example.test/social/clip/${postId}`, '/social/clip/%2e%2e',
  ]) {
    assert.equal(clipIdFromPath(path), null);
    assert.equal(clipShareUrl(path), null);
  }
  assert.equal(clipShareUrl([postId]), null);
});

test('a visible clip requires server-verified MP4 duration and an authorized media route', () => {
  const author = { displayName: 'QA Author' };
  const post = { id: postId, author, body: 'QA caption', video: { durationMs: 90_000, mimeType: 'video/mp4', url } };
  assert.deepEqual(shortVideo(post), {
    id: postId, media: `/videos/${mediaId}`, name: author.displayName, caption: post.body,
  });
  for (const durationMs of [null, 0, -1, 90_001, '1000']) {
    assert.equal(shortVideo({ ...post, video: { ...post.video, durationMs } }), null);
  }
  for (const video of [
    null, { ...post.video, url: 'https://other.test' + url },
    { ...post.video, url: url + '?token=unexpected' }, { ...post.video, mimeType: 'video/webm' },
  ]) assert.equal(shortVideo({ ...post, video }), null);
  assert.equal(shortVideo({ ...post, id: mediaId + '/extra' }), null);
});
