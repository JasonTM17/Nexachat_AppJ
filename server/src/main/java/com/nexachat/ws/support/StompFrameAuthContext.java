package com.nexachat.ws.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexachat.auth.event.AccessTokenValidityChangedEvent;
import com.nexachat.auth.event.AccessTokensRevokedEvent;
import com.nexachat.auth.config.HardeningP3Properties;
import com.nexachat.conversation.repository.ConversationMemberRepository;
import com.nexachat.conversation.event.ConversationMembershipChangedEvent;
import com.nexachat.conversation.dto.MemberAdmissionRow;
import com.nexachat.message.repository.MessageRepository;
import com.nexachat.user.event.UserAccountDeletedEvent;
import com.nexachat.user.repository.UserBlockRepository;
import com.nexachat.user.repository.UserRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
/**
 * Per-broadcast immutable snapshot cache eliminating STOMP outbound N+1 DB queries.
 *
 * <p>Keyed strictly by exact payload byte-array identity + conversation ID + monotonic
 * invalidation epochs so different broadcasts never alias and membership/block changes
 * immediately invalidate any in-flight fan-out snapshot.
 */
@Component
public class StompFrameAuthContext {

    private static final ObjectMapper FRAME_READER = new ObjectMapper();

    private final ConversationMemberRepository memberRepository;
    private final MessageRepository messageRepository;
    private final UserBlockRepository blockRepository;
    private final UserRepository userRepository;
    private final HardeningP3Properties properties;
    private final Clock clock;

    private static final int MAX_CONVERSATION_EPOCH_ENTRIES = 8192;

    private long globalEpoch = 0L;
    private final Map<UUID, Long> conversationEpochs = new LinkedHashMap<>(128, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<UUID, Long> eldest) {
            return size() > MAX_CONVERSATION_EPOCH_ENTRIES;
        }
    };
    private final ReferenceQueue<byte[]> stalePayloads = new ReferenceQueue<>();
    private final Map<FrameKey, FrameSnapshot> snapshots = new LinkedHashMap<>(64, 0.75f, true);
    private final Object cacheLock = new Object();

    @Autowired
    public StompFrameAuthContext(ConversationMemberRepository memberRepository,
                                 MessageRepository messageRepository,
                                 UserBlockRepository blockRepository,
                                 UserRepository userRepository,
                                 ObjectProvider<HardeningP3Properties> propertiesProvider,
                                 ObjectProvider<Clock> clockProvider) {
        this(memberRepository, messageRepository, blockRepository, userRepository,
                propertiesProvider.getIfAvailable(HardeningP3Properties::new),
                clockProvider.getIfAvailable(Clock::systemUTC));
    }

    public StompFrameAuthContext(ConversationMemberRepository memberRepository,
                                 MessageRepository messageRepository,
                                 UserBlockRepository blockRepository,
                                 UserRepository userRepository,
                                 HardeningP3Properties properties,
                                 Clock clock) {
        this.memberRepository = memberRepository;
        this.messageRepository = messageRepository;
        this.blockRepository = blockRepository;
        this.userRepository = userRepository;
        this.properties = properties != null ? properties : new HardeningP3Properties();
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    /** Returns or initializes the shared per-broadcast snapshot for this exact payload buffer. */
    public FrameSnapshot forFrame(UUID conversationId, byte[] payload) {
        Instant now = clock.instant();
        long ttlMs = properties.getStompBatch().getCacheTtlMs();
        int maxEntries = properties.getStompBatch().getCacheMaxEntries();
        FrameKey lookupKey = new FrameKey(conversationId, payload, stalePayloads);

        synchronized (cacheLock) {
            drainClearedPayloadKeys();
            long gEpoch = globalEpoch;
            long cEpoch = conversationEpochs.getOrDefault(conversationId, 0L);
            FrameSnapshot existing = snapshots.get(lookupKey);
            if (existing != null && existing.isValid(now, gEpoch, cEpoch)) {
                return existing;
            }
            if (snapshots.size() >= maxEntries) {
                pruneExpiredOrStale(now, gEpoch);
            }
            if (snapshots.size() >= maxEntries) {
                Iterator<Map.Entry<FrameKey, FrameSnapshot>> oldest = snapshots.entrySet().iterator();
                if (oldest.hasNext()) {
                    oldest.next();
                    oldest.remove();
                }
            }
            FrameSnapshot created = new FrameSnapshot(
                    conversationId, now.plusMillis(ttlMs), gEpoch, cEpoch);
            snapshots.put(lookupKey, created);
            return created;
        }
    }

    /** Invalidates cached snapshots for a conversation after membership/block/moderation mutation. */
    public void evictConversation(UUID conversationId) {
        if (conversationId != null) {
            synchronized (cacheLock) {
                long nextEpoch = conversationEpochs.getOrDefault(conversationId, 0L) + 1L;
                conversationEpochs.put(conversationId, nextEpoch);
                snapshots.keySet().removeIf(k -> conversationId.equals(k.conversationId));
            }
        }
    }

    /** Invalidates all cached snapshots (used when global user privacy/block state changes). */
    public void evictAll() {
        synchronized (cacheLock) {
            globalEpoch++;
            snapshots.clear();
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onMembershipChanged(ConversationMembershipChangedEvent event) {
        if (event != null) {
            evictConversation(event.conversationId());
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onAccessTokensRevoked(AccessTokensRevokedEvent event) {
        evictAll();
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onValidityChanged(AccessTokenValidityChangedEvent event) {
        evictAll();
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onAccountDeleted(UserAccountDeletedEvent event) {
        evictAll();
    }

    public boolean isShowSeen(UUID conversationId, UUID userId, byte[] payload) {
        return forFrame(conversationId, payload).isShowSeen(userId);
    }

    private void drainClearedPayloadKeys() {
        Object cleared;
        while ((cleared = stalePayloads.poll()) != null) {
            if (cleared instanceof FrameWeakRef ref) {
                snapshots.remove(ref.owner);
            }
        }
    }

    private void pruneExpiredOrStale(Instant now, long gEpoch) {
        Iterator<Map.Entry<FrameKey, FrameSnapshot>> it = snapshots.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<FrameKey, FrameSnapshot> entry = it.next();
            FrameSnapshot snap = entry.getValue();
            if (entry.getKey().payloadRef.get() == null
                    || snap.expectedGlobalEpoch != gEpoch
                    || !now.isBefore(snap.expiresAt)) {
                it.remove();
            }
        }
    }

    private static final class FrameWeakRef extends WeakReference<byte[]> {
        private final FrameKey owner;

        private FrameWeakRef(byte[] referent, ReferenceQueue<? super byte[]> q, FrameKey owner) {
            super(referent, q);
            this.owner = owner;
        }
    }

    /** Identity + weak-ref key matching only the exact {@code byte[]} array of a broadcast. */
    private static final class FrameKey {
        private final UUID conversationId;
        private final FrameWeakRef payloadRef;
        private final int hash;

        private FrameKey(UUID conversationId, byte[] payload, ReferenceQueue<byte[]> queue) {
            this.conversationId = conversationId;
            this.hash = 31 * conversationId.hashCode() + System.identityHashCode(payload);
            this.payloadRef = new FrameWeakRef(payload, queue, this);
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) return true;
            if (!(obj instanceof FrameKey other)) return false;
            byte[] mine = payloadRef.get();
            byte[] theirs = other.payloadRef.get();
            return mine != null && mine == theirs && conversationId.equals(other.conversationId);
        }

        @Override
        public int hashCode() {
            return hash;
        }
    }

    /** Thread-safe per-broadcast query memoizer shared across subscriber frames. */
    public final class FrameSnapshot {
        private final UUID conversationId;
        private final Instant expiresAt;
        private final long expectedGlobalEpoch;
        private final long expectedConversationEpoch;

        private volatile JsonNode parsedRoot;
        private volatile boolean parseFailed;
        private volatile Map<UUID, Instant> joinedAtByUser;
        private final ConcurrentHashMap<UUID, Optional<UUID>> suppressedSenders = new ConcurrentHashMap<>();
        private final ConcurrentHashMap<UUID, Set<UUID>> blockedPeersByActor = new ConcurrentHashMap<>();
        private volatile Map<UUID, Boolean> showSeenByUser;

        private FrameSnapshot(UUID conversationId, Instant expiresAt,
                              long expectedGlobalEpoch, long expectedConversationEpoch) {
            this.conversationId = conversationId;
            this.expiresAt = expiresAt;
            this.expectedGlobalEpoch = expectedGlobalEpoch;
            this.expectedConversationEpoch = expectedConversationEpoch;
        }

        private boolean isValid(Instant now, long currentGlobal, long currentConv) {
            return now.isBefore(expiresAt)
                    && expectedGlobalEpoch == currentGlobal
                    && expectedConversationEpoch == currentConv;
        }

        public JsonNode parsedRoot(byte[] payload) throws java.io.IOException {
            if (parseFailed) {
                throw new java.io.IOException("Cached frame parse failure");
            }
            JsonNode root = parsedRoot;
            if (root != null) {
                return root;
            }
            synchronized (this) {
                if (parseFailed) {
                    throw new java.io.IOException("Cached frame parse failure");
                }
                if (parsedRoot == null) {
                    try {
                        parsedRoot = FRAME_READER.readTree(payload);
                    } catch (java.io.IOException ex) {
                        parseFailed = true;
                        throw ex;
                    }
                }
                return parsedRoot;
            }
        }

        public boolean isMember(UUID userId) {
            return userId != null && membersMap().containsKey(userId);
        }

        public boolean isAdmittedAt(UUID userId, Instant at) {
            if (userId == null || at == null) {
                return false;
            }
            Instant joinedAt = membersMap().get(userId);
            return joinedAt != null && !joinedAt.isAfter(at);
        }

        public Optional<UUID> peerSuppressedSenderId(UUID messageId) {
            if (messageId == null) {
                return Optional.empty();
            }
            return suppressedSenders.computeIfAbsent(
                    messageId, messageRepository::findPeerSuppressedSenderId);
        }

        public boolean hasBlockEdge(UUID actorId, UUID recipientId) {
            if (actorId == null || recipientId == null || actorId.equals(recipientId)) {
                return false;
            }
            Set<UUID> blockedPeers = blockedPeersByActor.computeIfAbsent(actorId, id -> {
                Set<UUID> candidates = membersMap().keySet();
                if (candidates.isEmpty()) {
                    return Set.of();
                }
                return new HashSet<>(blockRepository.findRelatedIdsEitherDirection(id, candidates));
            });
            return blockedPeers.contains(recipientId);
        }

        public boolean isShowSeen(UUID userId) {
            if (userId == null) {
                return true;
            }
            Map<UUID, Boolean> map = showSeenByUser;
            if (map == null) {
                synchronized (this) {
                    if (showSeenByUser == null) {
                        Set<UUID> memberIds = membersMap().keySet();
                        if (memberIds.isEmpty()) {
                            showSeenByUser = Map.of();
                        } else {
                            Map<UUID, Boolean> resolved = new HashMap<>();
                            for (Object[] row : userRepository.findShowSeenByIdIn(memberIds)) {
                                if (row != null && row.length >= 2 && row[0] instanceof UUID id) {
                                    resolved.put(id, row[1] instanceof Boolean b ? b : Boolean.TRUE);
                                }
                            }
                            showSeenByUser = Map.copyOf(resolved);
                        }
                    }
                    map = showSeenByUser;
                }
            }
            return map.getOrDefault(userId, true);
        }

        private Map<UUID, Instant> membersMap() {
            Map<UUID, Instant> cached = joinedAtByUser;
            if (cached != null) {
                return cached;
            }
            synchronized (this) {
                if (joinedAtByUser == null) {
                    List<MemberAdmissionRow> rows = memberRepository.findMemberAdmissionRows(conversationId);
                    Map<UUID, Instant> map = new HashMap<>(Math.max(4, rows.size()));
                    for (MemberAdmissionRow row : rows) {
                        if (row != null && row.userId() != null && row.joinedAt() != null) {
                            map.put(row.userId(), row.joinedAt());
                        }
                    }
                    joinedAtByUser = Map.copyOf(map);
                }
                return joinedAtByUser;
            }
        }
    }
}
