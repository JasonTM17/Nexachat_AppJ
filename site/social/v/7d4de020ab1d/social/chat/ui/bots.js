import { resolveCopy } from '../../i18n/registry.js';
const COPY = {
  vi: {
    title: 'Bot & lệnh',
    subtitle: 'Quản lý bot trong cuộc trò chuyện này.',
    close: 'Đóng',
    tabInstalled: 'Trong chat',
    tabDiscover: 'Khám phá',
    loading: 'Đang tải danh sách bot…',
    loadError: 'Không tải được danh sách bot. Hãy thử lại.',
    retry: 'Thử lại',
    emptyInstalled: 'Chưa có bot nào được thêm vào cuộc trò chuyện này.',
    emptyDiscover: 'Không tìm thấy bot phù hợp.',
    searchPlaceholder: 'Tìm bot theo tên hoặc @username…',
    searchBtn: 'Tìm',
    loadMore: 'Xem thêm',
    install: 'Thêm',
    remove: 'Gỡ',
    installing: 'Đang thêm…',
    removing: 'Đang gỡ…',
    installedBadge: 'Đã thêm',
    builtinBadge: 'Tích hợp',
    externalBadge: 'Bên ngoài',
    disabledBadge: 'Đã tắt',
    canManageNote: 'Chỉ quản trị viên nhóm mới có thể thêm hoặc gỡ bot.',
    commandsTitle: 'Lệnh hỗ trợ',
    noCommands: 'Bot này chưa khai báo lệnh nào.',
    useCommand: 'Dùng',
    unavailableGeneric: 'Không thể dùng bot trong cuộc trò chuyện này.',
    unavailableE2ee: 'Cuộc trò chuyện mã hóa đầu cuối (E2EE) không hỗ trợ bot.',
    unavailableBlocked: 'Không thể bật bot khi hai bên đang chặn nhau.',
    unavailableMember: 'Bạn không còn quyền truy cập bot trong cuộc trò chuyện này.',
    actionFailed: 'Không cập nhật được bot. Hãy kiểm tra kết nối rồi thử lại.',
    rateLimited: 'Bạn thao tác quá nhanh. Vui lòng chờ một lát rồi thử lại.',
    botLimitReached: 'Cuộc trò chuyện này đã đạt giới hạn tối đa số bot.',
    botNotFound: 'Không tìm thấy bot hoặc bot đã bị tắt.',
  },
  en: {
    title: 'Bots & commands',
    subtitle: 'Manage bots in this conversation.',
    close: 'Close',
    tabInstalled: 'In chat',
    tabDiscover: 'Discover',
    loading: 'Loading bots…',
    loadError: 'Could not load bots. Please try again.',
    retry: 'Try again',
    emptyInstalled: 'No bots are available in this conversation yet.',
    emptyDiscover: 'No matching bots found.',
    searchPlaceholder: 'Search bots by name or @username…',
    searchBtn: 'Search',
    loadMore: 'Show more',
    install: 'Add',
    remove: 'Remove',
    installing: 'Adding…',
    removing: 'Removing…',
    installedBadge: 'Added',
    builtinBadge: 'Built-in',
    externalBadge: 'External',
    disabledBadge: 'Disabled',
    canManageNote: 'Only group admins can add or remove bots.',
    commandsTitle: 'Commands',
    noCommands: 'No commands declared yet.',
    useCommand: 'Use',
    unavailableGeneric: 'Bots are unavailable in this conversation.',
    unavailableE2ee: 'Bots are not supported in end-to-end encrypted conversations.',
    unavailableBlocked: 'Bots cannot be used while messaging is blocked.',
    unavailableMember: 'You cannot manage bots in this conversation.',
    actionFailed: 'Could not update bot. Check your connection and try again.',
    rateLimited: 'Too many requests. Please wait a moment and try again.',
    botLimitReached: 'This conversation has reached the maximum number of bots.',
    botNotFound: 'Bot not found or disabled.',
  },
};

function isEncrypted(conv) {
  return Boolean(conv?.e2eeEnabled || conv?.encrypted || conv?.encryption === 'E2EE');
}

function unavailableText(dict, reason) {
  const raw = String(reason || '').toUpperCase();
  if (raw.includes('E2EE') || raw.includes('ENCRYPT')) return dict.unavailableE2ee;
  if (raw.includes('BLOCK')) return dict.unavailableBlocked;
  if (raw.includes('MEMBER') || raw.includes('FORBIDDEN') || raw.includes('ADMIN')) return dict.unavailableMember;
  return dict.unavailableGeneric;
}

function toggleBotErrorText(dict, error) {
  const code = String(error?.payload?.error?.code || '').toUpperCase();
  if (code.includes('E2EE') || code.includes('ENCRYPT')) return dict.unavailableE2ee;
  if (code.includes('BLOCK')) return dict.unavailableBlocked;
  if (code === 'FORBIDDEN' || code.includes('MEMBER') || code.includes('ADMIN')) return dict.unavailableMember;
  if (code === 'RATE_LIMITED' || error?.status === 429) return dict.rateLimited;
  if (code.includes('LIMIT')) return dict.botLimitReached;
  if (code === 'BOT_NOT_FOUND' || code === 'BOT_UNAVAILABLE' || error?.status === 404) return dict.botNotFound;
  return dict.actionFailed;
}

export function createConversationBots({
  $, el, doc, state, client, handleChatError, onInsertCommand,
}) {
  const dialog = $('chat-bots-dialog');
  if (!dialog) {
    return {
      sync() {},
      syncLanguage() {},
      open() {},
      close() {},
      clear() {},
      commandsFor: () => [],
    };
  }

  let activeTab = 'installed';
  let target = null; // { id, epoch }
  let returnFocus = null;
  let installedState = null; // { bots, canManage, available, unavailableReason }
  let loading = false;
  let errorText = '';
  let installedLoadFailed = false;
  let installedSeq = 0;
  let busyUsernames = new Set();

  let discoverQuery = '';
  let discoverItems = [];
  let discoverCursor = null;
  let discoverLoading = false;
  let discoverError = '';
  let discoverFailedReset = true;
  let discoverSeq = 0;
  let pendingFocusKey = null;

  const cache = new Map(); // `${epoch}:${convId}` -> ConversationBotsDto
  const inFlightPrefetch = new Set();

  const dict = () => resolveCopy(COPY, state.lang, 'chatBots');
  const currentConv = () => state.conversations.find((c) => c.id === state.activeConversationId) || null;
  const cacheKey = (convId, epoch = state.sessionEpoch) => `${epoch}:${convId}`;

  function clear() {
    installedSeq += 1;
    discoverSeq += 1;
    cache.clear();
    inFlightPrefetch.clear();
    installedState = null;
    loading = false;
    installedLoadFailed = false;
    discoverItems = [];
    discoverCursor = null;
    discoverQuery = '';
    discoverLoading = false;
    discoverError = '';
    discoverFailedReset = true;
    errorText = '';
    busyUsernames.clear();
    pendingFocusKey = null;
    if (dialog.open) dialog.close();
    target = null;
    returnFocus = null;
  }

  function close() {
    installedSeq += 1;
    discoverSeq += 1;
    loading = false;
    discoverLoading = false;
    pendingFocusKey = null;
    if (dialog.open) dialog.close();
    target = null;
    const prev = returnFocus;
    returnFocus = null;
    prev?.focus?.({ preventScroll: true });
  }

  function isValidTarget() {
    const conv = currentConv();
    return Boolean(conv && state.enabled && state.account && target && dialog.open
      && state.activeView === 'chat' && target.id === conv.id && target.epoch === state.sessionEpoch);
  }

  function commandsFor(convId) {
    if (!convId || !state.enabled || !state.account) return [];
    const conv = state.conversations.find((c) => c.id === convId);
    if (!conv || isEncrypted(conv)) return [];
    const dto = cache.get(cacheKey(convId));
    if (!dto || dto.available === false || !Array.isArray(dto.bots)) return [];
    const out = [];
    for (const bot of dto.bots) {
      if (!bot?.installed || bot.enabled === false || !bot.username) continue;
      for (const cmd of bot.commands || []) {
        if (!cmd?.command) continue;
        const usage = String(cmd.usage || '');
        const prefix = `/${cmd.command}@${bot.username}`;
        const usageSuffix = usage.startsWith(prefix) ? usage.slice(prefix.length).trim() : '';
        out.push({
          botUsername: bot.username,
          botName: bot.displayName || bot.username,
          command: cmd.command,
          description: cmd.description || '',
          usageSuffix,
        });
      }
    }
    return out;
  }

  async function loadInstalled(convId, { silent = false } = {}) {
    if (!convId || !state.enabled || !state.account) return;
    const epoch = state.sessionEpoch;
    const key = cacheKey(convId, epoch);
    if (silent && (cache.has(key) || inFlightPrefetch.has(key))) return;
    const seq = silent ? 0 : ++installedSeq;
    if (silent) inFlightPrefetch.add(key);
    if (!silent) {
      loading = true;
      errorText = '';
      installedLoadFailed = false;
      render();
    }
    try {
      const dto = await client.getConversationBots(convId);
      if (epoch !== state.sessionEpoch) return;
      cache.set(key, dto);
      if (!silent && seq === installedSeq && target?.id === convId && target?.epoch === epoch && dialog.open) {
        installedState = dto;
        installedLoadFailed = false;
      }
    } catch (error) {
      if (epoch !== state.sessionEpoch) return;
      if (!handleChatError(error) && !silent && seq === installedSeq
          && target?.id === convId && target?.epoch === epoch && dialog.open) {
        errorText = dict().loadError;
        installedLoadFailed = true;
      }
    } finally {
      if (silent) inFlightPrefetch.delete(key);
      if (!silent && seq === installedSeq && target?.id === convId && target?.epoch === epoch && dialog.open) {
        loading = false;
        render();
      }
    }
  }

  async function loadDiscover(reset = true) {
    if (!state.enabled || !state.account || (!reset && discoverLoading)) return;
    const epoch = state.sessionEpoch;
    const seq = ++discoverSeq;
    discoverLoading = true;
    discoverError = '';
    discoverFailedReset = reset;
    if (reset) discoverCursor = null;
    render();
    try {
      const page = await client.discoverBots({
        q: discoverQuery,
        limit: 20,
        cursor: reset ? null : discoverCursor,
      });
      if (epoch !== state.sessionEpoch || seq !== discoverSeq || !dialog.open) return;
      const items = Array.isArray(page?.items) ? page.items : [];
      discoverItems = reset
        ? items
        : [...discoverItems, ...items.filter((b) => !discoverItems.some((p) => p.id === b.id))];
      discoverCursor = page?.nextCursor || null;
    } catch (error) {
      if (epoch !== state.sessionEpoch || seq !== discoverSeq || !dialog.open) return;
      if (!handleChatError(error)) {
        discoverError = dict().loadError;
        discoverFailedReset = reset;
      }
    } finally {
      if (epoch === state.sessionEpoch && seq === discoverSeq && dialog.open) {
        discoverLoading = false;
        render();
      }
    }
  }

  async function toggleBot(username, install) {
    if (!isValidTarget() || !username || busyUsernames.has(username)) return;
    const { id: convId, epoch } = target;
    busyUsernames.add(username);
    errorText = '';
    installedLoadFailed = false;
    pendingFocusKey = `toggle-${username}`;
    render();
    try {
      const dto = install
        ? await client.installConversationBot(convId, username)
        : await client.removeConversationBot(convId, username);
      if (epoch !== state.sessionEpoch) return;
      cache.set(cacheKey(convId, epoch), dto);
      if (target?.id === convId && target?.epoch === epoch) {
        installedState = dto;
      }
    } catch (error) {
      if (epoch !== state.sessionEpoch) return;
      if (!handleChatError(error) && target?.id === convId && target?.epoch === epoch) {
        errorText = toggleBotErrorText(dict(), error);
      }
    } finally {
      busyUsernames.delete(username);
      if (target?.id === convId && target?.epoch === epoch && dialog.open) render();
    }
  }

  function installedSet() {
    const out = new Set();
    for (const bot of installedState?.bots || []) {
      if (bot?.installed && bot.username) out.add(String(bot.username).toLowerCase());
    }
    return out;
  }

  function makeBadge(text, variant = 'neutral') {
    const badge = el('span', `bots-pill is-${variant}`);
    badge.textContent = text;
    return badge;
  }

  function renderBotCard(bot, { isInstalled, canToggle, showCommands }) {
    const d = dict();
    const card = el('div', 'chat-bots-card');
    const head = el('div', 'chat-bots-card-head');
    const info = el('div', 'chat-bots-card-info');
    const titleRow = el('div', 'chat-bots-card-title');
    const name = el('strong');
    name.textContent = bot.displayName || bot.username;
    const handle = el('span', 'bots-item-handle');
    handle.textContent = `@${bot.username}`;
    titleRow.append(name, handle);
    const badges = el('div', 'bots-item-badges');
    badges.append(makeBadge(bot.kind === 'BUILTIN' ? d.builtinBadge : d.externalBadge, 'neutral'));
    if (isInstalled) badges.append(makeBadge(d.installedBadge, 'success'));
    if (bot.enabled === false) badges.append(makeBadge(d.disabledBadge, 'warn'));
    info.append(titleRow, badges);
    if (bot.description) {
      const desc = el('p', 'chat-bots-desc');
      desc.textContent = bot.description;
      info.append(desc);
    }

    const action = el('button', `button bots-btn-sm ${isInstalled ? 'bots-btn-danger-outline' : 'button-primary'}`);
    action.type = 'button';
    action.setAttribute('data-focus-key', `toggle-${bot.username}`);
    const busy = busyUsernames.has(bot.username);
    action.disabled = !canToggle || busy || (!isInstalled && bot.enabled === false);
    action.textContent = busy
      ? (isInstalled ? d.removing : d.installing)
      : (isInstalled ? d.remove : d.install);
    action.addEventListener('click', () => void toggleBot(bot.username, !isInstalled));
    head.append(info, action);
    card.append(head);

    if (showCommands && isInstalled && bot.enabled !== false) {
      const cmds = Array.isArray(bot.commands) ? bot.commands : [];
      if (cmds.length === 0) {
        const empty = el('p', 'bots-helper');
        empty.textContent = d.noCommands;
        card.append(empty);
      } else {
        const cmdList = el('div', 'chat-bots-cmds');
        for (const cmd of cmds) {
          const row = el('div', 'chat-bots-cmd-row');
          const copy = el('div', 'chat-bots-cmd-copy');
          const code = el('code');
          code.textContent = `/${cmd.command}@${bot.username}`;
          const desc = el('span', 'bots-helper');
          desc.textContent = cmd.description || '';
          copy.append(code, desc);
          const useBtn = el('button', 'button button-secondary bots-btn-sm');
          useBtn.type = 'button';
          useBtn.setAttribute('data-focus-key', `cmd-${bot.username}-${cmd.command}`);
          useBtn.textContent = d.useCommand;
          useBtn.addEventListener('click', () => {
            close();
            onInsertCommand?.(`/${cmd.command}@${bot.username} `);
          });
          row.append(copy, useBtn);
          cmdList.append(row);
        }
        card.append(cmdList);
      }
    }
    return card;
  }

  function render() {
    if (!dialog.open) return;
    const active = doc?.activeElement;
    const activeKey = active && dialog.contains?.(active) ? active.getAttribute?.('data-focus-key') : null;
    const wantedKey = pendingFocusKey || activeKey;
    pendingFocusKey = null;

    const d = dict();
    const dto = installedState;
    const canManage = Boolean(dto?.canManage);
    const available = dto ? dto.available !== false : true;
    const canToggle = canManage && available;
    const installedNames = installedSet();

    dialog.replaceChildren();
    const head = el('header', 'bots-dialog-head');
    const copy = el('div', 'bots-head-copy');
    const title = el('h3', 'bots-dialog-title');
    title.id = 'chat-bots-title';
    title.textContent = d.title;
    const sub = el('p', 'bots-dialog-sub');
    sub.textContent = d.subtitle;
    copy.append(title, sub);
    const closeBtn = el('button', 'bots-icon-btn');
    closeBtn.type = 'button';
    closeBtn.setAttribute('data-focus-key', 'close');
    closeBtn.setAttribute('aria-label', d.close);
    closeBtn.textContent = '×';
    closeBtn.addEventListener('click', close);
    head.append(copy, closeBtn);
    dialog.append(head);

    const body = el('div', 'bots-body');
    if (errorText) {
      const err = el('p', 'bots-banner is-error');
      err.setAttribute('role', 'alert');
      err.textContent = errorText;
      body.append(err);
      if (installedLoadFailed && target?.id) {
        const retryBtn = el('button', 'button button-secondary bots-btn-sm');
        retryBtn.type = 'button';
        retryBtn.setAttribute('data-focus-key', 'installed-retry');
        retryBtn.textContent = d.retry;
        retryBtn.disabled = loading;
        retryBtn.addEventListener('click', () => {
          pendingFocusKey = 'installed-retry';
          void loadInstalled(target.id, { silent: false });
        });
        body.append(retryBtn);
      }
    }
    if (dto && !available) {
      const warn = el('p', 'bots-banner is-warn');
      warn.setAttribute('role', 'status');
      warn.textContent = unavailableText(d, dto.unavailableReason);
      body.append(warn);
    } else if (dto && !canManage) {
      const note = el('p', 'bots-helper');
      note.textContent = d.canManageNote;
      body.append(note);
    }

    const tabs = el('div', 'chat-bots-tabs');
    tabs.setAttribute('role', 'tablist');
    const tabEntries = [['installed', d.tabInstalled], ['discover', d.tabDiscover]];
    const activateTab = (id) => {
      if (activeTab === id) return;
      activeTab = id;
      pendingFocusKey = `tab-${id}`;
      render();
      if (id === 'discover' && discoverItems.length === 0 && !discoverLoading) {
        void loadDiscover(true);
      }
    };
    tabEntries.forEach(([id, label], idx) => {
      const btn = el('button', `bots-tab ${activeTab === id ? 'is-active' : ''}`);
      btn.type = 'button';
      btn.id = `chat-bots-tab-${id}`;
      btn.setAttribute('data-focus-key', `tab-${id}`);
      btn.setAttribute('role', 'tab');
      btn.setAttribute('aria-selected', String(activeTab === id));
      btn.setAttribute('aria-controls', `chat-bots-panel-${id}`);
      btn.tabIndex = activeTab === id ? 0 : -1;
      btn.textContent = label;
      btn.addEventListener('click', () => activateTab(id));
      btn.addEventListener('keydown', (event) => {
        if (!['ArrowLeft', 'ArrowRight', 'Home', 'End'].includes(event.key)) return;
        event.preventDefault();
        const nextIdx = event.key === 'Home' ? 0
          : event.key === 'End' ? tabEntries.length - 1
            : (idx + (event.key === 'ArrowRight' ? 1 : -1) + tabEntries.length) % tabEntries.length;
        const nextId = tabEntries[nextIdx][0];
        pendingFocusKey = `tab-${nextId}`;
        if (nextId === activeTab) {
          btn.focus?.();
          return;
        }
        activateTab(nextId);
      });
      tabs.append(btn);
    });
    body.append(tabs);

    const panel = el('div', 'chat-bots-panel');
    panel.id = `chat-bots-panel-${activeTab}`;
    panel.setAttribute('role', 'tabpanel');
    panel.setAttribute('aria-labelledby', `chat-bots-tab-${activeTab}`);

    if (activeTab === 'installed') {
      if (loading && !dto) {
        const p = el('p', 'bots-helper');
        p.setAttribute('role', 'status');
        p.textContent = d.loading;
        panel.append(p);
      } else {
        const list = [...(dto?.bots || [])].sort((a, b) => Number(Boolean(b.installed)) - Number(Boolean(a.installed)));
        if (list.length === 0) {
          const empty = el('p', 'bots-commands-empty');
          empty.textContent = d.emptyInstalled;
          panel.append(empty);
        } else {
          const wrap = el('div', 'chat-bots-list');
          for (const bot of list) {
            wrap.append(renderBotCard(bot, {
              isInstalled: Boolean(bot.installed),
              canToggle,
              showCommands: true,
            }));
          }
          panel.append(wrap);
        }
      }
    } else {
      const searchForm = el('form', 'chat-bots-search');
      const input = el('input', 'text-input');
      input.type = 'search';
      input.maxLength = 64;
      input.setAttribute('data-focus-key', 'discover-search');
      input.setAttribute('aria-label', d.searchPlaceholder);
      input.placeholder = d.searchPlaceholder;
      input.value = discoverQuery;
      input.addEventListener('input', () => { discoverQuery = input.value; });
      const btn = el('button', 'button button-primary bots-btn-sm');
      btn.type = 'submit';
      btn.setAttribute('data-focus-key', 'discover-submit');
      btn.textContent = d.searchBtn;
      btn.disabled = discoverLoading;
      searchForm.addEventListener('submit', (event) => {
        event.preventDefault();
        pendingFocusKey = 'discover-search';
        void loadDiscover(true);
      });
      searchForm.append(input, btn);
      panel.append(searchForm);

      if (discoverError) {
        const err = el('p', 'bots-banner is-error');
        err.setAttribute('role', 'alert');
        err.textContent = discoverError;
        panel.append(err);
        const retryBtn = el('button', 'button button-secondary bots-btn-sm');
        retryBtn.type = 'button';
        retryBtn.setAttribute('data-focus-key', 'discover-retry');
        retryBtn.textContent = d.retry;
        retryBtn.disabled = discoverLoading;
        retryBtn.addEventListener('click', () => {
          pendingFocusKey = 'discover-retry';
          void loadDiscover(discoverFailedReset);
        });
        panel.append(retryBtn);
      }
      if (discoverLoading && discoverItems.length === 0) {
        const p = el('p', 'bots-helper');
        p.setAttribute('role', 'status');
        p.textContent = d.loading;
        panel.append(p);
      } else if (discoverItems.length === 0) {
        const empty = el('p', 'bots-commands-empty');
        empty.textContent = d.emptyDiscover;
        panel.append(empty);
      } else {
        const wrap = el('div', 'chat-bots-list');
        for (const bot of discoverItems) {
          wrap.append(renderBotCard(bot, {
            isInstalled: installedNames.has(String(bot.username || '').toLowerCase()),
            canToggle,
            showCommands: false,
          }));
        }
        panel.append(wrap);
        if (discoverCursor) {
          const more = el('button', 'button button-secondary bots-load-more');
          more.type = 'button';
          more.setAttribute('data-focus-key', 'discover-more');
          more.disabled = discoverLoading;
          more.textContent = d.loadMore;
          more.addEventListener('click', () => {
            pendingFocusKey = 'discover-more';
            void loadDiscover(false);
          });
          panel.append(more);
        }
      }
    }
    body.append(panel);
    dialog.append(body);

    if (wantedKey) {
      const candidates = Array.from(dialog.querySelectorAll?.('[data-focus-key]') || []);
      const focusTarget = candidates.find((node) => node.getAttribute?.('data-focus-key') === wantedKey);
      if (focusTarget && !focusTarget.disabled && typeof focusTarget.focus === 'function') {
        focusTarget.focus({ preventScroll: true });
      }
    }
  }

  function sync() {
    const conv = currentConv();
    if (dialog.open && !isValidTarget()) close();
    if (conv && state.enabled && state.account && state.activeView === 'chat' && !isEncrypted(conv)) {
      return loadInstalled(conv.id, { silent: true });
    }
    return undefined;
  }

  function syncLanguage() {
    if (dialog.open) render();
  }

  function open(opener = null) {
    const conv = currentConv();
    if (!conv || !state.enabled || !state.account) return;
    returnFocus = opener || doc?.activeElement || null;
    target = { id: conv.id, epoch: state.sessionEpoch };
    activeTab = 'installed';
    installedState = cache.get(cacheKey(conv.id)) || null;
    errorText = '';
    installedLoadFailed = false;
    discoverError = '';
    pendingFocusKey = 'close';
    dialog.showModal();
    render();
    void loadInstalled(conv.id, { silent: false });
  }

  dialog.addEventListener('cancel', (event) => {
    event.preventDefault();
    close();
  });
  dialog.addEventListener('click', (event) => {
    if (event.target === dialog) close();
  });

  return { sync, syncLanguage, open, close, clear, commandsFor };
}
