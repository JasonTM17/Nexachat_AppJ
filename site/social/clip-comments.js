import { formatAbsoluteTime, formatRelativeTime } from './relative-time.js';

// Own the drawer, draft and paged comments. The viewer owns playback and clip identity.
export function createClipComments({
  byId, document, window, dialog, client, renderAvatarInto, setButtonLabel, onError, onCommentsChanged,
  language, copy, currentClip, generation, isActive, isPending, render, openAuthorProfile,
}) {
  const commentsButton = byId('shorts-comments');
  const commentsDrawer = byId('shorts-comments-drawer');
  const commentsClose = byId('shorts-comments-close');
  const commentsHeading = byId('shorts-comments-heading');
  const commentsStatus = byId('shorts-comments-status');
  const commentsRetry = byId('shorts-comments-retry');
  const commentsList = byId('shorts-comments-list');
  const commentsMore = byId('shorts-comments-more');
  const commentForm = byId('shorts-comment-form');
  const commentLabel = byId('shorts-comment-label');
  const commentInput = byId('shorts-comment-input');
  const commentSend = byId('shorts-comment-send');

  let visibleCommentCount = 0;
  let commentsOpen = false;
  let commentsItems = [];
  let commentsNextCursor = null;
  let commentsLoading = false;
  let commentsLoaded = false;
  let commentsError = '';
  let commentsRequestSeq = 0;
  let commentSending = false;

  function renderDrawer() {
    const visibleClip = currentClip();
    const pending = isPending();
    const words = copy();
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
      commentSend.textContent = commentSending ? words.commentSending : words.commentSend;
    }
    if (commentsRetry) {
      commentsRetry.textContent = words.retry;
      commentsRetry.hidden = !commentsError || commentsLoading;
    }
    if (commentsMore) {
      commentsMore.textContent = words.commentsLoadMore;
      commentsMore.hidden = !commentsNextCursor || commentsLoading;
    }
    if (commentsStatus) {
      const msgText = commentsLoading ? words.commentsLoading
        : commentsError === 'send' ? words.commentSendFailed
          : commentsError === 'delete' ? words.commentDeleteFailed
            : commentsError ? words.commentsFailed
              : (commentsLoaded && commentsItems.length === 0 ? words.commentsEmpty : '');
      commentsStatus.textContent = msgText;
      commentsStatus.classList?.toggle('info', commentsLoading || !commentsError);
      commentsStatus.hidden = !msgText;
    }
  }

  function focusLost(trigger) {
    const active = document.activeElement;
    return !active || active === trigger || active === document.body || active === document.documentElement;
  }

  async function deleteClipComment(commentId, trigger) {
    const clip = currentClip();
    if (!clip || !commentId || !isActive()) return;
    const requestGen = generation();
    const wasFocused = Boolean(trigger && document.activeElement === trigger);
    if (trigger) trigger.disabled = true;
    commentsError = '';
    const sameCall = () => isActive() && requestGen === generation() && currentClip()?.id === clip.id;
    try {
      await client.request(`/comments/${encodeURIComponent(commentId)}`, { method: 'DELETE' });
      if (!sameCall()) return;
      const shouldRestoreFocus = Boolean(wasFocused && trigger && focusLost(trigger));
      commentsItems = commentsItems.filter((c) => c.id !== commentId);
      visibleCommentCount = Math.max(0, visibleCommentCount - 1);
      onCommentsChanged?.(clip.id, visibleCommentCount);
      renderCommentsList();
      if (shouldRestoreFocus) {
        if (commentInput && !commentInput.disabled) commentInput.focus?.();
        else commentsClose?.focus?.();
      }
    } catch (error) {
      if (trigger) trigger.disabled = false;
      if (sameCall()) {
        if (wasFocused && trigger && focusLost(trigger)) trigger.focus?.();
        commentsError = 'delete';
        onError(error);
      }
    } finally {
      if (requestGen === generation() && isActive()) render();
    }
  }

  function renderCommentsList() {
    if (!commentsList || typeof commentsList.replaceChildren !== 'function' || typeof document.createElement !== 'function') return;
    const words = copy();
    commentsList.replaceChildren();
    for (const comment of commentsItems) {
      const item = document.createElement('article');
      item.className = 'shorts-comment-item';
      const avatarBox = document.createElement('span');
      avatarBox.className = 'shorts-comment-avatar';
      avatarBox.setAttribute('aria-hidden', 'true');
      const authorName = comment?.author?.displayName || 'NexaChat';
      renderAvatarInto(avatarBox, comment?.author || { displayName: authorName }, 'avatar-sm');
      const bodyWrap = document.createElement('div');
      bodyWrap.className = 'shorts-comment-body';
      const metaRow = document.createElement('div');
      metaRow.className = 'shorts-comment-meta';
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
        metaRow.append(authorTrigger);
      } else {
        metaRow.append(strong);
      }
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
          time.setAttribute('aria-label', fullTime);
        }
        metaRow.append(time);
      }
      if (comment?.mine && comment?.id) {
        const delBtn = document.createElement('button');
        delBtn.type = 'button';
        delBtn.className = 'shorts-comment-delete';
        delBtn.textContent = words.deleteComment;
        delBtn.addEventListener('click', () => void deleteClipComment(comment.id, delBtn));
        metaRow.append(delBtn);
      }
      const p = document.createElement('p');
      p.className = 'shorts-comment-text';
      p.textContent = comment?.body || '';
      bodyWrap.append(metaRow, p);
      if (comment?.author?.id && typeof openAuthorProfile === 'function') {
        item.append(bodyWrap);
      } else {
        item.append(avatarBox, bodyWrap);
      }
      commentsList.append(item);
    }
  }

  async function loadComments(reset = true) {
    const clip = currentClip();
    if (!clip || !isActive() || (commentsLoading && !reset)) return;
    const seq = ++commentsRequestSeq;
    commentsLoading = true;
    commentsError = '';
    if (reset) {
      commentsItems = [];
      commentsNextCursor = null;
      commentsLoaded = false;
      renderCommentsList();
    }
    render();
    try {
      const qs = !reset && commentsNextCursor ? `&cursor=${encodeURIComponent(commentsNextCursor)}` : '';
      const page = await client.request(`/posts/${encodeURIComponent(clip.id)}/comments?limit=20${qs}`);
      if (!isActive() || seq !== commentsRequestSeq || currentClip()?.id !== clip.id) return;
      const incoming = Array.isArray(page?.items) ? page.items : [];
      commentsItems = reset ? incoming : commentsItems.concat(incoming.filter((c) => !commentsItems.some((cur) => cur.id === c.id)));
      commentsNextCursor = page?.nextCursor || null;
      commentsLoaded = true;
    } catch (error) {
      if (!isActive() || seq !== commentsRequestSeq || currentClip()?.id !== clip.id) return;
      commentsError = 'load';
      onError(error);
    } finally {
      if (seq === commentsRequestSeq) {
        commentsLoading = false;
        renderCommentsList();
        render();
      }
    }
  }

  function resetCommentsState({ keepOpen = false } = {}) {
    commentsRequestSeq += 1;
    if (!keepOpen) commentsOpen = false;
    commentsItems = [];
    commentsNextCursor = null;
    commentsLoading = false;
    commentsLoaded = false;
    commentsError = '';
    commentSending = false;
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
    commentsOpen = false;
    render();
    commentsButton?.focus?.();
  }
  commentsClose?.addEventListener('click', closeCommentsDrawer);
  commentsRetry?.addEventListener('click', () => void loadComments(true));
  commentsMore?.addEventListener('click', () => void loadComments(false));
  commentForm?.addEventListener('submit', async (event) => {
    event.preventDefault();
    const clip = currentClip();
    const submittedValue = commentInput?.value ?? '';
    const body = submittedValue.trim();
    if (!clip || !body || commentSending || !isActive()) return;
    const requestGen = generation();
    commentSending = true;
    commentsError = '';
    render();
    try {
      const clientCommentId = window.crypto?.randomUUID?.() || `${Date.now()}-${Math.random()}`;
      const created = await client.request(`/posts/${encodeURIComponent(clip.id)}/comments`, {
        method: 'POST',
        body: { body, clientCommentId },
      });
      if (!isActive() || requestGen !== generation() || currentClip()?.id !== clip.id) return;
      if (commentInput && commentInput.value === submittedValue) commentInput.value = '';
      if (created?.id && !commentsItems.some((c) => c.id === created.id)) {
        commentsItems = [...commentsItems, created];
        visibleCommentCount = Math.max(visibleCommentCount + 1, commentsItems.length);
        onCommentsChanged?.(clip.id, visibleCommentCount);
      }
      commentsLoaded = true;
      renderCommentsList();
    } catch (error) {
      if (isActive() && requestGen === generation() && currentClip()?.id === clip.id) {
        commentsError = 'send';
        onError(error);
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
