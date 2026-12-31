'use strict';
// Commandes du lecteur de vidéos. Android appelle __key, __back et __state ; cette page ne peut rien appeler, elle dépose ses demandes dans « out ».

const $ = s => document.querySelector(s), body = document.body, ui = $('#ui');
let load = { queue: [], index: 0, trailer: false }, video = null, player = null, playing = false, dead = false, out = [];
let row = 'keys', place = 1, card = 0, hideAt, speed = 1, captions = false, facts = {}, ideas = [], wanted = null, seekEnd, soonEnd = 0, slowEnd;

function el(tag, cls, ...kids) { const e = document.createElement(tag); if (cls) e.className = cls; e.append(...kids.filter(k => k || k === 0)); return e; }
function icon(name) { const s = document.createElementNS('http://www.w3.org/2000/svg', 'svg'), u = document.createElementNS('http://www.w3.org/2000/svg', 'use'); s.setAttribute('viewBox', '0 0 24 24'); u.setAttribute('href', '#i-' + name); s.append(u); return s; }
const two = n => String(n).padStart(2, '0');
const clock = s => { s = Math.max(0, Math.floor(s)); const h = Math.floor(s / 3600), m = Math.floor(s / 60) % 60; return (h ? h + ':' + two(m) : m) + ':' + two(s % 60); };
const time = () => player && player.getCurrentTime ? player.getCurrentTime() || 0 : 0;
const length = () => player && player.getDuration ? player.getDuration() || 0 : 0;
const send = (what, more = {}) => out.push(Object.assign({ do: what }, more));

let sayEnd;
window.__say = text => { const s = $('#say'); s.textContent = text; s.className = 'on'; clearTimeout(sayEnd); sayEnd = setTimeout(() => { s.className = ''; }, 3200); };
function wait(on) { clearTimeout(slowEnd); if (on) slowEnd = setTimeout(() => body.classList.add('slow'), 450); else body.classList.remove('slow'); }

// ---- Ce qui se lit

let since = 0, made = null; // départ demandé, et vidéo donnée au lecteur : il peut n'être prêt que bien plus tard
function start(v, at) {
  video = v; since = Math.floor(at || 0); dead = false; facts = {}; ideas = []; wanted = null; card = 0; body.classList.add('wait'); cancelSoon();
  $('#cover').style.backgroundImage = v.image ? `url("${encodeURI(v.image)}")` : '';
  $('#top h1').textContent = v.title || ''; $('#top p').textContent = [v.channel, v.info].filter(Boolean).join(', ');
  $('#now').textContent = '0:00'; $('#end').textContent = v.length || ''; $('#done').style.transform = $('#got').style.transform = 'scaleX(0)';
  if (!load.trailer) send('next', { id: v.id, title: v.title || '', channel: v.channel || '', channelId: v.channelId || '', ideas: true });
  if (player && player.loadVideoById) { made = v; player.loadVideoById({ videoId: v.id, startSeconds: since }); }
  else if (!player && window.YT && YT.Player) make();
  draw(); clearTimeout(start.guard);
  // Certaines vidéos ne se lisent pas hors de YouTube, sans toujours le dire.
  const guard = again => { if (time() || document.hidden) return; if (again && player && player.getPlayerState && player.getPlayerState() === 3) { start.guard = setTimeout(guard, 12000, false); return; } leave('YouTube ne laisse pas lire cette vidéo ici.'); };
  start.guard = setTimeout(guard, 14000, true);
}
function make() {
  made = video;
  player = new YT.Player('yt', {
    width: 960, height: 540, videoId: video.id, host: 'https://www.youtube.com',
    playerVars: { autoplay: 1, controls: 0, disablekb: 1, fs: 0, rel: 0, playsinline: 1, iv_load_policy: 3, hl: 'fr', start: since, origin: location.origin },
    events: {
      onReady: e => { if (made !== video) { made = video; e.target.loadVideoById({ videoId: video.id, startSeconds: since }); } else e.target.playVideo(); if (speed !== 1) e.target.setPlaybackRate(speed); },
      onStateChange: e => state(e.data),
      onApiChange: () => keepCaptions(),
      onError: () => leave('Cette vidéo se lit seulement dans YouTube.'),
    },
  });
}
window.onYouTubeIframeAPIReady = () => { if (video && !player) make(); };
function state(s) {
  playing = s === 1;
  if (s === 1) { clearTimeout(start.guard); body.classList.remove('wait'); wait(false); if (speed !== 1) player.setPlaybackRate(speed); if (told !== video) { told = video; if (captions) setCaptions(true); } keepCaptions(); stay(); }
  if (s === 3) wait(true);
  if (s === 2) { wait(false); send('note'); show(); }
  if (s === 0) { send('note'); finished(); }
  draw();
}
function leave(text) { if (dead) return; dead = true; clearTimeout(start.guard); if (body.classList.contains('mini')) return send('close'); __say(text + ' Je l\'ouvre dans l\'appli YouTube.'); setTimeout(() => send('youtube', { id: video.id, at: Math.floor(time()) }), 1500); }

const follower = () => load.queue[load.index + 1] || (load.trailer ? null : ideas.find(v => !load.queue.some(q => q.id === v.id)));
function go(by) {
  if (by < 0 && (time() > 8 || !load.index)) return player && player.seekTo(0, true);
  const next = by > 0 ? follower() : load.queue[load.index - 1];
  if (!next) return by > 0 && __say('C\'est la dernière vidéo.');
  if (by > 0 && !load.queue[load.index + 1]) load.queue.push(next);
  load.index += by; start(load.queue[load.index], next.part > .94 ? 0 : next.at || 0);
}
function finished() {
  const next = follower();
  if (load.trailer || !next) return send('close');
  hide();
  const s = $('#soon'), i = new Image(); i.src = next.image || '';
  s.replaceChildren(i, el('div', '', el('small', '', 'À suivre, OK pour lancer'), el('b', '', next.title)), el('i')); s.hidden = false;
  soonEnd = setTimeout(() => go(1), 7000);
}
function cancelSoon() { clearTimeout(soonEnd); soonEnd = 0; $('#soon').hidden = true; }

// ---- Commandes

const SPEEDS = [1, 1.25, 1.5, 2, .75];
function setSpeed(v) { speed = v; if (player && player.setPlaybackRate) player.setPlaybackRate(v); }
const FRENCH = { languageCode: 'fr' };
function setCaptions(on) { captions = on; try { on ? (player.loadModule('captions'), player.setOption('captions', 'track', FRENCH)) : dropCaptions(); } catch (e) { __say('Pas de sous-titres pour cette vidéo.'); } }
function dropCaptions() { player.setOption('captions', 'track', {}); player.unloadModule('captions'); }
/** YouTube charge parfois ses sous-titres de lui-même, après le départ : ils ne restent que si on les a demandés. */
let told = null, tuned = null; // vidéos pour lesquelles le choix a été redit, et la langue donnée
function keepCaptions() {
  try {
    if (!player || !player.getOptions || !(player.getOptions() || []).includes('captions')) return;
    if (!captions) return dropCaptions();
    if (tuned !== video) { tuned = video; player.setOption('captions', 'track', FRENCH); }
  } catch (e) { /* le lecteur change de vidéo : le prochain signal repassera ici */ }
}
function buttons() {
  const list = [['previous', '', 'previous', () => go(-1)], ['toggle', '', playing ? 'pause' : 'play', toggle], ['next', '', 'next', () => go(1)], ['close', '', 'stop', () => send('close')]];
  list.push(['speed', speed === 1 ? 'Vitesse' : 'Vitesse ' + String(speed).replace('.', ','), '', () => setSpeed(SPEEDS[(SPEEDS.indexOf(speed) + 1) % SPEEDS.length]), speed !== 1]);
  list.push(['captions', 'Sous-titres', '', () => setCaptions(!captions), captions]);
  if (!load.trailer) {
    list.push(['keep', facts.kept ? 'Gardée' : 'Plus tard', '', () => { facts.kept = !facts.kept; send('keep', { video }); }, facts.kept]);
    if (video && video.channelId) list.push(['follow', facts.followed ? 'Suivie' : 'Suivre', '', () => { facts.followed = !facts.followed; send('follow', { id: video.channelId, name: video.channel }); }, facts.followed]);
  }
  list.push(['youtube', 'Dans YouTube', '', () => send('youtube', { id: video.id, at: Math.floor(time()) })]);
  return list;
}
const rest = () => { const q = load.queue.length > 1 ? load.queue.map((v, i) => ({ v, i })) : []; return q.concat(ideas.filter(v => !load.queue.some(x => x.id === v.id)).map(v => ({ v, i: -1 }))); };
function draw() {
  if (!video) return;
  const keys = $('#keys'), list = buttons();
  place = Math.min(place, list.length - 1);
  list.forEach(([id, text, sign, , lit], i) => {
    let k = keys.children[i];
    if (!k || k.dataset.id !== id) { k = el('div'); k.dataset.id = id; keys.children[i] ? keys.children[i].replaceWith(k) : keys.append(k); }
    const look = text + sign; if (k.$look !== look) { k.$look = look; k.replaceChildren(...[sign && icon(sign), text].filter(Boolean)); }
    k.className = 'key' + (sign && !text ? ' icon' : '') + (lit ? ' lit' : '') + (row === 'keys' && i === place ? ' on' : '');
  });
  while (keys.children.length > list.length) keys.lastChild.remove();
  const all = rest(), box = $('#queue'), sign = all.map(x => x.v.id).join();
  if (box.$sign !== sign) { box.$sign = sign; box.replaceChildren(...all.map(({ v }) => { const p = el('div', '', v.length && el('em', '', v.length)); p.style.backgroundImage = `url("${encodeURI(v.image || '')}")`; return el('div', 'item', p, el('b', '', v.title)); })); }
  card = Math.max(0, Math.min(card, all.length - 1));
  [...box.children].forEach((e, i) => { e.className = 'item' + (row === 'queue' && i === card ? ' on' : '') + (all[i].i === load.index ? ' here' : ''); });
  box.style.transform = `translateX(${-Math.max(0, card - 3) * 210}px)`;
  $('#then').textContent = all.length ? (load.queue.length > 1 ? 'Dans la playlist' : 'À suivre') : '';
  ui.classList.toggle('more', row === 'queue');
}
function show(at) { if (at) row = at; ui.classList.add('on'); stay(); draw(); }
function hide() { ui.classList.remove('on'); row = 'keys'; place = 1; draw(); }
function stay() { clearTimeout(hideAt); hideAt = setTimeout(() => { if (playing) hide(); }, 4500); }
function toggle() { if (!player || !player.playVideo) return; playing ? player.pauseVideo() : player.playVideo(); }

let jumpEnd;
function flash(side, what) { const j = $('#jump'); j.replaceChildren(what); j.className = side + ' on'; clearTimeout(jumpEnd); jumpEnd = setTimeout(() => { j.className = side; }, 650); }
/** Les appuis s'ajoutent, puis un seul saut part : chaque saut recharge la vidéo. */
function seek(by) {
  if (!length()) return;
  const from = wanted === null ? time() : wanted, step = Math.abs(from - time()) > 60 ? by * 3 : by;
  wanted = Math.max(0, Math.min(length() - 2, from + step));
  const moved = Math.round(wanted - time()); flash(moved < 0 ? 'left' : 'right', (moved < 0 ? '−' : '+') + (Math.abs(moved) < 60 ? Math.abs(moved) + ' s' : clock(Math.abs(moved))));
  clearTimeout(seekEnd); seekEnd = setTimeout(() => { player.seekTo(wanted, true); setTimeout(() => { wanted = null; }, 400); }, 420);
  bar();
}
function bar() {
  const d = length(), t = wanted === null ? time() : wanted; if (!d) return;
  $('#now').textContent = clock(t); $('#end').textContent = clock(d); $('#done').style.transform = `scaleX(${t / d})`;
  $('#got').style.transform = `scaleX(${player.getVideoLoadedFraction ? player.getVideoLoadedFraction() || 0 : 0})`;
}
setInterval(bar, 500);

function key(name) {
  const on = ui.classList.contains('on');
  if (soonEnd) { if (name === 'ok' || name === 'next' || name === 'play') { sounds.play('ok'); return go(1); } cancelSoon(); }
  if (name === 'toggle') return toggle();
  if (name === 'play') return player && player.playVideo();
  if (name === 'pause') return player && player.pauseVideo();
  if (name === 'next') return go(1);
  if (name === 'previous') return go(-1);
  if (name === 'back' || name === 'forward') return seek(name === 'back' ? -10 : 10);
  if (!on) {
    if (name === 'left' || name === 'right') return seek(name === 'left' ? -10 : 10);
    if (name === 'ok') { flash('mid', icon(playing ? 'pause' : 'play')); return toggle(); }
    sounds.play('open'); return show(name === 'down' && rest().length ? 'queue' : 'keys');
  }
  stay();
  if (name === 'ok') {
    sounds.play('ok');
    if (row === 'keys') buttons()[place][3]();
    else { const x = rest()[card]; if (x) { if (x.i >= 0) load.index = x.i; else { load.queue.splice(load.index + 1, 0, x.v); load.index++; } start(x.v, x.v.part > .94 ? 0 : x.v.at || 0); hide(); } }
    return draw();
  }
  const before = row + place + card;
  if (name === 'down' && row === 'keys' && rest().length) { row = 'queue'; const at = rest().findIndex(x => x.i === load.index); card = at + 1 < rest().length ? at + 1 : 0; }
  else if (name === 'up') { if (row === 'queue') row = 'keys'; else return hide(); }
  else if (name === 'left') row === 'keys' ? place = Math.max(0, place - 1) : card--;
  else if (name === 'right') row === 'keys' ? place++ : card++;
  draw(); sounds.play(before === row + place + card ? 'edge' : 'move');
}

// ---- Ce qu'Android appelle

window.__load = l => { load = l; sounds.level(l.sounds); start(l.queue[l.index || 0], l.at || 0); };
window.__next = (id, r) => { if (!video || video.id !== id) return; facts = { kept: r.kept, followed: r.followed }; ideas = r.items || []; draw(); };
window.__state = () => { const o = out; out = []; return JSON.stringify({ video, at: time(), duration: length(), playing, trailer: !!load.trailer, speed, captions, next: (follower() || {}).title || '', out: o }); };
/** Dans son coin, la vidéo est seule : ni commandes, ni annonce. */
let small = false;
window.__mini = on => { small = on; body.classList.toggle('mini', on); if (on) hide(); settle(); };
function fit() { $('#skin').style.zoom = innerWidth ? innerWidth / 960 : 1; } // l'habillage est dessiné pour 960 points de large
/** La fenêtre change de taille : une fois en place, le lecteur de YouTube est prié de se remesurer. Il gardait parfois l'ancienne taille, et l'image était coupée. */
let settling = 0;
function settle() {
  fit(); clearTimeout(settling); scrollTo(0, 0);
  settling = setTimeout(() => { fit(); const v = $('#video'); v.classList.add('nudge'); requestAnimationFrame(() => requestAnimationFrame(() => v.classList.remove('nudge'))); }, 350);
}
addEventListener('resize', settle); fit();
window.__key = name => { key(name); return __state(); };
// Depuis le téléphone, le Mac ou une IA.
window.__seek = at => { if (!length()) return; clearTimeout(seekEnd); wanted = null; player.seekTo(Math.max(0, Math.min(length() - 2, at)), true); show(); };
window.__speed = v => { setSpeed(v); __say(v === 1 ? 'Vitesse normale.' : 'Vitesse ' + String(v).replace('.', ',') + '.'); draw(); };
window.__captions = on => { setCaptions(on); draw(); };
window.__add = v => { load.queue.push(v); __say('Ajoutée à la suite : ' + v.title); draw(); };
window.__back = () => { if (soonEnd) { cancelSoon(); return false; } if (ui.classList.contains('on') && playing) { hide(); return true; } return false; };

const api = document.createElement('script'); api.src = 'https://www.youtube.com/iframe_api'; api.onerror = () => { if (video) leave('YouTube ne répond pas ici.'); }; document.head.append(api);
