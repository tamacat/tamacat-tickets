// The look of the pages: a color theme over Cloudscape's tokens, light / dark, density and the colors
// of the issue list's rows. Chosen by each user in "Display settings" and kept in the browser.
import { applyDensity, applyMode, Density, Mode } from '@cloudscape-design/global-styles';
import { generateThemeStylesheet, type Theme } from '@cloudscape-design/components/theming';

export type ThemeId = 'tamacat' | 'forest' | 'sunset' | 'slate' | 'cloudscape';
export type ModeId = 'system' | 'light' | 'dark';
export type DensityId = 'comfortable' | 'compact';

export interface UiPrefs {
  theme: ThemeId;
  mode: ModeId;
  density: DensityId;
  /** the issue list's rows colored by priority and closed status */
  rowColors: boolean;
}

export const DEFAULT_PREFS: UiPrefs = { theme: 'tamacat', mode: 'system', density: 'comfortable', rowColors: true };

const STORAGE_KEY = 'ttkt.ui.prefs';

const THEME_IDS: ThemeId[] = ['tamacat', 'forest', 'sunset', 'slate', 'cloudscape'];

/** A palette: the accent, its hover / active shades, the page background and the top bar. */
interface Palette {
  accent: { light: string; dark: string };
  hover: { light: string; dark: string };
  active: { light: string; dark: string };
  /** a light tint of the accent: selected items, hovered buttons */
  tint: { light: string; dark: string };
  page: string;
  panel: string;
  bar: string;
  barText: string;
  barMuted: string;
  /** radius of buttons / inputs / containers (px) */
  radius: { control: string; container: string };
}

/** The swatches of the settings dialog. */
export const SWATCHES: Record<ThemeId, string[]> = {
  tamacat: ['#5b4bdb', '#2b2470', '#f6f5fb'],
  forest: ['#0f7b6c', '#12352f', '#f3f7f5'],
  sunset: ['#d4491c', '#3b2418', '#fbf7f2'],
  slate: ['#1f2937', '#ffffff', '#f8fafc'],
  cloudscape: ['#006ce0', '#0f141a', '#ffffff'],
};

const SANS =
  '"Inter", "Segoe UI", "Hiragino Sans", "Hiragino Kaku Gothic ProN", "Noto Sans JP", "Yu Gothic UI", Meiryo, system-ui, sans-serif';
const MONO = '"Cascadia Code", "SFMono-Regular", Menlo, Consolas, "Noto Sans Mono", monospace';

const PALETTES: Record<Exclude<ThemeId, 'cloudscape'>, Palette> = {
  tamacat: {
    accent: { light: '#5b4bdb', dark: '#a99cff' },
    hover: { light: '#4a3bc4', dark: '#c0b6ff' },
    active: { light: '#3c2fa6', dark: '#d4ceff' },
    tint: { light: '#efedfc', dark: '#2a2550' },
    page: '#f6f5fb',
    panel: '#fbfaff',
    bar: '#2b2470',
    barText: '#ffffff',
    barMuted: '#d6d1ff',
    radius: { control: '8px', container: '14px' },
  },
  forest: {
    accent: { light: '#0f7b6c', dark: '#5fd3bf' },
    hover: { light: '#0b6457', dark: '#86e0d0' },
    active: { light: '#084e44', dark: '#a8eadf' },
    tint: { light: '#e3f3ef', dark: '#163d37' },
    page: '#f3f7f5',
    panel: '#f9fcfb',
    bar: '#12352f',
    barText: '#ffffff',
    barMuted: '#bfe3db',
    radius: { control: '6px', container: '10px' },
  },
  sunset: {
    accent: { light: '#d4491c', dark: '#ff9a6b' },
    hover: { light: '#b83c14', dark: '#ffb28e' },
    active: { light: '#97300f', dark: '#ffc7ab' },
    tint: { light: '#fdeee6', dark: '#4a2a1d' },
    page: '#fbf7f2',
    panel: '#fffcf8',
    bar: '#3b2418',
    barText: '#ffffff',
    barMuted: '#f3d4c3',
    radius: { control: '10px', container: '16px' },
  },
  slate: {
    accent: { light: '#1f2937', dark: '#e5e7eb' },
    hover: { light: '#111827', dark: '#f3f4f6' },
    active: { light: '#000000', dark: '#ffffff' },
    tint: { light: '#eef0f3', dark: '#2b3340' },
    page: '#f8fafc',
    panel: '#ffffff',
    bar: '#ffffff',
    barText: '#111827',
    barMuted: '#4b5563',
    radius: { control: '4px', container: '6px' },
  },
};

/** Cloudscape's tokens for a palette. Backgrounds change in light mode only: the dark mode keeps Cloudscape's. */
function tokensOf(p: Palette): Theme {
  const darkBar = p.bar !== '#ffffff';
  return {
    tokens: {
      fontFamilyBase: SANS,
      fontFamilyHeading: SANS,
      fontFamilyDisplay: SANS,
      fontFamilyMonospace: MONO,

      colorTextAccent: p.accent,
      colorTextLinkDefault: p.accent,
      colorTextLinkHover: p.hover,
      colorBackgroundButtonPrimaryDefault: p.accent,
      colorBackgroundButtonPrimaryHover: p.hover,
      colorBackgroundButtonPrimaryActive: p.active,
      colorBorderButtonNormalDefault: p.accent,
      colorBorderButtonNormalHover: p.hover,
      colorBorderButtonNormalActive: p.active,
      colorTextButtonNormalDefault: p.accent,
      colorTextButtonNormalHover: p.hover,
      colorTextButtonNormalActive: p.active,
      colorBackgroundButtonNormalHover: p.tint,
      colorBackgroundButtonNormalActive: p.tint,
      colorTextLinkButtonNormalDefault: p.accent,
      colorTextLinkButtonNormalHover: p.hover,
      colorTextLinkButtonNormalActive: p.active,
      colorBackgroundControlChecked: p.accent,
      colorBorderItemFocused: p.accent,
      colorBorderInputFocused: p.accent,
      colorBorderItemSelected: p.accent,
      colorBackgroundItemSelected: p.tint,
      colorBackgroundDropdownItemHover: p.tint,
      colorBackgroundSegmentActive: p.accent,
      colorBackgroundProgressBarValueDefault: p.accent,
      colorTextInteractiveActive: p.active,

      colorBackgroundLayoutMain: { light: p.page, dark: '#161d26' },
      colorBackgroundLayoutPanelContent: { light: p.panel, dark: '#161d26' },

      borderRadiusButton: p.radius.control,
      borderRadiusInput: p.radius.control,
      borderRadiusDropdown: p.radius.control,
      borderRadiusItem: p.radius.control,
      borderRadiusToken: p.radius.control,
      borderRadiusTiles: p.radius.control,
      borderRadiusSideNavigationItem: p.radius.control,
      borderRadiusContainer: p.radius.container,
      borderRadiusAlert: p.radius.container,
      borderRadiusFlashbar: p.radius.container,
      borderRadiusDialog: p.radius.container,
      borderRadiusPopover: p.radius.container,
      borderRadiusCardDefault: p.radius.container,
    },
    contexts: {
      'top-navigation': {
        tokens: {
          colorBackgroundContainerContent: { light: p.bar, dark: darkBar ? p.bar : '#0f141a' },
          colorTextTopNavigationTitle: { light: p.barText, dark: darkBar ? p.barText : '#ffffff' },
          colorTextInteractiveDefault: { light: p.barMuted, dark: darkBar ? p.barMuted : '#c6c6cd' },
          colorTextInteractiveHover: { light: p.barText, dark: '#ffffff' },
          colorTextInteractiveActive: { light: p.barText, dark: '#ffffff' },
          colorBorderDividerDefault: { light: darkBar ? 'transparent' : '#e5e7eb', dark: 'transparent' },
        },
      },
    },
  };
}

function valid(raw: unknown): UiPrefs {
  const o = (raw && typeof raw === 'object' ? raw : {}) as Partial<UiPrefs>;
  return {
    theme: THEME_IDS.includes(o.theme as ThemeId) ? (o.theme as ThemeId) : DEFAULT_PREFS.theme,
    mode: o.mode === 'light' || o.mode === 'dark' || o.mode === 'system' ? o.mode : DEFAULT_PREFS.mode,
    density: o.density === 'compact' ? 'compact' : 'comfortable',
    rowColors: typeof o.rowColors === 'boolean' ? o.rowColors : DEFAULT_PREFS.rowColors,
  };
}

export function loadPrefs(): UiPrefs {
  try {
    return valid(JSON.parse(localStorage.getItem(STORAGE_KEY) ?? 'null'));
  } catch {
    return { ...DEFAULT_PREFS };
  }
}

let current: UiPrefs = DEFAULT_PREFS;
let themeSheet: CSSStyleSheet | null = null;
const media = typeof window !== 'undefined' ? window.matchMedia('(prefers-color-scheme: dark)') : null;
const listeners = new Set<(p: UiPrefs) => void>();

/**
 * The theme's CSS as a constructed style sheet: Cloudscape's applyTheme adds a <style> element, which the
 * Content-Security-Policy (style-src 'self') blocks.
 */
function applyColorTheme(theme: ThemeId): void {
  if (!themeSheet) {
    themeSheet = new CSSStyleSheet();
    document.adoptedStyleSheets = [...document.adoptedStyleSheets, themeSheet];
  }
  if (theme === 'cloudscape') {
    themeSheet.replaceSync('');
    return;
  }
  const p = PALETTES[theme];
  // the links in formatted texts are plain <a>, not Cloudscape's
  const links = `.ttkt-wiki a { color: ${p.accent.light}; } .awsui-dark-mode .ttkt-wiki a { color: ${p.accent.dark}; }`;
  themeSheet.replaceSync(`${generateThemeStylesheet({ theme: tokensOf(p) })}\n${links}`);
}

function applyColorMode(): void {
  const dark = current.mode === 'dark' || (current.mode === 'system' && !!media?.matches);
  applyMode(dark ? Mode.Dark : Mode.Light);
}

/** Applies the preferences to the page (and keeps following the OS while the mode is "system"). */
export function applyPrefs(p: UiPrefs): void {
  const themeChanged = p.theme !== current.theme || themeSheet === null;
  current = p;
  if (themeChanged) applyColorTheme(p.theme);
  applyColorMode();
  applyDensity(p.density === 'compact' ? Density.Compact : Density.Comfortable);
  const root = document.documentElement;
  root.dataset.ttktTheme = p.theme;
  root.dataset.ttktRows = p.rowColors ? 'on' : 'off';
  listeners.forEach((l) => l(p));
}

/** Saves and applies. */
export function savePrefs(p: UiPrefs): void {
  try {
    localStorage.setItem(STORAGE_KEY, JSON.stringify(p));
  } catch {
    // storage off (private mode): the choice lasts for this page only
  }
  applyPrefs(p);
}

export function currentPrefs(): UiPrefs {
  return current;
}

export function onPrefsChange(l: (p: UiPrefs) => void): () => void {
  listeners.add(l);
  return () => listeners.delete(l);
}

/** At start: the saved preferences; another tab's change is followed too. */
export function initPrefs(): void {
  applyPrefs(loadPrefs());
  media?.addEventListener('change', applyColorMode);
  window.addEventListener('storage', (e) => {
    if (e.key === STORAGE_KEY) applyPrefs(loadPrefs());
  });
}

/** Redmine's position_name of a priority as a level of the row colors. */
export function priorityLevel(positionName: string | undefined): 'lowest' | 'low' | 'high' | 'highest' | null {
  if (!positionName) return null;
  if (positionName === 'lowest') return 'lowest';
  if (positionName === 'highest') return 'highest';
  if (positionName.startsWith('low')) return 'low';
  if (positionName.startsWith('high')) return 'high';
  return null;
}
