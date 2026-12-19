<script lang="ts">
  import Icon from '@tamacat/svelte-ui/Icon.svelte';
  import Spinner from '@tamacat/svelte-ui/Spinner.svelte';

  import { api, errorText } from '../lib/api';
  import { t } from '../lib/boot';
  import { formatTime } from '../lib/issues';
  import { attachmentPath, downloadPath, type Attachment } from '../app/attachments.ts';
  import { segments } from '../app/crumbs.ts';
  import { linesOf } from '../app/diff.ts';
  import DiffView from '../app/DiffView.svelte';
  import { flash } from '../app/flash.svelte.ts';
  import Shell from '../app/Shell.svelte';
  import { humanSize } from '../app/values.ts';
  import WikiText from '../app/WikiText.svelte';

  /**
   * The preview page of an attachment (T-211, Redmine's /attachments/{id}): an image, a PDF, a text file with line
   * numbers (Markdown and Textile formatted), a diff, a video or sound, or a download link; the container's other
   * files are paged through.
   */
  interface PreviewData {
    attachment: Attachment & { contentType: string | null };
    view: 'diff' | 'image' | 'pdf' | 'text' | 'video' | 'audio' | 'other';
    text?: string;
    html?: string;
    container: { type: string; id: number; label: string; path: string } | null;
    siblings: { id: number; filename: string }[];
  }

  let data = $state.raw<PreviewData | null>(null);
  const a = $derived(data?.attachment);
  const index = $derived(data ? data.siblings.findIndex((s) => s.id === data!.attachment.id) : -1);
  api.get<PreviewData>(`/api/attachments/${Number(segments[1])}`).then((d) => (data = d), (e) => flash('bad', errorText(e)));
</script>

{#snippet none(href: string)}<span class="muted">{t('attachment.noPreview')} <a {href}>{t('attachment.noPreviewDownload')}</a></span>{/snippet}

<Shell active="" title={a?.filename ?? t('attachment.title')} path={[...(data?.container ? [{ text: data.container.label, href: data.container.path }] : []), { text: a?.filename ?? t('attachment.title'), href: '#' }]}>
  {#snippet description()}{a ? `${a.description ? `${a.description} - ` : ''}${a.author ?? ''}, ${formatTime(a.createdOn)}` : ''}{/snippet}
  {#snippet actions()}{#if a}<a class="button" href={downloadPath(a)}><Icon name="download" />{t('attachment.download')} ({humanSize(a.filesize)})</a>{/if}{/snippet}
  {#if !data || !a}
    <Spinner />
  {:else}
    {@const href = downloadPath(a)}
    <div class="card ttkt-pad">
      {#if data.view === 'image'}
        <div><img class="ttkt-filecontent-image" src={href} alt={a.filename} /></div>
      {:else if data.view === 'pdf'}
        <div><a {href} target="_blank" rel="noreferrer">{t('attachment.fullView')}</a></div>
        <object class="ttkt-filecontent-pdf" data={href} type="application/pdf" title={a.filename}>{@render none(href)}</object>
      {:else if data.view === 'text' && data.html != null}
        <WikiText html={data.html} />
      {:else if data.view === 'text'}
        <div class="ttkt-filecontent">
          <table>
            <tbody>
              {#each linesOf(data.text ?? '') as line, i (i)}
                <tr id="L{i + 1}"><th class="line-num"><a href="#L{i + 1}" aria-label="{t('attachment.lineNumber')} {i + 1}">{i + 1}</a></th><td class="line-code">{line || '\u00a0'}</td></tr>
              {/each}
            </tbody>
          </table>
        </div>
      {:else if data.view === 'diff'}
        <DiffView text={data.text ?? ''} />
      {:else if data.view === 'video'}
        <!-- svelte-ignore a11y_media_has_caption (a user's file: there are none) -->
        <video class="ttkt-filecontent-media" src={href} controls>{@render none(href)}</video>
      {:else if data.view === 'audio'}
        <audio class="ttkt-filecontent-media" src={href} controls>{@render none(href)}</audio>
      {:else}
        {@render none(href)}
      {/if}
    </div>
    {#if data.siblings.length > 1 && index >= 0}
      {@const previous = data.siblings[index - 1]}
      {@const next = data.siblings[index + 1]}
      <nav class="row" aria-label={t('wiki.files')}>
        {#if previous}<a href={attachmentPath(previous)}>« {t('attachment.previous')}</a>{:else}<span class="muted">« {t('attachment.previous')}</span>{/if}
        {index + 1}/{data.siblings.length}
        {#if next}<a href={attachmentPath(next)}>{t('attachment.next')} »</a>{:else}<span class="muted">{t('attachment.next')} »</span>{/if}
      </nav>
    {/if}
  {/if}
</Shell>
