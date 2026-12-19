// Messages at the top of the page.
import { boot } from '../lib/boot';

export type Tone = 'ok' | 'bad' | 'warn' | 'info';

/** sessionStorage key of a success message for the next page. */
const NEXT = 'ttkt.admin.flash';
let last = 0;
let taken = false;

export const flashes = $state<{ id: number; tone: Tone; text: string }[]>([]);

export function flash(tone: Tone, text: string): void {
  flashes.unshift({ id: ++last, tone, text });
  flashes.splice(5);
}

export function dismiss(id: number): void {
  const i = flashes.findIndex((f) => f.id === id);
  if (i >= 0) flashes.splice(i, 1);
}

/** Keeps a success message for the next page of this tab. */
export function flashNextPage(text: string): void {
  try {
    window.sessionStorage.setItem(NEXT, text);
  } catch {
    // storage unavailable: the message is lost
  }
}

/** The messages left by the previous page and by the server (Redmine's flash). Called by the page frame. */
export function takeFlashes(): void {
  // a page may replace its frame (a missing wiki page: the form to create it)
  if (taken) return;
  taken = true;
  try {
    const text = window.sessionStorage.getItem(NEXT);
    if (text) {
      window.sessionStorage.removeItem(NEXT);
      flash('ok', text);
    }
  } catch {
    // storage unavailable
  }
  if (boot.flash) flash(boot.flash.type === 'error' ? 'bad' : 'ok', boot.flash.text);
}
