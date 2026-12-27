import assert from 'node:assert/strict';
import test from 'node:test';
import { readFileSync } from 'node:fs';
import { createClipComments } from '../../site/social/clip-comments.js';

const CLIP_ID = 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa';
const MEDIA_CSS = readFileSync(new URL('../../site/social/styles/media.css', import.meta.url), 'utf8');
const SHORTS_CSS = readFileSync(new URL('../../site/social/styles/shorts.css', import.meta.url), 'utf8');
const INDEX_HTML = readFileSync(new URL('../../site/social/index.html', import.meta.url), 'utf8');

const copy = {
  vi: {
    openComments: 'Mở bình luận', closeComments: 'Đóng bình luận', commentsHeading: 'Bình luận',
    commentsLoading: 'Đang tải bình luận…', commentsEmpty: 'Chưa có bình luận nào. Hãy bình luận đầu tiên!',
    commentsFailed: 'Chưa tải được bình luận.', commentsLoadMore: 'Tải thêm', retry: 'Thử lại',
    commentPlaceholder: 'Viết bình luận…', commentSend: 'Gửi', commentSending: 'Đang gửi…',
    commentSendFailed: 'Không gửi được bình luận.', deleteComment: 'Xóa', commentDeleteFailed: 'Không xóa được bình luận.',
    confirmDeleteComment: 'Xóa bình luận này?',
    like: 'Thích', liked: 'Đã thích', viewProfile: 'Xem trang cá nhân của {name}',
  },
  en: {
    openComments: 'Open comments', closeComments: 'Close comments', commentsHeading: 'Comments',
    commentsLoading: 'Loading comments…', commentsEmpty: 'No comments yet.',
    commentsFailed: 'Could not load comments.', commentsLoadMore: 'Load more', retry: 'Try again',
    commentPlaceholder: 'Write a comment…', commentSend: 'Send', commentSending: 'Sending…',
    commentSendFailed: 'Could not send the comment.', deleteComment: 'Delete', commentDeleteFailed: 'Could not delete the comment.',
    confirmDeleteComment: 'Delete this comment?',
    like: 'Like', liked: 'Liked', viewProfile: 'View profile for {name}',
  },
};

function createStubDocument() {
  const elements = new Map();
  const doc = { activeElement: null, body: null, documentElement: null };
  function makeNode(tag) {
    const attributes = new Map();
    const listeners = new Map();
    const classes = new Set();
    let disabledState = false;
    const node = {
      tagName: String(tag).toUpperCase(),
      id: '',
      parentElement: null,
      children: [],
      dataset: {},
      hidden: false,
      value: '',
      placeholder: '',
      type: '',
      _text: '',
      get textContent() { return this._text; },
      set textContent(value) { this._text = String(value ?? ''); },
      get className() { return [...classes].join(' '); },
      set className(value) {
        classes.clear();
        String(value || '').split(/\s+/).filter(Boolean).forEach((name) => classes.add(name));
      },
      classList: {
        toggle(name, force) {
          const on = force === undefined ? !classes.has(name) : Boolean(force);
          if (on) classes.add(name); else classes.delete(name);
          return on;
        },
        add(...names) { names.forEach((name) => classes.add(name)); },
        remove(...names) { names.forEach((name) => classes.delete(name)); },
        contains(name) { return classes.has(name); },
      },
      setAttribute(name, value) { attributes.set(name, String(value)); },
      getAttribute(name) { return attributes.has(name) ? attributes.get(name) : null; },
      removeAttribute(name) { attributes.delete(name); },
      addEventListener(type, fn) {
        const list = listeners.get(type) || [];
        list.push(fn);
        listeners.set(type, list);
      },
      dispatchEvent(event) {
        const list = [...(listeners.get(event.type) || [])];
        for (const fn of list) fn.call(node, event);
        return true;
      },
      append(...nodes) {
        for (const node of nodes) {
          if (node && typeof node === 'object') node.parentElement = this;
          this.children.push(node);
        }
      },
      replaceChildren(...nodes) {
        for (const child of this.children) {
          if (child && typeof child === 'object') child.parentElement = null;
        }
        this.children = [];
        this.append(...nodes);
      },
      remove() {
        const parent = this.parentElement;
        if (!parent) return;
        const index = parent.children.indexOf(this);
        if (index >= 0) parent.children.splice(index, 1);
        this.parentElement = null;
      },
      querySelector(selector) {
        const cls = String(selector || '').startsWith('.') ? String(selector).slice(1) : null;
        if (!cls) return null;
        const visit = (node) => {
          for (const child of node?.children || []) {
            if (child?.classList?.contains(cls)) return child;
            const found = visit(child);
            if (found) return found;
          }
          return null;
        };
        return visit(this);
      },
      contains(target) { return target === this || this.children.some((child) => child === target || child?.contains?.(target)); },
      focus() { if (!this.hidden && !this.disabled) doc.activeElement = this; },
      blur() { if (doc.activeElement === this) doc.activeElement = doc.body; },
    };
    Object.defineProperty(node, 'disabled', {
      get: () => disabledState,
      set(value) {
        disabledState = Boolean(value);
        if (disabledState && doc.activeElement === node) doc.activeElement = doc.body;
      },
      enumerable: true,
      configurable: true,
    });
    return node;
  }
  doc.createElement = (tag) => makeNode(tag);
  doc.body = makeNode('body');
  doc.documentElement = makeNode('html');
  doc.activeElement = doc.body;
  doc.getElementById = (id) => {
    if (!elements.has(id)) {
      const node = makeNode('div');
      node.id = id;
      elements.set(id, node);
    }
    return elements.get(id);
  };
  return { doc, elements, makeNode, byId: doc.getElementById };
}

function findByClass(root, className) {
  const found = [];
  const walk = (node) => {
    for (const child of node?.children || []) {
      if (child?.classList?.contains(className)) found.push(child);
      walk(child);
    }
  };
  walk(root);
  return found;
}

const flush = () => new Promise((resolve) => setImmediate(resolve));

function commentFixtures() {
  return [
    {
      id: 'c-1', author: { id: 'u-1', displayName: 'Nguyễn An' }, body: 'Tuyệt vời!', mine: false,
      createdAt: '2026-12-18T10:00:00Z', reactions: [{ emoji: '👍', count: 2, mine: true }],
    },
    {
      id: 'c-2', author: { id: 'me', displayName: 'Minh An' }, mine: true,
      body: 'Cảm ơn bạn nhiều nhé, video rất hữu ích cho buổi tối hôm nay!',
      createdAt: '2026-12-18T11:00:00Z', reactions: [],
    },
    {
      id: 'c-3', author: { id: 'u-2', displayName: 'Khánh Quốc' }, body: 'Đúng vậy!',
      createdAt: '2026-12-18T12:00:00Z', parentCommentId: 'c-1', parentAuthorName: 'Nguyễn An', reactions: [],
    },
    {
      id: 'c-4', author: { id: 'u-3', displayName: 'Ngọc Anh' }, mine: false,
      body: 'Một bình luận rất dài để kiểm tra cách xuống dòng và khoảng cách trong bubble. '.repeat(4),
      createdAt: '2026-12-18T13:00:00Z', reactions: [{ emoji: '❤️', count: 1, mine: false }],
    },
  ];
}

function harness({ language = 'vi', page = { items: [], nextCursor: null }, onRequest, openAuthorProfile, openReport, nextClientId, confirmAction } = {}) {
  const { doc, byId } = createStubDocument();
  const requests = [];
  const errors = [];
  const changes = [];
  const client = {
    async request(path, options = {}) {
      const record = { path, method: options.method || 'GET', body: options.body };
      requests.push(record);
      if (onRequest) {
        const custom = await onRequest(path, options, record);
        if (custom !== undefined) return custom;
      }
      if (path.startsWith(`/posts/${CLIP_ID}/comments?limit=20`)) {
        return typeof page === 'function' ? page(path) : page;
      }
      throw new Error(`Unexpected request ${record.method} ${path}`);
    },
  };
  let comments;
  comments = createClipComments({
    byId,
    document: doc,
    window: { crypto: { randomUUID: nextClientId || (() => 'client-uuid-1') } },
    dialog: byId('shorts-dialog'),
    client,
    renderAvatarInto: (container, author) => { container.textContent = (author?.displayName || 'N').slice(0, 1); },
    setButtonLabel: (button, text) => { button.textContent = text; },
    onError: (error) => errors.push(error),
    onCommentsChanged: (clipId, count) => changes.push({ clipId, count }),
    language: () => language,
    copy: () => copy[language],
    currentClip: () => ({ id: CLIP_ID }),
    generation: () => 1,
    isActive: () => true,
    isPending: () => false,
    render: () => comments.render(),
    openAuthorProfile,
    openReport,
    confirmAction,
  });
  comments.setClip(0);
  const click = (id) => byId(id).dispatchEvent(new Event('click'));
  const open = async () => {
    click('shorts-comments');
    await flush();
    await flush();
  };
  return { doc, byId, comments, requests, errors, changes, click, open };
}

test('Shorts comments CSS reuses feed bubble tokens and compact inline hierarchy', () => {
  const rule = (css, selector) => css.match(new RegExp(selector.replace(/[.*+?^${}()|[\]\\]/g, '\\$&') + '\\s*\\{([^}]*)\\}'))?.[1] ?? '';

  // Same soft-surface bubble language as feed.css comments, pinned to the dark Shorts viewer.
  const drawer = rule(MEDIA_CSS, '.shorts-comments-drawer');
  assert.match(drawer, /--surface-high:\s*#2c292d;/);
  assert.match(drawer, /--comment-bubble-bg:\s*var\(--surface-high\);/);
  assert.match(drawer, /--comment-bubble-border:\s*color-mix\(in srgb, var\(--hairline\) 62%, transparent\);/);
  assert.match(drawer, /--comment-action-hover:\s*color-mix\(in srgb, var\(--ink\) 8%, transparent\);/);
  assert.match(drawer, /color-scheme:\s*dark;/);

  // Compact bubble rows: top-aligned avatar, inline semibold author + body, fit-content bubble.
  const item = rule(MEDIA_CSS, '.shorts-comment-item');
  assert.match(item, /position:\s*relative;/);
  assert.match(item, /padding-inline-start:\s*40px;/);
  assert.match(rule(MEDIA_CSS, '.shorts-comment-item.is-reply'), /margin-inline-start:\s*clamp\(12px,\s*5vw,\s*28px\);/);
  const avatar = rule(MEDIA_CSS, '.shorts-comment-avatar');
  assert.match(avatar, /position:\s*absolute;/);
  assert.match(avatar, /inset-inline-start:\s*0;/);
  assert.match(avatar, /inset-block-start:\s*2px;/);
  assert.match(avatar, /inline-size:\s*32px;/);
  assert.match(avatar, /block-size:\s*32px;/);
  const bubble = rule(MEDIA_CSS, '.shorts-comment-bubble');
  assert.match(bubble, /width:\s*fit-content;/);
  assert.match(bubble, /max-width:\s*min\(100%,\s*34rem\);/);
  assert.match(bubble, /padding:\s*7px 12px 8px;/);
  assert.match(bubble, /border:\s*1px solid var\(--comment-bubble-border\);/);
  assert.match(bubble, /border-radius:\s*4px 16px 16px 16px;/);
  assert.match(bubble, /background:\s*var\(--comment-bubble-bg\);/);
  assert.match(bubble, /line-height:\s*1\.45;/);
  assert.match(rule(MEDIA_CSS, '.shorts-comment-parent'), /display:\s*block;/);
  assert.match(rule(MEDIA_CSS, '.shorts-comment-parent'), /color:\s*var\(--comment-primary\);/);
  assert.match(rule(MEDIA_CSS, '.shorts-comment-parent'), /font-size:\s*0\.8125rem;/);
  assert.match(rule(MEDIA_CSS, '.shorts-comment-parent'), /font-weight:\s*600;/);
  assert.match(rule(MEDIA_CSS, '.shorts-comment-author-btn'), /display:\s*inline;/);
  assert.match(rule(MEDIA_CSS, '.shorts-comment-author-btn'), /margin:\s*0 0\.3em 0 0;/);
  const authorName = rule(MEDIA_CSS, '.shorts-comment-author-btn strong,\n.shorts-comment-author-name');
  assert.match(authorName, /display:\s*inline;/);
  assert.match(authorName, /font-size:\s*0\.875rem;/);
  assert.match(authorName, /font-weight:\s*600;/);
  assert.match(MEDIA_CSS, /\.shorts-comment-author-name\s*\{\s*margin-inline-end:\s*0\.3em;\s*\}/);
  const text = rule(MEDIA_CSS, '.shorts-comment-text');
  assert.match(text, /display:\s*inline;/);
  assert.match(text, /font-size:\s*0\.9375rem;/);
  assert.match(text, /line-height:\s*1\.45;/);
  assert.match(text, /white-space:\s*pre-wrap;/);
  assert.match(text, /overflow-wrap:\s*anywhere;/);

  // Low-noise footer: muted timestamp + transparent text actions that only tint on hover/press.
  const footer = rule(MEDIA_CSS, '.shorts-comment-footer');
  assert.match(footer, /display:\s*flex;/);
  assert.match(footer, /flex-wrap:\s*wrap;/);
  assert.match(footer, /padding-inline-start:\s*13px;/);
  const time = rule(MEDIA_CSS, '.shorts-comment-time');
  assert.match(time, /min-block-size:\s*32px;/);
  assert.match(time, /color:\s*var\(--muted\);/);
  assert.match(time, /font-size:\s*0\.75rem;/);
  const actionsRule = rule(MEDIA_CSS, '.shorts-comment-actions .shorts-comment-like,\n.shorts-comment-actions .shorts-comment-reply,\n.shorts-comment-actions .shorts-comment-report,\n.shorts-comment-actions .shorts-comment-delete');
  assert.match(actionsRule, /min-block-size:\s*32px;/);
  assert.match(actionsRule, /border-radius:\s*999px;/);
  assert.match(actionsRule, /background:\s*transparent;/);
  assert.match(actionsRule, /color:\s*var\(--muted\);/);
  assert.match(actionsRule, /font-size:\s*0\.8125rem;/);
  assert.match(actionsRule, /font-weight:\s*600;/);
  assert.doesNotMatch(actionsRule, /background:\s*var\(--surface/);
  assert.match(MEDIA_CSS, /\.shorts-comment-actions \.shorts-comment-like:hover:not\(:disabled\),\s*\.shorts-comment-actions \.shorts-comment-reply:hover:not\(:disabled\),\s*\.shorts-comment-actions \.shorts-comment-report:hover:not\(:disabled\)\s*\{[^}]*background:\s*var\(--comment-action-hover\);[^}]*color:\s*var\(--ink\);/);
  assert.match(MEDIA_CSS, /\.shorts-comment-actions \.shorts-comment-like:focus-visible,\s*\.shorts-comment-actions \.shorts-comment-reply:focus-visible,\s*\.shorts-comment-actions \.shorts-comment-report:focus-visible,\s*\.shorts-comment-actions \.shorts-comment-delete:focus-visible\s*\{[^}]*outline:\s*2px solid var\(--comment-primary\);/);
  assert.match(MEDIA_CSS, /\.shorts-comment-actions \.shorts-comment-like\[aria-pressed="true"\],[\s\S]*?background:\s*var\(--comment-primary-tonal\);[^}]*color:\s*var\(--comment-primary-tonal-text\);[^}]*font-weight:\s*700;/);
  assert.match(MEDIA_CSS, /\n\.shorts-comment-actions \.shorts-comment-delete\s*\{[^}]*color:\s*var\(--danger\);[^}]*background:\s*transparent;/);
  assert.match(MEDIA_CSS, /\.shorts-comment-actions \.shorts-comment-delete:hover:not\(:disabled\),\s*\.shorts-comment-actions \.shorts-comment-delete:focus-visible\s*\{[^}]*background:\s*var\(--comment-danger-container\);[^}]*color:\s*var\(--comment-danger-text\);/);

  // Pill composer with circular send button and circular 44px close button.
  const form = rule(MEDIA_CSS, '.shorts-comment-form');
  assert.match(form, /grid-template-columns:\s*minmax\(0,\s*1fr\) auto;/);
  assert.match(form, /border:\s*1px solid var\(--comment-bubble-border\);/);
  assert.match(form, /border-radius:\s*25px;/);
  assert.match(form, /background:\s*var\(--comment-bubble-bg\);/);
  const input = rule(MEDIA_CSS, '.shorts-comment-input');
  assert.match(input, /min-block-size:\s*44px;/);
  assert.match(input, /border:\s*0;/);
  assert.match(input, /background:\s*transparent;/);
  const send = rule(MEDIA_CSS, '.shorts-comment-send');
  assert.match(send, /inline-size:\s*44px;/);
  assert.match(send, /block-size:\s*44px;/);
  assert.match(send, /border-radius:\s*50%;/);
  const close = rule(MEDIA_CSS, '.shorts-comments-drawer .shorts-comments-close');
  assert.match(close, /inline-size:\s*44px;/);
  assert.match(close, /block-size:\s*44px;/);
  assert.match(close, /min-inline-size:\s*44px;/);
  assert.match(close, /min-block-size:\s*44px;/);
  assert.match(close, /border-radius:\s*999px;/);

  // States and coarse-pointer hit targets.
  assert.match(MEDIA_CSS, /\.shorts-comments-drawer \.status-message\[data-tone="error"\]\s*\{[^}]*background:\s*var\(--comment-danger-container\);[^}]*color:\s*var\(--comment-danger-text\);/);
  assert.match(MEDIA_CSS, /\.shorts-comments-drawer \.shorts-comments-feedback\[hidden\]\s*\{\s*display:\s*none;\s*\}/);
  const coarse = MEDIA_CSS.match(/@media \(pointer: coarse\) \{([\s\S]*?)\n\}\n\n@media \(width < 48rem\)/)?.[1] ?? '';
  assert.match(coarse, /\.shorts-comment-actions \.shorts-comment-like,\s*\.shorts-comment-actions \.shorts-comment-reply,\s*\.shorts-comment-actions \.shorts-comment-report,\s*\.shorts-comment-actions \.shorts-comment-delete\s*\{[^}]*min-block-size:\s*44px;[^}]*min-inline-size:\s*44px;/);
  assert.match(coarse, /\.shorts-comment-reply-cancel\s*\{[^}]*min-block-size:\s*44px;/);

  // Mobile sheet keeps comment sheets tall enough while empty/error sheets stay compact.
  assert.match(MEDIA_CSS, /\.shorts-comments-drawer \.shorts-comments-feedback\s*\{[^}]*margin-block-start:\s*auto;/);
  assert.match(MEDIA_CSS, /\.shorts-comment-form\s*\{[^}]*margin-block-start:\s*auto;/);
  assert.match(MEDIA_CSS, /\.shorts-comments-drawer\[data-state="loading"\],\s*\.shorts-comments-drawer\[data-state="ready"\]\s*\{\s*block-size:\s*min\(62dvh,\s*34rem\);\s*min-block-size:\s*min\(44dvh,\s*21rem\);\s*\}/);
  assert.match(MEDIA_CSS, /\.shorts-comments-list\s*\{[^}]*overflow-x:\s*hidden;[^}]*overflow-y:\s*auto;/);
});

test('Shorts follow, caption toggle and toolbar controls expose 44px hit targets', () => {
  const rule = (css, selector) => css.match(new RegExp(selector.replace(/[.*+?^${}()|[\]\\]/g, '\\$&') + '\\s*\\{([^}]*)\\}'))?.[1] ?? '';
  const follow = rule(SHORTS_CSS, '.shorts-author-row .shorts-follow-btn');
  assert.match(follow, /min-width:\s*44px;/);
  assert.match(follow, /min-height:\s*44px;/);
  assert.match(follow, /min-block-size:\s*44px;/);
  assert.match(follow, /display:\s*inline-flex;/);
  assert.match(follow, /border-radius:\s*999px;/);

  const toggle = rule(SHORTS_CSS, '#shorts-caption-toggle');
  assert.match(toggle, /display:\s*inline-flex;/);
  assert.match(toggle, /min-inline-size:\s*44px;/);
  assert.match(toggle, /min-block-size:\s*44px;/);
  const collapsed = rule(SHORTS_CSS, '#shorts-caption-toggle[aria-expanded="false"]');
  assert.match(collapsed, /position:\s*absolute;/);
  assert.match(collapsed, /inset-inline-end:\s*0;/);
  assert.match(collapsed, /inset-block-end:\s*0;/);
  assert.match(collapsed, /block-size:\s*auto;/);
  assert.match(collapsed, /padding-block:\s*max\(0px,\s*calc\(44px - 1lh - 2px\)\) 2px;/);

  const stepAndClose = rule(SHORTS_CSS, '.shorts-actions .shorts-step,\n.shorts-toolbar .shorts-step,\n.shorts-toolbar .shorts-close-btn');
  assert.match(stepAndClose, /inline-size:\s*44px;/);
  assert.match(stepAndClose, /min-block-size:\s*44px;/);
  const authorButton = rule(SHORTS_CSS, '.shorts-author-row .shorts-author-button');
  assert.match(authorButton, /min-height:\s*44px;/);

  // Compact controls keep their visual size while pseudo-elements widen the effective hit box to 44px.
  assert.match(SHORTS_CSS, /\.shorts-feed-tabs \.shorts-feed-tab\s*\{[^}]*position:\s*relative;[^}]*min-height:\s*32px;/);
  assert.match(rule(SHORTS_CSS, '.shorts-feed-tabs .shorts-feed-tab::after'), /inset-block:\s*-6px;[^}]*inset-inline:\s*-2px;/);
  assert.match(SHORTS_CSS, /\.shorts-dialog\[data-comments-open="true"\] \.shorts-actions \.shorts-rail-btn\s*\{\s*position:\s*relative;\s*\}/);
  assert.match(rule(SHORTS_CSS, '.shorts-dialog[data-comments-open="true"] .shorts-actions .shorts-rail-btn::after'), /inset:\s*-4px;/);
  // Opening comments keeps the previous/next rail in its original nav column
  // and 44px size instead of turning it into a 38px row inside the panel.
  const openNav = rule(SHORTS_CSS, '.shorts-dialog[data-comments-open="true"] .shorts-navigation');
  assert.match(openNav, /position:\s*absolute;/);
  assert.match(openNav, /inset-block-start:\s*50%;/);
  assert.match(openNav, /inset-inline-end:\s*calc\(100% \+ 12px\);/);
  assert.match(openNav, /transform:\s*translateY\(-50%\);/);
  assert.match(openNav, /flex-direction:\s*column;/);
  const openNavStep = rule(SHORTS_CSS, '.shorts-dialog[data-comments-open="true"] .shorts-navigation .shorts-step');
  assert.match(openNavStep, /inline-size:\s*44px;/);
  assert.match(openNavStep, /min-block-size:\s*44px;/);
  assert.match(SHORTS_CSS, /@media \(max-height: 440px\) \{[\s\S]*?\.shorts-actions \.button,\s*\.shorts-toolbar \.button \{ min-height: 44px;/);
  assert.match(SHORTS_CSS, /\.shorts-toolbar \.shorts-step,\s*\.shorts-toolbar \.shorts-close-btn \{ inline-size: 44px; min-block-size: 44px; padding: 0; \}/);

  // W2 navigation rail placement stays untouched.
  assert.match(SHORTS_CSS, /grid-template-areas:\s*"toolbar toolbar toolbar"\s*"stage nav side";/);
  assert.match(SHORTS_CSS, /\.shorts-actions \.shorts-navigation\s*\{[^}]*grid-area:\s*nav;/);
});

test('Shorts drawer markup exposes feedback wrapper, reply bar, icon send button and circular close', () => {
  const drawer = INDEX_HTML.match(/<div class="shorts-comments-drawer"[\s\S]*?<\/form>\s*<\/div>/)?.[0] ?? '';
  assert.ok(drawer, 'drawer markup present');
  assert.match(drawer, /id="shorts-comments-feedback" hidden/);
  assert.match(drawer, /<button class="shorts-comments-close" id="shorts-comments-close" type="button" aria-label="Đóng bình luận">×<\/button>/);
  assert.match(drawer, /<button class="shorts-comments-retry" id="shorts-comments-retry" type="button" hidden>Thử lại<\/button>/);
  assert.match(drawer, /<button class="shorts-comments-more" id="shorts-comments-more" type="button" hidden>Tải thêm<\/button>/);
  assert.match(drawer, /<div class="shorts-comment-reply-bar" id="shorts-comment-reply-bar" hidden>/);
  assert.match(drawer, /<span class="shorts-comment-reply-label" id="shorts-comment-reply-label"><\/span>/);
  assert.match(drawer, /<button class="shorts-comment-reply-cancel" id="shorts-comment-reply-cancel" type="button">Hủy<\/button>/);
  assert.match(drawer, /<input class="shorts-comment-input" id="shorts-comment-input" type="text" maxlength="500"/);
  assert.doesNotMatch(drawer, /class="text-input shorts-comment-input"/);
  assert.match(drawer, /<button class="shorts-comment-send" id="shorts-comment-send" type="submit" aria-label="Gửi">/);
  assert.match(drawer, /class="shorts-comment-send-icon"/);
  assert.match(drawer, /<span class="sr-only shorts-comment-send-label" id="shorts-comment-send-label">Gửi<\/span>/);
  // The drawer must keep static i18n placeholders and not embed inline styles/handlers.
  assert.doesNotMatch(drawer, /\sstyle=|\son[a-z]+=/i);
});

test('drawer renders bubble rows with inline author, body, timestamp, like/reply and own-comment delete', async () => {
  const profileCalls = [];
  const h = harness({
    page: { items: commentFixtures(), nextCursor: null },
    openAuthorProfile: (id, name, trigger) => profileCalls.push({ id, name, trigger }),
  });
  await h.open();
  const list = h.byId('shorts-comments-list');
  assert.equal(list.children.length, 4);
  assert.equal(h.requests.filter((r) => r.path === `/posts/${CLIP_ID}/comments?limit=20`).length, 1, 'drawer loads lazily on open');

  const [first, second, third] = list.children;
  assert.equal(first.className, 'shorts-comment-item');
  const firstBubble = first.children[0];
  const firstFooter = first.children[1];
  assert.equal(firstBubble.className, 'shorts-comment-bubble');
  assert.equal(firstFooter.className, 'shorts-comment-footer');
  const authorBtn = firstBubble.children[0];
  assert.equal(authorBtn.className, 'shorts-comment-author-btn');
  assert.equal(authorBtn.getAttribute('aria-label'), 'Xem trang cá nhân của Nguyễn An');
  assert.equal(authorBtn.children[0].className, 'shorts-comment-avatar');
  assert.equal(authorBtn.children[1].textContent, 'Nguyễn An');
  const body = firstBubble.children[1];
  assert.equal(body.className, 'shorts-comment-text');
  assert.equal(body.textContent, 'Tuyệt vời!');
  authorBtn.dispatchEvent(new Event('click'));
  assert.deepEqual(profileCalls.map((c) => `${c.id}:${c.name}`), ['u-1:Nguyễn An']);

  assert.equal(firstFooter.children[0].tagName, 'TIME');
  assert.equal(firstFooter.children[0].className, 'shorts-comment-time');
  assert.ok(firstFooter.children[0].textContent.length > 0);
  const firstActions = firstFooter.children[1];
  assert.equal(firstActions.className, 'shorts-comment-actions');
  assert.deepEqual(firstActions.children.map((b) => b.className), ['shorts-comment-like', 'shorts-comment-reply', 'shorts-comment-report']);
  const firstLike = firstActions.children[0];
  assert.equal(firstLike.textContent, '👍 Thích · 2');
  assert.equal(firstLike.getAttribute('aria-pressed'), 'true');
  assert.equal(firstActions.children[1].textContent, 'Trả lời');
  assert.equal(firstActions.children[1].getAttribute('aria-pressed'), 'false');
  const firstReport = firstActions.children[2];
  assert.equal(firstReport.type, 'button');
  assert.equal(firstReport.textContent, 'Báo cáo');
  assert.equal(firstReport.getAttribute('aria-label'), 'Báo cáo bình luận của Nguyễn An');

  // Own comment exposes delete; delete button keeps its dedicated class for styling.
  const secondActions = second.children[1].children[1];
  assert.deepEqual(secondActions.children.map((b) => b.className), ['shorts-comment-like', 'shorts-comment-reply', 'shorts-comment-delete']);
  assert.equal(secondActions.children[0].textContent, 'Thích');
  assert.equal(secondActions.children[0].getAttribute('aria-pressed'), 'false');
  assert.equal(secondActions.children[2].textContent, 'Xóa');

  // Reply prefixed row is indented and labels the parent author inside the bubble.
  assert.equal(third.className, 'shorts-comment-item is-reply');
  assert.equal(third.children[0].children[0].className, 'shorts-comment-parent');
  assert.equal(third.children[0].children[0].textContent, '↳ Trả lời Nguyễn An');
  assert.equal(third.children[0].children[1].className, 'shorts-comment-author-btn');

  // Loaded list hides the status/empty placeholder and retry.
  assert.equal(h.byId('shorts-comments-status').hidden, true);
  assert.equal(h.byId('shorts-comments-feedback').hidden, true);
  assert.equal(h.byId('shorts-comments-retry').hidden, true);
  assert.equal(h.byId('shorts-comments-more').hidden, true);
  assert.equal(h.byId('shorts-comments-drawer').getAttribute('data-state'), 'ready');
});

test('like toggles through comment reactions, preserves focus and surfaces failures', async () => {
  let serverReactions = [{ emoji: '👍', count: 2, mine: true }];
  let failNext = false;
  const h = harness({
    page: { items: [commentFixtures()[0]], nextCursor: null },
    onRequest: async (path, options) => {
      if (path.startsWith(`/comments/c-1/reactions/`)) {
        if (failNext) throw new Error('reaction failed');
        if (options.method === 'DELETE') serverReactions = [];
        else serverReactions = [{ emoji: '👍', count: 1, mine: true }];
        return { reactions: serverReactions };
      }
      return undefined;
    },
  });
  await h.open();
  const item = () => h.byId('shorts-comments-list').children[0];
  const like = () => findByClass(item(), 'shorts-comment-like')[0];

  const originalItem = item();
  const originalLike = like();
  originalLike.focus();
  assert.equal(h.doc.activeElement, originalLike);
  originalLike.dispatchEvent(new Event('click'));
  await flush();
  await flush();
  const unlike = h.requests.at(-1);
  assert.equal(unlike.path, `/comments/c-1/reactions/${encodeURIComponent('👍')}`);
  assert.equal(unlike.method, 'DELETE');
  const afterUnlike = like();
  assert.equal(item(), originalItem, 'like updates in place without rebuilding the row');
  assert.equal(afterUnlike, originalLike, 'the like button itself is updated in place');
  assert.equal(afterUnlike.getAttribute('aria-pressed'), 'false');
  assert.equal(afterUnlike.textContent, 'Thích');
  assert.equal(h.doc.activeElement, afterUnlike, 'focus stays on the same like button');

  afterUnlike.dispatchEvent(new Event('click'));
  await flush();
  await flush();
  assert.equal(h.requests.at(-1).method, 'PUT');
  assert.equal(like().getAttribute('aria-pressed'), 'true');
  assert.equal(like().textContent, '👍 Thích · 1');

  failNext = true;
  findByClass(item(), 'shorts-comment-like')[0].dispatchEvent(new Event('click'));
  await flush();
  await flush();
  assert.equal(h.errors.length, 1);
  assert.equal(like().getAttribute('aria-pressed'), 'true', 'failed like keeps previous state');
  assert.equal(h.byId('shorts-comments-status').textContent, 'Không cập nhật được cảm xúc.');
  assert.equal(h.byId('shorts-comments-status').getAttribute('data-tone'), 'error');
  assert.equal(h.byId('shorts-comments-status').hidden, false);
  assert.equal(h.byId('shorts-comments-feedback').hidden, false);
});

test('comment like, reply-select, cancel and delete patch only the affected nodes in place', async () => {
  const other = {
    id: 'o-1', author: { id: 'u-1', displayName: 'Nguyễn An' }, body: 'Other comment', mine: false,
    createdAt: '2026-12-18T10:00:00Z', reactions: [{ emoji: '👍', count: 2, mine: true }],
  };
  const parent = {
    id: 'p-1', author: { id: 'me', displayName: 'Minh An' }, body: 'Parent comment', mine: true,
    createdAt: '2026-12-18T11:00:00Z', reactions: [],
  };
  const reply = {
    id: 'r-1', author: { id: 'u-2', displayName: 'Khánh Quốc' }, body: 'Reply comment',
    createdAt: '2026-12-18T12:00:00Z', parentCommentId: 'p-1', parentAuthorName: 'Minh An', reactions: [],
  };
  let deletes = 0;
  let reactionCalls = 0;
  const h = harness({
    page: { items: [other, parent, reply], nextCursor: null },
    onRequest: (path, options) => {
      if (path.startsWith('/comments/o-1/reactions/') && (options.method === 'PUT' || options.method === 'DELETE')) {
        reactionCalls += 1;
        return { reactions: [{ emoji: '👍', count: options.method === 'PUT' ? 3 : 2, mine: options.method === 'PUT' }] };
      }
      if (path === '/comments/p-1' && options.method === 'DELETE') { deletes += 1; return {}; }
      return undefined;
    },
  });
  await h.open();
  const list = h.byId('shorts-comments-list');
  const [otherRow, parentRow, replyRow] = list.children;
  assert.equal(replyRow.className, 'shorts-comment-item is-reply');
  assert.ok(replyRow.querySelector('.shorts-comment-parent'));
  const likeButtons = () => findByClass(list, 'shorts-comment-like');
  const replyButtons = () => findByClass(list, 'shorts-comment-reply');
  const originalLike = likeButtons()[0];
  const originalReply = replyButtons()[0];

  // Like: only the button's state changes, every row node survives.
  originalLike.dispatchEvent(new Event('click'));
  await flush();
  await flush();
  assert.equal(reactionCalls, 1);
  assert.deepEqual(list.children, [otherRow, parentRow, replyRow], 'like keeps every row node');
  assert.equal(likeButtons()[0], originalLike, 'like button is updated in place');
  assert.equal(originalLike.getAttribute('aria-pressed'), 'false');
  assert.match(originalLike.textContent, /· 2/);

  // Reply select / switch / cancel: aria-pressed moves between buttons and the reply bar follows.
  const replyBar = h.byId('shorts-comment-reply-bar');
  replyButtons()[0].dispatchEvent(new Event('click'));
  assert.equal(replyBar.hidden, false);
  assert.equal(replyButtons()[0].getAttribute('aria-pressed'), 'true');
  assert.equal(replyButtons()[0], originalReply, 'reply button is updated in place');
  assert.deepEqual(list.children, [otherRow, parentRow, replyRow], 'reply select keeps every row node');
  replyButtons()[1].dispatchEvent(new Event('click'));
  assert.equal(replyButtons()[0].getAttribute('aria-pressed'), 'false', 'previous reply button clears aria-pressed');
  assert.equal(replyButtons()[1].getAttribute('aria-pressed'), 'true');
  assert.deepEqual(list.children, [otherRow, parentRow, replyRow]);
  h.byId('shorts-comment-reply-cancel').dispatchEvent(new Event('click'));
  assert.equal(replyButtons()[1].getAttribute('aria-pressed'), 'false');
  assert.equal(replyBar.hidden, true);
  assert.deepEqual(list.children, [otherRow, parentRow, replyRow], 'cancel keeps every row node');

  // Delete the parent: only its article is removed; its reply is promoted in place
  // and the unrelated row keeps its element.
  const delBtn = findByClass(parentRow, 'shorts-comment-delete')[0];
  delBtn.dispatchEvent(new Event('click'));
  await flush();
  await flush();
  assert.equal(deletes, 1);
  assert.equal(list.children.length, 2);
  assert.equal(list.children[0], otherRow, 'unrelated row keeps its node');
  assert.equal(list.children[1], replyRow, 'the reply row keeps its node');
  assert.equal(replyRow.className, 'shorts-comment-item', 'reply becomes a top-level row in place');
  assert.equal(replyRow.querySelector('.shorts-comment-parent'), null, 'reply parent label is removed in place');
});

test('reply selects a target, sends parentCommentId, groups the reply and can be cancelled', async () => {
  const created = {
    id: 'c-new', author: { id: 'me', displayName: 'Minh An' }, body: 'Trả lời đây', mine: true,
    createdAt: '2026-12-18T14:00:00Z', parentCommentId: 'c-1', reactions: [],
  };
  let failPost = false;
  const h = harness({
    page: { items: commentFixtures().slice(0, 2), nextCursor: null },
    onRequest: async (path, options) => {
      if (path === `/posts/${CLIP_ID}/comments` && options.method === 'POST') {
        if (failPost) throw new Error('send failed');
        return created;
      }
      return undefined;
    },
  });
  await h.open();
  const replyButtons = () => findByClass(h.byId('shorts-comments-list'), 'shorts-comment-reply');
  const replyBar = h.byId('shorts-comment-reply-bar');
  const input = h.byId('shorts-comment-input');
  assert.equal(replyBar.hidden, true);

  replyButtons()[0].dispatchEvent(new Event('click'));
  await flush();
  assert.equal(replyBar.hidden, false);
  assert.equal(h.byId('shorts-comment-reply-label').textContent, 'Đang trả lời Nguyễn An');
  assert.equal(replyButtons()[0].getAttribute('aria-pressed'), 'true');
  assert.equal(replyButtons()[1].getAttribute('aria-pressed'), 'false');
  assert.equal(h.doc.activeElement, input, 'selecting reply focuses the composer');

  input.value = 'Trả lời đây';
  h.byId('shorts-comment-form').dispatchEvent(new Event('submit', { cancelable: true }));
  await flush();
  await flush();
  const post = h.requests.find((r) => r.method === 'POST');
  assert.ok(post, 'reply posts a comment');
  assert.deepEqual(post.body, { body: 'Trả lời đây', clientCommentId: 'client-uuid-1', parentCommentId: 'c-1' });
  const list = h.byId('shorts-comments-list');
  assert.equal(list.children.length, 3);
  const replyItem = list.children[2];
  assert.equal(replyItem.className, 'shorts-comment-item is-reply');
  assert.equal(replyItem.children[0].children[0].className, 'shorts-comment-parent');
  assert.equal(replyItem.children[0].children[0].textContent, '↳ Trả lời Nguyễn An');
  assert.equal(input.value, '');
  assert.equal(replyBar.hidden, true);
  assert.deepEqual(h.changes, [{ clipId: CLIP_ID, count: 3 }]);
  assert.equal(findByClass(replyItem, 'shorts-comment-delete').length, 1, 'reply created by viewer exposes delete');

  // Selecting another target then cancelling clears the reply bar and keeps focus in the composer.
  replyButtons()[1].dispatchEvent(new Event('click'));
  await flush();
  assert.equal(replyBar.hidden, false);
  assert.equal(h.byId('shorts-comment-reply-label').textContent, 'Đang trả lời Minh An');
  h.byId('shorts-comment-reply-cancel').dispatchEvent(new Event('click'));
  await flush();
  assert.equal(replyBar.hidden, true);
  assert.equal(replyButtons().some((b) => b.getAttribute('aria-pressed') === 'true'), false);
  assert.equal(h.doc.activeElement, input);

  // A failed reply keeps the draft and reply target so it can be retried.
  failPost = true;
  replyButtons()[0].dispatchEvent(new Event('click'));
  await flush();
  input.value = '  vẫn giữ  ';
  h.byId('shorts-comment-form').dispatchEvent(new Event('submit', { cancelable: true }));
  await flush();
  await flush();
  assert.equal(input.value, '  vẫn giữ  ');
  assert.equal(replyBar.hidden, false);
  assert.equal(h.byId('shorts-comments-status').textContent, 'Không gửi được bình luận.');
  assert.equal(h.byId('shorts-comments-status').getAttribute('data-tone'), 'error');
});

test('ambiguous comment failure retries with the same clientCommentId and posts once', async () => {
  let idSeq = 0;
  const posts = [];
  const stored = new Map();
  const h = harness({
    page: { items: [], nextCursor: null },
    nextClientId: () => `client-${++idSeq}`,
    onRequest: async (path, options) => {
      if (path === `/posts/${CLIP_ID}/comments` && options.method === 'POST') {
        posts.push(options.body);
        if (!stored.has(options.body.clientCommentId)) {
          stored.set(options.body.clientCommentId, {
            id: `c-created-${stored.size + 1}`, author: { id: 'me', displayName: 'Minh An' },
            body: options.body.body, mine: true, createdAt: '2026-12-18T15:00:00Z', reactions: [],
          });
        }
        if (posts.length === 1) throw new Error('Failed to fetch');
        return stored.get(options.body.clientCommentId);
      }
      return undefined;
    },
  });
  await h.open();
  const input = h.byId('shorts-comment-input');
  const form = h.byId('shorts-comment-form');
  input.value = 'Retry comment';
  form.dispatchEvent(new Event('submit', { cancelable: true }));
  await flush();
  await flush();
  assert.equal(posts.length, 1);
  assert.equal(input.value, 'Retry comment', 'failed send keeps the draft for retry');
  assert.equal(h.byId('shorts-comments-status').textContent, 'Không gửi được bình luận.');
  assert.equal(h.byId('shorts-comments-list').children.length, 0);

  form.dispatchEvent(new Event('submit', { cancelable: true }));
  await flush();
  await flush();
  assert.equal(posts.length, 2);
  assert.equal(posts[0].clientCommentId, posts[1].clientCommentId);
  assert.equal(stored.size, 1, 'retry deduplicates to one stored comment');
  assert.equal(input.value, '');
  assert.equal(h.byId('shorts-comments-list').children.length, 1);
  assert.deepEqual(h.changes, [{ clipId: CLIP_ID, count: 1 }]);
});

test('confirmed comment resets clientCommentId and changed text after failure gets a fresh id', async () => {
  let idSeq = 0;
  const posts = [];
  let failNext = false;
  const h = harness({
    page: { items: [], nextCursor: null },
    nextClientId: () => `client-${++idSeq}`,
    onRequest: async (path, options) => {
      if (path === `/posts/${CLIP_ID}/comments` && options.method === 'POST') {
        posts.push({ ...options.body });
        if (failNext) {
          failNext = false;
          throw new Error('offline');
        }
        return {
          id: `c-${posts.length}`, author: { id: 'me', displayName: 'Minh An' },
          body: options.body.body, mine: true, createdAt: '2026-12-18T15:00:00Z', reactions: [],
        };
      }
      return undefined;
    },
  });
  await h.open();
  const input = h.byId('shorts-comment-input');
  const form = h.byId('shorts-comment-form');
  const submit = async (text) => {
    input.value = text;
    form.dispatchEvent(new Event('submit', { cancelable: true }));
    await flush();
    await flush();
  };

  await submit('Repeat');
  await submit('Repeat');
  assert.equal(posts[0].clientCommentId, 'client-1');
  assert.equal(posts[1].clientCommentId, 'client-2', 'new comment after success does not reuse the id');

  failNext = true;
  await submit('Unsent draft');
  assert.equal(posts[2].clientCommentId, 'client-3');
  assert.equal(input.value, 'Unsent draft');
  await submit('Edited draft');
  assert.equal(posts[3].clientCommentId, 'client-4', 'changed text after failure starts a fresh id');
  assert.equal(input.value, '');
  assert.equal(h.byId('shorts-comments-list').children.length, 3,
    'two confirmed comments plus the edited draft; the failed comment was not stored');
});

test('stale reset load keeps a comment submitted while the GET was in flight', async () => {
  const seed = commentFixtures()[0];
  const created = {
    id: 'c-during-load', author: { id: 'me', displayName: 'Minh An' },
    body: 'Sent during load', mine: true, createdAt: '2026-12-18T15:00:00Z', reactions: [],
  };
  let releasePage;
  const h = harness({
    nextClientId: () => 'client-race-1',
    onRequest: async (path, options) => {
      if (path === `/posts/${CLIP_ID}/comments?limit=20`) {
        return new Promise((resolve) => {
          releasePage = () => resolve({ items: [seed], nextCursor: null });
        });
      }
      if (path === `/posts/${CLIP_ID}/comments` && options.method === 'POST') return created;
      return undefined;
    },
  });
  h.comments.setClip(1);
  h.click('shorts-comments');
  await flush();
  assert.equal(h.byId('shorts-comments-drawer').getAttribute('data-state'), 'loading');
  assert.equal(typeof releasePage, 'function');
  const input = h.byId('shorts-comment-input');
  input.value = 'Sent during load';
  h.byId('shorts-comment-form').dispatchEvent(new Event('submit', { cancelable: true }));
  await flush();
  await flush();
  assert.equal(h.byId('shorts-comments-list').children.length, 1);
  assert.deepEqual(h.changes, [{ clipId: CLIP_ID, count: 2 }]);

  releasePage();
  await flush();
  await flush();
  const list = h.byId('shorts-comments-list');
  assert.equal(h.byId('shorts-comments-drawer').getAttribute('data-state'), 'ready');
  assert.deepEqual(list.children.map((item) => item.dataset.commentId), [seed.id, created.id],
    'stale reset keeps the locally confirmed comment after the server page');
  assert.equal(h.byId('shorts-comments-heading').textContent, 'Bình luận (2)');
  assert.deepEqual(h.changes, [{ clipId: CLIP_ID, count: 2 }], 'count is not incremented twice');
});

test('a stale page response does not resurrect a comment deleted while pagination was in flight', async () => {
  const [fixtureSeed, nextItem] = commentFixtures();
  const seed = { ...fixtureSeed, mine: true };
  let releasePage;
  const h = harness({
    page: { items: [seed], nextCursor: 'cursor-2' },
    onRequest: async (path, options) => {
      if (path.startsWith(`/posts/${CLIP_ID}/comments?limit=20&cursor=cursor-2`)) {
        return new Promise((resolve) => {
          releasePage = () => resolve({ items: [seed, nextItem], nextCursor: null });
        });
      }
      if (path === '/comments/c-1' && options.method === 'DELETE') return {};
      return undefined;
    },
  });
  h.comments.setClip(1);
  await h.open();
  assert.equal(h.byId('shorts-comments-more').hidden, false);
  h.click('shorts-comments-more');
  await flush();
  assert.equal(typeof releasePage, 'function');
  const del = findByClass(h.byId('shorts-comments-list'), 'shorts-comment-delete')[0];
  del.dispatchEvent(new Event('click'));
  await flush();
  await flush();
  assert.equal(h.byId('shorts-comments-list').children.length, 0);
  releasePage();
  await flush();
  await flush();
  const list = h.byId('shorts-comments-list');
  assert.deepEqual(list.children.map((item) => item.dataset.commentId), [nextItem.id],
    'deleted comment stays gone after the stale page arrives');
  assert.equal(h.byId('shorts-comments-heading').textContent, 'Bình luận (1)');
});

test('own-comment delete asks the styled confirm first and only deletes when accepted', async () => {
  const seed = { ...commentFixtures()[1] };
  const asks = [];
  let answer = false;
  const h = harness({
    page: { items: [seed], nextCursor: null },
    onRequest: (path, options) => (path === '/comments/c-2' && options.method === 'DELETE' ? {} : undefined),
    confirmAction: (message, trigger, options) => {
      asks.push({ message, trigger, options });
      return Promise.resolve(answer);
    },
  });
  h.comments.setClip(0);
  await h.open();
  const list = h.byId('shorts-comments-list');
  let del = findByClass(list, 'shorts-comment-delete')[0];
  assert.ok(del, 'own comment exposes delete');
  del.dispatchEvent(new Event('click'));
  await flush();
  await flush();
  assert.equal(asks.length, 1, 'confirmation is requested before deleting');
  assert.equal(asks[0].message, 'Xóa bình luận này?');
  assert.equal(asks[0].trigger, del, 'the delete button is the focus-restore target');
  assert.deepEqual(asks[0].options, { confirmLabel: 'Xóa', tone: 'danger' });
  assert.equal(h.requests.filter((r) => r.method === 'DELETE').length, 0, 'cancelling sends no DELETE');
  assert.equal(list.children.length, 1, 'comment stays rendered after cancel');
  assert.equal(findByClass(list, 'shorts-comment-delete')[0].disabled, false, 'delete is usable again after cancel');

  // Accepting the dialog re-reads the current row and performs the same deletion.
  answer = true;
  del = findByClass(list, 'shorts-comment-delete')[0];
  del.dispatchEvent(new Event('click'));
  await flush();
  await flush();
  await flush();
  assert.equal(asks.length, 2);
  assert.deepEqual(h.requests.filter((r) => r.method === 'DELETE').map((r) => r.path), ['/comments/c-2']);
  assert.equal(list.children.length, 0, 'comment disappears after confirmed delete');
  assert.equal(h.doc.activeElement, h.byId('shorts-comment-input'), 'focus returns to the composer');
});

test('own-comment delete skips the confirm when no confirmAction is injected (reduced harness)', async () => {
  const seed = { ...commentFixtures()[1] };
  const h = harness({
    page: { items: [seed], nextCursor: null },
    onRequest: (path, options) => (path === '/comments/c-2' && options.method === 'DELETE' ? {} : undefined),
  });
  h.comments.setClip(0);
  await h.open();
  const del = findByClass(h.byId('shorts-comments-list'), 'shorts-comment-delete')[0];
  del.dispatchEvent(new Event('click'));
  await flush();
  await flush();
  assert.deepEqual(h.requests.filter((r) => r.method === 'DELETE').map((r) => r.path), ['/comments/c-2']);
  assert.equal(h.byId('shorts-comments-list').children.length, 0);
});

test('drawer empty, loading and error states are announced and retryable', async () => {
  let resolvePage;
  let pageCalls = 0;
  let rejectFirst = true;
  const loading = harness({
    onRequest: (path) => {
      if (path.startsWith(`/posts/${CLIP_ID}/comments?limit=20`)) {
        return new Promise((resolve) => { resolvePage = resolve; });
      }
      return undefined;
    },
  });
  loading.click('shorts-comments');
  const status = loading.byId('shorts-comments-status');
  assert.equal(status.textContent, 'Đang tải bình luận…');
  assert.equal(loading.byId('shorts-comments-drawer').getAttribute('data-state'), 'loading');
  assert.equal(status.getAttribute('data-tone'), 'info');
  assert.equal(status.hidden, false);
  assert.equal(loading.byId('shorts-comments-feedback').hidden, false);
  resolvePage({ items: [], nextCursor: null });
  await flush();
  await flush();
  assert.equal(status.textContent, 'Chưa có bình luận nào. Hãy bình luận đầu tiên!');
  assert.equal(loading.byId('shorts-comments-drawer').getAttribute('data-state'), 'empty');
  assert.equal(status.getAttribute('data-tone'), 'info');
  assert.equal(status.hidden, false);
  assert.equal(loading.byId('shorts-comments-list').children.length, 0);
  assert.equal(loading.byId('shorts-comments-retry').hidden, true);
  assert.equal(loading.byId('shorts-comments-more').hidden, true);
  assert.equal(loading.changes.length, 0);

  const failing = harness({
    onRequest: (path) => {
      if (path.startsWith(`/posts/${CLIP_ID}/comments?limit=20`)) {
        pageCalls += 1;
        if (rejectFirst) { rejectFirst = false; throw new Error('offline'); }
        return { items: [commentFixtures()[0]], nextCursor: 'cursor-2' };
      }
      return undefined;
    },
  });
  await failing.open();
  const failStatus = failing.byId('shorts-comments-status');
  assert.equal(failing.byId('shorts-comments-drawer').getAttribute('data-state'), 'error');
  assert.equal(failStatus.textContent, 'Chưa tải được bình luận.');
  assert.equal(failStatus.getAttribute('data-tone'), 'error');
  assert.equal(failStatus.hidden, false);
  assert.equal(failing.byId('shorts-comments-retry').hidden, false);
  assert.equal(failing.byId('shorts-comments-retry').textContent, 'Thử lại');
  assert.equal(failing.byId('shorts-comments-feedback').hidden, false);
  assert.equal(failing.byId('shorts-comments-more').hidden, true);
  assert.equal(failing.errors.length, 1);
  failing.click('shorts-comments-retry');
  await flush();
  await flush();
  assert.equal(pageCalls, 2);
  assert.equal(failing.byId('shorts-comments-list').children.length, 1);
  assert.equal(failing.byId('shorts-comments-drawer').getAttribute('data-state'), 'ready');
  assert.equal(failStatus.hidden, true);
  assert.equal(failing.byId('shorts-comments-retry').hidden, true);
  assert.equal(failing.byId('shorts-comments-feedback').hidden, true);
  assert.equal(failing.byId('shorts-comments-more').hidden, false);
  assert.equal(failing.byId('shorts-comments-more').textContent, 'Tải thêm');
});

test('closing the drawer resets reply mode and returns focus to the comments control', async () => {
  const h = harness({ page: { items: commentFixtures().slice(0, 2), nextCursor: null } });
  await h.open();
  findByClass(h.byId('shorts-comments-list'), 'shorts-comment-reply')[0].dispatchEvent(new Event('click'));
  await flush();
  assert.equal(h.byId('shorts-comment-reply-bar').hidden, false);
  h.click('shorts-comments-close');
  await flush();
  assert.equal(h.byId('shorts-comments-drawer').hidden, true);
  assert.equal(h.byId('shorts-comments-drawer').getAttribute('data-state'), 'closed');
  assert.equal(h.byId('shorts-comment-reply-bar').hidden, true);
  assert.equal(h.doc.activeElement, h.byId('shorts-comments'));
  assert.equal(findByClass(h.byId('shorts-comments-list'), 'shorts-comment-reply').some((b) => b.getAttribute('aria-pressed') === 'true'), false);
});

test('English drawer copy localizes reply, like and send labels', async () => {
  const h = harness({ language: 'en', page: { items: [commentFixtures()[0], commentFixtures()[1]], nextCursor: null } });
  await h.open();
  const list = h.byId('shorts-comments-list');
  const like = findByClass(list, 'shorts-comment-like')[0];
  assert.equal(like.textContent, '👍 Like · 2');
  const reply = findByClass(list, 'shorts-comment-reply')[0];
  assert.equal(reply.textContent, 'Reply');
  assert.equal(reply.getAttribute('aria-label'), 'Reply to Nguyễn An');
  const report = findByClass(list, 'shorts-comment-report')[0];
  assert.equal(report.textContent, 'Report');
  assert.equal(report.getAttribute('aria-label'), 'Report comment by Nguyễn An');
  const del = findByClass(list, 'shorts-comment-delete')[0];
  assert.equal(del.textContent, 'Delete');
  reply.dispatchEvent(new Event('click'));
  await flush();
  assert.equal(h.byId('shorts-comment-reply-label').textContent, 'Replying to Nguyễn An');
  assert.equal(h.byId('shorts-comment-reply-cancel').textContent, 'Cancel');
  assert.equal(h.byId('shorts-comment-send').getAttribute('aria-label'), 'Send');
  assert.equal(h.byId('shorts-comment-send-label').textContent, 'Send');
  assert.equal(h.byId('shorts-comments-close').getAttribute('aria-label'), 'Close comments');
});

test('report action opens the existing report flow for live non-own comments and keeps drawer state', async () => {
  const reportCalls = [];
  const items = [
    commentFixtures()[0],
    commentFixtures()[1],
    {
      id: 'c-deleted', author: { id: 'u-9', displayName: 'Đã xóa' }, body: '', mine: false, deleted: true,
      createdAt: '2026-12-18T14:00:00Z', reactions: [],
    },
    {
      id: 'c-missing-id-removed', author: { id: 'u-9', displayName: 'Đã xóa' }, body: 'x', mine: true, deleted: true,
      createdAt: '2026-12-18T14:05:00Z', reactions: [],
    },
  ];
  items.push({ author: { id: 'u-8', displayName: 'Không mã' }, body: 'Thiếu mã', mine: false, createdAt: '2026-12-18T14:10:00Z', reactions: [] });
  const h = harness({
    page: { items, nextCursor: null },
    openReport: (commentId, trigger) => reportCalls.push({ commentId, trigger }),
  });
  await h.open();
  const list = h.byId('shorts-comments-list');
  assert.equal(list.children.length, 5);
  const reportButtons = findByClass(list, 'shorts-comment-report');
  assert.equal(reportButtons.length, 1, 'only live non-own comments with an id expose report');
  const [first, second, deleted, deletedOwn, missingId] = list.children;
  assert.deepEqual(findByClass(first, 'shorts-comment-report').length, 1);
  assert.deepEqual(findByClass(second, 'shorts-comment-report').length, 0, 'own comment does not expose report');
  assert.deepEqual(findByClass(second, 'shorts-comment-delete').length, 1);
  assert.deepEqual(findByClass(deleted, 'shorts-comment-report').length, 0, 'deleted comment does not expose report');
  assert.deepEqual(findByClass(deleted, 'shorts-comment-delete').length, 0);
  assert.deepEqual(findByClass(deletedOwn, 'shorts-comment-delete').length, 0);
  assert.deepEqual(findByClass(missingId, 'shorts-comment-report').length, 0, 'comment without id cannot be reported');

  // Reporting preserves reply mode, like state and lazy loading.
  const replyButton = findByClass(list.children[0], 'shorts-comment-reply')[0];
  replyButton.dispatchEvent(new Event('click'));
  await flush();
  assert.equal(h.byId('shorts-comment-reply-bar').hidden, false);
  const reportButton = findByClass(list.children[0], 'shorts-comment-report')[0];
  reportButton.dispatchEvent(new Event('click'));
  await flush();
  assert.equal(reportCalls.length, 1);
  assert.equal(reportCalls[0].commentId, 'c-1');
  assert.equal(reportCalls[0].trigger, reportButton);
  assert.equal(h.byId('shorts-comment-reply-bar').hidden, false, 'reply mode survives opening report');
  assert.equal(findByClass(list.children[0], 'shorts-comment-reply')[0].getAttribute('aria-pressed'), 'true');
  assert.equal(h.byId('shorts-comment-reply-label').textContent, 'Đang trả lời Nguyễn An');
  assert.equal(h.requests.filter((r) => r.path === `/posts/${CLIP_ID}/comments?limit=20`).length, 1, 'drawer stays lazily loaded');
  assert.equal(h.errors.length, 0);
});

test('report action failures stay inside the drawer and keep comments usable', async () => {
  const thrown = new Error('report unavailable');
  const h = harness({
    page: { items: [commentFixtures()[0]], nextCursor: null },
    openReport: () => { throw thrown; },
  });
  await h.open();
  const list = h.byId('shorts-comments-list');
  findByClass(list, 'shorts-comment-report')[0].dispatchEvent(new Event('click'));
  await flush();
  assert.equal(h.errors.length, 1);
  assert.equal(h.errors[0], thrown);
  assert.equal(h.byId('shorts-comments-status').textContent, 'Không mở được báo cáo.');
  assert.equal(h.byId('shorts-comments-status').getAttribute('data-tone'), 'error');
  assert.equal(h.byId('shorts-comments-feedback').hidden, false);
  assert.equal(h.byId('shorts-comments-drawer').hidden, false);
  assert.equal(findByClass(list, 'shorts-comment-like').length, 1, 'comment actions remain rendered after report failure');

  const rejected = new Error('report rejected');
  const asyncHarness = harness({
    language: 'en',
    page: { items: [commentFixtures()[0]], nextCursor: null },
    openReport: () => Promise.reject(rejected),
  });
  await asyncHarness.open();
  findByClass(asyncHarness.byId('shorts-comments-list'), 'shorts-comment-report')[0].dispatchEvent(new Event('click'));
  await flush();
  await flush();
  assert.equal(asyncHarness.errors.length, 1);
  assert.equal(asyncHarness.errors[0], rejected);
  assert.equal(asyncHarness.byId('shorts-comments-status').textContent, 'Could not open the report.');
  assert.equal(asyncHarness.byId('shorts-comments-status').getAttribute('data-tone'), 'error');

  const missing = harness({
    page: { items: [commentFixtures()[0]], nextCursor: null },
  });
  await missing.open();
  findByClass(missing.byId('shorts-comments-list'), 'shorts-comment-report')[0].dispatchEvent(new Event('click'));
  await flush();
  assert.equal(missing.errors.length, 0);
  assert.equal(missing.byId('shorts-comments-status').textContent, 'Không mở được báo cáo.');
  assert.equal(missing.byId('shorts-comments-list').children.length, 1);
});

test('report success confirms inside the Shorts comments drawer', async () => {
  let onSent = null;
  const h = harness({
    language: 'en',
    page: { items: [commentFixtures()[0]], nextCursor: null },
    openReport: (commentId, trigger, callback) => {
      assert.equal(commentId, 'c-1');
      assert.ok(trigger);
      onSent = callback;
    },
  });
  await h.open();
  findByClass(h.byId('shorts-comments-list'), 'shorts-comment-report')[0].dispatchEvent(new Event('click'));
  await flush();
  assert.equal(typeof onSent, 'function', 'the report flow receives an onSent callback');
  onSent();
  await flush();
  const status = h.byId('shorts-comments-status');
  assert.equal(status.hidden, false);
  assert.equal(status.textContent, 'Report sent.');
  assert.equal(status.getAttribute('data-tone'), 'info');
  assert.equal(h.byId('shorts-comments-feedback').hidden, false);
});

test('Shorts comments Load more keeps focus while loading and moves to the composer when exhausted', async () => {
  let release;
  const [first, second] = commentFixtures();
  const h = harness({
    language: 'en',
    page: (path) => {
      if (path.includes('cursor=cursor-2')) {
        return new Promise((resolve) => {
          release = () => resolve({ items: [first, second], nextCursor: null });
        });
      }
      return { items: [first], nextCursor: 'cursor-2' };
    },
  });
  await h.open();
  const more = h.byId('shorts-comments-more');
  assert.equal(more.hidden, false);
  more.focus();
  assert.equal(h.doc.activeElement, more);
  h.click('shorts-comments-more');
  await flush();
  assert.equal(typeof release, 'function');
  assert.equal(more.hidden, false, 'Load more stays mounted while the page is loading');
  assert.equal(more.disabled, false, 'a focused Load more button is not disabled and blurred');
  assert.equal(more.getAttribute('aria-busy'), 'true');
  assert.equal(h.doc.activeElement, more, 'focus stays on Load more while loading');
  release();
  await flush();
  await flush();
  assert.equal(more.hidden, true);
  assert.equal(h.doc.activeElement, h.byId('shorts-comment-input'),
    'focus moves to the comment input after the final page');
});

test('Shorts comments auto-load next page when IntersectionObserver reports Load more visible', async () => {
  const [first, second] = commentFixtures();
  const observers = [];
  const origIO = globalThis.IntersectionObserver;
  globalThis.IntersectionObserver = class FakeIO {
    constructor(cb) { this.cb = cb; this.targets = new Set(); observers.push(this); }
    observe(t) { this.targets.add(t); }
    unobserve(t) { this.targets.delete(t); }
    disconnect() { this.targets.clear(); }
    emit(t) { this.cb([{ target: t, isIntersecting: true }], this); }
  };
  try {
    const h = harness({
      language: 'en',
      page: (path) => (path.includes('cursor=cursor-2')
        ? { items: [second], nextCursor: null }
        : { items: [first], nextCursor: 'cursor-2' }),
    });
    await h.open();
    const more = h.byId('shorts-comments-more');
    const io = observers.find((o) => o.targets.has(more));
    assert.ok(io, 'expected IntersectionObserver observing #shorts-comments-more');
    io.emit(more);
    await flush();
    await flush();
    assert.equal(more.hidden, true, 'auto-load finishes final page and hides Load more');
    assert.equal(h.byId('shorts-comments-list').children.length, 2);
  } finally {
    globalThis.IntersectionObserver = origIO;
  }
});
