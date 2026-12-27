import { SocialSessionError } from '../social-client.js';
import { shortVideo } from '../short-video-meta.js';
import { displayName } from './media.js';
import { renderProfileContent } from './profile-content.js';
import { createProfilePhotoViewer } from './profile-photo-viewer.js';

// Dialog generations, pending requests and follow state belong to this viewer.
export function createAuthorDialog({
  document, client, els, session, ui, viewer, createAvatarNode, setCover, shorts, shortsEnabled: isShortsEnabled,
  openPost, applyAuthorFilter, message, membershipChanged, contactAliasChanged, refreshFollowing, loadFullPhoto,
}) {
  const { el, t, actionButton, setStatus } = ui;
  let authorDialogReturnFocus = null;
  let authorDialogProfile = null;
  let authorDialogSeq = 0;
  let authorRequest;
  let authorContact = null;
  let authorAliasSeq = 0;
  let authorAliasSaving = false;
  let authorAliasNotice = '';
  let authorProfileFailure = null;

  function authorRequestSignal() {
    const signals = [authorRequest?.signal, globalThis.AbortSignal?.timeout?.(12000)].filter(Boolean);
    return globalThis.AbortSignal?.any?.(signals) ?? signals[0];
  }
  const authorFollowCache = new Map();
  let authorNavStack = [];
  let authorDialogViewMode = 'main';
  let authorProfileTab = 'posts';
  let authorContentItems = [];
  let authorContentNextCursor = null;
  let authorContentSeq = 0;
  let authorContentLoading = false;
  let authorContentFailed = false;
  let authorConnectionsItems = [];
  let authorConnectionsNextCursor = null;
  let authorConnectionsSeq = 0;
  let authorConnectionsListGen = 0;
  const authorConnectionsInFlight = new Set();
  let authorConnectionsLoading = false;
  let authorAutoLoadObserver = null;
  let authorConnectionsAutoLoadObserver = null;
  const authorObserverCtor = () => document?.defaultView?.IntersectionObserver || globalThis.IntersectionObserver;

  function syncAuthorAutoLoadObservers() {
    const Observer = authorObserverCtor();
    const dialogOpen = Boolean(els.authorDialog && (els.authorDialog.open || els.authorDialog.hasAttribute?.('open')));
    if (typeof Observer !== 'function' || !dialogOpen || !viewer()) {
      authorAutoLoadObserver?.disconnect?.();
      authorConnectionsAutoLoadObserver?.disconnect?.();
      return;
    }
    const contentSentinel = els.authorProfileMore;
    if (contentSentinel && authorDialogViewMode === 'main' && authorDialogProfile?.userId && authorContentNextCursor && !authorContentFailed) {
      if (!authorAutoLoadObserver) {
        authorAutoLoadObserver = new Observer((entries) => {
          if (!Array.isArray(entries) || !entries.some((entry) => entry?.isIntersecting)) return;
          const isOpen = Boolean(els.authorDialog && (els.authorDialog.open || els.authorDialog.hasAttribute?.('open')));
          if (!isOpen || authorDialogViewMode !== 'main' || !authorDialogProfile?.userId || authorContentLoading || authorContentFailed || !authorContentNextCursor) return;
          void loadAuthorProfileContent(authorDialogProfile.userId, authorProfileTab, false);
        }, { root: els.authorDialog, rootMargin: '200px 0px', threshold: 0 });
      }
      authorAutoLoadObserver.unobserve?.(contentSentinel);
      authorAutoLoadObserver.observe?.(contentSentinel);
    } else {
      authorAutoLoadObserver?.disconnect?.();
    }
    const connSentinel = els.authorConnectionsMore;
    if (connSentinel && authorDialogViewMode !== 'main' && authorDialogProfile?.userId && authorConnectionsNextCursor && !authorConnectionsLoading) {
      if (!authorConnectionsAutoLoadObserver) {
        authorConnectionsAutoLoadObserver = new Observer((entries) => {
          if (!Array.isArray(entries) || !entries.some((entry) => entry?.isIntersecting)) return;
          const isOpen = Boolean(els.authorDialog && (els.authorDialog.open || els.authorDialog.hasAttribute?.('open')));
          if (!isOpen || authorDialogViewMode === 'main' || !authorDialogProfile?.userId || authorConnectionsLoading || !authorConnectionsNextCursor) return;
          void loadAuthorConnections(authorDialogViewMode, false);
        }, { root: els.authorDialog, rootMargin: '200px 0px', threshold: 0 });
      }
      authorConnectionsAutoLoadObserver.unobserve?.(connSentinel);
      authorConnectionsAutoLoadObserver.observe?.(connSentinel);
    } else {
      authorConnectionsAutoLoadObserver?.disconnect?.();
    }
  }
  const photoViewer = createProfilePhotoViewer({
    document,
    language: () => (document?.documentElement?.lang === 'en' ? 'en' : 'vi'),
    loadFullPhoto: typeof loadFullPhoto === 'function' ? loadFullPhoto : undefined,
  });

  function setAuthorActionButtonLabel(button, labelText) {
    if (!button) return;
    const span = button.querySelector?.('.author-action-label');
    if (span) {
      span.textContent = labelText;
    } else {
      button.textContent = labelText;
    }
  }

  function setAuthorActionIcon(button, pathD) {
    const path = button?.querySelector?.('path');
    if (path && typeof path.setAttribute === 'function') {
      path.setAttribute('d', pathD);
    }
  }

  const PERSON_ADD_ICON_D = 'M16 21v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2M9 11a4 4 0 1 0 0-8 4 4 0 0 0 0 8zM19 8v6M22 11h-6';
  const PERSON_CHECK_ICON_D = 'M16 21v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2M9 11a4 4 0 1 0 0-8 4 4 0 0 0 0 8zM16 11l2 2 4-4';
  const PERSON_CLOCK_ICON_D = 'M16 21v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2M9 11a4 4 0 1 0 0-8 4 4 0 0 0 0 8zM19 8v3l2 1.5';

  function setAuthorDialogView(mode) {
    authorDialogViewMode = mode;
    if (els.authorProfileMainView) els.authorProfileMainView.hidden = mode !== 'main';
    if (els.authorConnectionsView) els.authorConnectionsView.hidden = mode === 'main';
    if (els.authorDialogBack) {
      const nextHidden = mode === 'main' && authorNavStack.length === 0;
      const losingFocus = nextHidden && !els.authorDialogBack.hidden
        && document?.activeElement === els.authorDialogBack;
      els.authorDialogBack.hidden = nextHidden;
      if (losingFocus) {
        const target = els.authorStatFollowersBtn && !els.authorStatFollowersBtn.hidden
          ? els.authorStatFollowersBtn
          : els.authorDialogClose;
        target?.focus?.();
      }
    }
    if (els.authorDialogBarTitle) {
      els.authorDialogBarTitle.textContent = mode === 'followers'
        ? t('followersLabel')
        : mode === 'following'
          ? t('followingLabel')
          : (authorDialogProfile ? displayName(authorDialogProfile) : t('authorPageTitle'));
    }
  }

  function renderAuthorAliasForm() {
    const form = els.authorDialogAliasForm;
    if (!form) return;
    const profile = authorDialogProfile;
    const isSelf = !profile?.userId || profile.userId === viewer()?.id || profile.friendshipStatus === 'SELF';
    const visible = Boolean(!isSelf && authorContact && authorContact.contactUserId === profile.userId);
    form.hidden = !visible;
    if (!visible) {
      if (els.authorDialogAliasInput) els.authorDialogAliasInput.value = '';
      setStatus(els.authorDialogAliasStatus, '');
      return;
    }
    const input = els.authorDialogAliasInput;
    const alias = typeof authorContact.aliasName === 'string' ? authorContact.aliasName : '';
    if (input && document?.activeElement !== input && input.value !== alias) {
      input.value = alias;
    }
    if (input) {
      input.placeholder = t('contactAliasPlaceholder');
      input.disabled = authorAliasSaving;
    }
    if (els.authorDialogAliasSave) {
      els.authorDialogAliasSave.disabled = authorAliasSaving;
      els.authorDialogAliasSave.textContent = authorAliasSaving
        ? t('contactAliasSaving') : t('contactAliasSave');
    }
    if (els.authorDialogAliasStatus) {
      if (authorAliasNotice) {
        els.authorDialogAliasStatus.textContent = t(authorAliasNotice);
        els.authorDialogAliasStatus.dataset.state = authorAliasNotice === 'contactAliasSaved' ? 'ok' : 'error';
      } else {
        els.authorDialogAliasStatus.textContent = '';
        delete els.authorDialogAliasStatus.dataset.state;
      }
    }
  }

  async function loadAuthorContact(authorId, epoch, seq) {
    if (!authorId || typeof client.listChatContacts !== 'function') return;
    const aliasSeq = ++authorAliasSeq;
    try {
      const contacts = await client.listChatContacts();
      if (epoch !== session.epoch() || seq !== authorDialogSeq || aliasSeq !== authorAliasSeq
          || authorDialogProfile?.userId !== authorId || !viewer()) return;
      const list = Array.isArray(contacts) ? contacts : (contacts?.items || []);
      authorContact = list.find(contact => contact
        && (contact.contactUserId === authorId || contact.userId === authorId)) || null;
      renderAuthorAliasForm();
    } catch {
      // A profile without a loaded address-book entry simply hides the alias form.
    }
  }

  async function saveAuthorAlias() {
    const profile = authorDialogProfile;
    const targetUserId = profile?.userId;
    if (!profile || !targetUserId || !authorContact || authorContact.contactUserId !== targetUserId
        || authorAliasSaving || targetUserId === viewer()?.id) return;
    if (typeof client.updateChatContactAlias !== 'function') return;
    const raw = String(els.authorDialogAliasInput?.value || '').trim();
    if (raw.length > 60) {
      authorAliasNotice = 'contactAliasFailed';
      renderAuthorAliasForm();
      return;
    }
    const epoch = session.epoch();
    const seq = authorDialogSeq;
    authorAliasSaving = true;
    authorAliasNotice = '';
    renderAuthorAliasForm();
    try {
      const saved = await client.updateChatContactAlias(targetUserId, raw ? raw : null);
      if (epoch !== session.epoch() || seq !== authorDialogSeq || !viewer()) return;
      const savedAlias = typeof saved?.aliasName === 'string' && saved.aliasName.trim()
        ? saved.aliasName.trim() : null;
      authorContact = { ...authorContact, aliasName: savedAlias };
      authorAliasSaving = false;
      authorAliasNotice = 'contactAliasSaved';
      if (els.authorDialogAliasInput) els.authorDialogAliasInput.value = savedAlias || '';
      renderAuthorAliasForm();
      contactAliasChanged?.(targetUserId, savedAlias);
    } catch (error) {
      if (epoch !== session.epoch() || seq !== authorDialogSeq) return;
      authorAliasSaving = false;
      if (error instanceof SocialSessionError) {
        closeAuthorDialog();
        session.expire();
        return;
      }
      authorAliasNotice = 'contactAliasFailed';
      renderAuthorAliasForm();
    }
  }

  function renderAuthorProfileChrome() {
    const profile = authorDialogProfile;
    if (!profile) return;
    setCover(profile.coverUrl);
    const targetUserId = profile.userId;
    const isSelf = !targetUserId || targetUserId === viewer()?.id || profile.friendshipStatus === 'SELF';
    const name = displayName(profile);
    const count = Number(profile.postCount || 0);
    els.authorDialogTitle.textContent = name;
    els.authorDialogCount.textContent = count === 1
      ? t('authorPostCountOne')
      : t('authorPostCount', { count });
    if (els.authorStatFollowersValue) {
      els.authorStatFollowersValue.textContent = String(Number(profile.followerCount ?? 0));
    }
    if (els.authorStatFollowingValue) {
      els.authorStatFollowingValue.textContent = String(Number(profile.followingCount ?? 0));
    }
    if (els.authorStatFollowersBtn) els.authorStatFollowersBtn.hidden = false;
    if (els.authorStatFollowingBtn) els.authorStatFollowingBtn.hidden = false;
    if (els.authorDialogBio) {
      const bio = typeof profile.bio === 'string' ? profile.bio.trim() : '';
      els.authorDialogBio.textContent = bio;
      els.authorDialogBio.hidden = !bio;
    }
    if (els.authorDialogRelationBadge) {
      const friendState = profile.friendshipStatus || 'NONE';
      const badgeText = !isSelf && friendState === 'FRIENDS'
        ? t('friendFriends')
        : (!isSelf && profile.followedBy ? t('friendFollowsYou') : '');
      els.authorDialogRelationBadge.textContent = badgeText;
      els.authorDialogRelationBadge.hidden = !badgeText;
    }
    if (els.authorDialogFollow) {
      const following = Boolean(profile.following);
      els.authorDialogFollow.hidden = isSelf;
      els.authorDialogFollow.disabled = false;
      setAuthorActionButtonLabel(els.authorDialogFollow, following ? t('followingLabelBtn') : t('followBtn'));
      setAuthorActionIcon(els.authorDialogFollow, following ? PERSON_CHECK_ICON_D : PERSON_ADD_ICON_D);
      els.authorDialogFollow.setAttribute('aria-pressed', String(following));
      els.authorDialogFollow.classList?.toggle('button-primary', !following);
      els.authorDialogFollow.classList?.toggle('button-secondary', following);
    }
    if (els.authorDialogFriend) {
      const friendState = profile.friendshipStatus || 'NONE';
      els.authorDialogFriend.hidden = isSelf;
      els.authorDialogFriend.disabled = friendState === 'FRIENDS';
      setAuthorActionButtonLabel(els.authorDialogFriend, friendState === 'OUTGOING_PENDING'
        ? t('friendSentCancel')
        : friendState === 'INCOMING_PENDING'
          ? t('friendAccept')
          : friendState === 'FRIENDS'
            ? t('friendFriends')
            : t('friendAdd'));
      setAuthorActionIcon(
        els.authorDialogFriend,
        friendState === 'FRIENDS' ? PERSON_CHECK_ICON_D
          : friendState === 'OUTGOING_PENDING' ? PERSON_CLOCK_ICON_D
            : PERSON_ADD_ICON_D,
      );
      els.authorDialogFriend.classList?.toggle('button-primary', friendState === 'INCOMING_PENDING');
      els.authorDialogFriend.classList?.toggle('button-secondary', friendState !== 'INCOMING_PENDING');
      if (els.authorDialogFriendDecline) {
        els.authorDialogFriendDecline.hidden = isSelf || friendState !== 'INCOMING_PENDING';
        els.authorDialogFriendDecline.disabled = false;
      }
    }
    if (els.authorDialogMessage) {
      els.authorDialogMessage.hidden = isSelf;
    }
    renderAuthorAliasForm();
    els.authorDialogFilter.hidden = false;
    const shortsEnabled = isShortsEnabled();
    if (!shortsEnabled && authorProfileTab === 'shorts') {
      authorProfileTab = 'posts';
    }
    if (els.authorProfileTabs) {
      els.authorProfileTabs.hidden = !shortsEnabled;
      els.authorProfileTabs.setAttribute('aria-label', t('profileTabsLabel'));
    }
    if (els.authorTabPosts) {
      const active = authorProfileTab === 'posts';
      els.authorTabPosts.classList?.toggle('is-active', active);
      els.authorTabPosts.setAttribute('aria-selected', String(active));
      els.authorTabPosts.tabIndex = active ? 0 : -1;
    }
    if (els.authorTabShorts) {
      const active = shortsEnabled && authorProfileTab === 'shorts';
      els.authorTabShorts.hidden = !shortsEnabled;
      els.authorTabShorts.classList?.toggle('is-active', active);
      els.authorTabShorts.setAttribute('aria-selected', String(active));
      els.authorTabShorts.tabIndex = active ? 0 : -1;
    }
    setAuthorDialogView(authorDialogViewMode);
    photoViewer.sync();
  }

  function containsNode(container, node) {
    if (!container || !node) return false;
    if (typeof container.contains === 'function') return container.contains(node);
    const stack = [...(container.children || [])];
    while (stack.length) {
      const cur = stack.pop();
      if (cur === node) return true;
      if (cur?.children?.length) stack.push(...cur.children);
    }
    return false;
  }

  function isDomNodeConnected(node) {
    if (!node) return false;
    if (typeof node.isConnected === 'boolean') return node.isConnected;
    return node.parentElement !== null;
  }

  function resolveAuthorDialogReturnFocusTarget() {
    const shortsDialog = document?.getElementById?.('shorts-dialog');
    if (
      authorDialogReturnFocus
      && typeof authorDialogReturnFocus.focus === 'function'
      && isDomNodeConnected(authorDialogReturnFocus)
      && !containsNode(els.authorDialog, authorDialogReturnFocus)
      && !(shortsDialog && containsNode(shortsDialog, authorDialogReturnFocus))
    ) {
      return authorDialogReturnFocus;
    }
    if (els.navTabShorts && !els.navTabShorts.hidden && isDomNodeConnected(els.navTabShorts)) {
      return els.navTabShorts;
    }
    if (els.navTabFeed && !els.navTabFeed.hidden && isDomNodeConnected(els.navTabFeed)) {
      return els.navTabFeed;
    }
    return document?.getElementById?.('shorts-entry') || undefined;
  }

  function renderAuthorContent() {
    renderProfileContent({
      els, ui, tab: authorProfileTab, items: authorContentItems, loading: authorContentLoading,
      failed: authorContentFailed, nextCursor: authorContentNextCursor, shortsEnabled: isShortsEnabled(),
      openShort: openProfileShort,
      openPost(post) {
        if (isShortsEnabled() && shortVideo(post) && shorts()?.openPost) {
          openProfileShort(post.id);
          return;
        }
        closeAuthorDialog();
        shorts()?.clear?.(false);
        void openPost(post.id);
      },
    });
  }

  function openProfileShort(id) {
    if (!isShortsEnabled()) return;
    const target = resolveAuthorDialogReturnFocusTarget();
    closeAuthorDialog();
    shorts()?.openPost?.(id, target);
  }

  function fetchAuthorPage(authorId, tab, cursor) {
    const params = new URLSearchParams({ limit: '12', authorId });
    if (tab === 'shorts') params.set('media', 'SHORT_VIDEO');
    if (cursor) params.set('cursor', cursor);
    return client.request(`/posts?${params.toString()}`, { signal: authorRequestSignal() });
  }

  async function loadAuthorProfileContent(authorId, tab, reset = true, initialPage = null) {
    if (!authorId || !viewer() || !els.authorProfilePosts) return;
    const targetTab = (tab === 'shorts' && isShortsEnabled()) ? 'shorts' : 'posts';
    const epoch = session.epoch();
    const dlgSeq = authorDialogSeq;
    const cSeq = ++authorContentSeq;
    authorProfileTab = targetTab;
    if (reset) {
      authorContentItems = [];
      authorContentNextCursor = null;
    }
    authorContentFailed = false;
    authorContentLoading = true;
    renderAuthorProfileChrome();
    renderAuthorContent();
    try {
      const page = await (initialPage || fetchAuthorPage(authorId, targetTab, authorContentNextCursor));
      if (epoch !== session.epoch() || dlgSeq !== authorDialogSeq || cSeq !== authorContentSeq || !viewer()) return;
      const incoming = Array.isArray(page?.items) ? page.items : [];
      authorContentItems = reset
        ? incoming
        : authorContentItems.concat(incoming.filter((p) => p?.id && !authorContentItems.some((c) => c.id === p.id)));
      authorContentNextCursor = page?.nextCursor || null;
    } catch (error) {
      if (epoch !== session.epoch() || dlgSeq !== authorDialogSeq || cSeq !== authorContentSeq) return;
      if (error instanceof SocialSessionError) {
        closeAuthorDialog();
        session.expire();
        return;
      }
      authorContentLoading = false;
      authorContentFailed = true;
      authorAutoLoadObserver?.disconnect?.();
      renderAuthorContent();
      return;
    }
    authorContentLoading = false;
    renderAuthorContent();
    syncAuthorAutoLoadObservers();
  }

  function renderAuthorConnections() {
    if (!els.authorConnectionsList) return;
    const activeEl = document?.activeElement;
    const focusedFollowUserId = activeEl?.dataset?.followUserId && containsNode(els.authorConnectionsList, activeEl)
      ? activeEl.dataset.followUserId
      : null;
    let focusRestoreTarget = null;
    const rows = [];
    for (const person of authorConnectionsItems) {
      const row = el('div', 'author-connection-row');
      const mainBtn = el('button', 'author-connection-main');
      mainBtn.type = 'button';
      mainBtn.append(createAvatarNode(person, 'avatar-sm'));
      const meta = el('div', 'author-connection-meta');
      meta.append(el('strong', '', displayName(person)));
      if (person.bio) meta.append(el('span', '', person.bio));
      mainBtn.append(meta);
      mainBtn.addEventListener('click', () => {
        if (!person.userId) return;
        void openAuthorProfile(person.userId, displayName(person), mainBtn, { pushHistory: true });
      });
      row.append(mainBtn);
      if (person.userId && viewer()?.id && person.userId !== viewer().id) {
        const busy = authorConnectionsInFlight.has(person.userId);
        const followBtn = el('button', `button ${person.following ? 'button-secondary' : 'button-primary'} author-connection-follow`);
        followBtn.type = 'button';
        followBtn.disabled = false;
        followBtn.dataset.followUserId = person.userId;
        followBtn.setAttribute('aria-busy', String(busy));
        followBtn.setAttribute('aria-pressed', String(Boolean(person.following)));
        followBtn.textContent = person.following ? t('followingLabelBtn') : t('followBtn');
        if (focusedFollowUserId && focusedFollowUserId === person.userId) {
          focusRestoreTarget = followBtn;
        }
        followBtn.addEventListener('click', () => {
          if (authorConnectionsInFlight.has(person.userId)) return;
          void (async () => {
            const epoch = session.epoch();
            const dlgSeq = authorDialogSeq;
            const listGen = authorConnectionsListGen;
            const wasFollowing = Boolean(person.following);
            const next = !wasFollowing;
            authorConnectionsInFlight.add(person.userId);
            followBtn.setAttribute('aria-busy', 'true');
            setStatus(els.authorConnectionsStatus, '');
            try {
              const res = next
                ? await client.followAuthor(person.userId)
                : await client.unfollowAuthor(person.userId);
              if (epoch !== session.epoch() || dlgSeq !== authorDialogSeq || listGen !== authorConnectionsListGen || !viewer()) return;
              const confirmed = typeof res?.following === 'boolean' ? res.following : next;
              person.following = confirmed;
              authorFollowCache.set(person.userId, confirmed);
              shorts()?.syncAuthorFollow?.(person.userId, confirmed);
              if (wasFollowing !== confirmed && authorDialogProfile?.userId === viewer().id
                  && typeof authorDialogProfile.followingCount === 'number') {
                authorDialogProfile.followingCount = Math.max(0, authorDialogProfile.followingCount + (confirmed ? 1 : -1));
                renderAuthorProfileChrome();
              }
              refreshFollowing();
              renderAuthorConnections();
            } catch (error) {
              if (epoch !== session.epoch() || dlgSeq !== authorDialogSeq || listGen !== authorConnectionsListGen) return;
              if (error instanceof SocialSessionError) {
                closeAuthorDialog();
                session.expire();
                return;
              }
              setStatus(els.authorConnectionsStatus, 'followActionFailed');
              renderAuthorConnections();
            } finally {
              if (listGen === authorConnectionsListGen) {
                authorConnectionsInFlight.delete(person.userId);
                if (epoch === session.epoch() && dlgSeq === authorDialogSeq && viewer()) {
                  renderAuthorConnections();
                }
              }
            }
          })();
        });
        row.append(followBtn);
      }
      rows.push(row);
    }
    els.authorConnectionsList.replaceChildren(...rows);
    if (focusRestoreTarget && isDomNodeConnected(focusRestoreTarget)) {
      focusRestoreTarget.focus?.();
    }
    if (els.authorConnectionsStatus) {
      if (authorConnectionsLoading) {
        setStatus(els.authorConnectionsStatus, 'loading', true);
      } else if (!authorConnectionsItems.length) {
        setStatus(els.authorConnectionsStatus,
          authorDialogViewMode === 'following' ? 'followingEmpty' : 'followersEmpty', true);
      } else {
        setStatus(els.authorConnectionsStatus, '');
      }
    }
    if (els.authorConnectionsMore) {
      els.authorConnectionsMore.hidden = !authorConnectionsNextCursor || authorConnectionsLoading;
      els.authorConnectionsMore.disabled = authorConnectionsLoading;
    }
  }

  async function loadAuthorConnections(kind, reset = true) {
    const targetUserId = authorDialogProfile?.userId;
    if (!targetUserId || !viewer() || !els.authorConnectionsList) return;
    const epoch = session.epoch();
    const dlgSeq = authorDialogSeq;
    const cSeq = ++authorConnectionsSeq;
    setAuthorDialogView(kind);
    if (reset) {
      authorConnectionsListGen += 1;
      authorConnectionsInFlight.clear();
      authorConnectionsItems = [];
      authorConnectionsNextCursor = null;
    }
    authorConnectionsLoading = true;
    renderAuthorConnections();
    try {
      const cursor = reset ? null : authorConnectionsNextCursor;
      const page = kind === 'following'
        ? await client.listAuthorFollowing(targetUserId, cursor)
        : await client.listAuthorFollowers(targetUserId, cursor);
      if (epoch !== session.epoch() || dlgSeq !== authorDialogSeq || cSeq !== authorConnectionsSeq || !viewer()) return;
      const incoming = Array.isArray(page?.items) ? page.items : [];
      authorConnectionsItems = reset
        ? incoming
        : authorConnectionsItems.concat(incoming.filter((p) => p?.userId && !authorConnectionsItems.some((c) => c.userId === p.userId)));
      authorConnectionsNextCursor = page?.nextCursor || null;
    } catch (error) {
      if (epoch !== session.epoch() || dlgSeq !== authorDialogSeq || cSeq !== authorConnectionsSeq) return;
      if (error instanceof SocialSessionError) {
        closeAuthorDialog();
        session.expire();
        return;
      }
      authorConnectionsLoading = false;
      setStatus(els.authorConnectionsStatus, 'connectionsError');
      if (els.authorConnectionsMore) els.authorConnectionsMore.hidden = true;
      return;
    }
    authorConnectionsLoading = false;
    renderAuthorConnections();
    syncAuthorAutoLoadObservers();
  }

  async function toggleAuthorDialogFollow() {
    const profile = authorDialogProfile;
    const targetUserId = profile?.userId;
    if (!profile || !targetUserId || !viewer() || targetUserId === viewer().id) return;
    const epoch = session.epoch();
    const seq = authorDialogSeq;
    const nextFollow = !Boolean(profile.following);
    if (els.authorDialogFollow) els.authorDialogFollow.disabled = true;
    setStatus(els.authorDialogStatus, '');
    try {
      const res = nextFollow
        ? await client.followAuthor(targetUserId)
        : await client.unfollowAuthor(targetUserId);
      if (epoch !== session.epoch() || seq !== authorDialogSeq || !viewer()) return;
      profile.following = typeof res?.following === 'boolean' ? res.following : nextFollow;
      if (typeof res?.followerCount === 'number') profile.followerCount = res.followerCount;
      if (typeof res?.followingCount === 'number') profile.followingCount = res.followingCount;
      authorFollowCache.set(targetUserId, Boolean(profile.following));
      shorts()?.syncAuthorFollow?.(targetUserId, Boolean(profile.following));
      renderAuthorProfileChrome();
      refreshFollowing();
    } catch (error) {
      if (epoch !== session.epoch() || seq !== authorDialogSeq) return;
      if (error instanceof SocialSessionError) {
        closeAuthorDialog();
        session.expire();
        return;
      }
      if (els.authorDialogFollow) els.authorDialogFollow.disabled = false;
      setStatus(els.authorDialogStatus, 'followActionFailed');
    }
  }

  async function performAuthorFriendAction(action, nextStatus) {
    const profile = authorDialogProfile;
    const targetUserId = profile?.userId;
    if (!profile || !targetUserId || !viewer() || targetUserId === viewer().id) return;
    const epoch = session.epoch();
    const seq = authorDialogSeq;
    if (els.authorDialogFriend) els.authorDialogFriend.disabled = true;
    if (els.authorDialogFriendDecline) els.authorDialogFriendDecline.disabled = true;
    setStatus(els.authorDialogStatus, '');
    try {
      await client.changeFriendship(targetUserId, action);
      if (epoch !== session.epoch() || seq !== authorDialogSeq || !viewer()) return;
      profile.friendshipStatus = nextStatus;
      renderAuthorProfileChrome();
      membershipChanged();
    } catch (error) {
      if (epoch !== session.epoch() || seq !== authorDialogSeq) return;
      if (error instanceof SocialSessionError) {
        closeAuthorDialog();
        session.expire();
        return;
      }
      renderAuthorProfileChrome();
      setStatus(els.authorDialogStatus, 'friendActionFailed');
    }
  }

  function resetAuthorDialogControls(fallbackName) {
    setCover(null);
    els.authorDialogAvatar.replaceChildren(createAvatarNode({ displayName: fallbackName }, 'avatar-lg'));
    els.authorDialogTitle.textContent = fallbackName;
    els.authorDialogCount.textContent = t('loading');
    if (els.authorDialogBio) {
      els.authorDialogBio.textContent = '';
      els.authorDialogBio.hidden = true;
    }
    if (els.authorDialogRelationBadge) {
      els.authorDialogRelationBadge.textContent = '';
      els.authorDialogRelationBadge.hidden = true;
    }
    if (els.authorStatFollowersBtn) els.authorStatFollowersBtn.hidden = true;
    if (els.authorStatFollowingBtn) els.authorStatFollowingBtn.hidden = true;
    if (els.authorDialogFollow) els.authorDialogFollow.hidden = true;
    if (els.authorDialogFriend) els.authorDialogFriend.hidden = true;
    if (els.authorDialogFriendDecline) els.authorDialogFriendDecline.hidden = true;
    els.authorDialogFilter.hidden = true;
    if (els.authorDialogMessage) els.authorDialogMessage.hidden = true;
    authorContact = null;
    authorAliasSeq += 1;
    authorAliasSaving = false;
    authorAliasNotice = '';
    if (els.authorDialogAliasForm) els.authorDialogAliasForm.hidden = true;
    if (els.authorDialogAliasInput) {
      els.authorDialogAliasInput.value = '';
      els.authorDialogAliasInput.disabled = false;
    }
    if (els.authorDialogAliasSave) {
      els.authorDialogAliasSave.disabled = false;
      els.authorDialogAliasSave.textContent = t('contactAliasSave');
    }
    setStatus(els.authorDialogAliasStatus, '');
    if (els.authorProfileTabs) els.authorProfileTabs.hidden = true;
    if (els.authorProfilePosts) els.authorProfilePosts.replaceChildren();
    if (els.authorProfileShorts) els.authorProfileShorts.replaceChildren();
    if (els.authorProfileContentStatus) setStatus(els.authorProfileContentStatus, '');
    if (els.authorProfileMore) els.authorProfileMore.hidden = true;
    if (els.authorConnectionsList) els.authorConnectionsList.replaceChildren();
    if (els.authorConnectionsMore) els.authorConnectionsMore.hidden = true;
    authorContentItems = [];
    authorContentNextCursor = null;
    authorContentLoading = false;
    authorContentFailed = false;
    authorConnectionsListGen += 1;
    authorConnectionsInFlight.clear();
    authorConnectionsItems = [];
    authorConnectionsNextCursor = null;
    authorConnectionsLoading = false;
    setAuthorDialogView('main');
    setStatus(els.authorDialogStatus, '');
    photoViewer.close({ restoreFocus: false });
    photoViewer.sync();
  }

  function renderAuthorProfileFailure() {
    const failure = authorProfileFailure;
    if (!failure) return;
    setStatus(els.authorDialogStatus, 'authorProfileError');
    const retry = actionButton(t('retry'));
    retry.addEventListener('click', () => {
      if (failure.epoch === session.epoch() && failure.seq === authorDialogSeq) {
        void openAuthorProfile(failure.authorId, failure.fallbackName, failure.triggerEl, {
          ...failure.options, pushHistory: false, popHistory: true,
        });
      }
    });
    els.authorDialogStatus.append(retry);
  }

  async function openAuthorProfile(authorId, fallbackName, triggerEl, options = {}) {
    if (!viewer() || !els.authorDialog) {
      return;
    }
    authorProfileFailure = null;
    if (options.pushHistory && authorDialogProfile?.userId && authorDialogProfile.userId !== authorId) {
      authorNavStack.push({
        userId: authorDialogProfile.userId,
        displayName: displayName(authorDialogProfile),
        viewMode: authorDialogViewMode,
        tab: authorProfileTab,
      });
    } else if (!options.popHistory) {
      authorNavStack = [];
      authorDialogReturnFocus = triggerEl && typeof triggerEl.focus === 'function' ? triggerEl : null;
    }
    const epoch = session.epoch();
    const seq = ++authorDialogSeq;
    authorContentSeq += 1;
    authorConnectionsSeq += 1;
    authorDialogProfile = null;
    authorProfileTab = (options.tab === 'shorts' && isShortsEnabled()) ? 'shorts' : 'posts';

    authorRequest?.abort();
    authorRequest = new AbortController();
    els.authorDialog.setAttribute('aria-busy', 'true');
    resetAuthorDialogControls(fallbackName);

    if (!els.authorDialog.open && typeof els.authorDialog.showModal === 'function') {
      els.authorDialog.showModal();
    } else {
      els.authorDialog.setAttribute('open', '');
    }
    els.authorDialogClose.focus();
    photoViewer.sync();

    try {
      const request = client.request(`/authors/${encodeURIComponent(authorId)}`, { signal: authorRequestSignal() });
      // Fetch independently but render nothing until the matching profile is authorized.
      const initialTab = authorProfileTab;
      const initialPage = (!options.viewMode || options.viewMode === 'main') && els.authorProfilePosts
        ? fetchAuthorPage(authorId, initialTab) : null;
      initialPage?.catch(() => {}); // The dialog can be dismissed before this result is consumed.
      const profile = await request;
      if (epoch !== session.epoch() || seq !== authorDialogSeq || !viewer()) {
        return;
      }
      if (!profile || (profile.userId && profile.userId !== authorId)) throw new Error('Invalid profile');
      els.authorDialog.removeAttribute('aria-busy');
      authorDialogProfile = profile;
      if (profile.userId && typeof profile.following === 'boolean') {
        authorFollowCache.set(profile.userId, profile.following);
        shorts()?.syncAuthorFollow?.(profile.userId, profile.following);
      }
      els.authorDialogAvatar.replaceChildren(createAvatarNode(profile, 'avatar-lg'));
      renderAuthorProfileChrome();
      void loadAuthorContact(authorId, epoch, seq);
      if (options.viewMode && options.viewMode !== 'main') {
        void loadAuthorConnections(options.viewMode, true);
      } else {
        void loadAuthorProfileContent(authorId, authorProfileTab, true,
          initialTab === authorProfileTab ? initialPage : null);
      }
    } catch (error) {
      if (epoch !== session.epoch() || seq !== authorDialogSeq) {
        return;
      }
      if (error instanceof SocialSessionError) {
        closeAuthorDialog();
        session.expire();
        return;
      }
      authorRequest?.abort();
      els.authorDialog.removeAttribute('aria-busy');
      els.authorDialogCount.textContent = '';
      // Rebuilt by translate() if the language changes while this error is shown,
      // so the retry action is not wiped by the status text refresh.
      authorProfileFailure = { authorId, fallbackName, triggerEl, options, epoch, seq };
      renderAuthorProfileFailure();
    }
  }

  function resetAuthorDialogSessionState() {
    authorAutoLoadObserver?.disconnect?.();
    authorConnectionsAutoLoadObserver?.disconnect?.();
    photoViewer.close({ restoreFocus: false });
    authorRequest?.abort();
    authorRequest = null;
    els.authorDialog?.removeAttribute('aria-busy');
    authorDialogSeq += 1;
    authorContentSeq += 1;
    authorConnectionsSeq += 1;
    authorConnectionsListGen += 1;
    authorConnectionsInFlight.clear();
    authorConnectionsItems = [];
    authorConnectionsNextCursor = null;
    authorConnectionsLoading = false;
    authorContentItems = [];
    authorContentNextCursor = null;
    authorContentLoading = false;
    authorContentFailed = false;
    authorDialogProfile = null;
    authorProfileFailure = null;
    authorNavStack = [];
    els.authorProfilePosts?.replaceChildren();
    els.authorProfileShorts?.replaceChildren();
    els.authorConnectionsList?.replaceChildren();
  }

  function closeAuthorDialog() {
    resetAuthorDialogSessionState();
    if (els.authorDialog && (els.authorDialog.open || els.authorDialog.hasAttribute('open'))) {
      if (typeof els.authorDialog.close === 'function') {
        els.authorDialog.close();
      } else {
        els.authorDialog.removeAttribute('open');
      }
    }
    if (isDomNodeConnected(authorDialogReturnFocus)) {
      authorDialogReturnFocus.focus();
    }
    authorDialogReturnFocus = null;
    photoViewer.sync();
  }

  async function followState(authorId) {
    if (!authorId || !viewer()) return undefined;
    if (authorFollowCache.has(authorId)) return authorFollowCache.get(authorId);
    const epoch = session.epoch();
    try {
      const profile = await client.request(`/authors/${encodeURIComponent(authorId)}`);
      if (epoch !== session.epoch() || !viewer()) return undefined;
      const following = Boolean(profile?.following);
      authorFollowCache.set(authorId, following);
      return following;
    } catch {
      return undefined;
    }
  }

  function followChanged(authorId, res) {
    if (!authorId || typeof res?.following !== 'boolean') return;
    authorFollowCache.set(authorId, res.following);
    if (authorDialogProfile?.userId === authorId) {
      authorDialogProfile.following = res.following;
      if (typeof res.followerCount === 'number') authorDialogProfile.followerCount = res.followerCount;
      renderAuthorProfileChrome();
    }
    refreshFollowing();
  }

  if (els.authorDialog) {
    els.authorDialogClose.addEventListener('click', closeAuthorDialog);
    els.authorDialogBack?.addEventListener('click', () => {
      if (authorDialogViewMode !== 'main') {
        setAuthorDialogView('main');
        if (!authorContentItems.length && !authorContentLoading && authorDialogProfile?.userId) {
          void loadAuthorProfileContent(authorDialogProfile.userId, authorProfileTab, true);
        }
        return;
      }
      const prev = authorNavStack.pop();
      if (prev) {
        void openAuthorProfile(prev.userId, prev.displayName, null, {
          popHistory: true,
          viewMode: prev.viewMode,
          tab: prev.tab,
        });
      }
    });
    els.authorDialogFollow?.addEventListener('click', () => void toggleAuthorDialogFollow());
    els.authorDialogFriend?.addEventListener('click', () => {
      const state = authorDialogProfile?.friendshipStatus || 'NONE';
      if (state === 'NONE') void performAuthorFriendAction('request', 'OUTGOING_PENDING');
      else if (state === 'OUTGOING_PENDING') void performAuthorFriendAction('cancel', 'NONE');
      else if (state === 'INCOMING_PENDING') void performAuthorFriendAction('accept', 'FRIENDS');
    });
    els.authorDialogFriendDecline?.addEventListener('click', () => {
      if (authorDialogProfile?.friendshipStatus === 'INCOMING_PENDING') {
        void performAuthorFriendAction('decline', 'NONE');
      }
    });
    els.authorDialogAliasForm?.addEventListener('submit', (event) => {
      event.preventDefault();
      void saveAuthorAlias();
    });
    els.authorDialogAliasInput?.addEventListener('input', () => {
      if (authorAliasNotice) {
        authorAliasNotice = '';
        renderAuthorAliasForm();
      }
    });
    els.authorStatFollowersBtn?.addEventListener('click', () => void loadAuthorConnections('followers', true));
    els.authorStatFollowingBtn?.addEventListener('click', () => void loadAuthorConnections('following', true));
    function switchAuthorProfileTab(tab) {
      if (!authorDialogProfile?.userId) return;
      if (tab === 'shorts' && !isShortsEnabled()) return;
      void loadAuthorProfileContent(authorDialogProfile.userId, tab, true);
    }
    els.authorTabPosts?.addEventListener('click', () => switchAuthorProfileTab('posts'));
    els.authorTabShorts?.addEventListener('click', () => switchAuthorProfileTab('shorts'));
    els.authorProfileTabs?.addEventListener('keydown', (event) => {
      if (!isShortsEnabled()) return;
      if (!['ArrowLeft', 'ArrowRight', 'Home', 'End'].includes(event.key)) return;
      event.preventDefault();
      const targetTab = event.key === 'Home'
        ? 'posts'
        : event.key === 'End'
          ? 'shorts'
          : (authorProfileTab === 'posts' ? 'shorts' : 'posts');
      const nextBtn = targetTab === 'shorts' ? els.authorTabShorts : els.authorTabPosts;
      nextBtn?.focus?.();
      switchAuthorProfileTab(targetTab);
    });
    els.authorProfileMore?.addEventListener('click', () => {
      if (!authorDialogProfile?.userId || authorContentLoading) return;
      if (!authorContentFailed && !authorContentNextCursor) return;
      void loadAuthorProfileContent(authorDialogProfile.userId, authorProfileTab, !authorContentNextCursor);
    });
    els.authorConnectionsMore?.addEventListener('click', () => {
      if (authorDialogViewMode !== 'main') void loadAuthorConnections(authorDialogViewMode, false);
    });
    els.authorDialogMessage?.addEventListener('click', () => {
      const targetUserId = authorDialogProfile?.userId;
      closeAuthorDialog();
      shorts()?.clear?.(false);
      if (targetUserId) {
        void message(targetUserId);
      }
    });
    els.authorDialogFilter.addEventListener('click', () => void applyAuthorFilter(authorDialogProfile));
    els.authorDialog.addEventListener('cancel', () => {
      resetAuthorDialogSessionState();
    });
    els.authorDialog.addEventListener('close', () => {
      const stillOpen = typeof els.authorDialog.showModal === 'function'
        ? Boolean(els.authorDialog.open)
        : els.authorDialog.hasAttribute('open');
      if (stillOpen) return;
      resetAuthorDialogSessionState();
      if (isDomNodeConnected(authorDialogReturnFocus)) {
        authorDialogReturnFocus.focus();
      }
      authorDialogReturnFocus = null;
      photoViewer.sync();
    });
    els.authorDialog.addEventListener('keydown', (event) => {
      if (event.key === 'Escape' && typeof els.authorDialog.showModal !== 'function') {
        event.preventDefault();
        closeAuthorDialog();
      }
    });
  }

  function translate() {
    if (els.authorDialogClose) {
      els.authorDialogClose.setAttribute('aria-label', t('closeModal'));
    }
    els.authorProfileTabs?.setAttribute('aria-label', t('profileTabsLabel'));
    if (els.authorDialogAliasInput) els.authorDialogAliasInput.placeholder = t('contactAliasPlaceholder');
    if (authorDialogProfile) {
      renderAuthorProfileChrome();
      renderAuthorContent();
      if (authorDialogViewMode !== 'main') renderAuthorConnections();
    } else if (authorProfileFailure) {
      renderAuthorProfileFailure();
    }
    photoViewer.translate();
  }

  function hideShorts() {
    if (authorDialogProfile?.userId && authorProfileTab === 'shorts') {
      void loadAuthorProfileContent(authorDialogProfile.userId, 'posts', true);
    }
  }

  function clear() {
    authorFollowCache.clear();
    closeAuthorDialog();
    photoViewer.close({ restoreFocus: false });
    photoViewer.sync();
  }

  return {
    open: openAuthorProfile, close: closeAuthorDialog, clear, translate, hideShorts,
    followState, followChanged,
    avatarPaths: () => [authorDialogProfile?.avatarUrl, ...authorConnectionsItems.map(person => person?.avatarUrl)],
  };
}
