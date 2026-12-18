import { useEffect, useState, type ReactNode } from 'react';
import AppLayout from '@cloudscape-design/components/app-layout';
import BreadcrumbGroup, { type BreadcrumbGroupProps } from '@cloudscape-design/components/breadcrumb-group';
import Flashbar, { type FlashbarProps } from '@cloudscape-design/components/flashbar';
import SideNavigation, { type SideNavigationProps } from '@cloudscape-design/components/side-navigation';
import TopNavigation, { type TopNavigationProps } from '@cloudscape-design/components/top-navigation';

import './shell.css';

import { DisplaySettings } from './DisplaySettings';

import { api, errorText } from '../lib/api';
import { boot, t, url } from '../lib/boot';

export type Flash = FlashbarProps.MessageDefinition;

/** sessionStorage key of a success message for the next page. */
export const NEXT_FLASH = 'ttkt.admin.flash';

/** Flash messages shown at the top of the content. */
export function useFlash(): [Flash[], (type: Flash['type'], content: ReactNode) => void] {
  const [items, setItems] = useState<Flash[]>([]);
  const push = (type: Flash['type'], content: ReactNode) => {
    const id = String(Date.now() + Math.random());
    setItems((list) => [
      { id, type, content, dismissible: true, onDismiss: () => setItems((l) => l.filter((i) => i.id !== id)) },
      ...list.slice(0, 4),
    ]);
  };
  useEffect(() => {
    // a success message left by the previous page (after a redirect)
    const text = sessionStorage.getItem(NEXT_FLASH);
    if (text) {
      sessionStorage.removeItem(NEXT_FLASH);
      push('success', text);
    }
    // a message the server left for this page (Redmine's flash, e.g. after the automatic registration)
    if (boot.flash) push(boot.flash.type === 'error' ? 'error' : 'success', boot.flash.text);
  }, []);
  return [items, push];
}

/** The pages under these paths come with P1; the paths are those of Redmine (ISSUES.md Q-08). */
function navigationItems(): SideNavigationProps.Item[] {
  const items: SideNavigationProps.Item[] = [
    { type: 'link', text: t('nav.home'), href: url('/') },
    { type: 'link', text: t('nav.projects'), href: url('/projects') },
    { type: 'link', text: t('nav.issues'), href: url('/issues') },
    { type: 'link', text: t('nav.activity'), href: url('/activity') },
    { type: 'link', text: t('news.title'), href: url('/news') },
    { type: 'link', text: t('nav.search'), href: url('/search') },
  ];
  if (boot.user?.admin) {
    items.push({ type: 'divider' }, { type: 'link', text: t('nav.administration'), href: url('/admin') });
  }
  return items;
}

interface ShellProps {
  /** href of the active navigation item */
  active: string;
  flash?: Flash[];
  children: ReactNode;
  navigationHide?: boolean;
  /** path from the home page; hrefs are context-relative */
  breadcrumbs?: BreadcrumbGroupProps.Item[];
  contentType?: 'default' | 'table' | 'form' | 'dashboard';
}

/** Page frame: top navigation (user menu, language, sign out), side navigation, flash messages and notices. */
export function Shell({ active, flash, children, navigationHide, breadcrumbs, contentType }: ShellProps) {
  const [menuError, setMenuError] = useState<string | null>(null);
  const [displayOpen, setDisplayOpen] = useState(false);
  const user = boot.user;

  const onMenu = async (id: string) => {
    try {
      if (id === 'logout') {
        await api.post('/api/logout');
        window.location.href = url('/login');
      } else if (id === 'account') {
        window.location.href = url('/my/account');
      } else if (id === 'password') {
        window.location.href = url('/my/password');
      } else if (id === 'lang-en' || id === 'lang-ja') {
        await api.put('/api/session/locale', { locale: id.substring(5) });
        window.location.reload();
      }
    } catch (e) {
      setMenuError(errorText(e));
    }
  };

  const messages: Flash[] = [...(flash ?? [])];
  if (boot.readOnly) {
    messages.unshift({ id: 'read-only', type: 'warning', header: t('readOnly.title'), content: t('readOnly.body') });
  }
  if (menuError) {
    messages.unshift({ id: 'menu', type: 'error', content: menuError, dismissible: true, onDismiss: () => setMenuError(null) });
  }

  return (
    <>
      <div id="ttkt-top">
        <TopNavigation
          identity={{ href: url('/'), title: t('app.title') }}
          utilities={[
            {
              type: 'button',
              iconName: 'settings',
              title: t('display.title'),
              ariaLabel: t('display.title'),
              onClick: () => setDisplayOpen(true),
            },
            ...(user
              ? [
                  {
                    type: 'menu-dropdown',
                    text: user.name,
                    description: user.login,
                    iconName: 'user-profile',
                    onItemClick: (e) => void onMenu(e.detail.id),
                    items: [
                      { id: 'account', text: t('account.title') },
                      { id: 'password', text: t('password.title') },
                      {
                        id: 'language',
                        text: t('nav.language'),
                        items: [
                          { id: 'lang-en', text: 'English', disabled: boot.locale === 'en' },
                          { id: 'lang-ja', text: '日本語', disabled: boot.locale === 'ja' },
                        ],
                      },
                      { id: 'logout', text: t('nav.logout') },
                    ],
                  },
                ]
              : []) satisfies TopNavigationProps.Utility[],
          ]}
        />
      </div>
      <DisplaySettings visible={displayOpen} onDismiss={() => setDisplayOpen(false)} />
      <AppLayout
        headerSelector="#ttkt-top"
        navigation={<SideNavigation activeHref={url(active)} items={navigationItems()} />}
        navigationHide={navigationHide}
        toolsHide
        contentType={contentType}
        breadcrumbs={
          breadcrumbs && breadcrumbs.length > 0 ? (
            <BreadcrumbGroup
              items={[{ text: t('nav.home'), href: '/' }, ...breadcrumbs].map((b) => ({ ...b, href: url(b.href) }))}
              ariaLabel={t('nav.breadcrumbs')}
            />
          ) : undefined
        }
        notifications={messages.length > 0 ? <Flashbar items={messages} /> : undefined}
        content={children}
      />
    </>
  );
}
