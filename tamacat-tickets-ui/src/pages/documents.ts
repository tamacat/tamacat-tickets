import { route } from '../app/document-data.ts';
import { start } from '../app/start.ts';
import Document from './Document.svelte';
import DocumentForm from './DocumentForm.svelte';
import Documents from './Documents.svelte';

start(route.view === 'form' ? DocumentForm : route.view === 'show' ? Document : Documents);
