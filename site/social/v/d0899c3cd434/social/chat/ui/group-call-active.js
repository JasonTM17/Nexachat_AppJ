// Shared parsing for active group-call discovery. The server endpoint is
// `{active, participants, video}`; older servers may 404 or return another
// shape, in which case callers fall back to `/group-info`'s callParticipants.
export const GROUP_CALL_POLL_MS = 3000;
// While realtime (STOMP) is connected, GROUP_CALL_UPDATED events carry the
// authoritative state; the HTTP poll only reconciles missed events.
export const GROUP_CALL_RECONCILE_MS = 30000;

export const EMPTY_GROUP_CALL = Object.freeze({ active: false, participants: 0, video: false });

export function parseActiveInfo(data) {
  if (!data || typeof data !== 'object' || typeof data.active !== 'boolean') return null;
  const active = data.active === true;
  const participants = active ? Math.max(0, Math.trunc(Number(data.participants) || 0)) : 0;
  if (active && participants <= 0) return { active: false, participants: 0, video: false };
  return { active, participants, video: active && Boolean(data.video) };
}

export function parseGroupInfo(data) {
  if (!data || typeof data !== 'object') return { ...EMPTY_GROUP_CALL };
  const count = Math.max(0, Math.trunc(Number(data.callParticipants) || 0));
  const active = data.callActive === undefined
    ? count > 0
    : Boolean(data.callActive) && count > 0;
  return {
    active: active && count > 0,
    participants: active ? count : 0,
    video: active && Boolean(data.callVideo),
  };
}

export const sameGroupCall = (a, b) => Boolean(a && b)
  && a.active === b.active
  && a.participants === b.participants
  && a.video === b.video;

// Normalizes a realtime GROUP_CALL_UPDATED payload. Ended events and zero
// participants always hide the call; participants are clamped like /active.
export function parseRealtimeCall(payload) {
  if (!payload || typeof payload !== 'object') return { ...EMPTY_GROUP_CALL };
  const participants = Math.max(0, Math.trunc(Number(payload.participants) || 0));
  const active = payload.active === true && participants > 0 && payload.ended !== true;
  return {
    active,
    participants: active ? participants : 0,
    video: active && Boolean(payload.video),
  };
}
