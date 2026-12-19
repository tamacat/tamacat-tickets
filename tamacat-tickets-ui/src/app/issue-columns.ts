// The columns of the issue list and the marks of its rows.
import { t } from '../lib/boot';
import { dateText } from '../lib/dates';
import { formatTime, type IssueRow } from '../lib/issues';
import { today } from './days.ts';
import { priorityLevel } from './values.ts';

export const COLUMNS: Record<string, { label: string; text: (i: IssueRow) => string }> = {
  project: { label: 'field.project', text: (i) => i.project.name },
  tracker: { label: 'field.tracker', text: (i) => i.tracker.name },
  parent: { label: 'field.parent', text: (i) => (i.parentId ? `#${i.parentId}` : '') },
  status: { label: 'field.status', text: (i) => i.status.name },
  priority: { label: 'field.priority', text: (i) => i.priority.name },
  subject: { label: 'field.subject', text: (i) => i.subject },
  author: { label: 'field.author', text: (i) => i.author?.name ?? '' },
  assigned_to: { label: 'field.assignedTo', text: (i) => i.assignedTo?.name ?? '' },
  updated_on: { label: 'field.updatedOn', text: (i) => formatTime(i.updatedOn) },
  category: { label: 'field.category', text: (i) => i.category?.name ?? '' },
  fixed_version: { label: 'field.fixedVersion', text: (i) => i.fixedVersion?.name ?? '' },
  start_date: { label: 'field.startDate', text: (i) => dateText(i.startDate) },
  due_date: { label: 'field.dueDate', text: (i) => dateText(i.dueDate) },
  estimated_hours: { label: 'field.estimatedHours', text: (i) => i.estimatedHours?.toFixed(2) ?? '' },
  done_ratio: { label: 'field.doneRatio', text: (i) => (i.doneRatio == null ? '' : `${i.doneRatio}%`) },
  is_private: { label: 'field.private', text: (i) => t(i.isPrivate ? 'common.yes' : 'common.no') },
  created_on: { label: 'field.createdOn', text: (i) => formatTime(i.createdOn) },
  closed_on: { label: 'field.closedOn', text: (i) => formatTime(i.closedOn) },
};

/** Redmine's "overdue": open and the due date passed. */
export const overdue = (i: IssueRow): boolean => !i.status.closed && !!i.dueDate && i.dueDate < today();

/**
 * The marker of a row's colors (content.css colors the row that has it, while the display setting is on):
 * closed, or the level of the priority (Redmine's tr.issue.closed / .priority-highest ...).
 */
export function rowMarker(i: IssueRow, priorities: Map<number, string | undefined>): string {
  if (i.status.closed) return 'ttkt-row ttkt-row-closed';
  const level = priorityLevel(priorities.get(i.priority.id));
  return level ? `ttkt-row ttkt-row-${level}` : 'ttkt-row';
}
