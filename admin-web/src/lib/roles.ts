// Shared staff role matrix, mirroring AdminGuard + SecurityConfig on the server:
// - ADMIN: full console, including dangerous step-up actions.
// - MODERATOR: operator queues (alerts, feed, safety reports, plain USER
//   moderation) but no ADMIN-only governance, role changes, E2EE, or Social.
// - AUDITOR: read-only across the console.
// - SUPPORT: read-only plus alert notes and session revocation for plain USER
//   accounts (never staff accounts).

export type AdminRole = 'USER' | 'MODERATOR' | 'ADMIN' | 'AUDITOR' | 'SUPPORT';
export type StaffRole = Exclude<AdminRole, 'USER'>;

export const STAFF_ROLES: readonly StaffRole[] = ['ADMIN', 'MODERATOR', 'AUDITOR', 'SUPPORT'];
export const ASSIGNABLE_ROLES: readonly AdminRole[] = ['USER', 'MODERATOR', 'AUDITOR', 'SUPPORT', 'ADMIN'];

/** True only for the four console roles; USER and unknown roles are not staff. */
export function isStaffRole(role: unknown): role is StaffRole {
  return role === 'ADMIN' || role === 'MODERATOR' || role === 'AUDITOR' || role === 'SUPPORT';
}

/** ADMIN-only surfaces (role changes, governance, exports, E2EE, Social, Ops editors). */
export function isAdmin(role: unknown): role is 'ADMIN' {
  return role === 'ADMIN';
}

/** Roles allowed to mutate moderation queues (ADMIN or MODERATOR). */
export function canOperate(role: unknown): boolean {
  return role === 'ADMIN' || role === 'MODERATOR';
}

/** AUDITOR and SUPPORT hold no general mutation rights. */
export function isReadOnlyRole(role: unknown): boolean {
  return role === 'AUDITOR' || role === 'SUPPORT';
}

/** SUPPORT's explicit low-risk exception: internal notes on alerts. */
export function canAddAlertNote(role: unknown): boolean {
  return role === 'ADMIN' || role === 'MODERATOR' || role === 'SUPPORT';
}

/** Report timeline notes are write routes limited to ADMIN/MODERATOR. */
export function canAddReportNote(role: unknown): boolean {
  return canOperate(role);
}

/** SUPPORT may only revoke own-session targets for plain USER accounts. */
export function canRevokeSessionsFor(role: unknown, targetRole: unknown): boolean {
  if (role === 'ADMIN') return true;
  if (role === 'MODERATOR' || role === 'SUPPORT') return targetRole === 'USER';
  return false;
}

/** ADMIN can manage any account; MODERATOR/SUPPORT stop at plain USER accounts. */
export function canModerateTarget(role: unknown, targetRole: unknown): boolean {
  if (role === 'ADMIN') return true;
  if (role === 'MODERATOR' || role === 'SUPPORT') return targetRole === 'USER';
  return false;
}

/** Only ADMINs assign arbitrary staff, change roles, or export audit data. */
export function canAssignStaff(role: unknown): boolean {
  return role === 'ADMIN';
}

/** Plain-USER bulk moderation is available to ADMIN/MODERATOR only. */
export function canBulkModerate(role: unknown): boolean {
  return canOperate(role);
}
