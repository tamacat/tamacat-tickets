// Forums (T-602) as /api/boards gives them. Redmine's /projects/{id}/boards[/{board}], /projects/{id}/boards/new,
// /projects/{id}/boards/{board}/edit, /boards/{board}/topics/new, /boards/{board}/topics/{id}[/edit].
import { t } from '../lib/boot';
import { projectPath } from '../lib/projects';
import type { Attachment, ThumbnailSettings } from './attachments.ts';
import { projectCrumbs, segments, type Crumb, type ProjectRef } from './crumbs.ts';
import type { ReactionData } from './Reaction.svelte';

export interface Board {
  id: number;
  name: string;
  description: string;
  topicsCount: number;
  messagesCount: number;
  parentId: number | null;
  position: number | null;
  level?: number;
}

export interface LastMessage {
  id: number;
  boardId: number;
  topicId: number;
  subject: string;
  author: string | null;
  createdOn: string | null;
}

export interface Topic {
  id: number;
  boardId: number;
  parentId: number | null;
  subject: string;
  repliesCount: number;
  locked: boolean;
  sticky: boolean;
  authorId: number | null;
  author: string | null;
  createdOn: string | null;
  updatedOn: string | null;
  lastReply?: LastMessage | null;
}

export interface BoardData {
  board: Board;
  project: ProjectRef;
  topics: Topic[];
  total: number;
  page: number;
  perPage: number;
  sort: string;
  desc: boolean;
  watching: boolean;
  rights: { add: boolean; edit: boolean; manage: boolean; watch: boolean };
}

export interface Message extends Topic {
  content: string;
  html: string;
  attachments: Attachment[];
  editable: boolean;
  destroyable: boolean;
  reaction?: ReactionData;
}

export interface Watcher {
  id: number;
  name: string;
  group: boolean;
}

export interface TopicData {
  board: Board;
  project: ProjectRef;
  topic: Message;
  replies: Message[];
  replyCount: number;
  page: number;
  perPage: number;
  thumbnails: ThumbnailSettings;
  watching: boolean;
  rights: {
    reply: boolean;
    edit: boolean;
    delete: boolean;
    editMessages: boolean;
    watch: boolean;
    addWatchers: boolean;
    deleteWatchers: boolean;
    deleteAttachments: boolean;
  };
  watchers: Watcher[] | null;
  watcherCandidates?: Watcher[];
  boards?: Board[];
}

export const route = ((): { view: 'boards' | 'board' | 'board-form' | 'topic' | 'message-form'; project: string; board: number; topic: number } => {
  const s = segments;
  if (s[0] === 'projects') {
    const view = s[3] === 'new' || s[4] === 'edit' ? 'board-form' : s[3] ? 'board' : 'boards';
    return { view, project: s[1], board: s[3] === 'new' ? 0 : Number(s[3] ?? 0), topic: 0 };
  }
  return { view: s[3] === 'new' || s[4] === 'edit' ? 'message-form' : 'topic', project: '', board: Number(s[1]), topic: s[3] === 'new' ? 0 : Number(s[3]) };
})();

export const boardPath = (project: string, id: number) => `${projectPath(project)}/boards/${id}`;
export const topicPath = (board: number, topic: number, reply?: number) => `/boards/${board}/topics/${topic}${reply ? `?r=${reply}#message-${reply}` : ''}`;

export const crumbs = (project: ProjectRef | null | undefined, ...pages: Crumb[]) => projectCrumbs(project, t('board.plural'), 'boards', ...pages);

/** A board as an option, indented by its level (boards_options_for_select). */
export const boardOption = (b: Board) => `${'\u2003'.repeat(b.level ?? 0)}${b.level ? '» ' : ''}${b.name}`;
