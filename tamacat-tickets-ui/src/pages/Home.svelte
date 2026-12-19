<script lang="ts">
  import Section from '@tamacat/svelte-ui/Section.svelte';

  import { api } from '../lib/api';
  import { boot, t, url } from '../lib/boot';
  import { formatTime } from '../lib/issues';
  import Shell from '../app/Shell.svelte';

  interface LatestNews {
    id: number;
    title: string;
    summary: string;
    author: string | null;
    createdOn: string | null;
    project: { name: string };
  }

  // WelcomeController#index: News.latest (5)
  let news = $state.raw<LatestNews[]>([]);
  api.get<{ items: LatestNews[] }>('/api/news?limit=5').then((d) => (news = d.items), () => {});
</script>

<Shell active="/" title={t('home.welcome', { name: boot.user?.name ?? '' })}>
  <Section title={t('home.start')}>
    <div class="row">
      <a class="button" href={url('/projects')}>{t('nav.projects')}</a>
      <a class="button" href={url('/issues')}>{t('nav.issues')}</a>
    </div>
    <span class="muted small">{t('home.version', { version: boot.version })}</span>
  </Section>
  {#if news.length > 0}
    <Section title={t('news.latest')}>
      {#snippet actions()}<a href={url('/news')}>{t('news.viewAll')}</a>{/snippet}
      {#each news as n (n.id)}
        <div>
          <div>{n.project.name}: <a href={url(`/news/${n.id}`)}>{n.title}</a></div>
          {#if n.summary}<div>{n.summary}</div>{/if}
          <div class="muted small">{t('news.addedBy', { author: n.author ?? '', time: formatTime(n.createdOn) })}</div>
        </div>
      {/each}
    </Section>
  {/if}
</Shell>
