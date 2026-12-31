'use strict';
// Interface de Zappette pour la TV. Tout se commande avec les flèches, OK et Retour.

const $ = s => document.querySelector(s);
const body = document.body, screen = $('#screen'), rail = $('#rail'), sheet = $('#sheet'), ambient = $('#ambient');

// ---- Liaison avec l'appli (ou, sur l'ordinateur, avec le serveur d'essai)

const waiting = new Map();
let calls = 0;
window.__reply = (id, ok, value) => { const w = waiting.get(id); waiting.delete(id); if (w) ok ? w[0](value) : w[1](new Error(value)); };
window.__event = (name, data) => { const f = events[name]; if (f) f(data); };
const native = window.ZappetteNative;
function api(method, args = {}) {
  if (native) return new Promise((ok, no) => { const id = 'c' + ++calls; waiting.set(id, [ok, no]); native.call(id, method, JSON.stringify(args)); });
  if (method === 'platform') return Promise.resolve(window.__platform ? window.__platform(args) : null);
  return fetch('/call/' + method, { method: 'POST', body: JSON.stringify(args) }).then(r => r.json()).then(r => { if (!r.ok) throw new Error(r.value); return r.value; });
}
/** Résultats d'une recherche, gardés dix minutes : y revenir les montre aussitôt, sans chercher à nouveau. */
const known = new Map();
function recall(method, args) {
  const key = method + JSON.stringify(args), old = known.get(key);
  if (old && Date.now() - old.at < 6e5) return old.said;
  const said = api(method, args);
  known.delete(key); known.set(key, { at: Date.now(), said }); if (known.size > 24) known.delete(known.keys().next().value);
  said.catch(() => known.delete(key));
  return said;
}
const platform = (action, more = {}) => api('platform', Object.assign({ action }, more));

// ---- Construction. Les textes viennent du réseau : ils ne passent jamais par innerHTML.

function h(tag, more, ...kids) {
  const e = document.createElement(tag);
  if (typeof more === 'string') e.className = more;
  else if (more) for (const k in more) k === 'ok' || k === 'long' || k === 'seen' || k === 'side' ? e['$' + k] = more[k] : k === 'style' ? e.style.cssText = more[k] : e.setAttribute(k, more[k]);
  if (e.$ok || e.$side || e.$seen) { e.setAttribute('data-f', ''); e.tabIndex = -1; e.setAttribute('role', 'button'); }
  for (const kid of kids.flat(Infinity)) if (kid !== null && kid !== undefined && kid !== false && kid !== '') e.append(kid);
  return e;
}
const NS = 'http://www.w3.org/2000/svg';
function svg(tag, more = {}, ...kids) { const e = document.createElementNS(NS, tag); for (const k in more) e.setAttribute(k, more[k]); e.append(...kids); return e; }
const icon = name => svg('svg', { class: 'i', viewBox: '0 0 24 24' }, svg('use', { href: '#i-' + name }));
const seenPics = new Set(), lostPics = new Set();
/** Une image déjà vue s'affiche d'un coup : la refondre à chaque retour ferait clignoter l'écran. */
function picture(url, cls = '') {
  if (lostPics.has(url)) return null;
  const i = new Image(); i.alt = ''; i.decoding = seenPics.has(url) ? 'sync' : 'async'; i.className = cls + (seenPics.has(url) ? ' ok now' : '');
  i.onload = () => { i.classList.add('ok'); if (seenPics.size > 900) seenPics.clear(); seenPics.add(i.getAttribute('src')); };
  i.onerror = () => { const u = i.getAttribute('src'); if (u) lostPics.add(u); setTimeout(() => lostPics.delete(u), 60000); i.remove(); };
  i.referrerPolicy = 'no-referrer'; i.loading = 'lazy'; if (url) i.src = url; return i; // rien n'est chargé loin de l'écran
}

// ---- Mise à jour sur place. Un écran relu garde ses éléments : seul ce qui a changé bouge, donc rien ne clignote.

const KEPT = ['on', 'ok', 'now'];
function morph(a, b) {
  if (a.nodeType === 3) { if (a.data !== b.data) a.data = b.data; return; }
  for (const at of [...a.attributes]) if (!b.hasAttribute(at.name) && !(a.tagName === 'IMG' && at.name === 'class')) a.removeAttribute(at.name);
  for (const at of b.attributes) {
    const v = at.name === 'class' ? [at.value, ...KEPT.filter(c => a.classList.contains(c) && !b.classList.contains(c))].join(' ').trim() : at.value;
    if (a.getAttribute(at.name) !== v) a.setAttribute(at.name, v);
  }
  for (const k of ['$ok', '$long', '$seen', '$side', '$url']) a[k] = b[k];
  if (a.tagName !== 'IMG') sync(a, [...b.childNodes]);
}
const same = (a, b) => a.nodeType === b.nodeType && (a.nodeType === 3 || a.tagName === b.tagName && a.dataset.key === b.dataset.key && (a.tagName !== 'IMG' || a.getAttribute('src') === b.getAttribute('src')) && a.classList[0] === b.classList[0]);
/** Donne à [box] ces enfants, en réutilisant ceux qui s'y trouvent déjà. */
function sync(box, kids) {
  kids = kids.flat(Infinity).filter(k => k || k === 0).map(k => k.nodeType ? k : document.createTextNode(k));
  const old = [...box.childNodes], by = new Map(old.filter(o => o.dataset && o.dataset.key).map(o => [o.dataset.key, o]));
  let at = box.firstChild;
  for (const k of kids) {
    const key = k.dataset && k.dataset.key;
    let o = key ? by.get(key) : at && !(at.dataset && at.dataset.key) ? at : null;
    if (key) by.delete(key);
    if (o && o.parentNode === box && same(o, k)) { morph(o, k); if (o !== at) box.insertBefore(o, at); else at = at.nextSibling; } else box.insertBefore(k, at);
  }
  while (at) { const n = at.nextSibling; at.remove(); at = n; }
}

// ---- Chargements

const loader = () => h('div', 'loader', h('i'), h('i'), h('i'), h('i'));
/** Formes vides à la place de ce qui arrive : même taille, donc rien ne saute ensuite. */
const ghosts = (cls, n = 6) => Array.from({ length: n }, () => h('div', cls + ' ghost'));
const ghostRow = (title, cls, n) => h('div', { class: 'row', 'data-ghost': '' }, h('h3', '', title), h('div', 'hs', ghosts(cls, n)));
const two = n => String(n).padStart(2, '0');
const hour = t => { const d = new Date(t); return d.getHours() + 'h' + two(d.getMinutes()); };
const dayName = (d, long) => new Date(d).toLocaleDateString('fr-FR', long ? { weekday: 'long', day: 'numeric', month: 'long' } : { weekday: 'long' });
const midnight = (t, plus = 0) => { const d = new Date(t); return new Date(d.getFullYear(), d.getMonth(), d.getDate() + plus).getTime(); };
const cap = s => s.charAt(0).toUpperCase() + s.slice(1);
const stars = n => n ? h('span', 'stars', '★'.repeat(n)) : null;

let toastEnd;
function toast(text, bad) { if (bad) sounds.play('error'); const t = $('#toast'); t.textContent = text; t.className = 'on' + (bad ? ' bad' : ''); clearTimeout(toastEnd); toastEnd = setTimeout(() => t.className = '', bad ? 6000 : 3500); }
const attempt = p => Promise.resolve(p).catch(e => toast(e.message, true));

// ---- Logos, demandés une fois

const logoCache = new Map();
const logoNow = new Map();
function logo(kind, name) { const k = kind + name; if (!logoCache.has(k)) logoCache.set(k, api('logo', { kind, name }).then(d => { logoNow.set(k, d); return d; }).catch(() => { logoCache.delete(k); return ''; })); return logoCache.get(k); }
const drawn = (d, name) => Object.assign(new Image(), { src: d, alt: name, decoding: 'sync' });
function chip(name) {
  const known = logoNow.get('channel' + name), c = h('span', 'chip', known ? drawn(known, name) : name);
  if (known === undefined) logo('channel', name).then(d => { if (d) c.replaceChildren(drawn(d, name)); });
  return c;
}
/** Remplit [box] avec un logo : tout de suite s'il est connu. */
function logoIn(box, kind, name, none) {
  const put = d => box.replaceChildren(...[d ? picture(d) : none].filter(Boolean)), known = logoNow.get(kind + name);
  if (known !== undefined) put(known); else logo(kind, name).then(put);
  return box;
}

// ---- Sélection à la télécommande

let cur = null;
const layer = () => !ambient.hidden ? ambient : !sheet.hidden ? sheet : null;
const usable = root => [...root.querySelectorAll('[data-f]')].filter(e => e.offsetParent !== null);

function reveal(e) {
  for (let p = e.parentElement; p && p !== body; p = p.parentElement) {
    if (p.classList.contains('hs')) {
      const r = e.getBoundingClientRect(), b = p.getBoundingClientRect();
      const first = !e.previousElementSibling, left = b.left + 16, right = Math.min(b.right, 960) - 60;
      let by = first ? -p.scrollLeft : r.left < left ? r.left - left : r.right > right ? r.right - right : 0;
      if (by) p.scrollTo({ left: p.scrollLeft + by, behavior: 'smooth' });
    } else if (p.classList.contains('vs')) {
      const row = e.closest('.row') || e, r = row.getBoundingClientRect(), b = p.getBoundingClientRect();
      const top = b.top + (parseFloat(p.dataset.pad) || 4);
      let by = p.dataset.snap ? r.top - top : r.top < top + 8 ? r.top - top - 8 : r.bottom > b.bottom - 40 ? r.bottom - b.bottom + 40 : 0;
      if (by && Math.abs(by) > 1) p.scrollTo({ top: p.scrollTop + by, behavior: 'smooth' });
    }
  }
}
function focus(e) {
  if (!e) return;
  if (cur && cur !== e) cur.classList.remove('on');
  cur = e;
  e.classList.add('on');
  e.focus({ preventScroll: true });
  if (screen.contains(e)) screen.$last = e;
  reveal(e);
  if (sheet.contains(e)) scrollSheet(e);
  if (e.$seen) e.$seen();
  hintLong(e);
  if (tvVideo.on && !tvVideo.full) { clearTimeout(dodging); dodging = setTimeout(dodge, 380); }
}
/** La petite vidéo change de coin quand elle cache ce qui est sélectionné : rien ne doit passer devant elle, ni disparaître derrière. */
let dodging, highVideo = false;
function dodge() {
  if (!cur || !tvVideo.on || tvVideo.full) return;
  const r = cur.getBoundingClientRect(), hides = high => r.right > 616 && (high ? r.top < 204 : r.bottom > 336);
  if (hides(highVideo) && !hides(!highVideo)) { highVideo = !highVideo; platform('video', { do: highVideo ? 'high' : 'low' }).catch(() => {}); }
}
/** « Maintiens OK » se découvre mal : l'aide paraît quand la sélection se pose, jusqu'à ce que la personne s'en soit servie. */
let hintWait, longs = 0;
try { longs = +localStorage.getItem('longs') || 0; } catch {}
function hintLong(e) {
  clearTimeout(hintWait); const tip = $('#tip'); tip.classList.remove('on');
  if (e.$long && longs < 3) hintWait = setTimeout(() => { if (cur === e && !layer()) tip.classList.add('on'); }, 900);
}
function usedLong() { longs++; $('#tip').classList.remove('on'); try { localStorage.setItem('longs', longs); } catch {} }
/** Une fiche plus haute que l'écran glisse pour garder la sélection visible. */
function scrollSheet(e) {
  const box = sheet.querySelector('.body'), was = box.$up || 0, a = e.getBoundingClientRect(), b = box.getBoundingClientRect();
  const top = a.top - b.top, end = top + a.height; // position dans la fiche, où qu'elle soit
  box.$up = top < 440 && end < 480 ? 0 : Math.max(0, Math.min(box.scrollHeight - box.clientHeight + 6, end - 400));
  if (box.$up !== was) box.style.transform = `translateY(${-box.$up}px)`;
}
/** Après un changement d'écran, la sélection revient au même élément s'il existe encore, repéré par sa clé. */
function refocus(root, key, fallback) { const all = usable(root); focus(all.find(e => key && e.dataset.key === key) || fallback || all[0]); }

let step = function (dir) {
  const root = layer();
  const from = cur && document.contains(cur) ? cur : null;
  if (!from) return refocus(root || screen);
  if (from.$side && (dir === 'left' || dir === 'right')) return from.$side(dir === 'left' ? -1 : 1);
  if (rail.contains(from)) {
    if (dir === 'right') return focus(document.contains(screen.$last) && screen.$last || usable(screen)[0]);
    if (dir === 'left') return;
    // Le menu tourne en rond : au-dessus du premier, le dernier.
    const all = usable(rail), at = all.indexOf(from) + (dir === 'up' ? -1 : 1);
    return focus(all[(at + all.length) % all.length]);
  }
  const a = from.getBoundingClientRect();
  const row = from.closest('.hs, .pills, .keys');
  if (row && (dir === 'left' || dir === 'right')) {
    const all = usable(row), at = all.indexOf(from) + (dir === 'left' ? -1 : 1);
    if (all[at]) return focus(all[at]);
  }
  let best = null, score = 1e9;
  for (const e of usable(root || screen)) {
    if (e === from) continue;
    const b = e.getBoundingClientRect();
    if (b.width === 0) continue;
    const sideways = dir === 'left' || dir === 'right';
    const far = dir === 'left' ? a.left - b.right : dir === 'right' ? b.left - a.right : dir === 'up' ? a.top - b.bottom : b.top - a.bottom;
    if (far < -14) continue;
    const off = sideways ? Math.max(0, b.top - a.bottom, a.top - b.bottom) : Math.max(0, b.left - a.right, a.left - b.right);
    if (sideways && off > 60) continue;
    const drift = sideways ? Math.abs(b.top + b.height / 2 - a.top - a.height / 2) : Math.abs(b.left - a.left);
    const s = far * (sideways ? 1 : 3) + off * 2 + drift * .3;
    if (s < score) { score = s; best = e; }
  }
  if (best) return focus(best);
  if (dir === 'left' && !root) focus(rail.querySelector('.here'));
};

let held, heldFired = false, touched = Date.now();
const KEYS = { ArrowLeft: 'left', ArrowRight: 'right', ArrowUp: 'up', ArrowDown: 'down' };
/** Une touche enfoncée ; vrai si l'interface s'en sert. Sur la TV, c'est Android qui appelle, sans dépendre du focus de la page. */
window.__key = (name, repeat) => {
  touched = Date.now();
  if (!ambient.hidden && ambientKey(name)) { heldFired = true; return true; }
  if (KEYS[name]) { const was = cur; step(KEYS[name]); sounds.play(cur === was && !(was && was.$side) ? 'edge' : 'move'); return true; }
  if (name === 'Enter' || name === ' ') {
    if (repeat || held) return true;
    heldFired = false;
    const target = cur;
    held = setTimeout(() => { heldFired = true; if (target && target.$long) { usedLong(); target.$long(); } }, 550);
    if (!target || !target.$long) { clearTimeout(held); held = 1; heldFired = true; if (target && target.$ok) { sounds.play('ok'); target.$ok(); } }
    return true;
  }
  if (name === 'ContextMenu') { if (cur && cur.$long) { usedLong(); cur.$long(); } return true; }
  if (/^\d$/.test(name)) { digit(name); return true; }
  return false;
};
window.__keyup = name => {
  if (name !== 'Enter' && name !== ' ') return;
  clearTimeout(held); held = 0;
  if (!heldFired && cur && cur.$ok) { sounds.play('ok'); cur.$ok(); }
  heldFired = true;
};
addEventListener('keydown', e => {
  if (e.key === 'Escape' || e.key === 'GoBack') { e.preventDefault(); __back(); } else if (__key(e.key, e.repeat)) e.preventDefault();
});
addEventListener('keyup', e => __keyup(e.key));
// Une souris ou le doigt marchent aussi : utile sur l'ordinateur.
addEventListener('click', e => { const t = e.target.closest && e.target.closest('[data-f]'); if (t && e.isTrusted) { focus(t); if (t.$ok) t.$ok(); } });

let typed = '', typedEnd;
function digit(d) {
  typed = (typed + d).slice(-3);
  const box = $('#digits'); box.hidden = false; box.textContent = typed;
  clearTimeout(typedEnd);
  typedEnd = setTimeout(() => {
    const c = state.channels.find(c => c.number === +typed);
    box.hidden = true; const asked = typed; typed = '';
    c ? watch(c.open, c.name) : toast(`Aucune chaîne ne porte le numéro ${asked}.`, true);
  }, 1400);
}

/** Vrai si l'interface a trouvé quoi fermer ; faux laisse Android quitter l'appli. */
window.__back = () => {
  touched = Date.now();
  if (!ambient.hidden || !sheet.hidden || page.back || page.name !== 'accueil') sounds.play('back');
  if (!ambient.hidden) { closeAmbient(); return true; }
  if (!sheet.hidden) { closeSheet(); return true; }
  if (page.back) { backing = true; try { page.back(); } finally { backing = false; } return true; }
  const last = trail.pop();
  if (last) { backing = true; try { go(last.name, last.arg); } finally { backing = false; } comeBack(last); return true; }
  if (page.name !== 'accueil') { go('accueil'); return true; }
  return false;
};

// ---- Écrans

const PAGES = [['recherche', 'Recherche', 'vert'], ['accueil', 'Accueil', 'jaune'], ['programmes', 'Programmes', 'jaune'], ['pourtoi', 'Pour toi', 'rose'], ['videos', 'YouTube', 'rouge'], ['musique', 'Musique', 'vert'], ['photos', 'Photos', 'rose'], ['meteo', 'Météo', 'bleu'], ['agenda', 'Agenda', 'mandarine'], ['maison', 'Maison', 'jaune'], ['reglages', 'Réglages', 'ivoire']];
let state = { channels: [], reminders: [] }, page = { name: '' }, turn = 0;
const alive = t => t === turn;

let tvVideo = { on: false, full: false, title: '' }; // la vidéo ouverte dans Zappette : en grand, ou dans son coin pendant qu'on navigue
const PINS = ['programmes', 'pourtoi', 'videos', 'musique'], FIXED = ['recherche', 'accueil', 'plus', 'reglages'];
/** Les pages que la personne garde dans le menu ; les autres sont dans « Tout ». */
const pins = () => { const l = String(state.menu || '').split(',').filter(id => PAGES.some(p => p[0] === id) && !FIXED.includes(id)); return l.length ? l : PINS; };
function drawRail() {
  const on = cur && rail.contains(cur) ? cur.dataset.page || 'accueil' : '', mark = $('#mark'), was = rail.dataset.pins, now = pins().join() + (tvVideo.on ? '+' : '');
  if (was === now) return;
  rail.dataset.pins = now;
  for (const r of rail.querySelectorAll('[data-page], [data-now]')) r.remove();
  if (tvVideo.on) rail.append(h('div', { 'data-now': '', style: '--c:var(--rouge)', ok: () => attempt(platform('video', { do: 'full' })), long: () => videoStop() }, icon('play'), h('span', '', 'En lecture')));
  rail.append(...['recherche', 'accueil', ...pins(), 'plus', 'reglages'].map(id => { const [, title, colour] = id === 'plus' ? ['plus', 'Tout', 'mauve'] : PAGES.find(p => p[0] === id); return h('div', { ok: () => { go(id); focusScreen(); }, long: FIXED.includes(id) ? undefined : () => pinSheet(id), 'data-page': id, style: `--c:var(--${colour})`, 'aria-label': title }, icon(id === 'plus' ? 'tout' : id), h('span', '', title)); }));
  if (page.name) markRail();
  if (on) focus(rail.querySelector(`[data-page=${on}]`) || rail.querySelector('[data-page=plus]'));
}
/** Allume dans le menu la page à l'écran ; « Tout » pour celles qui n'y sont pas. */
function markRail() {
  const wanted = { matin: 'accueil', platine: 'musique', fonds: 'musique', claude: 'recherche' }[page.name] || page.name, e = rail.querySelector(`[data-page=${wanted}]`) || rail.querySelector('[data-page=plus]');
  for (const r of rail.querySelectorAll('[data-page]')) r.classList.toggle('here', r === e);
  $('#mark').style.transform = `translateY(${e.offsetTop}px)`;
}
function pinSheet(id) {
  const title = PAGES.find(p => p[0] === id)[1], l = pins(), at = l.indexOf(id);
  const save = (list, said) => { closeSheet(); attempt(api('set', { key: 'menu', value: list.join() }).then(s => { state = s; drawRail(); if (page.name === 'plus') page.state(); toast(said); })); };
  openSheet('', h('h2', '', title), h('p', '', at < 0 ? 'Cette page est dans « Tout ». Tu peux la garder dans le menu.' : 'Cette page est dans ton menu.'), h('div', 'push'), h('div', 'do',
    at > 0 && button('', 'Monter', () => { const n = [...l]; n.splice(at, 1); n.splice(at - 1, 0, id); save(n, `${title} est remontée.`); }),
    at < 0 && button('plus', l.length < 6 ? 'Garder dans le menu' : 'Mettre à la place de ' + PAGES.find(p => p[0] === l[l.length - 1])[1], () => save([...l.slice(0, 5), id], `${title} est dans le menu.`)),
    at >= 0 && l.length > 1 && button('', 'Retirer du menu', () => save(l.filter(x => x !== id), `${title} est maintenant dans « Tout ».`)), button('', 'Fermer', closeSheet)));
}
let wantFocus = false;
drawRail();
function focusScreen() { wantFocus = true; const f = usable(screen)[0]; if (f && screen.$ready) { wantFocus = false; focus(f); } }
/** À appeler par un écran quand son contenu principal est posé. */
function ready(key) { screen.$ready = true; if (wantFocus || !cur || !document.contains(cur)) { wantFocus = false; if (!layer()) refocus(screen, key); } }

/** Pages quittées, de la plus ancienne à la plus récente. L'accueil est la racine : y revenir efface tout. */
const trail = [];
let backing = false;
/** Une recherche, une liste ou une chaîne est une page à part entière : Retour y ramène, comme à un menu. */
const inner = arg => (arg && typeof arg === 'object' && (arg.query || arg.channel || arg.list && (arg.list.uri || arg.list)) || typeof arg === 'string' && arg[0] === '?' && arg || '');
const placeOf = (name, arg) => name + '|' + (name === 'claude' ? '' : inner(arg));
const asks = arg => !!arg && (!!arg.query || arg[0] === '?');
function leaveTrail(id, arg) {
  if (id === 'accueil') { trail.length = 0; return; }
  const to = placeOf(id, arg), here = placeOf(page.name, page.from);
  if (backing || !page.name || to === here || page.name === 'accueil' || page.name === id && (!inner(arg) || asks(arg) && asks(page.from))) return;
  for (let i = trail.length; i--;) if ([to, here].includes(placeOf(trail[i].name, trail[i].arg))) trail.splice(i, 1); // jamais deux fois la même page
  const e = screen.$last && document.contains(screen.$last) ? screen.$last : null, row = e && e.closest('[data-row], .row[data-key]');
  // Une question déjà posée à Claude ne se repose pas au retour.
  trail.push({ name: page.name, arg: page.name === 'claude' ? undefined : page.from, key: e && e.dataset.key, row: row && (row.dataset.row || row.dataset.key) });
  if (trail.length > 8) trail.shift();
}
/** La sélection revient sur ce qui était choisi, dès que la page l'a rechargé. Une touche appuyée entre-temps l'annule. */
function comeBack(last) {
  if (!last.key) return;
  const t = turn, at = touched, end = Date.now() + 4000;
  (function look() {
    if (!alive(t) || touched !== at || layer() || Date.now() > end) return;
    const all = [...screen.querySelectorAll('[data-f]')].filter(e => e.dataset.key === last.key && e.offsetParent !== null);
    const e = all.find(e => { const r = e.closest('[data-row], .row[data-key]'); return (r && (r.dataset.row || r.dataset.key)) === last.row; }) || all[0];
    if (e && screen.$ready) { wantFocus = false; return focus(e); }
    setTimeout(look, 120);
  })();
}

const views = {};
/** L'écran quitté s'efface pendant que le nouveau se pose : jamais d'instant vide entre les deux. */
function fadeOld() {
  if (!screen.firstChild || body.classList.contains('off') || screen.getElementsByTagName('*').length > 1200) return;
  const old = h('div', screen.classList.contains('platine') ? 'platine' : ''), was = $('#old'); old.id = 'old';
  if (was) was.remove();
  // Les éléments eux-mêmes changent de place : les copier coûtait plus cher que le fondu.
  const moved = [...screen.querySelectorAll('.vs, .hs')].map(e => [e, e.scrollLeft, e.scrollTop]).filter(m => m[1] || m[2]);
  old.append(...screen.childNodes); screen.before(old);
  for (const [e, x, y] of moved) e.scrollTo(x, y);
  for (const e of old.querySelectorAll('[data-f]')) { e.removeAttribute('data-f'); e.setAttribute('data-was', ''); }
  setTimeout(() => old.remove(), 220);
}
function go(name, arg) {
  const [id, sub] = ALIAS[name] || [name, arg];
  if (id === 'diaporama') { if (!page.name) go('photos'); return openAmbient(true); }
  if (!views[id]) return;
  if (page.leave) { page.leave(); page.leave = null; }
  if (!sheet.hidden) closeSheet();
  leaveTrail(id, sub === undefined ? arg : sub);
  turn++;
  const again = page.name === id;
  const fromRail = cur && rail.contains(cur);
  page = { name: id, from: sub === undefined ? arg : sub };
  body.className = '';
  body.style.setProperty('--accent', `var(--${(PAGES.find(p => p[0] === id) || [, , id === 'claude' ? 'mandarine' : id === 'matin' ? 'jaune' : id === 'plus' ? 'mauve' : 'vert'])[2]})`);
  fadeOld();
  screen.className = ''; screen.$ready = false; screen.$last = null; screen.className = again ? 'again' : 'in';
  screen.replaceChildren();
  $('#sky').hidden = true;
  markRail();
  if (!fromRail) wantFocus = true;
  views[id](sub === undefined ? arg : sub, turn);
  tell();
}
/** Tient au courant le téléphone qui pilote : la page à l'écran et la musique, une fois les choses posées. */
let tellEnd;
function tell() {
  platform('awake', { on: !ambient.hidden || page.name === 'matin' || watching() });
  clearTimeout(tellEnd);
  tellEnd = setTimeout(() => {
    const m = music.title ? { source: music.source, title: music.title, detail: music.detail, image: /^https:/.test(music.image) ? music.image : '', playing: music.playing, progress: Math.round(played()), duration: music.duration } : null;
    const name = !ambient.hidden ? 'diaporama' : page.name;
    api('here', { page: name === 'fonds' ? 'musique' : name, title: name === 'recherche' && page.arg && page.arg.query || '', music: m, lyrics: songbook.said, sound: name === 'platine' && watching() && state.scene !== 'clip' ? visu.real ? 'real' : 'guess' : '' }).catch(() => {});
  }, 250);
}
const ALIAS = { maintenant: ['programmes', 'now'], soir: ['programmes', 'evening'], demain: ['programmes', 'tomorrow'], films: ['programmes', 'films'], grille: ['programmes', 'grid'] };

let shown = '', backAt = 0, backWait;
/** Peint l'image de fond et ses dégradés en une seule fois : la TV n'a plus qu'une couche opaque à montrer. */
function paintBack(box, i) {
  const g = box.getContext('2d', { alpha: false, willReadFrequently: true }), w = 640, h = 360, k = Math.max(w / i.width, h / i.height) * 1.02;
  const shade = (x0, y0, x1, y1, stops) => { const s = g.createLinearGradient(x0, y0, x1, y1); for (const [at, a] of stops) s.addColorStop(at, `rgba(16, 20, 55, ${a})`); g.fillStyle = s; g.fillRect(0, 0, w, h); };
  if (body.classList.contains('mood')) { // la pochette, réduite à quelques points puis agrandie, donne ses couleurs à l'écran
    const s = document.createElement('canvas'); s.width = 5; s.height = 3; const c = s.getContext('2d'); c.imageSmoothingQuality = 'high'; c.drawImage(i, 0, 0, 5, 3);
    g.imageSmoothingQuality = 'high'; g.filter = 'saturate(1.35)'; g.drawImage(s, -90, -80, w + 180, h + 160); g.filter = 'none';
    shade(0, h, 0, 0, [[0, .9], [.4, .62], [1, .42]]); shade(0, 0, w, 0, [[0, .3], [.55, .1], [1, .4]]); return;
  }
  if (body.classList.contains('wide')) { // l'image garde le côté droit, le texte se pose à gauche
    g.fillStyle = '#101437'; g.fillRect(0, 0, w, h);
    const z = Math.max(520 / i.width, h / i.height); g.drawImage(i, 120 + (520 - i.width * z) / 2, (h - i.height * z) * .2, i.width * z, i.height * z);
    shade(0, 0, w, 0, [[.18, 1], [.34, .88], [.56, .5], [.76, .12], [1, 0]]); shade(0, h, 0, 0, [[.1, 1], [.3, .84], [.62, 0]]); return;
  }
  if (i.width < 300) g.filter = 'blur(12px)'; // une petite pochette agrandie montrerait ses carrés
  g.drawImage(i, (w - i.width * k) / 2, (h - i.height * k) * .22, i.width * k, i.height * k);
  g.filter = 'none';
  shade(0, h, 0, 0, [[.12, 1], [.42, .9], [.78, 0]]);
  shade(0, 0, w, 0, [[.08, .96], [.45, .72], [.75, .3], [1, .55]]);
}
function backdrop(url, now) {
  clearTimeout(backWait);
  body.classList.toggle('plain', !url);
  const look = url + (body.classList.contains('wide') ? '|wide' : body.classList.contains('mood') ? '|mood' : ''); // la même image se peint autrement selon l'écran
  if (!url || look === shown) { if (!url) shown = ''; return; }
  const spare = Array.isArray(now) ? now[0] : '';
  // On attend que la sélection se pose : charger chaque photo survolée ferait ramer la TV.
  backWait = setTimeout(() => {
    const i = new Image(); i.referrerPolicy = 'no-referrer';
    i.onload = () => {
      if (body.classList.contains('plain')) return;
      const both = $('#back').children; backAt ^= 1; const top = both[backAt], under = both[backAt ^ 1];
      paintBack(top, i); top.className = 'on top'; under.className = 'on';
      clearTimeout(backdrop.end); backdrop.end = setTimeout(() => { under.className = ''; }, 450); shown = look;
    };
    i.onerror = () => { if (spare) backdrop(spare, true); };
    i.src = url;
  }, now === true ? 0 : 450);
}

let closeSheet = function () { sheet.hidden = true; sheet.replaceChildren(); const b = sheet.$from; sheet.$from = null; if (b && document.contains(b)) focus(b); else if (b) refocus(screen, b.dataset.key); };
function openSheet(photo, ...kids) {
  const fresh = sheet.hidden;
  if (fresh) { sheet.$from = cur; sheet.replaceChildren(); sounds.play('open'); }
  const kept = !fresh && cur && sheet.contains(cur) ? cur.dataset.key : null;
  sync(sheet, [h('div', 'panel', photo ? h('div', { class: 'photo', style: `background-image:url("${photo.replace(/["\\\n]/g, '')}")` }) : null, h('div', 'body', kids))]);
  sheet.hidden = false;
  if (kept) refocus(sheet, kept); else focus(usable(sheet)[0]);
}

const button = (name, text, ok, cls = '') => h('div', { class: 'pill ' + cls, ok }, name && icon(name), text);
function guideTo(title, text) { return h('div', 'empty', h('h2', '', title), h('p', '', text), button('reglages', 'Ouvrir les réglages', () => go('reglages'))); }

// ---- Émissions

function watch(open, name) {
  if (!open) return toast(`${name} ne s'ouvre pas dans OQEE.`, true);
  radioStop();
  toast(`${name}, c'est parti.`);
  attempt(platform('channel', { url: open }));
}
const running = s => s.start && s.start <= Date.now() && s.end > Date.now();
const progress = s => Math.max(0, Math.min(1, (Date.now() - s.start) / (s.end - s.start)));
const bar = v => h('div', 'bar', h('i', { style: `transform:scaleX(${v.toFixed(3)})` }));
const KIND = { film: 'Film', telefilm: 'Téléfilm', serie: 'Série', documentaire: 'Documentaire', sport: 'Sport', musique: 'Musique', journal: 'Info', magazine: 'Magazine', divertissement: 'Divertissement', jeunesse: 'Jeunesse', jeu: 'Jeu' };
function when(s) {
  if (!s.start) return '';
  if (running(s)) return `Encore ${Math.max(1, Math.round((s.end - Date.now()) / 60000))} min`;
  const d = midnight(s.start) - midnight(Date.now());
  return (d >= 864e5 ? 'Demain, ' : '') + s.from + ' à ' + s.to;
}

function card(s, seen, more = {}) {
  const live = running(s);
  return h('div', { class: 'card', 'data-key': s.number + ':' + (s.start || 0), ok: () => live || !s.title ? watch(s.open, s.channel) : showSheet(s), long: () => showSheet(s), seen: () => seen && seen(s) },
    h('div', 'in', s.image && picture(s.image)), chip(s.channel), s.favorite && h('span', 'fav', icon('heart')), reminded(s) && h('span', 'bell', icon('bell')),
    h('div', 'txt', h('b', 'two', s.title || s.channel), h('small', '', more.time === false ? '' : live ? '' : s.start ? when(s) : 'Programme inconnu')), live && bar(progress(s)));
}

const reminded = s => state.reminders.some(r => r.id === s.channel + ':' + s.start);
function remind(s) {
  attempt(api('remind', { channel: s.channel, title: s.title, start: s.start }).then(text => { toast(text); const name = page.name, arg = page.arg; closeSheet(); go(name, arg); }));
}
function showSheet(s) {
  const live = running(s);
  const go = film => () => { closeSheet(); film ? evening(() => watch(s.open, s.channel)) : watch(s.open, s.channel); };
  openSheet(s.cover, h('div', 'gap'), h('div', '', chip(s.channel)), h('h2', 'two', s.title || s.channel),
    h('div', '', h('b', '', [when(s), KIND[s.category]].filter(Boolean).join(', ') + ' '), stars(s.rating)),
    s.description && h('p', { class: 'three', style: '-webkit-line-clamp:4' }, s.description), s.credits && h('p', 'two', h('small', '', s.credits)), h('div', 'push'),
    h('div', 'do', !live && s.start > Date.now() && button('bell', reminded(s) ? 'Retirer le rappel' : 'Me le rappeler', () => remind(s)), button('play', live ? 'Regarder' : `Mettre ${s.channel}`, go(false)), live && state.house && button('film', 'Soirée film, lumières baissées', go(true)),
      button('heart', s.favorite ? 'Retirer des favorites' : 'Mettre dans les favorites', () => attempt(api('favorite', { number: s.number }).then(n => { state = n; s.favorite = !s.favorite; const name = page.name, arg = page.arg; closeSheet(); go2(name, arg); })))));
}
const go2 = (name, arg) => go(name, arg);

/** « Soirée film » : baisse les lumières, puis ouvre. Elles remontent pendant une pause et reviennent à la fin. */
async function evening(open) {
  try {
    state.evening = await api('evening', { on: true });
    // Sans cet accès, la TV ne voit pas les pauses des autres applis : autant le dire une fois.
    const follows = await platform('evening').catch(() => true);
    await open();
    if (follows === false && !evening.told) { evening.told = true; toast('Les lumières reviendront quand tu rouvriras Zappette. Pour qu\'elles suivent aussi les pauses, vois « Soirée film » dans les réglages.'); }
  } catch (e) { toast(e.message, true); }
}
const eveningOff = () => attempt(api('evening', { on: false }).then(on => { state.evening = on; toast('Les lumières reviennent.'); if (page.minis) page.minis(); }));

function headline(s, label) {
  return [h('div', 'top', chip(s.channel), label), h('h1', '', s.title || s.channel),
    h('div', 'meta', h('span', '', [when(s), KIND[s.category]].filter(Boolean).join(', ')), stars(s.rating), running(s) && bar(progress(s))), h('p', 'two', s.description || (s.next ? 'Ensuite : ' + s.next : ''))];
}

// ---- Tout : chaque page en grand

views.plus = async () => {
  backdrop('');
  const box = h('div', 'tout');
  const draw = () => sync(box, [...PAGES.filter(([id]) => !FIXED.includes(id)), ['matin', 'Matin', 'jaune'], ['claude', 'Claude', 'mandarine']].map(([id, title, colour]) => h('div', { class: 'gros', 'data-key': 'p-' + id, style: `--c:var(--${colour})`, ok: () => go(id), long: PAGES.some(p => p[0] === id) ? () => pinSheet(id) : undefined }, icon(id === 'matin' ? 'radio' : id), h('b', '', title), pins().includes(id) && h('small', '', 'Épinglé'))));
  screen.append(h('div', 'bandeau', h('h1', '', 'Tout')), box); page.state = draw; draw(); ready();
};

// ---- Accueil

views.accueil = async (arg, t) => {
  const hero = h('div', 'hero'), rows = h('div', { class: 'vs', style: 'top:306px', 'data-snap': 1 }), clock = h('div', { id: 'clock' }, h('b'), h('small'));
  const minis = h('div', 'minis');
  screen.append(hero, clock, minis, rows);
  tick();
  const seen = label => s => { swapHero(hero, headline(s, label)); backdrop(s.cover); };
  const row = (title, key, shape, on = true) => { const r = h('div', { class: 'row', 'data-row': key }, h('h3', '', title), h('div', 'hs', ghosts(shape))); r.hidden = !on; rows.append(r); return r; };
  hero.append(h('div', 'ghost line'), h('div', 'ghost title'), h('div', 'ghost line long'), h('div', 'ghost line'));
  const now = row('En ce moment', 'now', 'card'), night = row('À voir ce soir', 'night', 'card'), apps = row('Applis', 'apps', 'cover'), films = row('Dans tes abonnements', 'films', 'poster', state.films), tubes = row('YouTube, à reprendre', 'tubes', 'card', false);
  const fill = (r, cards) => { sync(r.lastElementChild, cards); r.hidden = !cards.length; };
  api('videos').then(v => alive(t) && fill(tubes, v.resume.map(x => videoCard(x)))).catch(() => {});
  drawMinis(minis);
  page.minis = () => drawMinis(minis);
  let first = null;
  const loadNow = () => api('shows', { when: 'now' }).then(l => {
    if (!alive(t)) return;
    const key = cur && now.contains(cur) ? cur.dataset.key : null;
    fill(now, l.filter(s => s.title).map(s => card(s, seen('En ce moment'))));
    if (!first) { first = l.find(s => s.title); if (first) seen('En ce moment')(first); }
    if (key || !screen.$ready) { if (!screen.$ready) wantFocus = wantFocus || !cur || !rail.contains(cur); const f = now.querySelector('.card'); if (key) refocus(now, key, f); else { screen.$ready = true; if (wantFocus && !layer()) { wantFocus = false; focus(f || usable(screen)[0]); } } }
  });
  loadNow().catch(e => { if (alive(t)) { hero.replaceChildren(h('h1', '', 'Bonjour'), h('p', '', e.message)); ready(); } });
  api('shows', { when: 'picks' }).then(l => alive(t) && fill(night, l.map(s => card(s, seen('Ce soir'))))).catch(() => { night.hidden = true; });
  if (state.films) api('films', { kind: '' }).then(l => { const you = l.rows.find(r => r.key === 'you') || l.rows[0]; if (!alive(t)) return; films.hidden = !you; if (you) fill(films, you.items.map(f => poster(f, f => { swapHero(hero, filmLine(f)); backdrop(f.cover); }))); }).catch(() => { films.hidden = true; });
  platform('apps').then(l => alive(t) && fill(apps, (l || []).map(a => { const c = h('div', { class: 'cover', 'data-key': a.pkg, ok: () => { radioStop(); attempt(platform('open', { pkg: a.pkg })); } }, h('div', 'pic logo'), h('b', 'cut', a.name)); logoIn(c.firstChild, 'app', a.name, icon('programmes')); return c; }))).catch(() => { apps.hidden = true; });
  page.minute = () => loadNow().catch(() => {});
};

function mini(name, colour, lead, title, detail, target) { return h('div', { class: 'mini', 'data-key': target, style: `--c:var(--${colour})`, ok: () => go(target) }, lead || icon(name), h('div', '', h('b', 'cut', title), h('small', 'cut', detail))); }
function drawMinis(box) {
  const list = [];
  if (state.update) list.push(mini('reglages', 'ivoire', icon('refresh'), `Version ${state.update} prête`, 'À installer dans les réglages', 'reglages'));
  const w = store.weather, e = nextEvent(), dawn = new Date().getHours();
  if (dawn >= 5 && dawn < 11) list.push(mini('matin', 'jaune', icon('radio'), 'Matin', 'Météo, agenda et RTL2', 'matin'));
  if (w) list.push(mini('meteo', 'bleu', sky(w.code, w.day), `${w.temp}° ${label(w.code)}`, `${w.city}, de ${w.days[0].min}° à ${w.days[0].max}°`, 'meteo'));
  if (e) list.push(mini('agenda', 'mandarine', null, e.title, whenEvent(e), 'agenda'));
  else list.push(mini('agenda', 'mandarine', null, state.calendars ? 'Rien de prévu' : 'Ton agenda ici', state.calendars ? 'Agenda libre' : 'À relier dans les réglages', state.calendars ? 'agenda' : 'reglages'));
  if (state.evening) list.unshift(h('div', { class: 'mini', 'data-key': 'evening', style: '--c:var(--jaune)', ok: eveningOff }, icon('film'), h('div', '', h('b', 'cut', 'Soirée film en cours'), h('small', 'cut', 'OK pour rallumer'))));
  if (music.title) { const m = mini('musique', 'vert', disc(music.tiny || music.image), music.title, music.detail, 'platine'); m.classList.toggle('playing', music.playing); list.push(m); }
  else list.push(mini('musique', 'vert', null, 'Musique', state.spotify ? 'Tes playlists et les radios' : 'Radios et Spotify', 'musique'));
  if (state.house) { const lit = (store.home ? store.home.devices : []).filter(d => d.light && d.on).length; list.push(mini('maison', 'jaune', null, 'Maison', lit ? `${lit} lumière${lit > 1 ? 's' : ''} allumée${lit > 1 ? 's' : ''}` : 'Lumières éteintes', 'maison')); }
  sync(box, list.slice(0, 4));
  if (cur && !document.contains(cur) && !layer()) focus(usable(box)[0]);
}

// ---- Recherche unique : chaînes, programmes, films, vidéos et musique, à la voix ou au clavier

const past = [], TO_CLAUDE = /\?\s*$|^(conseille|propose|recommande|raconte|explique|dis[- ]moi|qu'est-ce|est-ce|j'ai envie|je cherche|quels? films?|quelles? s[ée]ries?|que regarder|quoi regarder)\b/i;
/** Micro, ou clavier si la TV ne sait pas écouter. */
async function hear(title) { try { return (await platform('voice', { title }) || '').trim(); } catch (e) { toast(e.message, true); return (await platform('ask', { title }).catch(() => '') || '').trim(); } }
const write = title => platform('ask', { title }).then(x => (x || '').trim()).catch(() => '');
function seek(q) { if (!q) return; state.mac && TO_CLAUDE.test(q) ? go('claude', { text: q }) : go('recherche', { query: q }); }
const speakPill = () => { const b = button('mic', 'Parler', async () => seek(await hear('Dis un film, une chaîne, une envie'))); b.dataset.key = 'speak'; return b; };
const writePill = () => { const b = button('pen', 'Écrire', async () => seek(await write('Que cherches-tu ?'))); b.dataset.key = 'write'; return b; };

views.recherche = async (arg, t) => {
  const query = arg && arg.query;
  page.arg = arg;
  if (!query) {
    backdrop('');
    const ideas = past.length ? past : ['Arte', 'un film de Miyazaki', 'avec Omar Sy', 'documentaire océan', 'jazz'];
    screen.append(h('div', 'ask', h('h1', '', 'Que cherches-tu ?'), h('p', '', 'Une chaîne, un film, une personne, une vidéo ou une chanson : tout se cherche d\'un coup.'),
      h('div', 'pills', speakPill(), writePill(), button('claude', 'Demander à Claude', () => go('claude'))),
      h('h3', '', past.length ? 'Tes dernières recherches' : 'Par exemple'), h('div', 'past', ideas.map(q => h('div', { class: 'pill', 'data-key': 'q-' + q, ok: () => seek(q) }, icon('search'), h('span', '', q))))));
    return ready('speak');
  }
  if (!trail.length) page.back = () => go('recherche');
  const at = past.indexOf(query); if (at >= 0) past.splice(at, 1); past.unshift(query); past.length = Math.min(past.length, 8);
  const hero = h('div', 'hero low'), box = h('div', { class: 'vs', style: 'top:248px', 'data-snap': 1 });
  screen.append(h('div', 'tabs pills', speakPill(), writePill(), h('div', { class: 'pill here', 'data-key': 'query', ok: async () => seek(await write('Que cherches-tu ?')) }, icon('search'), h('span', 'cut', query)), state.mac && button('claude', 'Demander à Claude', () => go('claude', { text: query }))), hero, box);
  hero.append(h('div', 'ghost title'), h('div', 'ghost line long'), h('div', 'ghost line'));
  const dummy = ghostRow('Je cherche partout…', 'card'); box.append(dummy);
  const slots = Array.from({ length: 5 }, () => h('div', '')); box.append(...slots);
  let found = 0, auto = null;
  const show = (slot, list) => {
    const rows = list.filter(r => r.kids.length);
    if (!alive(t) || !rows.length) return;
    // Une réponse tardive ne pousse pas ce qui est déjà regardé ; si personne n'a bougé, la meilleure rangée reste devant.
    const moved = auto && cur !== auto, before = moved ? cur.getBoundingClientRect().top : 0;
    found += rows.length; dummy.remove();
    slots[slot].append(...rows.map(r => h('div', 'row', h('h3', '', r.title), h('div', 'hs', r.kids))));
    const first = usable(box)[0];
    if (!screen.$ready) { if (first && first.$seen) first.$seen(); screen.$ready = true; if (wantFocus && !layer()) { wantFocus = false; focus(first); auto = first; } }
    else if (auto && !moved && first !== auto && !layer()) { box.scrollTop = 0; focus(first); auto = first; }
    else if (moved && box.contains(cur)) box.scrollTop += cur.getBoundingClientRect().top - before;
  };
  const line = (title, detail, text, cover) => () => { swapHero(hero, [h('h1', 'two', title), h('div', 'meta', detail), text && h('p', 'two', text)]); backdrop(cover || ''); };
  const film = f => { swapHero(hero, filmLine(f)); backdrop(f.cover); };
  const song = (x, round) => { const c = cover(x, () => openItem(x), round ? 'round' : ''); c.$seen = line(x.title, x.detail || (round ? 'Artiste' : ''), '', x.image); return c; };
  await Promise.all([
    recall('guideFind', { query }).then(r => show(0, [{ title: 'Chaînes', kids: r.channels.map(s => card(s, s => line(s.title || s.channel, `Sur ${s.channel}, en ce moment`, s.description, s.cover)())) }, { title: 'À la télé d\'ici demain soir', kids: r.shows.map(s => card(s, s => line(s.title, `Sur ${s.channel}, ${when(s)}`.replace(', Demain', ', demain'), s.description, s.cover)())) }])),
    state.films ? recall('look', { query }).then(l => show(1, l.map(r => ({ title: r.title, kids: r.items.map(f => poster(f, film)) })))) : null,
    recall('videosSearch', { query }).then(l => show(2, [{ title: 'YouTube', kids: l.slice(0, 16).map(v => { const c = videoCard(v); c.$seen = line(v.title, [v.channel, v.info, v.length].filter(Boolean).join(', '), '', v.image); return c; }) }])),
    state.spotify ? recall('musicSearch', { query }).then(r => show(3, [{ title: 'Artistes', kids: r.artists.map(x => song(x, true)) }, { title: 'Titres', kids: r.tracks.map(x => song(x)) }, { title: 'Albums et playlists', kids: [...r.albums, ...r.playlists].map(x => song(x)) }])) : null,
  ].map(p => p && p.catch(() => {})));
  if (!alive(t) || found) return;
  dummy.remove(); backdrop('');
  hero.replaceChildren(h('h1', 'two', 'Rien trouvé'), h('p', '', `Aucune chaîne, aucun titre et aucune vidéo pour « ${query} ». Essaie avec moins de mots${state.mac ? ', ou demande à Claude' : ''}.`));
  ready('speak');
};

// ---- Questions à Claude, posées par le Mac

const chat = [], early = {};
/** Question et réponse venues du téléphone : on les montre sans les reposer. */
function said(o) {
  let c = o.turn && phoneTurn(o.turn);
  if (c) { clearTimeout(c.late); Object.assign(c, { a: o.a, n: o.id, films: early[o.id] || [], failed: '' }); }
  else if (o.stay) return;
  else c = chat.find(x => x.phone && x.q === o.q && x.a === o.a);
  if (!c) { c = { q: o.q, a: o.a, n: o.id, films: early[o.id] || [], phone: true }; chat.splice(asking ? chat.length - 1 : chat.length, 0, c); if (chat.length > 12) chat.shift(); }
  if (o.stay && page.name !== 'claude') return;
  if (page.name !== 'claude') go('claude');
  page.talk(c);
}
/** Question du téléphone encore sans réponse. */
const phoneTurn = turn => chat.find(x => x.phone && x.turn === turn && !x.a);
/** Le téléphone vient de poser une question à Claude : elle s'affiche tout de suite, avec l'attente. */
function asked(o) {
  const c = { q: o.q, n: o.turn, turn: o.turn, step: '', phone: true };
  chat.splice(asking ? chat.length - 1 : chat.length, 0, c); if (chat.length > 12) chat.shift();
  c.late = setTimeout(() => askedMore({ do: 'askFail', turn: o.turn, text: 'Le téléphone n\'a pas envoyé la réponse.' }), 16 * 60000); // pas d'attente sans fin
  if (!sheet.hidden) closeSheet();
  if (page.name !== 'claude') go('claude');
  page.talk(c);
}
/** Ce que Claude cherche, ou ce qui l'a arrêté. */
function askedMore(o) {
  const c = phoneTurn(o.turn); if (!c || c.failed) return;
  if (o.do === 'askFail') { clearTimeout(c.late); c.failed = o.text; if (page.films) page.films(); return; }
  c.step = o.text;
  const s = page.name === 'claude' && screen.querySelector(`.step[data-turn="${c.turn}"] span`); if (s) s.textContent = o.text;
}
/** Claude a ouvert une autre appli : la question n'attend plus à l'écran, sa réponse la ramènera s'il le faut. */
function askedLeft() {
  const left = chat.filter(x => x.phone && !x.a && !x.failed); if (!left.length) return;
  for (const c of left) { clearTimeout(c.late); chat.splice(chat.indexOf(c), 1); }
  if (page.films) page.films();
}
function saidFilms(o) {
  const c = chat.find(x => x.n === o.id);
  if (!c) { early[o.id] = o.films; return; }
  c.films = o.films;
  if (page.films) page.films();
}
let asking = false;
/** Claude répond parfois en Markdown : la TV n'en montre que les mots. */
const TAG = /\s*\[(cha[iî]ne|vid[ée]o|musique|page)\s*:\s*([^\]\n]{1,80})\]/gi, flat = s => String(s).normalize('NFD').replace(/[^\p{L}\p{N}]/gu, '').toLowerCase();
/** Ce qu'une ligne de Claude permet d'ouvrir : un film reconnu, une chaîne, une vidéo, une musique, une page ou un titre à chercher. Rien ne part sans un appui sur OK. */
function linksOf(line, films) {
  const out = [], cited = [...line.matchAll(/«\s*([^»]{1,120}?)\s*»(?:\s*\((\d{4})\))?/g)];
  const film = title => (films || []).find(f => { const a = flat(f.title), b = flat(title); return a === b || a.length > 5 && b.length > 5 && (a.includes(b) || b.includes(a)); });
  const text = line.replace(TAG, (_, kind, words) => {
    const k = flat(kind), w = words.trim();
    if (k === 'chaine') { const c = state.channels.find(c => flat(c.name) === flat(w)); if (c) out.push({ icon: 'programmes', name: 'Mettre ' + c.name, ok: () => watch(c.open, c.name) }); }
    else if (k === 'video') out.push({ icon: 'videos', name: 'Vidéos : ' + w, ok: () => go('videos', { query: w }) });
    else if (k === 'musique') out.push({ icon: 'musique', name: w, ok: () => (state.spotify ? go('musique', { query: w }) : go('musique')) });
    else { const id = flat(w), p = PAGES.find(p => p[0] === id || flat(p[1]) === id), to = p ? p[0] : ALIAS[id] ? id : ''; if (to) out.push({ icon: ALIAS[to] ? ALIAS[to][0] : to, name: p ? p[1] : 'Programmes', ok: () => go(to) }); }
    return '';
  }).trim();
  for (const [, title, year] of cited) { const f = film(title); if (f) out.unshift({ icon: 'pourtoi', name: f.title, ok: () => showFilm(f) }); else if (year || !out.length) out.push({ icon: 'recherche', name: `Chercher « ${title} »`, ok: () => go('recherche', { query: title }) }); }
  return { text, out };
}
function openLinks(l) { if (l.length === 1) return l[0].ok(); openSheet('', h('h2', '', 'Qu\'est-ce que je t\'ouvre ?'), h('div', 'push'), h('div', 'do', l.slice(0, 5).map(x => button(x.icon, x.name, () => { closeSheet(); x.ok(); })))); }
const plain = x => x.replace(/```[\s\S]*?(```|$)/g, '').replace(/\[([^\]]+)\]\([^)]+\)/g, '$1').replace(/^\s*#+\s*/gm, '').replace(/^\s*[-*]\s+/gm, '• ').replace(/\*\*|__|`/g, '').split(/\n+/).map(l => l.trim()).filter(Boolean);
views.claude = async (arg, t) => {
  backdrop('');
  if (!trail.length) page.back = () => go('recherche');
  if (!state.mac && !chat.length) { screen.append(guideTo('Claude répond par ton Mac', 'Dans Zappette sur ton téléphone, ouvre Réglages, puis « Zappette sur la TV », et touche « Envoyer ». La TV pourra poser tes questions à Claude.')); return ready(); }
  const say = async (get) => { const q = await get(); if (q) put(q); };
  const top = h('div', 'bandeau', h('h1', '', 'Claude'), h('div', 'pills', button('mic', 'Parler', () => say(() => hear('Pose ta question à Claude'))), button('pen', 'Écrire', () => say(() => write('Ta question à Claude'))), chat.length > 0 && button('plus', 'Nouvelle conversation', () => { if (asking) return; chat.length = 0; go('claude'); })));
  const box = h('div', { class: 'vs', style: 'top:104px' }), talk = h('div', 'talk'); box.append(talk); screen.append(top, box);
  const seen = f => backdrop(f.cover);
  /** OK sur une ligne qui n'ouvre rien : continuer la conversation. */
  const more = () => openSheet('', h('h2', '', 'Et maintenant ?'), h('p', '', 'Cette ligne ne mène à rien de précis. Demande la suite à Claude.'), h('div', 'push'), h('div', 'do', button('mic', 'Parler', () => { closeSheet(); say(() => hear('Continue avec Claude')); }), button('pen', 'Écrire', () => { closeSheet(); say(() => write('Continue avec Claude')); }), button('', 'Fermer', closeSheet)));
  const turnOf = c => [h('div', 'said', c.q), c.a ? plain(c.a).map((l, i) => { const { text, out } = linksOf(l, c.films); return (text || out.length > 0) && h('div', { class: 'words' + (out.length ? ' opens' : ''), 'data-key': c.n + '-' + i, ok: () => (out.length ? openLinks(out) : more()) }, h('span', '', text || out[0].name), out.length > 0 && icon(out[0].icon)); })
    : h('div', { class: 'step', 'data-turn': c.turn || '', 'data-key': c.failed && c.n + '-again', ok: c.failed ? () => { chat.splice(chat.indexOf(c), 1); put(c.q); } : undefined }, c.failed ? icon('refresh') : loader(), h('span', '', c.failed ? c.failed + ' Appuie sur OK pour réessayer.' : c.step || 'Claude réfléchit…')),
    c.films && c.films.length > 0 && h('div', 'hs', c.films.map(f => poster(f, seen)))];
  const draw = () => {
    if (!alive(t)) return;
    if (!chat.length) return talk.replaceChildren(h('div', 'empty', h('h2', '', 'Une envie, une question ?'), h('p', '', 'Claude connaît tes abonnements et ce que tu as aimé.'), h('div', 'pills', ['Que regarder ce soir en moins de 2 h ?', 'Un film drôle pour toute la famille', 'De quoi parle « Le Bureau des légendes » ?'].map(q => { const b = button('', q, () => put(q)); b.style.marginBottom = '9px'; return b; }))));
    talk.replaceChildren(...chat.flatMap(turnOf).flat(Infinity).filter(Boolean));
  };
  async function put(q) {
    if (asking) return toast('Claude répond encore à la question précédente.');
    const c = { q, n: Date.now(), step: '' }, fresh = !chat.some(x => !x.phone), last = chat[chat.length - 1];
    // Ce qui s'est dit sur le téléphone, le Mac ne le sait pas : la suite le lui rappelle.
    const text = last && last.phone && last.a ? `[Juste avant, sur le téléphone, la personne a demandé « ${last.q} » et Claude a répondu : ${last.a.slice(0, 2500)}]\n${q}` : q;
    chat.push(c); if (chat.length > 12) chat.shift(); asking = true;
    if (alive(t)) { draw(); box.scrollTop = box.scrollHeight; }
    try { const r = await api('claude', { text, fresh }); c.a = r.text || 'Claude n\'a rien répondu.'; c.films = r.films; } catch (e) { c.failed = e.message; }
    asking = false;
    // La réponse arrive peut-être après un aller-retour ailleurs : l'écran du moment se redessine lui-même.
    if (page.talk) page.talk(c); else if (page.name !== 'claude') toast('Claude a répondu.');
  }
  page.talk = c => { draw(); if (!layer()) { const l = usable(talk).filter(e => (e.dataset.key || '').startsWith(c.n + '-')), asked = l[0] && l[0].previousElementSibling; if (asked) box.scrollTop = asked.offsetTop - 6;
    // La première ligne qui s'ouvre, si elle est déjà visible ; sinon le début du texte, à lire d'abord.
    const f = l.find(e => e.classList.contains('opens') && e.getBoundingClientRect().bottom < 500) || l[0]; if (f) focus(f); else box.scrollTop = box.scrollHeight; } };
  /** Les affiches arrivent après le texte : la ligne choisie le reste. */
  page.films = () => { const key = cur && talk.contains(cur) ? cur.dataset.key : '', top = box.scrollTop; draw(); box.scrollTop = top; const e = key && [...talk.querySelectorAll('[data-key]')].find(e => e.dataset.key === key); if (e) focus(e); };
  page.step = text => { const c = chat[chat.length - 1]; if (c && !c.a && !c.failed) { c.step = text; const s = talk.querySelector('.step:last-child span'); if (s) s.textContent = text; } };
  draw(); ready();
  if (arg && arg.text) put(arg.text);
};

// ---- Pour toi : films et séries des abonnements

const ROWS = { you: 'Pour toi', best: 'Les mieux notés', rent: 'À louer', NETFLIX: 'Netflix', PRIME: 'Prime Video', DISNEY: 'Disney+', CANAL: 'Canal+', MAX: 'HBO Max', APPLE: 'Apple TV+', PARAMOUNT: 'Paramount+' };
const KINDS = [['', 'Tout'], ['movie', 'Films'], ['tv', 'Séries']];
const vote = v => v ? h('span', 'vote', icon('star'), String(v).replace('.', ',')) : null;
function swapHero(hero, kids) {
  const put = () => { hero.replaceChildren(...kids.flat(Infinity).filter(Boolean)); hero.animate([{ opacity: 0, transform: 'translateX(8px)' }, { opacity: 1, transform: 'none' }], { duration: 200, easing: 'ease-out' }); };
  clearTimeout(hero.$wait);
  if (!hero.$said) { hero.$said = true; return put(); }
  hero.$wait = setTimeout(put, 140);
}
function filmLine(f) {
  return [h('h1', 'two', f.title), h('div', 'meta', h('span', '', [f.kind === 'tv' ? 'Série' : 'Film', f.year, f.service].filter(Boolean).join(', ')), vote(f.vote)),
    h('p', 'two', f.note ? f.note + ' ' : f.because ? `Parce que tu as aimé « ${f.because} ». ` : '', f.summary || '')];
}
function poster(f, seen) {
  return h('div', { class: 'poster', 'data-key': f.kind + f.id, ok: () => showFilm(f), seen: () => seen && seen(f), 'aria-label': f.title }, h('div', 'pic', h('b', 'three', f.title), f.poster && picture(f.poster), f.soon && h('em', 'soon', f.soon)));
}

views.pourtoi = async (kind = '', t) => {
  page.arg = kind;
  const query = kind.startsWith('?') ? kind.slice(1) : '', hero = h('div', 'hero low');
  const search = async () => { const q = await platform('ask', { title: 'Film ou série' }).catch(() => ''); if (q) go('pourtoi', '?' + q); };
  screen.append(h('div', 'tabs pills', KINDS.map(([id, text]) => h('div', { class: 'pill' + (id === kind ? ' here' : ''), 'data-key': 'kind-' + id, ok: () => go('pourtoi', id) }, text)), h('div', { class: 'pill' + (query ? ' here' : ''), 'data-key': 'kind-search', ok: search }, icon('search'), query || 'Chercher')), hero);
  if (kind && !(query && trail.length)) page.back = () => go('pourtoi', '');
  if (!state.films) {
    backdrop('');
    screen.replaceChildren(guideTo('Tes films et séries, ici', 'Dans Zappette sur ton téléphone, ouvre Réglages, puis « Zappette sur la TV », et touche « Envoyer ». La TV reprend tes abonnements et ce que tu as aimé.'));
    return ready();
  }
  const seen = f => { swapHero(hero, filmLine(f)); backdrop(f.cover); };
  const dummy = h('div', { class: 'vs', style: 'top:268px' }, ghostRow('Un instant…', 'poster', 8), ghostRow('', 'poster', 8)); screen.append(dummy);
  hero.append(h('div', 'ghost title'), h('div', 'ghost line long'), h('div', 'ghost line'));
  try {
    let rows;
    if (query) rows = [{ title: `« ${query} »`, items: await recall('filmsSearch', { query }) }];
    else {
      const l = await api('films', { kind });
      rows = l.rows.map(r => ({ title: r.key === 'you' && !l.tuned ? 'Très appréciés' : ROWS[r.key] || r.key, items: r.items }));
      const kept = l.kept.filter(f => !kind || f.kind === kind);
      if (kept.length) rows.splice(1, 0, { title: 'Ta liste', items: kept });
      const mine = kind === 'movie' ? [] : await api('series').catch(() => []);
      if (mine.length) rows.splice(1, 0, { title: 'Séries suivies', items: mine });
    }
    rows = rows.filter(r => r.items.length);
    if (!alive(t)) return;
    if (!rows.length) throw new Error(query ? 'Aucun titre ne correspond.' : 'Aucune idée pour le moment.');
    dummy.remove();
    screen.append(h('div', { class: 'vs', style: 'top:268px', 'data-snap': 1 }, rows.map(r => h('div', 'row', h('h3', '', r.title), h('div', 'hs', r.items.map(f => poster(f, seen))))), h('small', 'credit', 'Données : TMDB et JustWatch. Zappette utilise TMDB sans être approuvée ni certifiée par TMDB.')));
    seen(rows[0].items[0]);
    screen.$ready = true; if (wantFocus && !layer()) { wantFocus = false; focus(screen.querySelector('.poster')); }
  } catch (e) { if (alive(t)) { dummy.remove(); backdrop(''); hero.replaceChildren(h('h1', '', 'Pour toi'), h('p', '', e.message)); ready('kind-' + (query ? 'search' : kind)); } }
};

async function showFilm(f) {
  const base = { kind: f.kind, id: f.id, title: f.title, poster: f.poster, cover: f.cover };
  let film = f, full = false, failed = '';
  const mark = (what, on) => () => attempt(api('filmMark', Object.assign({ what, on }, base)).then(text => {
    toast(text);
    if (what === 'like' || what === 'no') film.taste = on ? what : ''; else film[what === 'keep' ? 'kept' : 'seen'] = on;
    draw();
  }));
  const draw = () => {
    const offers = full ? film.offers : [], mine = offers.filter(o => o.mine && o.how === 'in'), others = offers.filter(o => !o.mine && o.how === 'in'), rent = offers.filter(o => o.how === 'rent');
    const act = (id, name, text, ok) => { const b = button(name, text, ok); b.dataset.key = id; return b; };
    const start = o => (radioStop(), attempt(platform('watch', { title: film.title, service: o.name }).then(text => toast(text))));
    openSheet(f.cover || f.poster, h('div', 'gap'), h('h2', 'two', film.title),
      h('div', '', h('b', '', [film.kind === 'tv' ? 'Série' : 'Film', film.year, film.length, film.genres].filter(Boolean).join(', ') + ' '), vote(film.vote)),
      h('p', { class: 'three', style: '-webkit-line-clamp:5' }, film.summary || 'Pas de résumé en français.'),
      full && (film.by || film.cast.length > 0) && h('p', 'two', h('small', '', [film.by && 'De ' + film.by, film.cast.length && 'Avec ' + film.cast.slice(0, 4).map(p => p.name).join(', ')].filter(Boolean).join('. '))),
      full && !mine.length && h('p', 'two', others.length ? 'Inclus dans ' + others.slice(0, 3).map(o => o.name).join(', ') + ', hors de tes abonnements.' : rent.length ? 'À louer sur ' + rent.slice(0, 3).map(o => o.name).join(', ') + '.' : 'Sur aucune plateforme en France pour le moment.'),
      failed && h('p', '', failed), h('div', 'push'),
      h('div', 'do', mine.slice(0, 2).map(o => act('in-' + o.name, 'play', 'Regarder sur ' + o.name, () => start(o))),
        full && state.house && mine.length > 0 && act('evening', 'film', 'Soirée film, lumières baissées', () => evening(() => start(mine[0]))),
        full && film.trailer && act('trailer', 'film', 'Bande-annonce', () => { radioStop(); attempt(platform('play', { load: { queue: [{ id: film.trailer, title: film.title, info: 'Bande-annonce', image: film.cover }], index: 0, trailer: true, sounds: state.sounds } })); }),
        full && film.kind === 'tv' && act('follow', film.followed ? 'check' : 'bell', film.followed ? 'Série suivie' : 'Suivre les épisodes', () => attempt(api('seriesFollow', base).then(text => { toast(text); film.followed = !film.followed; draw(); }))),
        full ? act('keep', film.kept ? 'check' : 'plus', film.kept ? 'Dans ta liste' : 'Garder pour plus tard', mark('keep', !film.kept)) : failed ? button('', 'Fermer', closeSheet) : h('div', { class: 'pill quiet', ok: () => {}, 'aria-label': 'Un instant' }, loader()),
        full && h('div', 'pills', act('like', 'heart', film.taste === 'like' ? 'Aimé' : 'J\'aime', mark('like', film.taste !== 'like')), act('seen', 'check', film.seen ? 'Déjà vu' : 'Vu', mark('seen', !film.seen)), act('no', '', film.taste === 'no' ? 'Écarté' : 'Pas pour moi', mark('no', film.taste !== 'no')))));
  };
  draw();
  const box = sheet, mineNow = film, turnNow = (box.$film = {});
  try { const r = await api('film', { kind: f.kind, id: f.id }); film = Object.assign({}, mineNow, r); full = true; } catch (e) { failed = e.message; }
  if (!box.hidden && box.$film === turnNow) draw();
}

// ---- YouTube

const tube = { rows: null, at: 0 };
function videoCard(v, more = {}) {
  return h('div', { class: 'tube', 'data-key': v.id, ok: () => playVideo(v, more), long: () => videoSheet(v, more), seen: () => more.seen && more.seen(v) },
    h('div', 'pic', picture(v.image), v.length && h('em', '', v.length), v.part > 0 && bar(v.part)), h('b', 'two', v.title), h('small', 'cut', [v.channel, v.info].filter(Boolean).join(', ')));
}
function playVideo(v, more = {}, fromStart) {
  radioStop();
  const queue = more.queue || [v];
  attempt(platform('play', { load: { queue, index: Math.max(0, queue.findIndex(x => x.id === v.id)), at: fromStart || v.part > .94 ? 0 : v.at || 0, sounds: state.sounds } }));
}
function videoSheet(v, more = {}) {
  const say = p => attempt(p.then(text => { toast(text); closeSheet(); if (page.shown) page.shown(); }));
  api('videos').then(mine => {
    const lists = mine.lists.filter(l => l.own), followed = mine.channels.some(c => c.id === v.channelId), act = (key, name, text, ok) => { const b = button(name, text, ok); b.dataset.key = key; return b; };
    openSheet(v.image, h('div', 'gap'), h('h2', 'two', v.title), h('p', '', [v.channel, v.info, v.length].filter(Boolean).join(', ')), h('div', 'push'),
      h('div', 'do', act('play', 'play', v.at > 10 ? 'Reprendre à ' + clock(v.at * 1000) : 'Regarder', () => { closeSheet(); playVideo(v, more); }), v.at > 10 && act('zero', 'refresh', 'Depuis le début', () => { closeSheet(); playVideo(v, more, true); }),
        state.house && act('evening', 'film', 'Soirée film, lumières baissées', () => { closeSheet(); evening(() => playVideo(v, more)); }),
        lists.slice(0, 4).map(l => act('l' + l.id, l.ids.includes(v.id) ? 'check' : 'plus', l.name, () => say(api('videoKeep', { video: v, list: l.id })))),
        act('new', 'plus', 'Nouvelle playlist', async () => { const name = await platform('ask', { title: 'Nom de la playlist' }).catch(() => ''); if (name) say(api('listNew', { name, video: v }).then(() => `Ajoutée à « ${name} ».`)); }),
        v.channelId && act('follow', 'heart', followed ? 'Ne plus suivre la chaîne' : 'Suivre la chaîne', () => { tube.rows = null; say(api('videoFollow', { id: v.channelId, name: v.channel })); }),
        v.part > 0 && act('forget', '', 'Retirer de « Reprendre »', () => say(api('videoForget', { id: v.id })))));
  }).catch(e => toast(e.message, true));
}
const listCard = (l, open) => h('div', { class: 'tube', 'data-key': 'list-' + l.id, ok: () => open(l), long: () => l.id !== 'later' && openSheet(l.image, h('div', 'gap'), h('h2', 'two', l.name), h('p', '', l.own ? 'Cette playlist existe seulement sur la TV.' : 'La playlist reste sur YouTube.'), h('div', 'push'), h('div', 'do', button('', 'Garder', closeSheet), button('', 'Retirer de la TV', () => attempt(api('listDelete', { id: l.id }).then(text => { toast(text); closeSheet(); if (page.shown) page.shown(); }))))) },
  h('div', 'pic pile', l.image ? picture(l.image) : icon('videos'), h('em', '', l.count + (l.count > 1 ? ' vidéos' : ' vidéo'))), h('b', 'two', l.name));

views.videos = async (arg, t) => {
  const a = typeof arg === 'object' && arg || {};
  const look = async () => { const q = await platform('ask', { title: 'Chercher dans YouTube' }).catch(() => ''); if (q) go('videos', { query: q }); };
  backdrop('');
  const seen = v => backdrop(`https://i.ytimg.com/vi/${v.id}/hq720.jpg`, [v.image]);
  if (a.query || a.list || a.channel) {
    if (!trail.length) page.back = () => go('videos');
    const title = h('h1', 'cut', a.title || a.query), tools = h('div', 'pills', a.query && button('search', 'Chercher', look)), box = h('div', { class: 'vs', style: 'top:96px' }, h('div', 'cards tubes', ghosts('tube', 8)));
    screen.append(h('div', 'bandeau', title, tools), box);
    try {
      const r = a.query ? { items: await recall('videosSearch', { query: a.query }) } : a.list ? await api('videosList', { id: a.list }) : { items: await recall('videosChannel', { id: a.channel }) };
      if (!alive(t)) return;
      if (!r.items.length) throw new Error(a.list ? 'Cette playlist est vide. Reste appuyé sur OK sur une vidéo pour l\'ajouter.' : 'Aucune vidéo trouvée.');
      if (a.list) tools.append(button('play', 'Tout lire', () => playVideo(r.items[0], { queue: r.items })), button('shuffle', 'Au hasard', () => { const q = [...r.items].sort(() => Math.random() - .5); playVideo(q[0], { queue: q }, true); }));
      box.firstChild.replaceChildren(...r.items.map(v => videoCard(v, { queue: a.list ? r.items : null, seen })));
      screen.$ready = true; if (!layer()) { wantFocus = false; focus(box.querySelector('.tube')); }
    } catch (e) { if (alive(t)) { box.firstChild.replaceChildren(h('p', '', e.message)); tools.append(button('refresh', 'Réessayer', () => go('videos', arg))); ready(); } }
    return;
  }
  // Le haut montre en grand ce qui est choisi en bas.
  body.classList.add('wide');
  const own = h('div'), rest = h('div', '', ghostRow('Un instant…', 'tube', 5)), top = h('div', 'show'), tabs = h('div', 'pills tabs');
  let big = null;
  const paint = o => {
    big = o;
    const had = cur && top.contains(cur) ? cur.dataset.key : null, at = v => v.at > 10 && v.part < .94;
    sync(top, [h('h1', 'two', o.title), h('p', 'cut', o.sub), o.part > 0 && bar(o.part), h('div', 'pills', o.acts.map(([key, name, text, ok]) => { const b = button(name, text, ok, key === 'go' ? 'main' : ''); b.dataset.key = key; return b; }))]);
    if (had && !document.contains(cur)) refocus(top, had);
  };
  const grand = (v, more = {}) => ({ id: v.id, title: v.title, sub: [v.channel, v.info, v.length].filter(Boolean).join(', '), part: v.part, acts: [['go', 'play', v.at > 10 && v.part < .94 ? 'Reprendre à ' + clock(v.at * 1000) : 'Regarder', () => playVideo(v, more)], v.at > 10 && v.part < .94 && ['zero', '', 'Depuis le début', () => playVideo(v, more, true)], ['more', 'plus', 'Garder', () => videoSheet(v, more)]].filter(Boolean) });
  const card = v => { const c = videoCard(v); c.$seen = () => { seen(v); paint(grand(v)); }; return c; };
  const box = h('div', { class: 'vs shelf', 'data-snap': 1, 'data-pad': 8 }, own, rest);
  const jump = key => { const r = box.querySelector(`[data-key="${key}"]`); if (r) focus(usable(r)[0]); };
  const drawTabs = m => sync(tabs, [m.resume.length > 0 && button('', 'À reprendre', () => jump('resume')), m.lists.length > 0 && button('', 'Tes playlists', () => jump('lists')), m.channels.length > 0 && button('', 'Tes chaînes', () => jump('channels')), button('', 'Idées', () => jump('r0')), button('search', 'Chercher', look), button('shuffle', 'Autres idées', () => { tube.rows = null; page.fresh = true; ideas(); }), button('videos', 'Ouvrir YouTube', () => { radioStop(); attempt(platform('open', { pkg: 'com.google.android.youtube.tv' })); })].filter(Boolean));
  screen.append(tabs, top, box);
  const line = (key, title, items) => items.length ? h('div', { class: 'row', 'data-key': key }, h('h3', '', title), h('div', 'hs', items)) : null;
  const mine = async () => {
    const m = await api('videos'); if (!alive(t)) return;
    drawTabs(m);
    const list = l => { const open = () => go('videos', { list: l.id, title: l.name }), c = listCard(l, open); c.$seen = () => { if (l.image) backdrop(l.image); paint({ title: l.name, sub: l.count + (l.count > 1 ? ' vidéos' : ' vidéo'), acts: [['go', 'play', 'Ouvrir la playlist', open]] }); }; return c; };
    const channel = c => { const open = () => go('videos', { channel: c.id, title: c.name }); return h('div', { class: 'chan', 'data-key': c.id, style: `--c:var(--${TINTS[[...c.name].reduce((a, x) => a + x.charCodeAt(0), 0) % 6]})`, ok: open, seen: () => paint({ title: c.name, sub: 'Chaîne suivie', acts: [['go', 'videos', 'Voir ses vidéos', open]] }) }, h('div', 'pic', h('b', '', c.name.charAt(0).toUpperCase())), h('b', 'cut', c.name)); };
    sync(own, [line('resume', 'À reprendre', m.resume.map(card)), line('lists', 'Tes playlists', m.lists.map(list)), line('channels', 'Tes chaînes', m.channels.map(channel))]);
    if (!big && m.resume[0]) { paint(grand(m.resume[0])); backdrop(`https://i.ytimg.com/vi/${m.resume[0].id}/hq720.jpg`, [m.resume[0].image]); }
    else if (big && m.resume[0] && cur && top.contains(cur)) { const v = m.resume.find(x => x.id === big.id); if (v) paint(grand(v)); }
    if (cur && !document.contains(cur) && !layer()) focus(usable(own)[0] || usable(tabs)[0]);
  };
  const ideas = async () => {
    const fresh = page.fresh; page.fresh = false;
    if (fresh) rest.replaceChildren(ghostRow('Un instant…', 'tube', 5));
    try {
      if (!tube.rows || Date.now() - tube.at > 27e5) { tube.rows = (await api('videosIdeas', { fresh: !!fresh })).rows; tube.at = Date.now(); }
      if (!alive(t)) return;
      rest.replaceChildren(...tube.rows.map((r, i) => line('r' + i, r.title, r.items.map(card))));
      if (!big && tube.rows[0] && tube.rows[0].items[0]) { const v = tube.rows[0].items[0]; paint(grand(v)); seen(v); }
    } catch (e) { if (alive(t)) rest.replaceChildren(h('div', 'empty', h('h2', '', 'YouTube ne propose rien'), h('p', '', e.message), button('refresh', 'Réessayer', () => { page.fresh = true; ideas(); }))); }
  };
  page.shown = () => mine().catch(() => {});
  await mine().catch(() => {});
  if (!alive(t)) return;
  screen.$ready = true; if (wantFocus && !layer()) { wantFocus = false; focus(usable(top)[0] || usable(tabs)[0]); }
  ideas();
};

// ---- Programmes

const TABS = [['now', 'Maintenant'], ['evening', 'Ce soir'], ['tomorrow', 'Demain soir'], ['films', 'Films'], ['grid', 'Grille']];
views.programmes = async (tab = 'now', t) => {
  page.arg = tab;
  const head = h('div', 'head');
  screen.append(h('div', 'tabs pills', TABS.map(([id, text]) => h('div', { class: 'pill' + (id === tab ? ' here' : ''), 'data-key': 'tab-' + id, ok: () => { go('programmes', id); } }, text))), head);
  if (tab !== 'now') page.back = () => go('programmes', 'now');
  const dummy = tab === 'grid' ? h('div', { class: 'grid', style: 'padding-top:28px' }, Array.from({ length: 6 }, () => h('div', 'line', h('div', 'ghost bandghost')))) : h('div', { class: 'vs', style: 'top:224px' }, h('div', 'cards', ghosts('card', 12))); screen.append(dummy);
  head.append(h('div', 'ghost title'), h('div', 'ghost line long'));
  const seen = s => { swapHero(head, headline(s).slice(1)); backdrop(s.cover); };
  try {
    if (tab === 'grid') return await drawGrid(t, seen, dummy);
    const list = (await api('shows', { when: tab })).filter(s => s.title || tab === 'now');
    if (!alive(t)) return;
    if (!list.length) throw new Error('Aucun programme pour ce moment.');
    const box = h('div', { class: 'vs', style: 'top:224px', 'data-pad': 2 }, h('div', 'cards', list.map(s => card(s, seen))));
    dummy.remove(); screen.append(box); seen(list[0]);
    screen.$ready = true; if (wantFocus && !layer()) { wantFocus = false; focus(box.querySelector('.card')); }
    if (tab === 'now') page.minute = async () => { const l = await api('shows', { when: 'now' }).catch(() => null); if (!l || !alive(t)) return; const at = cur && box.contains(cur) ? cur.dataset.key.split(':')[0] : null; sync(box.firstChild, l.map(s => card(s, seen))); if (at && !document.contains(cur)) focus(usable(box).find(e => e.dataset.key.split(':')[0] === at) || usable(box)[0]); };
  } catch (e) { if (alive(t)) { dummy.remove(); head.replaceChildren(h('h1', '', 'Programmes'), h('p', '', e.message)); ready('tab-' + tab); } }
};

async function drawGrid(t, seen, dummy) {
  const PX = 4.6, start = Math.floor(Date.now() / 18e5) * 18e5, end = midnight(Date.now(), 2) + 36e5;
  const lines = await api('grid', { from: start, to: end });
  if (!alive(t)) return;
  dummy.remove();
  const x = time => Math.round((time - start) / 60000 * PX);
  const hoursIn = h('div'), bands = [], lineIn = h('div', 'lineIn'), cells = [];
  for (let at = start; at < end; at += 18e5) hoursIn.append(h('span', { style: `left:${x(at)}px` }, hour(at)));
  lines.forEach((c, i) => {
    const inner = h('div'); bands.push(inner);
    cells.push(c.shows.map((s, j) => {
      const left = Math.max(0, x(s.start)), width = x(Math.min(s.end, end)) - left - 3;
      if (width < 6) return null;
      const e = h('div', { class: `cell ${s.category === 'film' ? 'film' : s.category === 'sport' ? 'sport' : running(s) ? 'live' : ''}`, 'data-key': s.number + ':' + s.start, style: `left:${left}px;width:${width}px`, ok: () => running(s) ? watch(s.open, s.channel) : showSheet(s), long: () => showSheet(s), seen: () => { row = i; seen(s); move(left, width); } },
        width > 40 && h('b', 'cut', s.title), width > 60 && h('small', 'cut', s.from));
      e.$x = left; e.$w = width; return e;
    }).filter(Boolean));
    inner.append(...cells[i]);
    lineIn.append(h('div', 'line', chip(c.channel), h('div', 'band', inner)));
  });
  let row = 0, shift = 0, down = 0, eye = 0;
  const needle = h('div', { class: 'needle' });
  const place = () => { const v = `translateX(${-shift}px)`; hoursIn.style.transform = v; bands.forEach(b => b.style.transform = v); const n = 92 + x(Date.now()) - shift; needle.style.cssText = `transform:translateX(${n}px);opacity:${n < 92 ? 0 : 1}`; };
  function move(left, width) {
    if (left < shift) shift = Math.max(0, left - 20); else if (left + Math.min(width, 300) > shift + 760) shift = left + Math.min(width, 300) - 740;
    if (row - down > 4) down = row - 4; if (row < down) down = row;
    lineIn.style.transform = `translateY(${-down * 48}px)`; place();
  }
  const box = h('div', 'grid', h('div', 'hours', hoursIn), h('div', 'lines', lineIn, needle));
  screen.append(box); place();
  // Dans la grille, haut et bas gardent la même heure ; la recherche par distance s'y perdrait.
  page.step = dir => {
    if (!cur || !box.contains(cur)) return false;
    const list = cells[row], at = list.indexOf(cur);
    if (dir === 'left' || dir === 'right') { const n = list[at + (dir === 'left' ? -1 : 1)]; if (!n) return dir === 'right'; eye = n.$x; focus(n); return true; }
    let to = row + (dir === 'up' ? -1 : 1);
    while (cells[to] && !cells[to].length) to += dir === 'up' ? -1 : 1;
    if (!cells[to]) return dir === 'down';
    const mark = Math.max(eye, shift) + 4;
    focus(cells[to].find(e => e.$x + e.$w >= mark) || cells[to][cells[to].length - 1]);
    return true;
  };
  screen.$ready = true;
  if (wantFocus && !layer()) { wantFocus = false; focus((cells.find(c => c.length) || [])[0] || usable(screen)[0]); }
}
{ const plain = step; step = dir => { if (!layer() && page.step && page.step(dir)) return; plain(dir); }; }

// ---- Musique

let music = { source: '', title: '', detail: '', image: '', tiny: '', playing: false, progress: 0, duration: 0, at: 0, device: '' };
const store = { weather: null, events: [], home: null, album: null };
function disc(url) { return h('div', 'disc', h('div', 'none'), url && picture(url)); }
const clock = ms => Math.floor(ms / 60000) + ':' + two(Math.floor(ms / 1000) % 60);
const played = () => Math.min(music.duration, music.progress + (music.playing ? Date.now() - music.at : 0));
/** Une animation ou un clip se regarde : la TV reste allumée et la veille attend. */
const watching = () => page.name === 'platine' && state.scene !== 'disc' && music.playing;
function setMusic(m) {
  const before = music;
  music = Object.assign({ source: '', title: '', detail: '', image: '', tiny: '', playing: false, progress: 0, duration: 0, device: '', at: Date.now() }, m);
  if (page.music && (before.title !== music.title || before.image !== music.image || before.playing !== music.playing || before.shuffle !== music.shuffle || before.detail !== music.detail)) page.music();
  if (page.minis && (before.title !== music.title || before.playing !== music.playing)) page.minis();
  if (!ambient.hidden) drawAmbient();
  tell();
}
async function pollMusic() {
  if (!state.spotify || music.source === 'radio' && music.playing) return;
  const s = await api('musicState').catch(() => null);
  if (s) hear(s);
}
/** Montre ce que Spotify vient de dire, demandé d'ici ou par le téléphone. */
function hear(s) {
  if (music.source === 'radio' && music.playing) return;
  if (!s.track || !s.track.uri) { if (music.source === 'spotify') setMusic({}); return; }
  // La réponse met un temps variable à arriver : un petit écart ne doit pas faire trembler les paroles.
  const guess = played(), steady = music.uri === s.track.uri && music.playing && s.playing && Math.abs(guess - s.progress) < 450;
  if (steady) s.progress = guess;
  setMusic({ album: s.track.album, source: 'spotify', uri: s.track.uri, title: s.track.title, detail: s.track.detail, image: s.track.image, tiny: s.track.tiny, playing: s.playing, progress: s.progress, duration: s.track.duration, shuffle: s.shuffle, context: s.context, device: s.device });
}
/** Un seul média à la fois : la musique ou la radio qui démarre ferme la vidéo. Dans l'autre sens, c'est l'appli qui arrête tout avant de lancer. */
function videoStop() { if (tvVideo.on) platform('video', { do: 'close' }).catch(() => {}); }
function radioStop() { if (music.source === 'radio') { platform('radio', { url: '' }); setMusic({}); } }
async function playRadio(s) {
  videoStop();
  if (music.source === 'spotify' && music.playing) api('musicDo', { action: 'pause' }).catch(() => {});
  const image = await logo('station', s.name);
  setMusic({ source: 'radio', title: s.name, detail: 'Connexion…', image, tiny: image, playing: true, url: s.url });
  attempt(platform('radio', { url: s.url, name: s.name }));
}
async function playMusic(what, name) {
  radioStop(); videoStop();
  toast(name ? `« ${name} », c'est parti.` : 'Lecture.');
  try { await api('musicPlay', what); setTimeout(pollMusic, 900); setTimeout(pollMusic, 3000); }
  catch (e) {
    if (!/Aucun appareil/.test(e.message)) return toast(e.message, true);
    // Spotify n'est pas encore lancé sur la TV : on l'ouvre directement sur ce titre.
    const uri = what.context && !/collection/.test(what.context) ? what.context : what.offset || (what.uris || [])[0] || '';
    toast('Spotify s\'ouvre pour lancer la musique. Reviens ensuite ici avec Retour.');
    attempt(platform('open', { pkg: 'com.spotify.tv.android', url: uri.replace(/^spotify:(\w+):(\w+)$/, 'https://open.spotify.com/$1/$2') }));
  }
}
function control(action) {
  if (action === 'toggle' && !music.playing && music.title) videoStop();
  if (music.source === 'radio') { if (action === 'toggle') { platform('radio', { url: music.playing ? '' : music.url, name: music.title }); setMusic(Object.assign({}, music, { playing: !music.playing })); } return; }
  if (music.source !== 'spotify') return go('musique');
  const real = action === 'toggle' ? (music.playing ? 'pause' : 'resume') : action === 'shuffle' ? (music.shuffle ? 'shuffle-off' : 'shuffle-on') : action;
  if (action === 'toggle') setMusic(Object.assign({}, music, { progress: played(), playing: !music.playing })); // sans attendre Spotify, le disque répond tout de suite
  attempt(api('musicDo', { action: real }).then(() => setTimeout(pollMusic, 700)));
}
function controls() {
  const k = (name, title, act, lit) => h('div', { class: 'key' + (lit ? ' lit' : ''), 'data-key': act, 'aria-label': title, ok: () => act === 'speaker' ? speakers() : act === 'fond' ? sceneSheet() : control(act) }, icon(name));
  const radio = music.source === 'radio';
  return h('div', 'keys', !radio && k('prev', 'Titre précédent', 'previous'), k(music.playing ? 'pause' : 'play', music.playing ? 'Pause' : 'Lecture', 'toggle'), !radio && k('next', 'Titre suivant', 'next'), !radio && k('shuffle', 'Lecture aléatoire', 'shuffle', music.shuffle), !radio && k('speaker', 'Choisir l\'appareil', 'speaker'), page.name === 'platine' && k('fond', 'Choisir le fond', 'fond'), page.name === 'musique' && page.second && !radio && h('div', { class: 'key', 'data-key': 'platine', 'aria-label': 'Platine en grand', ok: () => go('platine') }, icon('disc')));
}
async function speakers() {
  const list = await attempt(api('musicDevices'));
  if (!list) return;
  openSheet('', h('h2', '', 'Où écouter ?'), h('p', '', list.length ? 'Zappette retient ton choix.' : 'Aucun appareil Spotify n\'est allumé.'), h('div', 'do', list.map(d => button('speaker', d.name, () => { closeSheet(); attempt(api('musicMove', { id: d.id, name: d.name }).then(() => { state.speaker = d.name; setTimeout(pollMusic, 1200); })); }, d.active ? 'here' : '')), button('', 'Fermer', closeSheet)));
}

function deck() {
  const none = !music.title;
  const d = h('div', 'deck' + (music.playing ? ' playing' : ''), h('div', 'plate', disc(music.image), h('div', 'arm')), h('b', 'two', none ? 'Rien ne joue' : music.title), h('small', 'cut', none ? 'Choisis une musique ou une radio' : music.detail));
  if (none) return d;
  if (music.duration) d.append(bar(played() / music.duration));
  d.append(controls());
  if (!none) d.firstChild.style.cursor = 'default';
  return d;
}
const cover = (m, ok, extra = '') => h('div', { class: 'cover ' + extra, 'data-key': m.uri || m.name, ok, seen: () => { if (page.name === 'musique' && m.tiny) backdrop(m.tiny); } }, h('div', 'pic', icon(m.kind === 'playlist' ? 'musique' : 'disc'), m.image && picture(m.image)), h('b', 'cut', m.title), h('small', 'cut', m.detail));
function openItem(m) { return m.kind === 'artist' ? playMusic({ context: m.uri }, m.title) : m.kind === 'track' ? playMusic({ uris: [m.uri] }, m.title) : go('musique', { list: m }); }
const strip = (title, items) => items.length ? h('div', 'row', h('h3', '', title), h('div', 'hs', items)) : '';

/** La page d'accueil de la musique : ce qui joue en grand, sinon ce que l'on choisit. */
function stage(pick) {
  const on = !!music.title, m = on ? music : pick || { title: 'De la musique ?', detail: 'Choisis une playlist ou une radio', image: '' };
  const act = !on && pick && pick.go ? h('div', 'keys', h('div', { class: 'pill main', 'data-key': 'go', ok: pick.go }, icon('play'), pick.open ? 'Ouvrir' : 'Lecture')) : null;
  return h('div', 'stage' + (on && music.playing ? ' playing' : ''), h('div', 'lp', disc('')), h('div', 'art', icon((on ? music.source : m.kind) === 'radio' ? 'radio' : 'musique'), m.image && picture(m.image, /^data:/.test(m.image) ? 'logo' : '')),
    h('div', 'about', h('h1', 'two', m.title), h('p', 'cut', m.detail), on && music.duration > 0 && bar(played() / music.duration), on && music.duration > 0 && h('div', 'times', h('span', '', clock(played())), h('span', '', clock(music.duration))), on ? controls() : act));
}
async function musicHome(t) {
  body.classList.add('mood');
  let pick = null;
  const paint = () => { const m = music.title ? music : pick; if (m && (m.image || m.tiny)) backdrop(m.tiny || m.image); };
  const box = stage(null), side = h('div', { class: 'vs shelf low', 'data-snap': 1, 'data-pad': 8 });
  screen.append(box, side);
  const draw = () => { const key = cur && box.contains(cur) ? cur.dataset.key : ''; morph(box, stage(pick)); if (key && !box.contains(cur)) refocus(box, key, box.querySelector('[data-key=toggle], [data-key=go]')); };
  page.music = () => { draw(); paint(); };
  page.second = () => { const i = box.querySelector('.bar i'); if (i && music.duration) { i.style.transform = `scaleX(${played() / music.duration})`; box.querySelector('.times span').textContent = clock(played()); } };
  paint(); pollMusic();
  const dummy = ghostRow('Un instant…', 'cover', 6); side.append(dummy);
  const choose = (c, m, go, open) => { c.$seen = () => { if (music.title) return; pick = Object.assign({}, m, { go, open }); draw(); paint(); }; return c; };
  const settle = () => { dummy.remove(); screen.$ready = true; if (wantFocus && !layer()) { wantFocus = false; focus(box.querySelector('[data-key=toggle]') || side.querySelector('.cover:not(.tool)') || usable(side)[0] || usable(screen)[0]); } };
  const item = (x, go) => choose(cover(x, go || (() => openItem(x))), x, go || (() => openItem(x)), !go && x.kind !== 'artist' && x.kind !== 'track');
  const radios = (await api('stations').catch(() => [])).map(s => { const c = h('div', { class: 'cover', 'data-key': s.name, ok: () => playRadio(s) }, h('div', 'pic logo', icon('radio')), h('b', 'cut', s.name), h('small', '', 'Radio')); logoIn(c.firstChild, 'station', s.name, icon('radio')); return choose(c, { title: s.name, detail: 'Radio en direct', kind: 'radio', image: logoNow.get('station' + s.name) || '' }, () => playRadio(s)); });
  if (!alive(t)) return;
  if (!state.spotify) { side.append(strip('Radios', radios), guideTo('Relie ton Spotify', 'Tes playlists, tes titres préférés et la recherche apparaîtront ici. Les radios marchent dès maintenant.')); return settle(); }
  try {
    const l = await api('music');
    if (!alive(t)) return;
    const liked = { uri: LIKED, kind: 'playlist', title: 'Titres likés', detail: 'Tes 50 derniers', image: '', tiny: '' };
    const tool = (name, title, ok) => h('div', { class: 'cover tool', 'data-key': name, ok }, h('div', 'pic', icon(name)), h('b', 'cut', title));
    side.append(...[strip('Tes playlists', [tool('search', 'Chercher', searchMusic), ...[liked, ...l.playlists].map(x => item(x))]), strip('Écoutés récemment', l.recent.map(x => item(x))),
      strip('Tes titres du moment', l.top.map((x, i) => item(x, () => playMusic({ uris: l.top.slice(i).map(y => y.uri) }, x.title)))), strip('Tes albums', l.albums.map(x => item(x))), strip('Radios', radios)].filter(Boolean));
    if (!music.title && l.playlists[0]) { const x = l.playlists[0]; pick = Object.assign({}, x, { go: () => openItem(x), open: true }); draw(); paint(); }
    if (l.stale) toast(l.stale, true);
  } catch (e) { if (!alive(t)) return; side.append(h('div', 'empty', h('h2', '', 'Spotify ne répond pas'), h('p', '', e.message), button('refresh', 'Réessayer', () => go('musique'))), strip('Radios', radios)); }
  settle();
}
views.musique = async (arg, t) => {
  if (!arg || !arg.list && !arg.query) return musicHome(t);
  body.classList.add('mood');
  let box = deck();
  const side = h('div', { class: 'vs side', 'data-pad': 30 });
  screen.append(box, side);
  page.music = () => { const had = cur && box.contains(cur); morph(box, deck()); if (had && !document.contains(cur)) refocus(box); for (const e of side.querySelectorAll('.track')) e.classList.toggle('here', e.dataset.key === music.uri); };
  page.second = () => { const i = box.querySelector('.bar i'); if (i && music.duration) i.style.transform = `scaleX(${played() / music.duration})`; };
  pollMusic();
  const dummy = h('div', '', ghostRow('Un instant…', 'cover', 6), ghostRow('', 'cover', 6)); if (!(arg && arg.list)) side.append(dummy);
  const settle = () => { dummy.remove(); screen.$ready = true; if (wantFocus && !layer()) { wantFocus = false; focus(usable(side)[0] || usable(screen)[0]); } };
  if (arg && arg.list) {
    const m = arg.list, uris = [];
    if (!trail.length) page.back = () => go('musique');
    const liked = m.uri === LIKED;
    const start = (shuffle, offset) => playMusic(liked ? { uris: shuffle ? [...uris].sort(() => Math.random() - .5) : offset ? uris.slice(uris.indexOf(offset)) : uris } : Object.assign({ context: m.uri, shuffle }, offset ? { offset } : {}), m.title);
    side.append(h('div', 'list row', m.image && picture(m.image), h('div', '', h('h1', 'two', m.title), h('small', '', m.detail), h('div', 'pills', button('play', 'Lecture', () => start(false)), button('shuffle', 'Aléatoire', () => start(true))))));
    backdrop(m.tiny, true); settle();
    const lines = ghosts('track', 6); side.append(...lines);
    try {
      const l = await recall('musicTracks', { uri: m.uri });
      if (!alive(t)) return;
      lines.forEach(x => x.remove());
      uris.push(...l.map(x => x.uri));
      side.append(...l.map((x, i) => h('div', { class: 'track' + (x.uri === music.uri ? ' here' : ''), 'data-key': x.uri, ok: () => start(false, x.uri) }, x.tiny ? picture(x.tiny) : h('span', 'n', i + 1), h('div', '', h('b', 'cut', x.title), h('small', 'cut', x.detail)), h('small', '', clock(x.duration)))));
      if (!l.length) side.append(h('p', '', 'Spotify ne donne pas les titres de cette liste, mais elle peut être lancée.'));
    } catch (e) { if (alive(t)) side.append(h('p', '', e.message)); }
    return;
  }
  if (arg && arg.query) {
    if (!trail.length) page.back = () => go('musique');
    try {
      const r = await recall('musicSearch', { query: arg.query });
      if (!alive(t)) return;
      dummy.remove();
      side.append(...[h('div', 'pills', button('search', arg.query, searchMusic)), strip('Titres', r.tracks.map(x => cover(x, () => openItem(x)))), strip('Artistes', r.artists.map(x => cover(x, () => openItem(x), 'round'))), strip('Albums', r.albums.map(x => cover(x, () => openItem(x)))), strip('Playlists', r.playlists.map(x => cover(x, () => openItem(x))))].filter(Boolean));
      screen.$ready = true; const c = side.querySelector('.cover'); wantFocus = false; focus(c || usable(side)[0]);
    } catch (e) { if (alive(t)) { dummy.remove(); side.append(h('p', '', e.message)); ready(); } }
    return;
  }
};
const LIKED = 'spotify:collection:tracks';
async function searchMusic() { const q = await platform('ask', { title: 'Un titre, un artiste, une playlist' }).catch(() => ''); if (q) go('musique', { query: q }); }

views.platine = async (arg, t) => {
  if (!music.title) { await pollMusic(); if (!alive(t)) return; }
  if (!music.title) return go('musique');
  const scene = SCENES.some(s => s[0] === state.scene) ? state.scene : 'disc';
  const auto = scene === 'auto', ears = () => (native && native.sound ? native.sound() : window.__sound ? window.__sound() : '');
  let mode = auto ? tour() : scene, dressed = auto ? null : undefined, quietEnd, told = music.title;
  screen.classList.add('platine'); body.classList.add('mood');
  if (!trail.length) page.back = () => go('musique');
  /** Au repos, seule l'image reste. Une touche, ou un nouveau morceau, ramène le titre et les commandes. */
  const quiet = () => { if (!alive(t) || mode === 'disc') return; if (layer() || rail.contains(cur) || !music.playing) return rouse(); body.classList.add('calm'); if (page.clip) page.clip(); };
  const rouse = () => { body.classList.remove('calm'); clearTimeout(quietEnd); if (mode !== 'disc') quietEnd = setTimeout(quiet, 6000); if (page.clip) page.clip(); };
  page.step = () => { if (!body.classList.contains('calm')) { rouse(); return false; } rouse(); return true; };
  page.rouse = rouse;
  const draw = () => {
    if (!music.title) return go('musique');
    const key = cur && screen.contains(cur) ? cur.dataset.key : 'toggle', had = !cur || !rail.contains(cur);
    screen.classList.toggle('playing', music.playing);
    const time = [music.duration > 0 && bar(played() / music.duration), music.duration > 0 && h('div', 'times', h('span', '', clock(played())), h('span', '', clock(music.duration)))];
    sync(screen, mode === 'disc'
      ? [h('div', 'plate wide', disc(music.image), h('div', 'arm')), h('div', 'about', h('h1', '', music.title), h('p', 'two', music.detail), time, controls())]
      : [h('div', { class: 'visuArt', 'data-key': 'visuArt' }, icon(music.source === 'radio' ? 'radio' : 'musique'), music.image && picture(music.image, /^data:/.test(music.image) ? 'logo' : '')), h('div', { class: 'visuVeil', 'data-key': 'visuVeil' }), h('div', { class: 'about', 'data-key': 'about' }, h('div', 'visuWords', h('h1', 'cut', music.title), h('p', 'cut', music.detail), time), controls())]);
    screen.$ready = true; wantFocus = false;
    if (had && !layer() && !(cur && document.contains(cur) && screen.contains(cur))) refocus(screen, key, screen.querySelector('[data-key=toggle]'));
    if (mode === 'disc') backdrop(music.tiny || music.image, true);
    else { visu.track(songKey(), music.playing, dressed); if (told !== music.title || !music.playing) { told = music.title; rouse(); } }
  };
  const leave = () => { clearTimeout(quietEnd); songbook.close(); lamp.stop(); body.classList.remove('calm', 'visuel', 'enclip'); document.documentElement.classList.remove('enclip'); visu.stop(); if (mode !== 'disc' || heard) platform('sound', { on: false }).catch(() => {}); if (scene === 'clip') platform('clip', { off: true }).catch(() => {}); };
  page.leave = leave;
  /** « Automatique » : les couleurs viennent de la pochette. Tant qu'elle arrive, celles d'avant restent. */
  let clad = '';
  const dress = async () => {
    if (!auto || clad === music.image + songKey()) return;
    const mine = clad = music.image + songKey(), src = music.tiny || music.image; dressed = null;
    const picture = /^data:/.test(src) ? src : src ? await api('cover', { url: src }).catch(() => '') : '';
    const found = picture ? await coverTrio(picture) : null;
    if (!alive(t) || clad !== mine) return;
    dressed = found || undefined; if (visu.on) visu.track(songKey(), music.playing, dressed);
  };
  let sung = songKey();
  /** Nouveau titre : une autre animation prend la place, dans un fondu. */
  const turn = () => {
    if (sung === songKey()) return;
    sung = songKey(); songbook.open();
    if (!auto) return;
    const next = tour(); dress();
    if (next !== mode) { mode = next; visu.swap(next, () => { screen.dataset.scene = next; }); }
  };
  /** Dessine [name] derrière le titre, avec le vrai son si la TV le donne. */
  const animate = async name => {
    if (!visu.start(name, ears)) { mode = 'disc'; draw(); return toast('Cette TV ne sait pas dessiner les animations.', true); }
    body.classList.add('visuel'); screen.dataset.scene = name;
    draw(); rouse(); dress(); songbook.open(); glows();
    const said = await platform('sound', {}).catch(() => 'no');
    if (alive(t) && said === 'ask' && !state.deaf) askSound();
  };
  /** La platine et les clips n'ont pas besoin du son ; les lampes, si. */
  let heard = false;
  const glows = () => lamp.start(ears);
  page.glows = async () => {
    if (heard || mode !== 'disc' && mode !== 'clip' || !state.glow.length || state.pulse === 'doux') return;
    heard = true; const said = await platform('sound', {}).catch(() => 'no');
    if (!alive(t)) return platform('sound', { on: false }).catch(() => {});
    if (said === 'ask' && !state.deaf) askSound();
  };
  if (mode === 'disc' || mode === 'clip') { glows(); page.glows(); }
  if (mode === 'disc') draw();
  else if (mode !== 'clip') animate(mode);
  else { screen.dataset.scene = 'clip'; clipShow(t, { draw, rouse, animate: () => { mode = 'nebuleuse'; animate(mode); } }); }
  page.music = () => { if (visu.on && music.title) turn(); draw(); if (page.track) page.track(); };
  page.second = () => { const i = screen.querySelector('.about .bar i'); if (i && !body.classList.contains('calm')) { i.style.transform = `scaleX(${played() / music.duration})`; screen.querySelector('.times span').textContent = clock(played()); } };
  pollMusic();
};
/** Ce qui distingue un morceau d'un autre. Une radio ne change que de détail. */
const songKey = () => (music.source === 'radio' && /\s[-–]\s/.test(music.detail) ? music.detail : music.title + '|' + (music.source === 'radio' ? '' : music.detail));
/** Animation du titre en cours : une favorite s'il y en a au moins deux, sinon n'importe laquelle. Les dernières vues attendent leur tour, et revenir sur l'écran garde la même. */
function tour() {
  const song = songKey();
  if (tour.song !== song) {
    const kept = keptScenes(), pool = kept.length > 1 ? kept : DRAWN.map(x => x[0]), late = tour.late.slice(-Math.min(6, pool.length - 1)), left = pool.filter(x => !late.includes(x));
    tour.song = song; tour.now = left[Math.floor(Math.random() * left.length)]; tour.late = [...tour.late, tour.now].slice(-6);
  }
  return tour.now;
}
tour.late = [];
const keptScenes = () => (state.kept || []).filter(id => DRAWN.some(x => x[0] === id));

/** Paroles calées sur le morceau, par-dessus l'animation. Chaque ligne ne fait que glisser : la TV n'a rien à recalculer. */
const songbook = (() => {
  let box = null, lines = [], at = -2, timer = 0, song = '', said = '';
  const CENTRE = 232, SMALL = .6, GAP = 20;
  const tellIt = x => { if (said !== x) { said = x; tell(); } };
  const row = i => { let e = box.querySelector(`[data-n="${i}"]`); if (!e) { e = h('p', { 'data-n': i }, lines[i].text || '♪'); e.style.opacity = 0; box.append(e); e.$new = true; } return e; };
  const put = (e, y, big, seen) => { e.style.transform = `translateY(${Math.round(y)}px) scale(${big ? 1 : SMALL})`; e.style.opacity = seen; e.classList.toggle('now', big); };
  function draw() {
    const near = [at - 1, at, at + 1].filter(i => i >= 0 && i < lines.length), rows = new Map(near.map(i => [i, row(i)]));
    const tall = rows.has(at) ? rows.get(at).offsetHeight : 0, top = CENTRE - tall / 2;
    for (const [i, e] of rows) if (e.$new) { put(e, top + tall + GAP + 70, false, 0); }
    if ([...rows.values()].some(e => e.$new)) box.offsetHeight; // la ligne part d'en bas
    for (const [i, e] of rows) { e.$new = false; i === at ? put(e, top, true, 1) : i > at ? put(e, top + tall + GAP, false, .8) : put(e, top - GAP - e.offsetHeight * SMALL, false, .38); }
    for (const e of [...box.children]) if (!near.includes(+e.dataset.n)) { if (+e.dataset.n < at) put(e, top - 150, false, 0); else e.style.opacity = 0; clearTimeout(e.$gone); e.$gone = setTimeout(() => { if (box && Math.abs(+e.dataset.n - at) > 1) e.remove(); }, 500); }
  }
  function step() {
    if (!box || !lines.length || asleep) return;
    const now = played() + (+state.lag || 0) + 120; // l'œil lit un peu avant la voix
    let i = at >= 0 && at < lines.length && lines[at].at <= now ? at : -1;
    while (i + 1 < lines.length && lines[i + 1].at <= now) i++;
    if (i !== at) { at = i; draw(); }
  }
  const empty = () => { lines = []; at = -2; document.body.classList.remove('sings'); if (box) box.replaceChildren(); };
  return {
    get said() { return said; },
    async open() {
      if (!box) { box = h('div', { id: 'paroles' }); ($('#visu') || $('#sky')).after(box); timer = setInterval(step, 100); }
      if (state.lyrics === 'non' || music.source !== 'spotify') { song = ''; empty(); return tellIt(state.lyrics === 'non' ? '' : 'radio'); }
      if (song === songKey()) return;
      const mine = song = songKey(); empty(); tellIt('wait');
      const r = await recall('lyrics', { title: music.title, artist: music.detail, album: music.album || '', seconds: Math.round(music.duration / 1000) }).catch(() => null);
      if (!box || song !== mine) return;
      tellIt(r ? r.state : 'lost');
      if (!r) { setTimeout(() => { if (box && song === mine) { song = ''; songbook.open(); } }, 30000); return; }
      lines = r.lines; if (lines.length) document.body.classList.add('sings'); step();
    },
    /** Le décalage ou le choix a changé. */
    redo() { if (!box) return; if (state.lyrics === 'non') { this.open(); } else { at = -2; this.open(); step(); } },
    close() { clearInterval(timer); if (box) { empty(); box.remove(); box = null; } song = ''; said = ''; },
  };
})();

/** Des lampes suivent la musique. Au rythme : elles changent à tour de rôle, sur le temps, jamais plus de deux fois par seconde en tout. En douceur, ou sans rythme net : un pas lent.
    La TV leur rend leur couleur à la fin. */
const lamp = (() => {
  let timer = 0, on = false, off = false, busy = false, first = true, miss = 0, n = 0, bright = 55, sent = false, ears = null, delay = 160, tones = null, dressedFor = '';
  const PACE = 2600, EACH = 900, ALL = 500, hue = c => { const [x, s] = toHsv(...c); return { hue: Math.round(x), saturation: Math.round(Math.max(.4, s) * 100) }; };
  const next = ms => { clearTimeout(timer); if (on && !off) timer = setTimeout(step, ms); };
  const rhythm = () => state.pulse !== 'doux' && pulse.period;
  /** Sans animation à l'écran, les couleurs viennent de la pochette. */
  async function dress() {
    const src = music.tiny || music.image; if (dressedFor === src) return; dressedFor = src;
    const picture = /^data:/.test(src) ? src : src ? await api('cover', { url: src }).catch(() => '') : '', trio = picture ? await coverTrio(picture) : null;
    if (dressedFor === src) tones = trio && trio.map(x => [1, 3, 5].map(i => parseInt(x.slice(i, i + 2), 16) / 255));
  }
  const WARM = [[1, .55, .2], [.95, .25, .5], [.35, .45, 1]];
  /** Combien de temps musicaux entre deux changements, et combien de groupes de lampes se relaient. */
  function plan(period, lamps) {
    for (const beats of [1, 2, 4, 8]) {
      const gap = beats * period; if (gap < ALL - 15 || gap < delay * 1.15) continue; // des lampes lentes reçoivent moins d'ordres
      const groups = Math.min(lamps, Math.ceil(EACH / gap - .02)); if (groups * gap >= EACH - 20) return { gap, groups };
    }
    return { gap: 8 * period, groups: 1 };
  }
  async function step() {
    if (!on || off || busy) return;
    if (!state.glow.length || !music.playing || asleep || !ambient.hidden) return next(1500);
    if (state.pulse !== 'doux') pulse.start(ears); else pulse.stop();
    if (!visu.on) dress();
    if (step.song !== songKey()) { step.song = songKey(); pulse.forget(); } // un autre titre, un autre tempo
    const m = visu.on ? visu.mood() : { colours: tones || WARM, force: pulse.lift * .6 }, beat = !first && rhythm();
    let sendAt = 0, wait = PACE; const order = { fresh: first };
    if (beat) {
      const { gap, groups } = plan(beat, state.glow.length), goal = 40 + pulse.lift * 35, turn = Math.floor(n / groups);
      order.only = state.glow.map((_, i) => i).filter(i => i % groups === n % groups);
      // Une couleur de plus à chaque tour, et un pas de lumière mesuré : cela bat, cela ne clignote pas.
      bright += Math.max(-18, Math.min(18, goal + (turn % 2 ? -8 : 8) - bright));
      order.colours = state.glow.map((_, i) => ({ ...hue(m.colours[(turn + i) % 3]), bright: Math.round(bright) }));
      // L'ordre part en avance, du temps que mettent ces lampes à répondre.
      const now = performance.now(), hit = pulse.next(Math.max(now + delay, step.last ? step.last + gap * .75 : 0));
      sendAt = hit - delay; step.last = hit; n++;
      if (sendAt - now > 8) { busy = true; await new Promise(r => { clearTimeout(timer); timer = setTimeout(r, sendAt - now); step.wake = r; }); busy = false; if (!on || off || !music.playing) return next(300); }
    } else {
      const goal = 30 + Math.min(1, m.force * 1.7) * 55, turn = Math.floor(n++ / 2); bright += Math.max(-14, Math.min(14, goal - bright)); step.last = 0;
      // Chaque lampe porte une des trois couleurs, et les couleurs passent de l'une à l'autre.
      order.colours = [0, 1, 2].map(i => ({ ...hue(m.colours[(turn + i) % 3]), bright: Math.round(bright) }));
    }
    busy = true;
    try {
      const r = await api('glow', order);
      miss = 0; first = false; sent = sent || r.on;
      if (r.on) delay += (Math.max(40, Math.min(1500, r.ms)) - delay) * .35;
      if (!r.on) off = true; else wait = beat ? 0 : rhythm() ? 200 : Math.min(state.pulse === 'doux' ? 7000 : 1500, Math.max(state.pulse === 'doux' ? PACE : 1500, r.ms * 2.5));
    } catch (e) { if (++miss >= 3) { off = true; toast('Les lampes ne suivent plus : ' + e.message, true); } else wait = 5000; }
    busy = false; next(wait);
  }
  return {
    /** [hear] rend le son du moment, comme pour les animations. */
    start(hear) { if (hear) ears = hear; if (on) return; on = true; off = busy = false; first = true; miss = 0; step.last = 0; next(900); },
    stop() { clearTimeout(timer); if (step.wake) step.wake(); if (on && sent) api('glowStop').catch(() => {}); on = sent = false; pulse.stop(); },
    /** La personne vient de changer le choix des lampes. */
    pick(ids, name) { state.glow = ids; state.glowName = name || ''; off = false; miss = 0; first = true; if (!ids.length) api('glowStop').catch(() => {}); if (on && !busy) next(100); },
    pace(value) { state.pulse = value; if (on && !busy) next(100); },
  };
})();
async function glowSheet() {
  const list = await attempt(api('glowLamps')); if (!list) return;
  let ids = state.glow.filter(id => list.some(l => l.id === id)), wait = 0;
  const box = h('div', 'moods');
  const save = () => api('glowPick', { ids }).then(s => { state = s; lamp.pick(s.glow, s.glowName); if (page.glows) page.glows(); }).catch(e => toast(e.message, true));
  const put = l => { ids = l; draw(); clearTimeout(wait); wait = setTimeout(save, 400); };
  const draw = () => sync(box, list.map(l => { const lit = ids.includes(l.id), b = button(lit ? 'check' : '', l.name + (l.colour ? '' : ' (intensité)'), () => put(lit ? ids.filter(x => x !== l.id) : [...ids, l.id]), lit ? 'here' : ''); b.dataset.key = l.id; return b; }));
  const paces = h('div', 'moods'), pace = value => { lamp.pace(value); showPace(); api('set', { key: 'pulse', value }).then(s => { state = s; if (page.glows) page.glows(); }).catch(e => toast(e.message, true)); };
  const showPace = () => sync(paces, [['', 'Au rythme'], ['doux', 'En douceur']].map(([v, name]) => { const b = button(state.pulse === v ? 'check' : '', name, () => pace(v), state.pulse === v ? 'here' : ''); b.dataset.key = 'pace-' + v; return b; }));
  draw(); showPace();
  openSheet('', h('h2', '', 'Quelles lampes suivent ?'), h('p', '', list.length ? 'Au rythme, elles changent à tour de rôle sur le temps. À la fin, chacune redevient comme avant.' : 'Aucune lampe réglable n\'est reliée à la TV.'),
    box, list.length > 0 && h('p', 'paces', 'Leur façon de suivre'), list.length > 0 && paces, h('div', 'push'), h('div', 'do', list.length > 1 && button('maison', 'Toutes', () => put(list.map(l => l.id))), list.length > 0 && button('', 'Aucune', () => put([])), button('', 'Fermer', closeSheet)));
}
function setLyrics(on) {
  state.lyrics = on ? '' : 'non'; songbook.redo();
  api('set', { key: 'lyrics', value: state.lyrics }).then(s => { state = s; }).catch(e => toast(e.message, true));
}
/** Android appelle cela « enregistrer du son » : on dit d'abord ce qui est lu, et pourquoi. */
function askSound() {
  const no = () => { closeSheet(); api('set', { key: 'deaf', value: 'oui' }).then(s => { state = s; }).catch(() => {}); };
  openSheet('', h('h2', '', 'Suivre vraiment la musique ?'), h('p', '', 'Pour bouger en rythme, Zappette lit le son que la TV est en train de jouer. Elle n\'écoute pas la pièce, ne garde rien et n\'envoie rien.'), h('p', '', 'Android appelle cela « enregistrer du son ». Sans cet accord, l\'animation invente son mouvement.'), h('div', 'push'),
    h('div', 'do', button('musique', 'Suivre la musique', async () => { closeSheet(); const said = await platform('sound', { ask: true }).catch(() => 'no'); if (said !== 'yes') { toast('L\'animation bougera sans suivre le son.'); api('set', { key: 'deaf', value: 'oui' }).then(s => { state = s; }).catch(() => {}); } }), button('', 'Sans suivre le son', no)));
}
function setScene(value) {
  state.scene = value;
  api('set', { key: 'scene', value }).then(s => { state = s; }).catch(e => toast(e.message, true));
  if (page.name === 'platine') go('platine');
}
function sceneSheet() {
  const drawn = state.scene !== 'disc' && state.scene !== 'clip', shown = page.name === 'platine' && drawn && DRAWN.find(x => x[0] === screen.dataset.scene);
  openSheet('', h('h2', '', 'Quel fond ?'), h('p', '', shown ? `À l'écran : ${shown[1]}.` : 'Il se choisit aussi depuis Zappette, sur ton téléphone.'), h('div', 'moods', SCENES.slice(0, 3).map(([id, name]) => button('', name, () => { closeSheet(); setScene(id); }, id === state.scene ? 'here' : ''))),
    h('div', 'push'), h('div', 'do', button('tout', `Les ${DRAWN.length} animations`, () => { closeSheet(); go('fonds'); }), shown && button('heart', keptScenes().includes(shown[0]) ? 'Retirer des favorites' : 'Garder en favorite', () => { closeSheet(); keepScene(shown[0]); }),
      state.scene !== 'disc' && button('pen', state.lyrics === 'non' ? 'Afficher les paroles' : 'Masquer les paroles', () => { closeSheet(); setLyrics(state.lyrics === 'non'); }), state.house && drawn && button('maison', state.glow.length ? (state.glow.length > 1 ? 'Lumières : ' : 'Lampe : ') + state.glowName : 'Des lampes suivent les couleurs', glowSheet), drawn && !visu.real && button('musique', 'Suivre le vrai son', () => { closeSheet(); askSound(); }), button('', 'Fermer', closeSheet)));
}
/** Garde une animation en favorite, ou la retire. « Automatique » fait tourner les favorites dès qu'il y en a deux. */
function keepScene(id) {
  const on = !keptScenes().includes(id), name = DRAWN.find(x => x[0] === id)[1];
  state.kept = on ? [...keptScenes(), id] : keptScenes().filter(x => x !== id);
  if (page.kept) page.kept();
  toast(on ? `« ${name} » est dans tes favorites.` : `« ${name} » n'est plus dans tes favorites.`);
  api('sceneKeep', { value: id, on }).then(s => { state = s; if (page.kept) page.kept(); }).catch(e => toast(e.message, true));
}
/** La bibliothèque : une image par animation, rangées par famille. */
views.fonds = async () => {
  body.classList.add('mood');
  if (!trail.length) page.back = () => go(music.title ? 'platine' : 'musique');
  const pick = id => { setScene(id); if (music.title) go('platine'); else { toast('C\'est noté : cette animation viendra avec la musique.'); page.kept(); } };
  const own = h('div'), hint = h('small', 'cut fondsHint', '');
  const card = ([id, name], where) => h('div', { class: 'tube fond' + (id === state.scene ? ' here' : ''), 'data-key': where + id, ok: () => pick(id), long: () => keepScene(id) }, h('div', 'pic', picture('fonds/' + id + '.jpg'), keptScenes().includes(id) && h('span', 'fav', icon('heart'))), h('b', 'cut', name));
  const row = (title, list) => h('div', { class: 'row', 'data-key': title }, h('h3', '', title), h('div', 'hs', list.map(x => card(x, title))));
  page.kept = () => {
    const key = cur && screen.contains(cur) && cur.dataset.key, kept = keptScenes();
    hint.textContent = kept.length > 1 ? 'Automatique fait tourner tes favorites. Maintiens OK pour en ajouter ou en retirer.' : 'Maintiens OK pour garder une animation. Avec deux favorites, Automatique ne fait tourner qu\'elles.';
    sync(own, [kept.length > 0 && row('Tes favorites', DRAWN.filter(x => kept.includes(x[0]))), ...FAMILIES.map(f => row(f, DRAWN.filter(x => x[2] === f)))].filter(Boolean));
    if (key && !document.contains(cur) && !layer()) focus(own.querySelector('.tube'));
  };
  screen.append(h('div', 'bandeau', h('h1', 'cut', 'Animations'), h('div', 'pills', button('shuffle', 'Automatique', () => pick('auto'), state.scene === 'auto' ? 'here' : ''))), hint, h('div', { class: 'vs fondsBox', 'data-snap': 1, 'data-pad': 8 }, own));
  page.kept(); screen.$ready = true;
  if (!layer()) { wantFocus = false; focus(own.querySelector('.fond.here') || own.querySelector('.fond')); }
};

/** Le clip du morceau : muet, calé sur la musique. Il est derrière l'interface, qui devient transparente dès que l'image bouge. Sans clip sûr, une animation prend le relais. */
function clipShow(t, on) {
  let list = [], at = 0, song = '', seen = '', sought = 0, began = 0, ready = false;
  const FULL = [0, 0, 960, 540];
  const send = o => platform('clip', o).catch(() => {});
  const free = () => ready && ambient.hidden && !asleep;
  /** Dit au clip où se mettre, seulement quand cela change. */
  page.clip = () => {
    if (!alive(t)) return;
    const spot = free() ? FULL : null, key = JSON.stringify(spot) + music.playing;
    if (key === seen) return;
    seen = key;
    send(spot ? { place: spot, playing: music.playing } : { place: null });
  };
  /** Tant que l'image du clip n'est pas là, le fond reste celui de Zappette. */
  const see = on => { body.classList.toggle('enclip', on); document.documentElement.classList.toggle('enclip', on); };
  const look = setInterval(() => (alive(t) && page.clip ? page.clip() : clearInterval(look)), 250);
  const give = () => { ready = false; seen = ''; clearInterval(look); page.clip = null; page.track = again; send({ off: true }); see(false); on.animate(); };
  const play = () => { const v = list[at]; if (!v) return give(); ready = true; seen = ''; began = Date.now(); body.classList.add('visuel'); send({ id: v.id, at: music.duration ? Math.floor(played() / 1000) : 0, playing: music.playing }); on.draw(); on.rouse(); };
  const find = async () => {
    song = music.title + music.detail; list = []; at = 0; see(false); songbook.open();
    // Une radio donne « Artiste - Titre » quand elle le veut bien ; sinon il n'y a rien à chercher.
    const cut = music.source === 'radio' ? music.detail.split(/\s+[-–]\s+/) : [music.detail, music.title], mine = song;
    if (cut.length < 2) return give();
    try { list = await recall('clips', { title: cut[1], artist: cut[0], seconds: Math.round(music.duration / 1000) }); } catch (e) { list = []; }
    if (!alive(t) || mine !== song) return;
    play();
  };
  /** Morceau suivant : on cherche son clip, même si une animation avait pris le relais. */
  const again = () => { if (song === music.title + music.detail) return; go('platine'); };
  page.track = () => { if (song !== music.title + music.detail) { ready = false; page.clip(); find(); } else page.clip(); };
  page.clipSays = o => {
    if (!ready || !list[at]) return;
    if (o.lost) return give();
    if (o.id && o.id !== list[at].id) return;
    if (o.state === 1) see(true);
    if (o.failed || o.state !== 1 && o.state !== 3 && !o.at && music.playing && Date.now() - began > 12000) { at++; return play(); }
    if (o.state === 0) return give(); // le clip est plus court que le morceau
    // Même durée à peu près : la même version, on la garde calée. Sinon le clip suit son propre fil.
    const now = played() / 1000;
    if (o.state === 1 && music.playing && music.duration && Math.abs(o.duration - music.duration / 1000) < 13 && Math.abs(now - o.at) > 1.6 && Date.now() - sought > 9000 && now < o.duration - 4) { sought = Date.now(); send({ seek: now + .4 }); }
  };
  body.classList.add('visuel'); on.draw(); on.rouse(); find();
}

// ---- Photos

const shot = (p, w, hh) => `${p.url}=w${w}-h${hh}`;
async function loadAlbum(fresh) { if (state.album) store.album = await api('album', { fresh: !!fresh }); return store.album; }
views.photos = async (arg, t) => {
  backdrop('');
  const top = h('div', 'bandeau', h('h1', 'cut', 'Photos'));
  screen.append(top);
  if (!state.album) { screen.append(h('div', { style: 'position:absolute;top:100px' }, guideTo('Affiche ton album', 'Crée un lien de partage dans Google Photos, puis colle-le dans les réglages. Tes photos serviront aussi de veille à la TV.'))); return ready(); }
  try {
    const a = await loadAlbum(arg === 'fresh');
    if (!alive(t)) return;
    top.firstChild.textContent = a.title;
    top.append(button('play', 'Diaporama', () => openAmbient(true)), button('refresh', 'Relire', () => go('photos', 'fresh')));
    const look = new IntersectionObserver(l => l.forEach(x => { if (x.isIntersecting) { look.unobserve(x.target); x.target.firstChild.src = x.target.$url; } }), { rootMargin: '260px' });
    const box = h('div', { class: 'vs', style: 'top:92px' }, h('div', 'shots', a.photos.map((p, i) => { const e = h('div', { class: 'shot', ok: () => openAmbient(true, i) }, picture('')); e.$url = shot(p, 400, 400); look.observe(e); return e; })));
    screen.append(box); page.leave = () => look.disconnect();
    if (a.stale) toast(a.stale, true);
    ready();
  } catch (e) { if (alive(t)) { screen.append(h('div', { style: 'position:absolute;top:100px' }, guideTo('L\'album ne s\'ouvre pas', e.message))); ready(); } }
};

let show = null;
function openAmbient(asked, first) {
  closeSheetQuiet();
  const photos = asked || state.album ? (store.album && store.album.photos || []) : [];
  const order = photos.map((p, i) => i);
  if (first === undefined && state.order !== 'album') for (let i = order.length - 1; i > 0; i--) { const j = Math.floor(Math.random() * (i + 1)); [order[i], order[j]] = [order[j], order[i]]; }
  show = { photos, order, at: first === undefined ? 0 : order.indexOf(first), paused: false, face: 0, asked, from: cur };
  ambient.replaceChildren(h('div', 'slide'), h('div', 'slide'), h('div', 'shade'), h('div', 'info'));
  ambient.hidden = false;
  platform('awake', { on: true });
  drawAmbient(); tell();
  if (!photos.length && state.album) loadAlbum().then(a => { if (show && a) { ambient.hidden || (show.photos = a.photos, show.order = a.photos.map((p, i) => i).sort(() => Math.random() - .5), slide(0)); } }).catch(() => {});
  if (photos.length) slide(0); else ambient.style.background = 'linear-gradient(150deg,#101437,#39439a 60%,#ff82c0 130%)';
}
/** Photo choisie sur le téléphone : elle reste affichée jusqu'à la suivante. */
async function showPhoto(url) {
  if (!page.name) go('photos');
  const a = store.album || await loadAlbum().catch(() => null), i = a ? a.photos.findIndex(p => p.url === url) : -1;
  if (i < 0) return toast('Cette photo n\'est plus dans l\'album.', true);
  if (ambient.hidden || !show || !show.asked) openAmbient(true, i); else { show.at = show.order.indexOf(i); slide(0); }
  if (show) { show.paused = true; clearTimeout(show.next); }
}
function closeSheetQuiet() { if (!sheet.hidden) { sheet.hidden = true; sheet.replaceChildren(); } }
function closeAmbient() {
  ambient.hidden = true; clearTimeout(show.next); ambient.replaceChildren(); ambient.style.background = '';
  const f = show.from; show = null; tell();
  if (f && document.contains(f)) focus(f); else refocus(screen);
}
function slide(by) {
  if (!show || !show.photos.length) return;
  const s = show; clearTimeout(s.next);
  s.at = (s.at + by + s.order.length) % s.order.length;
  const p = s.photos[s.order[s.at]], tall = p.h > p.w * .95;
  const face = ambient.children[s.face ^ 1], img = new Image(); img.referrerPolicy = 'no-referrer';
  const later = ms => { if (show === s && !s.paused) s.next = setTimeout(() => slide(1), ms); };
  img.onload = () => {
    if (show !== s) return;
    img.className = tall ? 'tall' : 'move';
    // Une photo verticale garde ses bords : la même, minuscule et étirée, remplit les côtés.
    const halo = tall && picture(shot(p, 32, 32), 'halo');
    face.replaceChildren(...[halo, img].filter(Boolean));
    face.classList.add('on'); ambient.children[s.face].classList.remove('on'); s.face ^= 1; s.failed = 0;
    const n = s.photos[s.order[(s.at + 1) % s.order.length]]; if (n) { const i = new Image(); i.referrerPolicy = 'no-referrer'; i.src = shot(n, 1920, 1080); }
    later((+state.pace || 10) * 1000);
  };
  img.onerror = () => { if (show !== s) return; s.failed = (s.failed || 0) + 1; if (s.failed === 3) api('album', { fresh: true }).then(a => { store.album = a; if (show === s) { s.photos = a.photos; s.order = s.order.filter(i => i < a.photos.length); } }).catch(() => {}); if (s.failed < 12) later(1500); };
  img.src = shot(p, 1920, 1080);
}
function drawAmbient() {
  const info = ambient.children[3], w = store.weather, e = nextEvent(), now = new Date();
  if (!info) return;
  const right = h('div', 'right');
  if (music.title) { const m = h('div', 'bit' + (music.playing ? ' playing' : ''), h('div', '', h('b', 'cut', music.title), h('small', 'cut', music.detail)), disc(music.tiny || music.image)); right.append(m); }
  if (e && midnight(e.start) <= midnight(Date.now(), 1)) right.append(h('div', 'bit', h('div', '', h('b', 'cut', e.title), h('small', 'cut', whenEvent(e))), icon('agenda')));
  if (w) right.append(h('div', 'bit', h('div', '', h('b', '', `${w.temp}°`), h('small', '', label(w.code))), sky(w.code, w.day)));
  sync(info, [h('div', '', h('div', 'big', `${now.getHours()}:${two(now.getMinutes())}`), h('div', 'date', dayName(now, true))), right]);
}
function ambientKey(key) {
  if (key === 'Escape' || key === 'GoBack') return false;
  if (!show.asked) { closeAmbient(); return true; } // la veille s'efface à la première touche
  if (key === 'ArrowRight') slide(1); else if (key === 'ArrowLeft') slide(-1);
  else if (key === 'Enter' && show.photos.length) { show.paused = !show.paused; toast(show.paused ? 'Diaporama en pause.' : 'Diaporama relancé.'); show.paused ? clearTimeout(show.next) : slide(1); }
  else if (key === 'ArrowDown' || key === 'ArrowUp') { const i = ambient.children[3]; i.style.opacity = i.style.opacity === '0' ? 1 : 0; }
  return true;
}

// ---- Météo

const SKY = code => code <= 1 ? 'clear' : code === 2 ? 'partly' : code === 3 ? 'cloud' : code < 50 ? 'mist' : code < 70 || code >= 80 && code < 85 ? 'rain' : code < 80 || code < 90 ? 'snow' : 'storm';
const label = code => code === 0 ? 'Ciel dégagé' : code === 1 ? 'Plutôt dégagé' : code === 2 ? 'Quelques nuages' : code === 3 ? 'Couvert' : code < 50 ? 'Brouillard' : code < 60 ? 'Bruine' : code < 66 ? 'Pluie' : code < 68 ? 'Pluie verglaçante' : code < 80 ? 'Neige' : code < 83 ? 'Averses' : code < 90 ? 'Averses de neige' : 'Orage';
function sky(code, day = true) {
  const k = SKY(code), u = (n, t) => svg('use', Object.assign({ href: '#w-' + n }, t ? { transform: t } : {})), star = day ? 'sun' : 'moon';
  const parts = { clear: [u(star)], partly: [u(star, 'translate(12 -4) scale(.75)'), u('cloud')], cloud: [u('grey', 'translate(14 -2) scale(.7)'), u('cloud')], mist: [u('grey')], rain: [u('grey'), u('drops')], snow: [u('grey'), u('flakes')], storm: [u('grey'), u('bolt')] }[k];
  if (k === 'mist') parts.push(u('mist'));
  return svg('svg', { class: 'w', viewBox: '0 0 48 48' }, ...parts);
}
const cloudShape = (x, y, k, o, grey) => svg('g', { transform: `translate(${x} ${y}) scale(${k})`, opacity: o }, svg('use', { href: grey ? '#w-grey' : '#w-cloud' }));
/** Le paysage du jour : le soleil avance sur sa course et la colline de devant est la courbe des températures. */
function landscape(w) {
  const k = SKY(w.code), night = !w.day, box = $('#sky'), L = w.hours.slice(0, 25), d0 = w.days[0] || {}, d1 = w.days[1] || d0;
  const [high, mid, low, far, near] = night ? (k === 'clear' || k === 'partly' ? ['#070a26', '#1a2468', '#3a4aa0', '#26337f', '#1b2563'] : ['#0b0f2e', '#232c62', '#454f8c', '#2c3670', '#1f2859'])
    : { clear: ['#1246b8', '#2c86ea', '#9ad4ff', '#4384d8', '#2b5cb6'], partly: ['#173f9e', '#2f7ede', '#8cc7f7', '#3f78cf', '#2a55ac'], cloud: ['#3b4c80', '#6176ad', '#a9b8dc', '#5a6da3', '#3f4f86'], mist: ['#4d5b85', '#7d8cb4', '#bcc6de', '#6e7da8', '#4c5a8a'], rain: ['#22315e', '#41578f', '#7d95c4', '#3d5289', '#2b3b6c'], snow: ['#4b68a4', '#86a3d6', '#dbe7fb', '#8fa9d8', '#5f7cb6'], storm: ['#15193f', '#363a72', '#6b6ba6', '#34386d', '#242852'] }[k];
  const T = L.map(x => x.temp), lo = Math.min(...T), hi = Math.max(...T), X = i => 100 + i * 34, Y = v => 366 - (v - lo) / Math.max(6, hi - lo) * 80;
  // Une heure sur trois porte la courbe : entre elles, elle ondule sans marche d'escalier.
  const marks = L.map((x, i) => [i, x]).filter(([i]) => i % 3 === 0), P = marks.map(([i, x]) => [X(i), Y(x.temp)]);
  const flow = l => l.reduce((d, [x, y], i) => { if (!i) return `M${x} ${y}`; const [a, b] = l[i - 1], m = (a + x) / 2; return d + `C${m} ${b} ${m} ${y} ${x} ${y}`; }, '');
  const minutes = t => { const [a, b] = String(t || '').split(':'); return a * 60 + +b || 0; }, now = minutes(w.time.slice(11, 16)), up = minutes(d0.sunrise) || 480, down = minutes(d0.sunset) || 1080;
  const part = night ? ((now - down + 1440) % 1440) / Math.max(60, 1440 - down + minutes(d1.sunrise || '08:00')) : (now - up) / Math.max(60, down - up), at = Math.min(.97, Math.max(.03, part)), sx = 700 - 170 * Math.cos(Math.PI * at), sy = 282 - 216 * Math.sin(Math.PI * at);
  const all = [], id = 'sky' + night;
  all.push(svg('defs', {}, svg('linearGradient', { id: 'gsky', x1: 0, y1: 0, x2: 0, y2: 1 }, svg('stop', { offset: 0, 'stop-color': high }), svg('stop', { offset: .42, 'stop-color': mid }), svg('stop', { offset: .68, 'stop-color': low })), svg('radialGradient', { id: 'gsun' }, svg('stop', { offset: 0, 'stop-color': night ? '#fff7da' : '#fff0b0', 'stop-opacity': night ? .4 : .85 }), svg('stop', { offset: .4, 'stop-color': '#ffe08a', 'stop-opacity': night ? .1 : .32 }), svg('stop', { offset: 1, 'stop-color': '#ffe08a', 'stop-opacity': 0 }))), svg('rect', { width: 960, height: 540, fill: 'url(#gsky)' }));
  if (night && (k === 'clear' || k === 'partly')) for (let i = 0; i < 46; i++) all.push(svg('circle', { cx: (i * 397) % 960, cy: (i * 131) % 250, r: i % 5 ? 1.2 : 2, fill: '#fff', opacity: .35 + (i % 4) * .16 }));
  const grey = k !== 'clear' && k !== 'partly', veil = grey ? .45 : 1;
  all.push(svg('path', { d: 'M530 282A170 216 0 0 1 870 282', fill: 'none', stroke: '#fff3df', 'stroke-opacity': .42 * veil, 'stroke-width': 2.5, 'stroke-dasharray': '1 9', 'stroke-linecap': 'round' }), svg('circle', { cx: sx, cy: sy, r: 130, fill: 'url(#gsun)', opacity: veil }));
  all.push(night ? svg('path', { d: `M${sx - 8} ${sy - 32}a32 32 0 1 0 38 44 26 26 0 0 1-38-44z`, fill: '#fff3c4', opacity: grey ? .6 : 1 }) : svg('circle', { cx: sx, cy: sy, r: 39, fill: '#ffd23f', opacity: grey ? .6 : 1 }));
  const tone = night ? .32 : .92;
  if (k === 'partly') all.push(cloudShape(sx - 26, sy - 34, 3.5, tone), cloudShape(sx > 700 ? 470 : 660, 108, 2.4, tone * .6));
  else if (grey) all.push(cloudShape(330, 84, 4, tone * .7, true), cloudShape(sx - 80, sy - 62, 5, tone, true), cloudShape(560, 96, 3.6, tone * .75, true), cloudShape(730, 78, 4.4, tone * .85, true));
  all.push(svg('path', { d: flow([[-10, 270], [120, 236], [300, 282], [460, 300], [640, 262], [800, 292], [970, 232]]) + 'V540H-10Z', fill: far }), svg('path', { d: flow([[-10, 310], [160, 290], [330, 262], [520, 330], [700, 318], [860, 270], [970, 290]]) + 'V540H-10Z', fill: near }));
  marks.forEach(([i, x], n) => {
    if (x.rain < 30) return;
    const [px, py] = P[n], flakes = SKY(x.code) === 'snow';
    for (let j = 0; j < Math.round(x.rain / 7); j++) { const a = px - 40 + (j % 4) * 24 + (j >> 2) * 9, b = py - 104 + (j >> 2) * 17 + (j % 2) * 7; all.push(flakes ? svg('circle', { cx: a, cy: b, r: 2.6, fill: '#fff', opacity: .85 }) : svg('path', { d: `M${a} ${b}l-5 17`, stroke: '#b4e1ff', 'stroke-width': 2.6, 'stroke-linecap': 'round', opacity: .75 })); }
    if (SKY(x.code) === 'storm') all.push(svg('path', { d: `M${px + 6} ${py - 92}l-13 20h9l-5 16 17-23h-10l7-13z`, fill: '#ffd23f' }));
  });
  const last = P[P.length - 1], ground = svg('svg', { class: 'ground', viewBox: '0 240 960 300' }), curve = flow([...P, [970, last[1]]]);
  ground.append(svg('path', { d: flow([[-10, P[0][1] + 14], [52, P[0][1] + 5], ...P, [970, last[1]]]) + 'V540H-10Z', fill: '#141a4d' }), svg('path', { d: curve, fill: 'none', stroke: '#ffd23f', 'stroke-width': 5, 'stroke-linecap': 'round' }));
  marks.forEach(([i, x], n) => { const [px, py] = P[n]; ground.append(svg('circle', { cx: px, cy: py, r: 6, fill: '#fff3df', stroke: '#141a4d', 'stroke-width': 3.5 }), svg('text', { x: px, y: py - 16 }, x.temp + '°'), svg('text', { x: px, y: py + 29, class: i ? 'h' : 'h now' }, i ? x.time.slice(11, 13).replace(/^0/, '') + 'h' : 'Là')); });
  box.replaceChildren(svg('svg', { viewBox: '0 0 960 540' }, ...all), ground); box.hidden = false;
}
async function loadWeather(fresh) { store.weather = await api('weather', { fresh: !!fresh }); if (page.minis) page.minis(); return store.weather; }
views.meteo = async (arg, t) => {
  backdrop('');
  try {
    const w = await loadWeather();
    if (!alive(t)) return;
    landscape(w);
    const now = h('div', 'now'), town = button('place', w.city, async () => { const c = await platform('ask', { title: 'Ta ville' }).catch(() => ''); if (c) attempt(api('city', { name: c }).then(s => { state = s; go('meteo'); })); }), clean = x => String(x || '').replace(/^0/, '').replace(':', 'h');
    town.dataset.key = 'ville';
    const say = (deg, title, ...more) => sync(now, [h('div', 'deg', deg + '°'), h('div', '', h('h3', '', title), more.map(x => h('p', '', x)))]);
    const today = () => say(w.temp, label(w.code), `Ressenti ${w.feels}°, vent ${w.wind} km/h`);
    const other = d => say(d.max, cap(dayName(d.date + 'T12:00', true)), label(d.code), `Pluie ${d.rain} %, minimum ${d.min}°`);
    today();
    const wet = w.hours.slice(0, 25).find(x => x.rain >= 40), d0 = w.days[0], fact = (art, a, b) => h('div', 'fact', art, h('div', '', h('b', '', a), h('small', '', b)));
    const when = wet && (wet === w.hours[0] ? (wet.code >= 50 ? 'en ce moment' : 'possible') : 'vers ' + clean(wet.time.slice(11, 13)) + 'h');
    const row = h('div', 'days', w.days.map((d, i) => h('div', { class: 'day', 'data-key': d.date, ok: () => {}, seen: () => i ? other(d) : today() }, sky(d.code), h('div', '', h('small', '', i ? cap(dayName(d.date + 'T12:00')) : 'Aujourd\'hui'), h('b', '', d.max + '°', h('i', '', d.min + '°'))))));
    screen.append(now, h('div', 'facts', town, d0 && fact(sky(0, true), 'Coucher ' + clean(d0.sunset), 'Lever ' + clean(d0.sunrise)), fact(sky(wet ? wet.code >= 50 ? wet.code : 61 : 2), wet ? (SKY(wet.code) === 'snow' ? 'Neige ' : 'Pluie ') + when : 'Pas de pluie', wet ? `${wet.rain} % de risque` : 'Dans les 24 h')), row);
    page.day = i => focus(row.children[Math.min(i, row.children.length - 1)]);
    if (w.stale) toast(w.stale, true);
    screen.$ready = true; if (page.want !== undefined) { wantFocus = false; page.day(page.want); } else if (wantFocus && !layer()) { wantFocus = false; focus(row.firstChild); }
  } catch (e) { if (alive(t)) { screen.append(h('div', { style: 'position:absolute;top:100px' }, guideTo('Pas de météo', e.message))); ready(); } }
};

// ---- Matin : la journée d'un coup d'œil, avec la radio

views.matin = async (arg, t) => {
  backdrop('');
  const top = h('div', 'aube'), day = h('div', 'jourdhui'), dial = h('div', 'poste');
  screen.append(top, day, dial);
  const hello = () => { const d = new Date(), n = d.getHours(); return n < 12 ? 'Bonjour' : n < 18 ? 'Bon après-midi' : 'Bonsoir'; };
  const draw = () => {
    if (!alive(t)) return;
    const w = store.weather, d = new Date(), d0 = w && w.days[0], wet = w && w.hours.slice(0, 14).find(x => x.rain >= 40);
    sync(top, [h('h1', '', `${d.getHours()}:${two(d.getMinutes())}`), h('h3', '', `${hello()}, ${d.toLocaleDateString('fr-FR', { weekday: 'long', day: 'numeric', month: 'long' })}`),
      w && h('div', 'ciel', sky(w.code, w.day), h('b', '', w.temp + '°'), h('div', '', h('b', '', label(w.code)), h('span', '', `${w.city}, de ${d0.min}° à ${d0.max}°`), h('span', '', wet ? `${SKY(wet.code) === 'snow' ? 'Neige' : 'Pluie'} ${wet === w.hours[0] ? 'en ce moment' : 'vers ' + +wet.time.slice(11, 13) + 'h'}` : 'Pas de pluie prévue')))]);
    const from = midnight(Date.now(), 0), to = midnight(Date.now(), 1), n = Date.now(), all = store.events.filter(e => e.start < to && e.end > from).sort((a, b) => b.allDay - a.allDay || a.start - b.start), left = all.filter(e => e.allDay || e.end > n), next = nextEvent();
    sync(day, [h('header', '', h('span', '', 'Aujourd\'hui'), left.length > 0 && h('small', '', left.length + ' rendez-vous')), left.slice(0, 3).map(e => h('div', { class: 'rdv', 'data-key': 'r' + e.start + e.title }, h('span', '', e.allDay ? 'Jour' : hour(e.start)), h('div', '', h('b', left.length > 2 ? 'cut' : 'two', e.title), e.place && h('small', 'cut', e.place)))),
      left.length > 3 && h('p', '', `et ${left.length - 3} de plus`),
      !left.length && h('p', 'libre', !state.calendars ? 'Relie ton agenda dans les réglages.' : all.length ? 'Plus rien aujourd\'hui.' : 'Rien de prévu aujourd\'hui.'), !left.length && next && h('p', '', `Ensuite : ${next.title}, ${whenEvent(next).toLowerCase()}`)]);
    const on = music.title, k = (name, sign, text, ok) => { const b = button(sign, text, ok); b.dataset.key = name; return b; };
    sync(dial, [h('div', 'onde', icon('radio'), on && music.image && picture(music.image, /^data:/.test(music.image) ? 'logo' : '')), h('div', 'titre', h('b', 'cut', on ? music.title : 'RTL2'), h('small', 'cut', on ? music.playing ? music.detail || 'En direct' : 'En pause' : 'Appuie sur Lecture')),
      k('toggle', on && music.playing ? 'pause' : 'play', on && music.playing ? 'Pause' : 'Lecture', () => (music.title ? control('toggle') : rtl2())), k('meteo', 'meteo', 'Météo', () => go('meteo')), k('agenda', 'agenda', 'Agenda', () => go('agenda'))]);
    if (cur && !document.contains(cur) && !layer()) focus(usable(dial)[0]);
  };
  const rtl2 = async () => { const l = await api('stations').catch(() => []); if (!alive(t)) return; const s = l.find(x => /^rtl\s*2$/i.test(x.name)) || { name: 'RTL2', url: 'http://icecast.rtl2.fr/rtl2-1-44-128' }; await playRadio(s); };
  page.music = page.minis = page.minute = draw;
  draw(); screen.$ready = true; wantFocus = false; focus(usable(dial)[0]);
  if (!(music.source === 'radio' && music.playing && /^rtl\s*2$/i.test(music.title))) rtl2();
  await Promise.all([loadWeather().then(w => { if (alive(t)) landscape(w); }).catch(() => {}), loadAgenda().catch(() => {})]);
  draw();
};

// ---- Agenda

async function loadAgenda(fresh) { if (!state.calendars) { store.events = []; return {}; } const a = await api('agenda', { fresh: !!fresh }); store.events = a.events; if (page.minis) page.minis(); return a; }
function nextEvent() { const n = Date.now(); return store.events.find(e => !e.allDay && e.end > n && e.start < n + 7 * 864e5) || store.events.find(e => e.allDay && e.end > n && e.start < n + 2 * 864e5); }
function whenEvent(e) {
  const n = Date.now(), d = Math.round((midnight(e.start) - midnight(n)) / 864e5);
  if (e.start <= n) return e.allDay ? 'Aujourd\'hui' : `En cours, jusqu'à ${hour(e.end)}`;
  if (d === 0 && !e.allDay && e.start - n < 36e5) return `Dans ${Math.max(1, Math.round((e.start - n) / 60000))} min`;
  return (d === 0 ? 'Aujourd\'hui' : d === 1 ? 'Demain' : cap(dayName(e.start))) + (e.allDay ? '' : ' à ' + hour(e.start));
}
const TINTS = ['mandarine', 'bleu', 'rose', 'vert', 'jaune', 'rouge'];
const DAYS = ['mandarine', 'jaune', 'rose', 'vert', 'bleu', 'mauve', 'rouge'];
views.agenda = async (arg, t) => {
  backdrop('');
  if (!state.calendars) { screen.append(h('div', 'bandeau', h('h1', '', 'Agenda')), h('div', { style: 'position:absolute;top:100px' }, guideTo('Relie ton agenda', 'Google Agenda, iCloud ou Outlook : colle son adresse secrète dans les réglages. Zappette le lit sans jamais le modifier.'))); return ready(); }
  const cols = h('div', 'week hs', DAYS.slice(0, 5).map((c, i) => h('div', 'jour ghost' + (i ? '' : ' today'))));
  screen.append(cols);
  try {
    const a = await loadAgenda(arg);
    if (!alive(t)) return;
    const several = new Set(a.events.map(e => e.calendar)).size > 1;
    const detail = e => openSheet('', h('h2', '', e.title), h('p', '', e.allDay ? 'Toute la journée' : `${cap(dayName(e.start, true))}, de ${hour(e.start)} à ${hour(e.end)}`), e.place && h('p', '', e.place), e.notes && h('p', 'notes', e.notes), h('div', 'push'), h('div', 'do', button('', 'Fermer', closeSheet), button('refresh', 'Relire l\'agenda', () => { closeSheet(); go('agenda', true); })));
    const draw = () => Array.from({ length: 14 }, (_, i) => {
      const from = midnight(Date.now(), i), to = midnight(Date.now(), i + 1), l = a.events.filter(e => e.start < to && (e.end > from || e.start === from)).sort((x, y) => y.allDay - x.allDay || x.start - y.start), n = Date.now();
      // Aujourd'hui, ce qui est passé laisse la place à ce qui vient.
      const left = i ? l : l.filter(e => e.allDay || e.end > n), kept = left.length ? left : l, room = i ? 5 : kept.length > 3 ? 5 : 3, next = !i && kept.find(e => !e.allDay && e.end > n);
      return h('div', { class: 'jour' + (i ? '' : ' today') + (i || kept.length > 3 ? ' tight' : ''), 'data-key': 'j' + from, style: `--c:var(--${DAYS[i % 7]})` },
        h('header', '', h('span', '', i === 0 ? 'Aujourd\'hui' : i === 1 ? 'Demain' : cap(dayName(from))), h('b', '', new Date(from).getDate()), (new Date(from).getDate() === 1 || i === 0) && h('small', '', new Date(from).toLocaleDateString('fr-FR', { month: 'long' }))),
        kept.slice(0, room).map(e => h('div', { class: 'event' + (e.end < n && !e.allDay ? ' past' : ''), 'data-key': from + e.title + e.start, ok: () => detail(e) },
          !e.allDay && h('span', '', hour(e.start), several && h('i', { style: `background:var(--${TINTS[e.calendar % 6]})` })), h('b', 'two', e.title), e === next ? h('small', 'cut', [whenEvent(e), e.place].filter(Boolean).join(', ')) : !i && kept.length < 4 && e.place && h('small', 'cut', e.place))),
        !l.length && h('div', { class: 'free', 'data-key': 'f' + from, ok: () => {} }, 'Rien de prévu'), kept.length > room && h('p', '', `et ${kept.length - room} de plus`));
    });
    cols.replaceChildren(...draw());
    page.minute = () => { sync(cols, draw()); if (cur && !document.contains(cur) && !layer()) focus(usable(cols)[0]); };
    const reach = c => { const by = c.offsetLeft - 16; cols.scrollTo({ left: Math.max(0, c.offsetLeft + c.offsetWidth > cols.scrollLeft + 850 ? c.offsetLeft + c.offsetWidth - 850 : by < cols.scrollLeft ? by : cols.scrollLeft), behavior: 'smooth' }); };
    // Les colonnes se parcourent en largeur : gauche et droite changent de jour.
    page.step = dir => {
      if (!cur || !cols.contains(cur)) return false;
      const c = cur.closest('.jour'), all = usable(c), at = all.indexOf(cur);
      if (dir === 'up' || dir === 'down') { const n = all[at + (dir === 'up' ? -1 : 1)]; if (n) focus(n); return true; }
      const n = dir === 'left' ? c.previousElementSibling : c.nextElementSibling; if (!n) return dir === 'right';
      const l = usable(n); focus(l[Math.min(at, l.length - 1)]); reach(n);
      return true;
    };
    page.day = i => { const c = cols.children[i]; if (c) { focus(usable(c)[0]); reach(c); } };
    // Rendez-vous choisi sur le téléphone : sa colonne arrive, puis son détail s'ouvre par-dessus.
    page.event = o => {
      const e = a.events.find(x => x.start === o.start && x.title === o.title);
      if (!e) return toast('Ce rendez-vous a changé. Relis l\'agenda sur le téléphone.', true);
      const c = cols.children[Math.max(0, Math.round((midnight(e.start) - midnight(Date.now())) / 864e5))];
      if (c && sheet.hidden) { focus([...c.querySelectorAll('.event')].find(x => x.dataset.key.endsWith(e.title + e.start)) || usable(c)[0]); reach(c); }
      detail(e);
    };
    if (a.stale) toast(a.stale, true);
    screen.$ready = true; if (page.wantEvent) { wantFocus = false; page.event(page.wantEvent); } else if (page.want !== undefined) { wantFocus = false; page.day(page.want); } else if (wantFocus && !layer()) { wantFocus = false; focus(usable(cols)[0]); }
  } catch (e) { if (alive(t)) { cols.remove(); screen.append(h('div', { style: 'position:absolute;top:100px' }, guideTo('L\'agenda ne s\'ouvre pas', e.message))); ready(); } }
};

// ---- Maison

const MOODS = [['normal', 'Normale'], ['dim', 'Tamisée'], ['read', 'Lecture'], ['night', 'Veilleuse'], ['sunset', 'Coucher de soleil'], ['ocean', 'Océan'], ['cycle', 'Couleurs qui alternent'], ['disco', 'Boîte de nuit']];
const COLOURS = [[0, 100], [25, 100], [45, 90], [120, 90], [165, 90], [200, 85], [230, 90], [275, 85], [310, 80], [340, 70]];
const lampColour = d => d.coloured ? `hsl(${d.hue},${40 + d.saturation * .55}%,68%)` : d.whites ? `hsl(${d.warmth > 60 ? 210 : 40},${Math.abs(d.warmth - 60) + 30}%,82%)` : '#ffe2a0';
const says = d => !d.known ? 'État inconnu' : d.cut ? 'Interrupteur coupé' : !d.via ? 'Ne répond pas' : !d.on ? (d.wall || !d.light ? 'Éteint' : 'Éteinte') : d.dims || d.coloured ? d.bright + ' %' : d.light && !d.wall ? 'Allumée' : 'Allumé';
var events_home = d => { store.home = d; if (page.home) page.home(); else if (page.minis) page.minis(); };
function order(p) { return attempt(Promise.resolve(p).then(v => { if (v && v.devices) events_home(v); else if (typeof v === 'string' && v) toast(v); })); }
views.maison = async (arg, t) => {
  backdrop('');
  const top = h('div', 'bandeau', h('h1', '', 'Maison'));
  screen.append(top);
  if (!state.house) { screen.append(h('div', { style: 'position:absolute;top:100px' }, guideTo('Tes lumières sur la TV', 'Dans Zappette sur ton téléphone, va dans Réglages, puis « Zappette sur la TV ». Lumières, interrupteurs et prises arrivent ici.'))); return ready(); }
  screen.append(h('div', 'hint', 'OK : allumer ou éteindre. OK maintenu : intensité et couleurs.'));
  const box = h('div', { class: 'vs', style: 'top:86px', 'data-pad': 0 });
  screen.append(box);
  const draw = () => {
    const l = store.home && store.home.devices; if (!l) return;
    const inside = cur && box.contains(cur), key = inside ? cur.dataset.key : null, top = box.scrollTop, xs = [...box.querySelectorAll('.hs')].map(e => e.scrollLeft);
    const act = (key, name, text, ok, cls) => { const b = button(name, text, ok, cls); b.dataset.key = key; return b; };
    const rooms = [...new Set(l.map(d => d.room))].sort((a, b) => !a - !b || a.localeCompare(b, 'fr'));
    const cinema = store.home.cinema && store.home.cinema.room !== undefined;
    box.replaceChildren(h('div', 'row', h('div', 'hs', act('off', 'power', 'Tout éteindre', () => order(api('homeMood', { act: 'off' }))), act('cinema', 'film', cinema ? 'Fin du cinéma' : 'Cinéma', () => order(api('homeMood', { act: 'cinema' })), cinema ? 'here' : ''), MOODS.map(([id, n]) => act(id, '', n, () => order(api('homeMood', { act: id })))))),
      ...rooms.map(r => h('div', 'row', h('h3', '', r || (rooms.length > 1 ? 'Autres' : 'Appareils')), h('div', 'hs', l.filter(d => d.room === r).map(d => tile(d))))));
    box.scrollTop = top; [...box.querySelectorAll('.hs')].forEach((e, i) => e.scrollLeft = xs[i] || 0);
    if (key) { cur = null; const e = usable(box).find(e => e.dataset.key === key); if (e) { cur = e; e.classList.add('on'); if (sheet.hidden && ambient.hidden) e.focus({ preventScroll: true }); else cur = usable(layer()).find(x => x.classList.contains('on')) || cur; } }
    if (!screen.$ready) { screen.$ready = true; if (wantFocus && !layer()) { wantFocus = false; focus(box.querySelector('.tile') || usable(box)[0]); } }
  };
  page.home = () => { if (sheet.hidden) draw(); else sheet.$stale = true; };
  if (store.home) draw();
  const load = () => api('home').then(d => { if (alive(t)) { store.home = d; page.home(); } });
  load().catch(e => { if (alive(t)) { toast(e.message, true); ready(); } });
  // Une lampe changée depuis le téléphone ou au mur se voit ici sans attendre la minute.
  let count = 0; page.second = () => { if (++count % 20 === 0 && ambient.hidden && sheet.hidden) load().catch(() => {}); };
};
function tile(d) {
  const lit = d.on && d.via && !d.cut;
  const e = h('div', { class: 'tile' + (lit ? ' lit' : '') + (d.known && !d.via && !d.cut ? ' lost' : ''), 'data-key': d.id, style: `--lamp:${lampColour(d)}`, ok: () => {
    // La tuile répond tout de suite ; la vraie réponse la corrigera au besoin.
    d.on = !(d.on && !d.cut); if (page.home) page.home(); order(api('homeSet', { id: d.id, change: { on: d.on } }).catch(x => { api('home').then(events_home).catch(() => {}); throw x; }));
  }, long: () => lampSheet(d) }, lit && h('div', { class: 'fill', style: `transform:scaleX(${d.dims || d.coloured ? Math.max(.06, d.bright / 100) : 1})` }), icon(d.wall ? 'wall' : d.lamp || d.light ? 'maison' : 'plug'), h('b', 'cut', d.name), h('small', '', says(d)));
  return e;
}
function slider(cls, value, change) {
  const i = h('i'), put = () => i.style.transform = cls ? `translateX(${value / 100 * 340 + 10}px)` : `scaleX(${value / 100})`; put();
  let wait;
  return h('div', { class: 'slider ' + cls, side: by => { value = Math.max(cls ? 0 : 5, Math.min(100, value + by * 5)); put(); clearTimeout(wait); wait = setTimeout(() => change(value), 180); } }, i);
}
function lampSheet(d) {
  const set = change => order(api('homeSet', { id: d.id, change }));

  openSheet('', h('h2', '', d.name), h('p', '', [d.room, says(d)].filter(Boolean).join(', ')),
    h('div', 'moods switch', (l => d.on && !d.cut ? l.reverse() : l)([button('power', 'Allumer', () => set({ on: true })), button('power', 'Éteindre', () => set({ on: false }))])),
    d.dims && [h('h3', '', 'Intensité'), slider('', d.bright || 50, v => set({ bright: v }))], d.whites && [h('h3', '', 'Blanc chaud ou froid'), slider('warm', d.warmth, v => set({ warmth: v }))],
    d.colours && [h('h3', '', 'Couleur'), h('div', 'swatches pills', COLOURS.map(([hue, saturation]) => h('div', { class: 'swatch', style: `--c:hsl(${hue},${saturation}%,60%)`, 'aria-label': `Teinte ${hue}`, ok: () => set({ hue, saturation }) })))],
    d.lamp && (d.dims || d.colours) && [h('h3', '', 'Ambiance'), h('div', 'moods', MOODS.filter(m => d.colours || ['normal', 'dim', 'read', 'night'].includes(m[0])).map(([id, n]) => button('', n, () => set({ mood: id }))))]);
}
{ const plain = closeSheet; closeSheet = () => { plain(); if (sheet.$stale) { sheet.$stale = false; if (page.home) page.home(); } }; }

// ---- Réglages

function qr(text) {
  const q = qrcode(0, 'M'); q.addData(text); q.make();
  const n = q.getModuleCount(); let d = '';
  for (let y = 0; y < n; y++) for (let x = 0; x < n; x++) if (q.isDark(y, x)) d += `M${x} ${y}h1v1h-1z`;
  return svg('svg', { viewBox: `0 0 ${n} ${n}`, 'shape-rendering': 'crispEdges' }, svg('path', { d, fill: '#101437' }));
}
views.reglages = async (arg, t) => {
  backdrop('');
  screen.append(h('div', 'bandeau', h('h1', '', 'Réglages')));
  const left = h('div', 'qr'), box = h('div', { class: 'vs opts', 'data-pad': 4 });
  screen.append(left, box);
  page.leave = () => api('setup', { on: false }).catch(() => {});
  const opt = (key, name, title, detail, value, ok, colour) => h('div', { class: 'opt', 'data-key': key, ok, style: colour ? `--c:var(--${colour})` : '' }, icon(name), h('div', '', h('b', '', title), h('small', '', detail)), value && h('em', '', value));
  const cycle = (key, values) => () => attempt(api('set', { key, value: values[(values.indexOf(state[key]) + 1) % values.length] }).then(s => { state = s; draw(); }));
  const phone = () => toast('Scanne le code avec ton téléphone.');
  const forget = (title, text, method) => () => openSheet('', h('h2', '', title), h('p', '', text), h('div', 'push'), h('div', 'do', button('', 'Garder', closeSheet), button('', 'Retirer', () => { closeSheet(); attempt(api(method).then(() => toast('C\'est retiré.'))); })));
  let overlay = null, listens = null, dreams = null;
  const rooms = () => ['', ...new Set((store.home ? store.home.devices : []).filter(d => d.light).map(d => d.room).filter(Boolean))];
  const updateNow = () => {
    if (!state.mac) return phone();
    if (!state.update) return attempt(api('checkUpdate').then(text => toast(text)));
    toast('Copie depuis ton Mac…');
    attempt(platform('update').then(text => toast(text)));
  };
  const reminderSheet = () => openSheet('', h('h2', '', 'Rappels à l\'écran'),
    h('p', '', overlay ? 'Ils s\'affichent en haut à droite pendant douze secondes, même dans une autre appli.' : 'Pour qu\'ils s\'affichent dans les autres applis, la TV doit l\'autoriser une fois.'),
    state.reminders.slice(0, 5).map(r => { const b = button('bell', '', () => attempt(api('remind', { channel: r.channel, title: r.title, start: r.start }).then(text => { toast(text); reminderSheet(); }))); b.append(h('span', 'cut', `${r.title}, ${r.channel}, ${hour(r.start)}`)); return h('div', 'rem', b); }),
    state.reminders.length ? h('small', '', 'OK retire un rappel.') : h('p', '', 'Pour en ajouter un, ouvre la fiche d\'une émission à venir.'), h('div', 'push'),
    h('div', 'do', !overlay && button('reglages', 'Autoriser sur la TV', () => attempt(platform('overlay', { ask: true }))), button('play', 'Voir un exemple dans 10 secondes', () => { closeSheet(); toast('Ouvre une autre appli pour voir ce que ça donne.'); attempt(platform('example')); })));
  const askOverlay = () => Promise.all(['overlay', 'listener', 'screensaver'].map(a => platform(a).catch(() => null))).then(l => { if (alive(t)) { [overlay, listens, dreams] = l; draw(); } });
  page.shown = askOverlay;
  const eveningSheet = () => openSheet('', h('h2', '', 'Soirée film'), h('p', '', 'Les lumières baissent au lancement, remontent un peu pendant une pause, et reviennent comme avant à la fin.'),
    h('p', '', listens ? 'La TV voit les pauses de Netflix, OQEE et des autres applis pendant la soirée.' : 'Pour suivre les pauses de Netflix, OQEE et des autres applis, la TV doit autoriser Zappette une fois, sous « Accès aux notifications ». Zappette n\'en lit aucune.'), h('div', 'push'),
    h('div', 'do', !listens && button('reglages', 'Autoriser sur la TV', () => attempt(platform('listener', { ask: true }))), rooms().length > 2 && button('maison', 'Pièce : ' + (state.room || 'toute la maison'), () => cycle('room', rooms())().then(eveningSheet)), state.evening && button('power', 'Rallumer maintenant', () => { closeSheet(); eveningOff(); })));
  const draw = () => {
    sync(box, [
      opt('update', 'refresh', state.update ? `Installer la version ${state.update}` : 'Mises à jour', state.mac ? `Gardées par ${state.mac}` : 'Depuis ton Mac, grâce au téléphone', state.update ? 'Prête' : state.mac ? 'Vérifier' : 'À relier', updateNow, 'vert'),
      opt('city', 'meteo', 'Ville', 'Pour la météo', state.city, async () => { const c = await platform('ask', { title: 'Ta ville' }).catch(() => ''); if (c) attempt(api('city', { name: c }).then(s => { state = s; loadWeather().catch(() => {}); draw(); })); }, 'bleu'),
      opt('calendars', 'agenda', 'Agenda', state.calendars ? 'Se change depuis le téléphone' : 'Avec le téléphone', state.calendars ? 'Relié' : 'À relier', phone, 'mandarine'),
      opt('album', 'photos', 'Album Google Photos', state.album ? 'Se change depuis le téléphone' : 'Avec le téléphone', state.album ? 'Relié' : 'À relier', phone, 'rose'),
      opt('spotify', 'musique', 'Spotify', state.spotify ? (state.speaker ? 'Joue sur ' + state.speaker : 'Joue sur cette TV') : 'Avec le téléphone, compte Premium', state.spotify ? 'Relié' : 'À relier', state.spotify ? forget('Retirer Spotify ?', 'Zappette n\'aura plus accès à ta musique. Ton compte Spotify ne change pas.', 'musicForget') : phone, 'vert'),
      opt('house', 'maison', 'Maison', state.house ? 'Lumières, interrupteurs et prises' : 'Depuis Zappette sur le téléphone', state.house ? 'Reliée' : 'À relier', state.house ? forget('Retirer la maison ?', 'La TV oublie tes appareils. Rien ne change sur ton téléphone.', 'homeForget') : phone, 'jaune'),
      opt('pilots', 'check', 'Pilotage', (state.pilots || []).length ? 'Par ' + state.pilots.join(', ') : 'Depuis Zappette sur le téléphone, « Zappette TV »', (state.pilots || []).length ? 'Autorisé' : 'Aucun', (state.pilots || []).length ? forget('Ne plus être pilotée ?', 'Chaque appareil devra redemander l\'autorisation.', 'pilotForget') : phone, 'vert'),
      opt('films', 'pourtoi', 'Films et séries', state.films ? 'Tes abonnements, repris du téléphone' : 'Depuis Zappette sur le téléphone', state.films ? 'Reliés' : 'À relier', phone, 'rose'),
      opt('lead', 'bell', 'Rappels d\'agenda', 'Avant chaque rendez-vous', { 0: 'Jamais', 10: '10 min avant', 30: '30 min avant', 60: '1 h avant' }[state.lead] || state.lead + ' min', cycle('lead', ['60', '30', '10', '0']), 'mandarine'),
      opt('reminders', 'bell', 'Rappels à l\'écran', state.reminders.length ? `${state.reminders.length} émission${state.reminders.length > 1 ? 's' : ''} à venir` : 'Émissions et rendez-vous', overlay === false ? 'À autoriser' : 'Voir', reminderSheet, 'mandarine'),
      opt('video', 'videos', 'YouTube', 'Ajoute playlists et chaînes avec le téléphone', '', phone, 'rouge'),
      opt('sounds', 'speaker', 'Sons de l\'interface', 'Touches, ouverture et rappels', { off: 'Aucun', soft: 'Doux', loud: 'Plus forts' }[state.sounds], () => cycle('sounds', ['soft', 'loud', 'off'])().then(() => { sounds.level(state.sounds); sounds.play('done'); }), 'bleu'),
      opt('idle', 'photos', 'Veille', 'Photos, heure et météo quand tu ne touches à rien', state.idle === '0' ? 'Jamais' : `${state.idle} min`, cycle('idle', ['2', '5', '10', '30', '0'])),
      opt('dream', 'photos', 'Écran de veille de la TV', 'Photos, heure et météo, même hors de Zappette', dreams ? 'Zappette' : 'À choisir', () => attempt(platform('screensaver', { ask: true }).then(on => on && toast('C\'est déjà Zappette.'))), 'rose'),
      opt('evening', 'film', 'Soirée film', state.house ? (state.room ? 'Dans : ' + state.room : 'Toute la maison') : 'Demande des lumières reliées', state.house ? (listens === false ? 'À autoriser' : 'Voir') : 'À relier', state.house ? eveningSheet : phone, 'jaune'),
      opt('row', 'accueil', 'Rangée sur l\'accueil de la TV', '« Ce soir à la télé » hors de Zappette', 'Demander', () => attempt(platform('homeRow')), 'jaune'),
      opt('pace', 'photos', 'Diaporama', 'Durée de chaque photo', `${state.pace} s`, cycle('pace', ['6', '10', '20', '45'])),
      opt('order', 'shuffle', 'Ordre des photos', 'Pour la veille et le diaporama', state.order === 'album' ? 'De l\'album' : 'Au hasard', cycle('order', ['shuffle', 'album'])),
      h('small', '', `Zappette TV ${state.version}. Guides : Catch-up TV & More, Télérama, Free. Météo : Open-Meteo.`)]);
  };
  draw(); page.state = draw; ready(); askOverlay();
  try {
    const s = await api('setup', { on: true });
    if (!alive(t)) return api('setup', { on: false }).catch(() => {});
    if (!s.url) throw new Error('La TV n\'est pas reliée au réseau.');
    left.append(h('div', 'code', qr(s.url)), h('ol', '', h('li', '', 'Scanne ce code avec ton téléphone, sur le même Wi-Fi.'), h('li', '', 'Ou envoie tes réglages depuis Zappette, avec ce code :')), h('div', 'word', s.code.slice(0, 5) + ' ' + s.code.slice(5)));
  } catch (e) { if (alive(t)) left.append(h('p', '', e.message)); }
};

// ---- Ce que l'appli annonce

let remindEnd;
/** Même bandeau que celui des autres applis, dessiné par la page quand Zappette est à l'écran. */
function remindBanner(n) {
  const box = $('#remind');
  box.replaceChildren(h('i'), h('div', '', h('b', 'two', n.title), h('span', '', n.line)));
  box.hidden = false; sounds.play('remind'); clearTimeout(remindEnd); remindEnd = setTimeout(() => { box.hidden = true; }, 12000);
}
/** La sélection quitte le menu : la page demandée la prendra. */
function leaveRail() { wantFocus = true; if (cur && rail.contains(cur)) cur.classList.remove('on'); cur = null; }
function pairSheet(p) {
  if (!ambient.hidden) closeAmbient();
  touched = Date.now();
  const say = on => { closeSheet(); attempt(api('pilotAnswer', { check: p.check, on }).then(text => toast(text))); };
  openSheet('', h('h2', 'two', `${p.name} veut piloter Zappette`), h('p', '', 'Il pourra chercher, lancer des vidéos et changer de page sur cette TV. Accepte seulement si tu viens de le demander, et si le même nombre s\'y affiche :'),
    h('div', 'check', p.check), h('div', 'push'), h('div', 'do', button('check', 'Autoriser', () => say(true)), button('', 'Refuser', () => say(false))));
}
const events = {
  state(s) { const had = state.album; const text = s.text; state = s; drawRail(); if (text) toast(text); if (page.state) page.state(); refresh(); if (s.album && !had) loadAlbum().catch(() => {}); if (s.album !== had) store.album = null; },
  home: d => events_home(d),
  reminder: n => remindBanner(n),
  progress: p => toast(`Copie depuis ton Mac : ${p.percent} %`),
  radio(r) { if (music.source !== 'radio') return; if (r.error && /^http:/.test(music.url)) playRadio({ name: music.title, url: music.url.replace('http:', 'https:') }); else if (r.error) { setMusic({}); toast(r.error, true); } else setMusic(Object.assign({}, music, { detail: r.title || 'En direct', playing: r.playing })); },
  claude: o => { if (page.step) page.step(o.step); },
  evening(o) { state.evening = o.on; if (page.minis) page.minis(); },
  open(o) { if (o.pair) return pairSheet(o.pair); if (o.video) { if (!page.name) go('accueil'); return playVideo(o.video); } if (!ambient.hidden) closeAmbient(); leaveRail(); go(o.page); },
  media(m) { control(m.key); if (page.rouse) page.rouse(); },
  clip(o) { if (page.clipSays) page.clipSays(o); },
  heard(o) { hear(o); },
  video(o) {
    const was = tvVideo; tvVideo = o; touched = Date.now(); body.classList.toggle('watch', o.on && !o.full);
    if (!o.on || o.full) highVideo = false; else if (was.full) { clearTimeout(dodging); dodging = setTimeout(dodge, 600); }
    if (o.full && !ambient.hidden) closeAmbient();
    if (was.on !== o.on || was.full !== o.full) { drawRail(); if (was.full && !o.full) { sounds.play('back'); if (o.on) toast('La vidéo continue. « En lecture », dans le menu, la remet en grand.'); if (page.name === 'platine') go('platine'); else if (page.shown) page.shown(); } }
  },
  /** L'appli reprend ce que l'animation tenait : une chaîne ou une vidéo arrive. */
  rid() {
    if (page.name !== 'platine' || !page.leave) return;
    const mine = page; mine.leave();
    setTimeout(() => { if (page === mine && !asleep && !tvVideo.full) go('platine'); }, 6000); // rien n'est venu : l'animation reprend
  },
  /** Demandes d'un appareil autorisé, déjà vérifiées par le cœur. */
  pilot(o) {
    if (o.do === 'music') {
      if (o.key !== 'refresh' && o.key !== 'started') return control(o.key);
      if (o.key === 'started') { radioStop(); videoStop(); }
      setTimeout(pollMusic, 700); setTimeout(pollMusic, 3000); return;
    }
    if (o.do === 'evening') { state.evening = o.on; if (o.on) platform('evening').catch(() => {}); toast(o.on ? 'Soirée film.' : 'Les lumières reviennent.'); if (page.minis) page.minis(); return; }
    if (o.do === 'note') return toast(o.text);
    if (o.do === 'quiet') { radioStop(); setTimeout(pollMusic, 2500); return; }
    if (o.do === 'kept') { state.kept = o.value; if (page.kept) page.kept(); return; }
    if (o.do === 'pulse') { lamp.pace(o.value); if (page.glows) page.glows(); return toast(o.value ? 'Les lampes suivent en douceur.' : 'Les lampes suivent le rythme.'); }
    if (o.do === 'glow') { setTimeout(() => page.glows && page.glows()); lamp.pick(o.ids, o.name); return toast(o.ids.length > 1 ? o.name + ' suivent la musique.' : o.ids.length ? `« ${o.name} » suit la musique.` : 'Les lampes ne suivent plus la musique.'); }
    if (o.do === 'lyrics') { state.lyrics = o.value; state.lag = o.lag; return songbook.redo(); }
    if (o.do === 'series' || o.do === 'marks') { if (page.name === 'pourtoi' && sheet.hidden) go('pourtoi'); return; }
    touched = Date.now();
    if (o.do === 'saidFilms') return saidFilms(o);
    if (o.do === 'askStep' || o.do === 'askFail') return askedMore(o);
    if (o.do === 'said' && o.stay) return said(o);
    if (o.do === 'small') { if (!ambient.hidden) return closeAmbient(); if (!sheet.hidden) closeSheet(); if (page.name === 'platine') { if (trail.length) window.__back(); else go('musique'); } return; }
    if (o.do === 'scene') { state.scene = o.value; if (!ambient.hidden) closeAmbient(); if (!sheet.hidden) closeSheet(); if (music.title) { leaveRail(); go('platine'); } return; }
    if (o.do === 'photo') return showPhoto(o.url);
    if (!ambient.hidden) closeAmbient();
    if (o.do === 'video') return playVideo(o.video, { queue: o.queue }, !!o.queue);
    if (o.do === 'play') return playMusic(o.what, o.name);
    if (o.do === 'film') { if (page.name === 'reglages') go('accueil'); return showFilm(o.film); }
    leaveRail();
    if (o.do === 'search') go('recherche', { query: o.query });
    else if (o.do === 'said') said(o);
    else if (o.do === 'asking') asked(o);
    else if (o.do === 'ask') go('claude', { text: o.text });
    else if (o.do === 'page') go(o.page);
    else if (o.do === 'update') { go('accueil'); toast('Je prépare la nouvelle version…'); attempt(platform('update').then(text => toast(text))); }
    else if (o.do === 'event') { if (page.name !== 'agenda') go('agenda'); if (page.event) page.event(o); else page.wantEvent = o; }
    else if (o.do === 'day') { if (!sheet.hidden) closeSheet(); if (page.name !== o.page) go(o.page); if (page.day) page.day(o.day); else page.want = o.day; }
  },
  hidden(o) { body.hidden = false; asleep = o.on; clearTimeout(resting); if (o.on) { askedLeft(); resting = setTimeout(() => { known.clear(); if (page.name !== 'platine') backdrop(''); }, 60000); // longtemps cachée, l'appli rend ce qu'elle sait redemander
    sounds.sleep(); if (!ambient.hidden) closeAmbient(); if (page.name === 'reglages') go('accueil'); } else { touched = Date.now(); refresh(); minuteWork(); if (page.name === 'platine') go('platine'); if (page.shown) page.shown(); } },
};
let asleep = false, resting = 0;
function refresh() { loadWeather().catch(() => {}); loadAgenda().catch(() => {}); if (state.house) api('home').then(d => events_home(d)).catch(() => {}); pollMusic(); }
function tick() {
  const d = new Date(), c = $('#clock');
  if (c) { c.firstChild.textContent = `${d.getHours()}:${two(d.getMinutes())}`; c.lastChild.textContent = d.toLocaleDateString('fr-FR', { weekday: 'long', day: 'numeric', month: 'long' }); }
}
let minute = new Date().getMinutes(), beat = 0;
function minuteWork() { tick(); if (page.minute && ambient.hidden && sheet.hidden) page.minute(); if (page.minis) page.minis(); if (!ambient.hidden) drawAmbient(); }
setInterval(() => {
  if (asleep || tvVideo.full) return;
  beat++;
  const m = new Date().getMinutes();
  if (m !== minute) { minute = m; minuteWork(); if (m % 15 === 0) { loadWeather().catch(() => {}); loadAgenda().catch(() => {}); } }
  if (page.second) page.second();
  const near = page.name === 'musique' || page.name === 'platine';
  if (music.source === 'spotify' && music.playing && music.duration && music.progress + Date.now() - music.at > music.duration + 300 && beat % 2 === 0) pollMusic(); // le titre est fini : le suivant a commencé
  else if (beat % (near ? 5 : 15) === 0 && (near || music.playing || !ambient.hidden)) pollMusic();
  if (music.source === 'radio' && music.playing && beat % 25 === 5) api('stationTitle', { url: music.url }).then(x => { if (music.source === 'radio' && x) setMusic(Object.assign({}, music, { detail: x })); }).catch(() => {});
  if (+state.idle && ambient.hidden && page.name !== 'reglages' && !tvVideo.on && !watching() && Date.now() - touched > (page.name === 'matin' ? Math.max(60, state.idle) : state.idle) * 60000) openAmbient(false);
}, 1000);
if (!native) setInterval(async () => { if (window.__seen === undefined) window.__seen = (await fetch('/events?0').then(r => r.json()).catch(() => [])).length; const l = await fetch('/events?' + (window.__seen || 0)).then(r => r.json()).catch(() => []); window.__seen = (window.__seen || 0) + l.length; l.forEach(e => __event(e.name, e.data)); }, 1000);

(async () => {
  try { state = await api('state'); } catch (e) { toast(e.message, true); }
  drawRail();
  sounds.level(state.sounds);
  const splash = $('#splash'), began = Date.now(), skip = /[?&]direct/.test(location.search);
  if (skip) splash.remove(); else { splash.className = 'go'; sounds.play('intro'); }
  const first = await platform('ready').catch(() => null);
  if (first && first.pair) { go('accueil'); setTimeout(() => pairSheet(first.pair), 300); } else if (first && first.video) { go('videos'); playVideo(first.video); } else go(first && first.page || (location.hash.slice(1)) || 'accueil');
  // L'accueil se charge derrière le logo : quand il s'efface, tout est là. Au plus quatre secondes, réseau ou pas.
  if (!skip) (function lift() { const t = Date.now() - began; if (t < 2100 || !screen.$ready && t < 4000) return setTimeout(lift, 80); splash.classList.add('off'); setTimeout(() => splash.remove(), 700); })();
  refresh();
  if (state.album) loadAlbum().catch(() => {});
})();
