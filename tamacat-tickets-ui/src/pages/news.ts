import { route } from '../app/news-data.ts';
import { start } from '../app/start.ts';
import News from './News.svelte';
import NewsForm from './NewsForm.svelte';
import NewsList from './NewsList.svelte';

start(route.view === 'form' ? NewsForm : route.view === 'show' ? News : NewsList);
