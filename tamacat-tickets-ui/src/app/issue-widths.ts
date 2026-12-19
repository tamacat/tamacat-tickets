// The widths of the issue list's columns: the subject takes the room the others leave; widths the user
// drags are kept in the browser.
import { boot } from '../lib/boot';

const STORAGE_KEY = 'ttkt.issues.columnWidths';

/** The narrowest a column can be dragged to; the subject's is larger. */
const MIN_WIDTH = 70;
const MIN_SUBJECT = 200;
/** The subject's width when there is little room: the table scrolls sideways instead. */
const DEFAULT_SUBJECT = 480;
const DEFAULT_WIDTH = 120;
/** A date-time on one line: the English one is longer ("12/10/2026, 10:56:06 PM"). */
const TIME_WIDTH = boot.locale === 'ja' ? 180 : 210;
const DEFAULT_WIDTHS: Record<string, number> = {
  id: 70,
  project: 190,
  tracker: 130,
  status: 140,
  priority: 110,
  author: 120,
  assigned_to: 120,
  category: 120,
  fixed_version: 150,
  updated_on: TIME_WIDTH,
  created_on: TIME_WIDTH,
  closed_on: TIME_WIDTH,
};
export type Widths = Record<string, number>;

export const minWidth = (id: string) => (id === 'subject' ? MIN_SUBJECT : MIN_WIDTH);

export function loadWidths(): Widths {
  try {
    const raw: unknown = JSON.parse(localStorage.getItem(STORAGE_KEY) ?? '{}');
    return Object.fromEntries(
      Object.entries(raw && typeof raw === 'object' ? raw : {}).filter(
        (e): e is [string, number] => typeof e[1] === 'number' && e[1] >= minWidth(e[0]) && e[1] <= 5000,
      ),
    );
  } catch {
    return {};
  }
}

export function storeWidths(w: Widths): void {
  try {
    if (Object.keys(w).length) localStorage.setItem(STORAGE_KEY, JSON.stringify(w));
    else localStorage.removeItem(STORAGE_KEY);
  } catch {
    // storage off (private mode): the widths last for this page only
  }
}

export const widthOf = (id: string, saved: Widths): number => saved[id] ?? (id === 'subject' ? DEFAULT_SUBJECT : DEFAULT_WIDTHS[id] ?? DEFAULT_WIDTH);
