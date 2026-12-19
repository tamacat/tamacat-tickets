import { route } from '../app/board-data.ts';
import { start } from '../app/start.ts';
import Board from './Board.svelte';
import BoardForm from './BoardForm.svelte';
import Boards from './Boards.svelte';
import MessageForm from './MessageForm.svelte';
import Topic from './Topic.svelte';

start({ boards: Boards, board: Board, 'board-form': BoardForm, topic: Topic, 'message-form': MessageForm }[route.view]);
