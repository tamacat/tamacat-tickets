import { mount, type Component } from 'svelte';

import '@tamacat/svelte-ui/tokens.css';
import './themes.css';
import './content.css';

import { setLabels } from '@tamacat/svelte-ui/labels';
import { setStorePrefix } from '@tamacat/svelte-ui/table';

import { t } from '../lib/boot';
import { initDisplay } from './display.ts';

/** Passes the application's messages to the shared components and shows the page. */
export function start(page: Component): void {
  setStorePrefix('ttkt.');
  setLabels({
    close: t('ui.close'),
    cancel: t('common.cancel'),
    save: t('common.save'),
    delete: t('common.delete'),
    loading: t('common.loading'),
    clear: t('common.clear'),
    searchPlaceholder: t('select.searchPlaceholder'),
    searching: t('select.loading'),
    noMatch: t('select.noMatch'),
    moreChoices: t('select.more'),
    keyword: t('ui.keyword'),
    filterColumn: t('ui.filterColumn'),
    contains: t('ui.contains'),
    exclude: t('ui.exclude'),
    clearFilter: t('table.clearFilter'),
    savedFilters: t('table.savedFilters'),
    noSavedFilters: t('table.noFilterSet'),
    saveFilter: t('table.saveFilterSet'),
    updateFilter: t('table.updateFilterSet'),
    deleteFilter: t('table.deleteFilterSet'),
    deleteFilterConfirm: t('table.deleteFilterSetConfirm'),
    filterName: t('table.filterSetName'),
    filterHelp: t('table.filterSetHelp'),
    preferences: t('table.preferences'),
    pageSize: t('table.pageSize'),
    rows: t('table.rows', { count: '{n}' }),
    wrapLines: t('table.wrapLines'),
    stripedRows: t('table.stripedRows'),
    selectAll: t('table.selectAll'),
    selectRow: t('table.selectRow'),
    stickyFirst: t('table.stickyFirst'),
    columns: t('table.columns'),
    moveUp: t('ui.moveUp'),
    moveDown: t('ui.moveDown'),
    resize: t('ui.resize'),
    previousPage: t('ui.previousPage'),
    nextPage: t('ui.nextPage'),
  });
  initDisplay();
  mount(page, { target: document.getElementById('root')! });
}
