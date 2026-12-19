// The project settings as /api/projects/{id}/settings gives them, and the page's paths.
import { boot } from '../lib/boot';
import type { CustomField } from './CustomFields.svelte';
import type { Option, Parent } from './project-form.ts';

export interface MemberRole {
  id: number;
  name: string;
  inherited: boolean;
  inheritedFrom: string[];
  editable: boolean;
}

export interface Member {
  id: number;
  principalId: number;
  name: string;
  type: string;
  roles: MemberRole[];
  deletable: boolean;
}

export interface SettingsData {
  project: {
    id: number;
    identifier: string;
    name: string;
    description: string | null;
    homepage: string | null;
    isPublic: boolean;
    parentId: number | null;
    inheritMembers: boolean;
    status: number;
  };
  tabs: string[];
  publicEditable: boolean;
  modulesEditable: boolean;
  inheritEditable: boolean;
  parents: Parent[] | null;
  modules: string[];
  enabledModules: string[];
  trackers: Option[];
  trackerIds: number[];
  issueCustomFields: (Option & { forAll: boolean })[];
  issueCustomFieldIds: number[];
  defaultVersionId: number | null;
  versions: Option[];
  defaultAssignedToId: number | null;
  assignables: Option[];
  defaultIssueQueryId: number | null;
  globalQueries: Option[];
  projectQueries: Option[];
  customFields: (CustomField & { value: string | null })[];
  members: Member[];
  roles: Option[];
  managedRoleIds: number[];
  principals: Option[];
}

export interface ProjectRef {
  id: number;
  identifier: string;
  name: string;
}

export interface Category {
  id: number;
  name: string;
  issueCount: number;
  assignedTo: Option | null;
}

/** /projects/{id}/settings[/versions|/categories], /projects/{id}/issue_categories/new, /issue_categories/{id}/edit */
export const route = ((): { view: 'settings' | 'category'; project: string; tab: string | null; id: number | null } => {
  const path = window.location.pathname.substring(boot.contextPath.length);
  let m = path.match(/^\/projects\/([^/]+)\/settings(?:\/([a-z_]+))?\/?$/);
  if (m) return { view: 'settings', project: decodeURIComponent(m[1]), tab: m[2] ?? new URLSearchParams(window.location.search).get('tab'), id: null };
  m = path.match(/^\/projects\/([^/]+)\/issue_categories\/new$/);
  if (m) return { view: 'category', project: decodeURIComponent(m[1]), tab: null, id: null };
  m = path.match(/^\/issue_categories\/(\d+)\/edit$/);
  return { view: 'category', project: '', tab: null, id: m ? Number(m[1]) : null };
})();
