import { SocialSessionError } from '../social-client.js';
import { safeAvatarFilePath } from '../social-media.js';
import { displayName } from './media.js';

const HEART = '❤️';
const REACTION_TONE = Object.freeze({
  '👍': 'like',
  [HEART]: 'love',
  '😂': 'haha',
  '😮': 'wow',
  '😢': 'sad',
  '🙏': 'thanks',
});

export function buildOptimisticReactions(reactions, emoji, remove) {
  const next = [];
  let matchedTarget = false;
  for (const item of reactions || []) {
    if (!item || !item.emoji) continue;
    let count = Number(item.count || 0);
    let mine = Boolean(item.mine);
    if (remove) {
      if (item.emoji === emoji) {
        if (mine) count = Math.max(0, count - 1);
        mine = false;
        matchedTarget = true;
      }
    } else if (item.emoji === emoji) {
      if (!mine) count += 1;
      mine = true;
      matchedTarget = true;
    } else if (mine) {
      count = Math.max(0, count - 1);
      mine = false;
    }
    if (count > 0) {
      next.push({ ...item, count, mine });
    }
  }
  if (!remove && !matchedTarget) {
    next.push({ emoji, count: 1, mine: true });
  }
  return next;
}

export function createPostReactions({
  client, session, els, ui, cards, media, pruneMedia, isRefreshing,
}) {
  const { el, t, setStatus } = ui;
  const { findPost, findCardForPost, syncPostCard, setCardStatus, handleCardError } = cards;
  const { createAvatarNode } = media;
  let reactionPeople = null;
  // Feed cards, double-tapped photos and the short-video viewer write the same per-post choice.
  const reactionWrites = new Map();
  const reactionsDuringRefresh = new Map();

  function clear() {
    reactionWrites.clear();
    reactionsDuringRefresh.clear();
    closeReactionPeople();
  }

  function translate() {
    if (reactionPeople) {
      els.peopleTitle.textContent = t('reactionPeople', { emoji: reactionPeople.emoji });
      els.peopleMore.textContent = t(els.peopleStatus.dataset.statusKey === 'reactionPeopleError' ? 'retry' : 'loadMore');
    }
  }

  function syncPills(reactionBar, article, post) {
    const countedReactions = (post.reactions || []).filter((r) => r.count > 0);
    const existingPills = new Map();
    for (const pill of Array.from(reactionBar.children)) {
      if (pill.dataset && pill.dataset.emoji) {
        existingPills.set(pill.dataset.emoji, pill);
      }
    }
    const wantedEmojis = new Set(countedReactions.map((r) => r.emoji));
    for (const [emoji, pill] of existingPills) {
      if (!wantedEmojis.has(emoji)) {
        pill.remove();
        existingPills.delete(emoji);
      }
    }
    let cursorPill = reactionBar.firstElementChild;
    for (const reaction of countedReactions) {
      let pill = existingPills.get(reaction.emoji);
      if (!pill) {
        pill = el('button', 'reaction-pill');
        pill.type = 'button';
        pill.dataset.emoji = reaction.emoji;
        const emojiVal = reaction.emoji;
        pill.addEventListener('click', () => openReactionPeople(article._post.id, emojiVal, pill));
      }
      const reactionText = `${reaction.emoji} ${reaction.count}`;
      pill.textContent = reactionText;
      pill.classList.toggle('active', Boolean(reaction.mine));
      const tone = reaction.mine ? (REACTION_TONE[reaction.emoji] || '') : '';
      if (tone) {
        pill.dataset.reactionTone = tone;
      } else {
        pill.dataset.reactionTone = '';
        pill.removeAttribute?.('data-reaction-tone');
      }
      pill.setAttribute('aria-haspopup', 'dialog');
      const reactionAction = t('reactionPeople', { emoji: reaction.emoji });
      pill.setAttribute('aria-label', `${reactionText}, ${reactionAction}`);
      pill.disabled = false;
      if (pill !== cursorPill) {
        reactionBar.insertBefore(pill, cursorPill);
      } else {
        cursorPill = cursorPill.nextElementSibling;
      }
    }
  }

  function heartOnPhoto(post) {
    if (!session.signedIn() || reactionWrites.has(post.id)) return false;
    if (!post.reactions?.some(item => item.emoji === HEART && item.mine)) {
      void toggleReaction(post, HEART);
    }
    return true;
  }

  function openReactionPeople(postId, emoji, trigger) {
    if (!session.signedIn() || !els.peopleDialog) return;
    reactionPeople = { postId, emoji, trigger, avatars: new Set(), cursor: null, loading: false };
    els.peopleTitle.textContent = t('reactionPeople', { emoji });
    els.peopleList.replaceChildren();
    els.peopleList.scrollTop = 0;
    els.peopleMore.hidden = true;
    if (typeof els.peopleDialog.showModal === 'function') {
      els.peopleDialog.showModal();
    } else {
      els.peopleDialog.setAttribute('open', '');
    }
    els.peopleClose.focus();
    void loadReactionPeople();
  }

  function closeReactionPeople() {
    if (!reactionPeople) return;
    const { trigger } = reactionPeople;
    reactionPeople = null;
    if (els.peopleDialog.open && typeof els.peopleDialog.close === 'function') {
      els.peopleDialog.close();
    } else {
      els.peopleDialog.removeAttribute('open');
    }
    els.peopleList.replaceChildren();
    if (trigger.isConnected) trigger.focus();
    pruneMedia();
  }

  async function loadReactionPeople() {
    const target = reactionPeople;
    if (!target || target.loading || !session.signedIn()) return;
    const epoch = session.epoch();
    const doc = els.peopleMore?.ownerDocument || null;
    target.loading = true;
    els.peopleMore.disabled = false;
    els.peopleMore.setAttribute('aria-disabled', 'true');
    els.peopleMore.setAttribute('aria-busy', 'true');
    setStatus(els.peopleStatus, 'loading', true);
    const query = new URLSearchParams({ limit: '20' });
    if (target.cursor) query.set('cursor', target.cursor);
    const path = `/posts/${encodeURIComponent(target.postId)}/reactions/${encodeURIComponent(target.emoji)}`;
    try {
      const page = await client.request(`${path}?${query}`);
      if (epoch !== session.epoch() || target !== reactionPeople || !session.signedIn()) return;
      for (const person of page.items) {
        const row = el('li', 'reaction-person');
        const avatar = safeAvatarFilePath(person.avatarUrl);
        if (avatar) target.avatars.add(avatar);
        row.append(createAvatarNode(person, 'avatar-sm'), el('span', '', displayName(person)));
        els.peopleList.append(row);
      }
      target.cursor = page.nextCursor;
      setStatus(els.peopleStatus, els.peopleList.children.length ? '' : 'reactionPeopleEmpty', true);
      els.peopleMore.textContent = t('loadMore');
      const moreWasFocused = Boolean(doc && doc.activeElement === els.peopleMore);
      els.peopleMore.hidden = !target.cursor;
      if (els.peopleMore.hidden && moreWasFocused) {
        els.peopleClose?.focus?.();
      }
    } catch (error) {
      if (epoch !== session.epoch() || target !== reactionPeople) return;
      if (error instanceof SocialSessionError) {
        session.expire();
        return;
      }
      if ([403, 404].includes(error.status)) {
        els.peopleList.replaceChildren();
        target.cursor = null;
      }
      setStatus(els.peopleStatus, 'reactionPeopleError');
      els.peopleMore.textContent = t('retry');
      els.peopleMore.hidden = false;
    } finally {
      if (target === reactionPeople) {
        target.loading = false;
        els.peopleMore.disabled = false;
        els.peopleMore.setAttribute('aria-disabled', 'false');
        els.peopleMore.setAttribute('aria-busy', 'false');
      }
    }
  }

  function syncFeedReactions(postId, reactions) {
    if (isRefreshing()) reactionsDuringRefresh.set(postId, reactions);
    const card = findCardForPost(postId);
    const target = findPost(postId) || (card?._post?.id === postId ? card._post : null);
    if (!target) return;
    target.reactions = reactions;
    if (card) syncPostCard(card, target);
  }

  async function toggleReaction(post, emoji) {
    if (!session.signedIn() || reactionWrites.has(post.id)) return;
    const epoch = session.epoch();
    const token = Symbol();
    reactionWrites.set(post.id, token);
    findCardForPost(post.id)?._picker.close();
    const targetPost = findPost(post.id) || post;
    const existing = (targetPost.reactions || []).find((r) => r.emoji === emoji);
    const active = Boolean(existing && existing.mine);
    const previousReactions = (targetPost.reactions || []).map((r) => ({ ...r }));
    const optimisticReactions = buildOptimisticReactions(targetPost.reactions, emoji, active);
    setCardStatus(post.id, '');
    syncFeedReactions(post.id, optimisticReactions);
    try {
      const result = await client.request(`/posts/${encodeURIComponent(post.id)}/reactions/${encodeURIComponent(emoji)}`, {
        method: active ? 'DELETE' : 'PUT',
      });
      if (epoch === session.epoch() && session.signedIn()) {
        setCardStatus(post.id, '');
        syncFeedReactions(post.id, result.reactions || []);
      }
    } catch (error) {
      if (epoch === session.epoch()) {
        if (session.signedIn()) {
          syncFeedReactions(post.id, previousReactions);
        }
        await handleCardError(error, 'reactionFailed', post.id);
        const card = findCardForPost(post.id);
        if (card && session.signedIn()) {
          syncPostCard(card, card._post || targetPost);
        }
      }
    } finally {
      if (reactionWrites.get(post.id) === token) reactionWrites.delete(post.id);
    }
  }

  els.peopleClose?.addEventListener('click', closeReactionPeople);
  els.peopleMore?.addEventListener('click', () => void loadReactionPeople());
  els.peopleDialog?.addEventListener('keydown', (event) => {
    if (event.key === 'Escape' && typeof els.peopleDialog.showModal !== 'function') {
      event.preventDefault();
      closeReactionPeople();
    }
  });
  els.peopleDialog?.addEventListener('close', () => {
    if (!els.peopleDialog.open) closeReactionPeople();
  });

  return {
    clear, translate, syncPills, heartOnPhoto,
    // Shared with the short-video viewer to serialize writes per post.
    writes: reactionWrites,
    avatarPaths: () => reactionPeople?.avatars || [],
    closeIfMissing(visibleIds) {
      if (reactionPeople && !visibleIds.has(reactionPeople.postId)) closeReactionPeople();
    },
    clearRefresh: () => reactionsDuringRefresh.clear(),
    restoreDuringRefresh(post) {
      if (reactionsDuringRefresh.has(post.id)) post.reactions = reactionsDuringRefresh.get(post.id);
    },
    sync: syncFeedReactions,
    toggle: toggleReaction,
  };
}
