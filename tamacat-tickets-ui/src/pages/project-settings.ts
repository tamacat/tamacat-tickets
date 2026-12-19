import { route } from '../app/settings-data.ts';
import { start } from '../app/start.ts';
import CategoryForm from './CategoryForm.svelte';
import ProjectSettings from './ProjectSettings.svelte';

start(route.view === 'settings' ? ProjectSettings : CategoryForm);
