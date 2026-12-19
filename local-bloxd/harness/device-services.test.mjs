import test from 'node:test';
import assert from 'node:assert/strict';
import { createRequire } from 'node:module';
import { bindDeviceServices } from '../src/main/assets/bloxd/device-services.mjs';

const require = createRequire(import.meta.url);
const { service, index } = require('../src/main/assets/bloxd/original-terrain.js');
const endpoint = 'wss://rooms.local.invalid';

// No private client, network or remote identities are needed for CI.
function services() {
  const modes = [];
  class Socket {}
  Object.assign(globalThis, {
    WebSocket: Socket, DeviceRoom: {Socket}, location: new URL('https://bloxd.io/'),
    FableLocalNative: {setRequestedMode: (...args) => modes.push(args)},
    __fableLocalEngine: {}, fetch() { throw Error('Unexpected network request'); }
  });
  const load = {d(out, fields) {
    for (const [key, get] of Object.entries(fields)) Object.defineProperty(out, key, {get});
  }};
  const bound = bindDeviceServices(93, {43802(){}, 43824(){}, 43877(){}});
  const play = {}, seats = {};
  bound[43824]({}, play, load);
  bound[43877]({}, seats, load);
  return {target: play.e, reserve: seats.g, modes};
}

test('attach always receives a nullable string, never undefined or a display name', async () => {
  const {target} = services();
  const place = {endpoint, gameNameWithVariation: 'classic', lobbyName: 'First world'};
  for (const [user, expected] of [
    [null, null], [{}, null], [{name:'Guest'}, null], [{whamm:null}, null],
    [{whamm:42}, null], [{whamm:''}, null], [{whamm:'local-test'}, 'local-test']
  ]) {
    const {session, joinOptions} = await target(user, place);
    assert.deepEqual(session, {gameNameWithVariation:'classic', lobbyName:'First world', playerDbId:expected});
    assert.deepEqual(joinOptions, {lobbyName:'First world', wasmClient:true});
  }
});

test('only valid on-device selections reserve seats; cancellation has no side effects', async () => {
  const {target, reserve, modes} = services();
  const place = {endpoint, gameNameWithVariation:'classic_creative', lobbyName:' A / B + 🌲 '};
  const room = await target({}, place);
  assert.equal(room.session.lobbyName, 'A / B + 🌲');
  await assert.rejects(target({}, {...place,endpoint:'wss://other.invalid'}));
  await assert.rejects(target({}, {...place,lobbyName:'a'.repeat(65)}));
  await assert.rejects(target({}, {...place,gameNameWithVariation:'not-a-mode'}));
  await assert.rejects(reserve(endpoint, room.roomName, room.joinOptions, {signal:AbortSignal.abort()}));
  assert.deepEqual(modes, []);
  const seat = await reserve(endpoint, room.roomName, room.joinOptions);
  assert.equal(decodeURIComponent(seat.room.roomId), 'game_room_classic_creative__A / B + 🌲');
  assert.deepEqual(modes, [['classic_creative','A / B + 🌲']]);
});

// Deterministic single-run test fixture, not shipped as a terrain generator.
function terrainFixture() {
  let calls = 0;
  const worker = {terminate(){}, postMessage({type,ticket}) {
    if (type === 'seed') return;
    let data = {type:'started'};
    if (type === 'generate') {
      calls++;
      const bytes = new Uint8Array(36).fill(48);
      bytes.set([128,128,2,2], 32);
      data = {type:'result', status:0, bytes:bytes.buffer, len:bytes.length, ticket};
    }
    queueMicrotask(() => worker.onmessage({data}));
  }};
  return {terrain:service(() => worker, async () => null), calls:() => calls};
}

test('indexed snapshots agree with a plain save Map across negative borders, edits and reloads', async () => {
  const {terrain,calls} = terrainFixture();
  try {
    const edits = terrain.createOverrides();
    const world = {seed:'same',overrides:edits};
    const other = {seed:'same',overrides:terrain.createOverrides()};
    const [a,b] = await Promise.all([terrain.read(world,-1,-1,0),terrain.read(other,-1,-1,0)]);
    assert.equal(calls(),1);
    assert.equal(a,b);
    for (let i=0; i<4096; i++) edits.set(`${i},42,99`, 12);
    edits.set('-1,-1,31',42).set('-32,-32,0',12).set('0,0,0',7).set('32,0,0',4);
    edits.set('-32,-32,0',0);
    const full = values => values;
    const read = w => terrain.chunk(w,-1,-1,0,full);
    const rebuilt = {...world,overrides:terrain.createOverrides()};
    for (const [k,v] of Object.entries(JSON.parse(JSON.stringify(Object.fromEntries(edits))))) rebuilt.overrides.set(k,v);
    const data = await read(world);
    assert.equal(data[index(-1,-1,31)],42);
    assert.equal(data[index(-32,-32,0)],0);
    assert.deepEqual(data, await read({...world,overrides:new Map(edits)}));
    assert.deepEqual(data, await read(rebuilt));
    assert.equal(await read(other),a.rle);
    assert.equal(a.blocks[index(-1,-1,31)],2);
    assert.equal(edits.delete('-1,-1,31'),true);
    assert.equal(edits.delete('-1,-1,31'),false);
    assert.equal((await read(world))[index(-1,-1,31)],2);
    edits.clear();
    edits.set('0,0,0',9);
    assert.equal(await read(world), a.rle);
    assert.equal(calls(),1);
  } finally { terrain.close(); }
});
