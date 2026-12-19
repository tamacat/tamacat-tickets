import { start } from '../app/start.ts';
import { route } from '../app/version-data.ts';
import Roadmap from './Roadmap.svelte';
import Version from './Version.svelte';
import VersionForm from './VersionForm.svelte';

start(route.view === 'roadmap' ? Roadmap : route.view === 'show' ? Version : VersionForm);
