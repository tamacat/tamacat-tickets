// The look of the pages (color theme, light / dark, density, colors of the issue list's rows): chosen by each
// user in "Display settings" and kept in the browser.
export const THEMES = ['tamacat', 'forest', 'sunset', 'slate', 'standard'] as const;
export const MODES = ['system', 'light', 'dark'] as const;
export const DENSITIES = ['comfortable', 'compact'] as const;

export interface Display {
  theme: (typeof THEMES)[number];
  mode: (typeof MODES)[number];
  density: (typeof DENSITIES)[number];
  /** the issue list's rows colored by priority and closed status */
  rowColors: boolean;
}

export const DEFAULTS: Display = { theme: 'tamacat', mode: 'system', density: 'comfortable', rowColors: true };

const KEY = 'ttkt.ui.prefs';
const dark = window.matchMedia('(prefers-color-scheme: dark)');

export function loadDisplay(): Display {
  let v: Partial<Display> | null = null;
  try {
    v = JSON.parse(window.localStorage.getItem(KEY) ?? 'null') as Partial<Display> | null;
  } catch {
    // unreadable: defaults
  }
  return {
    // "cloudscape": what the standard theme was called before
    theme: THEMES.find((x) => x === ((v?.theme as string) === 'cloudscape' ? 'standard' : v?.theme)) ?? DEFAULTS.theme,
    mode: MODES.find((x) => x === v?.mode) ?? DEFAULTS.mode,
    density: DENSITIES.find((x) => x === v?.density) ?? DEFAULTS.density,
    rowColors: typeof v?.rowColors === 'boolean' ? v.rowColors : DEFAULTS.rowColors,
  };
}

let current = DEFAULTS;

export function saveDisplay(d: Display): void {
  try {
    window.localStorage.setItem(KEY, JSON.stringify(d));
  } catch {
    // storage off (private mode): the choice lasts for this page only
  }
  applyDisplay(d);
}

export function applyDisplay(d: Display): void {
  current = d;
  const root = document.documentElement;
  root.dataset.color = d.theme;
  root.dataset.theme = d.mode === 'dark' || (d.mode === 'system' && dark.matches) ? 'dark' : 'light';
  root.dataset.density = d.density === 'compact' ? 'compact' : 'standard';
  root.dataset.ttktRows = d.rowColors ? 'on' : 'off';
}

/** At start: the saved settings; changes of the system and of another tab are followed. */
export function initDisplay(): void {
  applyDisplay(loadDisplay());
  dark.addEventListener('change', () => applyDisplay(current));
  window.addEventListener('storage', (e) => {
    if (e.key === KEY) applyDisplay(loadDisplay());
  });
}
