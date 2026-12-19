import { segments } from '../app/crumbs.ts';
import { start } from '../app/start.ts';
import FileNew from './FileNew.svelte';
import Files from './Files.svelte';

start(segments[3] === 'new' ? FileNew : Files);
