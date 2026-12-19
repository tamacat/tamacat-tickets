// Plain dates ("YYYY-MM-DD") of the calendar, the Gantt chart and the forms, counted in UTC.
import { boot } from '../lib/boot';

export const parse = (s: string) => new Date(`${s}T00:00:00Z`);
export const iso = (d: Date) => d.toISOString().substring(0, 10);
export const addDays = (d: Date, n: number) => new Date(d.getTime() + n * 86400000);
export const addMonths = (d: Date, n: number) => new Date(Date.UTC(d.getUTCFullYear(), d.getUTCMonth() + n, 1));
export const daysBetween = (a: Date, b: Date) => Math.round((b.getTime() - a.getTime()) / 86400000);

/** Today in the browser's zone (YYYY-MM-DD). */
export function today(): string {
  const d = new Date();
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
}

/** Date#cwday: 1 Monday .. 7 Sunday */
export const cwday = (d: Date) => d.getUTCDay() || 7;

/** ISO week number (Date#cweek). */
export function cweek(d: Date): number {
  const thursday = addDays(d, 4 - cwday(d));
  return Math.floor((thursday.getTime() - Date.UTC(thursday.getUTCFullYear(), 0, 1)) / 86400000 / 7) + 1;
}

// day_name(0) is Sunday; 2023-01-01 was a Sunday
const weekday = (n: number, style: 'long' | 'short') =>
  new Intl.DateTimeFormat(boot.locale, { weekday: style, timeZone: 'UTC' }).format(new Date(Date.UTC(2023, 0, 1 + (n % 7))));
export const dayName = (wday: number) => weekday(wday, 'long');
export const shortDayName = (wday: number) => weekday(wday, 'short');
export const monthName = (m: number) =>
  new Intl.DateTimeFormat(boot.locale, { month: 'long', timeZone: 'UTC' }).format(new Date(Date.UTC(2023, m - 1, 1)));
export const formatDate = (s: string | null | undefined) => (s ? parse(s).toLocaleDateString(boot.locale, { timeZone: 'UTC' }) : '');
