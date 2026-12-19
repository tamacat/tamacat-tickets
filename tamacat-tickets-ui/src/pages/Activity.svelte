<script lang="ts">
  import Field from '@tamacat/svelte-ui/Field.svelte';
  import Icon from '@tamacat/svelte-ui/Icon.svelte';
  import Section from '@tamacat/svelte-ui/Section.svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { api, errorText } from '../lib/api';
  import { boot, t, url } from '../lib/boot';
  import { dateText } from '../lib/dates';
  import { projectPath } from '../lib/projects';
  import { titleAndHref, type ActivityData } from '../app/activity-data.ts';
  import { today } from '../app/days.ts';
  import { flash } from '../app/flash.svelte.ts';
  import Shell from '../app/Shell.svelte';

  /** The activity (Redmine: /activity, /projects/{identifier}/activity). */
  const match = window.location.pathname.substring(boot.contextPath.length).match(/^\/projects\/([^/]+)\/activity\/?$/);
  const projectKey = match ? decodeURIComponent(match[1]) : null;

  let data = $state.raw<ActivityData | null>(null);
  let loading = $state(false);
  let from = $state('');
  let userId = $state('');
  let show = $state<string[]>([]);
  let withSubprojects = $state(false);
  let asked = 0;

  async function load() {
    const n = ++asked;
    const p = new URLSearchParams(window.location.search);
    if (projectKey) p.set('project', projectKey);
    loading = true;
    try {
      const d = await api.get<ActivityData>(`/api/activity?${p}`);
      if (n !== asked) return;
      data = d;
      from = d.to;
      userId = d.author ? String(d.author.id) : '';
      show = d.scope;
      withSubprojects = d.withSubprojects;
    } catch (e) {
      if (n !== asked) return;
      flash('bad', errorText(e));
    }
    loading = false;
  }
  void load();

  function go(p: URLSearchParams) {
    window.history.pushState(null, '', `${window.location.pathname}?${p}`);
    void load();
  }

  /** The page of other days, with the current parameters (Redmine: request.query_parameters.merge(from:)). */
  function page(date: string) {
    const p = new URLSearchParams(window.location.search);
    p.set('from', date);
    p.delete('submit');
    go(p);
  }

  function apply(ev: SubmitEvent) {
    ev.preventDefault();
    const p = new URLSearchParams();
    if (from) p.set('from', from);
    if (userId) p.set('user_id', userId);
    show.forEach((s) => p.set(`show_${s}`, '1'));
    if (data?.project?.subprojects) p.set('with_subprojects', withSubprojects ? '1' : '0');
    p.set('submit', '1');
    go(p);
  }

  const time = (s: string | null) => (s ? new Date(s).toLocaleTimeString(boot.locale, { hour: '2-digit', minute: '2-digit' }) : '');
  const title = $derived(data?.author ? t('activity.userTitle', { user: data.author.name }) : t('activity.title'));
</script>

<svelte:window onpopstate={() => void load()} />

<Shell active="/activity" {title} path={projectKey
  ? [{ text: t('nav.projects'), href: '/projects' }, { text: data?.project?.name ?? projectKey, href: projectPath(projectKey) }, { text: t('activity.title'), href: `${projectPath(projectKey)}/activity` }]
  : [{ text: t('activity.title'), href: '/activity' }]}>
  {#snippet description()}{data ? t('activity.range', { from: dateText(data.from), to: dateText(data.to) }) : ''}{/snippet}
  {#if !data}
    <Spinner />
  {:else}
    <div class="ttkt-side">
      <div class="stack" class:busy={loading}>
        {#each data.eventDays as d (d.date)}
          <Section title={d.date === today() ? t('activity.today') : dateText(d.date)}>
            <div class="ttkt-events">
              {#each d.events as e (`${e.kind}-${e.id}`)}
                {@const [text, href] = titleAndHref(e)}
                <div class="ttkt-event" class:ttkt-event-grouped={e.grouped} class:ttkt-event-me={boot.user && e.author?.id === boot.user.id}>
                  <div class="ttkt-event-title">
                    <span class="ttkt-event-icon ttkt-type-{e.type}" aria-hidden="true"></span>
                    <span class="muted">{time(e.datetime)}</span>
                    {#if data.project?.identifier !== e.project.identifier}<strong>{e.project.name}</strong>{/if}
                    <a href={url(href)}>{text}</a>
                  </div>
                  <div class="ttkt-event-body"><span class="ttkt-event-description">{e.description}</span>{#if e.author}{' '}<span class="muted small">{e.author.name}</span>{/if}</div>
                </div>
              {/each}
            </div>
          </Section>
        {:else}<div class="card none muted">{t('activity.noData')}</div>{/each}
        <div class="row">
          <button type="button" onclick={() => page(data!.previous)}><Icon name="left" />{t('activity.previous')}</button>
          {#if data.next}<button type="button" onclick={() => page(data!.next!)}>{t('activity.next')}<Icon name="right" /></button>{/if}
        </div>
      </div>
      <form onsubmit={apply}>
        <Section title={t('issues.filters', { n: show.length })}>
          <Field label={t('activity.daysUpTo', { days: data.days })}><input type="date" bind:value={from} /></Field>
          <Field label={t('activity.user')}>
            <select bind:value={userId}>
              <option value="">{t('activity.anyUser')}</option>
              {#if boot.user}<option value={String(boot.user.id)}>{t('activity.me')}</option>{/if}
              {#each data.authors.filter((a) => a.id !== boot.user?.id) as a (a.id)}<option value={String(a.id)}>{a.name}</option>{/each}
            </select>
          </Field>
          {#each data.eventTypes as type (type)}<label class="check"><input type="checkbox" bind:group={show} value={type} />{t(`activity.type.${type}`)}</label>{/each}
          {#if data.project?.subprojects}<label class="check"><input type="checkbox" bind:checked={withSubprojects} />{t('activity.subprojects')}</label>{/if}
          <div><button type="submit">{t('activity.apply')}</button></div>
        </Section>
      </form>
    </div>
  {/if}
</Shell>

<style>
  .busy {
    opacity: 0.6;
  }
  .none {
    padding: 24px 16px;
  }
</style>
