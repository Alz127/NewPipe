// SPDX-License-Identifier: GPL-3.0-or-later
import http from 'node:http';
import { randomBytes, randomInt, randomUUID } from 'node:crypto';
import { pathToFileURL } from 'node:url';
import { performance } from 'node:perf_hooks';

const alphabet = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789';
const idleMs = 6 * 60 * 60 * 1000;
const maxTracks = 250;

function requireValue(condition, status, message) {
  if (!condition) throw Object.assign(new Error(message), { status });
}

async function readJson(req) {
  const chunks = [];
  let bytes = 0;
  for await (const chunk of req) {
    bytes += chunk.length;
    requireValue(bytes <= 1024 * 1024, 413, 'Request is too large');
    chunks.push(chunk);
  }
  try {
    const value = JSON.parse(Buffer.concat(chunks).toString() || '{}');
    requireValue(value && typeof value === 'object' && !Array.isArray(value), 400, 'Expected object');
    return value;
  } catch { throw Object.assign(new Error('Invalid JSON object'), { status: 400 }); }
}

function track(input) {
  requireValue(input && typeof input === 'object', 400, 'Invalid track');
  const {url, title, artist, service, duration, type} = input;
  requireValue(typeof url === 'string' && url.length <= 2048 && URL.canParse(url)
    && ['http:', 'https:'].includes(new URL(url).protocol), 400, 'Invalid track URL');
  requireValue(typeof title === 'string' && title.trim() && title.length <= 512
    && typeof artist === 'string' && artist.length <= 512, 400, 'Invalid track metadata');
  requireValue(Number.isSafeInteger(service) && service >= 0 && service <= 99
    && ['AUDIO_STREAM','VIDEO_STREAM','POST_LIVE_STREAM','POST_LIVE_AUDIO_STREAM'].includes(type),
    400, 'Use an on-demand stream');
  requireValue(Number.isSafeInteger(duration) && duration > 0 && duration <= 604800,
    400, 'Track must have a known duration (1 second to 7 days)');
  return { id: randomUUID(), url, title, artist, service, duration, type };
}

function position(room, now) {
  return room.offset + (room.playing ? Math.max(0, now - room.anchor) : 0);
}

function advance(room, now) {
  while (room.playing) {
    const length = room.queue[room.index].duration * 1000;
    const elapsed = position(room, now);
    if (elapsed < length) return;
    room.revision++;
    room.anchor = now;
    if (room.index === room.queue.length - 1) {
      room.offset = length;
      room.playing = false;
    } else {
      room.index++;
      room.offset = elapsed - length;
    }
  }
}

function member(room, host) {
  const token = randomBytes(24).toString('base64url');
  room.members.set(token, {host, recent: new Set()});
  return token;
}

function command(room, user, body, now) {
  const {op, requestId} = body;
  requireValue(typeof requestId === 'string' && /^[a-zA-Z0-9-]{8,64}$/.test(requestId),
    400, 'Missing request ID');
  if (user.recent.has(requestId)) return;
  requireValue(user.host || (op === 'add' && room.guestAdds), 403, 'Host permission required');
  const current = room.queue[room.index];
  if (op === 'add') {
    requireValue(Array.isArray(body.tracks) && body.tracks.length > 0
      && room.queue.length + body.tracks.length <= maxTracks, 400, 'Room limit is 250 tracks');
    const tracks = body.tracks.map(track);
    room.queue.push(...tracks);
    if (!current) room.index = 0;
  } else if (op === 'guestAdds') {
    requireValue(typeof body.enabled === 'boolean', 400, 'Expected a permission setting');
    room.guestAdds = body.enabled;
  } else {
    requireValue(current && current.id === body.current, 409, 'The current track changed');
    switch (op) {
      case 'play':
        if (!room.playing) {
          if (room.offset >= current.duration * 1000) room.offset = 0;
          room.anchor = now;
          room.playing = true;
        }
        break;
      case 'pause':
        room.offset = position(room, now);
        room.playing = false;
        break;
      case 'seek':
        requireValue(Number.isSafeInteger(body.position) && body.position >= 0, 400, 'Invalid seek');
        room.offset = Math.min(body.position, current.duration * 1000);
        room.anchor = now;
        break;
      case 'next':
      case 'previous':
      case 'select': {
        let index = room.index + (op === 'next' ? 1 : -1);
        if (op === 'select') index = room.queue.findIndex(t => t.id === body.target);
        requireValue(index >= 0 && index < room.queue.length, 409, 'No track at that position');
        room.index = index;
        room.offset = 0;
        room.anchor = now;
        break;
      }
      case 'remove': {
        const index = room.queue.findIndex(t => t.id === body.target);
        requireValue(index >= 0, 409, 'Track already removed');
        room.queue.splice(index, 1);
        if (index < room.index) room.index--;
        else if (index === room.index) {
          room.offset = 0;
          room.anchor = now;
          if (index === room.queue.length) {
            room.index = room.queue.length - 1;
            room.playing = false;
          }
        }
        break;
      }
      default: requireValue(false, 400, 'Unknown command');
    }
  }
  room.revision++;
  user.recent.add(requestId);
  if (user.recent.size > 128) user.recent.delete(user.recent.values().next().value);
}

export function createJamServer({clock = () => Math.floor(performance.now())} = {}) {
  const rooms = new Map();
  const admission = new Map();
  function sweep(now) {
    for (const [code, room] of rooms) if (now - room.touched > idleMs) rooms.delete(code);
    for (const [ip, bucket] of admission) if (now >= bucket.until) admission.delete(ip);
  }
  function admit(ip, now) {
    const bucket = admission.get(ip) ?? {count: 0, until: now + 60000};
    requireValue(++bucket.count <= 60, 429, 'Too many room attempts. Try again in a minute');
    admission.set(ip, bucket);
  }
  const server = http.createServer(async (req, res) => {
    const send = (status, value) => {
      res.writeHead(status, {'content-type':'application/json', 'cache-control':'no-store'});
      res.end(JSON.stringify(value));
    };
    try {
      const url = new URL(req.url, 'http://localhost');
      const match = /^\/rooms(?:\/([A-Z2-9]{5})(?:\/(join|commands|leave|end))?)?$/.exec(url.pathname);
      requireValue(match, 404, 'Unknown endpoint');
      const body = req.method === 'POST' ? await readJson(req) : {};
      const now = clock();
      sweep(now);
      let [, code, action] = match;
      let token;
      let room;
      if (!code && req.method === 'POST') {
        admit(req.socket.remoteAddress, now);
        requireValue(rooms.size < 500, 503, 'Server is full');
        do { code = Array.from({length:5}, () => alphabet[randomInt(alphabet.length)]).join(''); }
        while (rooms.has(code));
        room = {queue:[], index:-1, offset:0, anchor:now, playing:false, guestAdds:true,
          members:new Map(), revision:1, touched:now};
        rooms.set(code, room);
        token = member(room, true);
      } else {
        if (action === 'join') admit(req.socket.remoteAddress, now);
        room = rooms.get(code);
        requireValue(room, 404, 'Room ended or expired');
        if (action === 'join' && req.method === 'POST') {
          requireValue(room.members.size < 64, 409, 'Room is full');
          token = member(room, false);
        } else {
          token = (req.headers.authorization || '').replace(/^Bearer /, '');
          const user = room.members.get(token);
          requireValue(user, 401, 'Room credentials expired');
          advance(room, now);
          if (action === 'commands' && req.method === 'POST') command(room, user, body, now);
          else if (action === 'end' && req.method === 'POST') {
            requireValue(user.host, 403, 'Host permission required');
            rooms.delete(code);
            return send(200, {});
          } else if (action === 'leave' && req.method === 'POST') {
            requireValue(!user.host, 409, 'Host must end the room');
            room.members.delete(token);
            return send(200, {});
          } else requireValue(!action && req.method === 'GET', 405, 'Unsupported room action');
        }
      }
      advance(room, now);
      room.touched = now;
      const snapshot = {code, host:room.members.get(token).host, guestAdds:room.guestAdds,
        revision:room.revision, index:room.index, playing:room.playing, position:position(room, now)};
      if (url.searchParams.get('revision') !== String(room.revision)) snapshot.queue = room.queue;
      if (!match[1] || action === 'join') snapshot.token = token;
      send(200, snapshot);
    } catch (error) {
      send(error.status || 500, {error:error.status ? error.message : 'Internal error'});
    }
  });
  server.requestTimeout = 15000;
  const timer = setInterval(() => sweep(clock()), 60000).unref();
  server.on('close', () => clearInterval(timer));
  return server;
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const host = process.env.HOST || '127.0.0.1';
  const port = Number(process.env.PORT || 8787);
  createJamServer().listen(port, host, () => console.log('Jam listening on ' + host + ':' + port));
}
