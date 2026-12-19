import { start } from '../app/start.ts';
import { route } from '../app/timelog-data.ts';
import Timelog from './Timelog.svelte';
import TimelogForm from './TimelogForm.svelte';
import TimelogReport from './TimelogReport.svelte';

start(route.view === 'list' ? Timelog : route.view === 'report' ? TimelogReport : TimelogForm);
