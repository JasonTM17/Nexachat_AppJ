(function () {
  'use strict';

  var CODE_PATTERN = /^\d{6}$/;
  var PHONE_SHAPE_PATTERN = /^\+?\d{6,15}$/;
  var REQUEST_TIMEOUT_MS = 15000;

  function readApiBase() {
    var meta = document.querySelector('meta[name="nexachat-api-base"]');
    if (!meta) {
      return '';
    }
    var value = meta.getAttribute('content');
    if (typeof value !== 'string') {
      return '';
    }
    value = value.trim();
    if (!value) {
      return '';
    }
    if (value.endsWith('/')) {
      value = value.slice(0, -1);
    }
    try {
      var parsed = new URL(value);
      if (parsed.protocol !== 'https:') {
        return '';
      }
      return parsed.origin + parsed.pathname.replace(/\/$/, '');
    } catch (e) {
      return '';
    }
  }

  function normalizePhone(raw) {
    if (typeof raw !== 'string') {
      return '';
    }
    // E.164 carries no separators; users paste numbers with spaces, dashes,
    // dots or parentheses, so strip them before posting.
    return raw.trim().replace(/[\s\-().]/g, '');
  }

  function validateCode(raw) {
    if (typeof raw !== 'string') {
      return false;
    }
    return CODE_PATTERN.test(raw.trim());
  }

  function isPlausiblePhone(normalized) {
    return typeof normalized === 'string' && PHONE_SHAPE_PATTERN.test(normalized);
  }

  function setHidden(el, hidden) {
    if (!el) {
      return;
    }
    if (hidden) {
      el.setAttribute('hidden', '');
    } else {
      el.removeAttribute('hidden');
    }
  }

  function setBusy(form, busy) {
    var fields = form.querySelectorAll('input, button');
    for (var i = 0; i < fields.length; i++) {
      fields[i].disabled = busy;
    }
    if (busy) {
      form.setAttribute('aria-busy', 'true');
    } else {
      form.removeAttribute('aria-busy');
    }
  }

  function focusElement(el) {
    if (el && typeof el.focus === 'function') {
      el.focus();
    }
  }

  // aria-describedby may list the format hint before the error message, so find
  // the alert node instead of assuming the attribute holds a single id.
  function describedError(input) {
    var ids = (input.getAttribute('aria-describedby') || '').split(/\s+/);
    for (var i = 0; i < ids.length; i++) {
      if (!ids[i]) continue;
      var node = document.getElementById(ids[i]);
      if (node && node.getAttribute && node.getAttribute('role') === 'alert') {
        return node;
      }
    }
    return null;
  }

  function clearFieldError(input) {
    if (!input) {
      return;
    }
    input.removeAttribute('aria-invalid');
    var err = describedError(input);
    if (err) {
      setHidden(err, true);
    }
  }

  function showFieldError(input, show) {
    if (!input) {
      return;
    }
    if (show) {
      input.setAttribute('aria-invalid', 'true');
    } else {
      input.removeAttribute('aria-invalid');
    }
    var err = describedError(input);
    if (err) {
      setHidden(err, !show);
    }
  }

  function postJson(apiBase, path, body, signal) {
    return fetch(apiBase + path, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body),
      credentials: 'omit',
      referrerPolicy: 'no-referrer',
      mode: 'cors',
      signal: signal,
    });
  }

  function deletionIds(suffix) {
    return {
      unavailable: 'web-deletion-unavailable' + suffix,
      formWrap: 'web-deletion-form-wrap' + suffix,
      form: 'web-deletion-form' + suffix,
      phone: 'deletion-phone' + suffix,
      code: 'deletion-code' + suffix,
      confirm: 'deletion-confirm' + suffix,
      btnSend: 'btn-send-code' + suffix,
      btnDelete: 'btn-delete-account' + suffix,
      requestFeedback: 'request-feedback' + suffix,
      postSendFields: 'post-send-fields' + suffix,
      sendError: 'web-deletion-send-error' + suffix,
      rateError: 'web-deletion-rate-error' + suffix,
      formError: 'web-deletion-form-error' + suffix,
      successBlock: 'web-deletion-success' + suffix,
    };
  }

  function deletionView(ids) {
    var view = {};
    Object.keys(ids).forEach(function (name) {
      view[name] = document.getElementById(ids[name]);
    });
    if (!view.form || !view.formWrap || !view.unavailable || !view.phone || !view.code ||
        !view.confirm || !view.btnSend || !view.btnDelete) {
      return null;
    }
    return view;
  }

  function initDeletionFlow(apiBase, views) {
    views.forEach(function (view) {
      setHidden(view.unavailable, Boolean(apiBase));
      setHidden(view.formWrap, !apiBase);
    });
    if (!apiBase || views.length === 0) return;

    var codeRequested = false;
    var busy = false;
    var completed = false;

    function hideErrors() {
      views.forEach(function (view) {
        setHidden(view.formError, true);
        setHidden(view.sendError, true);
        setHidden(view.rateError, true);
      });
    }

    function updateDeleteEnabled() {
      views.forEach(function (view) {
        view.btnDelete.disabled = busy || !codeRequested ||
          !validateCode(view.code.value) || !view.confirm.checked;
      });
    }

    function setButtonBusy(button, active) {
      if (!button) return;
      var busyLabel = button.getAttribute && button.getAttribute('data-busy-label');
      if (!busyLabel) return;
      if (!button.dataset) button.dataset = {};
      if (!button.dataset.idleLabel) button.dataset.idleLabel = button.textContent;
      button.textContent = active ? busyLabel : button.dataset.idleLabel;
    }

    function setFlowBusy(nextBusy, action) {
      busy = nextBusy;
      views.forEach(function (view) {
        setBusy(view.form, busy);
        if (action === 'send') setButtonBusy(view.btnSend, busy);
        if (action === 'delete') setButtonBusy(view.btnDelete, busy);
      });
      updateDeleteEnabled();
    }

    function focusVisible(view, field) {
      var focused = document.activeElement;
      if (focused && focused !== document.body && focused.id !== 'lang-en' && focused.id !== 'lang-vi' &&
          !views.some(function (candidate) { return candidate.formWrap.contains(focused); })) {
        return;
      }
      // The target fragment picks a language pane in CSS. A request can finish
      // after that pane changes, so find the visible form before moving focus.
      var active = views.find(function (candidate) {
        return candidate.formWrap.getClientRects?.().length > 0;
      });
      focusElement((active || view)[field]);
    }

    function syncInput(field, property, value) {
      views.forEach(function (view) {
        if (view[field][property] !== value) view[field][property] = value;
      });
    }

    function setFieldError(field, invalid) {
      views.forEach(function (view) {
        if (invalid) showFieldError(view[field], true);
        else clearFieldError(view[field]);
      });
    }

    function showStatus(field) {
      views.forEach(function (view) { setHidden(view[field], false); });
    }

    function resetConfirmation() {
      syncInput('code', 'value', '');
      syncInput('confirm', 'checked', false);
      setFieldError('code', false);
    }

    function showCodeStep(show) {
      codeRequested = show;
      views.forEach(function (view) {
        setHidden(view.postSendFields, !show);
        setHidden(view.requestFeedback, !show);
      });
      resetConfirmation();
      updateDeleteEnabled();
    }

    function resetRequestState() {
      hideErrors();
      if (codeRequested) showCodeStep(false);
    }

    async function requestCode(view) {
      if (busy || completed) return;
      hideErrors();
      var phone = normalizePhone(view.phone.value);
      syncInput('phone', 'value', view.phone.value);
      if (!isPlausiblePhone(phone)) {
        setFieldError('phone', true);
        focusElement(view.phone);
        return;
      }
      setFieldError('phone', false);
      setFlowBusy(true, 'send');
      var controller = new AbortController();
      var timeout = setTimeout(function () { controller.abort(); }, REQUEST_TIMEOUT_MS);
      var target = 'sendError';
      try {
        var res = await postJson(apiBase, '/api/v1/account-deletion/request', { phone: phone }, controller.signal);
        if (res.status === 202) {
          showCodeStep(true);
          target = 'code';
        } else if (res.status === 400) {
          setFieldError('phone', true);
          target = 'phone';
        } else if (res.status === 429) {
          showStatus('rateError');
          target = 'rateError';
        } else {
          showStatus('sendError');
        }
      } catch (e) {
        showStatus('sendError');
      } finally {
        clearTimeout(timeout);
        setFlowBusy(false, 'send');
        focusVisible(view, target);
      }
    }

    async function confirmDeletion(view) {
      if (busy || completed || !codeRequested) return;
      hideErrors();
      var phone = normalizePhone(view.phone.value);
      var code = view.code.value.trim();
      if (!isPlausiblePhone(phone)) {
        setFieldError('phone', true);
        focusElement(view.phone);
        return;
      }
      if (!validateCode(code)) {
        setFieldError('code', true);
        focusElement(view.code);
        return;
      }
      if (!view.confirm.checked) return;
      setFieldError('phone', false);
      setFieldError('code', false);
      setFlowBusy(true, 'delete');
      var controller = new AbortController();
      var timeout = setTimeout(function () { controller.abort(); }, REQUEST_TIMEOUT_MS);
      var target = 'formError';
      try {
        var res = await postJson(apiBase, '/api/v1/account-deletion/confirm', { phone: phone, code: code }, controller.signal);
        if (res.status === 204) {
          completed = true;
          resetConfirmation();
          views.forEach(function (entry) {
            setHidden(entry.form, true);
            setHidden(entry.successBlock, false);
          });
          target = 'successBlock';
        } else if (res.status === 400) {
          setFieldError('code', true);
          target = 'code';
        } else if (res.status === 429) {
          showStatus('rateError');
          target = 'rateError';
        } else {
          showStatus('formError');
        }
      } catch (e) {
        showStatus('formError');
      } finally {
        clearTimeout(timeout);
        if (target === 'formError') syncInput('confirm', 'checked', false);
        setFlowBusy(false, 'delete');
        focusVisible(view, target);
      }
    }

    function wireEnter(input, action) {
      input.addEventListener('keydown', function (ev) {
        if (ev.key !== 'Enter') {
          return;
        }
        ev.preventDefault();
        action();
      });
    }

    views.forEach(function (view) {
      var phoneInput = view.phone;
      var codeInput = view.code;
      view.btnSend.addEventListener('click', function () { void requestCode(view); });
      view.btnDelete.addEventListener('click', function () { void confirmDeletion(view); });

      phoneInput.addEventListener('input', function () {
        syncInput('phone', 'value', phoneInput.value);
        setFieldError('phone', false);
        resetRequestState();
      });
      codeInput.addEventListener('input', function () {
        setFieldError('code', false);
        syncInput('code', 'value', codeInput.value.replace(/\D/g, '').slice(0, 6));
        updateDeleteEnabled();
      });
      // maxlength="6" truncates raw clipboard text before the input handler can
      // strip separators, so pasting a code written as "123 456" or "123-456"
      // would lose its last digit. Insert the sanitized digits ourselves.
      codeInput.addEventListener('paste', function (ev) {
        var clipboard = ev.clipboardData;
        var text = clipboard && typeof clipboard.getData === 'function' ? clipboard.getData('text') : '';
        if (!text) return;
        ev.preventDefault();
        var value = codeInput.value;
        var start = typeof codeInput.selectionStart === 'number' ? codeInput.selectionStart : value.length;
        var end = typeof codeInput.selectionEnd === 'number' ? codeInput.selectionEnd : value.length;
        var next = (value.slice(0, start) + text + value.slice(end)).replace(/\D/g, '').slice(0, 6);
        setFieldError('code', false);
        syncInput('code', 'value', next);
        updateDeleteEnabled();
      });
      view.confirm.addEventListener('change', function () {
        syncInput('confirm', 'checked', view.confirm.checked);
        updateDeleteEnabled();
      });
      wireEnter(phoneInput, function () { view.btnSend.click(); });
      wireEnter(codeInput, function () {
        if (!view.btnDelete.disabled) {
          view.btnDelete.click();
          return;
        }
        if (validateCode(codeInput.value) && !view.confirm.checked) {
          focusElement(view.confirm);
          return;
        }
        if (codeInput.value.trim() && !validateCode(codeInput.value)) {
          setFieldError('code', true);
        }
        focusElement(codeInput);
      });
      view.form.addEventListener('submit', function (ev) { ev.preventDefault(); });
    });

    updateDeleteEnabled();
  }

  function init() {
    var apiBase = readApiBase();
    // Both language panes present the same in-memory deletion flow.
    var views = [deletionView(deletionIds('')), deletionView(deletionIds('-vi'))].filter(Boolean);
    initDeletionFlow(apiBase, views);
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', init);
  } else {
    init();
  }
})();
