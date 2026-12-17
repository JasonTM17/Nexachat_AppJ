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
    unavailable: 'Hiện không thể dùng AI trong cuộc trò chuyện này.',
    consent: 'Hãy kiểm tra cài đặt quyền riêng tư AI trong ứng dụng rồi thử lại.',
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
    unavailable: 'AI is currently unavailable for this chat.',
    consent: 'Check your AI privacy settings in the app and try again.',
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
export function initChatAsk({ doc, client, currentChat, sourceRow, sourceUnavailable, canLoadSource, loadSource, onError }) {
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

  function clearResult() {
    lookup = null;
    result.removeAttribute('aria-busy');
    result.replaceChildren();
    cited.clear();
    status.textContent = '';
    submit.textContent = text.ask;
  }

  function updateForm() {
    get('count').textContent = `${input.value.length} / 500`;
    input.readOnly = Boolean(pending);
    submit.disabled = Boolean(pending) || !input.value.trim() || input.value.length > 500;
    submit.hidden = Boolean(pending);
    stop.hidden = !pending;
    examples.hidden = input.value.length > 0;
  }

  function reset() {
    pending?.abort();
    pending = null;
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
    const time = Date.parse(sentAt);
    const date = Number.isFinite(time)
      ? new Intl.DateTimeFormat(text === copy.vi ? 'vi-VN' : 'en-US', { dateStyle: 'short', timeStyle: 'short' }).format(time) : '';
    append(item, 'strong', [senderName || text.message, date, role === 'CONTEXT' && text.context].filter(Boolean).join(' · '));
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
      else if (reason === 'CONSENT_REQUIRED') status.textContent = text.consent;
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
  }

  function invalidate(id) {
    if (!scope || !(pending || cited.has(id))) return;
    resetPending();
    status.textContent = text.changed;
    submit.textContent = text.retry;
  }

  function resetPending() {
    pending?.abort();
    pending = null;
    clearResult();
    updateForm();
  }

  get('form').addEventListener('submit', async (event) => {
    event.preventDefault();
    if (!dialog.open || !scope || currentChat()?.id !== scope.id || submit.disabled) return;
    if (cited.size) return fill('');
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
      if (code === 'AI_CONSENT_REQUIRED') status.textContent = text.consent;
      else if ([403, 404, 409].includes(error.status)) status.textContent = text.unavailable;
      else status.textContent = error.status === 429 ? text.busy : text.error;
      submit.textContent = text.retry;
    } finally {
      if (pending === controller) {
        pending = null;
        updateForm();
        status.setAttribute('tabindex', '-1');
        status.focus();
      }
    }
  });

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
