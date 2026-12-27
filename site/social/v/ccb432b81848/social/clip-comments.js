import { resolveCopy } from './i18n/registry.js';
import { formatAbsoluteTime, formatRelativeTime } from './relative-time.js';

/** UUID-shaped client id for CreateCommentRequest even where crypto.randomUUID is absent. */
function createClientCommentId(win) {
  try {
    if (typeof win?.crypto?.randomUUID === 'function') return win.crypto.randomUUID();
  } catch {
    // fall through to the UUID-shaped fallback
  }
  const bytes = new Uint8Array(16);
  try {
    if (typeof win?.crypto?.getRandomValues === 'function') win.crypto.getRandomValues(bytes);
  } catch {
    // keep Math.random bytes below
  }
  if (bytes.every((value) => value === 0)) {
    for (let index = 0; index < bytes.length; index += 1) bytes[index] = Math.floor(Math.random() * 256);
  }
  bytes[6] = (bytes[6] & 0x0f) | 0x40;
  bytes[8] = (bytes[8] & 0x3f) | 0x80;
  const hex = Array.from(bytes, (byte) => byte.toString(16).padStart(2, '0')).join('');
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

// Own the drawer, draft and paged comments. The viewer owns playback and clip identity.
import { reactionName } from './reaction-tray.js';

// Action-specific labels live with the drawer so the Shorts label table in
// social-short-videos.js stays focused on viewer chrome.
const drawerCopy = {
  vi: {
    reply: 'Trả lời',
    replyTo: 'Trả lời {name}',
    replying: 'Đang trả lời {name}',
    cancel: 'Hủy',
    cancelReply: 'Hủy trả lời',
    reactionFailed: 'Không cập nhật được cảm xúc.',
    report: 'Báo cáo',
    reportComment: 'Báo cáo bình luận của {name}',
    reportFailed: 'Không mở được báo cáo.',
    reportSent: 'Đã gửi báo cáo.',
    quotePrefix: '↳ ',
  },
  en: {
    reply: 'Reply',
    replyTo: 'Reply to {name}',
    replying: 'Replying to {name}',
    cancel: 'Cancel',
    cancelReply: 'Cancel reply',
    reactionFailed: 'Could not update the reaction.',
    report: 'Report',
    reportComment: 'Report comment by {name}',
    reportFailed: 'Could not open the report.',
    reportSent: 'Report sent.',
    quotePrefix: '↳ ',
  },
};

export function createClipComments({
  byId, document, window, dialog, client, renderAvatarInto, setButtonLabel, onError, onCommentsChanged,
  language, copy, currentClip, generation, isActive, isPending, render, openAuthorProfile, openReport, confirmAction,
}) {
  const commentsButton = byId('shorts-comments');
  const commentsDrawer = byId('shorts-comments-drawer');
  const commentsClose = byId('shorts-comments-close');
  const commentsHeading = byId('shorts-comments-heading');
  const commentsFeedback = byId('shorts-comments-feedback');
  const commentsStatus = byId('shorts-comments-status');
  const commentsRetry = byId('shorts-comments-retry');
  const commentsList = byId('shorts-comments-list');
  const commentsMore = byId('shorts-comments-more');
  const replyBar = byId('shorts-comment-reply-bar');
  const replyLabel = byId('shorts-comment-reply-label');
  const replyCancel = byId('shorts-comment-reply-cancel');
  const commentForm = byId('shorts-comment-form');
  const commentLabel = byId('shorts-comment-label');
  const commentInput = byId('shorts-comment-input');
  const commentSend = byId('shorts-comment-send');
  const commentSendLabel = byId('shorts-comment-send-label');

  let visibleCommentCount = 0;
  let commentsOpen = false;
  let commentsItems = [];
  let commentsNextCursor = null;
  let commentsLoading = false;
  let loadingMore = false;
  let commentsLoaded = false;
  let commentsError = '';
  let commentsNotice = '';
  let commentsRequestSeq = 0;
  let commentSending = false;
  let replyTarget = null;
  let commentsAutoLoadObserver = null;
  let commentsAutoLoadPaused = false;

  function syncCommentsAutoLoadObserver() {
    const Observer = window?.IntersectionObserver || globalThis.IntersectionObserver;
    if (!commentsMore || typeof Observer !== 'function') return;
    if (!commentsOpen || !currentClip() || !isActive() || !commentsNextCursor || commentsError || commentsAutoLoadPaused) {
      commentsAutoLoadObserver?.disconnect?.();
      return;
    }
    if (!commentsAutoLoadObserver) {
      commentsAutoLoadObserver = new Observer((entries) => {
        if (!Array.isArray(entries) || !entries.some((entry) => entry?.isIntersecting)) return;
        if (!commentsOpen || !currentClip() || !isActive() || commentsLoading || commentsError || commentsAutoLoadPaused || !commentsNextCursor) return;
        void loadComments(false);
      }, { root: commentsList || commentsDrawer || null, rootMargin: '160px 0px', threshold: 0 });
    }
    commentsAutoLoadObserver.unobserve?.(commentsMore);
    commentsAutoLoadObserver.observe?.(commentsMore);
  }
  const likeSaves = new Set();
  const actionNodes = new Map();
  const rowNodes = new Map();
  // Idempotency key kept for an unconfirmed send so retrying the same text and
  // reply target deduplicates instead of posting a duplicate public comment.
  let pendingSend = null;
  // Comments confirmed locally while a list read is in flight: a stale reset
  // response merges them instead of wiping them from the drawer.
  const confirmedComments = new Map();
  let deletedDuringLoad = null;

  function extraWords() {
    return resolveCopy(drawerCopy, language(), 'clipComments');
  }

  function renderDrawer() {
    const visibleClip = currentClip();
    const pending = isPending();
    const words = copy();
    const extra = extraWords();
    if (commentsButton) {
      commentsButton.disabled = !visibleClip || Boolean(pending);
      commentsButton.classList?.toggle('is-active', commentsOpen && Boolean(visibleClip));
      commentsButton.setAttribute('aria-expanded', String(commentsOpen && Boolean(visibleClip)));
      commentsButton.setAttribute('aria-label', commentsOpen ? words.closeComments : words.openComments);
      setButtonLabel(commentsButton, String(visibleCommentCount));
    }
    const showComments = Boolean(commentsOpen && visibleClip);
    dialog.setAttribute?.('data-comments-open', showComments ? 'true' : 'false');
    if (commentsDrawer) {
      commentsDrawer.hidden = !showComments;
      commentsDrawer.setAttribute('aria-label', words.commentsHeading);
      const drawerState = !showComments ? 'closed'
        : commentsLoading ? 'loading'
          : commentsError ? 'error'
            : commentsLoaded && commentsItems.length === 0 ? 'empty'
              : commentsItems.length ? 'ready' : 'idle';
      commentsDrawer.setAttribute('data-state', drawerState);
    }
    if (commentsHeading) {
      commentsHeading.textContent = `${words.commentsHeading} (${visibleCommentCount})`;
    }
    if (commentsClose) {
      commentsClose.setAttribute('aria-label', words.closeComments);
    }
    if (commentLabel) commentLabel.textContent = words.commentPlaceholder;
    if (commentInput) commentInput.placeholder = words.commentPlaceholder;
    if (commentSend) {
      commentSend.disabled = !visibleClip || commentSending;
      commentSend.setAttribute('aria-busy', String(commentSending));
      const sendLabel = commentSending ? words.commentSending : words.commentSend;
      commentSend.setAttribute('aria-label', sendLabel);
      if (commentSendLabel && commentSendLabel !== commentSend) commentSendLabel.textContent = sendLabel;
      else commentSend.textContent = sendLabel;
    }
    if (replyBar) replyBar.hidden = !showComments || !replyTarget;
    if (replyLabel) replyLabel.textContent = replyTarget ? extra.replying.replace('{name}', replyTarget.name) : '';
    if (replyCancel) {
      replyCancel.textContent = extra.cancel;
      replyCancel.setAttribute('aria-label', extra.cancelReply);
    }
    const msgText = commentsLoading ? words.commentsLoading
      : commentsError === 'send' ? words.commentSendFailed
        : commentsError === 'delete' ? words.commentDeleteFailed
          : commentsError === 'reaction' ? extra.reactionFailed
            : commentsError === 'report' ? extra.reportFailed
              : commentsError ? words.commentsFailed
                : commentsNotice ? commentsNotice
                  : (commentsLoaded && commentsItems.length === 0 ? words.commentsEmpty : '');
    const showRetry = commentsError === 'load' && !commentsLoading;
    if (commentsRetry) {
      commentsRetry.textContent = words.retry;
      commentsRetry.hidden = !showRetry;
    }
    if (commentsFeedback) {
      commentsFeedback.hidden = !msgText && !showRetry;
    }
    if (commentsMore) {
      const moreWasFocused = document.activeElement === commentsMore;
      const shouldHideMore = commentsLoading ? !loadingMore : !commentsNextCursor;
      commentsMore.textContent = words.commentsLoadMore;
      commentsMore.hidden = shouldHideMore;
      // Keep the control focusable during a page fetch; loadComments ignores
      // duplicate clicks while loading.
      commentsMore.disabled = false;
      commentsMore.setAttribute('aria-disabled', String(commentsLoading));
      commentsMore.setAttribute('aria-busy', String(commentsLoading));
      if (shouldHideMore && moreWasFocused) {
        const target = commentInput && !commentInput.disabled ? commentInput : (commentsClose || commentsButton);
        target?.focus?.();
      }
    }
    if (commentsStatus) {
      commentsStatus.textContent = msgText;
      commentsStatus.classList?.toggle('info', commentsLoading || !commentsError);
      commentsStatus.setAttribute('data-tone', commentsError ? 'error' : 'info');
      commentsStatus.hidden = !msgText;
    }
  }

  function focusLost(trigger) {
    const active = document.activeElement;
    return !active || active === trigger || active === document.body || active === document.documentElement;
  }

  function reactionSummary(comment) {
    const reactions = Array.isArray(comment?.reactions) ? comment.reactions : [];
    const mine = reactions.find((reaction) => reaction?.mine) || null;
    let count = 0;
    for (const reaction of reactions) {
      const value = Number(reaction?.count);
      if (Number.isFinite(value) && value > 0) count += value;
    }
    return { reactions, mine, count };
  }

  function likeText(comment, words) {
    const extra = extraWords();
    const { reactions, mine, count } = reactionSummary(comment);
    const emoji = mine?.emoji || '👍';
    const label = mine ? `${emoji} ${reactionName(emoji, language())}` : words.like;
    return {
      text: label + (count ? ` · ${count}` : ''),
      title: reactions.map((reaction) => `${reactionName(reaction?.emoji || '👍', language())} ${Number(reaction?.count) || 0}`).join(', '),
      pressed: Boolean(mine),
      removing: Boolean(mine),
      emoji: mine?.emoji || '👍',
    };
  }

  function syncCommentLike(commentId) {
    const nodes = actionNodes.get(commentId);
    const comment = commentsItems.find((item) => item?.id === commentId);
    if (!nodes?.like || !comment) return;
    const view = likeText(comment, copy());
    nodes.like.textContent = view.text;
    if (view.title) nodes.like.title = view.title;
    else {
      nodes.like.title = '';
      nodes.like.removeAttribute?.('title');
    }
    nodes.like.setAttribute('aria-pressed', String(view.pressed));
    nodes.like.disabled = likeSaves.has(commentId);
  }

  function syncReplySelection(commentIds) {
    for (const id of new Set((commentIds || []).filter(Boolean))) {
      const replyBtn = actionNodes.get(id)?.reply;
      if (replyBtn) replyBtn.setAttribute('aria-pressed', String(replyTarget?.id === id));
    }
  }

  function removeDeletedCommentRow(commentId) {
    const item = rowNodes.get(commentId);
    rowNodes.delete(commentId);
    actionNodes.delete(commentId);
    if (item) {
      if (typeof item.remove === 'function') item.remove();
      const children = commentsList?.children;
      if (children) {
        const index = Array.prototype.indexOf.call(children, item);
        if (index >= 0) {
          if (typeof commentsList.replaceChildren === 'function') {
            commentsList.replaceChildren(...Array.from(children).filter((child) => child !== item));
          } else if (typeof children.splice === 'function') {
            children.splice(index, 1);
          }
        }
      }
    }
    for (const comment of commentsItems) {
      const row = rowNodes.get(comment.id);
      if (!row || comment.parentCommentId || !row.classList?.contains?.('is-reply')) continue;
      row.classList.remove('is-reply');
      row.querySelector?.('.shorts-comment-parent')?.remove?.();
    }
  }

  async function toggleCommentLike(commentId, trigger) {
    const clip = currentClip();
    const comment = commentsItems.find((item) => item?.id === commentId);
    if (!clip || !commentId || !comment || likeSaves.has(commentId) || !isActive()) return;
    const requestGen = generation();
    const wasFocused = Boolean(trigger && document.activeElement === trigger);
    const summary = likeText(comment, copy());
    const currentReactions = reactionSummary(comment).reactions;
    likeSaves.add(commentId);
    commentsError = '';
    commentsNotice = '';
    syncCommentLike(commentId);
    render();
    const sameCall = () => isActive() && requestGen === generation() && currentClip()?.id === clip.id;
    try {
      const result = await client.request(
        `/comments/${encodeURIComponent(commentId)}/reactions/${encodeURIComponent(summary.emoji)}`,
        { method: summary.removing ? 'DELETE' : 'PUT' },
      );
      if (!sameCall()) return;
      if (Array.isArray(result?.reactions)) {
        comment.reactions = result.reactions;
      } else if (summary.removing) {
        comment.reactions = currentReactions.filter((reaction) => !reaction?.mine);
      } else {
        const others = currentReactions.filter((reaction) => reaction?.emoji !== summary.emoji);
        comment.reactions = [...others, { emoji: summary.emoji, count: 1, mine: true }];
      }
    } catch (error) {
      if (sameCall()) {
        commentsError = 'reaction';
        onError?.(error);
      }
    } finally {
      if (requestGen === generation()) likeSaves.delete(commentId);
      if (sameCall()) {
        syncCommentLike(commentId);
        if (wasFocused) {
          const nextLike = actionNodes.get(commentId)?.like;
          const active = document.activeElement;
          if (!active || active === trigger || active === document.body || active === document.documentElement) {
            (nextLike || commentInput || commentsClose)?.focus?.();
          }
        }
        render();
      }
    }
  }

  function selectReplyTarget(comment, trigger) {
    if (!comment?.id || commentSending) return;
    const wasFocused = Boolean(trigger && document.activeElement === trigger);
    const activeName = comment?.author?.displayName || 'NexaChat';
    const previousId = replyTarget?.id || null;
    replyTarget = previousId === comment.id ? null : { id: comment.id, name: activeName };
    syncReplySelection([previousId, comment.id]);
    render();
    if (replyTarget) {
      commentInput?.focus?.();
    } else if (wasFocused) {
      actionNodes.get(comment.id)?.reply?.focus?.();
    }
  }

  function cancelReplyTarget() {
    const previousId = replyTarget?.id || null;
    replyTarget = null;
    syncReplySelection([previousId]);
    render();
    commentInput?.focus?.();
  }

  function reportClipComment(comment, trigger) {
    const clip = currentClip();
    if (!clip || !comment?.id || comment.mine || comment.deleted) return;
    const requestGen = generation();
    const sameCall = () => isActive() && requestGen === generation() && currentClip()?.id === clip.id;
    const fail = (error) => {
      if (error) onError?.(error);
      if (!sameCall()) return;
      commentsError = 'report';
      render();
    };
    if (typeof openReport !== 'function') {
      fail();
      return;
    }
    if (commentsError || commentsNotice) {
      commentsError = '';
      commentsNotice = '';
      render();
    }
    const onSent = () => {
      if (!sameCall()) return;
      commentsError = '';
      commentsNotice = extraWords().reportSent;
      render();
    };
    try {
      const result = openReport(comment.id, trigger, onSent);
      if (result && typeof result.then === 'function') result.catch(fail);
    } catch (error) {
      fail(error);
    }
  }

  async function confirmAndDeleteClipComment(commentId, trigger) {
    // Own-comment deletion is permanent, so confirm first exactly like feed comments.
    if (typeof confirmAction === 'function') {
      const words = copy();
      let decision;
      try {
        decision = confirmAction(words.confirmDeleteComment || words.deleteComment, trigger, {
          confirmLabel: words.deleteComment, tone: 'danger',
        });
        if (decision && typeof decision.then === 'function') decision = await decision;
      } catch {
        decision = false;
      }
      if (!decision) return;
    }
    await deleteClipComment(commentId, trigger);
  }

  async function deleteClipComment(commentId, trigger) {
    const clip = currentClip();
    if (!clip || !commentId || !isActive()) return;
    const requestGen = generation();
    const wasFocused = Boolean(trigger && document.activeElement === trigger);
    if (trigger) trigger.disabled = true;
    commentsError = '';
    commentsNotice = '';
    const sameCall = () => isActive() && requestGen === generation() && currentClip()?.id === clip.id;
    try {
      await client.request(`/comments/${encodeURIComponent(commentId)}`, { method: 'DELETE' });
      if (!sameCall()) return;
      const shouldRestoreFocus = Boolean(wasFocused && trigger && focusLost(trigger));
      confirmedComments.delete(commentId);
      deletedDuringLoad?.add(commentId);
      commentsItems = commentsItems
        .filter((c) => c.id !== commentId)
        .map((c) => (c.parentCommentId === commentId ? { ...c, parentCommentId: null, parentAuthorName: null } : c));
      if (replyTarget?.id === commentId) replyTarget = null;
      visibleCommentCount = Math.max(0, visibleCommentCount - 1);
      onCommentsChanged?.(clip.id, visibleCommentCount);
      removeDeletedCommentRow(commentId);
      if (shouldRestoreFocus) {
        if (commentInput && !commentInput.disabled) commentInput.focus?.();
        else commentsClose?.focus?.();
      }
    } catch (error) {
      if (trigger) trigger.disabled = false;
      if (sameCall()) {
        if (wasFocused && trigger && focusLost(trigger)) trigger.focus?.();
        commentsError = 'delete';
        onError?.(error);
      }
    } finally {
      if (requestGen === generation() && isActive()) render();
    }
  }

  function renderCommentsList() {
    if (!commentsList || typeof commentsList.replaceChildren !== 'function' || typeof document.createElement !== 'function') return;
    const words = copy();
    const extra = extraWords();
    actionNodes.clear();
    rowNodes.clear();
    commentsList.replaceChildren();
    for (const comment of commentsItems) {
      const item = document.createElement('article');
      item.className = 'shorts-comment-item' + (comment?.parentCommentId ? ' is-reply' : '');
      if (comment?.id) {
        item.dataset.commentId = comment.id;
        rowNodes.set(comment.id, item);
      }
      const avatarBox = document.createElement('span');
      avatarBox.className = 'shorts-comment-avatar';
      avatarBox.setAttribute('aria-hidden', 'true');
      const authorName = comment?.author?.displayName || 'NexaChat';
      renderAvatarInto(avatarBox, comment?.author || { displayName: authorName }, 'avatar-sm');

      const bubble = document.createElement('div');
      bubble.className = 'shorts-comment-bubble';
      if (comment?.parentCommentId) {
        const parentLabel = document.createElement('span');
        parentLabel.className = 'shorts-comment-parent';
        parentLabel.textContent = extra.quotePrefix + extra.replyTo.replace('{name}', comment.parentAuthorName || '…');
        bubble.append(parentLabel);
      }
      const strong = document.createElement('strong');
      strong.textContent = authorName;
      if (comment?.author?.id && typeof openAuthorProfile === 'function') {
        const authorTrigger = document.createElement('button');
        authorTrigger.type = 'button';
        authorTrigger.className = 'shorts-comment-author-btn';
        authorTrigger.setAttribute('aria-label', words.viewProfile.replace('{name}', authorName));
        authorTrigger.append(avatarBox, strong);
        authorTrigger.addEventListener('click', () => {
          void openAuthorProfile(comment.author.id, authorName, authorTrigger);
        });
        bubble.append(authorTrigger);
      } else {
        strong.className = 'shorts-comment-author-name';
        bubble.append(avatarBox, strong);
      }
      const p = document.createElement('p');
      p.className = 'shorts-comment-text';
      p.textContent = comment?.body || '';
      bubble.append(p);

      const footer = document.createElement('div');
      footer.className = 'shorts-comment-footer';
      const lang = language();
      const relativeTime = formatRelativeTime(comment?.createdAt, lang);
      if (relativeTime) {
        const fullTime = formatAbsoluteTime(comment.createdAt, lang);
        const time = document.createElement('time');
        time.className = 'shorts-comment-time';
        time.textContent = relativeTime;
        time.dateTime = comment.createdAt || '';
        time.setAttribute('datetime', comment.createdAt || '');
        if (fullTime) {
          time.title = fullTime;
          time.setAttribute('title', fullTime);
        }
        footer.append(time);
      }
      if (comment?.id) {
        const actions = document.createElement('div');
        actions.className = 'shorts-comment-actions';
        const likeView = likeText(comment, words);
        const likeBtn = document.createElement('button');
        likeBtn.type = 'button';
        likeBtn.className = 'shorts-comment-like';
        likeBtn.textContent = likeView.text;
        if (likeView.title) likeBtn.title = likeView.title;
        likeBtn.setAttribute('aria-pressed', String(likeView.pressed));
        likeBtn.disabled = likeSaves.has(comment.id);
        likeBtn.addEventListener('click', () => void toggleCommentLike(comment.id, likeBtn));
        const replyBtn = document.createElement('button');
        replyBtn.type = 'button';
        replyBtn.className = 'shorts-comment-reply';
        replyBtn.textContent = extra.reply;
        replyBtn.setAttribute('aria-pressed', String(replyTarget?.id === comment.id));
        replyBtn.setAttribute('aria-label', extra.replyTo.replace('{name}', authorName));
        replyBtn.addEventListener('click', () => selectReplyTarget(comment, replyBtn));
        actions.append(likeBtn, replyBtn);
        actionNodes.set(comment.id, { like: likeBtn, reply: replyBtn });
        if (!comment?.deleted) {
          if (comment?.mine) {
            const delBtn = document.createElement('button');
            delBtn.type = 'button';
            delBtn.className = 'shorts-comment-delete';
            delBtn.textContent = words.deleteComment;
            delBtn.addEventListener('click', () => void confirmAndDeleteClipComment(comment.id, delBtn));
            actions.append(delBtn);
          } else {
            const reportBtn = document.createElement('button');
            reportBtn.type = 'button';
            reportBtn.className = 'shorts-comment-report';
            reportBtn.textContent = extra.report;
            reportBtn.setAttribute('aria-label', extra.reportComment.replace('{name}', authorName));
            reportBtn.addEventListener('click', () => reportClipComment(comment, reportBtn));
            actions.append(reportBtn);
          }
        }
        footer.append(actions);
      }
      item.append(bubble, footer);
      commentsList.append(item);
    }
  }

  async function loadComments(reset = true, { restoreRetryFocus = false } = {}) {
    const clip = currentClip();
    if (!clip || !isActive() || (commentsLoading && !reset)) return;
    const seq = ++commentsRequestSeq;
    const deletedDuringRequest = new Set();
    deletedDuringLoad = deletedDuringRequest;
    commentsLoading = true;
    loadingMore = !reset;
    commentsError = '';
    commentsNotice = '';
    if (reset) {
      commentsItems = [];
      commentsNextCursor = null;
      commentsLoaded = false;
      commentsAutoLoadPaused = false;
      commentsAutoLoadObserver?.disconnect?.();
      replyTarget = null;
      renderCommentsList();
    }
    render();
    try {
      const qs = !reset && commentsNextCursor ? `&cursor=${encodeURIComponent(commentsNextCursor)}` : '';
      const page = await client.request(`/posts/${encodeURIComponent(clip.id)}/comments?limit=20${qs}`);
      if (!isActive() || seq !== commentsRequestSeq || currentClip()?.id !== clip.id) return;
      const incoming = (Array.isArray(page?.items) ? page.items : [])
        .filter((c) => !deletedDuringRequest.has(c?.id));
      const base = reset
        ? [...incoming]
        : commentsItems.concat(incoming.filter((c) => !commentsItems.some((cur) => cur.id === c.id)));
      if (reset) {
        for (const comment of confirmedComments.values()) {
          if (!base.some((cur) => cur.id === comment.id)) base.push(comment);
        }
      }
      commentsItems = base;
      for (const comment of incoming) confirmedComments.delete(comment.id);
      commentsNextCursor = page?.nextCursor || null;
      commentsLoaded = true;
      if (commentsItems.length > visibleCommentCount) visibleCommentCount = commentsItems.length;
    } catch (error) {
      if (!isActive() || seq !== commentsRequestSeq || currentClip()?.id !== clip.id) return;
      if (!reset) commentsAutoLoadPaused = true;
      commentsError = 'load';
      onError?.(error);
    } finally {
      if (seq === commentsRequestSeq) {
        deletedDuringLoad = null;
        commentsLoading = false;
        loadingMore = false;
        renderCommentsList();
        render();
        syncCommentsAutoLoadObserver();
        if (restoreRetryFocus && isActive() && currentClip()?.id === clip.id && focusLost(commentsRetry)) {
          if (commentsError === 'load' && commentsRetry && !commentsRetry.hidden) {
            commentsRetry.focus?.();
          } else {
            const firstBtn = commentsList?.querySelector?.('button') || null;
            const target = (commentInput && !commentInput.disabled ? commentInput : null)
              || firstBtn || commentsClose;
            target?.focus?.();
          }
        }
      }
    }
  }

  function resetCommentsState({ keepOpen = false } = {}) {
    commentsAutoLoadObserver?.disconnect?.();
    commentsAutoLoadPaused = false;
    commentsRequestSeq += 1;
    if (!keepOpen) commentsOpen = false;
    commentsItems = [];
    commentsNextCursor = null;
    commentsLoading = false;
    loadingMore = false;
    commentsLoaded = false;
    commentsError = '';
    commentsNotice = '';
    commentSending = false;
    replyTarget = null;
    pendingSend = null;
    confirmedComments.clear();
    deletedDuringLoad = null;
    likeSaves.clear();
    renderCommentsList();
  }

  commentsButton?.addEventListener('click', () => {
    if (!currentClip() || isPending() || !isActive()) return;
    commentsOpen = !commentsOpen;
    render();
    if (commentsOpen) {
      if (!commentsLoaded && !commentsLoading) {
        void loadComments(true);
      }
      commentInput?.focus?.();
    }
  });
  function closeCommentsDrawer() {
    commentsAutoLoadObserver?.disconnect?.();
    commentsOpen = false;
    replyTarget = null;
    commentsNotice = '';
    renderCommentsList();
    render();
    commentsButton?.focus?.();
  }
  commentsClose?.addEventListener('click', closeCommentsDrawer);
  commentsRetry?.addEventListener('click', () => {
    const hadFocus = document.activeElement === commentsRetry;
    void loadComments(true, { restoreRetryFocus: hadFocus });
  });
  commentsMore?.addEventListener('click', () => {
    commentsAutoLoadPaused = false;
    void loadComments(false);
  });
  replyCancel?.addEventListener('click', cancelReplyTarget);
  commentForm?.addEventListener('submit', async (event) => {
    event.preventDefault();
    const clip = currentClip();
    const submittedValue = commentInput?.value ?? '';
    const body = submittedValue.trim();
    if (!clip || !body || commentSending || !isActive()) return;
    const requestGen = generation();
    const pendingReply = replyTarget;
    const parentId = pendingReply?.id || null;
    const clientCommentId = pendingSend && pendingSend.body === body && pendingSend.parentId === parentId
      ? pendingSend.clientCommentId
      : createClientCommentId(window);
    pendingSend = { body, parentId, clientCommentId };
    commentSending = true;
    commentsError = '';
    commentsNotice = '';
    render();
    try {
      const created = await client.request(`/posts/${encodeURIComponent(clip.id)}/comments`, {
        method: 'POST',
        body: { body, clientCommentId, ...(pendingReply ? { parentCommentId: pendingReply.id } : {}) },
      });
      if (!isActive() || requestGen !== generation() || currentClip()?.id !== clip.id) return;
      if (pendingSend?.clientCommentId === clientCommentId) pendingSend = null;
      if (commentInput && commentInput.value === submittedValue) commentInput.value = '';
      if (created?.id && !commentsItems.some((c) => c.id === created.id)) {
        const createdComment = pendingReply && created.parentCommentId
          ? { ...created, parentAuthorName: created.parentAuthorName || pendingReply.name }
          : created;
        confirmedComments.set(created.id, createdComment);
        commentsItems = [...commentsItems, createdComment];
        visibleCommentCount = Math.max(visibleCommentCount + 1, commentsItems.length);
        onCommentsChanged?.(clip.id, visibleCommentCount);
      }
      if (replyTarget?.id === pendingReply?.id) replyTarget = null;
      commentsLoaded = true;
      renderCommentsList();
    } catch (error) {
      if (isActive() && requestGen === generation() && currentClip()?.id === clip.id) {
        commentsError = 'send';
        onError?.(error);
      }
    } finally {
      if (requestGen === generation() && isActive()) {
        commentSending = false;
        render();
      }
    }
  });
  function discardDraft() {
    commentSending = false;
    replyTarget = null;
    pendingSend = null;
    if (commentInput) commentInput.value = '';
  }

  function clear() {
    visibleCommentCount = 0;
    discardDraft();
    resetCommentsState();
  }

  function setClip(count) {
    visibleCommentCount = Number.isInteger(count) && count >= 0 ? count : 0;
    resetCommentsState({ keepOpen: commentsOpen });
    if (commentsOpen) void loadComments(true);
  }

  return {
    isOpen: () => commentsOpen,
    ownsTarget: target => target === commentInput || target === commentsDrawer,
    render: renderDrawer, translate: renderCommentsList, close: closeCommentsDrawer,
    clear, setClip, discardDraft,
  };
}
