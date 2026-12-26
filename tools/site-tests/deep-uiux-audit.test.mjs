import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const read = (path) => readFileSync(new URL('../../' + path, import.meta.url), 'utf8');

test('stored language applies without writing #lang-* and exposes aria-current', async () => {
  const prev = {
    document: globalThis.document,
    window: globalThis.window,
    location: globalThis.location,
    history: globalThis.history,
    localStorage: globalThis.localStorage,
  };
  const makeLink = (lang) => ({
    attrs: { href: '#lang-' + lang },
    getAttribute(name) { return this.attrs[name] ?? null; },
    setAttribute(name, value) { this.attrs[name] = String(value); },
    removeAttribute(name) { delete this.attrs[name]; },
  });
  const viLink = makeLink('vi');
  const enLink = makeLink('en');
  const stored = new Map([['nexachat-lang', 'en']]);
  try {
    globalThis.location = { hash: '' };
    globalThis.history = {
      replaceState() { throw new Error('stored language must not rewrite the URL fragment'); },
    };
    globalThis.localStorage = {
      getItem: (key) => (stored.has(key) ? stored.get(key) : null),
      setItem: (key, value) => stored.set(key, value),
    };
    globalThis.window = { addEventListener() {} };
    globalThis.document = {
      documentElement: { dataset: {}, lang: 'vi' },
      getElementById: (id) => (id === 'lang-vi' || id === 'lang-en' ? {} : null),
      querySelectorAll: (selector) => (selector.startsWith('.language-switch') ? [viLink, enLink] : []),
      addEventListener() {},
    };
    await import(`../../site/lang.js?deep-audit=${Date.now()}-${Math.random()}`);
    assert.equal(globalThis.document.documentElement.dataset.lang, 'en');
    assert.equal(enLink.getAttribute('aria-current'), 'true');
    assert.equal(viLink.getAttribute('aria-current'), null);
  } finally {
    globalThis.document = prev.document;
    globalThis.window = prev.window;
    globalThis.location = prev.location;
    globalThis.history = prev.history;
    globalThis.localStorage = prev.localStorage;
  }
});

test('1:1 call overlay stays top-layer friendly and usable in short landscape', () => {
  const css = read('site/social/styles/conversation.css');
  assert.doesNotMatch(css, /\.chat-call-stage\s*\{[^}]*min-height:\s*420px;/);
  assert.match(css, /\.chat-call-overlay\s*\{[^}]*overflow-y:\s*auto;/);
  assert.match(css, /@media \(max-height: 480px\) \{[\s\S]*\.chat-call-circle-btn\s*\{\s*width:\s*44px;\s*height:\s*44px;\s*\}/);
  assert.match(css, /env\(safe-area-inset-bottom/);
  assert.match(css, /@media \(prefers-reduced-motion: reduce\) \{[\s\S]*chat-call-pulse|data-call-state="OUTGOING_RINGING"\] \.chat-call-avatar-ring/);
  const js = read('site/social/social-call.js');
  assert.match(js, /function closeBlockingDialogs\(\)[\s\S]*querySelectorAll\('dialog\[open\]'\)/);
  const invite = js.slice(js.indexOf("if (type === 'CALL_INVITE')"), js.indexOf("if (!call || call.callId !== callId) return;"));
  assert.ok(invite.indexOf('closeBlockingDialogs();') !== -1);
  assert.ok(invite.indexOf('closeBlockingDialogs();') < invite.indexOf('renderUi();'));
});

test('web chat a11y and lifecycle regressions stay fixed', () => {
  const html = read('site/social/index.html');
  const fileInput = html.match(/<input[^>]*id="chat-file-input"[^>]*>/)?.[0] || '';
  assert.match(fileInput, /tabindex="-1"/);
  const sync = html.match(/<span[^>]*id="chat-sync-status"[^>]*>/)?.[0] || '';
  assert.match(sync, /role="status"/);
  assert.match(sync, /aria-live="polite"/);
  assert.doesNotMatch(read('site/social/chat/ui/labels.js'), /Sync fallback/);
  assert.match(read('site/social/social-app.js'), /chatUnreadLabel: '\{n\} tin chưa đọc'/);
  assert.match(read('site/social/social-app.js'), /chatUnreadLabel: '\{n\} unread messages'/);
  assert.match(read('site/social/chat/ui/media.js'), /audio\.setAttribute\('aria-label', att\.originalName \|\| tr\('audioLabel'\)\)/);
  assert.match(read('site/social/chat/ui/media.js'), /video\.setAttribute\('aria-label', att\.originalName \|\| tr\('videoLabel'\)\)/);
  const groupCss = read('site/social/group-call.css');
  assert.match(groupCss, /\.gc-room\s*\{[^}]*env\(safe-area-inset-bottom/);
  assert.match(read('site/social/styles/dialogs.css'), /html:has\(dialog\[open\]\)/);
  assert.match(read('site/social/social-notes.js'), /confirmAction\(message, remove/);
  assert.match(read('site/social/social-app.js'),
    /confirmAction,\s*\n\s*onHydrated: \(\) => markNotesSettled\(\),\s*\n\s*autoRefreshPaused: \(\) => socialChat\?\.isRealtimeConnected\?\.\(\) === true,\s*\n\s*\}\);/);
});

test('feed, header and dock reserve touch size, safe areas and scroll locking', () => {
  const feed = read('site/social/styles/feed.css');
  assert.match(feed, /@media \(pointer: coarse\) \{[\s\S]*?\.reaction-pill \{ min-height: 44px; min-width: 44px; \}/);
  assert.match(feed, /\.post-caption-toggle\s*\{[^}]*min-height:\s*44px;/);
  // Comment actions also clear the floating dock when focus/click scrolls them into view.
  assert.match(feed, /@media \(max-width: 860px\)\s*\{\s*\.post-actions-row \.action-pill\s*\{\s*scroll-margin-block:\s*var\(--header-clearance\) calc\(92px \+ env\(safe-area-inset-bottom, 0px\)\);/);
  assert.match(feed, /@media \(max-width: 860px\)\s*\{\s*\.comment-actions \.action-pill\s*\{\s*scroll-margin-block:\s*var\(--header-clearance\) calc\(92px \+ env\(safe-area-inset-bottom, 0px\)\);/);
  const compact = read('site/social/styles/compact.css');
  assert.match(compact, /\.social-header:has\(\.settings-disclosure\[open\]\)\s*\{\s*z-index:\s*45;\s*\}/);
  assert.match(compact, /\.social-header:has\(\.activity-disclosure\[open\]\)\s*\{\s*z-index:\s*45;\s*\}/);
  assert.match(compact, /\.activity-panel\s*\{[^}]*max-block-size:\s*min\(46rem,\s*calc\(100dvh - 176px - env\(safe-area-inset-bottom, 0px\)\)\);[^}]*padding-block-end:\s*calc\(30px \+ env\(safe-area-inset-bottom, 0px\)\);/);
  assert.doesNotMatch(compact.slice(compact.indexOf('@media (max-width: 860px)'), compact.indexOf('@media (max-width: 420px)')),
    /max-block-size:\s*min\(46rem,\s*calc\(100dvh - 11rem/, 'settings/activity height must not shrink with rem-based text zoom');
  // Mobile post actions stay single-line words: equal 1fr columns forced "Comments" to break mid-word at 150-200% text.
  assert.match(feed, /@media \(max-width: 30rem\)\s*\{\s*\.post-actions-row\s*\{[^}]*display:\s*flex;[^}]*flex-wrap:\s*wrap;[^}]*justify-content:\s*center;/);
  assert.match(feed, /\.post-actions-row \.action-pill\s*\{[^}]*flex:\s*1 1 auto;[^}]*width:\s*auto;[^}]*min-width:\s*max-content;[^}]*max-width:\s*100%;/);
  // Narrow phones keep 44px AA targets so the full wordmark fits beside them at 150% type.
  assert.match(compact, /@media \(max-width: 360px\)\s*\{\s*\/\*[^*]*\*\/\s*\.settings-trigger,\s*\.activity-trigger,\s*\.header-user-pill\s*\{\s*min-width:\s*44px;\s*\}\s*\}/);
  const social = read('site/social/social.css');
  assert.match(social, /\.social-layout\s*\{[^}]*padding-inline:\s*max\(var\(--gutter\), env\(safe-area-inset-left, 0px\)\) max\(var\(--gutter\), env\(safe-area-inset-right, 0px\)\);/);
  assert.match(social, /\.header-inner\s*\{[^}]*padding-block-start:\s*calc\(6px \+ env\(safe-area-inset-top, 0px\)\);/);
  const dialogs = read('site/social/styles/dialogs.css');
  assert.match(dialogs, /\.author-close-btn\s*\{[^}]*inline-size:\s*44px;[^}]*min-block-size:\s*44px;/);
});

test('shared clip deep links open on load without relying on idle prefetch', () => {
  const js = read('site/social/social-app.js');
  assert.match(js, /openPendingClipDeepLink\(\);/);
  assert.match(js, /path\.match\(\/\^\\\/social\\\/clip\\\/\(\[0-9a-f\]\{8\}/);
  assert.match(js, /pendingClipDeepLinkOpened = true;\s*\n\s*openShortsDialog\(postId, null\);/);
  const shorts = read('site/social/social-short-videos.js');
  assert.match(shorts, /if \(existingIndex !== -1\) \{\s*\n\s*if \(existingIndex !== index\) show\(existingIndex\);/);
});

test('static account deletion, join fallback and download platform fixes stay in place', () => {
  const html = read('site/delete-account.html');
  for (const id of ['btn-send-code-vi', 'btn-delete-account-vi', 'btn-send-code', 'btn-delete-account']) {
    const tag = html.match(new RegExp(`<button[^>]*id="${id}"[^>]*>`))?.[0] || '';
    assert.match(tag, /data-busy-label="[^"]+"/, id);
  }
  const js = read('site/delete-account.js');
  assert.match(js, /setFlowBusy\(true, 'send'\)/);
  assert.match(js, /setFlowBusy\(true, 'delete'\)/);
  const joinHtml = read('site/join/index.html');
  assert.match(joinHtml, /id="app-fallback"[^>]*role="status"[^>]*aria-live="polite"[^>]*tabindex="-1"/);
  const download = read('site/download.js');
  assert.match(download, /\/cros\|chrome os\/\.test\(ua\)/);
  assert.match(download, /uaDataPlatform === 'android'/);
  const style = read('site/style.css');
  assert.match(style, /\.install-hint a\s*\{[^}]*min-height:\s*2\.75rem;/);
});

test('Android suspended-account errors are localized and end the session', () => {
  const en = read('android/app/src/main/res/values/strings.xml');
  const vi = read('android/app/src/main/res/values-vi/strings.xml');
  assert.match(en, /name="error_account_suspended">This account is suspended\.</);
  assert.match(vi, /name="error_account_suspended">Tài khoản này đã bị tạm khóa\.</);
  assert.match(read('android/app/src/main/java/com/nexachat/feature/auth/model/ApiErrorText.java'), /"ACCOUNT_SUSPENDED"\.equals\(code\)/);
  assert.match(read('android/app/src/main/java/com/nexachat/core/network/client/TokenRefreshRules.java'), /"ACCOUNT_SUSPENDED"\.equals\(errorCode\)/);
});
