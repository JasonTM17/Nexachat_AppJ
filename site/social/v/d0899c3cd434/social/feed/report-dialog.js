import { SocialSessionError } from '../social-client.js';

export function createReportDialog({ document, client, els, session, setStatus, refreshNotes }) {
  let reportTarget = null;
  let reportReturnFocus = null;
  let submittingReport = false;

  function updateReportDetailsCounter() {
    if (els.reportDetailsCounter && els.reportDetails) {
      els.reportDetailsCounter.textContent = `${els.reportDetails.value.length}/500`;
    }
  }

  function openReport(targetType, targetId, expectedNoteVersion, onSent, returnFocusOverride = null) {
    reportTarget = { targetType, targetId, expectedNoteVersion, onSent };
    reportReturnFocus = returnFocusOverride
      || (document.activeElement && typeof document.activeElement.focus === 'function'
        ? document.activeElement
        : null);
    setStatus(els.reportStatus, '');
    els.reportSubmit.disabled = false;
    els.reportReason.value = 'SPAM';
    if (els.reportDetails) {
      els.reportDetails.value = '';
      updateReportDetailsCounter();
    }
    if (!els.reportDialog.open && typeof els.reportDialog.showModal === 'function') {
      els.reportDialog.showModal();
    } else {
      els.reportDialog.setAttribute('open', '');
    }
    els.reportReason.focus();
  }

  function restoreReportFocus() {
    if (reportReturnFocus && reportReturnFocus.isConnected) {
      reportReturnFocus.focus();
    }
    reportReturnFocus = null;
  }

  function closeReport() {
    reportTarget = null;
    if (els.reportDialog && (els.reportDialog.open || els.reportDialog.hasAttribute('open'))) {
      if (typeof els.reportDialog.close === 'function') {
        els.reportDialog.close();
      } else {
        els.reportDialog.removeAttribute('open');
      }
    }
    restoreReportFocus();
  }

  async function submitReport() {
    if (!reportTarget) {
      return;
    }
    const target = reportTarget;
    const epoch = session.epoch();
    submittingReport = true;
    els.reportSubmit.disabled = true;
    els.reportCancel.disabled = true;
    setStatus(els.reportStatus, 'reporting', true);
    const detailsText = els.reportDetails ? els.reportDetails.value.trim() : '';
    const body = {
      targetType: target.targetType,
      targetId: target.targetId,
      reason: els.reportReason.value,
    };
    if (target.expectedNoteVersion) body.expectedNoteVersion = target.expectedNoteVersion;
    if (detailsText) {
      body.details = detailsText;
    }
    try {
      await client.request('/reports', {
        method: 'POST',
        body,
      });
      if (epoch !== session.epoch() || !session.signedIn() || reportTarget !== target) return;
      closeReport();
      if (target.onSent) {
        target.onSent();
      } else {
        setStatus(els.feedStatus, 'reportSent', true);
      }
    } catch (error) {
      if (epoch !== session.epoch() || reportTarget !== target) {
        return;
      }
      els.reportSubmit.disabled = false;
      els.reportCancel.disabled = false;
      if (error instanceof SocialSessionError) {
        closeReport();
        session.expire();
      } else if (target.targetType === 'NOTE' && (error.status === 404 || error.payload?.error?.code === 'NOTE_CONFLICT')) {
        els.reportSubmit.disabled = true;
        setStatus(els.reportStatus, error.status === 404 ? 'reportUnavailable' : 'reportNoteChanged');
        void refreshNotes();
      } else {
        setStatus(els.reportStatus, 'reportFailed');
      }
    } finally {
      submittingReport = false;
      els.reportCancel.disabled = false;
    }
  }

  if (els.reportDetails) {
    els.reportDetails.addEventListener('input', updateReportDetailsCounter);
  }
  els.reportCancel.addEventListener('click', () => {
    if (submittingReport) return;
    closeReport();
  });
  els.reportSubmit.addEventListener('click', () => void submitReport());
  els.reportDialog.addEventListener('cancel', (event) => {
    if (submittingReport) {
      event.preventDefault();
      return;
    }
    reportTarget = null;
  });
  els.reportDialog.addEventListener('close', () => {
    // A queued close event must not clear a newly opened report.
    if (els.reportDialog.open || els.reportDialog.hasAttribute('open')) return;
    reportTarget = null;
    restoreReportFocus();
  });
  els.reportDialog.addEventListener('keydown', (event) => {
    if (event.key === 'Escape' && typeof els.reportDialog.showModal !== 'function') {
      event.preventDefault();
      if (submittingReport) return;
      closeReport();
    }
  });

  return { open: openReport, close: closeReport, updateCounter: updateReportDetailsCounter };
}
