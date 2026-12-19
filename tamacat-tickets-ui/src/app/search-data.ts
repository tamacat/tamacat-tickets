// The search's results as /api/search gives them, and its form.
import { t } from '../lib/boot';
import { issuePath } from '../lib/issues';
import { projectPath } from '../lib/projects';

export interface Hit {
  kind: 'issues' | 'news' | 'documents' | 'changesets' | 'wiki_pages' | 'messages' | 'projects';
  id: number;
  type: string;
  datetime: string | null;
  project: { identifier: string; name: string };
  data: Record<string, string>;
  description: string;
}

export interface SearchData {
  redirect?: number;
  project: { identifier: string; name: string } | null;
  scopes: string[];
  question: string;
  tokens: string[];
  objectTypes: string[];
  scope: string[];
  count: number;
  countByType: Record<string, number>;
  page: number;
  perPage: number;
  results: Hit[];
}

function escapeRegExp(s: string): string {
  return s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
}

/** A part of a text; {@code token}: the number of the word searched for that it is. */
export interface Part {
  text: string;
  token?: number;
}

/** Redmine's highlight_tokens: the tokens marked, long text between them shortened, about 1200 characters at most. */
export function highlight(text: string, tokens: string[]): Part[] {
  if (!text || tokens.length === 0) return [{ text }];
  const out: Part[] = [];
  let length = 0;
  for (const [i, words] of text.split(new RegExp(`(${tokens.map(escapeRegExp).join('|')})`, 'i')).entries()) {
    if (length > 1200) {
      out.push({ text: '...' });
      break;
    }
    if (i % 2 === 0) {
      const chars = [...words];
      const s = chars.length > 100 ? `${chars.slice(0, 45).join('')} ... ${chars.slice(-45).join('')}` : words;
      out.push({ text: s });
      length += s.length;
    } else {
      out.push({ text: words, token: Math.max(0, tokens.findIndex((x) => x.toLowerCase() === words.toLowerCase())) % 4 });
      length += words.length;
    }
  }
  return out;
}

export function truncate(s: string, max: number): string {
  const chars = [...s];
  return chars.length > max ? `${chars.slice(0, max - 3).join('')}...` : s;
}

/** Redmine's event_title and event_url of a result. */
export function titleAndHref(h: Hit): [string, string] {
  switch (h.kind) {
    case 'issues':
      return [`${h.data.tracker} #${h.id} (${h.data.status}): ${h.data.subject}`, issuePath(h.id)];
    case 'news':
      return [h.data.title, `/news/${h.id}`];
    case 'documents':
      return [`${t('document.document')}: ${h.data.title}`, `/documents/${h.id}`];
    case 'changesets': {
      // Changeset#title: "Revision {format_identifier} ({repository}): {short comments}"
      const repo = h.data.repository ? ` (${h.data.repository})` : '';
      const comments = String(h.data.shortComments).trim() ? `: ${h.data.shortComments}` : '';
      return [
        `${t('repository.revision')} ${h.data.formatIdentifier}${repo}${comments}`,
        `${projectPath(h.project.identifier)}/repository/${encodeURIComponent(String(h.data.repositoryParam))}/revisions/${encodeURIComponent(String(h.data.identifier))}`,
      ];
    }
    case 'messages': {
      const topic = Number(h.data.topicId);
      return [
        `${h.data.board}: ${h.data.subject}`,
        `/boards/${Number(h.data.boardId)}/topics/${topic}${topic !== h.id ? `?r=${h.id}#message-${h.id}` : ''}`,
      ];
    }
    case 'wiki_pages':
      return [t('search.wiki', { title: h.data.title }), `${projectPath(h.project.identifier)}/wiki/${encodeURIComponent(h.data.title)}`];
    case 'projects':
      return [t('search.project', { name: h.data.name }), projectPath(h.project.identifier)];
  }
}

export interface FormState {
  q: string;
  scope: string;
  allWords: boolean;
  titlesOnly: boolean;
  types: string[];
  openIssues: boolean;
  attachments: string;
}

export function formOf(p: URLSearchParams, projectKey: string | null): FormState {
  return {
    q: p.get('q') ?? '',
    scope: p.get('scope') ?? (projectKey ? '' : 'all'),
    allWords: p.has('all_words') ? (p.get('all_words') ?? '') !== '' : true,
    titlesOnly: (p.get('titles_only') ?? '') !== '',
    types: ['issues', 'news', 'documents', 'wiki_pages', 'messages', 'projects'].filter((x) => (p.get(x) ?? '') !== ''),
    openIssues: (p.get('open_issues') ?? '') !== '',
    attachments: p.get('attachments') || '0',
  };
}

export function paramsOf(f: FormState, page?: number): URLSearchParams {
  const p = new URLSearchParams();
  p.set('q', f.q);
  if (f.scope) p.set('scope', f.scope);
  p.set('all_words', f.allWords ? '1' : '');
  p.set('titles_only', f.titlesOnly ? '1' : '');
  f.types.forEach((x) => p.set(x, '1'));
  if (f.openIssues) p.set('open_issues', '1');
  p.set('attachments', f.attachments);
  if (page && page > 1) p.set('page', String(page));
  return p;
}
