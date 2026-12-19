// Used only for the verified private pack in LocalBloxdActivity's network-blocked WebView.
// There is no remote account, challenge response, or network fallback in this service.
const HOST = 'rooms.local.invalid';
const ENDPOINT = `wss://${HOST}`;
const MODES = new Map([
  ['classic', 'classic'], ['peaceful', 'classic'],
  ['classic_survival', 'classic_survival'], ['survival', 'classic_survival'],
  ['classic_creative', 'classic_creative'], ['creative', 'classic_creative']
]);
function device() {
  const g = globalThis;
  if (!g.FableLocalNative || !g.DeviceRoom?.Socket || g.WebSocket !== g.DeviceRoom.Socket ||
      g.location?.origin !== 'https://bloxd.io' || !g.__fableLocalEngine) {
    throw new Error('Local game service is not running');
  }
  return g.FableLocalNative;
}
function count(key) {
  const stats = globalThis.__fableRuntimeStats;
  if (stats) stats[key] = (stats[key] || 0) + 1;
}
function validateEndpoint(endpoint) {
  device();
  if (endpoint !== ENDPOINT) throw new Error('Not a device room');
}
function world(mode, selected) {
  const game = MODES.get(mode);
  if (!game) throw new Error('This mode is not available on device');
  const label = typeof selected?.getLobbyName === 'function' ? selected.getLobbyName() : selected;
  if (label != null && typeof label !== 'string') throw new Error('Expected a local world name');
  const name = label?.trim() || (game === 'classic' ? 'local_world' : 'local_world_' + game.slice(8));
  if (Array.from(name).length > 64 || /[\x00-\x1f\x7f]/.test(name)) throw new Error('Invalid local world name');
  encodeURIComponent(name); // Reject unpaired surrogates before touching storage.
  return {gameNameWithVariation: game, lobbyName: name};
}
const directory = Object.freeze({
  async getLobbyKnownPlayers() { return {knownPlayers: []}; },
  async matchmakePlayer(_unused, selected, mode) {
    device();
    const place = world(mode, selected);
    count('deviceSelections');
    return {...place, succeeded: true, gameServerHost: HOST, knownPlayers: []};
  },
  leftGame() { count('deviceLeaves'); }
});
const routes = Object.freeze({
  hostFor(host) { if (host !== HOST) throw new Error('Not a local host'); return HOST; },
  takeAutoRetry() { return false; },
  async checkStalledJoin() { return null; },
  afterJoinFailed() { return null; },
  afterAliasJoinLeft() {}, afterAutoRetryFailed() {}, afterAutoRetryJoined() {},
  afterMatchmade() {}, afterJoined() {}, async waitToRetry() {}
});
async function deviceTarget(user, place) {
  validateEndpoint(place.endpoint);
  // The text renderer receives this field at attach time. Null means guest;
  // an omitted field is treated as a string. Never use a display name as an ID.
  const id = user?.whamm;
  const session = {
    ...world(place.gameNameWithVariation, place.lobbyName),
    playerDbId: typeof id === 'string' && id.length > 0 ? id : null
  };
  count('deviceTargets');
  return {endpoint: ENDPOINT, roomName: session.gameNameWithVariation, session,
    joinOptions: {lobbyName: session.lobbyName, wasmClient: true}};
}
let serial = 0;
async function reserve(endpoint, mode, options, request = {}) {
  validateEndpoint(endpoint);
  if (request.signal?.aborted) throw request.signal.reason || new DOMException('Cancelled', 'AbortError');
  const {gameNameWithVariation: name, lobbyName} = world(mode, options?.lobbyName);
  const roomId = `game_room_${encodeURIComponent(name)}__${encodeURIComponent(lobbyName)}`;
  device().setRequestedMode(name, lobbyName);
  count('deviceSeats');
  return {sessionId: `device_${++serial}`, room: {roomId, name, lobbyName, processId: 'local01'}};
}

// Keep the private client factories unchanged. Bind the room dependencies
// only while constructing the menu and play entry points for this edition.
function localFactory(factory, services) {
  return (module, exports, load) => {
    const scoped = new Proxy(load, {apply(target, self, args) {
      return Object.prototype.hasOwnProperty.call(services, args[0]) ? services[args[0]] : Reflect.apply(target, self, args);
    }});
    return factory(module, exports, scoped);
  };
}
export function bindDeviceServices(id, client) {
  device();
  const next = {...client};
  if (id === 169 && typeof client[41725] === 'function') {
    next[41725] = (module, exports, load) => {
      const result = load(1573).e;
      const endpoints = {getServerWebSocketUrlFromServerUrl(host) {
        return host === HOST ? result.value(ENDPOINT) : result.error('Select a local world');
      }};
      return localFactory(client[41725], {
        1998: {e: directory}, 9421: {g: routes, e: new Set()}, 1538: {clientSideServerUrls: endpoints}
      })(module, exports, load);
    };
  } else if (id === 93 && [43802,43824,43877].every(k => typeof client[k] === 'function')) {
    next[43802] = localFactory(client[43802], {1998: {e: directory}});
    next[43824] = (_module, exports, load) => load.d(exports, {e: () => deviceTarget, c: () => 10000});
    next[43877] = (module, exports, load) => {
      const protocol = {};
      client[43877](module, protocol, load);
      const url = (endpoint, seat) => {
        validateEndpoint(endpoint);
        if (seat.room.publicAddress || seat.room.processId !== 'local01') throw new Error('Unexpected room address');
        const address = protocol.k(endpoint, seat);
        if (new URL(address).origin !== ENDPOINT) throw new Error('Unexpected local transport');
        return address;
      };
      const resume = async () => { throw new Error('Reopen the saved local world to resume'); };
      load.d(exports, {g: () => reserve, k: () => url, d: () => protocol.d, e: () => resume});
    };
  } else throw new Error('Incompatible December service module');
  return Object.freeze(next);
}

// The WebView interceptor does not receive POST bodies. Only the main entry
// module imports this function; it never writes to the global fetch property.
export async function devicePost(input, init) {
  const platform = globalThis.fetch;
  const method = init?.method ?? (input instanceof Request ? input.method : 'GET');
  if (String(method).toUpperCase() !== 'POST') return platform.call(globalThis, input, init);
  const target = new URL(input instanceof Request ? input.url : String(input), globalThis.location.href);
  if (target.protocol !== 'https:' || !(target.hostname === 'bloxd.io' || target.hostname.endsWith('.bloxd.io')) ||
      !/^\/(index|matchmake|social|persisted|code|worlds?)\//.test(target.pathname)) {
    return platform.call(globalThis, input, init);
  }
  const req = new Request(input, init);
  if (!req.body) return platform.call(globalThis, req);
  const bytes = new Uint8Array(await req.clone().arrayBuffer());
  if (!bytes.length) return platform.call(globalThis, req);
  if (bytes.length > 4194304) throw new RangeError('POST too large');
  if (req.signal.aborted) throw req.signal.reason || new DOMException('Aborted', 'AbortError');
  let value;
  if (bytes[0] === 123 || bytes[0] === 91) value = new TextDecoder().decode(bytes);
  else {
    if (bytes.length > 3145728) throw new RangeError('Encoded POST too large');
    let raw = '';
    for (let n = 0; n < bytes.length; n += 16384) raw += String.fromCharCode(...bytes.subarray(n, n + 16384));
    value = btoa(raw);
  }
  const tag = device().stagePostBody(value);
  if (!tag) throw new Error('Local write could not be staged');
  req.headers.set('X-Fable-Post-Id', tag);
  return platform.call(globalThis, req);
}
