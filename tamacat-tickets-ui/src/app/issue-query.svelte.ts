// The query of the calendar and the Gantt chart: filters or a saved query, kept in the URL.
import { api, errorText } from '../lib/api';
import { filterParams, setCurrentOptions, type Filter, type Options } from './filters.ts';
import { flash } from './flash.svelte.ts';

export interface SavedQuery {
  id?: number;
  name?: string;
  description?: string | null;
  editable?: boolean;
  filters: Filter[];
}

interface WithQuery {
  query: SavedQuery;
  savedQueries: { id: number; name: string; global: boolean }[];
}

export class IssueQuery<T extends WithQuery> {
  data = $state.raw<T | null>(null);
  options = $state.raw<Options | null>(null);
  draft = $state.raw<Filter[]>([]);
  #path: string;
  #project: string | null;
  #onload: (data: T) => void;
  #asked = 0;

  constructor(path: string, project: string | null, onload: (data: T) => void) {
    this.#path = path;
    this.#project = project;
    this.#onload = onload;
    void this.load(window.location.search.substring(1));
    api.get<Options>(`/api/issues/options${project ? `?project=${encodeURIComponent(project)}` : ''}`).then((o) => {
      setCurrentOptions(o);
      this.options = o;
    }, (e) => flash('bad', errorText(e)));
  }

  async load(search: string): Promise<void> {
    const n = ++this.#asked;
    window.history.replaceState(null, '', `${window.location.pathname}${search ? `?${search}` : ''}`);
    const p = new URLSearchParams(search);
    if (this.#project) p.set('project', this.#project);
    try {
      const d = await api.get<T>(`${this.#path}?${p}`);
      if (n !== this.#asked) return;
      this.draft = d.query.filters;
      this.#onload(d);
      this.data = d;
    } catch (e) {
      if (n === this.#asked) flash('bad', errorText(e));
    }
  }

  #search(window: Record<string, string | number>, filters: Filter[] | null, queryId?: number): URLSearchParams {
    const p = new URLSearchParams();
    if (queryId) p.append('query_id', String(queryId));
    else if (filters) filterParams(p, filters);
    for (const [k, v] of Object.entries(window)) p.append(k, String(v));
    return p;
  }

  /** The query shown (the saved one while its filters are unchanged, else the filters) in another window of time. */
  show(window: Record<string, string | number>): void {
    const q = this.data?.query;
    const changed = JSON.stringify(this.draft) !== JSON.stringify(q?.filters);
    void this.load(this.#search(window, this.draft, q?.id && !changed ? q.id : undefined).toString());
  }

  /** A saved query, or none. */
  choose(window: Record<string, string | number>, id?: number): void {
    const p = this.#search(window, null, id);
    if (!id) p.append('set_filter', '1');
    void this.load(p.toString());
  }
}
