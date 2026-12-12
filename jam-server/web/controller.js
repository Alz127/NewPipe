// SPDX-License-Identifier: GPL-3.0-or-later
'use strict';
const byId = id => document.getElementById(id);
const storageKey = 'listen-room-controller-v1';
let member = null;
let state = null;
let pollTimer;
let pending = false;
let online = false;
let preview = null;
let addAttempt = null;

function savedMember() {
  try {
    const value = JSON.parse(sessionStorage.getItem(storageKey));
    return value && /^[A-Z2-9]{5}$/.test(value.code) && /^[\w-]{32}$/.test(value.token) ? value : null;
  } catch { return null; }
}

async function api(path, body, token) {
  const abort = new AbortController();
  const timeout = setTimeout(() => abort.abort(), 12000);
  try {
    const headers = {};
    if (token) headers.Authorization = 'Bearer ' + token;
    if (body !== undefined) headers['Content-Type'] = 'application/json';
    const res = await fetch(path, {method:body === undefined ? 'GET' : 'POST', headers,
      body:JSON.stringify(body), cache:'no-store', signal:abort.signal});
    const value = await res.json().catch(() => ({}));
    if (!res.ok) throw Object.assign(new Error(value.error || 'Server unavailable'), {status:res.status});
    return value;
  } catch (e) {
    if (!e.status) throw new Error('Connection interrupted. Try again.');
    throw e;
  } finally { clearTimeout(timeout); }
}

function roomRequest(who, path, body) {
  return api('/rooms/' + who.code + path, body, who.token);
}

function showLobby(message = '') {
  member = null;
  state = null;
  online = false;
  pending = false;
  clearTimeout(pollTimer);
  try { sessionStorage.removeItem(storageKey); } catch {}
  if (byId('add-dialog').open) byId('add-dialog').close();
  byId('controller').hidden = byId('leave').hidden = true;
  byId('lobby').hidden = false;
  byId('join-status').textContent = message;
  byId('join').disabled = false;
}

function handleError(e, target) {
  if (e.status === 401 || e.status === 404) showLobby(e.message);
  else byId(target).textContent = e.message;
}

function time(seconds) {
  const n = Math.max(0, Math.floor(seconds));
  const tail = String(n % 60).padStart(2,'0');
  return Math.floor(n/60) + ':' + tail;
}

function updateClock() {
  if (!state) return;
  const current = state.queue[state.index];
  const length = current?.duration || 0;
  const played = Math.min(length, (state.position +
    (state.playing ? Math.max(0, performance.now() - state.at) : 0)) / 1000);
  byId('progress').max = length || 1;
  byId('progress').value = played;
  byId('elapsed').textContent = time(played);
}

function controls() {
  const enabled = !!state?.guestAdds && online;
  byId('transport').disabled = !enabled || pending || !state.queue[state.index];
  byId('open-add').disabled = !enabled;
  byId('submit-song').disabled = !enabled || byId('add-form').getAttribute('aria-busy') === 'true';
}

function renderQueue() {
  const current = state.queue[state.index];
  byId('room-code').textContent = 'Room ' + state.code;
  byId('track-title').textContent = current?.title || 'Nothing queued yet';
  byId('track-artist').textContent = current?.artist || '';
  byId('duration').textContent = time(current?.duration || 0);
  byId('transport').textContent = state.playing ? 'Pause' : 'Play';
  byId('count').textContent = String(state.queue.length);
  byId('empty').hidden = !!state.queue.length;
  const rows = state.queue.map((track, index) => {
    const li = document.createElement('li');
    const number = document.createElement('span');
    const text = document.createElement('div');
    const title = document.createElement('strong');
    const artist = document.createElement('small');
    const duration = document.createElement('span');
    li.setAttribute('aria-current', String(index === state.index));
    number.textContent = index === state.index ? '♪' : String(index + 1);
    title.textContent = track.title;
    artist.textContent = track.artist;
    duration.textContent = time(track.duration);
    text.append(title, artist);
    li.append(number, text, duration);
    return li;
  });
  byId('queue').replaceChildren(...rows);
}

function accept(snapshot, started) {
  if (state && (snapshot.revision < state.revision ||
      (snapshot.revision === state.revision && started < state.started))) return;
  const changed = state?.revision !== snapshot.revision;
  const queue = snapshot.queue || state?.queue;
  if (!Array.isArray(queue)) throw new Error('Room state unavailable. Rejoin to refresh.');
  state = {...snapshot, queue, started, at:(started + performance.now()) / 2};
  online = true;
  byId('lobby').hidden = true;
  byId('controller').hidden = byId('leave').hidden = false;
  if (changed) renderQueue();
  byId('room-status').textContent = state.guestAdds ? '' : 'The host has locked guest controls.';
  controls();
  updateClock();
}

async function poll(who) {
  if (!who || member !== who) return;
  const started = performance.now();
  try {
    const reply = await roomRequest(who, state ? '?revision=' + state.revision : '');
    if (member === who) accept(reply, started);
  } catch (e) {
    if (member !== who) return;
    online = false;
    controls();
    handleError(e, state ? 'room-status' : 'join-status');
    if (e.status !== 401 && e.status !== 404) {
      byId(state ? 'room-status' : 'join-status').textContent = 'Reconnecting to room ' + who.code + '…';
    }
  } finally {
    if (member === who) pollTimer = setTimeout(() => poll(who), document.hidden ? 4000 : online ? 850 : 2500);
  }
}

byId('code').addEventListener('input', e => {
  e.target.value = e.target.value.toUpperCase().replace(/[^A-Z2-9]/g,'').slice(0,5);
});
byId('join-form').addEventListener('submit', async e => {
  e.preventDefault();
  const code = byId('code').value.trim().toUpperCase();
  if (!/^[A-HJ-NP-Z2-9]{5}$/.test(code)) {
    byId('join-status').textContent = 'Enter the five characters shown on the host’s phone.';
    return;
  }
  clearTimeout(pollTimer);
  member = null;
  byId('join').disabled = true;
  byId('join-status').textContent = 'Joining…';
  const started = performance.now();
  try {
    const reply = await api('/rooms/' + code + '/join', {controller:true});
    member = {code, token:reply.token};
    try { sessionStorage.setItem(storageKey, JSON.stringify(member)); } catch {}
    accept(reply, started);
    pollTimer = setTimeout(() => poll(member), 850);
  } catch (err) { showLobby(err.message); }
});

byId('leave').addEventListener('click', async () => {
  const who = member;
  byId('leave').disabled = true;
  try {
    await roomRequest(who, '/leave', {});
    if (member === who) showLobby('You left the room.');
  } catch (e) { if (member === who) handleError(e,'room-status'); }
  finally { byId('leave').disabled = false; }
});

async function command(who, args) {
  const started = performance.now();
  const post = () => roomRequest(who, '/commands', args);
  let reply;
  try { reply = await post(); }
  catch (e) {
    if (e.status || member !== who) throw e;
    reply = await post(); // Identical request ID prevents duplicate queue entries.
  }
  if (member === who) accept(reply, started);
}

byId('transport').addEventListener('click', async () => {
  const who = member;
  const current = state?.queue[state.index];
  if (!current || pending) return;
  pending = true;
  controls();
  try { await command(who,{op:state.playing ? 'pause' : 'play', current:current.id, requestId:crypto.randomUUID()}); }
  catch (e) { if (member === who) handleError(e,'room-status'); }
  finally { pending = false; controls(); }
});

byId('open-add').addEventListener('click', () => {
  preview = addAttempt = null;
  byId('add-form').reset();
  byId('details').hidden = true;
  byId('add-status').textContent = '';
  byId('add-dialog').showModal();
  byId('song-url').focus();
});
byId('close-add').addEventListener('click', () => byId('add-dialog').close());
byId('song-url').addEventListener('input', () => {
  preview = addAttempt = null;
  byId('details').hidden = true;
  byId('add-status').textContent = '';
});
byId('details').addEventListener('input', () => { addAttempt = null; });

function readDuration(value) {
  const m = /^(?:(\d{1,3}):)?(\d{1,5}):([0-5]\d)$/.exec(value.trim());
  if (!m || (m[1] && Number(m[2]) > 59)) return 0;
  return Number(m[1] || 0) * 3600 + Number(m[2]) * 60 + Number(m[3]);
}

byId('add-form').addEventListener('submit', async e => {
  e.preventDefault();
  const who = member;
  if (!who || byId('add-form').getAttribute('aria-busy') === 'true') return;
  byId('add-form').setAttribute('aria-busy','true');
  byId('song-url').readOnly = true;
  byId('close-add').disabled = true;
  controls();
  try {
    if (!preview) {
      byId('add-status').textContent = 'Looking up song…';
      const result = await roomRequest(who, '/lookup', {url:byId('song-url').value.trim()});
      if (member !== who || !byId('add-dialog').open) return;
      preview = result;
      byId('song-title').value = result.title;
      byId('artist').value = result.artist;
      byId('length').value = result.duration ? time(result.duration) : '';
    }
    const duration = readDuration(byId('length').value);
    const title = byId('song-title').value.trim();
    if (!title || !duration || duration > 604800) {
      byId('details').hidden = false;
      byId('add-status').textContent = 'Check the title and enter the track length in minutes and seconds.';
      byId(title ? 'length' : 'song-title').focus();
      return;
    }
    byId('add-status').textContent = 'Adding song…';
    if (!addAttempt) addAttempt = {op:'add', requestId:crypto.randomUUID(), tracks:[{
      url:preview.url, title, artist:byId('artist').value.trim(), duration, type:'VIDEO_STREAM', service:0,
    }]};
    await command(who,addAttempt);
    if (member === who) {
      byId('add-dialog').close();
      byId('room-status').textContent = 'Added to the queue.';
    }
  } catch (err) { if (member === who) handleError(err,'add-status'); }
  finally {
    byId('add-form').removeAttribute('aria-busy');
    byId('song-url').readOnly = false;
    byId('close-add').disabled = false;
    controls();
  }
});

byId('add-dialog').addEventListener('cancel', e => {
  if (byId('add-form').getAttribute('aria-busy') === 'true') e.preventDefault();
});
setInterval(() => { if (!document.hidden) updateClock(); }, 500);
member = savedMember();
const invitationCode = /^\/join\/([A-HJ-NP-Z2-9]{5})$/.exec(location.pathname)?.[1];
if (invitationCode) {
  if (member?.code !== invitationCode) member = null;
  byId('code').value = invitationCode;
  byId('invite').hidden = false;
  const invite = location.origin + '/join/' + invitationCode;
  const appUrl = 'listenroom://join?invite=' + encodeURIComponent(invite);
  byId('listen').href = appUrl;
  document.querySelector('#lobby .intro').textContent = 'Open the Android app to watch with the host, or join here as a remote control.';
  if (/Android/i.test(navigator.userAgent)) location.assign(appUrl);
}
if (member) {
  byId('join-status').textContent = 'Reconnecting to room ' + member.code + '…';
  poll(member);
}
