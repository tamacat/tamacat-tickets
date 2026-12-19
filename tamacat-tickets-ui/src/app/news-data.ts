// News (T-601) as /api/news gives them. Redmine's /news, /projects/{id}/news, /news/{id}[/edit], /news/new, /projects/{id}/news/new.
import { t } from '../lib/boot';
import { formatTime } from '../lib/issues';
import type { Attachment, ThumbnailSettings } from './attachments.ts';
import { projectCrumbs, segments, type Crumb, type ProjectRef } from './crumbs.ts';
import type { ReactionData } from './Reaction.svelte';

export interface NewsItem {
  id: number;
  title: string;
  summary: string;
  description: string;
  commentsCount: number;
  project: ProjectRef;
  author: string | null;
  createdOn: string | null;
  html?: string;
}

export interface Comment {
  id: number;
  authorId: number | null;
  author: string | null;
  createdOn: string | null;
  html: string;
  reaction?: ReactionData;
}

export interface NewsData {
  news: NewsItem;
  html: string;
  attachments: Attachment[];
  thumbnails: ThumbnailSettings;
  comments: Comment[];
  rights: { manage: boolean; comment: boolean; watch: boolean };
  watching: boolean;
  reaction?: ReactionData;
}

export const route = ((): { view: 'list' | 'show' | 'form'; project?: string; id?: number } => {
  if (segments[0] === 'projects') return { view: segments[3] === 'new' ? 'form' : 'list', project: segments[1] };
  if (segments[1] === 'new') return { view: 'form' };
  if (segments[1]) return { view: segments[2] === 'edit' ? 'form' : 'show', id: Number(segments[1]) };
  return { view: 'list' };
})();

export const newsPath = (id: number) => `/news/${id}`;

export const crumbs = (project: ProjectRef | null | undefined, ...pages: Crumb[]) =>
  project ? projectCrumbs(project, t('news.title'), 'news', ...pages) : [{ text: t('news.title'), href: '/news' }, ...pages];

/** The author, the date and the number of comments. */
export const byline = (n: NewsItem) =>
  t('news.addedBy', { author: n.author ?? '', time: formatTime(n.createdOn) }) + (n.commentsCount > 0 ? ` · ${t('news.comments', { count: n.commentsCount })}` : '');
