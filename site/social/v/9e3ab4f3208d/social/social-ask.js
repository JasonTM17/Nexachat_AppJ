import { resolveCopy } from './i18n/registry.js';
import { formatAbsoluteTime, formatRelativeTime } from './relative-time.js';
import { ASK_CHROME } from './chat/ui/ask-chrome.js';

const copy = {
  vi: {
    ...ASK_CHROME.vi,
    title: 'Hỏi về cuộc trò chuyện', close: 'Đóng', stop: 'Dừng chờ',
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
    disclosure: 'Quyền này áp dụng cho cả tài khoản khi hỏi đáp, tóm tắt và dịch. Nhà cung cấp AI có thể nhận câu hỏi, tin nhắn liên quan của bạn và người khác, cùng nguyên văn tin cần dịch (tin cần dịch và bảng thuật ngữ không được che; câu hỏi, trích đoạn và ngữ cảnh tóm tắt được che một số thông tin). Bạn có thể tắt tại đây bất cứ lúc nào.',
    approve: 'Cho phép AI bên ngoài', approveRetry: 'Cho phép và hỏi lại', revoke: 'Tắt AI bên ngoài',
    cancel: 'Giữ nguyên', back: 'Quay lại', reload: 'Kiểm tra lại',
    checkFailed: 'Chưa xác nhận được cài đặt. Hãy kiểm tra lại trước khi tiếp tục.',
    error: 'Chưa nhận được câu trả lời. Vui lòng thử lại.',
    none: 'Chưa tìm thấy tin nhắn đủ để trả lời. Hãy thêm tên, ngày hoặc từ khóa.',
    lowScore: 'Chưa tìm thấy đoạn trò chuyện nào đủ rõ để trả lời. Hãy nhắc lại tên người, sự kiện hoặc mốc thời gian.',
    contextSuppressed: 'Chưa tìm thấy câu trả lời vì một số tin nhắn liên quan đã bị ẩn hoặc loại khỏi nguồn trả lời.',
    transient: 'Chưa nhận được câu trả lời kịp lúc. Vui lòng thử lại.',
    providerError: 'Chưa nhận được câu trả lời từ AI lúc này. Vui lòng thử lại.',
    blocked: 'Câu hỏi có dấu hiệu bỏ qua quy tắc an toàn nên đã bị chặn.',
    omitted: 'Một số tin nhắn không được dùng để trả lời.',
    redacted: 'Đã ẩn nội dung nhạy cảm.', sources: 'Tin nhắn nguồn',
    LLM: 'Câu trả lời của AI', EXTRACTIVE: 'Trích từ tin nhắn', CACHE: 'Câu trả lời đã lưu',
    cacheFromAi: 'Câu trả lời đã lưu · từ AI', cacheFromMessages: 'Câu trả lời đã lưu · trích từ tin nhắn',
    message: 'Tin nhắn', context: 'Ngữ cảnh', jump: 'Đến tin nhắn',
    loadError: 'Chưa tải được tin nhắn. Chọn lại nguồn để thử lại.',
    load: 'Tải và xem tin nhắn', finding: 'Đang tải tin nhắn cũ…',
    more: 'Chưa tới tin nhắn này. Chọn lại nguồn để tải thêm.',
    outside: 'Tin nhắn chưa được tải', changed: 'Tin nhắn đã thay đổi. Hãy hỏi lại để xem kết quả mới.',
    basedOn: 'Dựa trên {n} tin nhắn', basedOnOne: 'Dựa trên 1 tin nhắn',
    sourceLabel: 'Nguồn {n}', markerLabel: 'Nguồn {n}: mở tin nhắn',
    noPreview: 'Chưa có bản xem trước', degraded: 'Câu trả lời có thể chưa đầy đủ.',
    followupLabel: 'Hỏi tiếp:', tryLabel: 'Thử hỏi:',
    clarifyHint: 'Bạn muốn hỏi về thời gian, địa điểm, người phụ trách hay việc cần làm?',
    clarifyContext: 'Bạn có thể hỏi về một tin nhắn cụ thể hoặc kiểm tra lại cài đặt AI trong cuộc trò chuyện này.',
    fallbackFollowups: ['Còn chi tiết nào khác không?', 'Ai đã nêu thông tin này?', 'Có việc gì cần làm tiếp theo?'],
    fallbackClarify: ['Việc đó diễn ra khi nào?', 'Việc đó diễn ra ở đâu?', 'Ai phụ trách việc đó?', 'Có việc gì cần làm tiếp theo?'],
  },
  en: {
    ...ASK_CHROME.en,
    title: 'Ask about this chat', close: 'Close', stop: 'Stop waiting',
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
    disclosure: 'This account setting covers questions, summaries and translation. An AI provider may receive your question, relevant messages from you and others, and the full text you ask to translate (the translated message and glossary are not masked; question, excerpt and summary context are partially masked). You can turn this off here at any time.',
    approve: 'Allow external AI', approveRetry: 'Allow and ask again', revoke: 'Turn off external AI',
    cancel: 'Keep settings', back: 'Go back', reload: 'Check again',
    checkFailed: 'Couldn’t confirm your setting. Check again before continuing.',
    error: 'Couldn’t get an answer. Please try again.',
    none: 'There isn’t enough evidence in this chat. Try a name, date or keyword.',
    lowScore: 'No message matched closely enough to answer. Try naming the person, event or time.',
    contextSuppressed: 'No answer yet: some related messages were hidden or left out of the sources.',
    transient: 'Couldn’t get an answer in time. Please try again.',
    providerError: 'Couldn’t get an answer from AI right now. Please try again.',
    blocked: 'This question looks like an attempt to bypass safety rules and was blocked.',
    omitted: 'Some messages were excluded from this answer.',
    redacted: 'Sensitive content was hidden.', sources: 'Source messages',
    LLM: 'AI answer', EXTRACTIVE: 'From messages', CACHE: 'Saved answer',
    cacheFromAi: 'Saved answer · from AI', cacheFromMessages: 'Saved answer · from messages',
    message: 'Message', context: 'Context', jump: 'Go to message',
    loadError: 'Couldn’t load the message. Select the source to retry.',
    load: 'Load and view message', finding: 'Loading earlier messages…',
    more: 'Message not loaded yet. Select the source again to load more.',
    outside: 'Message not loaded', changed: 'Messages changed. Ask again for an updated answer.',
    basedOn: 'Based on {n} messages', basedOnOne: 'Based on 1 message',
    sourceLabel: 'Source {n}', markerLabel: 'Source {n}: open message',
    noPreview: 'No preview available', degraded: 'This answer may be incomplete.',
    followupLabel: 'Ask next:', tryLabel: 'Try asking:',
    clarifyHint: 'Are you asking about when, where, who is responsible, or what to do next?',
    clarifyContext: 'Try asking about a specific message or check the AI settings for this chat.',
    fallbackFollowups: ['Any other details?', 'Who mentioned this?', 'What are the next steps?'],
    fallbackClarify: ['When did that happen?', 'Where did that happen?', 'Who is responsible?', 'What are the next steps?'],
  },
};

const CLARIFY_REASONS = new Set(['NO_EVIDENCE', 'LOW_SCORE', 'CONTEXT_SUPPRESSED']);
const PROVIDER_REASONS = new Set(['PROVIDER_ERROR', 'BULKHEAD_REJECTED', 'IN_PROGRESS', 'SINGLE_FLIGHT_TIMEOUT', 'RATE_LIMITED', 'EXTERNAL_AI_UNAVAILABLE', 'PROVIDER_UNAVAILABLE']);
const TRANSIENT_REASONS = new Set(['TIMEOUT']);

// The dialog owns just one question. Never restore an answer into a new dialog,
// even if the user returns to the same conversation before the response arrives.
export function initChatAsk({
  doc, client, currentChat, setExclusion, sourceRow, sourceUnavailable, canLoadSource, loadSource, onError,
  setTimer = (fn, ms) => setTimeout(fn, ms), clearTimer = (id) => clearTimeout(id),
}) {
  const get = (id) => doc.getElementById(`chat-ask${id ? '-' + id : ''}`);
  const dialog = get('');
  const win = doc.defaultView || null;
  const viewport = win?.visualViewport || null;
  const trigger = get('open');
  const input = get('input');
  const submit = get('submit');
  const stop = get('stop');
  const status = get('status');
  const result = get('result');
  const examples = get('examples');
  const followups = get('followups');
  const newQuestion = get('new');
  let text = copy.vi;
  let scope = null;
  let pending = null;
  let lookup = null;
  const cited = new Set();
  let hasAnswer = false;
  let lastQuestion = '';
  let lastFailed = false;
  // Answered questions only stay verified for 15 minutes and are bound to the
  // exact question, answer and receipt returned by the server.
  const MAX_PRIOR_TURNS = 3;
  let priorTurns = [];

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

  function refreshSubmitLabel() {
    if (retrySeconds > 0) {
      submit.textContent = retryWaitLabel(retrySeconds);
      return;
    }
    if (lastFailed) {
      submit.textContent = text.retry;
      return;
    }
    if (hasAnswer) {
      submit.textContent = input.value.trim() === lastQuestion ? text.again : text.ask;
      return;
    }
    submit.textContent = text.ask;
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

  function cleanServerText(value, maxChars) {
    if (typeof value !== 'string') return '';
    let clean = value.replace(/[\u0000-\u001F\u007F]+/g, ' ').replace(/\s+/g, ' ').trim();
    clean = clean.replace(/<[^>]*>/g, ' ').replace(/https?:\/\/\S+/gi, ' ').replace(/\s+/g, ' ').trim();
    return clean.length > maxChars ? clean.slice(0, maxChars).trim() : clean;
  }

  function cleanQuestions(value, limit) {
    if (!Array.isArray(value)) return [];
    const out = [];
    for (const item of value) {
      const clean = cleanServerText(item, 120);
      if (!clean || out.includes(clean)) continue;
      out.push(clean);
      if (out.length >= limit) break;
    }
    return out;
  }

  function basedOnText(count) {
    return count === 1 && text.basedOnOne ? text.basedOnOne : text.basedOn.replace('{n}', String(count));
  }

  function clearFollowups() {
    if (!followups) return;
    followups.replaceChildren();
    followups.hidden = true;
  }

  function renderFollowups(questions, label) {
    if (!followups) return;
    const clean = cleanQuestions(questions, 4);
    if (!clean.length || !label) {
      clearFollowups();
      return;
    }
    const heading = doc.createElement('p');
    heading.className = 'chat-ask-followup-label';
    heading.id = 'chat-ask-followup-label';
    heading.textContent = label;
    const group = doc.createElement('div');
    group.className = 'chat-ask-chips';
    group.setAttribute('role', 'group');
    group.setAttribute('aria-labelledby', 'chat-ask-followup-label');
    for (const question of clean) {
      group.append(button(question, () => fill(question), 'chat-ask-chip'));
    }
    followups.replaceChildren(heading, group);
    followups.hidden = false;
  }

  function discardDisplayedAnswer() {
    lookup = null;
    result.removeAttribute('aria-busy');
    result.replaceChildren();
    cited.clear();
    clearFollowups();
    hasAnswer = false;
    lastQuestion = '';
    priorTurns = [];
  }

  function clearResult() {
    lookup = null;
    result.removeAttribute('aria-busy');
    result.replaceChildren();
    cited.clear();
    clearFollowups();
    hasAnswer = false;
    lastQuestion = '';
    lastFailed = false;
    priorTurns = [];
    status.textContent = '';
    refreshSubmitLabel();
  }

  function rememberTurn(question, data) {
    const receipt = typeof data?.historyReceipt === 'string' ? data.historyReceipt : '';
    const answer = typeof data?.answer === 'string' ? data.answer : '';
    if (!question || !receipt.trim() || !answer.trim()) return;
    priorTurns = priorTurns.filter((turn) => turn.question !== question);
    priorTurns.push({ question, answer, receipt });
    if (priorTurns.length > MAX_PRIOR_TURNS) priorTurns = priorTurns.slice(-MAX_PRIOR_TURNS);
  }

  function updateForm() {
    get('count').textContent = `${input.value.length} / 500`;
    manage.hidden = !client.getAiPrivacy || Boolean(decision);
    exclusion.hidden = !client.getChatAiExclusion || Boolean(decision);
    exclusion.disabled = Boolean(pending) || privacySaving(true);
    manage.disabled = Boolean(pending) || privacySaving(false);
    // Keep the composer editable while an answer loads so a follow-up can be
    // typed without closing the mobile keyboard; only the privacy panel locks it.
    input.readOnly = Boolean(decision);
    submit.disabled = Boolean(pending || decision) || retrySeconds > 0 || !input.value.trim() || input.value.length > 500;
    submit.hidden = Boolean(pending || decision);
    stop.hidden = !pending;
    examples.hidden = Boolean(decision) || input.value.length > 0;
    if (newQuestion) {
      newQuestion.textContent = text.newQuestion;
      newQuestion.disabled = Boolean(pending || decision);
      newQuestion.hidden = Boolean(pending || decision)
        || !(hasAnswer || (followups && followups.children.length) || input.value.trim() || status.textContent);
    }
    for (const chip of examples ? examples.querySelectorAll('button') : []) {
      chip.disabled = Boolean(pending || decision);
    }
    if (followups) {
      for (const chip of followups.querySelectorAll('.chat-ask-chip')) {
        chip.disabled = Boolean(pending || decision);
      }
    }
    refreshSubmitLabel();
  }

  function syncViewport() {
    if (!dialog.open || !dialog.style) return;
    const height = Math.round(Number(viewport?.height) || Number(win?.innerHeight) || 0);
    if (height > 0) {
      dialog.style.maxHeight = `${Math.max(240, height - 24)}px`;
    }
    const keyboard = viewport && win?.innerHeight
      ? Math.max(0, Math.round(win.innerHeight - viewport.height)) : 0;
    if (keyboard > 0) {
      // Keep the centered modal inside the visual viewport above the mobile keyboard.
      dialog.style.marginBottom = `${keyboard}px`;
    } else if (dialog.style.removeProperty) {
      dialog.style.removeProperty('margin-bottom');
    } else {
      dialog.style.marginBottom = '';
    }
  }

  function bindViewport() {
    viewport?.addEventListener?.('resize', syncViewport);
    viewport?.addEventListener?.('scroll', syncViewport);
    win?.addEventListener?.('resize', syncViewport);
    syncViewport();
  }

  function unbindViewport() {
    viewport?.removeEventListener?.('resize', syncViewport);
    viewport?.removeEventListener?.('scroll', syncViewport);
    win?.removeEventListener?.('resize', syncViewport);
    if (dialog.style) {
      if (dialog.style.removeProperty) {
        dialog.style.removeProperty('max-height');
        dialog.style.removeProperty('margin-bottom');
      } else {
        dialog.style.maxHeight = '';
        dialog.style.marginBottom = '';
      }
    }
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
    unbindViewport();
    get('thread').textContent = '';
    get('privacy').textContent = '';
    if (dialog.open) dialog.close();
  }

  let chromeSynced = false;
  function sync(language) {
    const next = resolveCopy(copy, language, 'ask');
    const chat = currentChat();
    const languageChanged = next !== text;
    if (languageChanged) clearRetryWait();
    if (scope && (languageChanged || chat?.id !== scope.id || chat?.optedOut !== scope.optedOut)) close();
    text = next;
    // Only touch the static localized labels when the language changes (or on
    // first sync); message/presence renders call this repeatedly with the same
    // language and only need the trigger visibility refreshed.
    if (!chromeSynced || languageChanged) {
      chromeSynced = true;
      get('label').textContent = text.ask;
      trigger.title = text.ask;
      trigger.setAttribute('aria-label', text.ask);
      result.setAttribute('role', 'region');
      result.setAttribute('aria-label', text.answerLabel);
      if (newQuestion) newQuestion.textContent = text.newQuestion;
    }
    trigger.hidden = !chat || !client.askConversation || !dialog.showModal;
  }

  function fill(question) {
    if (pending || decision) return;
    clearRetryWait();
    lastFailed = false;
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
    const items = [text.directExamples[0]];
    if (chat?.hasAttachments || chat?.hasLinks) items.push(text.directMediaExample);
    items.push(peerQuestion);
    return items;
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
    result.setAttribute('role', 'region');
    result.setAttribute('aria-label', text.answerLabel);
    if (newQuestion) newQuestion.textContent = text.newQuestion;
    const suggestions = buildSuggestions(chat);
    examples.replaceChildren(...suggestions.map((question) => button(question, () => fill(question))));
    reset();
    dialog.showModal();
    bindViewport();
    input.focus();
  });

  function button(label, action, className) {
    const node = doc.createElement('button');
    node.type = 'button';
    node.textContent = label;
    if (className) node.className = className;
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

  function collectCitations(data) {
    const raw = Array.isArray(data?.citations) ? data.citations : [];
    const items = [];
    for (let index = 0; index < raw.length; index += 1) {
      const citation = raw[index];
      if (typeof citation?.messageId !== 'string' || !citation.messageId.trim()) continue;
      items.push({ citation, number: index + 1 });
    }
    return items;
  }

  function fillInline(element, value, byNumber) {
    if (!byNumber || byNumber.size === 0) {
      element.textContent = value;
      return;
    }
    const pattern = /\[(\d{1,2})\]/g;
    let last = 0;
    let matched = false;
    let match;
    while ((match = pattern.exec(value))) {
      const number = Number(match[1]);
      const citation = byNumber.get(number);
      if (!citation) continue;
      matched = true;
      if (match.index > last) {
        const before = doc.createElement('span');
        before.textContent = value.slice(last, match.index);
        element.append(before);
      }
      const marker = doc.createElement('button');
      marker.type = 'button';
      marker.className = 'chat-ask-marker';
      marker.textContent = `[${number}]`;
      const who = citation.senderName ? `: ${citation.senderName}` : '';
      marker.setAttribute('aria-label', `${text.markerLabel.replace('{n}', String(number))}${who}`);
      marker.addEventListener('click', () => { void activateCitation(marker, citation); });
      element.append(marker);
      last = match.index + match[0].length;
    }
    if (!matched) {
      element.textContent = value;
      return;
    }
    if (last < value.length) {
      const rest = doc.createElement('span');
      rest.textContent = value.slice(last);
      element.append(rest);
    }
  }

  function appendAnswerBody(container, rawAnswer, byNumber) {
    const lines = String(rawAnswer).replace(/\r\n?/g, '\n').split('\n');
    let list = null;
    for (const rawLine of lines) {
      const line = rawLine.replace(/\s+$/, '');
      if (!line.trim()) {
        list = null;
        continue;
      }
      const bullet = /^\s*(?:•\s*|-\s+)(.+)$/.exec(line);
      if (bullet) {
        if (!list) {
          list = doc.createElement('ul');
          list.className = 'chat-ask-points';
          container.append(list);
        }
        const item = doc.createElement('li');
        fillInline(item, bullet[1].trim(), byNumber);
        list.append(item);
      } else {
        list = null;
        const paragraph = doc.createElement('p');
        paragraph.className = 'chat-ask-answer-line';
        fillInline(paragraph, line.trim(), byNumber);
        container.append(paragraph);
      }
    }
    if (!container.children.length) {
      const paragraph = doc.createElement('p');
      paragraph.className = 'chat-ask-answer-line';
      fillInline(paragraph, String(rawAnswer).trim(), byNumber);
      container.append(paragraph);
    }
  }

  function answerNotices(data) {
    const notices = [];
    if (data?.degradationReason || data?.provenance?.degradationReason) notices.push(text.degraded);
    if (data?.contextOmitted || data?.evidenceOmitted || data?.retrievalAffected) notices.push(text.omitted);
    if (data?.sensitiveContentRedacted) notices.push(text.redacted);
    return notices;
  }

  async function activateCitation(item, citation) {
    const { messageId } = citation;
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
  }

  function source(citation, number) {
    const { messageId, senderName, snippet, sentAt, role } = citation;
    const loaded = sourceRow(messageId);
    const available = loaded || canLoadSource(citation.seq);
    const preview = typeof snippet === 'string' && snippet.trim() ? snippet : text.noPreview;
    let item;
    if (available) {
      item = button('', () => { void activateCitation(item, citation); });
    } else {
      item = doc.createElement('div');
    }
    item.className = 'chat-ask-source';
    const lang = text === copy.vi ? 'vi' : 'en';
    const date = formatRelativeTime(sentAt, lang);
    const metaText = [senderName || text.message, date, role === 'CONTEXT' && text.context].filter(Boolean).join(' · ');
    const head = doc.createElement('span');
    head.className = 'chat-ask-source-head';
    const badge = doc.createElement('span');
    badge.className = 'chat-ask-source-index';
    badge.textContent = String(number);
    badge.setAttribute('aria-hidden', 'true');
    head.append(badge);
    const heading = append(head, 'strong', metaText);
    const fullTime = formatAbsoluteTime(sentAt, lang);
    if (fullTime) {
      heading.title = fullTime;
      heading.setAttribute('title', fullTime);
    }
    item.append(head);
    append(item, 'span', preview);
    const actionText = loaded ? text.jump + ' →' : available ? text.load : text.outside;
    append(item, 'small', actionText);
    if (available) {
      item.setAttribute('aria-label', [text.sourceLabel.replace('{n}', String(number)), metaText, preview, actionText].filter(Boolean).join(' · '));
    }
    result.append(item);
  }

  function renderAnswer(data, question, items) {
    result.replaceChildren();
    cited.clear();
    result.removeAttribute('aria-busy');
    const byNumber = new Map();
    const unique = [];
    const seen = new Set();
    for (const { citation, number } of items) {
      byNumber.set(number, citation);
      cited.add(citation.messageId);
      if (seen.has(citation.messageId)) continue;
      seen.add(citation.messageId);
      unique.push({ citation, number });
    }
    if (question) {
      const asked = append(result, 'p', question);
      asked.className = 'chat-ask-question';
    }
    const card = doc.createElement('div');
    card.className = 'chat-ask-answer-card';
    const meta = doc.createElement('div');
    meta.className = 'chat-ask-meta';
    const originMode = typeof data?.provenance?.originMode === 'string'
      ? data.provenance.originMode.toUpperCase() : '';
    const cacheLabel = originMode === 'LLM' ? text.cacheFromAi
      : originMode === 'EXTRACTIVE' ? text.cacheFromMessages : text.CACHE;
    const chip = append(meta, 'span', data.mode === 'CACHE' ? (cacheLabel || text.CACHE) : (text[data.mode] || text.LLM));
    chip.className = 'chat-ask-mode-chip';
    chip.dataset.mode = data.mode;
    const count = append(meta, 'span', basedOnText(unique.length));
    count.className = 'chat-ask-evidence-count';
    card.append(meta);
    const answer = doc.createElement('div');
    answer.className = 'chat-ask-answer';
    answer.setAttribute('dir', 'auto');
    appendAnswerBody(answer, data.answer, byNumber);
    card.append(answer);
    const notices = answerNotices(data);
    if (notices.length) {
      const list = doc.createElement('ul');
      list.className = 'chat-ask-notices';
      for (const notice of notices) {
        const entry = append(list, 'li', notice);
        entry.className = 'chat-ask-notice';
      }
      card.append(list);
    }
    result.append(card);
    const heading = append(result, 'h4', text.sources);
    heading.className = 'chat-ask-sources-heading';
    for (const { citation, number } of unique) source(citation, number);
    hasAnswer = true;
    lastQuestion = question || '';
  }

  function show(data, question) {
    const mode = data?.mode;
    const reason = typeof data?.notFoundReason === 'string' ? data.notFoundReason.toUpperCase() : null;
    const items = collectCitations(data);
    if (mode === 'NOT_FOUND') {
      lastFailed = true;
      // Never leave the previous question's answer on screen under a status
      // that belongs to a different (or privacy-suppressed) question.
      if ((hasAnswer && question !== lastQuestion)
          || reason === 'CONSENT_REQUIRED' || reason === 'CONTEXT_CHANGED') {
        discardDisplayedAnswer();
      }
      clearFollowups();
      if (reason === 'RAG_DISABLED') status.textContent = text.unavailable;
      else if (reason === 'CONSENT_REQUIRED') {
        priorTurns = [];
        status.textContent = text.consent;
        void reviewPrivacy(true);
      } else if (reason === 'CONTEXT_CHANGED') {
        priorTurns = [];
        status.textContent = text.changed;
      }
      else if (reason === 'PROMPT_INJECTION') status.textContent = text.blocked;
      else if (CLARIFY_REASONS.has(reason) || (!reason && data?.retryable !== true)) {
        const base = reason === 'LOW_SCORE' ? text.lowScore
          : reason === 'CONTEXT_SUPPRESSED' ? text.contextSuppressed
          : text.none;
        const fallbackHint = reason === 'CONTEXT_SUPPRESSED' ? text.clarifyContext : text.clarifyHint;
        const hint = cleanServerText(data?.clarificationHint, 240) || fallbackHint;
        const suggested = cleanQuestions(data?.suggestedQuestions, 3);
        const chips = suggested.length ? suggested : (text.fallbackClarify || []);
        status.textContent = base + (hint ? ' ' + hint : '');
        renderFollowups(chips, text.tryLabel);
      } else if (TRANSIENT_REASONS.has(reason)) status.textContent = text.transient;
      else if (PROVIDER_REASONS.has(reason)) status.textContent = text.providerError;
      else status.textContent = data?.retryable === true ? text.transient : text.none;
    } else if (['LLM', 'EXTRACTIVE', 'CACHE'].includes(mode)
        && typeof data?.answer === 'string' && data.answer.trim() && items.length) {
      if (items.some(({ citation }) => sourceUnavailable(citation.messageId))) {
        lastFailed = true;
        priorTurns = [];
        if (!hasAnswer) clearFollowups();
        status.textContent = text.changed;
        refreshSubmitLabel();
        return;
      }
      rememberTurn(question, data);
      renderAnswer(data, question, items);
      const suggested = cleanQuestions(data?.suggestedQuestions, 3);
      renderFollowups(suggested.length ? suggested : (text.fallbackFollowups || []), text.followupLabel);
      lastFailed = false;
      status.textContent = text[mode];
      if (data?.degradationReason || data?.provenance?.degradationReason) status.textContent += ' ' + text.degraded;
    } else {
      lastFailed = true;
      if (!hasAnswer) clearFollowups();
      status.textContent = text.error;
    }
    if (data?.contextOmitted || data?.evidenceOmitted || data?.retrievalAffected) status.textContent += ' ' + text.omitted;
    if (data?.sensitiveContentRedacted) status.textContent += ' ' + text.redacted;
    if (mode === 'NOT_FOUND' && data.retryable === true) {
      startRetryWait(parseRetryAfter(data.retryAfterSeconds));
    }
    refreshSubmitLabel();
  }

  function invalidate(id) {
    if (!scope || !(pending || cited.has(id))) return;
    resetPending();
    status.textContent = text.changed;
    lastFailed = true;
    refreshSubmitLabel();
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

  newQuestion?.addEventListener('click', () => {
    if (!dialog.open || pending || decision) return;
    reset();
    input.focus();
  });

  async function ask() {
    if (!dialog.open || !scope || currentChat()?.id !== scope.id || submit.disabled) return;
    const question = input.value.trim();
    if (hasAnswer && !lastFailed && question === lastQuestion) {
      // "Ask another question" keeps the current answer visible until a new one arrives.
      input.focus();
      input.select?.();
      return;
    }
    clearRetryWait();
    const controller = new AbortController();
    pending = controller;
    // Keep any answered question/answer visible while the next answer loads.
    // Leave focus in the composer so the soft keyboard stays open and the next
    // question can be typed while the answer is still loading.
    updateForm();
    status.textContent = text.loading;
    syncViewport();
    try {
      const verifiedPriorTurns = priorTurns
        .filter((turn) => turn.question !== question)
        .slice(-MAX_PRIOR_TURNS);
      const answer = await client.askConversation(scope.id, question, {
        signal: controller.signal, verifiedPriorTurns,
      });
      if (pending !== controller || !dialog.open || currentChat()?.id !== scope?.id) return;
      show(answer, question);
    } catch (error) {
      if (pending !== controller || !dialog.open || currentChat()?.id !== scope?.id || onError(error)) return;
      const code = error.payload?.error?.code;
      lastFailed = true;
      if ((hasAnswer && question !== lastQuestion) || code === 'AI_CONSENT_REQUIRED') {
        discardDisplayedAnswer();
      }
      if (!hasAnswer) clearFollowups();
      if (code === 'AI_CONSENT_REQUIRED') {
        status.textContent = text.consent;
        void reviewPrivacy(true);
      }
      else if ([403, 404, 409].includes(error.status)) status.textContent = text.unavailable;
      else status.textContent = error.status === 429 ? text.busy : text.error;
      refreshSubmitLabel();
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
        const active = doc.activeElement;
        if (!decision && (!active || active === stop || active === doc.body)) status.focus();
      }
    }
  }

  input.addEventListener('input', () => {
    updateForm();
  });
  input.addEventListener('keydown', (event) => {
    if (event.key === 'Enter' && !event.shiftKey && !event.isComposing) {
      event.preventDefault();
      get('form').requestSubmit();
    }
  });
  stop.addEventListener('click', () => {
    if (!pending) return;
    if (!hasAnswer) {
      resetPending();
      input.focus();
      return;
    }
    clearRetryWait();
    pending.abort();
    pending = null;
    lastFailed = false;
    status.textContent = '';
    updateForm();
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
