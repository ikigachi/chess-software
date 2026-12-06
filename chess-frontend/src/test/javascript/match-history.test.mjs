import { test } from 'node:test';
import assert from 'node:assert/strict';
import { ApiError, RoomApi } from '../../main/resources/web/room-api.js';
import { RoomActions } from '../../main/resources/web/room-actions.js';

const saved = {
  code: 'ROOM01', gameId: 'distinct-id', createdAt: '2025-03-04T05:06:07Z',
  white: { id: 'alice', name: 'Recorded Alice' },
  black: { id: 'bob', name: 'Recorded Bob' }
};

test('history and saved games use reads, opening the room by its code', async context => {
  const calls = [];
  context.mock.method(globalThis, 'fetch', async (path, options) => {
    calls.push({ path, method: options.method ?? 'GET', body: options.body });
    if (path === '/api/matches') return Response.json([saved]);
    return Response.json({
      id: saved.gameId,
      room: { code: saved.code, moves: [{ from: 'e2', to: 'e4' }] },
      pieces: { e4: 'WhitePawn' }
    });
  });
  const actions = new RoomActions(new RoomApi());
  const matches = await actions.loadMatchHistory();
  assert.deepEqual(matches, [saved]);
  const game = await actions.loadSavedGame(matches[0]);
  assert.deepEqual(game.pieces, new Map([['e4', 'WhitePawn']]));
  assert.deepEqual(game.room.moves, [{ from: 'e2', to: 'e4' }]);
  assert.deepEqual(calls, [
    { path: '/api/matches', method: 'GET', body: undefined },
    { path: '/games/ROOM01', method: 'GET', body: undefined }
  ]);
});

test('history preserves authorization errors and rejects a different saved game', async context => {
  context.mock.method(globalThis, 'fetch', async path => path === '/api/matches'
    ? Response.json({ message: 'Sign in again.' }, { status: 401 })
    : Response.json({ id: 'other-id', room: { code: saved.code, moves: [] }, pieces: {} }));
  const api = new RoomApi();
  await assert.rejects(api.loadMatchHistory(), error => error instanceof ApiError && error.status === 401);
  await assert.rejects(api.loadSavedGame(saved), /different or invalid saved game/);
});
