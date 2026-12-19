// The workflows as /api/admin/workflows gives them.
import type { IssueStatus, Named, Tracker } from './admin.ts';
import { param } from './crumbs.ts';

export interface Rule {
  trackerId: number;
  oldStatusId: number;
  newStatusId: number;
  roleId: number;
  assignee: boolean;
  author: boolean;
}

export interface WorkflowData {
  trackers: Tracker[];
  roles: (Named & { builtin: number })[];
  statuses: IssueStatus[];
  statusIds: number[];
  counts?: Record<string, number>;
  transitions?: Rule[];
  rules?: Record<string, Record<string, string[]>>;
  coreFields?: string[];
  customFields?: Named[];
}

const ids = (name: string) => (param(name) ?? '').split(',').filter((x) => /^\d+$/.test(x));

/** The selection kept in the address: ?tracker_id=1,2&role_id=3&used_statuses_only=0. */
export const selection = { trackers: ids('tracker_id'), roles: ids('role_id'), used: param('used_statuses_only') !== '0' };
export const editing = selection.trackers.length > 0 && selection.roles.length > 0;
/** how many workflows are changed at once */
export const combinations = selection.trackers.length * selection.roles.length;

export const query = (trackers: string[], roles: string[], used: boolean) => `tracker_id=${trackers.join(',')}&role_id=${roles.join(',')}&used_statuses_only=${used ? '1' : '0'}`;
export const selected = query(selection.trackers, selection.roles, selection.used);

export const statusesOf = (d: WorkflowData) => d.statusIds.map((id) => d.statuses.find((s) => s.id === id)).filter((s): s is IssueStatus => !!s);
