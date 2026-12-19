// An issue as /api/issues/{id} gives it.
import type { IssueRow, Ref } from '../lib/issues';
import type { Changeset, Repo } from '../lib/repository';
import type { ThumbnailSettings } from './attachments.ts';
import type { ReactionData } from './Reaction.svelte';

/** A value as the server resolved it; dates, booleans and hours are worded here. */
export interface Value {
  type: 'text' | 'date' | 'bool' | 'hours' | 'user' | 'version' | 'issue' | 'attachment' | 'project';
  text: string;
  id?: number;
}

export interface Detail {
  id: number;
  property: string;
  propKey: string;
  labelKey: string | null;
  label: string | null;
  mode: 'changed' | 'set' | 'added' | 'deleted' | 'diff' | 'noDetail';
  old: Value | null;
  new: Value | null;
}

export interface Journal {
  id: number;
  indice: number;
  user: Ref | null;
  updatedBy: Ref | null;
  notes: string | null;
  notesHtml: string;
  privateNotes: boolean;
  createdOn: string | null;
  updatedOn: string | null;
  details: Detail[];
  editable: boolean;
  /** T-501: absent when reactions are off */
  reaction?: ReactionData;
}

export interface IssueData {
  issue: IssueRow;
  description: string | null;
  descriptionHtml: string;
  /** T-501: absent when reactions are off */
  reaction?: ReactionData;
  lockVersion: number;
  disabledCoreFields: string[];
  showCategory: boolean;
  showFixedVersion: boolean;
  leaf: boolean;
  estimatedHoursText: string | null;
  totalEstimatedHoursText: string | null;
  customFields: { id: number; name: string; format: string; multiple: boolean; fullWidth: boolean; values: Value[] }[];
  attachments: { id: number; filename: string; filesize: number; contentType: string | null; description: string | null;
    author: Ref | null; createdOn: string | null; thumbnail: boolean }[];
  thumbnails: ThumbnailSettings;
  children: { level: number; issue: IssueRow }[];
  relations: { id: number; type: string; delay: number | null; issue: IssueRow }[];
  watchers: (Ref & { group: boolean })[] | null;
  journals: Journal[];
  /** T-607: the associated revisions (in the order of the history) */
  changesets: (Changeset & { repository: Repo; project: { id: number; identifier: string; name: string }; diff: boolean })[];
  commentsInReverseOrder: boolean;
  canEdit: boolean;
  canSetNotesPrivate: boolean;
  canEditAttributes: boolean;
  watching: boolean;
  canAddWatchers: boolean;
  canDeleteWatchers: boolean;
  canManageRelations: boolean;
  canLogTime: boolean;
  canViewTime: boolean;
  watcherCandidates?: (Ref & { group: boolean })[];
}

export const issueLabel = (i: IssueRow) => `${i.tracker.name} #${i.id}`;
