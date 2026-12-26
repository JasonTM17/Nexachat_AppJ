export function createDirectPicker({
  client, el, els, tr, setTimer, clearTimer, avatarNodeFor,
  getAccount, getEpoch, handleChatError, openDirectWithUser,
}) {
  let newDmOpen = false;
  let newDmTimer = null;
  let newDmSeq = 0;
  let newDmContacts = null;
  let newDmStatusKey = null;

  function renderNewDmStatus(key) {
    newDmStatusKey = key;
    if (!els.newResults) return;
    els.newResults.replaceChildren();
    const failed = key === 'searchUsersError' || key === 'contactsError';
    const status = el('p', failed ? 'status-message' : 'status-message info', tr(key));
    status.setAttribute('role', failed ? 'alert' : 'status');
    els.newResults.append(status);
    if (!failed) return;
    const retry = el('button', 'button button-secondary chat-contact-retry', tr('tryAgain'));
    retry.type = 'button';
    retry.addEventListener('click', () => {
      els.newSearchInput?.focus?.();
      void renderNewDmResults(els.newSearchInput?.value || '');
    });
    els.newResults.append(retry);
  }

  async function renderNewDmResults(query) {
    if (!els.newResults) return;
    const epoch = getEpoch();
    const seq = ++newDmSeq;
    const q = String(query || '').trim();
    renderNewDmStatus(q ? 'searchingUsers' : 'loadingContacts');
    try {
      let people;
      if (q) {
        const res = await client.searchChatUsers(q);
        people = Array.isArray(res) ? res : (res?.items || []);
      } else {
        if (!newDmContacts) {
          const res = await client.listChatContacts();
          if (epoch !== getEpoch() || seq !== newDmSeq) return;
          newDmContacts = Array.isArray(res) ? res : (res?.items || []);
        }
        people = newDmContacts;
      }
      if (!newDmOpen || epoch !== getEpoch() || seq !== newDmSeq) return;
      newDmStatusKey = null;
      els.newResults.replaceChildren();
      const filtered = people.filter((p) => {
        const uid = p && (p.contactUserId || p.userId || p.id);
        return Boolean(uid) && uid !== getAccount()?.id;
      });
      if (!filtered.length) {
        renderNewDmStatus(q ? 'noSearchUsers' : 'noSuggestedContacts');
        return;
      }
      for (const person of filtered) {
        const uid = person.contactUserId || person.userId || person.id;
        const name = person.aliasName || person.displayName || person.phone || 'NexaChat';
        const row = el('button', 'chat-user-result');
        row.type = 'button';
        row.append(avatarNodeFor({ displayName: name, avatarUrl: person.avatarUrl }, 'avatar-sm'));
        const info = el('span', 'chat-user-result-meta');
        info.append(el('span', 'chat-user-result-name', name));
        if (person.phone) {
          info.append(el('span', 'chat-user-result-sub', person.phone));
        }
        row.append(info);
        row.addEventListener('click', () => {
          toggleNewDmPanel(false);
          void openDirectWithUser(uid);
        });
        els.newResults.append(row);
      }
    } catch (error) {
      if (newDmOpen && epoch === getEpoch() && seq === newDmSeq && !handleChatError(error)) {
        renderNewDmStatus(q ? 'searchUsersError' : 'contactsError');
      }
    }
  }

  function syncNewDmChrome() {
    if (els.newPanel) els.newPanel.hidden = !newDmOpen;
    if (els.inboxPane) els.inboxPane.dataset.panel = newDmOpen ? 'new' : 'inbox';
    if (els.workspaceSection) els.workspaceSection.dataset.newChat = String(newDmOpen);
    if (els.newBtn) {
      els.newBtn.textContent = tr(newDmOpen ? 'cancel' : 'newChat');
      els.newBtn.setAttribute('aria-expanded', String(newDmOpen));
    }
  }

  function toggleNewDmPanel(forceOpen) {
    newDmOpen = typeof forceOpen === 'boolean' ? forceOpen : !newDmOpen;
    syncNewDmChrome();
    if (newDmOpen) {
      // The empty-state CTA can sit below the fold at 200% text on small phones.
      // Returning to the top keeps the compact heading visible above the sticky header.
      if (typeof window !== 'undefined' && typeof window.scrollTo === 'function') {
        window.scrollTo(0, 0);
      }
      if (els.newSearchInput) {
        els.newSearchInput.value = '';
        els.newSearchInput.focus?.();
      }
      void renderNewDmResults('');
    } else {
      newDmSeq += 1;
      newDmStatusKey = null;
      if (newDmTimer !== null) {
        clearTimer(newDmTimer);
        newDmTimer = null;
      }
      els.newResults?.replaceChildren();
    }
  }

  function returnToInbox() {
    toggleNewDmPanel(false);
    els.newBtn?.focus?.();
  }

  els.newBtn?.addEventListener('click', () => toggleNewDmPanel());
  els.inboxEmptyCta?.addEventListener('click', () => toggleNewDmPanel(true));
  els.newPanel?.addEventListener('keydown', (event) => {
    if (event.key !== 'Escape' || !newDmOpen) return;
    event.preventDefault?.();
    event.stopPropagation?.();
    returnToInbox();
  });
  els.newSearchInput?.addEventListener('input', () => {
    const q = els.newSearchInput.value || '';
    newDmSeq += 1;
    renderNewDmStatus(q.trim() ? 'searchingUsers' : 'loadingContacts');
    if (newDmTimer !== null) clearTimer(newDmTimer);
    newDmTimer = setTimer(() => {
      newDmTimer = null;
      void renderNewDmResults(q);
    }, 220);
  });

  function translate() {
    syncNewDmChrome();
    if (newDmOpen && newDmStatusKey) renderNewDmStatus(newDmStatusKey);
  }

  return {
    translate, toggleNewDmPanel,
    invalidateContacts() { newDmContacts = null; },
    contacts: () => newDmContacts || [],
  };
}
