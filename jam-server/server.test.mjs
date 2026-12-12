// SPDX-License-Identifier: GPL-3.0-or-later
import test from 'node:test';
import assert from 'node:assert/strict';
import { once } from 'node:events';
import { randomUUID } from 'node:crypto';
import { createJamServer } from './server.mjs';
import { youtubeId, watchDetails } from './song.mjs';

const song = (title, duration = 100) => ({
  title, artist:'Test artist', url:'https://example.org/' + title, service:0,
  type:'VIDEO_STREAM', duration
});

async function fixture(t) {
  let time = 10000;
  const server = createJamServer({clock:() => time});
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  t.after(() => new Promise(resolve => server.close(resolve)));
  async function api(path, token, data, expected = 200) {
    const res = await fetch('http://127.0.0.1:' + server.address().port + '/rooms' + path, {
      method:data === undefined ? 'GET' : 'POST',
      headers:{authorization:'Bearer ' + (token || ''), 'content-type':'application/json'},
      body:JSON.stringify(data)
    });
    const value = await res.json();
    assert.equal(res.status, expected, JSON.stringify(value));
    return value;
  }
  const host = await api('', null, {});
  assert.match(host.code, /^[A-HJ-NP-Z]{5}$/);
  const path = '/' + host.code;
  const guest = await api(path + '/join', null, {});
  const send = (token, op, args = {}, status = 200) =>
    api(path + '/commands', token, {op, requestId:randomUUID(), ...args}, status);
  const get = (token, query = '') => api(path + query, token);
  return {host:host.token, guest:guest.token, api, path, send, get, tick:n => { time += n; },
    origin:'http://127.0.0.1:' + server.address().port};
}

test('two clients receive ordered metadata, transport, seek, skip and reconnect snapshots', async t => {
  const {host, guest, send, get, tick} = await fixture(t);
  const added = await send(guest, 'add', {tracks:[song('A'), song('B', 2)]});
  const current = added.queue[0].id;
  assert.deepEqual(added.queue.map(x => [x.title, x.artist, x.duration]), [['A','Test artist',100],['B','Test artist',2]]);
  await send(host, 'play', {current});
  tick(2300);
  assert.equal((await get(guest)).position, 2300);
  await send(host, 'pause', {current});
  tick(12000);
  assert.equal((await get(guest)).position, 2300);
  await send(host, 'seek', {current, position:32500});
  assert.equal((await get(guest)).position, 32500);
  const next = await send(host, 'next', {current});
  assert.equal(next.index, 1);
  await send(host, 'seek', {current, position:500}, 409);
  const rejoined = await get(guest);
  assert.equal(rejoined.index, 1);
  assert.equal(rejoined.host, false);
  assert.equal((await get(guest, '?revision=' + rejoined.revision)).queue, undefined);
  await send(host, 'previous', {current:next.queue[1].id});
  assert.equal((await get(host)).index, 0);
});

test('room clock crosses tracks and pauses at the end; replay resets position', async t => {
  const {host, guest, send, get, tick} = await fixture(t);
  const {queue} = await send(host, 'add', {tracks:[song('A',2),song('B',3),song('C',1)]});
  await send(host,'play',{current:queue[0].id});
  tick(4700);
  const second = await get(guest);
  assert.equal(second.index,1);
  assert.equal(second.position,2700);
  tick(5000);
  const end = await get(guest);
  assert.equal(end.index,2);
  assert.equal(end.playing,false);
  assert.equal(end.position,1000);
  assert.equal((await send(host,'play',{current:queue[2].id})).position,0);
});

test('atomic playlist import, idempotent retries and concurrent guest adds', async t => {
  const {host, guest, send, get} = await fixture(t);
  await send(guest, 'add', {tracks:[song('A'),song('invalid',-1)]},400);
  assert.equal((await get(host)).queue.length,0);
  const requestId = randomUUID();
  await Promise.all([send(guest,'add',{tracks:[song('B')],requestId}),send(guest,'add',{tracks:[song('B')],requestId}),send(host,'add',{tracks:[song('C')]})]);
  const {queue} = await get(host);
  assert.equal(queue.length,2);
  assert.equal(new Set(queue.map(t => t.id)).size,2);
  await send(host, 'select', {current:queue[0].id, target:queue[1].id});
  assert.equal((await send(host, 'remove', {current:queue[1].id,target:queue[0].id})).index, 0);
});

test('host permissions, bearer isolation, guest removal and room expiry', async t => {
  const {host, guest, send, api, path, tick} = await fixture(t);
  await api(path, 'invalid', undefined, 401);
  for (const op of ['play','pause','next','seek','remove','guestAdds']) await send(guest,op,{},403);
  await api(path + '/end',guest,{},403);
  await send(host,'guestAdds',{enabled:false});
  await send(guest,'add',{tracks:[song('A')]},403);
  await api(path + '/leave',guest,{});
  await api(path,guest,undefined,401);
  tick(6 * 3600000 + 1);
  await api(path,host,undefined,404);
});

test('ending a Jam invalidates both memberships immediately', async t => {
  const {host, guest, api, path} = await fixture(t);
  await api(path + '/end',host,{});
  await api(path,guest,undefined,404);
  await api(path,host,undefined,404);
});

test('invitation opens the join page and nearby controllers can skip when unlocked', async t => {
  const {host, api, path, send, origin} = await fixture(t);
  const page = await fetch(origin + '/join' + path);
  assert.equal(page.status,200);
  assert.match(await page.text(), /Open Jam in Listen Room/);
  await api(path + '/join',null,{controller:true,nearby:true},403);
  const {nearbyKey} = await api(path,host);
  const grant = await api(path + '/join',null,{controller:true,nearby:true,nearbyKey});
  assert.equal(grant.nearbyKey, undefined);
  const nearby = grant.token;
  const viewer = (await api(path + '/join',null,{})).token;
  const {queue} = await send(host,'add',{tracks:[song('A'), song('B')]});
  const current = queue[0].id;
  await send(viewer,'next',{current},403);
  await send(nearby,'play',{current});
  assert.equal((await send(nearby,'next',{current})).index,1);
  await send(nearby,'previous',{current:queue[1].id});
  await send(nearby,'seek',{current,position:0},403);
  await send(host,'guestAdds',{enabled:false});
  await send(nearby,'pause',{current},403);
});

for (const shuffled of [false, true]) {
  test('host media completion advances each entry once, shuffle=' + shuffled, async t => {
    const {host, guest, send, get, tick} = await fixture(t);
    const entries = ['A','B','B','C'].map(name => song(name,4));
    const initial = await send(host,'add',{tracks:entries});
    const ordered = await send(host,'shuffle',{enabled:shuffled});
    assert.equal(ordered.queue[0].id,initial.queue[0].id);
    assert.deepEqual(ordered.queue.map(x=>x.id).sort(),initial.queue.map(x=>x.id).sort());
    let state = await send(host,'play',{current:ordered.queue[0].id});
    for (const [i,item] of ordered.queue.entries()) {
      assert.equal(state.queue[state.index].id,item.id);
      assert.equal(state.playing,true);
      const args = {current:item.id, playbackEpoch:state.playbackEpoch};
      await get(host,'?rendering=' + item.id);
      tick(1500);
      state = await send(host,'ended',args);
      const repeated = await send(host,'ended',args);
      assert.equal(repeated.revision,state.revision);
      assert.equal((await get(guest)).index, Math.min(i + 1,entries.length - 1));
    }
    assert.equal(state.playing,false);
  });
}

test('host actual duration, stale ends after seek, and a disconnected host', async t => {
  const {host, guest, send, get, tick} = await fixture(t);
  const {queue} = await send(host,'add',{tracks:[song('A',2),song('B',30)]});
  const current = queue[0].id;
  const played = await send(host,'play',{current});
  await get(host,'?rendering=' + current);
  tick(2800);
  assert.equal((await get(guest)).index,0);
  await send(host,'seek',{current,position:1000});
  assert.equal((await send(host,'ended',{current,playbackEpoch:played.playbackEpoch})).index,0);
  await get(host,'?rendering=' + current);
  tick(4100);
  const next = await get(guest);
  assert.equal(next.index,1);
  assert.equal(next.position,100);
});

test('mobile controller page, song URL metadata, host lock and shuffle restoration', async t => {
  const {host, guest, api, path, send, origin} = await fixture(t);
  for (const [asset,type] of [['/','text/html'],['/controller.js','text/javascript'],['/controller.css','text/css']]) {
    const response = await fetch(origin + asset);
    assert.equal(response.status,200);
    assert.ok(response.headers.get('content-type').startsWith(type));
    if (asset === '/') assert.match(await response.text(), /Join a room/);
  }
  const {token} = await api(path + '/join',null,{controller:true});
  const {queue} = await send(token,'add',{tracks:['A','B','C','D'].map(x => song(x))});
  const current = queue[0].id;
  await send(token,'play',{current});
  await send(token,'pause',{current});
  await send(token,'shuffle',{enabled:true},403);
  await send(guest,'play',{current},403);
  await send(host,'shuffle',{enabled:true});
  await send(token,'add',{tracks:[song('E')]});
  const restored = await send(host,'shuffle',{enabled:false});
  assert.deepEqual(restored.queue.map(x=>x.title),['A','B','C','D','E']);
  await send(host,'guestAdds',{enabled:false});
  for (const op of ['add','play','pause','ended']) await send(token,op,{current},403);
  const id = 'abcdefghijk';
  assert.equal(youtubeId('https://youtu.be/' + id),id);
  assert.equal(youtubeId('https://example.net/' + id),null);
  assert.deepEqual(watchDetails(JSON.stringify({videoDetails:{videoId:id,title:'A } {',author:'B',lengthSeconds:'37'}}),id),
    {title:'A } {',artist:'B',duration:37});
});
