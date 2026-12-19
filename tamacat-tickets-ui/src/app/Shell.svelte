<script lang="ts">
  import { tick, type Snippet } from 'svelte';
  import { MediaQuery } from 'svelte/reactivity';
  import Alert from '@tamacat/svelte-ui/Alert.svelte';
  import Icon from '@tamacat/svelte-ui/Icon.svelte';
  import Menu from '@tamacat/svelte-ui/Menu.svelte';

  import { api, errorText } from '../lib/api';
  import { boot, t, url } from '../lib/boot';
  import Asked from './Asked.svelte';
  import DisplaySettings from './DisplaySettings.svelte';
  import { dismiss, flash, flashes, takeFlashes } from './flash.svelte.ts';

  /** Page frame: navigation, path, user menu, messages and the title. */
  let { active, path = [], title, heading, navigation = true, description, actions, children }: {
    /** path of the active navigation item */
    active: string;
    /** pages from the home page to this one, which is the last; hrefs are context-relative */
    path?: { text: string; href: string }[];
    title: string;
    /** richer content than the title */
    heading?: Snippet;
    /** false: the other pages cannot be used yet */
    navigation?: boolean;
    description?: Snippet;
    actions?: Snippet;
    children: Snippet;
  } = $props();

  // the paths are those of Redmine (ISSUES.md Q-08)
  const links = [
    ['nav.home', '/'], ['nav.projects', '/projects'], ['nav.issues', '/issues'], ['nav.activity', '/activity'],
    ['news.title', '/news'], ['nav.search', '/search'],
  ];

  let display = $state(false);
  // On a narrow page the navigation lies over the page and starts closed; beside it, the choice is kept in the browser.
  const NAV = 'ttkt.ui.nav';
  const narrow = new MediaQuery('max-width: 860px');
  let over = $state(false);
  let beside = $state(stored() !== 'closed');
  const open = $derived(narrow.current ? over : beside);
  let toggle = $state<HTMLButtonElement>();
  let closer = $state<HTMLButtonElement>();
  takeFlashes();

  function stored(): string | null {
    try {
      return window.localStorage.getItem(NAV);
    } catch {
      return null; // storage off
    }
  }

  async function show(value: boolean) {
    if (narrow.current) {
      over = value;
      await tick();
      (value ? closer : toggle)?.focus();
      return;
    }
    beside = value;
    try {
      window.localStorage.setItem(NAV, value ? 'open' : 'closed');
    } catch {
      // storage off: for this page only
    }
  }

  async function onMenu(id: string) {
    try {
      if (id === 'logout') {
        await api.post('/api/logout');
        window.location.href = url('/login');
      } else if (id === 'en' || id === 'ja') {
        await api.put('/api/session/locale', { locale: id });
        window.location.reload();
      } else if (id === 'account') {
        window.location.href = url('/my/account');
      } else if (id === 'password') {
        window.location.href = url('/my/password');
      }
    } catch (e) {
      flash('bad', errorText(e));
    }
  }
</script>

<svelte:window onkeydown={(e) => { if (e.key === 'Escape' && over && narrow.current) void show(false); }} />

<div class="frame">
  {#if navigation}
    <aside class:over class:closed={!beside}>
      <div class="top">
        <a class="brand" href={url('/')}>{t('app.title')}</a>
        <button bind:this={closer} type="button" class="ghost icon close" aria-label={t('ui.close')} title={t('ui.close')} onclick={() => void show(false)}><Icon name="close" /></button>
      </div>
      <nav id="navigation" aria-label={t('ui.navigation')}>
        {#each links as [key, href] (href)}
          <a href={url(href)} aria-current={href === active ? 'page' : undefined}>{t(key)}</a>
        {/each}
        {#if boot.user?.admin}
          <hr />
          <a href={url('/admin')} aria-current={active === '/admin' ? 'page' : undefined}>{t('nav.administration')}</a>
        {/if}
      </nav>
    </aside>
    {#if over}<button type="button" class="veil" tabindex="-1" aria-label={t('ui.close')} onclick={() => void show(false)}></button>{/if}
  {/if}

  <div class="main">
    <header>
      {#if navigation}<button bind:this={toggle} type="button" class="ghost icon" aria-label={t('ui.navigation')} title={t('ui.navigation')} aria-expanded={open} aria-controls="navigation" onclick={() => void show(!open)}><Icon name="menu" /></button>{/if}
      <nav class="path" aria-label={t('nav.breadcrumbs')}>
        {#each path.length > 0 ? [{ text: t('nav.home'), href: '/' }, ...path] : [] as p, i (i)}
          {#if i > 0}<span class="muted" aria-hidden="true">/</span>{/if}
          {#if i === path.length}<span class="here" aria-current="page">{p.text}</span>{:else}<a href={url(p.href)}>{p.text}</a>{/if}
        {/each}
      </nav>
      <button type="button" class="ghost icon" aria-label={t('display.title')} title={t('display.title')} onclick={() => (display = true)}><Icon name="settings" /></button>
      {#if boot.user}
        <Menu
          align="end"
          buttonClass="ghost"
          onselect={onMenu}
          items={[
            { id: 'account', text: t('account.title') },
            { id: 'password', text: t('password.title') },
            { id: 'en', text: 'English', checked: boot.locale === 'en', separated: true },
            { id: 'ja', text: '日本語', checked: boot.locale === 'ja' },
            { id: 'logout', text: t('nav.logout'), separated: true },
          ]}>
          {#snippet trigger()}<Icon name="user" /><span class="user">{boot.user?.name}</span><Icon name="down" />{/snippet}
        </Menu>
      {/if}
    </header>
    <main>
      {#if boot.readOnly}<Alert tone="warn"><strong>{t('readOnly.title')}</strong> {t('readOnly.body')}</Alert>{/if}
      {#if flashes.length > 0}
        <div class="flashes">
          {#each flashes as f (f.id)}<Alert tone={f.tone} onclose={() => dismiss(f.id)}>{f.text}</Alert>{/each}
        </div>
      {/if}
      <div class="title">
        <div>
          <h1>{#if heading}{@render heading()}{:else}{title}{/if}</h1>
          {#if description}<div class="muted description">{@render description()}</div>{/if}
        </div>
        {#if actions}<div class="row">{@render actions()}</div>{/if}
      </div>
      {@render children()}
    </main>
  </div>
</div>
<Asked />
{#if display}<DisplaySettings onclose={() => (display = false)} />{/if}

<style>
  .frame {
    display: flex;
    height: 100%;
  }
  aside {
    flex: 0 0 200px;
    display: flex;
    flex-direction: column;
    overflow: auto;
    background: var(--sidebar);
    color: var(--sidebar-fg);
    border-right: 1px solid var(--border);
  }
  aside a {
    color: inherit;
    text-decoration: none;
  }
  aside :focus-visible {
    outline-color: var(--sidebar-fg);
    outline-offset: -2px;
  }
  aside.closed {
    display: none;
  }
  .top {
    display: flex;
    align-items: center;
    justify-content: space-between;
    padding-right: 8px;
  }
  .top .close {
    display: none;
    color: inherit;
  }
  .top .close:hover {
    background: var(--sidebar-hover);
  }
  aside .brand {
    padding: 12px 18px;
    font-size: var(--fs-l);
    font-weight: 650;
    color: var(--sidebar-strong);
  }
  aside nav {
    display: flex;
    flex-direction: column;
    padding: 0 8px;
  }
  aside nav a {
    padding: var(--pad) 10px;
    border-radius: var(--radius-control);
  }
  aside nav a:hover {
    background: var(--sidebar-hover);
  }
  aside nav a[aria-current] {
    background: var(--sidebar-active);
    color: var(--sidebar-strong);
    font-weight: 600;
  }
  aside hr {
    width: 100%;
    margin: 8px 0;
    border: 0;
    border-top: 1px solid var(--sidebar-active);
  }

  .main {
    flex: 1;
    min-width: 0;
    display: flex;
    flex-direction: column;
  }
  header {
    flex: none;
    display: flex;
    align-items: center;
    gap: 8px;
    min-height: 40px;
    padding: 4px 8px;
    background: var(--surface);
    border-bottom: 1px solid var(--border);
  }
  .path {
    flex: 1;
    min-width: 0;
    display: flex;
    gap: 8px;
    overflow: hidden;
    white-space: nowrap;
  }
  .path a {
    text-decoration: none;
  }
  .path a:hover {
    text-decoration: underline;
  }
  .path a,
  .here {
    overflow: hidden;
    text-overflow: ellipsis;
  }
  main {
    flex: 1;
    min-height: 0;
    display: flex;
    flex-direction: column;
    gap: 12px;
    padding: 16px 20px 20px;
    overflow: auto;
  }
  /* the content keeps its height: the page scrolls */
  main > :global(*) {
    flex-shrink: 0;
  }
  /* seen also when the page is scrolled */
  .flashes {
    position: sticky;
    top: 0;
    z-index: 5;
    display: flex;
    flex-direction: column;
    gap: 8px;
  }
  .title {
    display: flex;
    flex-wrap: wrap;
    align-items: flex-start;
    justify-content: space-between;
    gap: 8px 16px;
  }
  .title h1 {
    overflow-wrap: anywhere;
  }
  .description {
    margin-top: 2px;
    overflow-wrap: anywhere;
  }
  .veil {
    display: none;
  }

  @media (max-width: 860px) {
    main {
      padding: 12px;
    }
    /* room for the path: the page and the one above it */
    .path > :global(:not(:nth-last-child(-n + 3))) {
      display: none;
    }
    .user {
      position: absolute;
      width: 1px;
      height: 1px;
      overflow: hidden;
      clip-path: inset(50%);
    }
    aside,
    aside.closed {
      display: flex;
      position: fixed;
      inset: 0 auto 0 0;
      width: 220px;
      z-index: 20;
      visibility: hidden;
      translate: -100% 0;
      transition: translate 0.15s, visibility 0.15s;
    }
    aside.over {
      visibility: visible;
      transition: translate 0.15s; /* visible at once: it gets the focus */
      translate: 0 0;
    }
    .top .close {
      display: inline-flex;
    }
    .veil,
    .veil:hover:not(:disabled) {
      display: block;
      position: fixed;
      inset: 0;
      z-index: 19;
      border: 0;
      border-radius: 0;
      background: rgb(10 15 25 / 45%);
    }
  }
</style>
