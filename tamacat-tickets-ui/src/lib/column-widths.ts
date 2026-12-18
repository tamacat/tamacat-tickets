// The widths of the issue list's columns: the subject takes the room the others leave; widths the user
// drags are kept in the browser.
import { useMemo, useRef, useState, type RefObject } from 'react';

import { boot } from './boot';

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
/** The checkbox column (not one of the definitions). */
const SELECTION_WIDTH = 56;

type Widths = Record<string, number>;

const minWidth = (id: string) => (id === 'subject' ? MIN_SUBJECT : MIN_WIDTH);

function loadWidths(): Widths {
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

function storeWidths(w: Widths): void {
  try {
    if (Object.keys(w).length) localStorage.setItem(STORAGE_KEY, JSON.stringify(w));
    else localStorage.removeItem(STORAGE_KEY);
  } catch {
    // storage off (private mode): the widths last for this page only
  }
}

function initialWidths(ids: string[], saved: Widths, available: number): Widths {
  const widths: Widths = {};
  for (const id of ids) widths[id] = saved[id] ?? DEFAULT_WIDTHS[id] ?? DEFAULT_WIDTH;
  if (ids.includes('subject')) {
    // room to spare goes to the subject, also when its width was dragged: the table fills the page anyway,
    // and the last column would take it
    const others = ids.reduce((sum, id) => (id === 'subject' ? sum : sum + widths[id]), SELECTION_WIDTH);
    widths.subject = Math.max(saved.subject ?? DEFAULT_SUBJECT, Math.floor(available - others));
  }
  return widths;
}

/**
 * The columns' widths for Cloudscape's Table (resizableColumns). It reads them only when it mounts, so it
 * takes `tableKey` as its key: a new table when the columns change or the widths are reset.
 * `room` is an element as wide as the table.
 */
export function useColumnWidths(ids: string[], room: RefObject<HTMLElement | null>) {
  const [saved, setSaved] = useState<Widths>(loadWidths);
  const [resets, setResets] = useState(0);
  const tableKey = `${resets}:${ids.join(',')}`;
  const initial = useMemo(
    () => initialWidths(ids, saved, room.current?.clientWidth ?? 0),
    // not `saved`: the mounted table has the dragged widths already
    [tableKey],
  );
  const last = useRef<{ key: string; widths: Widths }>({ key: '', widths: {} });

  return {
    tableKey,
    customized: Object.keys(saved).length > 0,
    sizeOf: (id: string) => ({ width: initial[id], minWidth: minWidth(id) }),
    /** onColumnWidthsChange: keeps the widths that changed (the others stay automatic). */
    onChange: (widths: readonly number[]) => {
      const before = last.current.key === tableKey ? last.current.widths : initial;
      const now: Widths = Object.fromEntries(ids.map((id, i) => [id, Math.round(widths[i])]));
      const next = { ...saved };
      for (const id of ids) if (now[id] !== before[id]) next[id] = now[id];
      last.current = { key: tableKey, widths: now };
      storeWidths(next);
      setSaved(next);
    },
    reset: () => {
      storeWidths({});
      setSaved({});
      setResets((n) => n + 1);
    },
  };
}
