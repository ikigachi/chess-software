import { test } from 'node:test';
import assert from 'node:assert/strict';
import { RoomApi } from '../../main/resources/web/room-api.js';
import { RoomActions } from '../../main/resources/web/room-actions.js';

const storageKey = 'regalia.pending-creation';
const player = { id: 'white', name: 'Alice' };
const preview = { viewer: player, room: null, pieces: {}, token: 'csrf-1' };
const snapshotFor = fields => ({ ...preview, room: { code: fields.code, white: player, moves: [] } });

function tabStorage() {
  const values = new Map();
  return {
    getItem: key => values.get(key) ?? null,
    setItem: (key, value) => values.set(key, value),
    removeItem: key => values.delete(key)
  };
}

test('a lost creation reply survives reload and retries the same request with the current CSRF token', async context => {
  const storage = tabStorage();
  const writes = [];
  let current = preview;
  context.mock.method(globalThis, 'fetch', async (path, options) => {
    if (path !== '/games') return Response.json(current);
    const fields = JSON.parse(options.body);
    writes.push(fields);
    current = snapshotFor(fields);
    if (writes.length === 1) throw new TypeError('Reply lost after creation');
    return Response.json({ id: fields.code, room: current.room, pieces: {} }, { status: 201 });
  });
  const actions = new RoomActions(new RoomApi(), storage);
  await assert.rejects(actions.perform('create', { name: 'Encounter Alice' }), /Cannot reach/);
  const saved = JSON.parse(storage.getItem(storageKey));
  assert.deepEqual(Object.keys(saved).sort(), ['code', 'name', 'operationKey', 'playerId']);
  assert.match(saved.code, /^[A-F0-9]{6}$/);
  assert.equal((await actions.recoverAfter('create')).room.code, saved.code);
  assert.ok(actions.pendingCreation);

  current = { ...current, token: 'csrf-2' };
  const reloaded = new RoomActions(new RoomApi(), storage);
  const result = await reloaded.perform('create', { name: 'A later draft' });

  assert.equal(result.room.code, saved.code);
  assert.equal(writes.length, 2);
  assert.deepEqual(writes[0], { name: 'Encounter Alice', operationKey: saved.operationKey, code: saved.code, token: 'csrf-1' });
  assert.deepEqual(writes[1], { ...writes[0], token: 'csrf-2' });
  assert.equal(storage.getItem(storageKey), null);
  assert.equal(reloaded.pendingCreation, undefined);
});

test('a failed state refresh after acknowledgement keeps the creation request', async context => {
  const storage = tabStorage();
  const writes = [];
  let reads = 0;
  let current = preview;
  context.mock.method(globalThis, 'fetch', async (path, options) => {
    if (path === '/games') {
      const fields = JSON.parse(options.body);
      writes.push(fields);
      current = snapshotFor(fields);
      return Response.json({ id: fields.code }, { status: 201 });
    }
    if (++reads === 2) throw new TypeError('Refresh unavailable');
    return Response.json(current);
  });
  const actions = new RoomActions(new RoomApi(), storage);
  await assert.rejects(actions.perform('create', { name: 'Alice' }), /Cannot reach/);
  assert.ok(actions.pendingCreation);
  await actions.perform('create');
  assert.deepEqual(writes[1], writes[0]);
  assert.equal(actions.pendingCreation, undefined);
});

test('a lost duel reply retries the same Stockfish room after reload', async context => {
  const storage = tabStorage();
  const writes = [];
  let current = preview;
  context.mock.method(globalThis, 'fetch', async (path, options) => {
    if (path === '/api/state') return Response.json(current);
    const code = path.split('/').at(-1);
    assert.equal(path, `/api/stockfish/games/${code}`);
    assert.equal(options.method, 'PUT');
    const fields = JSON.parse(options.body);
    writes.push({ path, ...fields });
    current = snapshotFor({ code });
    current.room.black = { id: 'stockfish', name: 'Stockfish' };
    if (writes.length === 1) throw new TypeError('Reply lost after creation');
    return Response.json({ id: code, room: current.room, pieces: {} }, { status: 201 });
  });
  const actions = new RoomActions(new RoomApi(), storage);
  await assert.rejects(actions.perform('duel', { name: 'Duel player' }), /Cannot reach/);
  const saved = JSON.parse(storage.getItem(storageKey));
  assert.equal(saved.action, 'duel');
  current = { ...current, token: 'csrf-2' };
  const reloaded = new RoomActions(new RoomApi(), storage);
  const result = await reloaded.perform('create');
  assert.equal(result.room.black.id, 'stockfish');
  assert.equal(result.room.code, saved.code);
  assert.deepEqual(writes, [{ path: `/api/stockfish/games/${saved.code}`, name: 'Duel player', token: 'csrf-1' },
    { path: `/api/stockfish/games/${saved.code}`, name: 'Duel player', token: 'csrf-2' }]);
  assert.equal(storage.getItem(storageKey), null);
});

test('a creation cannot be replayed as another player', async () => {
  const storage = tabStorage();
  let current = preview;
  let writes = 0;
  const actions = new RoomActions({ state: async () => current, action: async () => { writes++; throw new Error('Unavailable'); } }, storage);
  await assert.rejects(actions.perform('create', { name: 'Alice' }));
  const saved = storage.getItem(storageKey);
  current = { ...preview, viewer: { id: 'another', name: 'Another player' } };
  await assert.rejects(actions.perform('create'), error => error.requiresSessionCheck === true);
  assert.equal(writes, 1);
  assert.equal(storage.getItem(storageKey), saved);
  assert.equal(actions.pendingCreation.playerId, 'white');
});

test('discarding a retry performs no write and a later creation receives a new key', async () => {
  const storage = tabStorage();
  const writes = [];
  const actions = new RoomActions({ state: async () => preview, action: async (action, fields) => {
    writes.push(fields);
    if (writes.length === 1) throw new Error('Unavailable');
    return snapshotFor(fields);
  } }, storage);
  await assert.rejects(actions.perform('create', { name: 'First name' }));
  const draft = actions.pendingCreation;
  draft.name = 'Changed externally';
  assert.equal(actions.pendingCreation.name, 'First name');
  assert.equal(actions.discardCreationRetry(), true);
  assert.equal(writes.length, 1);
  assert.equal(storage.getItem(storageKey), null);
  await actions.perform('create', { name: 'Another name' });
  assert.notEqual(writes[0].operationKey, writes[1].operationKey);
  assert.equal(writes[1].name, 'Another name');
});

test('an unreadable saved request stays blocked until it is explicitly discarded', async () => {
  const storage = tabStorage();
  storage.setItem(storageKey, '{');
  let writes = 0;
  const actions = new RoomActions({ state: async () => preview, action: async (action, fields) => {
    writes++;
    return snapshotFor(fields);
  } }, storage);
  assert.deepEqual(actions.pendingCreation, { unreadable: true });
  await assert.rejects(actions.perform('create', { name: 'Alice' }), /unreadable/);
  assert.equal(writes, 0);
  actions.discardCreationRetry();
  await actions.perform('create', { name: 'Alice' });
  assert.equal(writes, 1);
});

test('unavailable session storage prevents an untracked creation from reaching the server', async () => {
  let writes = 0;
  const storage = { getItem: () => null, setItem: () => { throw new Error('Storage blocked'); } };
  const actions = new RoomActions({ state: async () => preview, action: async () => { writes++; } }, storage);
  await assert.rejects(actions.perform('create', { name: 'Alice' }), /session storage/);
  assert.equal(writes, 0);
  assert.equal(actions.pendingCreation, undefined);
});

test('a confirmed room cannot lose its saved request when cleanup fails', async () => {
  const storage = tabStorage();
  const remove = storage.removeItem;
  storage.removeItem = () => { throw new Error('Storage blocked'); };
  const writes = [];
  const actions = new RoomActions({ state: async () => preview, action: async (action, fields) => {
    writes.push(fields);
    return snapshotFor(fields);
  } }, storage);
  await assert.rejects(actions.perform('create', { name: 'Alice' }), /could not be cleared/);
  assert.ok(actions.pendingCreation);
  storage.removeItem = remove;
  await actions.perform('create');
  assert.deepEqual(writes[1], writes[0]);
  assert.equal(actions.pendingCreation, undefined);
});

test('overlapping create clicks and discard cannot replace an in-flight request', async () => {
  let finish;
  let markStarted;
  const started = new Promise(resolve => { markStarted = resolve; });
  const actions = new RoomActions({ state: async () => preview, action: async (action, fields) => {
    markStarted();
    return new Promise(resolve => { finish = () => resolve(snapshotFor(fields)); });
  } }, tabStorage());
  const first = actions.perform('create', { name: 'Alice' });
  await started;
  assert.equal(await actions.perform('create', { name: 'Another' }), undefined);
  assert.equal(actions.discardCreationRetry(), false);
  finish();
  await first;
  assert.equal(actions.pendingCreation, undefined);
});

test('blank names and mismatched confirmations never silently start another room', async () => {
  let writes = 0;
  const actions = new RoomActions({ state: async () => preview, action: async () => {
    writes++;
    return { ...preview, room: { code: 'OTHER', white: player } };
  } }, tabStorage());
  await assert.rejects(actions.perform('create', { name: ' ' }), /Enter your name/);
  assert.equal(writes, 0);
  await assert.rejects(actions.perform('create', { name: 'Alice' }), /could not be confirmed/);
  assert.equal(writes, 1);
  assert.ok(actions.pendingCreation);
});
