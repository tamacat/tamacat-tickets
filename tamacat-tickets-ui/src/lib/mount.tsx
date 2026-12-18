import '@cloudscape-design/global-styles/index.css';

import { StrictMode, type ReactNode } from 'react';
import { createRoot } from 'react-dom/client';
import { I18nProvider } from '@cloudscape-design/components/i18n';
import enMessages from '@cloudscape-design/components/i18n/messages/all.en';
import jaMessages from '@cloudscape-design/components/i18n/messages/all.ja';

import { boot } from './boot';
import { initPrefs } from './theme';

/** Renders a page with Cloudscape i18n (en / ja). */
export function mount(page: ReactNode): void {
  // the user's display settings (theme, light / dark, density); light / dark follows the OS by default
  initPrefs();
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
