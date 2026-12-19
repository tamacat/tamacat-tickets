import type { Component } from 'svelte';

import { start } from '../app/start.ts';
import { route } from '../app/wiki-data.ts';
import WikiDiff from './WikiDiff.svelte';
import WikiEdit from './WikiEdit.svelte';
import WikiHistory from './WikiHistory.svelte';
import WikiIndex from './WikiIndex.svelte';
import WikiPage from './WikiPage.svelte';
import WikiRename from './WikiRename.svelte';

const views: Record<string, Component> = { index: WikiIndex, date_index: WikiIndex, edit: WikiEdit, history: WikiHistory, diff: WikiDiff, rename: WikiRename };

start(views[route.view] ?? WikiPage);
