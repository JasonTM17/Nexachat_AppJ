package com.nexachat.feature.chat.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.core.database.entity.MessageTranslationEntity;
import com.nexachat.core.network.dto.TranslateBatchResponse;
import com.nexachat.core.network.dto.TranslatePrefsDto;
import com.nexachat.core.network.dto.TranslateResponseDto;
import com.nexachat.core.network.dto.TranslationGlossaryDto;
import com.nexachat.data.support.ChatMessage;
import com.nexachat.data.repository.SettingsRepository;
import com.nexachat.data.repository.TranslationRepository;
import com.nexachat.feature.chat.viewmodel.ChatViewModel.TranslatePrefsState;
import io.reactivex.rxjava3.android.schedulers.AndroidSchedulers;
import io.reactivex.rxjava3.core.Flowable;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.disposables.CompositeDisposable;
import io.reactivex.rxjava3.disposables.SerialDisposable;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import com.nexachat.feature.chat.viewmodel.TranslationUiState;
/**
 * Translation state for one conversation. Observes account defaults, reconciles
 * message changes with cached translations and owns requests until the VM clears.
 */
public final class ChatTranslations {
    private final String conversationId;
    private final Supplier<List<ChatMessage>> visibleMessages;
    @Nullable private final SettingsRepository settingsRepository;
    private final CompositeDisposable disposables = new CompositeDisposable();
    @Nullable private final TranslationRepository translationRepository;
    private final MutableLiveData<Map<String, TranslationUiState>> translationStates =
            new MutableLiveData<>(Map.of());
    private final MutableLiveData<TranslatePrefsState> translatePrefsState =
            new MutableLiveData<>(new TranslatePrefsState());
    /** Account-level default resolved from user settings; null until loaded. */
    @Nullable private String accountTargetLang;
    private final SerialDisposable accountTargetLangSubscription =
            new SerialDisposable();
    private long accountTargetLangGeneration;
    /** Messages already submitted to auto-translate this session. */
    private final Set<String> autoTranslateRequested = new HashSet<>();
    private int translationGeneration;
    private static final long TRANSLATION_CACHE_MAX_AGE_MILLIS = 30L * 24 * 60 * 60 * 1000;
    private boolean translationSweepDone;
    private boolean prefsFetchInFlight;

    public ChatTranslations(String conversationId, @Nullable TranslationRepository repository,
            @Nullable SettingsRepository settings, Supplier<List<ChatMessage>> visibleMessages) {
        this.conversationId = conversationId;
        this.translationRepository = repository;
        this.settingsRepository = settings;
        this.visibleMessages = visibleMessages;
        disposables.add(accountTargetLangSubscription);
    }

    public void dispose() {
        disposables.dispose();
    }

    /** Per-message translation UI states keyed by message id. */
    public LiveData<Map<String, TranslationUiState>> getTranslations() {
        return translationStates;
    }

    /** Auto-translate + target-language state used by the settings dialog. */
    public LiveData<TranslatePrefsState> getTranslatePrefsState() {
        return translatePrefsState;
    }

    /**
     * Loads the per-conversation translate prefs and seeds the cache pass. Warm opens apply the
     * memoized server prefs synchronously (auto-translate works right away, no REST call); a
     * missing entry fetches once and a stale entry refreshes in the background while the cached
     * values stay applied.
     */
    public void loadTranslatePrefs() {
        if (conversationId.isBlank() || translationRepository == null) return;
        subscribeAccountTargetLang();
        TranslationRepository.CachedTranslatePrefs cached =
                translationRepository.cachedTranslatePrefs(conversationId);
        if (cached != null) {
            translatePrefsState.setValue(currentTranslatePrefsState()
                    .withLoading(false)
                    .withAutoTranslate(cached.autoTranslate())
                    .withTargetLang(cached.targetLang())
                    .withError(null));
            seedCachedTranslations();
            if (cached.fresh()) {
                return;
            }
        } else {
            translatePrefsState.setValue(currentTranslatePrefsState().withLoading(true));
        }
        if (prefsFetchInFlight) {
            return;
        }
        prefsFetchInFlight = true;
        disposables.add(translationRepository.getPrefs(conversationId)
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                        result -> {
                            prefsFetchInFlight = false;
                            TranslatePrefsState state = currentTranslatePrefsState()
                                    .withLoading(false);
                            if (result instanceof Result.Success<?> success) {
                                TranslatePrefsDto dto =
                                        (TranslatePrefsDto)
                                                success.getValue();
                                translationRepository.rememberTranslatePrefs(conversationId,
                                        dto.isAutoTranslate(), dto.getTargetLang());
                                translatePrefsState.setValue(state
                                        .withAutoTranslate(dto.isAutoTranslate())
                                        .withTargetLang(dto.getTargetLang())
                                        .withError(null));
                                seedCachedTranslations();
                            } else if (result instanceof Result.Failure<?> failure) {
                                translatePrefsState.setValue(state.withError(failure.getError()));
                            }
                        },
                        error -> {
                            prefsFetchInFlight = false;
                            translatePrefsState.setValue(currentTranslatePrefsState()
                                    .withLoading(false).withError(new ApiError.Network(error.getMessage())));
                        }));
    }

    /** Keeps the account-default target language in sync with local settings changes. */
    private void subscribeAccountTargetLang() {
        if (settingsRepository == null) return;
        Flowable<String> prefStream =
                settingsRepository.getTranslateTargetLang();
        if (prefStream == null) return;
        String expectedConversationId = conversationId;
        long token = ++accountTargetLangGeneration;
        accountTargetLangSubscription.set(prefStream
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(lang -> {
                    if (token != accountTargetLangGeneration
                            || !expectedConversationId.equals(conversationId)) {
                        return;
                    }
                    String normalized = lang == null || lang.isBlank() ? null : lang;
                    if (!Objects.equals(accountTargetLang, normalized)) {
                        accountTargetLang = normalized;
                        if (currentTranslatePrefsState().getTargetLang() == null) {
                            translationGeneration++;
                            translationStates.setValue(Map.of());
                            autoTranslateRequested.clear();
                            seedCachedTranslations();
                        }
                    }
                }, ignored -> { }));
    }

    /** Effective target language: conversation pref → account pref → app locale. */
    @NonNull
    public String effectiveTargetLang() {
        TranslatePrefsState state = currentTranslatePrefsState();
        if (state.getTargetLang() != null && !state.getTargetLang().isBlank()) {
            return state.getTargetLang();
        }
        if (accountTargetLang != null && !accountTargetLang.isBlank()) {
            return accountTargetLang;
        }
        String app = Locale.getDefault().getLanguage();
        return TranslationLanguages.isSupported(app) ? app : "en";
    }

    /** Manual translate action from the message sheet. */
    public void translateMessage(@NonNull ChatMessage message) {
        if (translationRepository == null || conversationId.isBlank()) return;
        if (!"TEXT".equals(message.getType()) || message.isDeleted() || message.isEncrypted()
                || message.isDecryptFailed() || message.getContent() == null
                || message.getContent().isBlank()) {
            return;
        }
        String target = effectiveTargetLang();
        String messageId = message.getId();
        TranslationUiState request = TranslationUiState.loading(target);
        putTranslation(messageId, request);
        disposables.add(translationRepository.translate(messageId, target)
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                        result -> {
                            if (isCurrentTranslationRequest(messageId, request)) {
                                applyTranslationResult(messageId, target, result);
                            }
                        },
                        error -> {
                            if (isCurrentTranslationRequest(messageId, request)) {
                                putTranslation(messageId, TranslationUiState.error(target, "UNAVAILABLE"));
                            }
                        }));
    }

    private boolean isCurrentTranslationRequest(String messageId, TranslationUiState request) {
        Map<String, TranslationUiState> states = translationStates.getValue();
        return states != null && states.get(messageId) == request;
    }

    /** Show-original toggles the translation block back off for one message. */
    public void showOriginal(@NonNull ChatMessage message) {
        putTranslation(message.getId(), null);
    }

    /** Retry hook used by the bubble error row. */
    public void retryTranslation(@NonNull ChatMessage message) {
        translateMessage(message);
    }

    /** Whether a translation block is currently visible for the message. */
    public boolean isTranslated(@NonNull String messageId) {
        TranslationUiState state = translationStates.getValue() == null
                ? null : translationStates.getValue().get(messageId);
        return state != null;
    }

    private void applyTranslationResult(
            @NonNull String messageId, @NonNull String target,
            @NonNull Result<TranslateResponseDto> result) {
        if (result instanceof Result.Success<?> success) {
            TranslateResponseDto dto =
                    (TranslateResponseDto) success.getValue();
            if (dto.getText() == null) {
                putTranslation(messageId, TranslationUiState.error(target, "UNAVAILABLE"));
            } else {
                putTranslation(messageId, TranslationUiState.ready(
                        dto.getText(), dto.getSourceLang(), target));
            }
        } else if (result instanceof Result.Failure<?> failure) {
            putTranslation(messageId, TranslationUiState.error(
                    target, errorCodeOf(failure.getError())));
        }
    }

    private void putTranslation(@NonNull String messageId, @Nullable TranslationUiState state) {
        Map<String, TranslationUiState> current = translationStates.getValue();
        Map<String, TranslationUiState> next = new LinkedHashMap<>(
                current == null ? Map.of() : current);
        if (state == null) {
            next.remove(messageId);
        } else {
            next.put(messageId, state);
        }
        translationStates.setValue(next);
    }

    /** Toggle for the settings dialog; persists through the server. */
    public void setAutoTranslate(boolean enabled) {
        if (translationRepository == null || conversationId.isBlank()) return;
        TranslatePrefsState before = currentTranslatePrefsState();
        translatePrefsState.setValue(before.withSaving(true)
                .withAutoTranslate(enabled).withError(null));
        disposables.add(translationRepository
                .setPrefs(conversationId, enabled, before.getTargetLang())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                        result -> {
                            TranslatePrefsState state = currentTranslatePrefsState()
                                    .withSaving(false);
                            if (result instanceof Result.Success<?>) {
                                translatePrefsState.setValue(state.withError(null));
                                if (enabled) seedCachedTranslations();
                            } else if (result instanceof Result.Failure<?> failure) {
                                translatePrefsState.setValue(state
                                        .withAutoTranslate(before.getAutoTranslate())
                                        .withError(failure.getError()));
                            }
                        },
                        error -> translatePrefsState.setValue(currentTranslatePrefsState()
                                .withSaving(false)
                                .withAutoTranslate(before.getAutoTranslate())
                                .withError(new ApiError.Network(error.getMessage())))));
    }

    /** Persists the conversation target language override (null clears it). */
    public void setTranslateTargetLang(@Nullable String targetLang) {
        if (translationRepository == null || conversationId.isBlank()) return;
        TranslatePrefsState before = currentTranslatePrefsState();
        translatePrefsState.setValue(before.withSaving(true)
                .withTargetLang(targetLang).withError(null));
        disposables.add(translationRepository
                .setPrefs(conversationId, before.getAutoTranslate(), targetLang)
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(
                        result -> {
                            TranslatePrefsState state = currentTranslatePrefsState()
                                    .withSaving(false);
                            if (result instanceof Result.Success<?>) {
                                translatePrefsState.setValue(state.withError(null));
                                // Shown translations are in the old language: drop them and
                                // load (or auto-translate) the new target.
                                translationGeneration++;
                                translationStates.setValue(Map.of());
                                autoTranslateRequested.clear();
                                seedCachedTranslations();
                            } else if (result instanceof Result.Failure<?> failure) {
                                translatePrefsState.setValue(state
                                        .withTargetLang(before.getTargetLang())
                                        .withError(failure.getError()));
                            }
                        },
                        error -> translatePrefsState.setValue(currentTranslatePrefsState()
                                .withSaving(false)
                                .withTargetLang(before.getTargetLang())
                                .withError(new ApiError.Network(error.getMessage())))));
    }

    /** Glossary read for the editor dialog. */
    @NonNull
    public Single<Result<TranslationGlossaryDto>> loadGlossary() {
        if (translationRepository == null) {
            return Single.just(Result.failure(new ApiError.Unknown("UNAVAILABLE")));
        }
        return translationRepository.getGlossary(conversationId);
    }

    /** Glossary write-through for the editor dialog. */
    @NonNull
    public Single<Result<TranslationGlossaryDto>> saveGlossary(
            @NonNull List<TranslationGlossaryDto.Term> terms) {
        if (translationRepository == null) {
            return Single.just(Result.failure(new ApiError.Unknown("UNAVAILABLE")));
        }
        return translationRepository.putGlossary(conversationId, terms)
                .observeOn(AndroidSchedulers.mainThread())
                .doOnSuccess(result -> {
                    if (result instanceof Result.Success<?>) {
                        // The server keys translations by glossary, so local copies made
                        // under the old glossary would keep serving stale wording.
                        translationGeneration++;
                        translationStates.setValue(Map.of());
                        autoTranslateRequested.clear();
                        disposables.add(translationRepository.invalidateConversation(conversationId)
                                .subscribe(() -> { }, ignored -> { }));
                    }
                });
    }

    /**
     * Seeds visible translations from Room for the current target, then
     * auto-translates missing incoming messages when the pref is on.
     */
    private void seedCachedTranslations() {
        if (translationRepository == null) return;
        if (!translationSweepDone) {
            translationSweepDone = true;
            disposables.add(translationRepository.sweepExpired(TRANSLATION_CACHE_MAX_AGE_MILLIS)
                    .subscribe(() -> { }, ignored -> { }));
        }
        int generation = translationGeneration;
        String target = effectiveTargetLang();
        List<ChatMessage> messages = visibleMessages.get();
        List<String> ids = new ArrayList<>(messages.size());
        for (ChatMessage message : messages) {
            if ("TEXT".equals(message.getType()) && !message.isDeleted()
                    && !message.isEncrypted() && !message.isDecryptFailed()) {
                ids.add(message.getId());
            }
        }
        disposables.add(translationRepository.cachedTranslations(ids, target)
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(cached -> {
                    if (generation != translationGeneration || !target.equals(effectiveTargetLang())) {
                        return;
                    }
                    for (MessageTranslationEntity row : cached) {
                        TranslationUiState existing = translationStates.getValue() == null
                                ? null : translationStates.getValue().get(row.getMessageId());
                        if (existing == null || existing.getStatus() != TranslationUiState.Status.READY) {
                            putTranslation(row.getMessageId(), TranslationUiState.ready(
                                    row.getTranslatedText(), row.getSourceLang(), target));
                        }
                    }
                    maybeAutoTranslate(messages);
                }, ignored -> { }));
    }

    /**
     * Auto-translate pass over the latest page: incoming text messages not
     * yet translated/loading get batched (cap 20 per call, matching the API).
     */
    public void maybeAutoTranslate(@NonNull List<ChatMessage> messages) {
        if (translationRepository == null || conversationId.isBlank()) return;
        if (!currentTranslatePrefsState().getAutoTranslate()) return;
        int generation = translationGeneration;
        String target = effectiveTargetLang();
        List<String> pendingIds = new ArrayList<>();
        Map<String, TranslationUiState> states = translationStates.getValue() == null
                ? Map.of() : translationStates.getValue();
        for (int i = messages.size() - 1; i >= 0 && pendingIds.size() < 20; i--) {
            ChatMessage message = messages.get(i);
            if (message.getMine() || !"TEXT".equals(message.getType()) || message.isDeleted()
                    || message.isEncrypted() || message.isDecryptFailed()
                    || message.getContent() == null || message.getContent().isBlank()
                    || states.containsKey(message.getId())
                    || autoTranslateRequested.contains(message.getId())) {
                continue;
            }
            pendingIds.add(message.getId());
        }
        if (pendingIds.isEmpty()) return;
        autoTranslateRequested.addAll(pendingIds);
        disposables.add(translationRepository
                .translateBatch(conversationId, pendingIds, target)
                .map(result -> {
                    Map<String, TranslateBatchResponse.Item> byId = new HashMap<>();
                    if (result instanceof Result.Success<?>) {
                        TranslateBatchResponse body =
                                (TranslateBatchResponse)
                                        successValue(result);
                        if (body != null && body.getResults() != null) {
                            for (TranslateBatchResponse.Item
                                    item : body.getResults()) {
                                if (item.getMessageId() != null) {
                                    byId.put(item.getMessageId(), item);
                                }
                            }
                        }
                    }
                    return byId;
                })
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(byId -> {
                    if (generation != translationGeneration
                            || !target.equals(effectiveTargetLang())) {
                        return;
                    }
                    for (String id : pendingIds) {
                        TranslateBatchResponse.Item item =
                                byId.get(id);
                        if (item != null && item.getText() != null) {
                            putTranslation(id, TranslationUiState.ready(
                                    item.getText(), item.getSourceLang(), target));
                        } else if (item != null && item.getError() != null) {
                            autoTranslateRequested.remove(id);
                            putTranslation(id, TranslationUiState.error(target, item.getError()));
                        } else {
                            // Request-level failure or an omitted id: allow a later retry.
                            autoTranslateRequested.remove(id);
                        }
                    }
                }, ignored -> {
                    if (generation == translationGeneration
                            && target.equals(effectiveTargetLang())) {
                        pendingIds.forEach(autoTranslateRequested::remove);
                    }
                }));
    }

    /**
     * Drops translation state whose source text changed (edit), vanished
     * (recall/delete), or became non-translatable. Room rows keyed by the old
     * changeVersion are unreachable anyway; this keeps the in-memory map and
     * retry dedupe consistent and sweeps the orphan rows.
     */
    public void reconcileTranslations(
            @Nullable List<ChatMessage> previous,
            @NonNull List<ChatMessage> next) {
        Map<String, TranslationUiState> states = translationStates.getValue();
        if (states == null || states.isEmpty()) return;
        Map<String, ChatMessage> prevById = new HashMap<>();
        if (previous != null) {
            for (ChatMessage message : previous) {
                prevById.put(message.getId(), message);
            }
        }
        Map<String, ChatMessage> nextById = new HashMap<>();
        for (ChatMessage message : next) {
            nextById.put(message.getId(), message);
        }
        for (String id : new ArrayList<>(states.keySet())) {
            ChatMessage current = nextById.get(id);
            ChatMessage before = prevById.get(id);
            boolean stale = current == null
                    || current.isDeleted() || !"TEXT".equals(current.getType())
                    || (before != null
                            && !Objects.equals(before.getContent(), current.getContent()));
            if (stale) {
                putTranslation(id, null);
                autoTranslateRequested.remove(id);
                if (translationRepository != null) {
                    disposables.add(translationRepository.invalidate(id)
                            .subscribe(() -> { }, ignored -> { }));
                }
            }
        }
    }

    private Object successValue(Result<?> result) {
        return result instanceof Result.Success<?> s ? s.getValue() : null;
    }

    private String errorCodeOf(@NonNull ApiError error) {
        if (error instanceof ApiError.RateLimited) return "RATE_LIMITED";
        if (error instanceof ApiError.Network) return "NETWORK";
        if (error instanceof ApiError.Timeout) return "TIMEOUT";
        if (error instanceof ApiError.Unknown response) {
            String code = response.getCode();
            if ("AI_CONSENT_REQUIRED".equals(code)
                    || "AI_OPTED_OUT".equals(code)
                    || "E2EE_AI_UNAVAILABLE".equals(code)
                    || "TRANSLATION_UNSUPPORTED".equals(code)) {
                return code;
            }
        }
        return "UNAVAILABLE";
    }

    private TranslatePrefsState currentTranslatePrefsState() {
        TranslatePrefsState state = translatePrefsState.getValue();
        return state == null ? new TranslatePrefsState() : state;
    }
}
