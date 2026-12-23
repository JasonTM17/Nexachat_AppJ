// datetime-local <-> ISO helpers shared by filter bars. The input reports a
// wall-clock time with no zone; convert through the browser's local zone and
// reject impossible calendar dates instead of silently rolling them over.

export function parseDateTimeLocal(value: string): { iso: string | null; invalid: boolean } {
  if (!value) return { iso: null, invalid: false };
  const match = /^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})(?::(\d{2}))?$/.exec(value.trim());
  if (!match) return { iso: null, invalid: true };
  const year = Number(match[1]);
  const month = Number(match[2]);
  const day = Number(match[3]);
  const hour = Number(match[4]);
  const minute = Number(match[5]);
  const second = match[6] ? Number(match[6]) : 0;
  const date = new Date(year, month - 1, day, hour, minute, second, 0);
  if (
    Number.isNaN(date.getTime())
    || date.getFullYear() !== year
    || date.getMonth() !== month - 1
    || date.getDate() !== day
    || date.getHours() !== hour
    || date.getMinutes() !== minute
    || date.getSeconds() !== second
  ) {
    return { iso: null, invalid: true };
  }
  return { iso: date.toISOString(), invalid: false };
}

/** Convert an ISO instant into the local `YYYY-MM-DDTHH:mm:ss` input value. */
export function isoToDateTimeLocal(iso: unknown): string {
  if (typeof iso !== 'string' || !iso.trim()) return '';
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return '';
  const pad = (n: number) => String(n).padStart(2, '0');
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}T${pad(date.getHours())}:${pad(date.getMinutes())}:${pad(date.getSeconds())}`;
}
