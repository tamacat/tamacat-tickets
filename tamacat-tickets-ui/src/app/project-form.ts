// Parts of the project forms (new, settings).
import { t } from '../lib/boot';

export interface Option {
  id: number;
  name: string;
}

export interface Parent {
  id: number | null;
  name: string;
  depth: number;
}

/** A parent project's name in the list, indented as in the tree. */
export const parentLabel = (p: Parent) => (p.id === null ? t('settings.none') : `${'  '.repeat(p.depth)}${p.depth > 0 ? '» ' : ''}${p.name}`);

/** Redmine's identifier suggestion from the name (projects/_form: the identifier follows the name until edited). */
export function suggestIdentifier(name: string): string {
  return name
    .toLowerCase()
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .replace(/[^a-z0-9_-]+/g, '-')
    .replace(/^-+|-+$/g, '')
    .replace(/^(\d+)$/, '$1-')
    .substring(0, 100);
}
