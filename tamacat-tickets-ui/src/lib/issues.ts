import { t } from './boot';
import { timestampText } from './dates';

export interface Ref {
  id: number;
  name: string;
}

/** An issue as /api/issues lists it. */
export interface IssueRow {
  id: number;
  project: Ref & { identifier: string };
  tracker: Ref;
  status: Ref & { closed: boolean };
  priority: Ref;
  subject: string;
  isPrivate: boolean;
  assignedTo: Ref | null;
  author: Ref | null;
  fixedVersion: Ref | null;
  category: Ref | null;
  startDate: string | null;
  dueDate: string | null;
  doneRatio: number | null;
  estimatedHours: number | null;
  parentId: number | null;
  createdOn: string | null;
  updatedOn: string | null;
  closedOn: string | null;
}

/** The page of an issue (Redmine's /issues/{id}). */
export function issuePath(id: number): string {
  return `/issues/${id}`;
}

/** A date-time in the browser's zone and the page's language. */
export function formatTime(s: string | null): string {
  return timestampText(s);
}

/** Hours already formatted by the server ("2:30" or "2.50"), with the unit. */
export function hoursText(s: string | null): string {
  return s ? t('issue.hours', { value: s }) : '';
}
