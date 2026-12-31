/* Dedicated screens: each Zappette TV menu has its own on the phone, with choices and a remote made for it.
   Content comes from the TV when Zappette is on its screen, otherwise from the phone itself (alone.js). */
const ROOM_COLOUR = Object.fromEntries([...QUICK, ...MORE].map(([page, , , colour]) => [page, colour]));
const ROOM_NAME = Object.fromEntries([...QUICK, ...MORE].map(([page, name]) => [page, name]));
const ROOM_SIGN = Object.fromEntries([...QUICK, ...MORE].map(([page, , sign]) => [page, sign]));
let room = '', roomSub = null, roomPile = [], roomPad = false, roomDrag = false, roomTurn = 0;
const roomData = {}; // answers kept for the visit: returning to a screen shows it at once

// ---- Coming and going

function openRoom(page) {
  if (!ROOM_NAME[page]) return;
  if (!quickOpen()) { openMenus(); $('quick').classList.remove('enter'); }
  if (room !== page) { room = page; roomEvent = ''; roomDay = 0; roomSub = null; roomPad = false; if ($('rmBody')) $('rmBody').scrollTop = 0; }
  drawQuick(); loadRoom();
}
/** Zappette page the TV is showing, under its menu's name. */
function tvPageNow() { const n = tvNow || {}, now = quickWant || (n.open ? n.player && !n.player.mini ? 'videos' : n.page || '' : ''); return onTvApp() || n.open ? QUICK_OF[now] || now : ''; }
/** A tapped menu opens its screen here. The TV only follows if the TV button is lit. */
function enterMenu(page) {
  const view = VIEW_OF[page];
  if (view) { room = ''; roomSub = null; return show(view); }
  openRoom(page);
}
/** On the now-playing card: opens its full remote, without changing anything on the TV. */
const roomDoor = page => h('button', { class: 'qkDoor', 'aria-label': 'Ouvrir la télécommande ' + ROOM_NAME[page], onclick: () => openRoom(page) }, icon('right'));
function leaveRoom() { room = ''; roomSub = null; roomDrag = false; drawQuick(); }
/** One step back: from the playlist to music, then from music to the menus. */
function roomBack() {
  if (!quickOpen() || !room) return false;
  if (roomSub) { const last = roomPile.pop() || { sub: null, top: 0 }; roomSub = last.sub; drawRoom(); $('rmBody').scrollTop = last.top; } else leaveRoom();
  return true;
}
/** From a search to the chosen album, each screen waits underneath with its position. A new search replaces the previous one. */
function openSub(sub) { if (!roomSub) roomPile = []; if (!(roomSub && roomSub.query && sub.query)) roomPile.push({ sub: roomSub, top: $('rmBody').scrollTop }); roomSub = sub; drawRoom(); $('rmBody').scrollTop = 0; }

// ---- Reading content, on the TV or on this phone

const roomAsked = {}; // what filled each open playlist, search or queue, to know how to reload it

/** Requests [what] and redraws. An answer already there stays on screen while it is renewed. */
async function roomRead(key, what, args = {}, fresh = 60000) {
  roomAsked[key] = [what, args, fresh];
  const old = roomData[key];
  // TV and phone do not necessarily have the same content: switching between them reloads it.
  if (old && (old.busy || old.data && Date.now() - old.at < fresh) && old.live === tvLive()) return;
  const mine = roomData[key] = { data: old && old.data, busy: true, at: Date.now(), live: tvLive() };
  drawRoom();
  let next = {};
  try { next = await within(call('pilotRead', { what, ...args }), roomRead.limit); } catch (e) { next = { error: e.message }; }
  if (roomData[key] !== mine) return;
  roomData[key] = { data: next.need ? null : next.data || mine.data, need: next.need, error: next.error, at: next.data ? Date.now() : 0, live: mine.live };
  drawRoom();
}
roomRead.limit = 40000;
function loadRoom() {
  if (!quickOpen() || !room) return;
  if (roomSub && roomAsked[roomSub.key] && !(roomSub.queue && (queueDraft || queueBusy))) roomRead(roomSub.key, ...roomAsked[roomSub.key]);
  if (room === 'videos') { roomRead('mine', 'videos', {}, 20000); roomRead('ideas', 'videosIdeas', {}, 600000); }
  if (room === 'musique') roomRead('music', 'music', {}, 300000);
  if (room === 'agenda') roomRead('agenda', 'agenda', {}, 120000);
  if (room === 'photos') roomRead('album', 'album', {}, 1200000);
  if (room === 'meteo') roomRead('weather', 'weather', {}, 600000);
}
document.addEventListener('visibilitychange', () => { if (!document.hidden && state && !setup) { tvAsking = 0; readTv(); loadRoom(); } });
/** Command expecting a clear answer: the TV's sentence shows here. */
async function roomDo(what, args = {}, quiet) {
  tvHold(3000);
  try {
    const r = await call('pilotRead', { what, ...args });
    tvHold(500);
    if (r.need) { sheet(...needCard(r.need)); return null; }
    if (r.closed) { toast('Ouvre d’abord Zappette sur la TV.', true); return null; }
    if (!quiet && typeof r.data === 'string') toast(r.data);
    setTimeout(readTv, 900);
    return r;
  } catch (e) { toast(e.message, true); return null; }
}

// ---- Shared frame

function buildRoom(box) {
  const round = (id, label, sign, onclick) => h('button', { id, class: 'round', 'aria-label': label, onclick }, icon(sign));
  const pad = h('div', { class: 'qkPad', role: 'group', 'aria-label': 'Pavé : balaye pour te déplacer, touche pour valider' }, ...['up', 'down', 'left', 'right'].map(d => h('b', { class: d }, icon(d))), h('i', {}, 'OK'));
  touchArea(pad, pad.lastChild, true);
  const key = (name, label, sign, repeat) => bindKey(h('button', { class: 'round', 'data-key': name, 'data-repeat': repeat ? '' : undefined, 'aria-label': label }, icon(sign)));
  box.append(h('div', { id: 'room' },
    h('div', { id: 'rmTop' }, h('div', { id: 'rmFace' },
      h('nav', { id: 'rmStrip', 'aria-label': 'Menus de la TV' }, h('button', { 'aria-label': 'Tous les menus', onclick: openMenus }, icon('apps'))),
      h('div', { id: 'rmHead' }), ...bands)),
    h('div', { id: 'rmBody' }), document.querySelector('#pane-menus > main'),
    h('div', { id: 'rmDock' }, dockGrip(), h('div', { id: 'rmNow' }),
      h('div', { id: 'rmPad' }, pad),
      h('div', { id: 'rmKeys' }, key('BACK', 'Retour sur la TV', 'backtv'), h('button', { id: 'rmPadKey', 'aria-pressed': 'false', onclick: () => { roomPad = !roomPad; drawRoom(); } }, icon('pad'), h('span', {}, 'Pavé')),
        h('div', { class: 'rmVol', role: 'group', 'aria-label': 'Volume' }, key('VOLUME_DOWN', 'Volume moins', 'minus', true), h('span', { id: 'rmVol' }), key('VOLUME_UP', 'Volume plus', 'plus', true)),
        round('rmMic', 'Parler', 'mic', talkOver)))));
  drawMenus();
  foldHead();
  $('qkBack').onclick = () => (menuView ? __back() : roomBack());
}

// ---- The header hides when scrolling down and returns as soon as we scroll up

/** Its movement is tied to the scrolling itself: the browser advances it along with the list, without waiting for this script.
    Here we only decide where it starts, at each change of direction. It slides over the list without resizing it. */
function foldHead() {
  const top = $('rmTop'), room = $('room'), grid = $('grid'), linked = 'ScrollTimeline' in window;
  let list = $('rmBody'), start = 0, was = 0, max = 0, moves = [], settling = false, held = false;
  const part = (p, from, to) => Math.max(0, Math.min(1, (p - from) / (to - from)));
  // What each piece becomes when the header is folded by p, between 0 and 1.
  const PARTS = [[top, p => ({ transform: `translateY(${-p * max}px)` })], [$('rmFace'), p => ({ opacity: 1 - part(p, .45, .9) })], [$('qkName'), p => ({ opacity: 1 - part(p, .3, .6) })], [$('qkRoom'), p => ({ opacity: part(p, .6, .95) })]];
  const steps = [0, .3, .45, .6, .9, .95, 1];
  const at = () => (held || !max ? 0 : Math.max(0, Math.min(1, (list.scrollTop - start) / max)));
  const mark = p => { const on = p > .9; if (top.inert !== on) { top.inert = on; $('quick').classList.toggle('folded', on); } };
  const drop = () => { for (const m of moves) m.cancel(); moves = []; settling = false; };
  /** Attaches the header to the list, folded from [start]. */
  function bind() {
    drop();
    if (held || !max || list === grid) return;
    if (!linked) { for (const [el, f] of PARTS) Object.assign(el.style, f(at())); return; }
    const timeline = new ScrollTimeline({ source: list, axis: 'block' });
    moves = PARTS.map(([el, f]) => el.animate(steps.map(p => ({ offset: p, ...f(p) })), { timeline, rangeStart: start + 'px', rangeEnd: start + max + 'px', fill: 'both' }));
  }
  /** Gently finishes a movement left halfway, once the finger is lifted and the list has stopped. */
  function settle(from, to) {
    drop(); settling = true;
    const all = moves = PARTS.map(([el, f]) => el.animate([f(from), f(to)], { duration: still() ? 0 : 200, easing: 'cubic-bezier(.2, .7, .2, 1)', fill: 'both' }));
    mark(to);
    all[0].onfinish = () => { if (moves !== all) return; settling = false; if (list !== grid) { start = list.scrollTop - to * max; bind(); } };
  }
  new ResizeObserver(() => {
    if (!top.offsetHeight) return;
    // Folded, the full height of the rounding remains: its corners keep their curve.
    const lip = parseFloat(getComputedStyle(top).borderBottomLeftRadius) || 0, folded = list === grid ? top.inert : at();
    max = Math.max(0, top.offsetHeight - lip);
    room.style.setProperty('--head', top.offsetHeight + 'px'); room.style.setProperty('--gone', max + 'px');
    if (list !== grid) { start = list.scrollTop - folded * max; bind(); } else if (folded) settle(1, 1);
  }).observe(top);
  function moved() {
    const now = list.scrollTop, by = now - was;
    if (!by || held) return; // the programme grid also scrolls sideways
    was = now;
    if (settling) { const p = top.inert ? 1 : 0; start = now - by - p * max; bind(); }
    // The direction changed: the travel starts again from here, without the header moving.
    if (by < 0 && now - by > start + max) { start = now - by - max; bind(); } else if (by > 0 && now - by < start) { start = now - by; bind(); } else if (!linked) bind();
    if (now <= 0 && start) { start = 0; bind(); }
    mark(at());
  }
  /** The programme grid has its own frame: it and the header rise together, in a single movement. */
  function gridMoved() {
    const now = grid.scrollTop, by = now - was;
    if (Math.abs(by) < (now < 8 || !top.inert ? 14 : 40)) return;
    was = now;
    const to = by > 0 ? 1 : 0;
    if (to === (top.inert ? 1 : 0)) return;
    settle(1 - to, to); $('view-channels').classList.toggle('risen', !!to);
  }
  for (const body of [$('rmBody'), mainOf('channels')]) {
    body.addEventListener('scroll', () => { if (body === list) moved(); }, { passive: true });
    body.addEventListener('scrollend', () => { if (body !== list || held || settling) return; moved(); const p = at(); if (p > 0 && p < 1) settle(p, p > .5 && list.scrollTop >= max ? 1 : 0); });
  }
  grid.addEventListener('scroll', () => { if (list === grid) gridMoved(); }, { passive: true });
  // While typing in the header, it stays there.
  top.addEventListener('focusin', e => { if (e.target.matches('input')) { held = true; bind(); mark(0); } });
  top.addEventListener('focusout', () => { if (held) { held = false; start = was = list.scrollTop; bind(); } });
  foldHead.open = () => {
    list = menuView === 'channels' && $('view-channels').classList.contains('gridding') ? grid : menuView ? mainOf(menuView) : $('rmBody');
    $('view-channels').classList.remove('risen');
    start = was = list.scrollTop; bind(); mark(0);
  };
}

/** A screen's search field. It keeps what is typed until the screen changes. */
function roomSearch(words, find) {
  const input = h('input', { autocomplete: 'off', autocapitalize: 'off', enterKeyHint: 'search', placeholder: words, 'aria-label': words });
  const go = () => { const text = input.value.trim(); if (text) { input.blur(); find(text); } };
  return h('form', { class: 'rmSearch', onsubmit: e => { e.preventDefault(); go(); } }, icon('search'), input,
    h('button', { type: 'button', class: 'round', 'aria-label': 'Dicter', onclick: async () => { try { const text = await platform('speech'); if (text) { input.value = text; go(); } } catch (e) { toast(e.message, true); } } }, icon('mic')));
}
const roomTitle = (big, small, ...more) => h('div', { class: 'rmTitle' }, h('div', {}, h('h1', {}, big), small && h('p', {}, small)), ...more);
const roomRow = (title, ...items) => items.length > 0 && h('section', { class: 'rmRow' }, h('h2', {}, title), h('div', { class: 'rmLine' }, ...items));
const roomWait = (kind, count) => Array.from({ length: count }, () => h('i', { class: 'wait ' + kind }));

/** What replaces the content when it is missing. Returns null if there is something to show. */
function roomTrouble(d, empty) {
  if (d && d.data) return null;
  if (!d) setTimeout(loadRoom); // nothing has been requested: request it, instead of waiting forever
  if (!d || d.busy) return empty;
  const say = (big, small, label, onclick) => [h('div', { class: 'rmSay' }, quickIcon(ROOM_SIGN[room]), h('b', {}, big), h('p', {}, small), label && h('button', { onclick }, label))];
  if (d.need) return needCard(d.need);
  return say('Rien à montrer', d.error, 'Réessayer', loadRoom);
}

function drawRoom() {
  if (!$('room') || $('rmBody').querySelector('.held')) return;
  const box = $('quick'), list = !menuView && !!(roomSub && roomSub.queue);
  // The queue needs height: the controls shrink while we are there.
  if (list !== !!drawRoom.list) { drawRoom.list = list; if (list && !dockSmall) { drawRoom.lent = true; return dockSize(true, true); } if (!list && drawRoom.lent) { drawRoom.lent = false; return dockSize(false, true); } }
  $('rmDock').classList.toggle('ending', list && !!queueDraft);
  // Two kinds of screens, one frame: those the TV fills (rmBody) and those the app already had (main).
  const own = menuView, at = own ? MENU_OF[own] || '' : room, sub = own ? null : roomSub, key = own || room + (sub ? sub.key : '');
  box.classList.toggle('inRoom', !!(own || room));
  box.classList.toggle('lone', !!own && !at);
  box.classList.toggle('guest', !!own);
  $('rmBody').hidden = $('rmHead').hidden = !!own; mainOf('channels').hidden = !own;
  for (const b of bands) b.hidden = b.dataset.band !== own;
  $('qkBack').setAttribute('aria-label', sub ? 'Revenir à ' + ((roomPile[roomPile.length - 1] || {}).sub || { title: ROOM_NAME[room] }).title : 'Revenir aux menus');
  if (!own && !room) return;
  $('qkRoom').textContent = sub ? sub.title : ROOM_NAME[at];
  if (drawRoom.last !== key) { drawRoom.last = key; foldHead.open(); }
  box.style.setProperty('--c', `var(--${ROOM_COLOUR[at]})`);
  for (const b of $('rmStrip').children) { const on = b.dataset.room === at; if (on && !b.classList.contains('on')) requestAnimationFrame(() => { const strip = $('rmStrip'), r = b.getBoundingClientRect(), s = strip.getBoundingClientRect(); strip.scrollTo({ left: strip.scrollLeft + r.left - s.left - (s.width - r.width) / 2, behavior: still() ? 'auto' : 'smooth' }); }); b.classList.toggle('on', on); b.setAttribute('aria-pressed', String(on)); }
  drawDockKeys(own ? {} : ROOMS[room]);
  if (own) return beamSync();
  const r = ROOMS[room];
  if (room === 'videos' && !roomData.mine) setTimeout(loadRoom);
  refresh($('rmHead'), [room, roomSub && roomSub.key, r.headKey && r.headKey(), tvLive(), tvReady()], () => (roomSub && r.subHead ? r.subHead(roomSub) : r.head()));
  refresh($('rmBody'), [room, roomSub && [roomSub.key, roomSub.at], r.key(), offerKey()], () => (roomSub && r.sub ? r.sub(roomSub) : [tvOffer(), ...r.body()].filter(Boolean)));
  roomBar(); beamSync();
}
/** Bottom of the frame: what is playing, then the keys shared by every screen. */
function drawDockKeys(r) {
  const open = onTvApp() || tvNow && tvNow.open;
  refresh($('rmNow'), [menuView || room, !!open, tvReady(), dockSmall, r.nowKey ? r.nowKey() : 0], () => ((open || r.solo && r.solo()) && r.now ? dockSmall && r.mini ? r.mini() : r.now() : []));
  $('rmDock').classList.toggle('bare', !$('rmNow').children.length);
  $('rmDock').classList.toggle('noTv', !tvReady() && !open); // without a TV, its keys have nothing to control
  $('rmDock').classList.toggle('open', (roomPad || !!r.pad) && (tvReady() || !!open));
  $('rmDock').classList.toggle('tall', !!r.pad);
  $('rmPadKey').hidden = !!r.pad;
  $('rmPadKey').setAttribute('aria-pressed', String(roomPad));
  $('rmVol').textContent = volumeWord(state.tv);
}

// ---- Playback slider, for video and music

const musicAt = () => { const m = tvNow.music; return Math.min(m.duration, m.progress + (m.playing ? Date.now() - tvSeen : 0)) / 1000; };
function roomSeek(length, send) {
  return h('div', { class: 'rmSeek' }, h('small', { id: 'rmAt' }), h('input', { type: 'range', id: 'rmBar', min: 0, max: Math.max(1, Math.round(length)), step: 1, 'aria-label': 'Position de lecture',
    oninput: e => { roomDrag = true; roomBar(+e.target.value); }, onchange: e => { roomDrag = false; send(+e.target.value); } }), h('small', {}, tvClock(length)));
}
/** Small version: the title, two keys and a moving line. Tapping the title reopens everything. */
const miniTitle = (image, big, small, ...more) => h('div', { class: 'rmPlaying' }, h('button', { class: 'rmOpen', 'aria-label': 'Agrandir les commandes', onclick: () => dockSize(false) }, h('i', {}, photo(image), quickIcon(ROOM_SIGN[room])), h('span', {}, h('b', {}, big), h('small', {}, small))), ...more);
const miniBar = length => length > 0 && h('div', { class: 'rmThin', 'data-length': Math.round(length) }, h('i'));
function roomBar(at) {
  const thin = document.querySelector('.rmThin');
  if (thin && tvNow) thin.firstChild.style.transform = `scaleX(${Math.min(1, (tvNow.player && room === 'videos' ? tvAt() : tvNow.music ? musicAt() : 0) / thin.dataset.length)})`;
  const bar = $('rmBar'); if (!bar || !tvNow) return;
  const now = at !== undefined ? at : roomDrag ? +bar.value : tvNow.player && room === 'videos' ? tvAt() : tvNow.music ? musicAt() : 0;
  if (at === undefined && !roomDrag) bar.value = now;
  bar.style.setProperty('--at', now / bar.max * 100 + '%');
  $('rmAt').textContent = tvClock(now);
}
setInterval(() => { if (room && quickOpen() && !document.hidden) roomBar(); }, 1000);
const nowKey = (label, sign, onclick, cls = '', on) => h('button', { class: 'round ' + cls, 'aria-label': label, 'aria-pressed': on === undefined ? undefined : String(!!on), onclick: e => { pop(e.currentTarget); onclick(); } }, typeof sign === 'string' && $('i-' + sign) ? icon(sign) : sign);
const nowTitle = (image, big, small, ...more) => h('div', { class: 'rmPlaying' }, h('i', {}, photo(image), quickIcon(ROOM_SIGN[room])), h('div', {}, h('b', {}, big), h('span', {}, small)), ...more);

// ---- YouTube

/** On the TV if Zappette is there; here if the TV is off; otherwise the person chooses. */
const videoOnTv = (v, more = {}) => pilot({ do: 'video', video: v, ...more });
const playVideo = v => (tvLive() || beaming ? videoOnTv(v) : tvReady() ? videoSheet(v) : videoHere(v));
function playList(s) {
  const items = ((roomData[s.key] || {}).data || {}).items || [], here = () => items.length && videoHere(items[0], items.slice(1));
  if (tvLive() || beaming) return pilot({ do: 'video', list: s.id });
  if (!tvReady()) return here();
  sheet(h('h2', {}, s.title), h('button', { class: 'rmChoice', onclick: here }, icon('go'), 'Tout lire sur ce téléphone'), h('button', { class: 'rmChoice', onclick: () => { closeSheet(); pilot({ do: 'video', list: s.id }); } }, icon('tv'), 'Tout lire sur la TV'));
}
function videoSheet(v) {
  const line = (sign, label, onclick) => h('button', { class: 'rmChoice', onclick: () => { closeSheet(); onclick(); } }, icon(sign), label);
  const lists = (roomData.mine && roomData.mine.data || {}).lists || [];
  sheet(h('h2', {}, v.title), h('p', { class: 'hint' }, [v.channel, v.info, v.length].filter(Boolean).join(', ')),
    v.at > 10 && !(v.part > .95) && h('p', { class: 'hint' }, 'Reprend à ' + tvClock(v.at) + '.'),
    ...[line('remote', 'Lire sur ce téléphone', () => videoHere(v)), (tvLive() || tvReady()) && line('tv', 'Lire sur la TV', () => videoOnTv(v))].sort(() => (tvLive() ? -1 : 0)),
    tvLive() && line('plus', 'Ajouter à la suite', () => videoOnTv(v, { add: true })),
    ...lists.filter(l => l.own).slice(0, 5).map(l => line((l.ids || []).includes(v.id) ? 'seen' : 'keep', l.name, async () => { if (await roomDo('videoKeep', { video: v, list: l.id })) { delete roomData.mine; loadRoom(); } })),
    v.channelId && line('bell', 'Suivre ' + (v.channel || 'la chaîne'), async () => { if (await roomDo('videoFollow', { id: v.channelId, name: v.channel })) { delete roomData.mine; delete roomData.ideas; loadRoom(); } }));
}
function videoCard(v, wide) {
  return h('div', { class: wide ? 'rmVid flat' : 'rmVid' },
    h('button', { class: 'rmThumb', 'aria-label': 'Lire « ' + v.title + ' »', onclick: () => playVideo(v) }, photo(v.image), v.length && h('em', {}, v.length), v.part > 0 && h('u', { style: `--at:${v.part * 100}%` })),
    h('button', { class: 'rmAbout', onclick: () => playVideo(v) }, h('b', {}, v.title), h('span', {}, [v.channel, wide && v.info].filter(Boolean).join(', '))),
    h('button', { class: 'round', 'aria-label': 'Autres choix pour « ' + v.title + ' »', onclick: () => videoSheet(v) }, icon('more')));
}
const roomVideos = {
  pad: false,
  head: () => [roomTitle('YouTube', tvLive() ? 'Choisis ici, ça se lance sur la TV' : tvReady() ? 'Sur ce téléphone ou sur la TV' : 'Sur ce téléphone'), roomSearch('Chercher une vidéo', findRoomVideos)],
  key: () => [roomData.mine, roomData.ideas, roomSub && roomData[roomSub.key]],
  body() {
    const mine = roomData.mine, ideas = roomData.ideas;
    const trouble = roomTrouble(ideas && ideas.data || !mine || !mine.data ? ideas : mine, [...roomWait('vid', 4)]);
    if (trouble) return trouble;
    const m = mine && mine.data || {}, rows = ideas && ideas.data && ideas.data.rows || [];
    return [roomRow('Reprendre', ...(m.resume || []).map(v => videoCard(v))), ...rows.slice(0, 2).map(r => roomRow(r.title, ...r.items.slice(0, 14).map(v => videoCard(v)))),
      roomRow('Playlists', ...(m.lists || []).filter(l => l.count).map(l => h('button', { class: 'rmList', onclick: () => { openSub({ key: 'list:' + l.id, id: l.id, title: l.name, count: l.count }); roomRead('list:' + l.id, 'videosList', { id: l.id }); } }, h('i', {}, photo(l.image)), h('b', {}, l.name), h('span', {}, l.count + (l.count > 1 ? ' vidéos' : ' vidéo'))))),
      ...rows.slice(2).map(r => roomRow(r.title, ...r.items.slice(0, 14).map(v => videoCard(v)))), !rows.length && ideas && ideas.busy && h('div', { class: 'rmLine' }, ...roomWait('vid', 3)),
      !rows.length && !(ideas && ideas.busy) && !(m.resume || []).length && h('div', { class: 'rmSay' }, quickIcon('videos'), h('b', {}, 'Lance une première vidéo'), h('p', {}, 'Cherche-la ici. Tes reprises et des propositions arriveront ensuite.'))];
  },
  subHead: s => [roomTitle(s.title, s.count ? s.count + ' vidéos' : s.query ? 'Résultats de YouTube' : '', s.id && h('button', { class: 'rmPlay', 'aria-label': 'Tout lire', onclick: () => playList(s) }, icon('go'))), s.query && roomSearch('Autre recherche', findRoomVideos)],
  sub(s) {
    const d = roomData[s.key], items = d && d.data && (d.data.items || d.data);
    return roomTrouble(d, roomWait('line', 6)) || (items.length ? items.map(v => videoCard(v, true)) : [h('p', { class: 'hint' }, 'Aucune vidéo trouvée.')]);
  },
  nowKey: () => { const p = tvNow && tvNow.player; return p && [p.id, p.title, p.playing, p.speed, p.duration, p.captions, p.mini]; },
  now() {
    const p = tvNow && tvNow.player; if (!p) return [];
    const speeds = [1, 1.25, 1.5, 2, .75], jump = by => { p.at = Math.max(0, tvAt() + by); tvSeen = Date.now(); roomBar(); pilot({ do: 'key', key: by < 0 ? 'back' : 'forward' }, true); };
    return [nowTitle(p.image, p.title || 'Vidéo', p.channel || 'YouTube', p.mini !== undefined && nowKey(p.mini ? 'Vidéo en grand sur la TV' : 'Vidéo dans un coin de la TV', p.mini ? 'full' : 'small', () => { const was = p.mini; p.mini = !was; drawRoom(); pilot({ do: was ? 'wide' : 'small' }, true); }), nowKey('Continuer sur ce téléphone', 'remote', videoToPhone), nowKey('Fermer la vidéo', 'stop', () => pilot({ do: 'stop' }, true))),
      p.duration > 0 && roomSeek(p.duration, at => { p.at = at; tvSeen = Date.now(); pilot({ do: 'seek', at }, true); }),
      h('div', { class: 'rmRowKeys' }, h('button', { class: 'round text', 'aria-label': 'Vitesse de lecture', onclick: () => { p.speed = speeds[(speeds.indexOf(p.speed) + 1) % speeds.length]; drawRoom(); pilot({ do: 'speed', value: p.speed }, true); } }, '×' + String(p.speed || 1).replace('.', ',')),
        nowKey('Reculer de 10 secondes', 'rew', () => jump(-10)), nowKey(p.playing ? 'Pause' : 'Lecture', p.playing ? 'pause' : 'go', () => { p.at = tvAt(); tvSeen = Date.now(); p.playing = !p.playing; drawRoom(); pilot({ do: 'key', key: p.playing ? 'play' : 'pause' }, true); }, 'big'),
        nowKey('Avancer de 10 secondes', 'fwd', () => jump(10)), nowKey('Vidéo suivante', 'next', () => pilot({ do: 'key', key: 'next' }, true)),
        h('button', { class: 'round text', 'aria-label': 'Sous-titres', 'aria-pressed': String(!!p.captions), onclick: () => { p.captions = !p.captions; drawRoom(); pilot({ do: 'captions', on: p.captions }, true); } }, 'ST'))];
  },
  mini() {
    const p = tvNow && tvNow.player; if (!p) return [];
    return [miniTitle(p.image, p.title || 'Vidéo', p.channel || 'YouTube', nowKey(p.playing ? 'Pause' : 'Lecture', p.playing ? 'pause' : 'go', () => { p.at = tvAt(); tvSeen = Date.now(); p.playing = !p.playing; drawRoom(); pilot({ do: 'key', key: p.playing ? 'play' : 'pause' }, true); }, 'big'), nowKey('Avancer de 10 secondes', 'fwd', () => { p.at = Math.max(0, tvAt() + 10); tvSeen = Date.now(); roomBar(); pilot({ do: 'key', key: 'forward' }, true); })), miniBar(p.duration)];
  },
};
function findRoomVideos(query) { const key = 'find:' + query; openSub({ key, query, title: query }); roomRead(key, 'videosSearch', { query }, 600000); }

// ---- Music

async function playSound(what, name) {
  const r = await roomDo('musicPlay', { ...what, name }, true);
  if (r && r.here && r.data && r.data.opening) return platform('spotify', { uri: what.context || (what.uris || [])[0] || '' }).then(() => toast('Spotify s’ouvre sur ce téléphone.'), e => toast(e.message, true));
  if (r) toast(r.data && r.data.opening ? 'Spotify s’ouvre sur la TV pour lancer « ' + name + ' ».' : '« ' + name + ' » démarre' + (r.data && r.data.name ? ' sur ' + r.data.name : '') + '.');
}
const soundCard = c => h('button', { class: 'rmSound' + (c.kind === 'artist' ? ' artist' : ''), onclick: () => openSound(c) }, h('i', {}, photo(c.image), quickIcon('musique')), h('b', {}, c.title), h('span', {}, c.detail));
function openSound(c) {
  if (c.kind === 'artist') return playSound({ context: c.uri }, c.title);
  openSub({ key: 'sound:' + c.uri, card: c, title: c.title }); roomRead('sound:' + c.uri, 'musicTracks', { uri: c.uri }, 600000);
}
/** The TV can handle the queue since its version 1.9, and so can the phone. */
const hasQueue = () => !!(tvNow && (tvNow.glow || tvNow.here) && tvNow.music && tvNow.music.source === 'spotify');
async function addSound(t, e) {
  pop(e.currentTarget);
  if (await roomDo('musicAdd', { uri: t.uri, name: t.title })) delete roomData.queue;
}
const trackLine = (t, play, i) => h('div', { class: 'rmTune' }, trackFace(t, play, i), hasQueue() && h('button', { class: 'round', 'aria-label': 'Ajouter « ' + t.title + ' » à la suite', onclick: e => addSound(t, e) }, icon('plus')));
const trackFace = (t, play, i) => h('button', { class: 'rmTrack' + (tvNow && tvNow.music && tvNow.music.title === t.title ? ' on' : ''), onclick: play }, i !== undefined && !t.tiny ? h('small', {}, i + 1) : h('i', {}, photo(t.tiny || t.image)), h('div', {}, h('b', {}, t.title), h('span', {}, t.detail)), h('small', {}, t.duration ? tvClock(t.duration / 1000) : ''));
const LIKED = { uri: 'spotify:collection:tracks', kind: 'playlist', title: 'Titres likés', detail: 'Tes coups de cœur', image: '' };
async function soundPlaces() {
  const r = await roomDo('musicDevices'); if (!r) return;
  sheet(h('h2', {}, 'Où écouter ?'), !r.data.length && h('p', { class: 'hint' }, 'Aucun appareil Spotify n’est allumé.'), ...r.data.map(d => h('button', { class: 'rmChoice' + (d.active ? ' on' : ''), onclick: () => { closeSheet(); roomDo('musicMove', { id: d.id, name: d.name }).then(x => x && toast('La musique passe sur ' + d.name + '.')); } }, icon(d.type === 'TV' ? 'tv' : 'radio'), d.name)));
}
// ---- Up next

/* Two stages: see the queue, where tapping a track jumps to it, and edit it. Changes are made on a draft nothing else touches, and are sent all at once. */
let queueDraft = null, queueBusy = false, queueUndo = null, queueAsk = 0;
const queueRows = new Map(); // a row keeps its element: the list moves without being redrawn
const openQueue = () => { if (!(roomSub && roomSub.queue)) openSub({ key: 'queue', queue: true, title: 'À suivre' }); if (!queueDraft) roomRead('queue', 'musicQueue', {}, 4000); };
/** Numbers repeats: the same track twice is two rows. */
const queueNamed = items => { const n = {}; return items.map(t => ({ ...t, k: t.uri + '#' + (n[t.uri] = (n[t.uri] || 0) + 1) })); };
/** The queue to show. Music moves on between two readings: past tracks leave by themselves. */
function queueNow() {
  const d = roomData.queue, m = tvNow && tvNow.music, q = d && d.data; if (!q) return null;
  if (!q.named) { q.items = queueNamed(q.items); q.named = true; }
  if (m && q.track && m.title !== q.track.title) {
    const at = q.items.slice(0, 5).findIndex(t => t.title === m.title);
    if (at >= 0) { q.track = q.items[at]; q.items = q.items.slice(at + 1); }
    // An unknown track: perhaps something else entirely is playing. Read again, without insisting.
    if (!queueDraft && !queueBusy && Date.now() - queueAsk > 5000 && Date.now() - d.at > 2500) { queueAsk = Date.now(); setTimeout(() => roomSub && roomSub.queue && roomRead('queue', 'musicQueue', {}, 0), 300); }
  }
  if (queueDraft && !roomDrag && q.track && queueDraft.current !== q.track.uri) {
    queueDraft.current = q.track.uri;
    const at = queueDraft.items.slice(0, 5).findIndex(t => t.uri === q.track.uri); if (at >= 0) queueDraft.items = queueDraft.items.slice(at + 1);
  }
  return q;
}
const queueKeys = () => { const d = roomData.queue, q = queueNow(); return [!!queueDraft, queueBusy, queueUndo && queueUndo.t.k, q ? [q.track && q.track.uri, q.more, q.shuffle, (queueDraft || q).items.map(t => t.k).join()] : [d && d.busy, d && d.error, d && d.need]]; };
function queueEdit() { const q = queueNow(); if (!q || !q.items.length) return; queueDraft = { id: q.id, current: q.track && q.track.uri, items: [...q.items], was: q.items.map(t => t.k).join() }; queueUndo = null; drawRoom(); }
function queueCancel() { queueDraft = queueUndo = null; drawRoom(); roomRead('queue', 'musicQueue', {}, 4000); }
/** A single send, at the end: music is only cut once, briefly. */
async function queueDone() {
  const f = queueDraft; if (!f || queueBusy) return;
  if (f.items.map(t => t.k).join() === f.was) return queueCancel();
  queueBusy = true; queueUndo = null; drawRoom();
  const kept = new Set(f.items.map(t => t.k)), removed = f.was.split(',').filter(k => !kept.has(k)).map(k => k.split('#')[0]);
  const ok = await roomDo('musicOrder', { uris: f.items.map(t => t.uri), id: f.id, removed }, true);
  queueBusy = false;
  if (ok) { queueDraft = null; queueKeep(f.items); toast('La suite est à jour.'); }
  drawRoom();
}
/** Keeps what was just decided: Spotify takes a few seconds to say it in turn. */
function queueKeep(items, track) { const q = roomData.queue.data; roomData.queue = { ...roomData.queue, busy: false, at: Date.now() + 4000, data: { ...q, track: track || q.track, items } }; queueAsk = Date.now() + 4000; }
function queueDrop(t, line) {
  const at = queueDraft.items.findIndex(x => x.k === t.k); if (at < 0) return;
  buzz('key'); queueUndo = { t, at };
  queueDraft.items = queueDraft.items.filter(x => x.k !== t.k);
  const go = () => drawRoom();
  if (line && line.animate && !matchMedia('(prefers-reduced-motion: reduce)').matches) line.animate({ opacity: [1, 0], height: [line.offsetHeight + 'px', '0px'], minHeight: ['0px', '0px'] }, { duration: 150, easing: 'ease-out' }).finished.then(go, go); else go();
}
function queueBack() { const u = queueUndo; if (!u || !queueDraft) return; queueUndo = null; queueDraft.items.splice(Math.min(u.at, queueDraft.items.length), 0, u.t); drawRoom(); }
async function queueJump(t) {
  if (queueBusy) return;
  const q = queueNow(), at = q.items.findIndex(x => x.k === t.k); if (at < 0) return;
  const rest = q.items.slice(at), before = roomData.queue; queueBusy = true;
  queueKeep(rest.slice(1), t); $('rmBody').scrollTop = 0; drawRoom();
  const ok = await roomDo('musicOrder', { uris: rest.map(x => x.uri), id: q.id, removed: q.items.slice(0, at).map(x => x.uri), jump: true }, true);
  queueBusy = false; if (ok) toast('« ' + t.title + ' » démarre.'); else roomData.queue = before;
  drawRoom();
}
/** Grabs a row by its handle: it follows the finger, the others move aside. [edges] returns the top and bottom where [body] scrolls by itself; [done] receives start and end. */
function grabLine(e, body, edges, done) {
  const grip = e.currentTarget, line = grip.closest('.rmTune'), list = [...line.parentNode.querySelectorAll('.rmTune.next')], from = list.indexOf(line);
  if (from < 0 || e.button) return;
  e.preventDefault(); grip.setPointerCapture(e.pointerId);
  const tall = line.offsetHeight + 4, y0 = e.clientY, top0 = body.scrollTop;
  let to = from, y = y0, turn = 0;
  roomDrag = true; line.classList.add('held'); buzz('key');
  const lay = () => {
    const by = y - y0 + body.scrollTop - top0;
    line.style.transform = `translateY(${by}px) scale(1.03)`;
    const at = Math.max(0, Math.min(list.length - 1, from + Math.round(by / tall)));
    if (at !== to) { to = at; buzz('key'); list.forEach((x, i) => { if (x !== line) x.style.transform = i > from && i <= to ? `translateY(${-tall}px)` : i < from && i >= to ? `translateY(${tall}px)` : ''; }); }
  };
  // Near an edge, the list scrolls by itself.
  const roll = () => { const [high, low] = edges(), v = y < high + 26 ? -5 : y > low - 26 ? 5 : 0; if (v) { body.scrollTop += v; lay(); } turn = requestAnimationFrame(roll); };
  const move = x => { y = x.clientY; lay(); };
  const end = x => {
    cancelAnimationFrame(turn); grip.removeEventListener('pointermove', move); grip.removeEventListener('pointerup', end); grip.removeEventListener('pointercancel', end);
    // Rows are already in the right place on screen: the order changes underneath without a jump, then the dropped row settles.
    const seen = line.getBoundingClientRect().top;
    roomDrag = false; list.forEach(l => { l.style.transition = 'none'; l.style.transform = ''; }); line.classList.remove('held');
    if (x.type !== 'pointercancel' && to !== from) done(from, to);
    const gap = seen - line.getBoundingClientRect().top;
    list.forEach(l => { l.style.transition = ''; });
    if (gap && line.isConnected && line.animate) line.animate({ transform: [`translateY(${gap}px)`, 'none'] }, { duration: 170, easing: 'cubic-bezier(.2, .8, .3, 1)' });
  };
  grip.addEventListener('pointermove', move); grip.addEventListener('pointerup', end); grip.addEventListener('pointercancel', end);
  turn = requestAnimationFrame(roll);
}
const queueGrab = e => grabLine(e, $('rmBody'), () => [$('rmTop').getBoundingClientRect().bottom, $('rmDock').getBoundingClientRect().top], (from, to) => { const l = queueDraft.items; l.splice(to, 0, ...l.splice(from, 1)); queueUndo = null; drawRoom(); });
function queueStep(e, t) {
  const by = { ArrowUp: -1, ArrowDown: 1 }[e.key], l = queueDraft.items, at = l.findIndex(x => x.k === t.k);
  if (!by || at + by < 0 || at + by >= l.length) return;
  e.preventDefault(); l.splice(at + by, 0, ...l.splice(at, 1)); drawRoom();
  queueRows.get(t.k).querySelector('.rmGrip').focus();
}
function queueRow(t) {
  let line = queueRows.get(t.k);
  if (!line) {
    line = h('div', { class: 'rmTune next' }, h('button', { class: 'rmTrack', onclick: () => { if (!queueDraft) queueJump(t); } }, h('i', {}, photo(t.tiny || t.image)), h('div', {}, h('b', {}, t.title), h('span', {}, t.detail)), h('small', {}, t.duration ? tvClock(t.duration / 1000) : '')),
      h('button', { class: 'round out', 'aria-label': 'Retirer « ' + t.title + ' »', onclick: () => queueDrop(t, line) }, icon('minus')), h('button', { class: 'rmGrip', 'aria-label': 'Déplacer « ' + t.title + ' »', onpointerdown: queueGrab, onkeydown: e => queueStep(e, t) }, icon('grip')));
    queueRows.set(t.k, line);
  }
  return line;
}
function queueList() {
  const q = queueNow(), trouble = roomTrouble(roomData.queue, roomWait('line', 7));
  if (trouble) return trouble;
  const items = (queueDraft || q).items, keep = new Set(items.map(t => t.k));
  for (const k of queueRows.keys()) if (!keep.has(k)) queueRows.delete(k);
  const edit = !!queueDraft;
  return [edit && h('p', { class: 'rmWord' }, q.shuffle ? 'La lecture aléatoire s’arrêtera pour garder ton ordre. Ta playlist Spotify ne change pas.' : 'Ta playlist Spotify ne change pas, seulement ce qui suit.'),
    !items.length && h('div', { class: 'rmSay' }, icon('queue'), h('b', {}, 'Rien ne suit'), h('p', {}, edit ? 'Garde au moins un titre, ou annule.' : 'Touche le plus à côté d’un titre pour l’ajouter ici.')),
    h('div', { class: 'rmQueue' + (edit ? ' edit' : '') }, ...items.map(queueRow)),
    q.more > 0 && h('p', { class: 'rmWord' }, 'Et ' + q.more + (q.more > 1 ? ' autres titres ensuite' : ' autre titre ensuite') + (q.shuffle && !edit ? ', au hasard.' : '.'))];
}
/** At the bottom while editing, in place of the playback keys: always under the thumb, even when the list scrolls. */
const queueEditing = () => !!(queueDraft && roomSub && roomSub.queue);
const queueBar = () => [queueUndo && h('div', { class: 'rmUndo', role: 'status' }, h('span', {}, '« ' + queueUndo.t.title + ' » retiré'), h('button', { onclick: queueBack }, 'Rétablir')),
  h('div', { class: 'rmEnd' }, h('button', { disabled: queueBusy || undefined, onclick: queueCancel }, 'Annuler'), h('button', { class: 'full', disabled: queueBusy || !queueDraft.items.length || undefined, onclick: queueDone }, queueBusy ? 'J’envoie…' : 'Terminé'))].filter(Boolean);
const queueHead = () => { const q = queueNow(), some = q && q.items.length > 0; return [h('div', { class: 'rmTitle' }, h('div', {}, h('h1', {}, queueDraft ? 'Modifier' : 'À suivre'), h('p', {}, queueDraft ? 'Glisse une poignée, ou retire un titre' : 'Touche un titre pour y aller')),
  !queueDraft && some && h('button', { class: 'rmWordKey full', onclick: queueEdit }, 'Modifier'))]; };

/** What the TV shows behind the music. The TV remembers the choice. */
const FONDS = [['disc', 'Platine', 'Le disque tourne'], ['clip', 'Clip vidéo', 'Muet, calé sur le titre']];
/** The animations the TV can draw, in the same order as there. An older TV only knows the five in FIRST. */
const DRAWN = [['spectre', 'Spectre', 'Rétro'], ['onde', 'Onde', 'Rétro'], ['miroir', 'Miroir', 'Rétro'], ['sillons', 'Sillons', 'Rétro'], ['aiguilles', 'Vumètres', 'Rétro'], ['route', 'Route', 'Rétro'], ['pixels', 'Pixels', 'Rétro'], ['arcade', 'Néons', 'Rétro'], ['soleil', 'Soleil', 'Ciel'], ['etoiles', 'Hyperespace', 'Ciel'], ['galaxie', 'Galaxie', 'Ciel'], ['trounoir', 'Trou noir', 'Ciel'], ['aurore', 'Aurore', 'Ciel'], ['planete', 'Planète', 'Ciel'], ['lanternes', 'Lanternes', 'Ciel'], ['feuartifice', 'Feux d’artifice', 'Ciel'], ['ocean', 'Océan', 'Nature'], ['feu', 'Feu', 'Nature'], ['pluie', 'Gouttes', 'Nature'], ['lucioles', 'Lucioles', 'Nature'], ['montagnes', 'Montagnes', 'Nature'], ['fleur', 'Fleur', 'Nature'], ['tunnel', 'Tunnel', 'Formes'], ['kaleido', 'Kaléidoscope', 'Formes'], ['mosaique', 'Ruche', 'Formes'], ['spirale', 'Spirale', 'Formes'], ['rubans', 'Rubans', 'Formes'], ['ville', 'Ville', 'Formes'], ['nebuleuse', 'Nébuleuse', 'Calme'], ['bulles', 'Lave', 'Calme'], ['encre', 'Encre', 'Calme'], ['soie', 'Soie', 'Calme']];
const FIRST = ['spectre', 'onde', 'tunnel', 'soleil', 'nebuleuse'];
let fondTab = '';
const FOND_AUTO = ['auto', 'Automatique', 'Change à chaque titre, aux couleurs de la pochette'];
function sceneSheet() {
  if (!tvNow || tvNow.scene === undefined) return toast('Mets d’abord Zappette à jour sur la TV.', true);
  const pick = async (id, name) => {
    closeSheet(); tvNow.scene = id;
    if ((await pilot({ do: 'scene', value: id }, true)).ok) toast(name + ' sur la TV.');
  };
  const newer = !!tvNow.glow, ly = tvNow.lyrics || {}, drawn = tvNow.scene !== 'disc' && tvNow.scene !== 'clip', sung = tvNow.scene !== 'disc';
  const word = { yes: 'Calées sur le titre en cours', no: 'Pas trouvées pour ce titre', instrumental: 'Ce titre est instrumental', wait: 'Je les cherche…', lost: 'La source ne répond pas', radio: 'Pas de paroles pour la radio' };
  const lag = h('b', {}, ''), show = () => { lag.textContent = ly.lag ? (ly.lag > 0 ? '+' : '−') + (Math.abs(ly.lag) / 1000).toLocaleString('fr-FR') + ' s' : 'Calées'; }; show();
  const shift = by => { ly.lag = Math.max(-5000, Math.min(5000, (ly.lag || 0) + by)); show(); pilot({ do: 'lyrics', lag: ly.lag }, true); };
  const lines = h('button', { class: 'rmSwitch', role: 'switch', 'aria-checked': String(!!ly.on), onclick: e => { ly.on = !ly.on; e.currentTarget.setAttribute('aria-checked', String(ly.on)); nudge.hidden = !ly.on; pilot({ do: 'lyrics', on: ly.on }, true); } }, h('span', {}, h('b', {}, 'Paroles à l’écran'), h('small', {}, sung && ly.on && word[ly.found] || 'En grand, au fil de la chanson')));
  const nudge = h('div', { class: 'rmNudge', hidden: !ly.on }, h('button', { class: 'round', 'aria-label': 'Paroles plus tard', onclick: () => shift(-250) }, icon('minus')), h('span', {}, lag, h('small', {}, 'Avance des paroles')), h('button', { class: 'round', 'aria-label': 'Paroles plus tôt', onclick: () => shift(250) }, icon('plus')));
  const kept = tvNow.kept, auto = kept && kept.length > 1 ? kept.slice(-4) : ['spectre', 'tunnel', 'soleil', 'nebuleuse'];
  const more = newer && [h('button', { class: 'fondAuto', 'aria-pressed': String(tvNow.scene === 'auto'), onclick: () => pick('auto', 'Animation automatique') }, h('i', {}, ...auto.map(x => h('img', { alt: '', src: 'fonds/' + x + '.jpg' }))), h('b', {}, FOND_AUTO[1]), h('small', {}, kept && kept.length > 1 ? 'Fait tourner tes favorites, aux couleurs de la pochette' : FOND_AUTO[2]))];
  const after = newer && [lines, nudge, tvNow.house && h('button', { class: 'rmChoice' + (tvNow.glow.id ? ' on' : ''), onclick: glowSheet }, icon('bulb'), h('span', {}, h('b', {}, tvNow.glow.id ? tvNow.glow.name || 'Une lampe suit' : 'Des lampes suivent les couleurs'), h('small', {}, tvNow.glow.mute ? tvNow.glow.mute > 1 ? tvNow.glow.mute + ' lampes ne répondent pas' : 'Une lampe ne répond pas' : tvNow.glow.ms >= 0 && tvNow.glow.id ? 'Réponse en ' + tvNow.glow.ms + ' millièmes de seconde' : 'Doucement, quand une animation est à l’écran')))];
  sheet(h('h2', {}, 'Derrière la musique'), h('p', { class: 'hint' }, tvNow.sound === 'guess' ? 'L’animation invente son mouvement. Pour suivre le vrai son : sur la TV, touche « Choisir le fond » puis « Suivre le vrai son ».' : 'Touche une image, la TV la montre en grand.'),
    ...(more || []), h('div', { class: 'fonds' }, ...FONDS.map(([id, name, small]) => h('button', { 'aria-pressed': String(tvNow.scene === id), onclick: () => pick(id, name) }, id === 'clip' ? h('i', {}, photo(tvNow.music && tvNow.music.image), icon('film')) : h('i', {}, h('img', { alt: '', src: 'fonds/' + id + '.jpg' })), h('b', {}, name), h('small', {}, small)))),
    ...(after || []), h('h3', { class: 'fondsTitle' }, 'Animations'), fondShelf(pick));
}
/** The library: one family at a time, and a heart to keep. "Automatic" rotates the favourites as soon as there are two. */
function fondShelf(pick) {
  const box = h('div', { class: 'fondShelf' }), kept = () => tvNow.kept || [];
  const keep = async (id, name) => {
    const on = !kept().includes(id), was = kept();
    tvNow.kept = on ? [...was, id] : was.filter(x => x !== id); draw();
    if (!(await pilot({ do: 'sceneKeep', value: id, on }, true)).ok) { tvNow.kept = was; draw(); }
  };
  const draw = () => {
    if (!tvNow.kept) return box.replaceChildren(h('div', { class: 'fonds' }, ...DRAWN.filter(x => FIRST.includes(x[0])).map(card)), h('p', { class: 'hint' }, `Mets Zappette à jour sur la TV pour avoir les ${DRAWN.length} animations.`));
    const names = [...kept().length ? ['Favorites'] : [], 'Toutes', ...new Set(DRAWN.map(x => x[2]))]; if (!names.includes(fondTab)) fondTab = 'Toutes';
    const row = box.querySelector('.chips'), at = row ? row.scrollLeft : 0;
    box.replaceChildren(h('div', { class: 'chips' }, ...names.map(n => h('button', { class: 'chip', 'aria-pressed': String(n === fondTab), onclick: () => { fondTab = n; draw(); } }, n))),
      h('div', { class: 'fonds' }, ...DRAWN.filter(x => fondTab === 'Toutes' || (fondTab === 'Favorites' ? kept().includes(x[0]) : x[2] === fondTab)).map(card)));
    box.querySelector('.chips').scrollLeft = at;
  };
  const card = ([id, name]) => h('div', { class: 'fondCard' }, h('button', { 'aria-pressed': String(tvNow.scene === id), onclick: () => pick(id, name) }, h('i', {}, h('img', { alt: '', loading: 'lazy', src: 'fonds/' + id + '.jpg' })), h('b', {}, name)),
    tvNow.kept && h('button', { class: 'fondKeep', 'aria-pressed': String(kept().includes(id)), 'aria-label': (kept().includes(id) ? 'Retirer des favorites : ' : 'Garder en favorite : ') + name, onclick: () => keep(id, name) }, icon('heart')));
  draw(); return box;
}
/** As many lamps as you like. An older TV only follows one. */
async function glowSheet() {
  const r = await roomDo('glowLamps', {}, true); if (!r) return;
  const many = !!tvNow.glow.ids, rooms = [...new Set(r.data.map(l => l.room))], box = h('div', { class: 'glowPick' });
  let ids = (tvNow.glow.ids || [tvNow.glow.id]).filter(id => r.data.some(l => l.id === id)), wait = 0;
  const send = () => { pilot(many ? { do: 'glow', ids } : { do: 'glow', id: ids[0] || '' }, true); Object.assign(tvNow.glow, { id: ids[0] || '', ms: -1, name: ids.length > 1 ? ids.length + ' lampes' : (r.data.find(l => l.id === ids[0]) || {}).name || '' }, many ? { ids } : {}); };
  const put = l => { ids = l; draw(); clearTimeout(wait); wait = setTimeout(send, 400); };
  const draw = () => box.replaceChildren(...rooms.flatMap(room => [room && h('h3', {}, room), ...r.data.filter(l => l.room === room).map(l => { const lit = ids.includes(l.id);
    return h('button', { class: 'rmSwitch', role: 'switch', 'aria-checked': String(lit), onclick: () => put(!many ? lit ? [] : [l.id] : lit ? ids.filter(x => x !== l.id) : [...ids, l.id]) }, h('span', {}, h('b', {}, l.name), h('small', {}, l.colour === false ? 'Blanche : seule son intensité suit' : 'En couleur'))); })]).filter(Boolean),
    many && r.data.length > 1 ? h('button', { class: 'rmChoice', onclick: () => put(ids.length === r.data.length ? [] : r.data.map(l => l.id)) }, icon(ids.length === r.data.length ? 'nope' : 'bulb'), ids.length === r.data.length ? 'Aucune lampe' : 'Toutes les lampes') : '');
  draw();
  const beats = h('div', { class: 'chips glowPace' }), pace = v => { tvNow.glow.pace = v; showPace(); pilot({ do: 'glow', pace: v }, true); };
  const showPace = () => beats.replaceChildren(...[['', 'Au rythme'], ['doux', 'En douceur']].map(([v, name]) => h('button', { class: 'chip', 'aria-pressed': String(tvNow.glow.pace === v), onclick: () => pace(v) }, name)));
  const timed = tvNow.glow.pace !== undefined && r.data.length > 0; if (timed) showPace();
  sheet(h('h2', {}, many ? 'Quelles lampes suivent la musique ?' : 'Quelle lampe suit la musique ?'), h('p', { class: 'hint' }, r.data.length ? many ? timed ? 'Au rythme, elles changent à tour de rôle sur le temps. À la fin, chacune redevient comme avant.' : 'Chacune prend une couleur de l’animation, change doucement, puis redevient comme avant à la fin.' : 'Mets Zappette à jour sur la TV pour en choisir plusieurs.' : 'Aucune lampe réglable n’est reliée à la TV.'), timed && beats, box);
}
/** When the phone is in charge alone, it says where the sound comes from. */
const musicLine = m => [m.detail || 'Musique', tvNow.here ? m.device : m.elsewhere && 'joue sur ' + m.device].filter(Boolean).join(', ');
const roomMusic = {
  solo: () => !!(tvNow && tvNow.here && tvNow.music),
  head: () => [roomTitle('Musique', !tvLive() ? 'Ton Spotify, où tu veux' : musicAway() ? 'Ton Spotify, joué sur ' + (tvNow.music.device || 'un autre appareil') : 'Ton Spotify, joué sur la TV', musicHandKey(), h('button', { class: 'round', 'aria-label': 'Choisir où écouter', onclick: soundPlaces }, icon('speaker'))), roomSearch('Titre, artiste, playlist', query => { const key = 'music:' + query; openSub({ key, query, title: query }); roomRead(key, 'musicSearch', { query }, 600000); })],
  headKey: () => [canHandMusic(), musicAway(), tvNow && tvNow.music && tvNow.music.device, roomSub && roomSub.queue && [!!queueDraft, queueBusy, !!(queueNow() && (queueDraft || queueNow()).items.length)]],
  key: () => roomSub && roomSub.queue ? queueKeys() : [roomData.music, roomSub && roomData[roomSub.key], tvNow && tvNow.music && tvNow.music.title, hasQueue()],
  body() {
    const d = roomData.music, trouble = roomTrouble(d, [h('div', { class: 'rmTiles' }, ...roomWait('tile', 6)), h('div', { class: 'rmLine' }, ...roomWait('sound', 3))]);
    if (trouble) return trouble;
    const m = d.data, lists = [LIKED, ...(m.playlists || [])];
    return [h('div', { class: 'rmTiles' }, ...lists.slice(0, 6).map(c => h('button', { onclick: () => openSound(c) }, h('i', { class: c === LIKED ? 'liked' : '' }, photo(c.tiny || c.image), icon('heart')), h('b', {}, c.title)))),
      roomRow('Écoutés récemment', ...(m.recent || []).map(soundCard)), roomRow('Tes playlists', ...lists.slice(6).map(soundCard)),
      (m.top || []).length > 0 && h('section', { class: 'rmRow' }, h('h2', {}, 'Tes titres du moment'), ...m.top.slice(0, 6).map((t, i) => trackLine(t, () => playSound({ uris: m.top.map(x => x.uri), offset: t.uri }, t.title), i))),
      roomRow('Tes albums', ...(m.albums || []).map(soundCard))];
  },
  subHead(s) {
    const c = s.card;
    if (s.queue) return queueHead();
    if (!c) return [roomTitle(s.title, 'Résultats de Spotify'), roomSearch('Autre recherche', query => { const key = 'music:' + query; openSub({ key, query, title: query }); roomRead(key, 'musicSearch', { query }, 600000); })];
    const start = shuffle => () => { const items = (roomData[s.key] || {}).data || []; playSound(c === LIKED ? { uris: (shuffle ? [...items].sort(() => Math.random() - .5) : items).map(t => t.uri) } : { context: c.uri, shuffle }, c.title); };
    return [h('div', { class: 'rmAlbum' }, h('i', {}, photo(c.image), icon(c === LIKED ? 'heart' : 'go')), h('div', {}, h('h1', {}, c.title), h('p', {}, c.detail), h('div', {}, h('button', { class: 'rmPlay say', onclick: start(false) }, icon('go'), 'Lire'), h('button', { class: 'rmPlay mix', 'aria-label': 'Lecture aléatoire', onclick: start(true) }, icon('shuffle')))))];
  },
  sub(s) {
    if (s.queue) return queueList();
    const d = roomData[s.key], trouble = roomTrouble(d, roomWait('line', 7));
    if (trouble) return trouble;
    if (s.card) return d.data.map((t, i) => trackLine(t, () => playSound(s.card === LIKED ? { uris: d.data.map(x => x.uri), offset: t.uri } : { context: s.card.uri, offset: t.uri }, t.title), i));
    const f = d.data;
    return [(f.tracks || []).length > 0 && h('section', { class: 'rmRow' }, h('h2', {}, 'Titres'), ...f.tracks.slice(0, 6).map(t => trackLine(t, () => playSound({ uris: [t.uri] }, t.title)))), roomRow('Artistes', ...(f.artists || []).map(soundCard)), roomRow('Playlists', ...(f.playlists || []).map(soundCard)), roomRow('Albums', ...(f.albums || []).map(soundCard))];
  },
  nowKey: () => { const m = tvNow && tvNow.music; return queueEditing() ? [queueBusy, queueUndo && queueUndo.t.k, !queueDraft.items.length] : m && [tvNow.here, m.device, m.elsewhere, m.title, m.detail, m.playing, m.image, m.source, m.shuffle, m.duration, tvWide('platine'), hasQueue(), !!(roomSub && roomSub.queue)]; },
  now() {
    if (queueEditing()) return queueBar();
    const m = tvNow && tvNow.music; if (!m) return [];
    const own = m.source === 'spotify', send = key => pilot({ do: 'music', key }, true), alone = tvNow.here;
    return [nowTitle(m.image, m.title, musicLine(m), hasQueue() && nowKey('À suivre', 'queue', openQueue, roomSub && roomSub.queue ? 'wideOn' : ''), !alone && nowKey(tvWide('platine') ? 'Réduire la platine sur la TV' : 'Platine en grand sur la TV', tvWide('platine') ? 'small' : 'full', () => wideGo('platine'), tvWide('platine') ? 'wideOn' : '')),
      own && m.duration > 0 && roomSeek(m.duration / 1000, at => { m.progress = at * 1000; tvSeen = Date.now(); roomDo('musicDo', { action: 'seek:' + at * 1000 }, true); }),
      h('div', { class: 'rmRowKeys' }, own && nowKey('Lecture aléatoire', 'shuffle', () => { m.shuffle = !m.shuffle; drawRoom(); send('shuffle'); }, '', m.shuffle), own && nowKey('Titre précédent', 'prev', () => send('previous')),
        nowKey(m.playing ? 'Pause' : 'Lecture', m.playing ? 'pause' : 'go', () => { m.progress = musicAt() * 1000; tvSeen = Date.now(); m.playing = !m.playing; drawRoom(); send('toggle'); }, 'big'),
        own && nowKey('Titre suivant', 'next', () => send('next')), alone ? nowKey('Choisir où écouter', 'speaker', soundPlaces) : nowKey('Choisir le fond sur la TV', 'fond', sceneSheet))];
  },
  mini() {
    if (queueEditing()) return queueBar();
    const m = tvNow && tvNow.music; if (!m) return [];
    return [miniTitle(m.image, m.title, musicLine(m), nowKey(m.playing ? 'Pause' : 'Lecture', m.playing ? 'pause' : 'go', () => { m.progress = musicAt() * 1000; tvSeen = Date.now(); m.playing = !m.playing; drawRoom(); pilot({ do: 'music', key: 'toggle' }, true); }, 'big'), m.source === 'spotify' && nowKey('Titre suivant', 'next', () => pilot({ do: 'music', key: 'next' }, true))), miniBar(m.source === 'spotify' && m.duration / 1000)];
  },
};

// ---- Calendar

const DAY = 864e5, midnight = i => { const d = new Date(); d.setHours(0, 0, 0, 0); d.setDate(d.getDate() + i); return d; };
const DAY_COLOURS = ['mandarine', 'jaune', 'rose', 'vert', 'bleu', 'mauve', 'rouge']; // the same order as on the TV
let roomDay = 0, roomEvent = '';
function goDay(i, move = true, both = beaming) {
  roomDay = Math.max(0, Math.min(room === 'meteo' ? 6 : 13, i));
  roomEvent = '';
  if (both && tvPageNow() === room) pilot({ do: 'day', page: room, day: roomDay }, true); // otherwise we browse here without disturbing the TV
  drawRoom(); markEvent();
  const to = move && $('rmBody').querySelector(`[data-day="${roomDay}"]`);
  if (to) $('rmBody').scrollTo({ top: $('rmBody').scrollTop + to.getBoundingClientRect().top - $('rmTop').parentNode.getBoundingClientRect().top - $('rmTop').offsetHeight - 10, behavior: still() ? 'auto' : 'smooth' });
}
const dayKeys = word => [h('div', { class: 'rmRowKeys' }, nowKey('Jour précédent', 'left', () => goDay(roomDay - 1)), h('button', { class: 'rmToday', onclick: () => goDay(0) }, word), nowKey('Jour suivant', 'right', () => goDay(roomDay + 1)))];
const dayLong = i => (i === 0 ? 'Aujourd’hui' : i === 1 ? 'Demain' : midnight(i).toLocaleDateString('fr-FR', { weekday: 'long', day: 'numeric', month: 'long' }).replace(/^./, c => c.toUpperCase()));
const eventsOn = i => ((roomData.agenda && roomData.agenda.data || {}).events || []).filter(e => e.start < +midnight(i + 1) && (e.start >= +midnight(i) || e.end > +midnight(i) + (e.allDay ? 0 : 6 * 36e5))); // an evening that ends after midnight stays on its day
const eventId = e => e.start + e.title;
/** Shows an event's details here and on the TV; a second tap closes them on both sides. */
function showEvent(e, i) {
  if (roomEvent === eventId(e)) return goDay(i, false, true);
  roomEvent = eventId(e); roomDay = i; drawRoom(); markEvent();
  if (tvLive()) pilot({ do: 'event', start: e.start, title: e.title }, true);
}
function markEvent() { for (const b of document.querySelectorAll('.rmDay [data-event]')) b.setAttribute('aria-expanded', String(b.dataset.event === roomEvent)); }
const roomAgenda = {
  solo: () => !!(roomData.agenda && roomData.agenda.data),
  head: () => [roomTitle('Agenda', tvLive() ? 'Touche un rendez-vous, la TV le montre' : 'Touche un rendez-vous pour le détail', h('button', { class: 'round', 'aria-label': 'Rappels de rendez-vous', onclick: leadSheet }, icon('bell'))), h('div', { class: 'rmWeek' }, ...Array.from({ length: 14 }, (_, i) => h('button', { 'aria-pressed': String(i === roomDay), 'aria-label': dayLong(i), onclick: () => goDay(i) }, h('small', {}, midnight(i).toLocaleDateString('fr-FR', { weekday: 'short' }).slice(0, 3)), h('b', {}, midnight(i).getDate()), h('i', {}, '•'.repeat(Math.min(3, eventsOn(i).length))))))],
  headKey: () => [roomDay, roomData.agenda && roomData.agenda.data],
  key: () => [roomData.agenda, new Date().getDate()],
  body() {
    const trouble = roomTrouble(roomData.agenda, roomWait('day', 4));
    if (trouble) return trouble;
    const time = t => new Date(t).toLocaleTimeString('fr-FR', { hour: '2-digit', minute: '2-digit' });
    const days = Array.from({ length: 14 }, (_, i) => [i, eventsOn(i)]).filter(([i, l]) => l.length || i < 2);
    return days.map(([i, list]) => h('section', { class: 'rmDay', 'data-day': i, style: `--c:var(--${DAY_COLOURS[i % DAY_COLOURS.length]})` }, h('button', { onclick: () => goDay(i, false) }, h('b', {}, midnight(i).getDate()), h('span', {}, i === 0 ? 'Auj.' : midnight(i).toLocaleDateString('fr-FR', { weekday: 'short' }))),
      h('div', {}, ...(list.length ? list.map(e => h('button', { class: 'rmEvent', 'data-event': eventId(e), 'aria-expanded': String(eventId(e) === roomEvent), onclick: () => showEvent(e, i) }, h('small', {}, e.allDay ? 'Toute la journée' : time(e.start) + (e.end > e.start ? ' à ' + time(e.end) : '')), h('b', {}, e.title), e.place && h('span', {}, e.place), h('p', {}, e.notes || 'Aucune note.'), tvLive() && h('em', {}, icon('tv'), 'Détail sur la TV'))) : [h('article', { class: 'free' }, 'Rien de prévu')]))));
  },
  nowKey: () => [roomDay, !!(roomData.agenda && roomData.agenda.data)], now: () => dayKeys(dayLong(roomDay)),
};

// ---- Photos

const shotUrl = (p, size) => p.url + '=' + size;
function showShot(i) {
  const list = roomData.album.data.photos, at = (i + list.length) % list.length;
  if (roomSub) { roomSub.at = at; drawRoom(); } else openSub({ key: 'shot', at, title: roomData.album.data.title });
  clearTimeout(showShot.later); // when swiping fast, the TV only shows the last one
  if (tvLive()) showShot.later = setTimeout(() => pilot({ do: 'photo', url: list[at].url }, true), 180);
}
const showKey = at => ((roomData.album || {}).data || { photos: [] }).photos.length > 0 && h('button', { class: 'rmPlay', 'aria-label': 'Lancer le diaporama', onclick: () => openShow(at) }, icon('go'));
const roomPhotos = {
  solo: () => true,
  head: () => [roomTitle((roomData.album && roomData.album.data || {}).title || 'Photos', tvLive() ? 'Touche une photo, elle s’affiche sur la TV' : 'Touche une photo pour la voir en grand', tvLive() && h('button', { class: 'rmPlay', 'aria-label': tvWide('diaporama') ? 'Arrêter le diaporama sur la TV' : 'Lancer le diaporama sur la TV', onclick: () => wideGo('diaporama') }, icon(tvWide('diaporama') ? 'small' : 'go')), !tvLive() && showKey(0))],
  headKey: () => [roomData.album && roomData.album.data && roomData.album.data.photos.length, roomSub && roomSub.at, tvWide('diaporama')],
  key: () => [roomSub ? 0 : roomData.album && [roomData.album.busy && !roomData.album.data, roomData.album.at, roomData.album.error, roomData.album.need]],
  body() {
    const d = roomData.album, trouble = roomTrouble(d, [h('div', { class: 'rmShots' }, ...roomWait('shot', 12))]);
    if (trouble) return trouble;
    if (!d.data.photos.length) return [h('div', { class: 'rmSay' }, quickIcon('photos'), h('b', {}, 'Aucun album relié'), h('p', {}, 'Sur la TV, ouvre Réglages puis Album photo pour relier ton album.'))];
    return [h('div', { class: 'rmShots' }, ...d.data.photos.map((p, i) => h('button', { class: p.w > p.h * 1.3 && i % 5 === 0 ? 'large' : '', 'aria-label': 'Photo ' + (i + 1), onclick: () => showShot(i) }, h('img', { loading: 'lazy', referrerPolicy: 'no-referrer', alt: '', src: shotUrl(p, 'w400-h400-c'), onload: e => e.target.classList.add('ready') }))))];
  },
  subHead: s => [roomTitle(s.title, tvLive() ? 'Sur la TV en ce moment' : 'Balaye pour changer de photo', !tvLive() && showKey(s.at))],
  sub(s) {
    const list = roomData.album.data.photos, p = list[s.at];
    let x = 0;
    return [h('div', { class: 'rmShot', onpointerdown: e => { x = e.clientX; }, onpointerup: e => { if (Math.abs(e.clientX - x) > 40) showShot(s.at + (e.clientX < x ? 1 : -1)); } }, h('img', { alt: '', referrerPolicy: 'no-referrer', draggable: false, src: shotUrl(p, 'w1000-h1400'), onload: e => e.target.classList.add('ready') })), h('p', { class: 'hint' }, (s.at + 1) + ' sur ' + list.length + (p.at ? ', ' + new Date(p.at).toLocaleDateString('fr-FR', { day: 'numeric', month: 'long', year: 'numeric' }) : ''))];
  },
  nowKey: () => [!!(roomData.album && roomData.album.data), roomSub && roomSub.at, tvWide('diaporama')],
  now() {
    const d = roomData.album && roomData.album.data; if (!d || !d.photos.length) return [];
    return [h('div', { class: 'rmRowKeys' }, nowKey('Photo précédente', 'left', () => showShot(roomSub ? roomSub.at - 1 : 0)), !tvReady() && !tvLive() ? h('span', { class: 'rmToday' }, roomSub ? roomSub.at + 1 + ' sur ' + d.photos.length : d.photos.length + ' photos') : h('button', { class: 'rmToday', 'aria-pressed': String(tvWide('diaporama')), onclick: () => wideGo('diaporama') }, icon(tvWide('diaporama') ? 'small' : 'full'), tvWide('diaporama') ? 'Réduire' : tvLive() ? 'Diaporama' : 'Diaporama sur la TV'), nowKey('Photo suivante', 'right', () => showShot(roomSub ? roomSub.at + 1 : 0)))];
  },
};

// ---- Weather

const roomWeather = {
  solo: () => !!(roomData.weather && roomData.weather.data),
  head() {
    const w = roomData.weather && roomData.weather.data;
    // Another day than today: its highest temperature, its sky and its own hours. An older Zappette on the TV only sends the next 24 hours.
    const at = Math.min(6, roomDay), d = w && at > 0 && w.days[at];
    if (d) {
      const own = w.hours.filter(x => x.time.startsWith(d.date)), city = h('button', { class: 'cityName', disabled: tvLive(), 'aria-label': 'Changer de ville : ' + w.city, onclick: () => accountSheet('ville') }, w.city);
      const line = own.length > 20 && h('div', { class: 'rmHours' }, ...own.map(x => h('div', {}, h('small', {}, +x.time.slice(11, 13) + ' h'), quickSky(x.code, x.day), h('b', {}, x.temp + '°'), h('small', {}, x.rain >= 20 ? x.rain + ' %' : ''))));
      if (line) requestAnimationFrame(() => { line.scrollLeft = 7 * 56; }); // starts in the morning, the night is just to the left
      return [h('div', { class: 'rmSky' }, h('b', {}, d.max + '°'), h('div', {}, h('h1', {}, quickWords(d.code)), h('p', {}, city, `, ${dayLong(at).toLowerCase()}, de\u00a0${d.min}° à\u00a0${d.max}°` + (d.rain >= 20 ? `, pluie ${d.rain} %` : ''))), quickSky(d.code, true)), line];
    }
    return w ? [h('div', { class: 'rmSky' }, h('b', {}, w.temp + '°'), h('div', {}, h('h1', {}, quickWords(w.code)), h('p', {}, h('button', { class: 'cityName', disabled: tvLive(), 'aria-label': 'Changer de ville : ' + w.city, onclick: () => accountSheet('ville') }, w.city), ', ressenti ' + w.feels + '°')), quickSky(w.code, w.day)),
      h('div', { class: 'rmHours' }, ...w.hours.slice(0, 24).map((x, i) => h('div', {}, h('small', {}, i ? +x.time.slice(11, 13) + ' h' : 'Là'), quickSky(x.code, x.day), h('b', {}, x.temp + '°'), h('small', {}, x.rain >= 20 ? x.rain + ' %' : ''))))] : [roomTitle('Météo', '')];
  },
  headKey: () => [roomDay, roomData.weather && roomData.weather.data],
  key: () => [roomData.weather, roomDay],
  body() {
    const trouble = roomTrouble(roomData.weather, roomWait('line', 7));
    if (trouble) return trouble;
    const days = roomData.weather.data.days, low = Math.min(...days.map(d => d.min)), span = Math.max(1, Math.max(...days.map(d => d.max)) - low);
    return days.map((d, i) => h('button', { class: 'rmTemp', 'aria-pressed': String(i === roomDay), 'data-day': i, onclick: () => goDay(i, false) }, h('span', {}, i === 0 ? 'Auj.' : midnight(i).toLocaleDateString('fr-FR', { weekday: 'long' }).replace(/^./, c => c.toUpperCase())), quickSky(d.code), h('small', {}, d.rain >= 20 ? d.rain + ' %' : ''), h('b', {}, d.min + '°'), h('i', { style: `--a:${(d.min - low) / span * 100}%;--b:${(d.max - low) / span * 100}%` }), h('b', {}, d.max + '°')));
  },
  nowKey: () => [roomDay, !!(roomData.weather && roomData.weather.data)], now: () => dayKeys(dayLong(Math.min(6, roomDay))),
};

// ---- Menus that already have their screen in the app: a large pad and the useful shortcuts

const jumpKey = (sign, label, small, onclick, on) => h('button', { class: 'rmJump', 'aria-pressed': on === undefined ? undefined : String(!!on), onclick }, icon(sign), h('div', {}, h('b', {}, label), h('span', {}, small)));
const roomPlain = (small, jumps, search, key) => ({ get pad() { return tvLive() || beaming; }, head: () => [roomTitle(ROOM_NAME[room], small()), search && search()], key: () => (key ? key() : 0), body: () => [h('div', { class: 'rmJumps' }, ...jumps().filter(Boolean))] });
const askClaude = text => { if (tvLive() || beaming) return pilot({ do: 'ask', text }); show('ai'); ask(text); };
const ROOMS = {
  videos: roomVideos, musique: roomMusic, agenda: roomAgenda, photos: roomPhotos, meteo: roomWeather,
  claude: roomPlain(() => (tvLive() ? 'Écris ou parle, la réponse va sur la TV' : 'Écris ou parle, la réponse arrive ici'), () => [jumpKey('ai', 'Discuter ici', 'Sur le téléphone', () => show('ai'))], () => roomSearch('Pose ta question', askClaude)),
};
buildQuick($('quick')); buildRoom($('quick'));
if (state) render();
