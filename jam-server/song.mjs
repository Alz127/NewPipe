// SPDX-License-Identifier: GPL-3.0-or-later
// All provider requests use fixed HTTPS origins and a validated video ID.
export function youtubeId(value) {
  try {
    const text = String(value).trim();
    const url = new URL(text.includes('://') ? text : 'https://' + text);
    if (!['https:', 'http:'].includes(url.protocol) || url.username || url.password || url.port) return null;
    let id;
    if (url.hostname === 'youtu.be') id = url.pathname.slice(1);
    else if (['youtube.com','www.youtube.com','music.youtube.com','m.youtube.com'].includes(url.hostname)) {
      if (url.pathname === '/watch') id = url.searchParams.get('v');
      else id = /^\/(?:shorts|embed|live)\/([^/]+)\/?$/.exec(url.pathname)?.[1];
    }
    return /^[a-zA-Z0-9_-]{11}$/.test(id || '') ? id : null;
  } catch { return null; }
}

async function readProvider(url, limit) {
  const response = await fetch(url, {
    signal:AbortSignal.timeout(4500), redirect:'error',
    headers:{'accept-language':'en'},
  });
  if (!response.ok) { await response.body?.cancel(); throw new Error('Provider unavailable'); }
  const chunks = [];
  let length = 0;
  for await (const chunk of response.body) {
    length += chunk.length;
    if (length > limit) throw new Error('Provider response too large');
    chunks.push(chunk);
  }
  return Buffer.concat(chunks).toString('utf8');
}

// Public watch pages can omit player data on cloud networks. The controller also
// supports manual details so an unavailable provider never locks out a valid URL.
export function watchDetails(html, id) {
  const key = /"videoDetails"\s*:\s*\{/.exec(html);
  if (!key) return null;
  const start = key.index + key[0].length - 1;
  let depth = 0, quoted = false;
  for (let i = start; i < html.length; i++) {
    const char = html[i];
    if (quoted && char === '\\') { i++; continue; }
    if (char === '"') quoted = !quoted;
    if (quoted) continue;
    if (char === '{') depth++;
    if (char !== '}' || --depth !== 0) continue;
    const info = JSON.parse(html.slice(start, i + 1));
    if (info.videoId !== id || info.isLive || info.isUpcoming) return null;
    const duration = Number(info.lengthSeconds);
    if (!Number.isSafeInteger(duration) || duration <= 0) return null;
    return {title:info.title || '', artist:info.author || '', duration};
  }
  return null;
}

export async function lookupSong(id) {
  const url = 'https://www.youtube.com/watch?v=' + id;
  const oembed = new URL('https://www.youtube.com/oembed');
  oembed.search = new URLSearchParams({url,format:'json'});
  const [page, embed] = await Promise.all([
    readProvider(url, 5 * 1024 * 1024).then(html => watchDetails(html,id)).catch(() => null),
    readProvider(oembed, 16384).then(JSON.parse).catch(() => null),
  ]);
  return {url, title:String(page?.title || embed?.title || '').slice(0,512),
    artist:String(page?.artist || embed?.author_name || '').slice(0,512), duration:page?.duration || null};
}
