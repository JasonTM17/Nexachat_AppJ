package com.nexachat.rag;

import com.nexachat.summary.engine.support.Tokenizer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.nexachat.rag.model.AskSpeakerLookup;
import com.nexachat.rag.model.RagBackfillState;
import com.nexachat.rag.model.RagMessage;
import com.nexachat.rag.support.RagHashes;
import com.nexachat.rag.support.RagMessageIndex;
/** Test double for the retrieval index. Never used by production code. */
public class InMemoryRagMessageIndex implements RagMessageIndex {

    private final List<RagMessage> messages = new ArrayList<>();
    private final Map<String, Map<UUID, float[]>> vectors = new HashMap<>();
    private final Map<String, Map<UUID, String>> hashes = new HashMap<>();
    private final java.util.Set<UUID> optedOutMessages = new java.util.HashSet<>();
    private final Map<String, RagBackfillState> backfillStates = new HashMap<>();

    public void add(RagMessage message) {
        messages.add(message);
    }

    public List<RagMessage> snapshotMessages() {
        return List.copyOf(messages);
    }

    /** Replaces a message's content and edited_at, mirroring a message edit. */
    public void editMessage(UUID messageId, String content, Instant editedAt) {
        for (int index = 0; index < messages.size(); index++) {
            RagMessage existing = messages.get(index);
            if (existing.id().equals(messageId)) {
                messages.set(index, new RagMessage(existing.id(), existing.conversationId(),
                        existing.seq(), existing.senderId(), existing.senderName(), content,
                        existing.createdAt(), editedAt, existing.replyToId()));
                return;
            }
        }
    }

    /** Marks a message as authored by a member who opted out of AI processing. */
    public void optOutMessage(UUID messageId) {
        optedOutMessages.add(messageId);
    }

    public void clear() {
        messages.clear();
        vectors.clear();
        hashes.clear();
        optedOutMessages.clear();
        backfillStates.clear();
    }

    @Override
    public List<RagMessage> recentMessages(UUID conversationId, int limit) {
        return recentMessagesBySpeaker(conversationId, null, limit, null);
    }

    @Override
    public List<RagMessage> recentMessagesBySpeaker(UUID conversationId, UUID senderId, int limit, Instant admittedFrom) {
        List<RagMessage> matching = new ArrayList<>(eligibleMessages(conversationId, senderId, admittedFrom));
        matching.sort(Comparator.comparingLong(RagMessage::seq).reversed());
        List<RagMessage> limited = matching.subList(0, Math.min(limit, matching.size()));
        List<RagMessage> ordered = new ArrayList<>(limited);
        java.util.Collections.reverse(ordered);
        return List.copyOf(ordered);
    }

    @Override
    public List<RagMessage> lexicalCandidates(UUID conversationId, List<String> terms, int limit) {
        return lexicalCandidatesBySpeaker(conversationId, null, terms, limit, null);
    }

    @Override
    public List<RagMessage> lexicalCandidatesBySpeaker(
            UUID conversationId, UUID senderId, List<String> terms, int limit, Instant admittedFrom) {
        if (terms == null || terms.isEmpty()) {
            return List.of();
        }
        List<RagMessage> matching = new ArrayList<>();
        for (RagMessage message : eligibleMessages(conversationId, senderId, admittedFrom)) {
            String folded = Tokenizer.foldForMatching(message.content());
            long hits = terms.stream().filter(term -> folded.contains(term)).count();
            if (hits > 0) {
                matching.add(message);
            }
        }
        matching.sort(Comparator
                .comparingLong((RagMessage message) -> matchingScore(message, terms))
                .reversed()
                .thenComparing(Comparator.comparingLong(RagMessage::seq).reversed()));
        return List.copyOf(matching.subList(0, Math.min(limit, matching.size())));
    }

    @Override
    public List<UUID> findEligibleSpeakerIds(UUID conversationId, Instant admittedFrom, String displayName) {
        String name = AskSpeakerLookup.normalizedName(displayName);
        List<RagMessage> pool = eligibleMessages(conversationId, null, admittedFrom);
        List<UUID> exact = pool.stream()
                .filter(message -> AskSpeakerLookup.normalizedName(message.senderName()).equals(name))
                .map(RagMessage::senderId).distinct().limit(2).toList();
        if (!exact.isEmpty() || displayName == null || displayName.trim().length() < 2) {
            return exact;
        }
        return pool.stream()
                .filter(message -> AskSpeakerLookup.matchesSpeakerName(message.senderName(), displayName))
                .map(RagMessage::senderId).distinct().limit(2).toList();
    }

    private List<RagMessage> eligibleMessages(UUID conversationId, UUID senderId, Instant admittedFrom) {
        return RagMessageIndex.admittedOnly(messages.stream()
                .filter(message -> message.conversationId().equals(conversationId))
                .filter(message -> senderId == null || senderId.equals(message.senderId()))
                .filter(message -> !optedOutMessages.contains(message.id()))
                .toList(), admittedFrom);
    }

    private long matchingScore(RagMessage message, List<String> terms) {
        String folded = Tokenizer.foldForMatching(message.content());
        return terms.stream().filter(term -> folded.contains(term)).count();
    }

    @Override
    public List<RagMessage> messagesAroundSeq(
            UUID conversationId, long centerSeq, int radius, java.time.Instant admittedFrom) {
        int boundedRadius = Math.clamp(radius, 0, 20);
        List<RagMessage> matching = new ArrayList<>();
        for (RagMessage message : messages) {
            if (message.conversationId().equals(conversationId)
                    && message.seq() >= Math.max(0, centerSeq - boundedRadius)
                    && message.seq() <= centerSeq + boundedRadius
                    && !optedOutMessages.contains(message.id())
                    && (admittedFrom == null || !message.createdAt().isBefore(admittedFrom))) {
                matching.add(message);
            }
        }
        matching.sort(Comparator.comparingLong(RagMessage::seq));
        return List.copyOf(matching);
    }

    @Override
    public boolean hasOptedOutLexicalCandidates(
            UUID conversationId, List<String> terms, java.time.Instant admittedFrom) {
        if (terms == null || terms.isEmpty()) {
            return false;
        }
        for (RagMessage message : messages) {
            if (!message.conversationId().equals(conversationId)
                    || !optedOutMessages.contains(message.id())
                    || (admittedFrom != null && message.createdAt().isBefore(admittedFrom))) {
                continue;
            }
            String folded = Tokenizer.foldForMatching(message.content());
            if (terms.stream().anyMatch(folded::contains)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean hasOptedOutMessages(UUID conversationId, java.time.Instant admittedFrom) {
        return messages.stream().anyMatch(message -> message.conversationId().equals(conversationId)
                && optedOutMessages.contains(message.id())
                && (admittedFrom == null || !message.createdAt().isBefore(admittedFrom)));
    }

    @Override
    public Map<UUID, float[]> loadVectors(String model, Collection<UUID> messageIds) {
        Map<UUID, float[]> modelVectors = vectors.getOrDefault(model, Map.of());
        Map<UUID, float[]> result = new LinkedHashMap<>();
        for (UUID id : messageIds) {
            float[] vector = modelVectors.get(id);
            if (vector != null) {
                result.put(id, vector);
            }
        }
        return result;
    }

    @Override
    public Map<UUID, String> loadContentHashes(String model, Collection<UUID> messageIds) {
        Map<UUID, String> modelHashes = hashes.getOrDefault(model, Map.of());
        Map<UUID, String> result = new LinkedHashMap<>();
        for (UUID id : messageIds) {
            String hash = modelHashes.get(id);
            if (hash != null) {
                result.put(id, hash);
            }
        }
        return result;
    }

    @Override
    public void saveVectors(String model, int dim, List<RagMessage> messages,
                            Map<UUID, float[]> newVectors, Map<UUID, String> newHashes) {
        vectors.computeIfAbsent(model, ignored -> new HashMap<>()).putAll(newVectors);
        hashes.computeIfAbsent(model, ignored -> new HashMap<>()).putAll(newHashes);
    }

    @Override
    public List<RagMessage> findUnindexed(String model, int limit) {
        return findUnindexedNext(model, null, null, limit);
    }

    @Override
    public List<RagMessage> findUnindexedNext(
            String model, Instant cursorCreatedAt, UUID cursorId, int limit) {
        Map<UUID, float[]> modelVectors = vectors.getOrDefault(model, Map.of());
        List<RagMessage> missing = new ArrayList<>();
        for (RagMessage message : messages) {
            if (!isUnindexed(modelVectors, message)) {
                continue;
            }
            if (cursorCreatedAt != null && cursorId != null) {
                int timeCmp = message.createdAt().compareTo(cursorCreatedAt);
                if (timeCmp > 0 || (timeCmp == 0 && message.id().compareTo(cursorId) >= 0)) {
                    continue;
                }
            }
            missing.add(message);
        }
        missing.sort(Comparator.comparing(RagMessage::createdAt, Comparator.reverseOrder())
                .thenComparing(RagMessage::id, Comparator.reverseOrder()));
        return List.copyOf(missing.subList(0, Math.min(Math.max(1, limit), missing.size())));
    }

    private boolean isUnindexed(Map<UUID, float[]> modelVectors, RagMessage message) {
        return !modelVectors.containsKey(message.id())
                && !optedOutMessages.contains(message.id());
    }

    @Override
    public List<RagMessage> findUnindexedSince(
            String model, Instant floorCreatedAt, Instant cursorCreatedAt, UUID cursorId, int limit) {
        if (floorCreatedAt == null) {
            return List.of();
        }
        Map<UUID, float[]> modelVectors = vectors.getOrDefault(model, Map.of());
        List<RagMessage> missing = new ArrayList<>();
        for (RagMessage message : messages) {
            if (!isUnindexed(modelVectors, message)
                    || message.createdAt().isBefore(floorCreatedAt)) {
                continue;
            }
            if (cursorCreatedAt != null && cursorId != null) {
                int timeCmp = message.createdAt().compareTo(cursorCreatedAt);
                if (timeCmp > 0 || (timeCmp == 0 && message.id().compareTo(cursorId) >= 0)) {
                    continue;
                }
            }
            missing.add(message);
        }
        missing.sort(Comparator.comparing(RagMessage::createdAt, Comparator.reverseOrder())
                .thenComparing(RagMessage::id, Comparator.reverseOrder()));
        return List.copyOf(missing.subList(0, Math.min(Math.max(1, limit), missing.size())));
    }

    @Override
    public List<RagMessage> findUnindexedEditedSince(
            String model, Instant floorEditedAt, Instant cursorEditedAt, UUID cursorId, int limit) {
        if (floorEditedAt == null) {
            return List.of();
        }
        Map<UUID, float[]> modelVectors = vectors.getOrDefault(model, Map.of());
        List<RagMessage> missing = new ArrayList<>();
        for (RagMessage message : messages) {
            if (!isUnindexed(modelVectors, message)
                    || message.editedAt() == null
                    || message.editedAt().isBefore(floorEditedAt)) {
                continue;
            }
            if (cursorEditedAt != null && cursorId != null) {
                int timeCmp = message.editedAt().compareTo(cursorEditedAt);
                if (timeCmp > 0 || (timeCmp == 0 && message.id().compareTo(cursorId) >= 0)) {
                    continue;
                }
            }
            missing.add(message);
        }
        missing.sort(Comparator.comparing(RagMessage::editedAt, Comparator.reverseOrder())
                .thenComparing(RagMessage::id, Comparator.reverseOrder()));
        return List.copyOf(missing.subList(0, Math.min(Math.max(1, limit), missing.size())));
    }

    @Override
    public RagBackfillState loadBackfillState(String model) {
        return backfillStates.getOrDefault(model, RagBackfillState.empty());
    }

    @Override
    public void saveBackfillState(String model, RagBackfillState state) {
        backfillStates.put(model, state == null ? RagBackfillState.empty() : state);
    }

    @Override
    public Map<UUID, String> loadMessageContentHashes(Collection<UUID> messageIds) {
        Map<UUID, String> result = new LinkedHashMap<>();
        for (RagMessage message : messages) {
            if (messageIds.contains(message.id()) && !optedOutMessages.contains(message.id())) {
                result.put(message.id(), RagHashes.messageContentHash(
                        message.id(), message.editedAt(), message.content()));
            }
        }
        return result;
    }

    @Override
    public java.util.Set<UUID> excludedEmbeddingMessageIds(Collection<UUID> messageIds) {
        java.util.Set<UUID> result = new java.util.LinkedHashSet<>();
        for (RagMessage message : messages) {
            if (messageIds.contains(message.id()) && optedOutMessages.contains(message.id())) {
                result.add(message.id());
            }
        }
        return java.util.Set.copyOf(result);
    }

    @Override
    public boolean hasMessagesBefore(UUID conversationId, java.time.Instant instant) {
        return instant != null && messages.stream()
                .anyMatch(message -> message.conversationId().equals(conversationId)
                        && message.createdAt().isBefore(instant));
    }

    @Override
    public RagMessage findMessage(UUID conversationId, UUID messageId) {
        return messages.stream()
                .filter(message -> message.conversationId().equals(conversationId))
                .filter(message -> message.id().equals(messageId))
                .filter(message -> !optedOutMessages.contains(message.id()))
                .findFirst()
                .orElse(null);
    }

    @Override
    public void deleteEmbeddingsForMessage(UUID messageId) {
        if (messageId == null) {
            return;
        }
        for (Map<UUID, float[]> modelVectors : vectors.values()) {
            modelVectors.remove(messageId);
        }
        for (Map<UUID, String> modelHashes : hashes.values()) {
            modelHashes.remove(messageId);
        }
    }
}
