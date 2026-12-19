// Custom fields as /api/admin/custom_fields gives them.
import { t } from '../lib/boot';
import type { Named } from './admin.ts';

/** format_store: what only some formats have */
export interface Store {
  text_formatting: string;
  full_width_layout: string;
  url_pattern: string;
  thousands_delimiter: string;
  default_value_mode: string;
  edit_tag_style: string;
  user_role: string[];
  version_status: string[];
  extensions_allowed: string;
}

export interface CustomFieldRow {
  id: number;
  type: string;
  name: string | null;
  fieldFormat: string;
  possibleValues: string[];
  regexp: string | null;
  minLength: number | null;
  maxLength: number | null;
  isRequired: boolean;
  isForAll: boolean;
  isFilter: boolean;
  position: number | null;
  searchable: boolean | null;
  defaultValue: string | null;
  editable: boolean | null;
  visible: boolean;
  multiple: boolean | null;
  formatStore: Partial<Store>;
  description: string | null;
  roleIds: number[];
  trackerIds: number[];
  projectIds: number[];
}

export interface FieldValue extends Named {
  active: boolean;
  position: number;
}

export const typeLabel = (type: string) => t(`admin.cfType.${type}`);
export const formatLabel = (format: string) => t(`admin.cfFormat.${format}`);
