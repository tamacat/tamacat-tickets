import '@cloudscape-design/global-styles/index.css';

import { StrictMode, type ReactNode } from 'react';
import { createRoot } from 'react-dom/client';
import { applyMode, Mode } from '@cloudscape-design/global-styles';
import { I18nProvider } from '@cloudscape-design/components/i18n';
import enMessages from '@cloudscape-design/components/i18n/messages/all.en';
import jaMessages from '@cloudscape-design/components/i18n/messages/all.ja';

import { boot } from './boot';

/** Follows the light / dark setting of the operating system. */
function followColorScheme(): void {
  const media = window.matchMedia('(prefers-color-scheme: dark)');
  const apply = () => applyMode(media.matches ? Mode.Dark : Mode.Light);
  apply();
  media.addEventListener('change', apply);
}

/** Renders a page with Cloudscape i18n (en / ja). */
export function mount(page: ReactNode): void {
  followColorScheme();
  document.documentElement.lang = boot.locale;
  const root = document.getElementById('root');
  if (!root) return;
  createRoot(root).render(
    <StrictMode>
      <I18nProvider locale={boot.locale} messages={[enMessages, jaMessages]}>
        {page}
      </I18nProvider>
    </StrictMode>,
  );
}
