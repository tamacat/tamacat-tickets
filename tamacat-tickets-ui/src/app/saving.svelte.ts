// The saving of an administration form.
import { tick } from 'svelte';

import { ApiError } from '../lib/api';
import { t, url } from '../lib/boot';
import { failed, id, msg } from './admin.ts';
import { flashNextPage } from './flash.svelte.ts';

export class Saving {
  busy = $state(false);
  /** {field: key} of the invalid fields */
  errors = $state.raw<Record<string, string>>({});

  /** The text at a field, which the server may name in several ways. */
  err = (...fields: string[]): string | undefined => {
    const f = fields.find((x) => this.errors[x]);
    return f && msg(this.errors[f]);
  };

  fail = (e: unknown): void => {
    if (e instanceof ApiError && Object.keys(e.fields).length > 0) {
      this.errors = e.fields;
      void tick().then(() => document.querySelector('main')?.scrollTo(0, 0));
    } else failed(e);
  };

  async run(what: () => Promise<unknown>): Promise<void> {
    if (this.busy) return;
    this.busy = true;
    this.errors = {};
    try {
      await what();
    } catch (e) {
      this.fail(e);
    }
    this.busy = false;
  }
}

/** To the list after the form was saved. */
export function saved(path: string): void {
  flashNextPage(t(id === null ? 'admin.created' : 'common.saved'));
  window.location.href = url(path);
}
