import { displayName, postImageList } from './media.js';
import { shortVideo } from '../short-video-meta.js';
import { formatAbsoluteTime, formatRelativeTime } from '../relative-time.js';

export function renderProfileContent({
  els, ui, tab, items, loading, failed, nextCursor, shortsEnabled, openShort, openPost,
}) {
  if (!els.authorProfilePosts || !els.authorProfileShorts) return;
  const { el, t, setStatus, createSvgIcon } = ui;
  const lang = typeof ui.language === 'function' ? ui.language() : (t('locale') === 'en-US' ? 'en' : 'vi');
  const isShorts = shortsEnabled && tab === 'shorts';
  const visibleItems = shortsEnabled
    ? items
    : items.filter((post) => !shortVideo(post));
  els.authorProfilePosts.hidden = isShorts;
  els.authorProfileShorts.hidden = !isShorts;
  if (isShorts) {
    els.authorProfilePosts.replaceChildren();
    const tiles = [];
    for (const post of visibleItems) {
      const tile = el('button', 'author-short-tile');
      tile.type = 'button';
      const durMs = Number(post.video?.durationMs || 0);
      const secs = durMs > 0 ? Math.max(1, Math.round(durMs / 1000)) : 0;
      const badgeText = secs ? `${Math.floor(secs / 60)}:${String(secs % 60).padStart(2, '0')}` : t('profileTabShorts');
      tile.append(el('span', 'author-short-tile-badge', badgeText));
      const playChip = el('span', 'author-short-tile-play');
      playChip.setAttribute('aria-hidden', 'true');
      const playIcon = createSvgIcon('M8 5.14v13.72a1 1 0 0 0 1.52.85l10.6-6.86a1 1 0 0 0 0-1.7L9.52 4.29A1 1 0 0 0 8 5.14Z', 'author-short-play-icon');
      if (playIcon) playChip.append(playIcon);
      else playChip.textContent = '▶';
      tile.append(playChip);
      tile.append(el('span', 'author-short-tile-caption', post.body || displayName(post.author)));
      tile.addEventListener('click', () => openShort(post.id));
      tiles.push(tile);
    }
    els.authorProfileShorts.replaceChildren(...tiles);
  } else {
    els.authorProfileShorts.replaceChildren();
    const cards = [];
    for (const post of visibleItems) {
      const itemBtn = el('button', 'author-post-card');
      itemBtn.type = 'button';
      const head = el('div', 'author-post-card-head');
      const kindBadge = el('span', 'author-post-type-chip');
      let typeLabel = t('profilePostBadge');
      let typeIconPath = 'M4 6h16v2H4zm0 5h16v2H4zm0 5h10v2H4z';
      if (shortVideo(post)) {
        typeLabel = t('profileTabShorts');
        typeIconPath = 'M17 10.5V7c0-.55-.45-1-1-1H4c-.55 0-1 .45-1 1v10c0 .55.45 1 1 1h12c.55 0 1-.45 1-1v-3.5l4 4v-11l-4 4z';
      } else if (post.video?.url) {
        typeLabel = t('filterVideos');
        typeIconPath = 'M17 10.5V7c0-.55-.45-1-1-1H4c-.55 0-1 .45-1 1v10c0 .55.45 1 1 1h12c.55 0 1-.45 1-1v-3.5l4 4v-11l-4 4z';
      } else if (postImageList(post).length) {
        typeLabel = t('filterPhotos');
        typeIconPath = 'M21 19V5c0-1.1-.9-2-2-2H5c-1.1 0-2 .9-2 2v14c0 1.1.9 2 2 2h14c1.1 0 2-.9 2-2zM8.5 13.5l2.5 3.01L14.5 12l4.5 6H5l3.5-4.5z';
      }
      const kindIcon = createSvgIcon(typeIconPath, 'author-post-chip-icon');
      if (kindIcon) kindBadge.append(kindIcon);
      kindBadge.append(el('span', '', typeLabel));
      const timeLabel = formatRelativeTime(post.createdAt, lang);
      const fullTime = formatAbsoluteTime(post.createdAt, lang);
      const timeEl = el('time', 'author-post-card-time', timeLabel);
      if (post.createdAt) {
        timeEl.dateTime = post.createdAt;
        timeEl.setAttribute('datetime', post.createdAt);
      }
      if (fullTime) {
        timeEl.title = fullTime;
        timeEl.setAttribute('title', fullTime);
      }
      head.append(kindBadge, timeEl);
      if (fullTime) head.append(el('span', 'sr-only', fullTime));
      itemBtn.append(head);
      if (post.body) {
        itemBtn.append(el('p', 'author-post-card-body', post.body));
      }
      const totalReactions = Array.isArray(post.reactions)
        ? post.reactions.reduce((sum, r) => sum + Number(r.count || 0), 0)
        : 0;
      const commentCount = Number(post.commentCount || 0);
      const foot = el('div', 'author-post-card-foot');
      const likeChip = el('span', 'author-post-metric');
      likeChip.setAttribute('aria-label', t('postLikesCount', { count: totalReactions }));
      const heartSvg = createSvgIcon('M12 21.35l-1.45-1.32C5.4 15.36 2 12.28 2 8.5 2 5.42 4.42 3 7.5 3c1.74 0 3.41.81 4.5 2.09C13.09 3.81 14.76 3 16.5 3 19.58 3 22 5.42 22 8.5c0 3.78-3.4 6.86-8.55 11.54L12 21.35z', 'author-post-metric-icon');
      if (heartSvg) likeChip.append(heartSvg);
      likeChip.append(el('span', '', String(totalReactions)));
      const commentChip = el('span', 'author-post-metric');
      commentChip.setAttribute('aria-label', t('postCommentsCount', { count: commentCount }));
      const commentSvg = createSvgIcon('M21 6h-2v9H6v2c0 .55.45 1 1 1h11l4 4V7c0-.55-.45-1-1-1zm-4 6V3c0-.55-.45-1-1-1H3c-.55 0-1 .45-1 1v14l4-4h10c.55 0 1-.45 1-1z', 'author-post-metric-icon');
      if (commentSvg) commentChip.append(commentSvg);
      commentChip.append(el('span', '', String(commentCount)));
      foot.append(likeChip, commentChip);
      itemBtn.append(foot);
      itemBtn.addEventListener('click', () => openPost(post));
      cards.push(itemBtn);
    }
    els.authorProfilePosts.replaceChildren(...cards);
  }
  if (els.authorProfileContentStatus) {
    if (loading) {
      setStatus(els.authorProfileContentStatus, 'loading', true);
    } else if (failed) {
      setStatus(els.authorProfileContentStatus, 'profileContentError');
    } else if (!visibleItems.length) {
      setStatus(els.authorProfileContentStatus, isShorts ? 'profileShortsEmpty' : 'profilePostsEmpty', true);
    } else {
      setStatus(els.authorProfileContentStatus, '');
    }
  }
  if (els.authorProfileMore) {
    const doc = els.authorProfileMore.ownerDocument || null;
    const moreWasFocused = Boolean(doc && doc.activeElement === els.authorProfileMore);
    const keepVisibleWhileLoading = loading && (moreWasFocused || !els.authorProfileMore.hidden);
    const shouldHide = !failed && !nextCursor && !keepVisibleWhileLoading;
    els.authorProfileMore.textContent = t(failed ? 'retry' : 'loadMore');
    els.authorProfileMore.hidden = shouldHide;
    els.authorProfileMore.disabled = false;
    els.authorProfileMore.setAttribute('aria-disabled', String(Boolean(loading)));
    els.authorProfileMore.setAttribute('aria-busy', String(Boolean(loading)));
    if (shouldHide && moreWasFocused) {
      const container = isShorts ? els.authorProfileShorts : els.authorProfilePosts;
      const target = container?.querySelector?.('button') || els.authorDialogClose || null;
      target?.focus?.();
    }
  }
}
