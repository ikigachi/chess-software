import { test } from 'node:test';
import assert from 'node:assert/strict';
import { RoomApi } from '../../main/resources/web/room-api.js';

test('joining uses the room participant route and the current CSRF token', async context => {
  const preview = { room: null, pieces: {}, token: 'csrf-token' };
  const joined = { ...preview, room: { code: 'ABC123' }, pieces: { e2: 'WhitePawn' } };
  const requests = [];
  context.mock.method(globalThis, 'fetch', async (path, options) => {
    requests.push({ path, options });
    return Response.json(path === '/api/state' ? preview : joined);
  });

  const snapshot = await new RoomApi().action('join', { code: 'ABC123', name: 'Bob', playerId: 'untrusted' });

  assert.deepEqual(requests.map(request => request.path), ['/api/state', '/api/rooms/participants']);
  const { options } = requests[1];
  assert.equal(options.method, 'POST');
  assert.equal(options.headers['Content-Type'], 'application/json');
  assert.deepEqual(JSON.parse(options.body), { code: 'ABC123', name: 'Bob', token: 'csrf-token' });
  assert.deepEqual(snapshot.room, joined.room);
  assert.deepEqual(snapshot.pieces, new Map([['e2', 'WhitePawn']]));
});

test('refresh reads the state and stopping the view clears only the session selection', async context => {
  const active = { room: { code: 'ABC123' }, pieces: { e4: 'WhitePawn' }, token: 'csrf-token' };
  const requests = [];
  context.mock.method(globalThis, 'fetch', async (path, options) => {
    requests.push({ path, options });
    return Response.json(path === '/api/state' ? active : { ...active, room: null, pieces: {} });
  });
  const api = new RoomApi();

  assert.deepEqual((await api.action('refresh')).room, active.room);
  assert.equal((await api.action('leave', { code: 'OTHER' })).room, null);
  assert.deepEqual(requests.map(({ path, options }) => [path, options.method ?? 'GET']), [
    ['/api/state', 'GET'],
    ['/api/rooms/view', 'DELETE']
  ]);
  assert.equal(requests[0].options.body, undefined);
  assert.deepEqual(JSON.parse(requests[1].options.body), { token: 'csrf-token' });
});
