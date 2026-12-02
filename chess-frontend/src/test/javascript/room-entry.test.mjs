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
