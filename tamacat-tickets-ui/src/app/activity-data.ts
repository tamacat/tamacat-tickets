// The activity's events as /api/activity gives them.
import { t } from '../lib/boot';
import { issuePath } from '../lib/issues';
import { projectPath } from '../lib/projects';

interface Ref {
  id: number;
  name: string;
}

/** An event's author: a changeset's committer that is no user has a name only. */
type Author = { id?: number; name: string };

interface IssueData {
  id?: number;
  issueId?: number;
  tracker: string;
  status?: string;
  subject: string;
  newStatus?: string;
  journalId?: number;
}

export interface ActivityEvent {
  kind: 'issue' | 'journal' | 'changesets' | 'news' | 'document' | 'messages' | 'wiki_edit' | 'time_entry' | 'attachment';
  id: number;
  type: string;
  datetime: string | null;
  author: Author | null;
  project: { identifier: string; name: string };
  data: Record<string, unknown>;
  hoursText?: string;
  description: string;
  grouped: boolean;
}

export interface ActivityData {
  project: { identifier: string; name: string; subprojects: boolean } | null;
  eventTypes: string[];
  scope: string[];
  from: string;
  to: string;
  days: number;
  previous: string;
  next: string | null;
  withSubprojects: boolean;
  author: Ref | null;
  authors: Ref[];
  eventDays: { date: string; events: ActivityEvent[] }[];
}

function issueTitle(d: IssueData, status?: string): string {
  return `${d.tracker} #${d.issueId ?? d.id}${status ? ` (${status})` : ''}: ${d.subject}`;
}

/** Redmine's event_title and event_url of each kind of event. */
export function titleAndHref(e: ActivityEvent): [string, string] {
  const d = e.data;
  switch (e.kind) {
    case 'issue': {
      const i = d as unknown as IssueData;
      return [issueTitle(i, i.status), issuePath(i.issueId ?? e.id)];
    }
    case 'journal': {
      const i = d as unknown as IssueData;
      return [issueTitle(i, i.newStatus), `${issuePath(i.issueId ?? 0)}#change-${e.id}`];
    }
    case 'changesets': {
      // Changeset#title: "Revision {format_identifier} ({repository}): {short comments}"
      const repo = String(d.repository) ? ` (${String(d.repository)})` : '';
      const comments = String(d.shortComments).trim() ? `: ${String(d.shortComments)}` : '';
      return [
        `${t('repository.revision')} ${String(d.formatIdentifier)}${repo}${comments}`,
        `${projectPath(e.project.identifier)}/repository/${encodeURIComponent(String(d.repositoryParam))}/revisions/${encodeURIComponent(String(d.identifier))}`,
      ];
    }
    case 'news':
      return [String(d.title), `/news/${e.id}`];
    case 'document':
      return [`${t('document.document')}: ${String(d.title)}`, `/documents/${e.id}`];
    case 'messages': {
      const topic = Number(d.topicId);
      const link = `/boards/${Number(d.boardId)}/topics/${topic}${topic !== e.id ? `?r=${e.id}#message-${e.id}` : ''}`;
      return [`${String(d.board)}: ${String(d.subject)}`, link];
    }
    case 'wiki_edit':
      return [
        t('activity.wikiEdit', { title: String(d.title), version: Number(d.version) }),
        `${projectPath(e.project.identifier)}/wiki/${encodeURIComponent(String(d.title))}?version=${Number(d.version)}`,
      ];
    case 'time_entry': {
      const issue = d.issue as IssueData | null;
      const related = issue ? issueTitle(issue, issue.status) : t('search.project', { name: e.project.name });
      const href = `${projectPath(e.project.identifier)}/time_entries${issue ? `?issue_id=${issue.id}` : ''}`;
      return [`${e.hoursText ?? ''} (${related})`, href];
    }
    case 'attachment':
      return [String(d.filename), `/attachments/download/${e.id}/${encodeURIComponent(String(d.filename))}`];
  }
}
