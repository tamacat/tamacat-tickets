// Dates and times as text: every part has its full number of digits (2026/01/01 09:05:00), so that columns line up.
import { boot } from './boot';

const DAY = { year: 'numeric', month: '2-digit', day: '2-digit' } as const;

/** The day of a timestamp, in the browser's time zone. */
export const dayText = (s: string | null | undefined): string => (s ? new Date(s).toLocaleDateString(boot.locale, DAY) : '');

/** A timestamp, in the browser's time zone. */
export const timestampText = (s: string | null | undefined): string =>
  s ? new Date(s).toLocaleString(boot.locale, { ...DAY, hour: '2-digit', minute: '2-digit', second: '2-digit' }) : '';

/** The text of a date (of UTC, without a time). */
export const dateText = (d: Date): string => d.toLocaleDateString(boot.locale, { ...DAY, timeZone: 'UTC' });
