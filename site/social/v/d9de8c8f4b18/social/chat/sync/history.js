import { sameValue, sortMessages } from '../domain/messages.js';

export const PAGE_LIMIT = 40;

// Keep contiguous pages and reconcile optimistic rows by client id.
export function createHistory() {
  const messagesByConv = new Map();
  const hasOlderByConv = new Map();
  const nextBeforeSeqByConv = new Map();

  function acceptPage(convId, page, beforeSeq) {
    const items = Array.isArray(page)
      ? page
      : (Array.isArray(page?.items) ? page.items : []);
    const pageHasMore = typeof page?.hasMore === 'boolean'
      ? page.hasMore
      : items.length >= PAGE_LIMIT;
    const existing = messagesByConv.get(convId) || [];
    const existingSeqs = existing.filter((m) => Number.isFinite(m.seq) && !m.optimistic).map((m) => m.seq);
    const incomingSeqs = items.filter((m) => Number.isFinite(m.seq)).map((m) => m.seq);
    const hasGap = !beforeSeq && pageHasMore && existingSeqs.length > 0 && incomingSeqs.length > 0
      && Math.min(...incomingSeqs) > Math.max(...existingSeqs) + 1;
    const incomingClientIds = new Set(items.map((m) => m?.clientMessageId).filter(Boolean));
    const mergedMap = new Map();
    for (const m of existing) {
      if (hasGap && !m.optimistic) {
        continue;
      }
      if (m.optimistic && m.clientMessageId && incomingClientIds.has(m.clientMessageId)) {
        continue;
      }
      mergedMap.set(m.id, m);
    }
    for (const m of items) mergedMap.set(m.id, { ...m, optimistic: false, failed: false });
    const sorted = sortMessages([...mergedMap.values()]);
    const unchanged = sorted.length === existing.length && sameValue(sorted, existing);
    if (!unchanged || !messagesByConv.has(convId)) messagesByConv.set(convId, sorted);

    const alreadyHadOlderState = hasOlderByConv.has(convId);
    const prevHasOlder = hasOlderByConv.get(convId);
    const prevCursor = nextBeforeSeqByConv.get(convId);

    const oldestInSorted = sorted.find((m) => Number.isFinite(m.seq))?.seq ?? null;
    const nextCursor = page && page.nextBeforeSeq !== undefined && page.nextBeforeSeq !== null
      ? page.nextBeforeSeq
      : oldestInSorted;

    if (beforeSeq || hasGap || !alreadyHadOlderState || existing.length === 0) {
      hasOlderByConv.set(convId, pageHasMore);
      nextBeforeSeqByConv.set(convId, nextCursor);
    } else {
      hasOlderByConv.set(convId, Boolean(prevHasOlder && pageHasMore));
      const preservedCursor = Number.isFinite(prevCursor) && Number.isFinite(nextCursor)
        ? Math.min(prevCursor, nextCursor)
        : (prevCursor ?? nextCursor);
      nextBeforeSeqByConv.set(convId, preservedCursor);
    }
  }

  function clear() {
    messagesByConv.clear();
    hasOlderByConv.clear();
    nextBeforeSeqByConv.clear();
  }

  return { messagesByConv, hasOlderByConv, nextBeforeSeqByConv, acceptPage, clear };
}
