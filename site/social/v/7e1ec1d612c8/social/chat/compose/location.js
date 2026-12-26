import { encodeLocation, formatCoordinate } from '../../social-location.js';
import { isEncryptedConversation } from '../domain/messages.js';

export function createLocationShare({
  els, tr, client, makeId, submitting, messagesByConv, getAccount, getActiveId, getConversations,
  isEnabled, getEpoch, isThreadVisible, handleChatError, renderMessages, applyIncomingMessage, editor,
}) {
  const {
    setComposerStatus, setThreadStatus, setComposeActionsDisabled, clearContextBar, applyComposerAvailability,
  } = editor;
  let locationRequestSeq = 0;
  function isCurrentLocationRequest(request) {
    return isThreadVisible()
      && request.epoch === getEpoch() && request.seq === locationRequestSeq
      && request.convId === getActiveId();
  }

  async function sendLocation({ convId, latitude, longitude }, label) {
    if (!isEnabled() || !getAccount() || convId !== getActiveId() || submitting.has(convId)) return;
    const conv = getConversations().find((c) => c.id === convId);
    if (!conv || isEncryptedConversation(conv)) return;
    const epoch = getEpoch();
    const wire = encodeLocation(latitude, longitude, label);
    const replyToId = editor.context() && editor.context().kind === 'reply' ? editor.context().message.id : null;
    const clientMessageId = makeId();
    const optimisticId = `optimistic-${clientMessageId}`;
    const optimisticMsg = {
      id: optimisticId,
      conversationId: convId,
      senderId: getAccount().id,
      senderDisplayName: getAccount().displayName || tr('youFallback'),
      type: 'TEXT',
      content: wire,
      clientMessageId,
      replyToId,
      attachments: [],
      reactions: [],
      createdAt: new Date().toISOString(),
      optimistic: true,
    };
    submitting.add(convId);
    applyComposerAvailability();
    setComposeActionsDisabled(true);
    messagesByConv.set(convId, [...(messagesByConv.get(convId) || []), optimisticMsg]);
    renderMessages();
    if (replyToId && typeof clearContextBar === 'function') clearContextBar();
    try {
      const sent = await client.sendMessage(convId, { type: 'TEXT', content: wire, clientMessageId, replyToId: replyToId || undefined });
      if (epoch === getEpoch() && sent) applyIncomingMessage(convId, sent, false);
    } catch (error) {
      if (epoch !== getEpoch() || handleChatError(error)) return;
      const list = messagesByConv.get(convId) || [];
      messagesByConv.set(convId, list.filter((m) => m.id !== optimisticId));
      if (getActiveId() === convId) renderMessages({ preserveScroll: true });
      setThreadStatus(convId, 'sendFailed');
    } finally {
      if (epoch === getEpoch()) {
        submitting.delete(convId);
        if (getActiveId() === convId) {
          applyComposerAvailability();
          setComposeActionsDisabled(false);
        }
      }
    }
  }

  function resetLocationFields() {
    if (els.locationDialog) els.locationDialog.__pendingLocation = null;
    if (els.locationCoords) els.locationCoords.textContent = '';
    if (els.locationLabelInput) els.locationLabelInput.value = '';
  }

  function closeLocationDialog() {
    locationRequestSeq += 1;
    if (editor.status() === 'locationFetching') setComposerStatus();
    resetLocationFields();
    if (els.locationDialog?.open) els.locationDialog.close?.();
  }

  function openLocationDialog(request, latitude, longitude) {
    if (typeof els.locationDialog?.showModal !== 'function') {
      setComposerStatus('locationUnsupported');
      return;
    }
    if (els.locationCoords) els.locationCoords.textContent = `${formatCoordinate(latitude)}, ${formatCoordinate(longitude)}`;
    if (els.locationLabelInput) els.locationLabelInput.value = '';
    els.locationDialog.__pendingLocation = { ...request, latitude, longitude };
    els.locationDialog.showModal();
    (els.locationLabelInput || els.locationCancelBtn)?.focus?.();
  }

  function startLocationShare() {
    if (!isThreadVisible()) return;
    closeLocationDialog();
    setComposerStatus();
    const conv = getConversations().find((c) => c.id === getActiveId());
    if (!conv || isEncryptedConversation(conv)) return;
    const geo = typeof navigator !== 'undefined' && navigator.geolocation;
    if (!geo || typeof geo.getCurrentPosition !== 'function') {
      setComposerStatus('locationUnsupported');
      return;
    }
    const request = { epoch: getEpoch(), seq: locationRequestSeq, convId: getActiveId() };
    setComposerStatus('locationFetching');
    geo.getCurrentPosition(
      (pos) => {
        if (!isCurrentLocationRequest(request)) return;
        setComposerStatus();
        const c = pos && pos.coords;
        if (!c || !Number.isFinite(c.latitude) || !Number.isFinite(c.longitude)) {
          setComposerStatus('locationUnavailable');
          return;
        }
        openLocationDialog(request, c.latitude, c.longitude);
      },
      (err) => {
        if (!isCurrentLocationRequest(request)) return;
        setComposerStatus(err && err.code === 1 ? 'locationDenied' : 'locationUnavailable');
      },
      { timeout: 10000, maximumAge: 60000 },
    );
  }

  els.locationDialog?.addEventListener('click', (event) => {
    if (event.target === els.locationDialog) closeLocationDialog();
  });
  els.locationDialog?.addEventListener('close', () => {
    if (els.locationDialog.open) return;
    resetLocationFields();
    if (isThreadVisible() && els.attachMenuBtn && !els.attachMenuBtn.disabled) {
      els.attachMenuBtn.focus?.();
    }
  });
  const submitLocation = () => {
    const pending = els.locationDialog?.__pendingLocation;
    if (!pending || !els.locationDialog.open || !isCurrentLocationRequest(pending)) return;
    const label = els.locationLabelInput?.value || null;
    closeLocationDialog();
    void sendLocation(pending, label);
  };
  els.locationSendBtn?.addEventListener('click', (event) => {
    event?.preventDefault?.();
    submitLocation();
  });
  els.locationLabelInput?.addEventListener('keydown', (event) => {
    if (event.key === 'Enter') {
      event.preventDefault();
      submitLocation();
    }
  });
  els.locationCancelBtn?.addEventListener('click', () => {
    closeLocationDialog();
  });

  return { closeLocationDialog, startLocationShare };
}
