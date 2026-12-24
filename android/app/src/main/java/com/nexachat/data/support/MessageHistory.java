package com.nexachat.data.support;

import static com.nexachat.data.mapper.MessageEntityMapper.toReactionEntity;
import static com.nexachat.data.repository.MessageRepository.JUMP_ANCHOR_LOOKAHEAD;
import static com.nexachat.data.repository.MessageRepository.MAX_SEARCH_LIMIT;
import static com.nexachat.data.repository.MessageRepository.MIN_SEARCH_CHARS;
import androidx.annotation.Nullable;
import com.nexachat.core.common.ApiError;
import com.nexachat.core.common.Result;
import com.nexachat.core.common.Unit;
import com.nexachat.core.database.dao.MessageDao;
import com.nexachat.core.database.entity.MessageEntity;
import com.nexachat.core.database.entity.MessageReactionEntity;
import com.nexachat.core.network.api.MessageApi;
import com.nexachat.core.network.dto.MessageDto;
import com.nexachat.core.network.dto.MessagePageDto;
import com.nexachat.core.network.dto.ReactionSummaryDto;
import com.nexachat.core.storage.TokenStore;
import io.reactivex.rxjava3.core.Completable;
import io.reactivex.rxjava3.core.Maybe;
import io.reactivex.rxjava3.core.Single;
import io.reactivex.rxjava3.schedulers.Schedulers;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import okhttp3.ResponseBody;
import com.nexachat.data.mapper.ChatMessageMapper;
import com.nexachat.data.mapper.MessageEntityMapper;
import com.nexachat.data.model.MessageSearchResult;
/** Fetches bounded jumps, search results, forward sync pages and pins through the shared store. */
public final class MessageHistory {
    private final MessageApi messageApi;
    private final MessageCalls calls;
    private final MessageDao messageDao;
    private final TokenStore tokenStore;
    private final SessionOperationTracker operationTracker;
    private final MessageEntityMapper entities;
    private final ChatMessageMapper messageMapper;
    private final MessageHistoryStore store;
    private final PinResponseParser pinParser;
    private final Supplier<Maybe<String>> currentUserId;

    public MessageHistory(MessageApi messageApi, MessageCalls calls, MessageDao messageDao,
            TokenStore tokenStore, SessionOperationTracker operationTracker,
            MessageEntityMapper entities, ChatMessageMapper messageMapper,
            MessageHistoryStore store, PinResponseParser pinParser,
            Supplier<Maybe<String>> currentUserId) {
        this.messageApi = messageApi;
        this.calls = calls;
        this.messageDao = messageDao;
        this.tokenStore = tokenStore;
        this.operationTracker = operationTracker;
        this.entities = entities;
        this.messageMapper = messageMapper;
        this.store = store;
        this.pinParser = pinParser;
        this.currentUserId = currentUserId;
    }

    public Single<Result<MessagePageDto>> refreshHistory(
            String conversationId, @Nullable Long beforeSeq, int limit) {
        return operationTracker.track(calls.call(messageApi.getMessages(
                conversationId, beforeSeq, null, limit))
                .flatMap(result -> {
                    if (result instanceof Result.Success<?> success) {
                        MessagePageDto page = (MessagePageDto) success.getValue();
                        return store.storeHistoryItems(conversationId, page.getItems())
                                .andThen(Single.just(result));
                    }
                    return Single.just(result);
                }).subscribeOn(Schedulers.io()));
    }

    public Single<MessageJump> loadUntilLoaded(String conversationId, String messageId, int maxPages) {
        return operationTracker.track(messageDao.exists(messageId).flatMap(found -> {
            if (found) return Single.just(MessageJump.Found);
            return messageDao.minSeq(conversationId).flatMap(min -> {
                if (min > 0L) return loadOlderPages(conversationId, messageId, maxPages);
                return refreshHistory(conversationId, null, MessageApi.DEFAULT_PAGE_SIZE).flatMap(first -> {
                    if (first instanceof Result.Failure<?> failure) {
                        return Single.just(new MessageJump.Failed(failure.getError()));
                    }
                    return messageDao.exists(messageId).flatMap(nowFound -> nowFound
                            ? Single.just(MessageJump.Found)
                            : loadOlderPages(conversationId, messageId, maxPages));
                });
            });
        }).subscribeOn(Schedulers.io()));
    }

    public Single<MessageJump> loadUntilLoaded(
            String conversationId, String messageId, @Nullable Long targetSeq, int maxPages) {
        if (targetSeq == null || targetSeq <= 0L) {
            return loadUntilLoaded(conversationId, messageId, maxPages);
        }
        return operationTracker.track(messageDao.exists(messageId).flatMap(found -> {
            if (found) return Single.just(MessageJump.Found);
            return messageDao.minSeq(conversationId).flatMap(min -> {
                if (min > 0L) {
                    return loadTargetedBySeq(conversationId, messageId, targetSeq, min, maxPages);
                }
                return refreshHistory(conversationId, null, MessageApi.DEFAULT_PAGE_SIZE).flatMap(first -> {
                    if (first instanceof Result.Failure<?> failure) {
                        return Single.just(new MessageJump.Failed(failure.getError()));
                    }
                    return messageDao.exists(messageId).flatMap(nowFound -> {
                        if (nowFound) return Single.just(MessageJump.Found);
                        return messageDao.minSeq(conversationId).flatMap(nextMin -> nextMin > 0L
                                ? loadTargetedBySeq(conversationId, messageId, targetSeq, nextMin, maxPages)
                                : Single.just(MessageJump.NotFound));
                    });
                });
            });
        }).subscribeOn(Schedulers.io()));
    }

    public Single<Result<MessageSearchResult>> searchMessages(String conversationId, String query,
            @Nullable Long beforeSeq, int limit) {
        String trimmed = query.trim();
        if (trimmed.length() < MIN_SEARCH_CHARS) {
            return Single.just(new Result.Success<>(new MessageSearchResult(Collections.emptyList(), false, null)));
        }
        return operationTracker.track(calls.call(messageApi.searchMessages(conversationId, trimmed,
                        Math.max(1, Math.min(limit, MAX_SEARCH_LIMIT)), beforeSeq))
                .<Result<MessageSearchResult>>flatMap(result -> {
                    if (!(result instanceof Result.Success<?> success)) return Single.just(Result.cast(result));
                    MessagePageDto page = (MessagePageDto) success.getValue();
                    return store.storeHistoryItems(conversationId, page.getItems())
                            .andThen(tokenStore.observeLocallyHiddenMessageIds()
                                    .first(Collections.emptySet()))
                            .flatMap(hiddenIds -> currentUserId.get().map(Optional::of)
                                    .defaultIfEmpty(Optional.empty())
                                    .toFlowable()
                                    .firstOrError()
                                    .<Result<MessageSearchResult>>map(myIdOpt -> {
                                List<ChatMessage> items = new ArrayList<>();
                                for (MessageDto dto : page.getItems()) {
                                    MessageEntity entity = entities.toEntity(dto, conversationId);
                                    if (entity == null || hiddenIds.contains(entity.getId())) continue;
                                    List<ReactionChip> chips = new ArrayList<>();
                                    if (dto.getReactions() != null) {
                                        for (ReactionSummaryDto summary : dto.getReactions()) {
                                            MessageReactionEntity reaction = toReactionEntity(summary,
                                                    entity.getId(), conversationId, myIdOpt.orElse(null));
                                            if (reaction != null) chips.add(messageMapper.toChip(reaction));
                                        }
                                    }
                                    items.add(messageMapper.toChatMessage(entity, myIdOpt.orElse(null), chips));
                                }
                                return new Result.Success<>(new MessageSearchResult(items,
                                        page.getHasMore(), page.getNextBeforeSeq()));
                            }));
                }).subscribeOn(Schedulers.io()));
    }

    public Single<Result<Unit>> refreshPins(String conversationId) {
        return operationTracker.track(calls.call(messageApi.getPins(conversationId)).<Result<Unit>>flatMap(result -> {
            if (!(result instanceof Result.Success<?> success)) return Single.just(Result.cast(result));
            try {
                String body = ((ResponseBody) success.getValue()).string();
                var parsed = pinParser.parse(conversationId, body, System.currentTimeMillis());
                return store.replacePins(conversationId, parsed)
                        .andThen(Single.just(new Result.Success<>(Unit.INSTANCE)));
            } catch (IOException | RuntimeException error) {
                return Single.just(Result.failure(new ApiError.Network("body read failed")));
            }
        }).subscribeOn(Schedulers.io()));
    }

    public Completable resyncForward(String conversationId) {
        return operationTracker.track(messageDao.maxSeq(conversationId).flatMapCompletable(afterSeq -> {
            if (afterSeq <= 0L) return refreshHistory(conversationId, null, MessageApi.DEFAULT_PAGE_SIZE).ignoreElement();
            return resyncForwardPage(conversationId, afterSeq);
        }).subscribeOn(Schedulers.io()));
    }

    private Single<MessageJump> loadTargetedBySeq(
            String conversationId, String messageId, long targetSeq, long minSeq, int maxPages) {
        if (targetSeq >= minSeq) {
            return fetchAnchoredAtSeq(conversationId, messageId, targetSeq, 0L);
        }
        long contiguousHorizon = (long) Math.max(1, maxPages) * MessageApi.MAX_PAGE_SIZE;
        if (minSeq - targetSeq <= contiguousHorizon) {
            return loadOlderPages(
                    conversationId, messageId, targetSeq, Math.max(1, maxPages), MessageApi.MAX_PAGE_SIZE);
        }
        return fetchAnchoredAtSeq(conversationId, messageId, targetSeq, minSeq);
    }

    private Single<MessageJump> fetchAnchoredAtSeq(
            String conversationId, String messageId, long targetSeq, long floorIfOlder) {
        long anchorBeforeSeq = targetSeq > Long.MAX_VALUE - JUMP_ANCHOR_LOOKAHEAD
                ? Long.MAX_VALUE
                : targetSeq + JUMP_ANCHOR_LOOKAHEAD;
        return fetchAndPersistAnchoredPage(conversationId, messageId, targetSeq, anchorBeforeSeq, floorIfOlder, true);
    }

    private Single<MessageJump> fetchAndPersistAnchoredPage(
            String conversationId,
            String messageId,
            long targetSeq,
            long beforeSeq,
            long floorIfOlder,
            boolean allowExactRetry) {
        return calls.call(messageApi.getMessages(conversationId, beforeSeq, null, MessageApi.DEFAULT_PAGE_SIZE))
                .flatMap(result -> {
                    if (result instanceof Result.Failure<?> failure) {
                        return Single.just(new MessageJump.Failed(failure.getError()));
                    }
                    MessagePageDto page = (MessagePageDto) ((Result.Success<?>) result).getValue();
                    List<MessageDto> items = page.getItems() == null ? Collections.emptyList() : page.getItems();
                    Completable recordFloor = shouldRecordJumpFloor(floorIfOlder, items)
                            ? recordHistoryJumpFloorIfAbsent(conversationId, floorIfOlder)
                            : Completable.complete();
                    return recordFloor
                            .andThen(store.storeHistoryItems(conversationId, items))
                            .andThen(messageDao.exists(messageId))
                            .flatMap(found -> {
                                if (found) return Single.just(MessageJump.Found);
                                if (allowExactRetry && page.getHasMore() && !items.isEmpty()
                                        && lowestSeqInPage(items) > targetSeq && beforeSeq > targetSeq + 1L) {
                                    return fetchAndPersistAnchoredPage(
                                            conversationId, messageId, targetSeq, targetSeq + 1L, floorIfOlder, false);
                                }
                                return Single.just(MessageJump.NotFound);
                            });
                });
    }

    private static boolean shouldRecordJumpFloor(long floorIfOlder, List<MessageDto> items) {
        return floorIfOlder > 0L && lowestSeqInPage(items) < floorIfOlder;
    }

    private static long lowestSeqInPage(List<MessageDto> items) {
        long lowest = Long.MAX_VALUE;
        for (MessageDto dto : items) {
            if (dto != null && dto.getSeq() != null && dto.getSeq() < lowest) {
                lowest = dto.getSeq();
            }
        }
        return lowest;
    }

    private Completable recordHistoryJumpFloorIfAbsent(String conversationId, long floorSeq) {
        Completable write = tokenStore == null ? null : tokenStore.recordHistoryJumpFloorIfAbsent(conversationId, floorSeq);
        return write == null ? Completable.complete() : write;
    }

    public Completable cleanupJumpIslandFloor(String conversationId) {
        Single<Long> consume = tokenStore == null ? null : tokenStore.consumeHistoryJumpFloor(conversationId);
        if (consume == null) {
            return Completable.complete();
        }
        return consume.flatMapCompletable(floor -> {
            if (floor == null || floor <= 0L) {
                return Completable.complete();
            }
            Completable delete = messageDao.deleteBelowSeq(conversationId, floor);
            return delete == null ? Completable.complete() : delete;
        });
    }

    private Single<MessageJump> loadOlderPages(String conversationId, String messageId, int pagesLeft) {
        return loadOlderPages(conversationId, messageId, null, pagesLeft, MessageApi.DEFAULT_PAGE_SIZE);
    }

    private Single<MessageJump> loadOlderPages(
            String conversationId, String messageId, @Nullable Long stopAtSeq, int pagesLeft, int limit) {
        if (pagesLeft <= 0) return Single.just(MessageJump.NotFound);
        return messageDao.minSeq(conversationId).flatMap(oldest -> {
            if (oldest <= 0L || (stopAtSeq != null && oldest <= stopAtSeq)) {
                return Single.just(MessageJump.NotFound);
            }
            return refreshHistory(conversationId, oldest, limit).flatMap(pageResult -> {
                if (pageResult instanceof Result.Failure<?> failure) {
                    return Single.just(new MessageJump.Failed(failure.getError()));
                }
                MessagePageDto page = (MessagePageDto) ((Result.Success<?>) pageResult).getValue();
                return messageDao.exists(messageId).flatMap(found -> {
                    if (found) return Single.just(MessageJump.Found);
                    if (!page.getHasMore()) return Single.just(MessageJump.NotFound);
                    return loadOlderPages(conversationId, messageId, stopAtSeq, pagesLeft - 1, limit);
                });
            });
        });
    }

    private Completable resyncForwardPage(String conversationId, long afterSeq) {
        return calls.call(messageApi.getMessages(conversationId, null, afterSeq, MessageApi.DEFAULT_PAGE_SIZE))
                .flatMapCompletable(result -> {
                    if (!(result instanceof Result.Success<?> success)) return Completable.complete();
                    MessagePageDto page = (MessagePageDto) success.getValue();
                    return store.storeHistoryItems(conversationId, page.getItems()).andThen(Single.fromCallable(() -> {
                        long lastSeq = afterSeq;
                        for (MessageDto dto : page.getItems()) {
                            MessageEntity entity = entities.toEntity(dto, conversationId);
                            if (entity != null) lastSeq = Math.max(lastSeq, entity.getSeq());
                        }
                        return lastSeq;
                    })).flatMapCompletable(lastSeq -> !page.getHasMore() || lastSeq <= afterSeq
                            ? Completable.complete() : resyncForwardPage(conversationId, lastSeq));
                });
    }
}
