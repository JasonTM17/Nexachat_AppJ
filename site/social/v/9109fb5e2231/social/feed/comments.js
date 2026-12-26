import { SocialApiError, SocialSessionError } from '../social-client.js';
import { bindReactionTray, reactionName } from '../reaction-tray.js';
import { displayName } from './media.js';
import { formatAbsoluteTime, formatRelativeTime } from '../relative-time.js';

// One controller per feed. Keep drafts and confirmed writes independent of the
// latest page read, and reject older counts across feed/short-video refreshes.
export function createComments({
  client, session, makeId, document, feedStatus, ui, cards, media, confirmAction, language = () => 'vi',
  openAuthorProfile, openReport, createInlineEditForm, syncInlineEditForm,
}) {
  const { el, t, actionButton, setStatus, handleError } = ui;
  const { findPost, findCardForPost, syncPostCard, setCardStatus, handleCardError } = cards;
  const { createAvatarNode, syncAvatarNode } = media;
  const commentsState = new Map();
  const commentDrafts = new Map();
  const commentFormStatuses = new Map();
  const editingComments = new Map();
  let commentCountSequence = 0;

  function clear() {
    commentsState.clear();
    commentDrafts.clear();
    commentFormStatuses.clear();
    editingComments.clear();
    commentCountSequence = 0;
  }

  function onCommentsChanged(postId, nextCount) {
    const target = findPost(postId);
    if (target && Number.isInteger(nextCount) && nextCount >= 0) {
      const state = commentState(postId);
      acceptCommentCount(target, ++commentCountSequence, nextCount);
      state.loaded = false;
      const card = findCardForPost(postId);
      if (card) syncPostCard(card, target);
    }
  }

  function setCommentFormStatus(postId, key, info = false) {
    if (!postId) {
      return;
    }
    if (key) {
      commentFormStatuses.set(postId, { key, info: Boolean(info) });
    } else {
      commentFormStatuses.delete(postId);
    }
    const card = findCardForPost(postId);
    const statusEl = card && card.querySelector('.comment-form-status');
    if (statusEl) {
      setStatus(statusEl, key, Boolean(info));
    }
  }

  function commentLabel(post) {
    if (!post.commentCount) {
      return t('commentsZero');
    }
    return post.commentCount === 1 ? t('commentsOne') : t('comments', { count: post.commentCount });
  }

  function commentState(postId) {
    if (!commentsState.has(postId)) {
      commentsState.set(postId, {
        open: false, loaded: false, loading: false, loadingMore: false, items: [], confirmed: new Map(), nextCursor: null, error: '',
        deletedDuringLoad: null, count: null, appendedIds: [],
      });
    }
    return commentsState.get(postId);
  }

  function acceptCommentCount(post, sequence, value = post.commentCount) {
    const state = commentsState.get(post.id);
    if (state?.count && state.count.sequence > sequence) {
      post.commentCount = state.count.value;
      return;
    }
    post.commentCount = value;
    if (state) state.count = { sequence, value };
  }

  function syncCommentCountAfterMutation(post, state, previousCount, delta) {
    const current = findPost(post.id) || post;
    const canAdjust = current === post && state.count === previousCount.snapshot && post.commentCount === previousCount.value;
    const change = canAdjust ? delta : 0;
    const count = Math.max((current.commentCount || 0) + change, state.items.length + state.confirmed.size);
    const sequence = ++commentCountSequence;
    acceptCommentCount(current, sequence, count);
    const card = findCardForPost(current.id);
    if (card) syncPostCard(card, current);
    void reconcileCommentCount(current.id, state, sequence);
  }

  async function reconcileCommentCount(postId, state, sequence) {
    const epoch = session.epoch();
    try {
      const fresh = await client.request(`/posts/${encodeURIComponent(postId)}`);
      if (epoch !== session.epoch() || !session.signedIn() || commentsState.get(postId) !== state || state.count?.sequence !== sequence
          || fresh?.id !== postId || !Number.isInteger(fresh.commentCount) || fresh.commentCount < 0) return;
      const current = findPost(postId);
      if (!current) return;
      acceptCommentCount(current, sequence, fresh.commentCount);
      const card = findCardForPost(postId);
      if (card) syncPostCard(card, current);
    } catch {
      // A metadata read does not change whether the write was acknowledged.
    }
  }

  function commentDraft(postId) {
    if (!commentDrafts.has(postId)) {
      commentDrafts.set(postId, {
        body: '', submittedBody: null, clientCommentId: makeId(), sending: false, unconfirmed: false,
      });
    }
    return commentDrafts.get(postId);
  }

  async function toggleComments(post) {
    const state = commentState(post.id);
    state.open = !state.open;
    const card = findCardForPost(post.id);
    if (card) {
      syncPostCard(card, post);
    }
    if (state.open && !state.loaded && !state.loading) {
      await loadComments(post, true);
    }
  }

  async function loadComments(post, reset) {
    const state = commentState(post.id);
    if (state.loading) {
      return;
    }
    const epoch = session.epoch();
    const deletedDuringLoad = new Set();
    state.loading = true;
    state.loadingMore = !reset;
    state.appendedIds = [];
    state.deletedDuringLoad = deletedDuringLoad;
    state.error = '';
    const cardBefore = findCardForPost(post.id);
    if (cardBefore) {
      syncCommentsRegion(cardBefore.querySelector('.comments-region'), cardBefore._post);
    }
    try {
      const cursor = reset ? null : state.nextCursor;
      const suffix = cursor ? `&cursor=${encodeURIComponent(cursor)}` : '';
      const page = await client.request(`/posts/${encodeURIComponent(post.id)}/comments?limit=20${suffix}`);
      if (epoch !== session.epoch() || !session.signedIn()) {
        return;
      }
      const items = Array.isArray(page.items) ? page.items.filter((item) => !deletedDuringLoad.has(item.id)) : [];
      const previousIds = new Set(state.items.map((comment) => comment.id));
      state.items = reset ? items : state.items.concat(items.filter((item) => !state.items.some((comment) => comment.id === item.id)));
      state.appendedIds = reset ? [] : items.filter((item) => !previousIds.has(item.id)).map((item) => item.id);
      items.forEach((item) => state.confirmed.delete(item.id));
      state.nextCursor = page.nextCursor || null;
      state.loaded = true;
    } catch (error) {
      if (epoch !== session.epoch()) {
        return;
      }
      if (error instanceof SocialSessionError) {
        session.expire();
        return;
      }
      if (error instanceof SocialApiError && error.payload?.error?.code === 'SOCIAL_FEATURE_DISABLED') {
        handleError(error, 'commentsError', feedStatus);
        return;
      }
      state.error = 'commentsError';
    } finally {
      state.loading = false;
      state.loadingMore = false;
      state.deletedDuringLoad = null;
      if (epoch === session.epoch() && session.signedIn()) {
        const cardAfter = findCardForPost(post.id);
        if (cardAfter) {
          syncCommentsRegion(cardAfter.querySelector('.comments-region'), cardAfter._post);
        }
      }
    }
  }

  function createCommentsRegion(post) {
    const region = el('section', 'comments-region');
    region.hidden = !commentState(post.id).open;

    const errorBanner = el('div', 'comments-error-banner');
    errorBanner.setAttribute('role', 'alert');
    errorBanner.hidden = true;
    const errorText = el('span', 'comments-error-text');
    const retryBtn = el('button', 'button button-secondary comments-retry-button', t('retry'));
    retryBtn.type = 'button';
    retryBtn.addEventListener('click', () => {
      const curPost = region.closest('.post-card')._post;
      const st = commentState(curPost.id);
      st.restoreRetryFocus = document?.activeElement === retryBtn;
      st.error = '';
      if (st.restoreRetryFocus) {
        region.querySelector('.comment-input')?.focus?.();
      }
      void loadComments(curPost, !st.loaded);
    });
    errorBanner.append(errorText, retryBtn);

    const list = el('div', 'comment-list');
    const emptyNotice = el('p', 'muted comments-status-text');
    emptyNotice.hidden = true;

    const moreBtn = actionButton(t('loadMore'), 'comments-load-more');
    moreBtn.hidden = true;
    moreBtn.addEventListener('click', () => {
      const curPost = region.closest('.post-card')._post;
      void loadComments(curPost, false);
    });

    const draft = commentDraft(post.id);
    const composerWrap = el('div', 'comment-composer');
    const label = el('label', 'field-label sr-only', t('commentLabel'));
    const inputId = `comment-input-${post.id}`;
    label.htmlFor = inputId;
    const input = el('textarea', 'text-input comment-input');
    input.id = inputId;
    input.maxLength = 500;
    input.rows = 1;
    input.placeholder = t('commentPlaceholder');
    input.value = draft.body;
    const row = el('div', 'comment-form-row');
    const counter = el('span', 'muted comment-counter', `${draft.body.length}/500`);
    input.addEventListener('input', () => {
      const curDraft = commentDraft(post.id);
      curDraft.body = input.value;
      counter.textContent = `${input.value.length}/500`;
      input.removeAttribute('aria-invalid');
      setCommentFormStatus(post.id, '');
    });
    const send = el('button', 'button button-primary comment-send');
    const icon = ui.createSvgIcon?.('M3 3.5 22 12 3 20.5 4.5 13 15 12 4.5 11Z', 'comment-send-icon');
    if (icon) send.append(icon);
    updateSendButton(send, draft.sending);
    input.addEventListener('keydown', (event) => {
      if (event.key === 'Enter' && !event.isComposing && (event.ctrlKey || event.metaKey)) {
        event.preventDefault();
        send.click();
      }
    });
    send.type = 'button';
    send.addEventListener('click', () => {
      const curPost = region.closest('.post-card')._post;
      void submitComment(curPost, input, send);
    });
    const formStatus = el('p', 'status-message comment-form-status');
    formStatus.setAttribute('role', 'status');
    counter.id = inputId + '-counter';
    formStatus.id = inputId + '-status';
    input.setAttribute('aria-describedby', counter.id + ' ' + formStatus.id);
    row.append(input, send);
    const reply = el('div', 'comment-reply-draft');
    reply.hidden = true;
    const target = el('span', 'comment-reply-name');
    target.setAttribute('role', 'status');
    const cancel = actionButton(t('cancelReply'));
    cancel.dataset.action = 'cancel-reply';
    cancel.addEventListener('click', () => selectReply(post, null));
    reply.append(target, cancel);
    composerWrap.append(reply, label, row, counter, formStatus);

    region.append(errorBanner, list, emptyNotice, moreBtn, composerWrap);
    return region;
  }

  function updateSendButton(button, sending) {
    const label = t(sending ? 'commenting' : 'commentButton');
    button.disabled = sending;
    button.title = label;
    button.setAttribute('aria-label', label);
    button.setAttribute('aria-busy', String(sending));
  }

  function syncCommentsRegion(region, post) {
    if (!region) {
      return;
    }
    const state = commentState(post.id);
    region.hidden = !state.open;
    if (!state.open) {
      return;
    }

    const errorBanner = region.querySelector('.comments-error-banner');
    const errorText = region.querySelector('.comments-error-text');
    const retryBtn = region.querySelector('.comments-retry-button');
    if (state.error) {
      errorBanner.hidden = false;
      errorText.textContent = t(state.error);
      retryBtn.textContent = t('retry');
    } else {
      errorBanner.hidden = true;
      errorText.textContent = '';
    }
    if (!state.loading && state.restoreRetryFocus) {
      state.restoreRetryFocus = false;
      const activeEl = document?.activeElement;
      const inputEl = region.querySelector('.comment-input');
      const canRestore = !activeEl || activeEl === document?.body || activeEl === retryBtn || activeEl === inputEl;
      if (canRestore) {
        if (state.error) {
          retryBtn.focus?.();
        } else {
          const listEl = region.querySelector('.comment-list');
          const firstBtn = listEl?.querySelector?.('.author-trigger') || listEl?.querySelector?.('button');
          (firstBtn || inputEl)?.focus?.();
        }
      }
    }

    const list = region.querySelector('.comment-list');
    const emptyNotice = region.querySelector('.comments-status-text');
    const visibleComments = state.items.concat([...state.confirmed.values()]);
    if (state.loading && !visibleComments.length) {
      list.replaceChildren();
      emptyNotice.hidden = false;
      emptyNotice.textContent = t('loading');
    } else if (!visibleComments.length) {
      list.replaceChildren();
      emptyNotice.hidden = Boolean(state.error);
      emptyNotice.textContent = state.error ? '' : t('commentEmpty');
    } else {
      emptyNotice.hidden = true;
      reconcileCommentList(list, post, visibleComments);
    }

    const moreBtn = region.querySelector('.comments-load-more');
    const moreWasFocused = Boolean(moreBtn && document?.activeElement === moreBtn);
    const shouldHideMore = !state.nextCursor && !state.loadingMore;
    moreBtn.hidden = shouldHideMore;
    // Do not disable a focused button (browsers blur it); loadComments already
    // ignores clicks while a page is in flight.
    moreBtn.disabled = false;
    moreBtn.setAttribute('aria-disabled', String(state.loading));
    moreBtn.setAttribute('aria-busy', String(state.loading));
    moreBtn.textContent = t('loadMore');
    if (shouldHideMore && moreWasFocused) {
      let target = null;
      for (const id of state.appendedIds || []) {
        const row = Array.from(list.children || []).find((node) => node.dataset?.commentId === id);
        target = row?.querySelector?.('.author-trigger') || row?.querySelector?.('button');
        if (target) break;
      }
      target = target || region.querySelector('.comment-input') || region.querySelector('.comments-retry-button');
      target?.focus?.();
    }

    const draft = commentDraft(post.id);
    const reply = region.querySelector('.comment-reply-draft');
    reply.hidden = !draft.parent;
    if (draft.parent) {
      reply.querySelector('.comment-reply-name').textContent = t('replyTarget', { name: draft.parent.name });
      const cancel = reply.querySelector('[data-action="cancel-reply"]');
      cancel.textContent = t('cancelReply');
      cancel.disabled = draft.sending;
    }
    const label = region.querySelector('.comment-composer .field-label');
    const input = region.querySelector('.comment-input');
    const counter = region.querySelector('.comment-counter');
    const send = region.querySelector('.comment-composer .button-primary');
    if (label) {
      label.textContent = t('commentLabel');
    }
    if (input) {
      input.placeholder = t('commentPlaceholder');
      input.disabled = draft.sending;
      if (input.value !== draft.body && document.activeElement !== input) {
        input.value = draft.body;
      }
    }
    const formStatus = region.querySelector('.comment-form-status');
    if (formStatus) {
      const saved = commentFormStatuses.get(post.id);
      const key = saved?.key || '';
      const info = Boolean(saved?.info);
      if (formStatus.dataset.statusKey !== key || formStatus.classList.contains('info') !== info) {
        setStatus(formStatus, key, info);
      }
    }
    if (counter && input) {
      counter.textContent = `${input.value.length}/500`;
    }
    if (send) {
      updateSendButton(send, draft.sending);
    }
  }

  function reconcileCommentList(list, post, items) {
    const existingById = new Map();
    for (const child of Array.from(list.children)) {
      if (child.dataset && child.dataset.commentId) {
        existingById.set(child.dataset.commentId, child);
      }
    }
    const wanted = new Set(items.map((c) => c.id));
    for (const [id, node] of existingById) {
      if (!wanted.has(id)) {
        node.remove();
        existingById.delete(id);
      }
    }
    let cursor = list.firstElementChild;
    for (const comment of items) {
      let card = existingById.get(comment.id);
      if (!card) {
        card = createCommentCard(post, comment);
      } else {
        syncCommentCard(card, post, comment);
      }
      if (card !== cursor) {
        list.insertBefore(card, cursor);
      } else {
        cursor = cursor.nextElementSibling;
      }
    }
  }

  function selectReply(post, comment) {
    const draft = commentDraft(post.id);
    if (draft.sending) return;
    if (draft.parent?.id !== comment?.id && draft.submittedBody !== null) {
      draft.clientCommentId = makeId();
      draft.submittedBody = null;
      draft.unconfirmed = false;
    }
    draft.parent = comment ? { id: comment.id, name: displayName(comment.author) } : null;
    const region = findCardForPost(post.id)?.querySelector('.comments-region');
    if (!region) return;
    syncCommentsRegion(region, post);
    region.querySelector('.comment-input')?.focus();
  }

  async function reactToComment(card, emoji) {
    const { _post: post, _comment: comment } = card;
    if (card._savingReaction || !session.signedIn()) return;
    const epoch = session.epoch();
    const removing = comment.reactions?.some(item => item.mine && item.emoji === emoji);
    card._savingReaction = true;
    syncCommentCard(card, post, comment);
    try {
      const result = await client.request('/comments/' + encodeURIComponent(comment.id)
        + '/reactions/' + encodeURIComponent(emoji), { method: removing ? 'DELETE' : 'PUT' });
      if (epoch !== session.epoch() || !session.signedIn()) return;
      if (!Array.isArray(result?.reactions)) throw new Error('Missing reactions');
      card._comment.reactions = result.reactions;
      setCardStatus(post.id, '');
    } catch (error) {
      if (epoch === session.epoch()) await handleCardError(error, 'reactionFailed', post.id);
    } finally {
      card._savingReaction = false;
      if (epoch === session.epoch() && session.signedIn()) syncCommentCard(card, post, card._comment);
    }
  }

  function createCommentCard(post, comment) {
    const card = el('article', 'comment-card');
    card.dataset.commentId = comment.id;

    const bubble = el('div', 'comment-bubble');
    const trigger = el('button', 'author-trigger');
    trigger.type = 'button';
    trigger.append(createAvatarNode(comment.author, 'avatar-sm'));
    const meta = el('span', 'author-meta');
    meta.append(el('span', 'author-name', displayName(comment.author)));
    const metaLine = el('div', 'post-meta-line');
    const fullTime = formatAbsoluteTime(comment.createdAt, language());
    const time = el('time', 'post-time', formatRelativeTime(comment.createdAt, language()));
    time.dateTime = comment.createdAt || '';
    time.setAttribute('datetime', comment.createdAt || '');
    if (fullTime) {
      time.title = fullTime;
      time.setAttribute('title', fullTime);
    }
    metaLine.append(time);
    if (fullTime) metaLine.append(el('span', 'sr-only post-time-full', fullTime));
    const edited = el('span', 'edited-badge', t('edited'));
    edited.hidden = !comment.editedAt;
    metaLine.append(edited);
    const footer = el('footer', 'comment-footer');
    trigger.append(meta);
    if (comment.author && comment.author.id) {
      trigger.addEventListener('click', () => void openAuthorProfile(comment.author.id, displayName(comment.author), trigger));
    }
    const parent = el('button', 'comment-parent');
    parent.type = 'button';
    parent.addEventListener('click', () => {
      const row = Array.from(card.parentElement.children)
        .find(item => item.dataset.commentId === card._comment.parentCommentId);
      row?.querySelector('.author-trigger')?.focus();
    });
    bubble.append(parent, trigger);

    const bodyWrap = el('div', 'comment-body-wrap');
    const actions = el('div', 'comment-actions');
    bubble.append(bodyWrap);
    footer.append(metaLine, actions);
    card.append(bubble, footer);
    syncCommentCard(card, post, comment);
    return card;
  }

  function syncCommentCard(card, post, comment) {
    card._post = post;
    card._comment = comment;

    const link = card.querySelector('.comment-parent');
    link.hidden = !comment.parentCommentId;
    card.classList.toggle('is-reply', !link.hidden);
    link.textContent = link.hidden ? '' : '↳ ' + t('replyTarget', { name: comment.parentAuthorName || '…' });
    const triggerEl = card.querySelector('.author-trigger');
    syncAvatarNode(triggerEl, comment.author, 'avatar-sm');
    const nameEl = card.querySelector('.author-name');
    if (nameEl) {
      nameEl.textContent = displayName(comment.author);
    }
    const timeEl = card.querySelector('.post-time');
    if (timeEl) {
      const fullTime = formatAbsoluteTime(comment.createdAt, language());
      timeEl.textContent = formatRelativeTime(comment.createdAt, language());
      const fullEl = card.querySelector('.post-time-full');
      if (fullTime) {
        timeEl.title = fullTime;
        timeEl.setAttribute('title', fullTime);
        if (fullEl) fullEl.textContent = fullTime;
        else timeEl.parentElement?.append(el('span', 'sr-only post-time-full', fullTime));
      } else {
        timeEl.title = '';
        timeEl.removeAttribute('title');
        if (fullEl) fullEl.textContent = '';
      }
      timeEl.dateTime = comment.createdAt || '';
      timeEl.setAttribute('datetime', comment.createdAt || '');
    }
    const editedEl = card.querySelector('.edited-badge');
    if (editedEl) {
      editedEl.hidden = !comment.editedAt;
      editedEl.textContent = t('edited');
      if (comment.editedAt) {
        editedEl.title = formatAbsoluteTime(comment.editedAt, language());
      }
    }

    const bodyWrap = card.querySelector('.comment-body-wrap');
    const editState = editingComments.get(comment.id);
    if (editState) {
      let editForm = bodyWrap.querySelector('.inline-edit-form');
      if (!editForm) {
        editForm = createInlineEditForm({
          initialValue: editState.draft,
          maxLength: 500,
          ariaLabel: t('commentLabel'),
          busy: editState.saving,
          errorKey: editState.error,
          onInput: (val) => {
            editState.draft = val;
          },
          onCancel: () => {
            const curPost = card._post || post;
            const curComment = card._comment || comment;
            editingComments.delete(curComment.id);
            syncCommentCard(card, curPost, curComment);
            const editBtn = card.querySelector('[data-action="edit-comment"]');
            if (editBtn) {
              editBtn.focus();
            }
          },
          onSave: () => void saveCommentEdit(card._post || post, card._comment || comment, card),
        });
        bodyWrap.replaceChildren(editForm);
      } else {
        syncInlineEditForm(editForm, editState, 500, t('commentLabel'));
      }
    } else {
      let p = bodyWrap.querySelector('.comment-body');
      if (!p) {
        p = el('p', 'comment-body');
        bodyWrap.replaceChildren(p);
      }
      if (p.textContent !== (comment.body || '')) {
        p.textContent = comment.body || '';
      }
    }

    const actions = card.querySelector('.comment-actions');
    actions.hidden = Boolean(editState);
    if (!actions.children.length) {
      const like = actionButton(t('like'));
      like.dataset.action = 'like-comment';
      const reply = actionButton(t('replyComment'));
      reply.dataset.action = 'reply-comment';
      reply.addEventListener('click', () => selectReply(card._post, card._comment));
      actions.append(like, reply);
      card._tray = bindReactionTray({
        doc: document, anchor: like, host: card, language, trigger: like,
        enabled: () => !card._savingReaction && session.signedIn(),
        reactions: () => card._comment.reactions || [],
        choose: emoji => void reactToComment(card, emoji),
      });
      like.addEventListener('click', () => {
        card._tray.close();
        void reactToComment(card, card._comment.reactions?.find(r => r.mine)?.emoji || '👍');
      });
      if (comment.mine) {
        const editButton = actionButton(t('edit'));
        editButton.dataset.action = 'edit-comment';
        editButton.addEventListener('click', () => {
          const cur = card._comment;
          if (editingComments.has(cur.id)) {
            editingComments.delete(cur.id);
          } else {
            editingComments.set(cur.id, { draft: cur.body || '', saving: false, error: '' });
          }
          syncCommentCard(card, card._post, cur);
          const ta = card.querySelector('.comment-body-wrap textarea');
          if (ta) {
            ta.focus();
          }
        });
        const deleteButton = actionButton(t('delete'), 'danger');
        deleteButton.dataset.action = 'delete-comment';
        deleteButton.addEventListener('click', () => void deleteComment(card._post, card._comment, deleteButton));
        actions.append(editButton, deleteButton);
      } else {
        const reportButton = actionButton(t('report'));
        reportButton.dataset.action = 'report-comment';
        reportButton.addEventListener('click', () => {
          const curPost = card._post;
          const curComment = card._comment;
          openReport('COMMENT', curComment.id, undefined, () => {
            setCardStatus(curPost.id, 'reportSent', true);
          }, reportButton);
        });
        actions.append(reportButton);
      }
    } else {
      const editBtn = actions.querySelector('[data-action="edit-comment"]');
      const deleteBtn = actions.querySelector('[data-action="delete-comment"]');
      const reportBtn = actions.querySelector('[data-action="report-comment"]');
      if (editBtn) editBtn.textContent = t('edit');
      if (deleteBtn) deleteBtn.textContent = t('delete');
      if (reportBtn) reportBtn.textContent = t('report');
    }
    const like = actions.querySelector('[data-action="like-comment"]');
    const reactions = comment.reactions || [];
    const mine = reactions.find(r => r.mine);
    const count = reactions.reduce((sum, r) => sum + r.count, 0);
    like.disabled = Boolean(card._savingReaction);
    like.setAttribute('aria-pressed', String(Boolean(mine)));
    like.textContent = (mine ? mine.emoji + ' ' + reactionName(mine.emoji, language()) : t('like'))
      + (count ? ' · ' + count : '');
    like.title = reactions.map(r => reactionName(r.emoji, language()) + ' ' + r.count).join(', ');
    const replyButton = actions.querySelector('[data-action="reply-comment"]');
    replyButton.textContent = t('replyComment');
    replyButton.disabled = commentDraft(post.id).sending;
  }

  async function saveCommentEdit(post, comment, card) {
    const editState = editingComments.get(comment.id);
    if (!editState || editState.saving) {
      return;
    }
    const nextBody = editState.draft.trim();
    if (!nextBody) {
      editState.error = 'editEmpty';
      syncCommentCard(card, post, comment);
      const ta = card.querySelector('.comment-body-wrap textarea');
      if (ta) {
        ta.focus();
      }
      return;
    }
    if (nextBody.length > 500) {
      editState.error = 'commentTooLong';
      syncCommentCard(card, post, comment);
      const ta = card.querySelector('.comment-body-wrap textarea');
      if (ta) {
        ta.focus();
      }
      return;
    }
    const epoch = session.epoch();
    editState.saving = true;
    editState.error = '';
    syncCommentCard(card, post, comment);
    try {
      const updated = await client.request(`/comments/${encodeURIComponent(comment.id)}`, {
        method: 'PATCH',
        body: { body: nextBody },
      });
      if (epoch !== session.epoch() || !session.signedIn()) {
        return;
      }
      Object.assign(comment, updated);
      editingComments.delete(comment.id);
      syncCommentCard(card, post, comment);
      const editBtn = card.querySelector('[data-action="edit-comment"]');
      if (editBtn) {
        editBtn.focus();
      }
    } catch (error) {
      if (epoch !== session.epoch()) {
        return;
      }
      editState.saving = false;
      if (error instanceof SocialSessionError) {
        session.expire();
        return;
      }
      if (error instanceof SocialApiError && error.payload?.error?.code === 'SOCIAL_FEATURE_DISABLED') {
        void handleError(error, 'editFailed', feedStatus);
        return;
      }
      editState.error = 'editFailed';
      syncCommentCard(card, post, comment);
    }
  }

  async function submitComment(post, input, button) {
    const draft = commentDraft(post.id);
    if (draft.sending) return;
    const body = input.value.trim();
    if (!body) {
      input.setAttribute('aria-invalid', 'true');
      setCommentFormStatus(post.id, 'commentValidation');
      input.focus();
      return;
    }
    if (body.length > 500) {
      input.setAttribute('aria-invalid', 'true');
      setCommentFormStatus(post.id, 'commentTooLong');
      input.focus();
      return;
    }
    input.removeAttribute('aria-invalid');
    setCommentFormStatus(post.id, '');
    if (draft.submittedBody !== null && draft.submittedBody !== body) {
      draft.clientCommentId = makeId();
      draft.unconfirmed = false;
    }
    draft.submittedBody = body;
    const epoch = session.epoch();
    const state = commentState(post.id);
    const previousCount = { snapshot: state.count, value: post.commentCount };
    draft.sending = true;
    updateSendButton(button, true);
    input.disabled = true;
    // Disable the reply picker and cancel-reply while the POST is in flight:
    // they both ignore clicks during send, so leaving them active is a dead control.
    const sendingCard = findCardForPost(post.id);
    if (sendingCard) {
      syncCommentsRegion(sendingCard.querySelector('.comments-region'), sendingCard._post);
    }
    let acknowledgement;
    try {
      acknowledgement = await client.request(`/posts/${encodeURIComponent(post.id)}/comments`, {
        method: 'POST',
        body: { body, clientCommentId: draft.clientCommentId, ...(draft.parent && { parentCommentId: draft.parent.id }) },
        withStatus: true,
      });
    } catch (error) {
      draft.sending = false;
      if (epoch === session.epoch()) {
        await handleError(error, 'commentFailed');
        if (epoch === session.epoch() && session.signedIn() && session.enabled()) {
          const rejected = error instanceof SocialApiError && error.status >= 400 && error.status < 500;
          const rateLimited = rejected && error.status === 429;
          if (!rejected) draft.unconfirmed = true;
          const notice = rateLimited
            ? (draft.unconfirmed ? 'commentUnconfirmedRateLimited' : 'commentRateLimited')
            : (rejected ? 'commentFailed' : 'commentUnconfirmed');
          setCommentFormStatus(post.id, notice);
          const card = findCardForPost(post.id);
          if (card) {
            syncCommentsRegion(card.querySelector('.comments-region'), card._post);
          }
        }
      }
      return;
    }
    if (epoch !== session.epoch() || !session.signedIn()) {
      return;
    }

    // The POST confirms publication independently of any comments page read.
    input.value = '';
    commentDrafts.delete(post.id);
    setCommentFormStatus(post.id, 'commentPosted', true);
    const { payload: posted, status } = acknowledgement;
    if (posted?.id && !state.items.some((item) => item.id === posted.id) && !state.confirmed.has(posted.id)) {
      state.confirmed.set(posted.id, posted);
    }
    syncCommentCountAfterMutation(post, state, previousCount, status === 201 ? 1 : 0);
    if (!state.loaded && !state.loading && state.open) {
      void loadComments(findPost(post.id) || post, true);
    }
  }

  async function deleteComment(post, comment, button) {
    const epoch = session.epoch();
    const confirmed = confirmAction(t('confirmDeleteComment'), null, { tone: 'danger' });
    if (confirmed && typeof confirmed.then === 'function' ? !(await confirmed) : !confirmed) {
      return;
    }
    if (epoch !== session.epoch() || !session.signedIn()) {
      return;
    }
    const state = commentState(post.id);
    const previousCount = { snapshot: state.count, value: post.commentCount };
    button.disabled = true;
    try {
      await client.request(`/comments/${encodeURIComponent(comment.id)}`, { method: 'DELETE' });
      if (epoch === session.epoch() && session.signedIn()) {
        state.deletedDuringLoad?.add(comment.id);
        state.items = state.items.filter((item) => item.id !== comment.id);
        state.confirmed.delete(comment.id);
        for (const child of [...state.items, ...state.confirmed.values()]) {
          if (child.parentCommentId === comment.id) {
            child.parentCommentId = child.parentAuthorName = null;
          }
        }
        if (commentDraft(post.id).parent?.id === comment.id) selectReply(post, null);
        editingComments.delete(comment.id);
        setCardStatus(post.id, '');
        syncCommentCountAfterMutation(post, state, previousCount, -1);
      }
    } catch (error) {
      if (epoch === session.epoch()) {
        await handleCardError(error, 'deleteFailed', post.id);
        button.disabled = false;
      }
    }
  }

  function avatarPaths(postId) {
    const state = commentsState.get(postId);
    if (!state) return [];
    return [...state.items, ...state.confirmed.values()].map(item => item.author?.avatarUrl);
  }

  return {
    clear, avatarPaths, onCommentsChanged, acceptCommentCount,
    nextSequence: () => ++commentCountSequence,
    isOpen: postId => Boolean(commentsState.get(postId)?.open),
    cancelEdits: () => editingComments.clear(),
    clearStatus: postId => commentFormStatuses.delete(postId),
    label: commentLabel,
    toggle: toggleComments,
    createRegion: createCommentsRegion,
    syncRegion: syncCommentsRegion,
  };
}
