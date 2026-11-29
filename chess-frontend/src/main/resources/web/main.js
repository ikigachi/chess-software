import { startApp } from './app.js';
import { RoomActions } from './room-actions.js';
import { RoomApi } from './room-api.js';

let creationStorage;
try { creationStorage = window.sessionStorage; } catch {}
startApp(new RoomActions(new RoomApi(), creationStorage));
