import { formatAbsoluteTime, formatRelativeTime } from './relative-time.js';

const copy = {
  vi: {
    ask: 'Hỏi AI', title: 'Hỏi về cuộc trò chuyện', close: 'Đóng', stop: 'Dừng chờ',
    privacy: 'Chỉ tìm trong cuộc trò chuyện này. Nếu bạn đã đồng ý dùng AI bên ngoài, câu hỏi và tin nhắn liên quan có thể được gửi đến nhà cung cấp AI.',
    optedOut: 'Tin nhắn của bạn được loại khỏi nguồn trả lời.',
    examples: ['Tóm tắt cuộc trò chuyện gần đây?', 'Có lịch hẹn hay việc cần nhớ không?'],
    directExamples: [
      'Tóm tắt những gì vừa trao đổi gần đây?',
      'Có lịch hẹn hay việc cần nhớ nào không?',
    ],
    directMediaExample: 'Các tệp, ảnh hoặc liên kết đã gửi là gì?',
    directPeerExample: '{name} vừa nhắn gì gần nhất?',
    directFallbackPeerExample: 'Tin nhắn gần nhất là gì?',
    groupExamples: [
      'Tóm tắt nội dung chính gần đây của nhóm?',
      'Nhóm đã chốt những việc gì?',
      'Lịch hẹn hoặc kế hoạch tiếp theo là khi nào?',
    ],
    input: 'Nhập câu hỏi về đoạn chat này…', loading: 'Đang tìm trong tin nhắn…',
    retry: 'Thử lại', again: 'Đặt câu hỏi khác', busy: 'Bạn đã hỏi quá nhanh. Vui lòng thử lại sau.',
    waitSeconds: 'Thử lại sau {n} giây', waitMinutes: 'Thử lại sau {n} phút', waitHours: 'Thử lại sau {n} giờ',
    unavailable: 'Hiện không thể dùng AI trong cuộc trò chuyện này.',
    consent: 'Câu hỏi này cần kiểm tra lại quyền riêng tư AI. Bạn có thể giữ nguyên cài đặt và hỏi về một tin nhắn cụ thể.',
    chatPrivacy: 'Tin nhắn của tôi trong chat này',
    excluded: 'AI đang bỏ qua tin nhắn của bạn trong cuộc trò chuyện này.',
    eligible: 'Tin nhắn của bạn có thể được dùng làm nguồn AI trong cuộc trò chuyện này.',
    scopeNote: 'Lựa chọn này chỉ áp dụng cho tin nhắn của bạn ở đây và không thay đổi quyền dùng AI bên ngoài của tài khoản.',
    exclude: 'Loại tin của tôi khỏi nguồn AI', include: 'Cho phép dùng lại tin của tôi',
    manage: 'AI bên ngoài', checking: 'Đang kiểm tra cài đặt…', saving: 'Đang lưu lựa chọn…',
    disabled: 'AI bên ngoài đang tắt.', enabled: 'AI bên ngoài đang bật.',
    already: 'AI bên ngoài đã bật. Quyền có thể vừa thay đổi. Bạn có thể quay lại và hỏi lại.',
    disclosure: 'Quyền này áp dụng cho cả tài khoản khi hỏi đáp, tóm tắt và dịch. Nhà cung cấp AI có thể nhận câu hỏi, tin nhắn liên quan của bạn và người khác, cùng nguyên văn tin cần dịch. Bạn có thể tắt tại đây bất cứ lúc nào.',
    approve: 'Cho phép AI bên ngoài', approveRetry: 'Cho phép và hỏi lại', revoke: 'Tắt AI bên ngoài',
    cancel: 'Giữ nguyên', back: 'Quay lại', reload: 'Kiểm tra lại',
    checkFailed: 'Chưa xác nhận được cài đặt. Hãy kiểm tra lại trước khi tiếp tục.',
    error: 'Chưa nhận được câu trả lời. Vui lòng thử lại.',
    none: 'Chưa tìm thấy tin nhắn đủ để trả lời. Hãy thêm tên, ngày hoặc từ khóa.',
    blocked: 'Câu hỏi có dấu hiệu bỏ qua quy tắc an toàn nên đã bị chặn.',
    omitted: 'Một số tin nhắn không được dùng để trả lời.',
    redacted: 'Đã ẩn nội dung nhạy cảm.', sources: 'Tin nhắn nguồn',
    LLM: 'Câu trả lời của AI', EXTRACTIVE: 'Trích từ tin nhắn', CACHE: 'Câu trả lời đã lưu',
    message: 'Tin nhắn', context: 'Ngữ cảnh', jump: 'Đến tin nhắn',
    loadError: 'Chưa tải được tin nhắn. Chọn lại nguồn để thử lại.',
    load: 'Tải và xem tin nhắn', finding: 'Đang tải tin nhắn cũ…',
    more: 'Chưa tới tin nhắn này. Chọn lại nguồn để tải thêm.',
    outside: 'Tin nhắn chưa được tải', changed: 'Tin nhắn đã thay đổi. Hãy hỏi lại để xem kết quả mới.',
  },
  en: {
    ask: 'Ask AI', title: 'Ask about this chat', close: 'Close', stop: 'Stop waiting',
    privacy: 'Only this chat is searched. If you opted into external AI, your question and relevant messages may be sent to an AI provider.',
    optedOut: 'Your messages are excluded from the sources.',
    examples: ['Summarize our recent messages?', 'Are any plans or meeting times mentioned?'],
    directExamples: [
      'Summarize what we discussed recently?',
      'Are there any plans or meeting times mentioned?',
    ],
    directMediaExample: 'What files, photos, or links were shared?',
    directPeerExample: 'What did {name} say most recently?',
    directFallbackPeerExample: 'What was the latest message?',
    groupExamples: [
      'Summarize the recent group discussion?',
      'What did the group decide?',
      'When is the next meeting or plan?',
    ],
    input: 'Ask a question about this chat…', loading: 'Searching messages…',
    retry: 'Retry', again: 'Ask another question', busy: 'Too many questions. Please try again later.',
    waitSeconds: 'Retry in {n}s', waitMinutes: 'Retry in {n} min', waitHours: 'Retry in {n} h',
    unavailable: 'AI is currently unavailable for this chat.',
    consent: 'Check AI privacy for this question. You can keep your settings and ask about a specific message instead.',
    chatPrivacy: 'My messages in this chat',
    excluded: 'AI excludes your messages in this chat.',
    eligible: 'Your messages in this chat can be used as AI sources.',
    scopeNote: 'This only applies to your messages here. It does not change your account’s external AI consent.',
    exclude: 'Exclude my messages from AI', include: 'Allow my messages again',
    manage: 'External AI', checking: 'Checking settings…', saving: 'Saving your choice…',
    disabled: 'External AI is off.', enabled: 'External AI is on.',
    already: 'External AI is already on. Your permission may have changed. Go back to ask again.',
    disclosure: 'This account setting covers questions, summaries and translation. An AI provider may receive your question, relevant messages from you and others, and the full text you ask to translate. You can turn this off here at any time.',
    approve: 'Allow external AI', approveRetry: 'Allow and ask again', revoke: 'Turn off external AI',
    cancel: 'Keep settings', back: 'Go back', reload: 'Check again',
    checkFailed: 'Couldn’t confirm your setting. Check again before continuing.',
    error: 'Couldn’t get an answer. Please try again.',
    none: 'There isn’t enough evidence in this chat. Try a name, date or keyword.',
    blocked: 'This question looks like an attempt to bypass safety rules and was blocked.',
    omitted: 'Some messages were excluded from this answer.',
    redacted: 'Sensitive content was hidden.', sources: 'Source messages',
    LLM: 'AI answer', EXTRACTIVE: 'From messages', CACHE: 'Saved answer',
    message: 'Message', context: 'Context', jump: 'Go to message',
    loadError: 'Couldn’t load the message. Select the source to retry.',
    load: 'Load and view message', finding: 'Loading earlier messages…',
    more: 'Message not loaded yet. Select the source again to load more.',
    outside: 'Message not loaded', changed: 'Messages changed. Ask again for an updated answer.',
  },
};

// The dialog owns just one question. Never restore an answer into a new dialog,
// even if the user returns to the same conversation before the response arrives.
export function initChatAsk({
  doc, client, currentChat, setExclusion, sourceRow, sourceUnavailable, canLoadSource, loadSource, onError,
  setTimer = (fn, ms) => setTimeout(fn, ms), clearTimer = (id) => clearTimeout(id),
}) {
  const get = (id) => doc.getElementById(`chat-ask${id ? '-' + id : ''}`);
  const dialog = get('');
  const trigger = get('open');
  const input = get('input');
  const submit = get('submit');
  const stop = get('stop');
  const status = get('status');
  const result = get('result');
  const examples = get('examples');
  let text = copy.vi;
  let scope = null;
  let pending = null;
  let lookup = null;
  const cited = new Set();

  const manage = get('manage');
  const exclusion = get('exclusion');
  const panel = get('settings');
  const save = get('save');
  const cancel = get('cancel');
  const reload = get('reload');
  const detail = get('detail');
  let decision = null;
  const pendingPrivacySaves = new Set();
  const MAX_RETRY_WAIT_SECONDS = 86400;
  let retrySeconds = 0;
  let retryTimer = null;

  function parseRetryAfter(value) {
    const number = typeof value === 'string' && value.trim() ? Number(value) : value;
    if (typeof number !== 'number' || !Number.isFinite(number)) return 0;
    const seconds = Math.floor(number);
    return seconds > 0 ? Math.min(seconds, MAX_RETRY_WAIT_SECONDS) : 0;
  }

  function retryWaitLabel(seconds) {
    if (seconds >= 3600) return text.waitHours.replace('{n}', String(Math.ceil(seconds / 3600)));
    if (seconds > 60) return text.waitMinutes.replace('{n}', String(Math.ceil(seconds / 60)));
    return text.waitSeconds.replace('{n}', String(seconds));
  }

  function clearRetryWait() {
    if (retryTimer !== null) {
      clearTimer(retryTimer);
      retryTimer = null;
    }
    retrySeconds = 0;
  }

  function scheduleRetryTick() {
    retryTimer = setTimer(() => {
      retryTimer = null;
      if (retrySeconds <= 1) {
        retrySeconds = 0;
        submit.textContent = text.retry;
        updateForm();
        return;
      }
      retrySeconds -= 1;
      submit.textContent = retryWaitLabel(retrySeconds);
      scheduleRetryTick();
    }, 1000);
  }

  function startRetryWait(seconds) {
    clearRetryWait();
    retrySeconds = parseRetryAfter(seconds);
    if (!retrySeconds) return false;
    submit.textContent = retryWaitLabel(retrySeconds);
    scheduleRetryTick();
    return true;
  }

  function privacySaving(chatOnly) {
    for (const save of pendingPrivacySaves) {
      if (save.chatOnly === chatOnly && (!chatOnly || save.scope.id === scope?.id)) return true;
    }
    return false;
  }

  function dismissPrivacy() {
    if (decision && !decision.saving) decision.controller.abort();
    decision = null;
    panel.hidden = true;
    manage.setAttribute('aria-expanded', 'false');
    exclusion.setAttribute('aria-expanded', 'false');
    detail.textContent = '';
    save.hidden = reload.hidden = true;
  }

  function isCurrent(choice) {
    return decision === choice && dialog.open && scope === choice.scope && currentChat()?.id === scope.id;
  }

  function privacyError(choice, error) {
    if (!isCurrent(choice) || onError(error)) return;
    choice.settings = null;
    choice.saving = false;
    cancel.disabled = false;
    save.hidden = true;
    reload.hidden = false;
    detail.textContent = text.checkFailed;
    reload.focus();
  }

  async function reviewPrivacy(retry, chatOnly = false) {
    if (!(chatOnly ? client.getChatAiExclusion : client.getAiPrivacy) || !dialog.open || !scope || currentChat()?.id !== scope.id || decision?.saving || privacySaving(chatOnly)) return;
    dismissPrivacy();
    const choice = { scope, retry, chatOnly, controller: new AbortController() };
    decision = choice;
    panel.hidden = false;
    (chatOnly ? exclusion : manage).setAttribute('aria-expanded', 'true');
    get('heading').textContent = chatOnly ? text.chatPrivacy : text.manage;
    cancel.textContent = text.cancel;
    cancel.disabled = false;
    reload.textContent = text.reload;
    detail.textContent = text.checking;
    updateForm();
    get('heading').focus();
    try {
      const options = { signal: choice.controller.signal };
      const settings = chatOnly ? await client.getChatAiExclusion(scope.id, options)
        : await client.getAiPrivacy(options);
      if (!isCurrent(choice)) return;
      choice.settings = settings;
      if (chatOnly) {
        reflectExclusion(settings.enabled);
        detail.textContent = (settings.enabled ? text.excluded : text.eligible) + ' ' + text.scopeNote;
        save.textContent = settings.enabled ? text.include : text.exclude;
        save.hidden = false;
        return;
      }
      detail.textContent = (settings.enabled ? (retry ? text.already : text.enabled) : text.disabled)
        + ' ' + text.disclosure;
      save.textContent = settings.enabled ? text.revoke : (retry ? text.approveRetry : text.approve);
      save.hidden = false;
      cancel.textContent = settings.enabled && retry ? text.back : text.cancel;
    } catch (error) {
      privacyError(choice, error);
    }
  }

  function reflectExclusion(enabled) {
    scope.optedOut = enabled;
    setExclusion(scope.id, enabled);
    get('privacy').textContent = text.privacy + (enabled ? ' ' + text.optedOut : '');
  }

  exclusion.addEventListener('click', () => {
    if (!pending && !decision && !privacySaving(true)) void reviewPrivacy(false, true);
  });
  manage.addEventListener('click', () => {
    if (!pending && !decision && !privacySaving(false)) void reviewPrivacy(false);
  });
  reload.addEventListener('click', () => {
    if (decision && !reload.hidden) void reviewPrivacy(decision.retry, decision.chatOnly);
  });
  cancel.addEventListener('click', () => {
    if (!decision || decision.saving) return;
    dismissPrivacy();
    updateForm();
    input.focus();
  });
  save.addEventListener('click', async () => {
    const choice = decision;
    if (!choice?.settings || choice.saving || !isCurrent(choice)) return;
    choice.saving = true;
    pendingPrivacySaves.add(choice);
    cancel.disabled = true;
    save.hidden = true;
    detail.textContent = text.saving;
    const enabled = !choice.settings.enabled;
    try {
      await choice.settings.save(enabled, { signal: choice.controller.signal });
    } catch (error) {
      pendingPrivacySaves.delete(choice);
      privacyError(choice, error);
      if (dialog.open && !decision) updateForm();
      return;
    }
    pendingPrivacySaves.delete(choice);
    if (!isCurrent(choice)) {
      // A confirmed server write still reconciles a dialog closed mid-save.
      if (choice.chatOnly) {
        if (dialog.open && scope?.id === choice.scope.id) reflectExclusion(enabled);
        else setExclusion(choice.scope.id, enabled);
      }
      if (dialog.open) updateForm();
      return;
    }
    dismissPrivacy();
    if (choice.chatOnly) {
      clearResult();
      reflectExclusion(enabled);
      status.textContent = enabled ? text.excluded : text.eligible;
      updateForm();
      input.focus();
      return;
    }
    if (enabled && choice.retry) {
      clearRetryWait();
      clearResult();
      updateForm();
      return ask();
    }
    clearResult();
    updateForm();
    status.textContent = enabled ? text.enabled : text.disabled;
    input.focus();
  });

  function clearResult() {
    lookup = null;
    result.removeAttribute('aria-busy');
    result.replaceChildren();
    cited.clear();
    status.textContent = '';
    submit.textContent = retrySeconds > 0 ? retryWaitLabel(retrySeconds) : text.ask;
  }

  function updateForm() {
    get('count').textContent = `${input.value.length} / 500`;
    manage.hidden = !client.getAiPrivacy || Boolean(decision);
    exclusion.hidden = !client.getChatAiExclusion || Boolean(decision);
    exclusion.disabled = Boolean(pending) || privacySaving(true);
    manage.disabled = Boolean(pending) || privacySaving(false);
    input.readOnly = Boolean(pending || decision);
    submit.disabled = Boolean(pending || decision) || retrySeconds > 0 || !input.value.trim() || input.value.length > 500;
    submit.hidden = Boolean(pending || decision);
    stop.hidden = !pending;
    examples.hidden = Boolean(decision) || input.value.length > 0;
  }

  function reset() {
    clearRetryWait();
    pending?.abort();
    pending = null;
    dismissPrivacy();
    input.value = '';
    clearResult();
    updateForm();
  }

  function close() {
    if (!scope) return;
    scope = null;
    reset();
    get('thread').textContent = '';
    get('privacy').textContent = '';
    if (dialog.open) dialog.close();
  }

  function sync(language) {
    const next = copy[language] || copy.vi;
    const chat = currentChat();
    if (next !== text) clearRetryWait();
    if (scope && (next !== text || chat?.id !== scope.id || chat?.optedOut !== scope.optedOut)) close();
    text = next;
    get('label').textContent = text.ask;
    trigger.title = text.ask;
    trigger.setAttribute('aria-label', text.ask);
    trigger.hidden = !chat || !client.askConversation || !dialog.showModal;
  }

  function fill(question) {
    reset();
    input.value = question;
    updateForm();
    input.focus();
  }

  function shortPeerName(title) {
    const clean = String(title || '').trim();
    if (!clean) return text === copy.vi ? 'Người này' : 'they';
    return clean.length > 24 ? `${clean.slice(0, 23).trim()}…` : clean;
  }

  function buildSuggestions(chat) {
    if (chat?.isGroup) {
      return text.groupExamples || text.examples;
    }
    const peerQuestion = chat?.title && text.directPeerExample
      ? text.directPeerExample.replace('{name}', shortPeerName(chat.title))
      : (text.directFallbackPeerExample || text.directExamples[1]);
    return [
      text.directExamples[0],
      text.directMediaExample,
      peerQuestion,
    ];
  }

  trigger.addEventListener('click', () => {
    const chat = currentChat();
    if (!chat || trigger.hidden || dialog.open) return;
    scope = chat;
    manage.textContent = text.manage;
    exclusion.textContent = text.chatPrivacy;
    get('title').textContent = text.title;
    get('thread').textContent = chat.title;
    get('privacy').textContent = text.privacy + (chat.optedOut ? ' ' + text.optedOut : '');
    get('close').setAttribute('aria-label', text.close);
    input.setAttribute('aria-label', text.input);
    input.placeholder = text.input;
    stop.textContent = text.stop;
    const suggestions = buildSuggestions(chat);
    examples.replaceChildren(...suggestions.map((question) => button(question, () => fill(question))));
    reset();
    dialog.showModal();
    input.focus();
  });

  function button(label, action) {
    const node = doc.createElement('button');
    node.type = 'button';
    node.textContent = label;
    node.addEventListener('click', action);
    return node;
  }

  function append(parent, tag, value) {
    const node = doc.createElement(tag);
    node.textContent = value;
    node.setAttribute('dir', 'auto');
    parent.append(node);
    return node;
  }

  function source(citation) {
    const { messageId, senderName, snippet, sentAt, role } = citation;
    const loaded = sourceRow(messageId);
    const available = loaded || canLoadSource(citation.seq);
    const item = available ? button('', async () => {
      let row = sourceRow(messageId);
      if (!row && canLoadSource(citation.seq)) {
        if (lookup || !dialog.open || !scope || !cited.has(messageId)) return;
        lookup = item;
        const isCurrent = () => lookup === item && currentChat()?.id === scope?.id;
        result.setAttribute('aria-busy', 'true');
        status.textContent = text.finding;
        try {
          const success = await loadSource(citation.seq, isCurrent);
          if (!isCurrent()) return;
          if (!success) {
            status.textContent = text.loadError;
            return;
          }
        } finally {
          if (lookup === item) {
            lookup = null;
            result.removeAttribute('aria-busy');
          }
        }
        row = sourceRow(messageId);
      }
      if (!row) {
        status.textContent = canLoadSource(citation.seq) ? text.more : text.outside;
        return;
      }
      close();
      row.setAttribute('tabindex', '-1');
      row.focus({ preventScroll: true });
      row.scrollIntoView?.({ block: 'center' });
    }) : doc.createElement('div');
    item.className = 'chat-ask-source';
    const lang = text === copy.vi ? 'vi' : 'en';
    const date = formatRelativeTime(sentAt, lang);
    const heading = append(item, 'strong', [senderName || text.message, date, role === 'CONTEXT' && text.context].filter(Boolean).join(' · '));
    const fullTime = formatAbsoluteTime(sentAt, lang);
    if (fullTime) {
      heading.title = fullTime;
      heading.setAttribute('title', fullTime);
    }
    append(item, 'span', snippet);
    append(item, 'small', loaded ? text.jump + ' →' : available ? text.load : text.outside);
    result.append(item);
  }

  function show(data) {
    const reason = data?.notFoundReason;
    const citations = Array.isArray(data?.citations) ? data.citations.filter((c) =>
      typeof c?.messageId === 'string' && c.messageId && typeof c.snippet === 'string' && c.snippet.trim()) : [];
    if (data?.mode === 'NOT_FOUND') {
      if (reason === 'RAG_DISABLED') status.textContent = text.unavailable;
      else if (reason === 'CONSENT_REQUIRED') {
        status.textContent = text.consent;
        void reviewPrivacy(true);
      }
      else if (reason === 'CONTEXT_CHANGED') status.textContent = text.changed;
      else if (reason === 'PROMPT_INJECTION') status.textContent = text.blocked;
      else status.textContent = data.retryable ? text.error : text.none;
    } else if (['LLM', 'EXTRACTIVE', 'CACHE'].includes(data?.mode)
        && typeof data.answer === 'string' && data.answer.trim() && citations.length) {
      if (citations.some((c) => sourceUnavailable(c.messageId))) {
        status.textContent = text.changed;
        submit.textContent = text.retry;
        return;
      }
      status.textContent = text[data.mode];
      append(result, 'p', data.answer).className = 'chat-ask-answer';
      append(result, 'h4', text.sources);
      for (const citation of citations) {
        if (cited.has(citation.messageId)) continue;
        cited.add(citation.messageId);
        source(citation);
      }
      submit.textContent = text.again;
    } else {
      status.textContent = text.error;
    }
    if (!cited.size) submit.textContent = text.retry;
    if (data?.contextOmitted || data?.evidenceOmitted || data?.retrievalAffected) status.textContent += ' ' + text.omitted;
    if (data?.sensitiveContentRedacted) status.textContent += ' ' + text.redacted;
    if (data?.mode === 'NOT_FOUND' && data.retryable === true) {
      startRetryWait(parseRetryAfter(data.retryAfterSeconds));
    }
  }

  function invalidate(id) {
    if (!scope || !(pending || cited.has(id))) return;
    resetPending();
    status.textContent = text.changed;
    submit.textContent = text.retry;
  }

  function resetPending() {
    clearRetryWait();
    pending?.abort();
    pending = null;
    clearResult();
    updateForm();
  }

  get('form').addEventListener('submit', (event) => {
    event.preventDefault();
    void ask();
  });

  async function ask() {
    if (!dialog.open || !scope || currentChat()?.id !== scope.id || submit.disabled) return;
    if (cited.size) return fill('');
    clearRetryWait();
    const controller = new AbortController();
    pending = controller;
    clearResult();
    updateForm();
    status.textContent = text.loading;
    stop.focus();
    try {
      const answer = await client.askConversation(scope.id, input.value.trim(), { signal: controller.signal });
      if (pending !== controller || !dialog.open || currentChat()?.id !== scope?.id) return;
      show(answer);
    } catch (error) {
      if (pending !== controller || !dialog.open || currentChat()?.id !== scope?.id || onError(error)) return;
      const code = error.payload?.error?.code;
      if (code === 'AI_CONSENT_REQUIRED') {
        status.textContent = text.consent;
        void reviewPrivacy(true);
      }
      else if ([403, 404, 409].includes(error.status)) status.textContent = text.unavailable;
      else status.textContent = error.status === 429 ? text.busy : text.error;
      submit.textContent = text.retry;
      if (error.status === 429) {
        const wait = parseRetryAfter(error.payload?.error?.details?.retryAfterSeconds)
          || parseRetryAfter(error.retryAfterSeconds);
        if (wait) startRetryWait(wait);
      }
    } finally {
      if (pending === controller) {
        pending = null;
        updateForm();
        status.setAttribute('tabindex', '-1');
        if (!decision) status.focus();
      }
    }
  }

  input.addEventListener('input', () => {
    clearResult();
    updateForm();
  });
  input.addEventListener('keydown', (event) => {
    if (event.key === 'Enter' && !event.shiftKey && !event.isComposing) {
      event.preventDefault();
      if (cited.size) return;
      get('form').requestSubmit();
    }
  });
  stop.addEventListener('click', () => {
    resetPending();
    input.focus();
  });
  get('close').addEventListener('click', close);
  dialog.addEventListener('cancel', close);
  dialog.addEventListener('close', () => { if (!dialog.open) close(); });
  // A history page can reveal a recall missed while offline. Only invalidate
  // displayed evidence here. A pending response checks its own citations in show().
  function checkSources() {
    for (const id of cited) {
      if (sourceUnavailable(id)) {
        invalidate(id);
        break;
      }
    }
  }

  return { sync, close, invalidate, checkSources };
}
