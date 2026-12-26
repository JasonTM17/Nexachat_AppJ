import { settingsCopy } from './conversation-settings.js';
import { sortConversations } from '../domain/messages.js';
import { symbol } from '../people/group-info-copy.js';

export function createInboxActions({
  doc, win, client, tr, el, getState, removeLocal, onReportConversation, notify, refreshInbox, handleChatError, onChange, presenter, avatarNodeFor,
  confirm,
}) {
  const dialog = doc.getElementById('chat-inbox-actions');
  const ask = typeof confirm === 'function' ? confirm : async (message) => Boolean(win?.confirm?.(message));
  let generation = 0;
  let holdTimer;
  const cancelHold = () => { clearTimeout(holdTimer); holdTimer = null; };
  const pending = new Set();
  let returnFocus = null;
  let suppressFocusReturn = false;

  function close({ restoreFocus = true } = {}) {
    cancelHold();
    generation++;
    if (dialog?.open) dialog.close();
    dialog?.replaceChildren();
    const target = returnFocus;
    returnFocus = null;
    if (restoreFocus && !suppressFocusReturn && target?.isConnected) {
      target.focus?.();
    }
    suppressFocusReturn = false;
  }

  function open(id, trigger) {
    const state = getState();
    const epoch = state.sessionEpoch;
    const active = () => state.sessionEpoch === epoch && state.enabled && state.account;
    const conv = state.conversations.find(item => item.id === id);
    if (typeof id !== 'string' || !/^[\w-]+$/.test(id)) return;
    if (!active() || !conv || !dialog?.showModal || pending.has(id)) return;
    returnFocus = trigger || doc.activeElement || null;
    suppressFocusReturn = false;
    const token = ++generation;
    const title = el('h2');
    title.id = 'inbox-actions-title';
    title.append(avatarNodeFor(presenter.conversationAvatarTarget(conv), 'avatar-sm'),
      el('span', '', presenter.conversationTitle(conv)));
    const status = el('p');
    status.setAttribute('role', 'status');
    dialog.replaceChildren(title, status);
    const buttons = [];

    async function save(path, key) {
      if (!active() || pending.has(id) || token !== generation) return;
      const next = !conv[key];
      const request = { method: next ? 'PUT' : 'DELETE' };
      if (next && key === 'muted') request.body = { forever: true };
      pending.add(id);
      buttons.forEach(button => { button.disabled = true; });
      status.textContent = '';
      try {
        await client.request('/chat/conversations/' + encodeURIComponent(id) + '/' + path, request);
        if (!active()) return;
        if (token === generation) close();
        const patch = { [key]: next };
        if (key === 'pinned') patch.pinnedAt = next ? new Date().toISOString() : null;
        if (key === 'muted') patch.mutedUntil = null;
        state.conversations = sortConversations(state.conversations.map(item =>
          item.id === id ? { ...item, ...patch } : item));
        onChange();
        void refreshInbox();
      } catch (error) {
        if (active() && !handleChatError(error) && token === generation) {
          const limit = error?.payload?.error?.code === 'CONVERSATION_PIN_LIMIT';
          status.textContent = tr(limit ? 'pinChatLimit' : 'changeChatFailed');
          buttons.forEach(button => { button.disabled = false; });
          buttons[0].focus();
        }
      } finally {
        pending.delete(id);
      }
    }

    function action(icon, label, click) {
      const button = el('button');
      button.type = 'button';
      button.append(symbol(doc, icon), el('span', '', label === 'removeLocal' ? (settingsCopy[state.lang] || settingsCopy.vi).remove : tr(label)));
      button.addEventListener('click', click);
      buttons.push(button);
      dialog.append(button);
      return button;
    }

    for (const [path, key, icon, label] of [
      ['pin', 'pinned', 'pins', conv.pinned ? 'unpinChat' : 'pinChat'],
      ['archive', 'archived', 'archive', conv.archived ? 'unarchiveAction' : 'archiveAction'],
      ['mute', 'muted', conv.muted ? 'notifications' : 'mute', conv.muted ? 'unmuteChat' : 'muteChat'],
    ]) {
      action(icon, label, () => void save(path, key));
    }

    const peer = presenter.peerMemberFor(conv);
    if (conv.type === 'DIRECT' && peer?.userId && peer.userId !== state.account.id
        && /^[a-f\d]{8}-(?:[a-f\d]{4}-){3}[a-f\d]{12}$/i.test(peer.userId)) {
      const path = '/chat/users/' + peer.userId + '/block';
      let blocked;
      const block = action('block', 'checkingBlock', async () => {
        if (!active() || token !== generation || pending.has(id)) return;
        if (blocked === undefined) return check();
        const confirmed = await ask(tr(blocked ? 'confirmUnblock' : 'confirmBlock',
          { name: peer.displayName || presenter.conversationTitle(conv) }),
        block, { confirmLabel: tr(blocked ? 'unblockPeer' : 'blockPeer'), tone: blocked ? undefined : 'danger' });
        if (!confirmed || !active() || token !== generation || pending.has(id)) return;
        pending.add(id);
        buttons.forEach(button => { button.disabled = true; });
        try {
          await client.request(path, { method: blocked ? 'DELETE' : 'POST' });
          if (active()) {
            if (token === generation) close();
            void refreshInbox();
          }
        } catch (error) {
          if (active() && !handleChatError(error) && token === generation) {
            buttons.forEach(button => { button.disabled = false; });
            status.textContent = tr('changeChatFailed');
            block.focus();
          }
        } finally {
          pending.delete(id);
        }
      });
      const label = block.lastElementChild;
      async function check() {
        block.disabled = true;
        label.textContent = tr('checkingBlock');
        try {
          const data = await client.request(path);
          if (token !== generation || !active()) return;
          if (typeof data?.blocked !== 'boolean') throw new Error('Missing block status');
          blocked = data.blocked;
          label.textContent = tr(blocked ? 'unblockPeer' : 'blockPeer');
        } catch (error) {
          if (active() && token === generation && !handleChatError(error)) label.textContent = tr('checkBlock');
        } finally {
          block.disabled = pending.has(id);
        }
      }
      void check();
    }
    if (onReportConversation) action('report', 'reportChat', () => {
      if (token !== generation || !active()) return;
      close();
      onReportConversation(id, () => { if (active()) notify('reportedChat'); }, trigger);
    });
    if (removeLocal) {
      const text = settingsCopy[state.lang] || settingsCopy.vi;
      const button = action('trash', 'removeLocal', async () => {
        if (!active() || token !== generation || pending.has(id)) return;
        const confirmed = await ask(text.confirm, button, { confirmLabel: text.remove, tone: 'danger' });
        if (!confirmed || !active() || token !== generation || pending.has(id)) return;
        if (!removeLocal(conv)) { status.textContent = text.blocked; return; }
        close();
        onChange();
      });
      button.className = 'remove-local';
    }
    const dismiss = el('button', '', tr('closeDialog'));
    dismiss.type = 'button';
    dismiss.addEventListener('click', close);
    dialog.append(dismiss);
    dialog.showModal();
  }

  function bind(button, id, select) {
    button.addEventListener('click', () => { if (!dialog?.open) select(); });
    if (!dialog?.showModal || !client.request) return;
    button.title = tr('holdActions');
    button.setAttribute('aria-keyshortcuts', 'Shift+F10');
    button.addEventListener('pointerdown', event => {
      cancelHold();
      if (!event.isPrimary || event.pointerType !== 'touch') return;
      const { clientX, clientY } = event;
      const moved = move => {
        if (Math.hypot(move.clientX - clientX, move.clientY - clientY) > 10) cancelHold();
      };
      const release = () => {
        cancelHold();
        button.removeEventListener('pointermove', moved);
        button.removeEventListener('pointerup', release);
        button.removeEventListener('pointercancel', release);
      };
      button.addEventListener('pointermove', moved);
      button.addEventListener('pointerup', release);
      button.addEventListener('pointercancel', release);
      holdTimer = setTimeout(() => {
        release();
        if (button.isConnected && !dialog.open && getState().activeView === 'chat') open(id, button);
      }, 500);
    });
    button.addEventListener('contextmenu', event => {
      event.preventDefault();
      cancelHold();
      if (!dialog.open) open(id, button);
    });
    button.addEventListener('keydown', event => {
      if (event.key !== 'ContextMenu' && !(event.key === 'F10' && event.shiftKey)) return;
      event.preventDefault();
      open(id, button);
    });
  }

  dialog?.addEventListener('cancel', (event) => { event.preventDefault(); close(); });
  dialog?.addEventListener('click', event => {
    if (event.target !== dialog) return;
    if (typeof dialog.getBoundingClientRect === 'function' && typeof event.clientX === 'number' && typeof event.clientY === 'number') {
      const rect = dialog.getBoundingClientRect();
      if (rect.width > 0 && rect.height > 0
          && event.clientX >= rect.left && event.clientX <= rect.right
          && event.clientY >= rect.top && event.clientY <= rect.bottom) {
        return;
      }
    }
    close();
  });
  return { bind, close };
}
