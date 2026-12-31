'use strict';

// ---- Pont vers le code natif. Dans un navigateur, le serveur de développement (DevServer.kt) prend le relais.
const pending = new Map();
let nextId = 0;
const listeners = {};

function call(method, args = {}) {
  if (window.ZappetteNative) {
    return new Promise((resolve, reject) => {
      const id = String(++nextId);
      pending.set(id, { resolve, reject });
      window.ZappetteNative.call(id, method, JSON.stringify(args));
    });
  }
  return fetch('/call/' + method, { method: 'POST', body: JSON.stringify(args) })
    .then(r => r.json())
    .then(r => { if (r.ok) return r.value; throw new Error(r.value); });
}
window.__reply = (id, ok, value) => {
  const p = pending.get(id);
  pending.delete(id);
  if (p) ok ? p.resolve(value) : p.reject(new Error(value));
};
window.__event = (name, data) => { if (listeners[name]) listeners[name](data); };
/** Une réponse qui ne vient jamais ne doit pas laisser l'écran en attente. */
const within = (promise, ms) => { let end; return Promise.race([promise, new Promise((_, no) => { end = setTimeout(() => no(new Error('La réponse n’est pas arrivée.')), ms); })]).finally(() => clearTimeout(end)); };
const platform = (action, args = {}) => call('platform', { action, ...args });
/** Vibration d'une touche : « tick » pour une répétition, « long » pour un appui long. */
function buzz(kind = 'key', force = state ? state.haptic : 2) { if (force) platform('haptic', { kind, force }).catch(() => {}); }
/** Chaque bouton vibre : au toucher pour les touches, au clic dans ce qui défile, sinon faire défiler une liste vibrerait aussi. */
const INSTANT = '#view-remote, #tabs, #top, #poster, .digits, .nowKeys, .colors';
const tapKind = b => (b.dataset.key === 'OK' ? 'ok' : b.closest('#tabs') ? 'tab' : 'key');
let touched = null;
document.addEventListener('pointerdown', e => {
  const b = e.target.closest('button, select, summary');
  touched = null;
  if (!b || b.disabled || e.button || b.closest('#favorites') || !b.closest(INSTANT)) return;
  touched = b;
  buzz(tapKind(b));
}, true);
document.addEventListener('click', e => {
  const b = e.target.closest('button, select, summary');
  if (b && !b.disabled && !b.held && e.detail && b !== touched) buzz(tapKind(b));
  touched = null;
}, true);

async function pollEvents() {
  for (let n = 0; ;) {
    try {
      const list = await (await fetch('/events?' + n)).json();
      n += list.length;
      list.forEach(e => window.__event(e.name, e.data));
    } catch { await new Promise(r => setTimeout(r, 1000)); }
  }
}

// ---- Outils
const $ = id => document.getElementById(id);
function h(tag, props = {}, ...children) {
  const el = document.createElement(tag);
  for (const [k, v] of Object.entries(props)) {
    if (v === undefined || v === null || v === false) continue;
    if (k.startsWith('on')) el.addEventListener(k.slice(2), v);
    else if (k === 'class') el.className = v;
    else if (k in el && k !== 'list') el[k] = v;
    else el.setAttribute(k, v);
  }
  el.append(...children.filter(c => c !== null && c !== undefined && c !== false));
  return el;
}
let toastTimer;
/** Les derniers refus montrés, pour un signalement. Ils restent en mémoire, jamais sur le disque. */
const troubles = [];
function toast(text, error = false) {
  if (!text) return;
  if (error) { troubles.push({ time: new Date().toLocaleTimeString('fr-FR', { hour: '2-digit', minute: '2-digit' }), where: tab === 'menus' ? room || 'menus' : tab, text }); if (troubles.length > 12) troubles.shift(); }
  $('toast').textContent = text;
  $('toast').className = 'show' + (error ? ' error' : '');
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => { $('toast').className = ''; }, 2200 + text.length * 35);
}
/** Exécute une commande et montre son résultat, ou ce qui l'a empêchée. */
async function act(method, args, quiet = false) {
  try {
    const result = await call(method, args);
    if (!quiet && typeof result === 'string') toast(result);
    return { ok: true, result };
  } catch (e) {
    toast(e.message, true);
    return { ok: false };
  }
}

// ---- État
let state = null;
let tab = 'remote';
let previousTab = 'remote';
let editing = null;
let setup = null; // null, { step: 'search' } ou { step: 'code', host, name }
let devices = [];

function status(tv) {
  switch (tv.link) {
    case 'CONNECTING': return 'Connexion…';
    case 'UNREACHABLE': return 'Injoignable. Touche ici pour réessayer';
    case 'NEEDS_PAIRING': return 'Appairage à refaire. Touche ici';
    case 'CONNECTED':
      if (!tv.on) return 'En veille';
      if (state.radio) return 'Écoute ' + state.radio;
      if (tv.appName) return tv.appName + ' à l’écran';
      if (tv.app && tv.app === state.tuner) return 'Télévision en direct';
      return 'Connectée';
    default: return '';
  }
}

function render() {
  if (!state) return;
  const { tv } = state;
  if (!tv.host && !setup) startSearch();
  const view = setup ? 'setup' : tab;
  if (tab === 'menus') menuView = ''; else if (MENU_VIEWS.includes(tab)) menuView = tab;
  for (const v of ['setup', 'settings']) $('view-' + v).hidden = v !== view;
  for (const v of MENU_VIEWS) $('view-' + v).hidden = v !== menuView;
  $('view-remote').hidden = $('view-ai').hidden = false;
  $('quick').hidden = false;
  $('pane-menus').dataset.view = menuView;
  $('tabs').hidden = !!setup;
  document.body.classList.toggle('offline', tv.link !== 'CONNECTED');
  $('over').dataset.view = view;
  const over = !!setup || tab === 'settings';
  $('pager').inert = over;
  placeTab();
  $('over').hidden = !over; $('over').was = true;
  $('tvName').textContent = tv.name || tv.model || 'TV';
  $('tvStatus').textContent = status(tv);
  $('tvButton').classList.toggle('trouble', ['UNREACHABLE', 'NEEDS_PAIRING'].includes(tv.link));
  $('volumeButton').textContent = tv.volumeMax > 0 ? tv.volume : 'Vol';
  $('volumeFill').style.transform = `scaleY(${tv.volumeMax > 0 && !tv.muted ? tv.volume / tv.volumeMax : 0})`;
  $('muteButton').classList.toggle('on', tv.muted);
  renderTimers();
  renderUpdate();
  drawTops();
  if (tv.host && !setup) askNotices();
  if (window.quickState && window.drawRoom) { quickState(); beamState(); drawBeam(); beamSync(); } // tous les scripts doivent être là
  fillView(view);
}
/** Met à jour le contenu d'un écran. Une page voisine n'en a besoin qu'au moment où le doigt la découvre. */
function fillView(view) {
  if (view === 'remote') { renderOnAir(); renderFavorites(); }
  if (view === 'channels') renderChannels();
  if (view === 'films') renderFilms();
  if (view === 'apps') { renderApps(); renderLater(); }
  if (view === 'youtube') renderYoutube();
  if (view === 'home') renderHome();
  if (view === 'scenarios') renderScenarios();
  if (view === 'radio') renderRadio();
  if (view === 'ai') { renderIntro(); refreshInterfaces(); }
  if (view === 'settings') renderSettings();
}
/** Ne reconstruit un morceau d'écran que si ce qu'il montre a changé : sinon chaque changement de volume relancerait ses animations. */
function refresh(el, key, build) {
  key = JSON.stringify(key);
  if (el.shownKey === key) return;
  el.shownKey = key;
  el.replaceChildren(...build().filter(Boolean));
}
listeners.state = s => { state = s; render(); };

const TABS = ['remote', 'menus', 'channels', 'films', 'apps', 'youtube', 'home', 'radio', 'scenarios', 'ai', 'settings'];
/** Les trois pages côte à côte : Touches, Zappette, Demander. Zappette montre ses menus, ou l'un de ses écrans. */
const PANES = ['remote', 'menus', 'ai'], MENU_VIEWS = ['channels', 'films', 'apps', 'youtube', 'home', 'radio', 'scenarios'];
let menuView = ''; // écran ouvert dans la page Zappette ; vide pour les menus
/** Page dont dépend un écran. Les réglages passent par-dessus celle d'où on les ouvre. */
const homeOf = name => (name === 'settings' ? homeOf(previousTab) : PANES.includes(name) ? name : 'menus');
const mainOf = name => $('view-' + name).parentNode;

// L'en-tête des Touches sert de modèle : les autres pages en ont une copie, qui bouge avec elles.
const topCopies = ['pane-menus', 'pane-ai', 'over'].map(id => {
  const copy = $('top').cloneNode(true), parts = [...copy.children];
  copy.removeAttribute('id');
  copy.querySelectorAll('[id]').forEach(x => x.removeAttribute('id'));
  parts.forEach((b, i) => { b.onclick = () => $('top').children[i].click(); });
  $(id).prepend(copy);
  return parts;
});
function drawTops() {
  for (const parts of topCopies) [...$('top').children].forEach((b, i) => {
    parts[i].className = b.className;
    if (!i) [...b.children].forEach((x, k) => { if (parts[0].children[k].textContent !== x.textContent) parts[0].children[k].textContent = x.textContent; });
  });
}

let paneAt = 0, resting;
const swipe = { start: null, on: false, swallow: false };
const paneX = i => $('tabs').clientWidth * (i + .5) / PANES.length + 'px';
/** Au repos, seule la page visible vit : les autres ne prennent ni le focus ni le dessin. */
function rest() { clearTimeout(resting); $('track').classList.remove('glide'); PANES.forEach((p, i) => { $('pane-' + p).style.visibility = i === paneAt ? '' : 'hidden'; }); }
function slideTo(i, jump) {
  $('pager').scrollLeft = 0;
  const from = paneAt;
  paneAt = i;
  PANES.forEach((p, k) => { $('pane-' + p).inert = k !== i; if (!jump && k >= Math.min(from, i) && k <= Math.max(from, i)) $('pane-' + p).style.visibility = ''; });
  clearTimeout(resting);
  $('track').classList.toggle('glide', !jump && !still());
  $('track').style.transform = `translateX(${-100 * i}%)`;
  if (jump || still()) rest(); else resting = setTimeout(rest, 420);
}
function placeTab() {
  if (swipe.on) return; // le doigt tient la page
  const home = homeOf(tab), at = PANES.indexOf(home);
  markTab(at);
  $('tabs').style.setProperty('--x', paneX(at));
  if (at === paneAt) return holdPlace();
  const jump = !$('over').hidden || !$('over').was, ball = $('tabBall').firstChild;
  // Un onglet touché fait plonger la bulle ; sous le doigt, elle l'accompagne simplement.
  if (!jump && !swipe.swallow) { ball.classList.remove('hop'); void ball.offsetWidth; ball.classList.add('hop'); }
  slideTo(at, jump);
}
/** Hors de tout mouvement, la page de l'onglet allumé est à l'écran, quoi qu'il soit arrivé avant. */
function holdPlace() {
  if (swipe.on || $('track').classList.contains('glide')) return;
  $('pager').scrollLeft = 0;
  const want = `translateX(${-100 * paneAt}%)`;
  if ($('track').style.transform !== want) $('track').style.transform = want;
  if ($('pane-' + PANES[paneAt]).style.visibility) rest();
}
$('pager').addEventListener('scroll', () => { $('pager').scrollLeft = $('pager').scrollTop = 0; }); // les anciens moteurs ignorent « clip »
function markTab(at) {
  [...document.querySelectorAll('#tabs button')].forEach((b, i) => { b.toggleAttribute('aria-current', i === at); $('tabBall').children[i + 1].classList.toggle('on', i === at); });
  $('tabs').dataset.on = PANES[at];
}
addEventListener('resize', () => { swipeDrop(); placeTab(); });
rest();

// ---- Glisser d'une page à l'autre. Une touche, un curseur, un pavé ou une rangée qui défile gardent leur geste.
const OWN_SWIPE = '[data-key], input, textarea, select, .lampTap, .thick, .rmShot, .qkPad, .wheel, .rmGrip';
function swipeable(el) {
  if (!state || setup || tab === 'settings' || editing || !el.closest) return false;
  if (el.closest('#tabs')) return true;
  if (!el.closest('#pager') || el.closest(OWN_SWIPE)) return false;
  for (; el && el.id !== 'pager'; el = el.parentElement) {
    const s = getComputedStyle(el);
    if (s.touchAction === 'none' || /auto|scroll/.test(s.overflowX) && el.scrollWidth > el.clientWidth + 2) return false;
  }
  return true;
}
const swipeEnd = to => {
  swipe.on = false; swipe.start = null;
  $('tabs').classList.remove('held');
  if (to !== paneAt) buzz('tab');
  const name = PANES[to];
  if (to !== paneAt) show(to === 1 && menuView || name); else { markTab(to); $('tabs').style.setProperty('--x', paneX(to)); slideTo(to); }
  setTimeout(() => { swipe.swallow = false; }, 60);
};
/** Android a repris le doigt sans prévenir : la page revient à sa place, et les touches répondent de nouveau. */
function swipeDrop() { if (swipe.on) swipeEnd(paneAt); else swipe.start = null; }
addEventListener('blur', () => swipeDrop());
document.addEventListener('visibilitychange', () => swipeDrop());
$('pager').addEventListener('lostpointercapture', e => { const s = swipe.start; if (e.target === $('pager') && swipe.on && s && e.pointerId === s.id) setTimeout(() => { if (swipe.start === s) swipeDrop(); }, 0); });
addEventListener('pointerdown', e => {
  if (!e.isPrimary || e.button) return;
  if (swipe.on) swipeDrop(); // un premier doigt se pose : le geste d'avant est fini, même si sa fin s'est perdue
  if (!swipe.on && swipe.swallow) swipe.swallow = false;
  swipe.start = swipeable(e.target) ? { id: e.pointerId, x: e.clientX, y: e.clientY, target: e.target } : null;
});
addEventListener('pointermove', e => {
  const s = swipe.start;
  if (!s || e.pointerId !== s.id) return;
  const dx = e.clientX - s.x, dy = e.clientY - s.y, wide = $('pager').clientWidth;
  if (!swipe.on) {
    if (Math.abs(dy) > 12 && Math.abs(dy) > Math.abs(dx)) { swipe.start = null; return; }
    if (Math.abs(dx) < 12 || Math.abs(dx) < 1.3 * Math.abs(dy)) return;
    // La page part de là où elle est, même rattrapée en plein mouvement.
    s.from = -new DOMMatrixReadOnly(getComputedStyle($('track')).transform).m41;
    s.x = e.clientX; s.marks = [];
    s.target.dispatchEvent(new PointerEvent('pointercancel', { bubbles: true, pointerId: e.pointerId }));
    try { $('pager').setPointerCapture(e.pointerId); } catch { /* doigt déjà levé */ }
    swipe.on = swipe.swallow = true;
    clearTimeout(resting);
    $('track').classList.remove('glide'); $('tabs').classList.add('held');
    PANES.forEach((p, i) => { $('pane-' + p).style.visibility = ''; if (i !== paneAt) fillView(i === 1 ? menuView : p); });
  }
  let at = s.from - (e.clientX - s.x);
  const end = wide * (PANES.length - 1);
  if (at < 0) at *= .28; else if (at > end) at = end + (at - end) * .28;
  s.at = at / wide;
  s.marks.push([e.timeStamp, e.clientX]); if (s.marks.length > 6) s.marks.shift();
  $('track').style.transform = `translateX(${-at}px)`;
  $('tabs').style.setProperty('--x', paneX(s.at));
  const near = Math.max(0, Math.min(PANES.length - 1, Math.round(s.at)));
  if (PANES[near] !== $('tabs').dataset.on) markTab(near);
});
addEventListener('pointerup', e => {
  const s = swipe.start;
  if (!s || e.pointerId !== s.id) return;
  if (!swipe.on) { swipe.start = null; return; }
  const [t0, x0] = s.marks[0], speed = e.timeStamp - t0 > 0 ? (x0 - e.clientX) / (e.timeStamp - t0) : 0;
  const to = Math.abs(speed) > .35 ? (speed > 0 ? Math.floor(s.at) + 1 : Math.ceil(s.at) - 1) : Math.round(s.at);
  swipeEnd(Math.max(paneAt - 1, 0, Math.min(paneAt + 1, PANES.length - 1, to)));
});
addEventListener('pointercancel', e => {
  if (!e.isTrusted || !swipe.start || e.pointerId !== swipe.start.id) return;
  if (swipe.on) swipeEnd(paneAt); else swipe.start = null;
});
addEventListener('click', e => { if (swipe.swallow) { e.stopPropagation(); e.preventDefault(); } }, true);

let entering;
function show(name) {
  const was = tab, page = homeOf(tab);
  if (name === 'settings' && tab !== 'settings') { previousTab = tab; settingsPage = ''; fromApps = false; }
  if (page === 'menus') menusAt = Date.now();
  quickOwn = false;
  tab = name;
  editing = null;
  $('toast').className = '';
  if (name === 'settings') settingsKey = '';
  render();
  // D'une page à l'autre, elles glissent côte à côte et restent telles qu'on les a laissées. Dans une même page, le nouvel écran arrive.
  if (name === 'settings' || was !== name && was !== 'settings' && page === homeOf(name)) {
    enter($(name === 'menus' ? 'quick' : 'view-' + name), Math.sign(TABS.indexOf(name) - TABS.indexOf(was)));
    if (name !== 'menus') mainOf(name).scrollTop = 0;
  }
  if (name === 'menus') { readTv(); if (room) loadRoom(); }
}
let menusAt = 0; // dernière fois que la page Zappette était devant
/** Fait glisser un écran depuis le côté d'où l'on vient, et ses éléments l'un après l'autre. */
function enter(view, side) {
  clearTimeout(entering);
  document.querySelectorAll('.enter').forEach(v => v.classList.remove('enter'));
  view.style.setProperty('--side', side || 0);
  void view.offsetWidth; // relance l'animation même si la classe vient d'être retirée
  view.classList.add('enter');
  entering = setTimeout(() => view.classList.remove('enter'), 900);
}

// ---- Touches : appui simple, répétition ou appui long selon le bouton
function bindKey(button) {
  const key = button.dataset.key;
  let timer = null;
  let long = false;
  let active = false;
  const send = press => act('key', { key, press }, true);
  const release = cancelled => {
    if (!active) return;
    active = false;
    clearTimeout(timer);
    button.classList.remove('down');
    if ('long' in button.dataset) {
      if (long) send('LONG_END');
      else if (!cancelled) send('SHORT');
    }
  };
  button.addEventListener('pointerdown', e => {
    if (e.button !== 0 || active) return;
    active = true;
    long = false;
    button.classList.add('down');
    if ('long' in button.dataset) {
      timer = setTimeout(() => { long = true; buzz('long'); send('LONG_START'); }, 550);
      return;
    }
    send('SHORT').then(r => { if (!r.ok) release(true); });
    if ('repeat' in button.dataset) {
      const again = () => { buzz('tick'); send('SHORT').then(r => { if (!r.ok) release(true); }); timer = setTimeout(again, 110); };
      timer = setTimeout(again, 420);
    }
  });
  button.addEventListener('pointerup', () => release(false));
  button.addEventListener('pointerleave', () => release(true));
  button.addEventListener('pointercancel', () => release(true));
  // Clavier physique et lecteurs d'écran : un clic sans pointeur.
  button.addEventListener('click', e => { if (e.detail === 0) send('SHORT'); });
  return button;
}
document.querySelectorAll('[data-key]').forEach(bindKey);
document.addEventListener('contextmenu', e => e.preventDefault());

$('powerButton').onclick = () => { act('power', {}, true); };
$('settingsButton').onclick = () => (tab === 'settings' ? show(previousTab) : show('settings'));
$('tvButton').onclick = () => {
  const { link, host, name } = state.tv;
  if (link === 'UNREACHABLE') act('retry', {}, true);
  else if (link === 'NEEDS_PAIRING') pair(host, name);
  else show('settings');
};
document.querySelectorAll('#tabs button').forEach(b => { b.onclick = () => (b.dataset.tab === 'menus' ? tapMenus() : show(b.dataset.tab)); });
document.querySelectorAll('[data-go]').forEach(b => { b.onclick = () => show(b.dataset.go); });

// ---- Feuilles
let closing;
/** Feuilles restées dessous : Retour ramène à la précédente, telle quelle. Seules celles qui portent un nom y attendent : recherche, films, personnes. */
let sheetName = '', sheetNext = '', sheetPile = [];
const sheetUp = () => sheetPile.length > 0 && h('button', { class: 'round sheetUp', 'aria-label': 'Revenir à la fiche précédente', onclick: sheetBack }, icon('left'));
function sheetBack() {
  const last = sheetPile.pop();
  if (!last) return closeSheet();
  sheetName = last.name;
  $('sheet').className = last.cls;
  $('sheet').replaceChildren(...last.nodes);
  $('sheet').scrollTop = last.top;
  for (const [e, x] of last.rows) e.scrollLeft = x;
  if (!still()) $('sheet').animate([{ opacity: .3, transform: 'translateX(-22px)' }, { opacity: 1, transform: 'none' }], { duration: 220, easing: 'ease-out' });
}
function sheet(...content) {
  clearTimeout(closing);
  const name = sheetNext; sheetNext = '';
  if ($('sheetBack').hidden || $('sheetBack').className === 'closing') sheetPile = [];
  else if (sheetName && sheetName !== name) {
    sheetPile.push({ name: sheetName, nodes: [...$('sheet').childNodes], cls: $('sheet').className, top: $('sheet').scrollTop, rows: [...$('sheet').querySelectorAll('.cards')].filter(e => e.scrollLeft).map(e => [e, e.scrollLeft]) });
    if (sheetPile.length > 12) sheetPile.shift();
  }
  sheetName = name;
  // D'une fiche à une autre, l'ancienne se fond dans la nouvelle : la feuille ne disparaît jamais.
  if (!$('sheetBack').hidden && $('sheetBack').className !== 'closing' && !still()) {
    const ghost = $('sheet').cloneNode(true);
    ghost.setAttribute('aria-hidden', 'true');
    ghost.inert = true;
    ghost.classList.add('ghost');
    ghost.querySelectorAll('img').forEach(img => { img.decoding = 'sync'; });
    $('sheet').after(ghost);
    ghost.scrollTop = $('sheet').scrollTop;
    ghost.animate([{ opacity: 1 }, { opacity: 0 }], { duration: 220, fill: 'forwards' }).finished.then(() => ghost.remove(), () => ghost.remove());
  }
  $('sheet').className = '';
  $('sheet').replaceChildren(...[sheetUp(), ...content].filter(Boolean));
  $('sheet').scrollTop = 0;
  $('sheetBack').className = '';
  $('sheetBack').hidden = false;
  const field = $('sheet').querySelector('input:not([type=range]):not([type=time]):not(.calm)');
  if (field && !field.value) field.focus();
}
const GLIDE = 'cubic-bezier(.2, .8, .2, 1)';
const still = () => matchMedia('(prefers-reduced-motion: reduce)').matches;
/** Complète la fiche ouverte : ce qui est déjà à l'écran reste en place, seul le nouveau apparaît en fondu. */
function fillSheet(...content) {
  const box = $('sheet'), old = [...box.children];
  const next = [sheetUp(), ...content].filter(Boolean).map(n => (old.includes(n) || n.matches('button') || n.querySelector('button, img') ? n : old.find(o => o.isEqualNode(n)) || n));
  for (const o of old) if (!next.includes(o)) o.remove();
  next.forEach((n, i) => {
    if (box.children[i] !== n) box.insertBefore(n, box.children[i] || null);
    if (!old.includes(n) && !still()) n.animate([{ opacity: 0, transform: 'translateY(12px)' }, { opacity: 1, transform: 'none' }], { duration: 300, delay: Math.min(i, 8) * 25, easing: GLIDE, fill: 'backwards' });
  });
}
/** Grande image d'une fiche. [cover.swap] fond la nouvelle image par-dessus l'ancienne. */
function sheetCover(label, word, onclick) {
  const box = h('button', { class: 'cover tall', 'aria-label': label, onclick: () => onclick(box) }, h('span', { class: 'vwHint' }, icon('full'), word));
  let shown = '';
  box.swap = src => {
    const fresh = src && src !== shown && photo(src);
    if (!fresh) return;
    shown = src;
    const before = [...box.querySelectorAll('.photo')];
    box.lastChild.before(fresh);
    const clear = () => setTimeout(() => before.forEach(x => x.remove()), 500);
    if (fresh.classList.contains('ready')) clear(); else fresh.addEventListener('load', clear);
  };
  return box;
}
function closeSheet() {
  if ($('sheetBack').hidden) return;
  $('sheetBack').className = 'closing';
  sheetPile = []; sheetName = '';
  clearTimeout(closing);
  closing = setTimeout(() => { $('sheetBack').hidden = true; $('sheet').replaceChildren(); }, 180);
}
$('sheetBack').onclick = e => { if (e.target === $('sheetBack')) closeSheet(); };

$('volumeButton').onclick = () => {
  const { volume, volumeMax } = state.tv;
  if (!(volumeMax > 0)) return toast('Cette TV n’indique pas son volume. Utilise + et −.', true);
  const percent = Math.round(volume * 100 / volumeMax);
  const label = h('div', { class: 'big' }, String(percent));
  sheet(h('h2', {}, 'Volume'), label, h('input', {
    type: 'range', min: 0, max: 100, value: percent, 'aria-label': 'Volume',
    oninput: e => { label.textContent = e.target.value; },
    onchange: e => act('volume', { percent: +e.target.value }, true),
  }));
};
$('digitsButton').onclick = () => {
  const key = (name, text, cls = '') => h('button', { class: 'key ' + cls, onclick: () => act('key', { key: name }, true) }, text);
  sheet(h('div', { class: 'digits' },
    ...[1, 2, 3, 4, 5, 6, 7, 8, 9].map(n => key('N' + n, String(n))),
    key('LAST_CHANNEL', 'Dernière chaîne', 'text'), key('N0', '0'), key('OK', 'OK')));
};
$('textButton').onclick = () => {
  const input = h('input', { autocomplete: 'off', enterKeyHint: 'send' });
  sheet(h('form', { class: 'field', onsubmit: async e => {
    e.preventDefault();
    if (input.value && (await act('text', { text: input.value })).ok) input.value = '';
  } }, h('h2', {}, 'Écrire sur la TV'), h('p', { class: 'hint' }, 'Sélectionne d’abord un champ de texte sur la TV, par exemple la recherche YouTube.'), input,
  h('div', { class: 'row three' },
    h('button', { class: 'key' }, 'Envoyer'),
    h('button', { type: 'button', class: 'key', onclick: () => act('key', { key: 'DELETE' }, true) }, 'Effacer'),
    h('button', { type: 'button', class: 'key', onclick: () => act('key', { key: 'ENTER' }, true) }, 'Valider'))));
};

const icon = name => {
  const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  svg.setAttribute('class', 'i');
  svg.setAttribute('viewBox', '0 0 24 24');
  svg.innerHTML = `<use href="#i-${name}"/>`;
  return svg;
};
/** Ces gestes prennent quelques secondes, parfois vingt : la TV relit son écran après chaque appui. */
let playerBusy = false;
async function oqee(method, args, wait) {
  if (playerBusy) return toast('Le geste précédent n’est pas fini.', true);
  playerBusy = true;
  $('oqeeRow').classList.add('busy');
  closeSheet();
  toast(wait);
  try { await act(method, args); } finally { playerBusy = false; $('oqeeRow').classList.remove('busy'); }
}
document.querySelectorAll('[data-player]').forEach(b => {
  b.onclick = () => oqee('player', { action: b.dataset.player }, b.dataset.player === 'live' ? 'Retour au direct…' : 'Reprise du début…');
});
$('jumpButton').onclick = () => {
  const steps = [[30, '30 s'], [60, '1 min'], [300, '5 min'], [600, '10 min'], [900, '15 min'], [1800, '30 min']];
  const row = sign => h('div', { class: 'row three' }, ...steps.map(([s, name]) => h('button', {
    class: 'key', 'aria-label': (sign < 0 ? 'Reculer de ' : 'Avancer de ') + name,
    onclick: () => oqee('player', { action: 'seek', seconds: sign * s }, (sign < 0 ? 'Recul de ' : 'Avance de ') + name + ', compte une vingtaine de secondes…'),
  }, (sign < 0 ? '− ' : '+ ') + name)));
  sheet(h('h2', {}, 'Sauter dans le programme'), h('h3', {}, 'Reculer'), row(-1), h('h3', {}, 'Avancer'), row(1));
};
$('oqeeButton').onclick = () => {
  const player = (action, label) => h('button', { class: 'key', onclick: () => oqee('player', { action }, label + '…') }, label);
  const menu = (page, label) => h('button', { class: 'key', onclick: () => oqee('oqeeMenu', { page }, 'Ouverture de ' + label + '…') }, label);
  sheet(h('h2', {}, 'OQEE'), h('h3', {}, 'Programme en cours'),
    h('div', { class: 'row three' }, player('languages', 'Langues'), player('info', 'Infos'), player('record', 'Enregistrer')),
    h('p', {}, '« Enregistrer » ouvre la fenêtre d’OQEE sur la TV : confirme ensuite avec OK.'),
    h('h3', {}, 'Ouvrir sur la TV'),
    h('div', { class: 'row three' }, menu('replay', 'Replay'), menu('favorites', 'Favoris'), menu('recordings', 'Enregistrements'), menu('list', 'Ma liste'), menu('guide', 'Guide'), menu('settings', 'Réglages')));
};

$('moreButton').onclick = () => {
  const key = (name, label, sign) => bindKey(h('button', { class: 'key stack', 'data-key': name }, icon(sign), label));
  const color = (name, label, value) => bindKey(h('button', { 'data-key': name, 'aria-label': label, style: `--c:var(--${value})` }));
  sheet(h('h2', {}, 'Autres touches'),
    h('div', { class: 'row two' }, key('INPUT', 'Source', 'source'), key('LAST_CHANNEL', 'Chaîne d’avant', 'back')),
    h('div', { class: 'row colors' }, color('RED', 'Touche rouge', 'rouge'), color('GREEN', 'Touche verte', 'vert'), color('YELLOW', 'Touche jaune', 'jaune'), color('BLUE', 'Touche bleue', 'bleu')),
    h('button', { class: 'wide', onclick: () => act('record', { start: true }) }, 'Enregistrer sur la clé USB (TNT seulement)'));
};

// ---- Minuterie : ce qui est programmé reste visible sur tous les écrans
const left = at => {
  const m = Math.max(0, Math.ceil((at - Date.now()) / 60000));
  return m < 60 ? m + ' min' : Math.floor(m / 60) + ' h ' + (m % 60 ? String(m % 60).padStart(2, '0') : '');
};
const describe = t => t.reminder || (t.command === 'arrete la radio' ? 'Arrêter la radio' : /^[ée]tein/i.test(t.command) ? 'Éteindre la TV' : t.command[0].toUpperCase() + t.command.slice(1));
function renderTimers() {
  const [next, ...others] = state.timers;
  $('clockButton').classList.toggle('on', !!next);
  $('timerBar').hidden = !next || !!setup;
  if (next) $('timerBar').lastElementChild.textContent = (next.reminder ? 'Rappel dans ' + left(next.at) + ' : ' + next.reminder : describe(next) + ' dans ' + left(next.at)) + (others.length ? `, et ${others.length} autre${others.length > 1 ? 's' : ''}` : '');
  const list = $('timerList');
  if (list) refresh(list, state.timers, () => state.timers.map(t => h('div', { class: 'item' },
    h('span', {}, describe(t), h('small', {}, t.reminder ? 'Rappel à ' + t.time : 'À ' + t.time)),
    h('button', { class: 'link', onclick: () => act('timerCancel', { id: t.id }, true) }, 'Annuler'))));
}
$('clockButton').onclick = $('timerBar').onclick = () => {
  const time = h('input', { type: 'time', 'aria-label': 'Heure' });
  const at = async () => {
    if (!time.value) return toast('Choisis d’abord une heure.', true);
    const [hour, minute] = time.value.split(':').map(Number);
    const date = new Date();
    date.setHours(hour, minute, 0, 0);
    if (date <= new Date()) date.setDate(date.getDate() + 1);
    await act('timer', { at: date.getTime(), command: 'éteins' });
  };
  sheet(h('h2', {}, 'Minuterie'), h('div', { id: 'timerList', class: 'list' }),
    h('p', { class: 'hint' }, 'Éteindre la TV dans'),
    h('div', { class: 'row four' }, ...[[15, '15 min'], [30, '30 min'], [60, '1 h'], [90, '1 h 30']].map(([m, label]) =>
      h('button', { class: 'key', onclick: () => act('timer', { minutes: m, command: 'éteins' }) }, label))),
    h('label', { class: 'field' }, 'Ou à une heure précise', h('div', { class: 'inline' }, time, h('button', { class: 'key', onclick: at }, 'Programmer'))));
  renderTimers();
};
setInterval(() => { if (state && !document.hidden) { renderTimers(); drawTops(); } }, 20000);

// ---- Mises à jour, gardées par le Mac
let updating = '';
function renderUpdate() {
  $('updateBar').hidden = !state.update || !!setup;
  $('updateBar').lastElementChild.textContent = updating || `Zappette ${state.update} est prête. Tout mettre à jour`;
}
listeners.updating = ({ percent }) => updateStep('phone', percent < 100 ? `Téléchargement, ${percent} %` : 'Préparation…', 'busy');
$('updateBar').onclick = () => openUpdates(true);
/** Une seule fois : sans l'accord de la personne, Android ne montre ni films du soir ni rappels. */
let asked = false;
function askNotices() {
  if (asked || state.noticesAsked || !state.films) return;
  asked = true;
  platform('notifications').catch(() => {});
  call('noticesAsked').catch(() => {});
}

// ---- Logos des chaînes, des applis et des radios
const images = new Map();
function channelLogo(channel) {
  const box = h('i', { class: 'logo' });
  if (!channel.image || channel.image === 'none') return box;
  if (!images.has(channel.image)) images.set(channel.image, call('image', { id: channel.image }));
  images.get(channel.image).then(src => { if (src) box.replaceChildren(h('img', { src, alt: '' })); }).catch(() => images.delete(channel.image));
  return box;
}
const plated = item => { const box = channelLogo(item); box.classList.add('plated'); return box; };
/** Logo officiel, réduit à la taille utile. Chaîne vide si l'on n'en connaît pas. */
async function officialLogo(kind, item) {
  const data = await call('findLogo', { kind, name: item.name, pkg: item.pkg || '' });
  return data ? (kind === 'channels' ? shrink(data) : plate(data, kind === 'apps' ? 132 : 198)) : '';
}
/** Complète une fois pour toutes ce qui n'a pas encore de logo. Sans réseau, on réessaiera au prochain démarrage. */
let fetching = false;
async function fetchLogos() {
  if (fetching) return;
  fetching = true;
  const fresh = await call('state').catch(() => state);
  for (const kind of ['channels', 'apps', 'stations']) {
    const queue = fresh[kind].filter(c => !c.image);
    const items = [];
    const next = async () => {
      while (queue.length) {
        const item = queue.shift();
        try { items.push({ name: item.name, data: await officialLogo(kind, item) }); } catch { queue.length = 0; }
      }
    };
    await Promise.all([next(), next(), next(), next()]);
    if (items.length) await call('attachLogos', { kind, items }).catch(() => {});
  }
  fetching = false;
}
/** Pose le logo d'une appli ou d'une radio sur une plaque : beaucoup ont des parties sombres, illisibles sur le fond de Zappette. */
async function plate(src, width) {
  const img = new Image();
  await new Promise((ok, no) => { img.onload = ok; img.onerror = () => no(new Error('Ce logo est illisible.')); img.src = src; });
  const height = 132;
  const [w, hgt] = [img.naturalWidth || width, img.naturalHeight || height];
  const scale = Math.min((width - 36) / w, (height - 36) / hgt);
  const canvas = h('canvas', { width, height });
  const paint = canvas.getContext('2d');
  paint.imageSmoothingQuality = 'high';
  paint.drawImage(img, (width - w * scale) / 2, (height - hgt * scale) / 2, w * scale, hgt * scale);
  const { data } = paint.getImageData(0, 0, width, height);
  let solid = 0;
  let white = 0;
  for (let i = 0; i < data.length; i += 4) if (data[i + 3] > 128) { solid++; if (Math.min(data[i], data[i + 1], data[i + 2]) > 215) white++; }
  // Un logo dessiné en blanc sur fond transparent demande une plaque sombre.
  const opaque = solid > (w * scale) * (hgt * scale) * .97;
  paint.globalCompositeOperation = 'destination-over';
  paint.fillStyle = !opaque && white > solid * .3 ? '#0a0d2b' : '#fff3df';
  paint.fillRect(0, 0, width, height);
  return canvas.toDataURL('image/png');
}
/** Photo d'une émission. Elle apparaît une fois chargée ; en cas d'échec, ce qui est derrière reste visible. */
const seenPhotos = new Set();
function photo(src) {
  if (!/^https:\/\/(img\d*\.oqee\.net|focus\.telerama\.fr|i\.ytimg\.com|image\.tmdb\.org|(?:i|mosaic)\.scdn\.co|[\w-]+\.spotifycdn\.com|[\w-]+\.googleusercontent\.com)\//.test(src || '')) return null;
  // Une image déjà vue réapparaît telle quelle : un nouveau fondu la ferait clignoter.
  const known = seenPhotos.has(src);
  const img = h('img', { alt: '', decoding: known ? 'sync' : 'async', class: known ? 'photo known ready' : 'photo', onload: () => { seenPhotos.add(src); img.classList.add('ready'); }, onerror: () => img.remove() });
  img.src = src;
  if (img.complete && img.naturalWidth) img.classList.add('ready');
  return img;
}
/** Réduit une image sans la déformer. Un dessin sombre sur fond transparent reçoit un fond blanc, sinon il serait invisible ici. */
async function shrink(src) {
  const img = new Image();
  await new Promise((ok, no) => { img.onload = ok; img.onerror = () => no(new Error('Ce fichier n’est pas une image lisible.')); img.src = src; });
  const [w, hgt] = [img.naturalWidth || 264, img.naturalHeight || 132];
  const scale = Math.min(1, 264 / w, 132 / hgt);
  const canvas = h('canvas', { width: Math.max(1, Math.round(w * scale)), height: Math.max(1, Math.round(hgt * scale)) });
  const paint = canvas.getContext('2d');
  paint.imageSmoothingQuality = 'high';
  paint.drawImage(img, 0, 0, canvas.width, canvas.height);
  const { data } = paint.getImageData(0, 0, canvas.width, canvas.height);
  let light = 0;
  let solid = 0;
  for (let i = 0; i < data.length; i += 4) {
    if (data[i + 3] > 128) { solid++; light += Math.max(data[i], data[i + 1], data[i + 2]); }
  }
  if (solid && solid < data.length / 4 * .95 && light / solid < 60) {
    paint.globalCompositeOperation = 'destination-over';
    paint.fillStyle = '#fff';
    paint.fillRect(0, 0, canvas.width, canvas.height);
  }
  return canvas.toDataURL('image/png');
}
/** Logo officiel, image du téléphone ou rien. L'image n'est enregistrée qu'avec la chaîne. */
function logoPicker(kind, item, read) {
  let { image } = item;
  let fresh = null;
  const pick = async () => {
    if (!window.ZappetteNative) return file.click();
    try { const data = await platform('image'); if (data) { fresh = await shrink(data); draw(); } } catch (e) { toast(e.message, true); }
  };
  const file = h('input', { type: 'file', accept: 'image/*', hidden: true, onchange: async () => {
    const [chosen] = file.files;
    file.value = '';
    if (!chosen) return;
    const url = URL.createObjectURL(chosen);
    try { fresh = await shrink(url); draw(); } catch (e) { toast(e.message, true); }
    URL.revokeObjectURL(url);
  } });
  const search = async e => {
    const button = e.currentTarget;
    const wanted = read();
    if (!wanted.name) return toast('Indique d’abord le nom.', true);
    button.disabled = true;
    try {
      const found = await officialLogo(kind, wanted);
      if (found) { fresh = found; draw(); } else toast('Aucun logo connu pour « ' + wanted.name + ' ».', true);
    } catch (err) { toast(err.message, true); }
    button.disabled = false;
  };
  const row = h('div', { class: 'logoRow' });
  function draw() {
    row.replaceChildren(
      fresh ? h('i', { class: 'logo' }, h('img', { src: fresh, alt: '' })) : channelLogo({ image }),
      h('div', {},
        h('button', { type: 'button', class: 'key', onclick: search }, 'Logo officiel'),
        h('button', { type: 'button', class: 'key', onclick: pick }, 'Image du téléphone'),
        ...(fresh || (image && image !== 'none') ? [h('button', { type: 'button', class: 'key', onclick: () => { fresh = null; image = 'none'; draw(); } }, 'Retirer')] : [])));
  }
  draw();
  return {
    element: h('div', { class: 'field' }, 'Logo', row, file),
    value: async () => ({ image: fresh ? await call('saveImage', { data: fresh }) : image }),
  };
}

/** Formulaire d'édition commun aux chaînes, applis et radios. */
function editItem(kind, title, fields, item, save, remove) {
  const inputs = fields.map(f => h('input', { value: item[f.key] ?? '', inputMode: f.mode || 'text', autocomplete: 'off', autocapitalize: 'off' }));
  let favorite = !!item.favorite;
  const read = key => { const i = fields.findIndex(f => f.key === key); return i < 0 ? '' : inputs[i].value.trim(); };
  const logo = 'image' in item && logoPicker(kind, item, () => ({ name: read('name'), pkg: read('pkg') }));
  const star = 'favorite' in item && toggle('Favorite, affichée en premier', favorite, on => { favorite = on; });
  sheet(h('form', { class: 'field', style: 'gap:14px', onsubmit: async e => {
    e.preventDefault();
    let next;
    try { next = { ...item, ...('favorite' in item && { favorite }), ...(logo && await logo.value()) }; } catch (err) { return toast(err.message, true); }
    fields.forEach((f, i) => { next[f.key] = f.mode === 'numeric' ? parseInt(inputs[i].value, 10) || 0 : inputs[i].value.trim(); });
    if (await save(next)) { closeSheet(); if (logo) fetchLogos(); }
  } }, h('h2', {}, title),
  h('div', { class: kind === 'channels' ? 'numbered' : 'field', style: kind === 'channels' ? null : 'gap:14px' }, ...fields.map((f, i) => h('label', { class: 'field' }, f.label, inputs[i]))),
  logo && logo.element, star, h('button', { class: 'wide main' }, 'Enregistrer'),
  remove && h('button', { type: 'button', class: 'wide danger', onclick: async () => { if (await remove()) closeSheet(); } }, 'Supprimer')));
}
function toggle(label, on, change) {
  return h('button', { type: 'button', class: 'switch', role: 'switch', 'aria-checked': String(on), onclick: e => {
    on = !on;
    e.currentTarget.setAttribute('aria-checked', String(on));
    change(on, e.currentTarget);
  } }, h('span', {}, label), h('i'));
}
const LISTS = {
  channels: { method: 'saveChannels', fields: [{ key: 'number', label: 'Numéro', mode: 'numeric' }, { key: 'name', label: 'Nom' }], title: 'Chaîne' },
  apps: { method: 'saveApps', fields: [{ key: 'name', label: 'Nom' }, { key: 'link', label: 'Lien d’ouverture (facultatif)' }, { key: 'pkg', label: 'Identifiant de l’appli' }], title: 'Appli' },
  stations: { method: 'saveStations', fields: [{ key: 'name', label: 'Nom' }, { key: 'url', label: 'Adresse du flux', mode: 'url' }], title: 'Radio' },
};
function edit(kind, item, isNew = false) {
  const { method, fields, title } = LISTS[kind];
  const others = state[kind].filter(x => x !== item);
  const at = isNew ? others.length : state[kind].indexOf(item);
  const save = async items => (await act(method, { items }, true)).ok;
  editItem(kind, title, fields, item, next => save([...others.slice(0, at), next, ...others.slice(at)]), isNew ? null : () => save(others));
}
document.querySelectorAll('[data-edit]').forEach(b => { b.onclick = () => { editing = editing ? null : b.dataset.edit; render(); }; });
function editState(kind, list) {
  document.querySelector(`[data-edit=${kind}]`).textContent = editing === kind ? 'Terminé' : 'Modifier';
  list.classList.toggle('editing', editing === kind);
  return editing === kind;
}

// ---- Chaînes, applis, radios
const tune = c => {
  // Depuis une autre appli, l'ouverture prend plusieurs secondes.
  if (state.tuner && state.tv.app && state.tv.app !== state.tuner) toast(`J'ouvre la télévision pour mettre ${c.name}…`);
  return act('tune', { number: c.number }, true);
};
let guide = {}; // par vue : { at, shows } ou { error }

function renderChannels() {
  const list = $('channelList');
  const e = editState('channels', list);
  const view = e ? 'logos' : state.channelView;
  $('channelViews').hidden = e;
  $('picks').hidden = view !== 'tonight';
  const guided = view === 'grid'; // la grille, ou la liste d'un genre
  const gridding = guided && !filter.genre;
  const reframed = $('view-channels').classList.contains('gridding') !== gridding;
  $('view-channels').classList.toggle('gridding', gridding);
  if (reframed && $('rmTop')) foldHead.open(); // la grille défile dans son propre cadre
  $('view-channels').classList.toggle('guided', guided);
  $('grid').hidden = $('gridJumps').hidden = !gridding;
  $('gridFilters').hidden = !guided;
  $('gridList').hidden = !guided || gridding;
  list.hidden = guided;
  if (view === 'tonight') renderPicks();
  document.querySelectorAll('[data-view]').forEach(b => b.setAttribute('aria-selected', String(b.dataset.view === view)));
  const sorted = e ? state.channels : [...state.channels].sort((a, b) => b.favorite - a.favorite || a.number - b.number);
  const kept = filter.favorites ? sorted.filter(c => c.favorite) : sorted;
  if (guided) return gridding ? renderGrid(kept) : renderGenre(kept);
  list.className = (e ? 'editing ' : '') + (view === 'logos' ? 'tiles three' : 'shows');
  if (view === 'logos') {
    list.replaceChildren(...sorted.map(c => h('button', {
      class: 'tile' + (c.favorite ? ' fav' : '') + (!e && c.number === state.watching ? ' live' : ''), onclick: () => (e ? edit('channels', c) : tune(c)),
    }, channelLogo(c), h('span', {}, h('b', {}, String(c.number)), ' ', c.name))));
    return;
  }
  if (view === 'tonight') list.className = 'posters';
  loadGuide(view);
  const { shows = {}, error } = guide[view] || {};
  const now = Date.now();
  // La minute fait avancer les barres de progression.
  refresh(list, [view, sorted, shows, error, !!guide[view], state.watching, Math.floor(now / 60000)], () => [
    error && h('p', { class: 'code' }, error),
    ...sorted.map(c => {
      const show = shows[c.number];
      const detail = !show ? (guide[view] ? 'Programme inconnu' : '')
        : view === 'now' ? 'Jusqu’à ' + show.to + (show.next ? ', puis ' + show.next : '') : show.from + ', ' + minutes(show);
      if (view === 'tonight' && show) {
        return h('button', { class: 'poster', onclick: () => showSheet(c, show) }, photo(show.cover || show.image), channelLogo(c),
          h('div', {}, h('small', {}, detail), h('b', {}, show.title), stars(show)));
      }
      const picture = show && photo(show.image);
      return h('button', { class: 'show' + (c.number === state.watching ? ' live' : ''), onclick: () => (show && view !== 'now' ? showSheet(c, show) : tune(c)), oncontextmenu: () => show && showSheet(c, show) },
        h('i', { class: 'thumb' + (picture ? ' pictured' : '') }, picture, channelLogo(c)),
        h('div', {}, h('b', {}, show ? show.title : c.name), h('small', { class: guide[view] ? '' : 'wait' }, detail),
          show && view !== 'now' && stars(show),
          show && view === 'now' && h('div', { class: 'bar' }, h('i', { style: `width:${progress(show)}%` }))));
    })]);
}
const progress = show => Math.min(100, Math.max(0, (Date.now() - show.start) * 100 / (show.end - show.start)));
const stars = show => show.rating > 0 && h('small', { class: 'stars', 'aria-label': `${show.rating} sur 5 selon Télérama` }, '★'.repeat(show.rating), h('i', {}, '★'.repeat(5 - show.rating)), ' Télérama');

// ---- Grille : toutes les chaînes sur une ligne de temps, de maintenant à demain soir
const MINUTE = 3.6; // largeur d'une minute, en pixels
const SLOT = 6 * 3600000; // le programme se charge par tranches de six heures
const LOGOS = 70; // largeur de la colonne des chaînes
const slots = new Map(); // début de tranche : { at, shows } ou { at, error }
const board = { from: 0, to: 0, channels: [], drawn: '' };
const clockOf = t => new Date(t).toLocaleTimeString('fr-FR', { hour: '2-digit', minute: '2-digit' }).replace(':', 'h');
/** Favorites et genre se combinent : « les films de mes favorites ». */
const filter = { favorites: false, genre: '' };
const xOf = t => (t - board.from) / 60000 * MINUTE;
function renderGrid(channels) {
  const from = Math.floor(Date.now() / 1800000) * 1800000;
  const end = new Date();
  end.setDate(end.getDate() + 1);
  end.setHours(24, 0, 0, 0);
  const box = $('grid');
  refresh(box, [channels.map(c => [c.number, c.name, c.image]), from, state.watching], () => {
    // La demi-heure qui passe décale l'origine : on garde sous les yeux la même heure.
    const kept = board.from && from !== board.from ? box.scrollLeft - (from - board.from) / 60000 * MINUTE : box.scrollLeft;
    Object.assign(board, { from, to: end.getTime(), channels, drawn: '' });
    const width = xOf(board.to);
    const marks = [];
    for (let t = from; t < board.to; t += 1800000) marks.push(h('span', { style: `left:${xOf(t)}px` }, clockOf(t)));
    board.rows = channels.map(() => h('div', { class: 'line' }));
    requestAnimationFrame(() => { box.scrollLeft = Math.max(0, kept); fillGrid(); });
    return [h('div', { class: 'board', style: `width:${width + LOGOS}px` },
      h('div', { class: 'ruler' }, h('b', { id: 'gridDay' }), h('div', {}, ...marks)),
      ...channels.map((c, i) => h('div', { class: 'lane' + (c.number === state.watching ? ' onair' : '') },
        h('button', { class: 'station', 'aria-label': 'Mettre ' + c.name, onclick: e => { pop(e.currentTarget); tune(c); } },
          c.image && c.image !== 'none' ? channelLogo(c) : h('b', {}, c.name)), board.rows[i])),
      h('i', { id: 'gridNow', 'aria-hidden': 'true' }))];
  });
  $('gridNow').style.left = LOGOS + xOf(Date.now()) + 'px';
  fillGrid();
}
/** Ne dessine que les émissions proches de l'écran : la grille entière en compte plus de mille, avec leurs photos. */
function fillGrid() {
  const box = $('grid');
  if (box.hidden || !board.rows) return;
  const view = box.clientWidth;
  const middle = board.from + (box.scrollLeft + view / 2) / MINUTE * 60000;
  $('gridDay').textContent = new Date(middle).toDateString() === new Date().toDateString() ? 'Auj.' : 'Demain';
  document.querySelectorAll('#gridJumps button').forEach(b => b.setAttribute('aria-pressed', String(Math.abs(b.jump() - box.scrollLeft) < view / 2)));
  const page = Math.floor(box.scrollLeft / view);
  const left = board.from + (page - 1) * view / MINUTE * 60000;
  const right = board.from + (page + 3) * view / MINUTE * 60000;
  const wanted = [];
  for (let s = Math.floor(Math.max(left, board.from) / SLOT) * SLOT; s < Math.min(right, board.to); s += SLOT) wanted.push(s);
  wanted.forEach(loadSlot);
  const key = [page, view, board.from, ...wanted.map(s => (slots.get(s) || {}).at)].join();
  if (board.drawn === key) return;
  board.drawn = key;
  const waiting = wanted.some(s => !(slots.get(s) || {}).at);
  const error = wanted.map(s => slots.get(s)).find(s => s && s.error);
  board.channels.forEach((c, i) => {
    const seen = new Set();
    const shows = wanted.flatMap(s => ((slots.get(s) || {}).shows || {})[c.number] || [])
      .filter(s => s.end > Math.max(left, board.from) && s.start < Math.min(right, board.to) && !seen.has(s.start) && seen.add(s.start));
    const row = board.rows[i];
    row.classList.toggle('wait', waiting && !shows.length);
    // Garde les blocs déjà affichés : leurs photos ne clignotent pas.
    const old = new Map([...row.children].map(el => [el.dataset.key, el]));
    row.replaceChildren(...(shows.length ? shows.map(s => old.get(s.start + s.title) || block(c, s))
      : waiting ? [] : [h('p', { style: `left:${Math.max(0, xOf(left))}px` }, error ? error.error : 'Programme inconnu')]));
  });
}
/** Films ou sport : une liste par heure se lit mieux qu'une ligne de temps presque vide. */
function renderGenre(channels) {
  const from = Math.floor(Date.now() / 1800000) * 1800000;
  const end = new Date();
  end.setDate(end.getDate() + 1);
  end.setHours(24, 0, 0, 0);
  const wanted = [];
  for (let s = Math.floor(from / SLOT) * SLOT; s < end; s += SLOT) wanted.push(s);
  wanted.forEach(loadSlot);
  const parts = wanted.map(s => slots.get(s) || {});
  const waiting = parts.some(s => !s.at);
  const error = parts.find(s => s.error);
  const now = Date.now();
  refresh($('gridList'), [filter, channels.map(c => [c.number, c.name, c.image]), parts.map(s => s.at), state.watching, Math.floor(now / 60000)], () => {
    const seen = new Set();
    const found = channels.flatMap(c => parts.flatMap(s => (s.shows || {})[c.number] || [])
      .filter(s => s.category === filter.genre && s.end > now && s.start < end && !seen.has(c.number + '/' + s.start) && seen.add(c.number + '/' + s.start))
      .map(s => ({ c, s, day: dayOf(s.start) }))).sort((x, y) => x.s.start - y.s.start || y.s.rating - x.s.rating);
    const names = [['now', 'En ce moment'], ['today', 'Aujourd’hui'], ['tomorrow', 'Demain']];
    const group = x => (x.s.start <= now ? 'now' : x.day ? 'tomorrow' : 'today');
    if (!found.length) {
      return [h('p', { class: 'hint' }, waiting ? 'Lecture du programme…' : error ? error.error
        : `${filter.genre === 'sport' ? 'Pas de sport' : 'Aucun film'} d’ici demain soir sur tes ${filter.favorites ? 'favorites' : 'chaînes'}.`)];
    }
    return names.flatMap(([key, title]) => {
      const items = found.filter(x => group(x) === key);
      return items.length ? [h('h2', {}, title), ...items.map(({ c, s, day }) => {
        const picture = photo(s.image);
        return h('button', { class: 'show' + (c.number === state.watching && key === 'now' ? ' live' : ''), onclick: () => showSheet(c, { ...s, day }) },
          h('i', { class: 'thumb' + (picture ? ' pictured' : '') }, picture, channelLogo(c)),
          h('div', {}, h('b', {}, s.title), h('small', {}, (key === 'now' ? 'Jusqu’à ' + s.to : s.from + ', ' + minutes(s).trim()) + ', ' + c.name), stars(s),
            key === 'now' && h('div', { class: 'bar' }, h('i', { style: `width:${progress(s)}%` }))));
      })] : [];
    });
  });
}
const dayOf = t => (new Date(t).toDateString() === new Date().toDateString() ? '' : 'Demain');
function drawFilters() {
  const button = (label, on, change) => h('button', { 'aria-pressed': String(on), onclick: () => { change(); drawFilters(); render(); mainOf('channels').scrollTop = 0; } }, label);
  const genre = (label, name) => button(label, filter.genre === name, () => { filter.genre = filter.genre === name ? '' : name; });
  $('gridFilters').replaceChildren(button('Favorites', filter.favorites, () => {
    if (!filter.favorites && !state.channels.some(c => c.favorite)) return toast('Tu n’as pas encore de favorites. Choisis-les dans Programmes > Chaînes > Modifier.');
    filter.favorites = !filter.favorites;
  }), genre('Films', 'film'), genre('Sport', 'sport'));
}
drawFilters();
function block(channel, show) {
  const start = Math.max(show.start, board.from);
  const width = (Math.min(show.end, board.to) - start) / 60000 * MINUTE - 4;
  const picture = width > 70 && photo(show.image);
  return h('button', {
    class: 'block' + (picture ? ' pictured' : '') + (show.start <= Date.now() && show.end > Date.now() ? ' current' : ''),
    'data-key': show.start + show.title, style: `left:${xOf(start)}px;width:${width}px`, 'aria-label': `${show.title}, ${channel.name}, ${show.from}`,
    onclick: () => showSheet(channel, { ...show, day: dayOf(show.start) }),
  }, picture, width > 34 && h('span', {}, h('b', {}, show.title),
    width > 90 && h('small', {}, [show.from, GENRES[show.category], show.rating > 0 && '★'.repeat(show.rating)].filter(Boolean).join('  ')),
    width > 170 && show.description && h('small', { class: 'summary' }, show.description)));
}
function loadSlot(from) {
  const known = slots.get(from);
  if (known && known.busy) return known.busy;
  if (known && (Date.now() - known.at < (known.error ? 30000 : 3600000))) return;
  const busy = fetchSlot(from, known);
  slots.set(from, { ...known, busy });
  return busy;
}
async function fetchSlot(from, known) {
  try { slots.set(from, { at: Date.now(), shows: await call('grid', { from, to: from + SLOT }) }); } catch (e) { slots.set(from, { at: Date.now(), error: e.message, shows: known && known.shows }); }
  if (tab === 'channels') { if (filter.genre) renderChannels(); else fillGrid(); }
}
let gridFrame = 0;
$('grid').addEventListener('scroll', () => { if (!gridFrame) gridFrame = requestAnimationFrame(() => { gridFrame = 0; fillGrid(); }); }, { passive: true });
/** Raccourcis de la grille. Un raccourci déjà passé disparaît. */
$('gridJumps').append(...[['Maintenant', 0, -1], ['Ce soir', 0, 21], ['Demain matin', 1, 8], ['Demain midi', 1, 12], ['Demain soir', 1, 21]].map(([label, day, hour]) => {
  const at = () => { const d = new Date(); d.setDate(d.getDate() + day); d.setHours(hour, 0, 0, 0); return hour < 0 ? board.from : d.getTime(); };
  const button = h('button', { onclick: () => $('grid').scrollTo({ left: button.jump(), behavior: 'smooth' }) }, label);
  button.jump = () => { button.hidden = hour >= 0 && at() < board.from; return Math.max(0, xOf(at())); };
  return button;
}));

/** « Pour toi » : trois idées pour la soirée, choisies par le cœur de l'appli. */
let picks = null;
async function renderPicks() {
  const draw = () => refresh($('picks'), [picks, state.channels], () => {
    if (!picks) return [h('h2', {}, 'Pour toi ce soir'), h('div', { class: 'cards' }, h('i', { class: 'card wait' }), h('i', { class: 'card wait' }))];
    const cards = picks.items.map(show => {
      const c = state.channels.find(x => x.number === show.number);
      return c && h('button', { class: 'card', onclick: () => showSheet(c, show) }, photo(show.cover), channelLogo(c),
        h('div', {}, h('b', {}, show.title), h('small', {}, [show.from, c.name, GENRES[show.category]].filter(Boolean).join(', ')), stars(show)));
    }).filter(Boolean);
    return cards.length ? [tonightEntry(), h('h2', {}, 'Pour toi ce soir'), h('div', { class: 'cards' }, ...cards)] : [];
  });
  draw();
  if (renderPicks.busy || picks && Date.now() - picks.at < 600000) return;
  renderPicks.busy = true;
  try { picks = { at: Date.now(), items: await call('picks') }; } catch { picks = { at: Date.now() - 540000, items: [] }; }
  renderPicks.busy = false;
  draw();
}
const minutes = show => {
  const m = Math.round((show.end - show.start) / 60000);
  return m < 60 ? m + ' min' : Math.floor(m / 60) + ' h ' + (m % 60 ? String(m % 60).padStart(2, '0') : '');
};
/** Garde le guide cinq minutes : au-delà, l'émission en cours a pu changer. */
async function loadGuide(view) {
  const known = guide[view];
  if (known && Date.now() - known.at < (known.error ? 60000 : 300000) || loadGuide.busy) return;
  loadGuide.busy = true;
  try { guide[view] = { at: Date.now(), shows: await call('guide', { when: view }) }; } catch (e) { guide[view] = { at: Date.now(), error: e.message, shows: known && known.shows }; }
  loadGuide.busy = false;
  if (tab === 'channels') renderChannels();
  if (tab === 'remote') { renderOnAir(); renderFavorites(); }
}

// ---- Bandeau de la télécommande : dernière chaîne demandée et son émission
let picked = 0; // chaîne choisie avec les flèches, pas encore envoyée
let pickTimer;
let air = {}; // ce que montre le bandeau, repris par l'affiche
let airSide = 0; // sens du dernier changement, pour l'animation
function renderOnAir() {
  // OQEE n'obéit pas aux touches de retour et d'avance rapides : ses propres gestes prennent leur place.
  const inOqee = !!(state.screen && state.tv.link === 'CONNECTED' && state.tv.on && state.tv.app.startsWith('net.oqee.'));
  $('oqeeRow').hidden = !inOqee;
  $('mediaRow').hidden = inOqee;
  const number = picked || state.watching;
  const channel = state.channels.find(c => c.number === number);
  $('airPrevious').disabled = $('airNext').disabled = !channel || state.channels.length < 2;
  if (channel) loadGuide('now');
  const found = channel && guide.now && guide.now.shows && guide.now.shows[number];
  const show = found && found.end > Date.now() ? found : null;
  const app = !channel && state.tv.link === 'CONNECTED' && state.tv.on && state.apps.find(a => a.pkg && a.pkg === state.tv.app);
  const [title, detail] = channel
    ? [show ? show.title : channel.name, picked ? 'Envoi de la chaîne ' + channel.name + '…' : (state.watchingSeen ? 'À l’écran : ' : 'Demandée : ') + channel.name + (show ? ', jusqu’à ' + show.to : '')]
    : state.radio ? [state.radio, 'Radio en cours'] : app ? [app.name, 'À l’écran. Touche pour voir les chaînes'] : ['Choisir une chaîne', 'Son émission s’affichera ici'];
  refresh($('airNow'), [number, title, detail, (channel || app || {}).image], () => {
    const text = h('span', { class: 'slide', style: `--side:${airSide}` }, h('b', {}, title), h('small', {}, detail));
    return [channel ? channelLogo(channel) : app && plated(app), !channel && state.radio && equalizer(), text];
  });
  const cover = show ? show.cover : '';
  air = { channel, show, title, detail, cover, inOqee };
  if (!$('poster').hidden) renderPoster();
  if ($('airPhoto').cover !== cover) {
    $('airPhoto').cover = cover;
    const before = [...$('airPhoto').children];
    before.forEach(img => { img.classList.remove('ready'); setTimeout(() => img.remove(), 500); });
    const img = photo(cover);
    if (img) $('airPhoto').append(img);
  }
  $('onAir').classList.toggle('pictured', !!cover);
  $('airBar').hidden = !show;
  if (show) $('airBar').firstElementChild.style.width = progress(show) + '%';
}
/** Affiche : l'émission en cours sur tout l'écran, avec l'essentiel des commandes. */
$('posterButton').onclick = () => { renderPoster(); $('poster').className = ''; $('poster').hidden = false; };
function closePoster() {
  $('poster').className = 'closing';
  setTimeout(() => { $('poster').hidden = true; $('poster').shownKey = ''; }, 260);
}
function renderPoster() {
  const { channel, show, title, detail, cover, inOqee } = air;
  refresh($('poster'), [channel && channel.number, title, detail, cover, inOqee, airSide], () => {
    const key = (name, label, sign, big) => bindKey(h('button', { class: 'round' + (big ? ' big' : ''), 'data-key': name, 'aria-label': label }, icon(sign)));
    const tool = (label, sign, onclick) => h('button', { class: 'round', 'aria-label': label, onclick }, icon(sign));
    return [
      photo(cover) || h('i', { class: 'blank' }, channel && channelLogo(channel)),
      h('div', { class: 'posterTop' }, tool('Revenir à la télécommande', 'down', closePoster), h('span'), key('BACK', 'Retour', 'back'), show && tool('Fiche de l’émission', 'guide', () => showSheet(channel, show))),
      h('div', { class: 'posterSides' }, h('button', { class: 'round', disabled: !channel, 'aria-label': 'Chaîne d’avant', onclick: () => step(-1) }, icon('left')), h('button', { class: 'round', disabled: !channel, 'aria-label': 'Chaîne d’après', onclick: () => step(1) }, icon('right'))),
      h('div', { class: 'posterText', style: `--side:${airSide}` },
        h('div', {}, channel && channelLogo(channel), h('span', {}, detail)),
        h('h1', {}, title), show && stars(show),
        show && h('div', { class: 'bar' }, h('i', { style: `width:${progress(show)}%` })),
        h('div', { class: 'posterKeys' }, ...(inOqee
          ? [tool('Reprendre du début', 'rew', () => $('oqeeRow').children[0].click()), tool('Sauter dans le programme', 'clock', () => $('jumpButton').click()), key('PLAY_PAUSE', 'Lecture ou pause', 'play', true), tool('Revenir au direct', 'antenna', () => $('oqeeRow').children[3].click())]
          : [key('REWIND', 'Retour rapide', 'rew'), key('MUTE', 'Muet', 'mute'), key('PLAY_PAUSE', 'Lecture ou pause', 'play', true), key('FORWARD', 'Avance rapide', 'fwd')]),
        h('span', { class: 'posterVolume' }, bindKey(h('button', { 'data-key': 'VOLUME_UP', 'data-repeat': '', 'aria-label': 'Volume plus' }, icon('plus'))), bindKey(h('button', { 'data-key': 'VOLUME_DOWN', 'data-repeat': '', 'aria-label': 'Volume moins' }, icon('minus')))))),
    ];
  });
}

/** Pavé tactile : le doigt qui glisse envoie des flèches, un toucher envoie OK, un appui long OK long. */
$('padButton').onclick = () => {
  const on = $('padBox').hidden;
  $('padBox').hidden = !on;
  document.querySelector('.dial').hidden = on;
  $('padButton').setAttribute('aria-pressed', String(on));
  try { localStorage.setItem('pad', on ? '1' : ''); } catch { /* sans mémoire, il faudra le rouvrir */ }
};
try { if (localStorage.getItem('pad')) $('padButton').click(); } catch { /* idem */ }
/** Pavé où l'on glisse pour se déplacer. [edges] : toucher un bord vaut une flèche. */
function touchArea(pad, dot, edges) {
  const STEP = 46; // un cran de flèche, en pixels
  let from = null;
  let timer;
  const move = (x, y) => { dot.style.transform = `translate(${x}px, ${y}px)`; };
  const end = e => {
    if (!from) return;
    clearTimeout(timer);
    if (from.long) act('key', { key: 'OK', press: 'LONG_END' }, true);
    else if (!from.moved && e.type === 'pointerup') {
      const box = pad.getBoundingClientRect(), dx = (from.ox - from.cx) / box.width, dy = (from.oy - from.cy) / box.height, side = edges && Math.max(Math.abs(dx), Math.abs(dy)) > .28;
      buzz(side ? 'tick' : 'ok');
      act('key', { key: !side ? 'OK' : Math.abs(dx) > Math.abs(dy) ? (dx > 0 ? 'RIGHT' : 'LEFT') : (dy > 0 ? 'DOWN' : 'UP'), press: 'SHORT' }, true);
    }
    from = null;
    dot.classList.remove('held');
    move(0, 0);
  };
  pad.addEventListener('pointerdown', e => {
    if (e.button || from) return;
    const box = pad.getBoundingClientRect();
    from = { id: e.pointerId, x: e.clientX, y: e.clientY, ox: e.clientX, oy: e.clientY, cx: box.left + box.width / 2, cy: box.top + box.height / 2 };
    try { pad.setPointerCapture(e.pointerId); } catch { /* pointeur déjà levé */ }
    dot.classList.add('held');
    move(e.clientX - from.cx, e.clientY - from.cy);
    buzz('tick');
    timer = setTimeout(() => { if (from && !from.moved) { from.long = true; buzz('long'); act('key', { key: 'OK', press: 'LONG_START' }, true); } }, 550);
  });
  pad.addEventListener('pointermove', e => {
    if (!from || e.pointerId !== from.id || from.long) return;
    move(e.clientX - from.cx, e.clientY - from.cy);
    const [dx, dy] = [e.clientX - from.x, e.clientY - from.y];
    if (Math.hypot(e.clientX - from.ox, e.clientY - from.oy) > 12) from.moved = true;
    // Premier cran plus court : un petit geste doit suffire.
    if (Math.max(Math.abs(dx), Math.abs(dy)) < (from.stepped ? STEP : 26)) return;
    clearTimeout(timer);
    from.stepped = true;
    from.x = e.clientX;
    from.y = e.clientY;
    buzz('tick');
    act('key', { key: Math.abs(dx) > Math.abs(dy) ? (dx > 0 ? 'RIGHT' : 'LEFT') : (dy > 0 ? 'DOWN' : 'UP'), press: 'SHORT' }, true);
  });
  pad.addEventListener('pointerup', end);
  pad.addEventListener('pointercancel', end);
}
touchArea($('touchpad'), $('touchpad').firstChild);
$('talkButton').onclick = () => { show('ai'); $('micButton').click(); };

const equalizer = () => h('i', { class: 'equalizer', 'aria-hidden': 'true' }, h('i'), h('i'), h('i'));

/** Les favorites d'abord, puis les premières chaînes : la rangée n'est jamais vide. */
function renderFavorites() {
  const list = [...state.channels].sort((a, b) => b.favorite - a.favorite || a.number - b.number).slice(0, 12);
  refresh($('favorites'), [list, state.watching], () => list.map(c => h('button', {
    class: c.number === state.watching ? 'live' : '', 'aria-label': 'Mettre ' + c.name, onclick: e => { pop(e.currentTarget); tune(c); },
  }, c.image && c.image !== 'none' ? channelLogo(c) : h('b', {}, c.name))));
}
function pop(el) {
  el.classList.remove('pop');
  void el.offsetWidth;
  el.classList.add('pop');
}
/** Attend la fin des appuis avant d'envoyer : des numéros trop rapprochés se mélangeraient sur la TV. */
function step(by) {
  const list = [...state.channels].sort((a, b) => a.number - b.number);
  const at = list.findIndex(c => c.number === (picked || state.watching));
  if (at < 0) return;
  const next = list[(at + by + list.length) % list.length];
  picked = next.number;
  airSide = by;
  renderOnAir();
  clearTimeout(pickTimer);
  pickTimer = setTimeout(async () => {
    await tune(next);
    if (picked === next.number) picked = 0;
    renderOnAir();
  }, 700);
}
$('airPrevious').onclick = () => step(-1);
$('airNext').onclick = () => step(1);
$('airNow').onclick = () => {
  const number = picked || state.watching;
  const channel = state.channels.find(c => c.number === number);
  const show = guide.now && guide.now.shows && guide.now.shows[number];
  if (channel && show) showSheet(channel, show); else window.show('channels');
};
setInterval(() => { if (state && tab === 'remote' && !setup && !document.hidden) renderOnAir(); }, 30000);
setInterval(() => { if (state && tab === 'channels' && !editing && !setup && state.channelView !== 'logos' && !document.hidden) renderChannels(); }, 60000);
document.querySelectorAll('[data-view]').forEach(b => {
  b.onclick = () => { state.channelView = b.dataset.view; call('view', { channels: b.dataset.view }); renderChannels(); beamSync(); };
});

const GENRES = { film: 'film', jeu: 'jeu', spectacle: 'spectacle', serie: 'série', telefilm: 'téléfilm', documentaire: 'documentaire', magazine: 'magazine', divertissement: 'divertissement', sport: 'sport', jeunesse: 'jeunesse', musique: 'musique', theatre: 'théâtre' };
/** Détail d'une émission, avec de quoi la retrouver à l'heure. */
function showSheet(channel, show) {
  const later = show.start > Date.now();
  const plan = (command, label) => h('button', { class: 'wide', onclick: async () => {
    if ((await act('timer', { at: show.start, command: command + ' ' + channel.name })).ok) closeSheet();
  } }, label + ' à ' + show.from);
  const remind = async () => {
    const granted = await platform('notifications').catch(() => true);
    if ((await act('remind', { number: channel.number, title: show.title, start: show.start }, granted === false)).ok) {
      if (granted === false) toast('C’est noté. Autorise les notifications pour recevoir le rappel.');
      closeSheet();
    }
  };
  const cover = photo(show.cover);
  sheet(cover && h('div', { class: 'cover' }, cover),
    h('div', { class: 'sheetHead' }, channelLogo(channel), h('h2', {}, show.title)),
    h('p', { class: 'hint' }, [show.day, channel.name, show.from + ' à ' + show.to, GENRES[show.category]].filter(Boolean).join(', ')), stars(show),
    show.credits && h('p', { class: 'hint' }, show.credits),
    show.description && h('p', {}, show.description),
    h('button', { class: 'wide main', onclick: () => { closeSheet(); tune(channel); } }, 'Mettre ' + channel.name + ' maintenant'),
    later && h('button', { class: 'wide', onclick: remind }, 'Me prévenir juste avant'),
    later && plan('mets', 'Mettre sur la TV'),
    // Le direct d'OQEE ne passe pas par le tuner : la TV ne peut pas l'enregistrer.
    later && !state.tuner.startsWith('net.oqee') && plan('enregistre', 'Enregistrer'));
}
const byHand = () => edit('channels', { number: '', name: '', favorite: false, image: '' }, true);
const plain = text => text.toLowerCase().normalize('NFD').replace(/[^a-z0-9+]/g, '');
/** Les logos arrivent quand leur ligne approche de l'écran : il y a plusieurs centaines de chaînes. */
const freeLogos = new Map();
const nearby = new IntersectionObserver(seen => seen.forEach(({ isIntersecting, target }) => {
  if (!isIntersecting) return;
  nearby.unobserve(target);
  const id = +target.dataset.logo;
  if (!freeLogos.has(id)) freeLogos.set(id, call('freeLogo', { id, height: 66 }).catch(() => { freeLogos.delete(id); }));
  freeLogos.get(id).then(src => { if (src) target.replaceChildren(h('img', { src, alt: '' })); });
}), { rootMargin: '200px' });
$('addChannel').onclick = async () => {
  const list = h('div', { class: 'list' }, h('p', { class: 'hint' }, 'Chargement des chaînes de Free…'));
  const search = h('input', { class: 'search', placeholder: 'Nom ou numéro', autocomplete: 'off', autocapitalize: 'off', 'aria-label': 'Chercher une chaîne' });
  sheet(h('h2', {}, 'Ajouter une chaîne'), search, h('div', { class: 'pick' }, list), h('button', { class: 'wide', onclick: byHand }, 'Saisir à la main'));
  let all;
  try { all = await call('freeChannels'); } catch (e) { return list.replaceChildren(h('p', { class: 'hint' }, e.message)); }
  const known = f => state.channels.some(c => c.link ? c.link === f.link : plain(c.name) === plain(f.name) || c.number === f.number && f.number <= 25);
  const add = async (f, row) => {
    if (known(f)) return toast(f.name + ' est déjà dans ta liste.');
    const holder = state.channels.find(c => c.number === f.number);
    if (holder) return toast('Le ' + f.number + ' est déjà pris par ' + holder.name + '.', true);
    row.disabled = true;
    let image = '';
    // Sans logo, la chaîne s'ajoute quand même : l'appli le cherchera plus tard.
    if (f.logo) try { image = await call('saveImage', { data: await shrink(await call('freeLogo', { id: f.link, height: 132 })) }); } catch { /* idem */ }
    const { ok } = await act('saveChannels', { items: [...state.channels, { number: f.number, name: f.name, favorite: false, image, link: f.link, service: f.service }] }, true);
    row.disabled = false;
    if (ok) { row.classList.add('has'); row.lastChild.textContent = 'Ajoutée'; toast(f.name + ' est sur le ' + f.number + '.'); }
  };
  const draw = () => {
    const wanted = plain(search.value);
    const shown = all.filter(f => !wanted || plain(f.name).includes(wanted) || String(f.number).startsWith(wanted));
    nearby.disconnect();
    list.replaceChildren(...shown.map(f => {
      const logo = h('i', { class: 'logo' });
      const has = known(f);
      const row = h('button', { class: 'item' + (has ? ' has' : ''), onclick: () => add(f, row) }, logo, h('span', {}, f.name, h('small', {}, 'Chaîne ' + f.number)), h('em', {}, has ? 'Ajoutée' : '+'));
      if (f.logo) { logo.dataset.logo = f.link; nearby.observe(logo); }
      return row;
    }));
    if (!shown.length) list.replaceChildren(h('p', { class: 'hint' }, 'Aucune chaîne de Free ne correspond.'));
  };
  search.oninput = draw;
  draw();
};

/** Appui long, là où le toucher simple a déjà un rôle. */
function hold(el, action) {
  let timer;
  let from;
  const stop = () => clearTimeout(timer);
  el.addEventListener('pointerdown', e => {
    el.held = false;
    from = [e.clientX, e.clientY];
    timer = setTimeout(() => { el.held = true; buzz('long'); action(); }, 480);
  });
  el.addEventListener('pointermove', e => { if (from && Math.hypot(e.clientX - from[0], e.clientY - from[1]) > 10) stop(); });
  ['pointerup', 'pointercancel', 'pointerleave'].forEach(name => el.addEventListener(name, stop));
  el.addEventListener('contextmenu', e => { e.preventDefault(); stop(); if (!el.held) { el.held = true; action(); } });
  // Le clic qui suit un appui long ne compte pas.
  el.addEventListener('click', e => { if (el.held) { el.held = false; e.stopImmediatePropagation(); } }, true);
  return el;
}
const appLogo = a => (a.image && a.image !== 'none' ? plated(a) : h('i', { class: 'logo letter' }, a.name[0] || '?'));
let launching = ''; // l'ouverture prend quelques secondes : la tuile le montre
async function launch(app) {
  if (launching) return toast(launching + ' est en train de s’ouvrir.');
  launching = app.name;
  renderApps();
  await act('launch', { name: app.name });
  launching = '';
  renderApps();
}
function moveApp(app, to) {
  const items = state.apps.filter(a => a !== app);
  items.splice(Math.max(0, to), 0, app);
  return act('saveApps', { items }, true);
}
function renderApps() {
  const e = editState('apps', $('appList'));
  renderAppNow();
  refresh($('appList'), [state.apps, e, state.tv.app, launching], () => state.apps.map((a, i) => {
    if (e) {
      return h('div', { class: 'tile app' }, h('button', { 'aria-label': 'Modifier ' + a.name, onclick: () => edit('apps', a) }, appLogo(a), h('span', {}, a.name)),
        h('div', { class: 'move' },
          h('button', { disabled: i === 0, 'aria-label': 'Avancer ' + a.name, onclick: () => moveApp(a, i - 1) }, icon('left')),
          h('button', { disabled: i === state.apps.length - 1, 'aria-label': 'Reculer ' + a.name, onclick: () => moveApp(a, i + 1) }, icon('right'))));
    }
    return hold(h('button', {
      class: 'tile app' + (a.pkg && a.pkg === state.tv.app ? ' live' : '') + (launching === a.name ? ' busy' : ''),
      onclick: ev => { pop(ev.currentTarget); if (isYoutube(a)) show('youtube'); else { if (a.pkg === TV_APP) openTvApp(); openApp(a); } },
    }, appLogo(a), h('span', {}, a.name)), () => appSheet(a));
  }));
}
/** Raccourcis utiles d'une appli, ouverts par leur lien. */
const LINKS = {
  'com.netflix.ninja': [['Films', 'https://www.netflix.com/browse/genre/34399'], ['Séries', 'https://www.netflix.com/browse/genre/83']],
  'com.google.android.youtube.tv': [['Abonnements', 'https://www.youtube.com/feed/subscriptions']],
};
/** Un titre à trouver par l'IA, ou un lien à ouvrir tel quel. */
const WATCH = { 'com.netflix.ninja': 'Netflix', 'com.amazon.amazonvideo.livingroom': 'Prime Video', 'com.disney.disneyplus': 'Disney+' };
function titleForm(app) {
  const provider = WATCH[app.pkg];
  const hint = provider ? 'Titre ou lien ' + provider : 'Vidéo ou lien YouTube';
  const input = h('input', { class: 'search calm', placeholder: hint, autocomplete: 'off', autocapitalize: 'off', enterKeyHint: 'go', 'aria-label': hint });
  return h('form', { class: 'inline', onsubmit: async e => {
    e.preventDefault();
    const text = input.value.trim();
    if (!text) return;
    if (/https?:\/\//.test(text)) return (await act('openLink', { url: text })).ok && closeSheet();
    if (!provider) return (await act('searchTv', { app: 'youtube', query: text })).ok && closeSheet();
    // Avec la lecture de l'écran, Google TV trouve le titre et le lance dans la bonne appli.
    if (state.screen) return oqee('watch', { title: text, provider }, 'Je cherche « ' + text + ' » pour ' + provider + '…');
    if (!canTalk()) return act('searchTv', { app: 'google', query: text });
    if (busy) return toast('Attends la fin de la réponse en cours.', true);
    closeSheet();
    show('ai');
    ask('Mets « ' + text + ' » sur ' + provider);
  } }, input, h('button', { class: 'key' }, 'Ouvrir'));
}
function appSheet(app) {
  const links = LINKS[app.pkg];
  const at = state.apps.indexOf(app);
  sheet(h('div', { class: 'sheetHead square' }, appLogo(app), h('h2', {}, app.name)),
    h('button', { class: 'wide main', onclick: () => { closeSheet(); launch(app); } }, 'Ouvrir sur la TV'),
    (links || WATCH[app.pkg]) && titleForm(app),
    links && h('div', { class: 'inline' }, ...links.map(([name, url]) => h('button', { class: 'key', onclick: async () => { if ((await act('openLink', { url })).ok) closeSheet(); } }, name))),
    app.pkg && h('button', { class: 'wide', onclick: () => edit('apps', { name: '', link: '', pkg: '', image: app.image }, true) }, 'Ajouter un raccourci depuis un lien'),
    at > 0 && h('button', { class: 'wide', onclick: async () => { if ((await moveApp(app, 0)).ok) closeSheet(); } }, 'Mettre en premier'),
    state.screen && app.pkg && h('button', { class: 'wide', onclick: async () => { if ((await act('closeApp', { pkg: app.pkg })).ok) closeSheet(); } }, 'Fermer complètement, si elle est bloquée'),
    h('button', { class: 'wide', onclick: () => edit('apps', app) }, 'Changer le nom ou le logo'),
    h('button', { class: 'wide danger', onclick: async () => { if ((await act('saveApps', { items: state.apps.filter(a => a !== app) }, true)).ok) closeSheet(); } }, 'Retirer de la liste'));
}
$('appSearch').onclick = () => $('searchButton').click();

/** L'appli à l'écran, ce qu'elle lit, et de quoi la commander ou revenir au direct. */
let playing = { pkg: '', at: 0 };
async function loadPlaying() {
  const { app } = state.tv;
  if (playing.pkg === app && Date.now() - playing.at < 9000) return;
  playing = { ...(playing.pkg === app ? playing : { pkg: app, name: '', title: '', state: '' }), at: Date.now() };
  const found = await call('nowPlaying').catch(() => null);
  if (!found || found.pkg !== state.tv.app) return;
  playing = { ...found, at: Date.now() };
  if (['apps', 'youtube'].includes(tab)) renderAppNow();
}
function renderAppNow() {
  const box = $(tab === 'youtube' ? 'ytNow' : 'appNow');
  const { tv, tuner, screen } = state;
  const shown = tv.link === 'CONNECTED' && tv.on && !!tv.app && tv.app !== tuner && !/launcher|tvhome/i.test(tv.app) && (tab !== 'youtube' || tv.app === YOUTUBE);
  box.hidden = !shown;
  if (!shown) return;
  loadPlaying();
  const mine = state.apps.find(a => a.pkg === tv.app);
  const now = playing.pkg === tv.app ? playing : {};
  const name = mine ? mine.name : now.name || 'Appli';
  const last = state.channels.find(c => c.number === state.lastChannel);
  const status = { lecture: 'En lecture', pause: 'En pause', chargement: 'Chargement' }[now.state];
  refresh(box, [tv.app, name, mine && mine.image, now.title, now.state, screen, last && last.name], () => {
    const key = (name, label, sign) => bindKey(h('button', { class: 'round', 'data-key': name, 'aria-label': label }, icon(sign)));
    return [
      h('div', { class: 'nowHead' }, appLogo(mine || { name, image: '' }),
        h('span', {}, h('b', {}, now.title || name), h('small', {}, now.title ? [name, status].filter(Boolean).join(', ') : 'À l’écran')),
        now.state === 'lecture' && equalizer()),
      h('div', { class: 'nowKeys' }, key('REWIND', 'Reculer', 'rew'), key('PLAY_PAUSE', 'Lecture ou pause', 'play'), key('FORWARD', 'Avancer', 'fwd'),
        h('button', { class: 'key', onclick: e => { pop(e.currentTarget); act('liveTv'); } }, last ? 'Revenir à ' + last.name : 'Revenir à la télé')),
    ];
  });
}
setInterval(() => { if (state && ['apps', 'youtube'].includes(tab) && !setup && !document.hidden) renderAppNow(); }, 10000);

// ---- Films et séries : affiches et résumés sur le téléphone, lecture sur la TV
const FILM_GENRES = { action: 'Action', comedie: 'Comédie', thriller: 'Thriller', sf: 'Science-fiction', drame: 'Drame', famille: 'Famille', animation: 'Animation', documentaire: 'Documentaire', romance: 'Romance', horreur: 'Horreur' };
const ROWS = { you: 'Pour toi', best: 'Les mieux notés', rent: 'À louer en ce moment' };
let filmPick = { service: '', kind: '', genre: '', rent: false };
let filmQuery = '';
let filmPages = {}; // par choix : { at, rows, tuned, kept } pour l'accueil, { items, page, end } pour une liste
let filmTurn = 0;
const filmHome = () => !filmQuery && !filmPick.service && !filmPick.genre && !filmPick.rent;
const filmKeyOf = () => (filmQuery ? 'q:' + filmQuery : JSON.stringify(filmPick));
const vote = f => f.vote > 0 && h('em', { class: 'vote', 'aria-label': 'Note des spectateurs : ' + String(f.vote).replace('.', ',') + ' sur 10' }, String(f.vote.toFixed(1)).replace('.', ','));

function filmCard(f) {
  return h('button', { class: 'film', onclick: () => filmSheet(f), 'aria-label': f.title }, h('i', {}, photo(f.poster), !f.poster && h('b', {}, f.title), vote(f)),
    h('span', {}, f.title), h('small', {}, [f.service, f.year].filter(Boolean).join(', ') || (f.kind === 'tv' ? 'Série' : 'Film')));
}
/** Grande carte de « Pour toi », avec le début du résumé. */
function ideaCard(f) {
  return h('button', { class: 'card idea', onclick: () => filmSheet(f) }, photo(f.cover || f.poster), vote(f),
    h('div', {}, h('small', { class: 'why' }, f.because ? 'Parce que tu as aimé ' + f.because : f.service || (f.kind === 'tv' ? 'Série' : 'Film')), h('b', {}, f.title), h('p', {}, f.summary)));
}
function pickFilms(change) {
  filmPick = { ...filmPick, ...change };
  filmQuery = '';
  $('filmInput').value = '';
  mainOf('films').scrollTop = 0;
}
/** Le bouton Retour du téléphone défait d'abord la recherche ou le filtre. */
function filmsBack() {
  if (filmHome() && !filmPick.kind) return false;
  pickFilms({ service: '', kind: '', genre: '', rent: false });
  renderFilms();
  return true;
}
function filmKey() {
  const input = h('input', { class: 'calm', type: 'password', autocomplete: 'off', autocapitalize: 'off', spellcheck: false, placeholder: state.cinema.hasKey ? 'Clé enregistrée' : 'Colle ta clé ici', 'aria-label': 'Clé TMDB' });
  const button = h('button', { class: 'wide main' }, 'Enregistrer la clé');
  return h('form', { class: 'field', onsubmit: async e => {
    e.preventDefault();
    if (!input.value.trim()) return;
    button.disabled = true;
    const { ok } = await act('cinemaKey', { key: input.value }, true);
    button.disabled = false;
    if (ok) { filmPages = {}; toast('Clé enregistrée.'); renderFilms(); }
  } }, h('span', {}, 'Clé TMDB'), input, button, h('button', { type: 'button', class: 'wide', onclick: () => platform('browse', { page: 'tmdb' }).catch(e => toast(e.message, true)) }, 'Voir ma clé sur le site de TMDB'));
}
async function setService(key, on) {
  const keys = state.cinema.services.filter(s => (s.key === key ? on : s.on)).map(s => s.key);
  if ((await act('cinemaServices', { keys }, true)).ok) filmPages = {};
}
/** Un film noté ou gardé sur la TV : les idées et la liste changent ici aussi. */
listeners.marks = () => { filmPages = {}; if (tab === 'films') renderFilms(); if (tab === 'apps') loadLater(); };
$('filmServices').onclick = () => sheet(h('h2', {}, 'Mes abonnements'), h('p', { class: 'hint' }, 'Le menu Films te montre d’abord ce qui y est inclus.'),
  ...state.cinema.services.map(s => toggle(s.name, s.on, on => setService(s.key, on))), h('button', { class: 'wide main', onclick: () => { closeSheet(); renderFilms(); } }, 'C’est bon'));

function renderFilms() {
  const { hasKey, services } = state.cinema;
  $('filmForm').hidden = $('filmFilters').hidden = $('filmServices').hidden = $('filmCredit').hidden = !hasKey;
  if (!hasKey) {
    return refresh($('filmBody'), 'cle', () => [h('div', { class: 'group' },
      h('p', {}, 'Les affiches, les résumés et les plateformes viennent de TMDB. Il faut une clé gratuite, à coller ici une seule fois. Elle reste chiffrée sur ce téléphone.'), filmKey())]);
  }
  const mine = services.filter(s => s.on);
  refresh($('filmFilters'), [filmPick, mine, filmQuery], () => {
    const chip = (label, on, change) => h('button', { class: 'chip', 'aria-pressed': String(on), onclick: () => { pickFilms(change); renderFilms(); } }, label);
    return [
      h('div', { class: 'chips' }, chip('Tout', !filmPick.service && !filmPick.rent, { service: '', rent: false }),
        ...mine.map(s => chip(s.name, filmPick.service === s.key, { service: filmPick.service === s.key ? '' : s.key, rent: false })),
        chip('À louer', filmPick.rent, { service: '', rent: !filmPick.rent, kind: '' })),
      h('div', { class: 'chips second' }, !filmPick.rent && chip('Films', filmPick.kind === 'movie', { kind: filmPick.kind === 'movie' ? '' : 'movie' }), !filmPick.rent && chip('Séries', filmPick.kind === 'tv', { kind: filmPick.kind === 'tv' ? '' : 'tv' }),
        ...Object.entries(FILM_GENRES).map(([id, label]) => chip(label, filmPick.genre === id, { genre: filmPick.genre === id ? '' : id }))),
    ];
  });
  const page = filmPages[filmKeyOf()];
  if (!page || page.rows && Date.now() - page.at > 1800000 || page.error && Date.now() - page.at > 60000) loadFilms();
  drawFilms();
}
function drawFilms() {
  const page = filmPages[filmKeyOf()] || {};
  refresh($('filmBody'), [filmKeyOf(), page, filmHome() && myImages.map(imageKey)], () => {
    if (page.error) return [h('p', { class: 'code' }, page.error), h('button', { class: 'wide', onclick: () => { delete filmPages[filmKeyOf()]; renderFilms(); } }, 'Réessayer')];
    if (filmHome()) {
      if (!page.rows) return [h('h2', {}, 'Pour toi'), h('div', { class: 'cards' }, h('i', { class: 'card wait' }), h('i', { class: 'card wait' })), h('div', { class: 'cards films' }, ...[1, 2, 3].map(() => h('i', { class: 'film wait' })))];
      const row = (title, items, card, more) => [h('div', { class: 'rowHead' }, h('h2', {}, title), more && h('button', { class: 'link', onclick: () => { pickFilms(more); renderFilms(); } }, 'Tout voir')), h('div', { class: 'cards' + (card === filmCard ? ' films' : '') }, ...items.map(card))];
      return [tonightEntry(), ...page.rows.flatMap(({ key, items }, i) => {
        const service = state.cinema.services.find(s => s.key === key);
        const lines = row(service ? 'En ce moment sur ' + service.name : ROWS[key], items, key === 'you' ? ideaCard : filmCard, service ? { service: key } : key === 'rent' ? { rent: true, kind: '' } : null);
        if (key === 'you' && !page.tuned) lines.push(h('p', { class: 'hint tip' }, 'Touche le cœur sur les films que tu aimes : « Pour toi » s’adaptera à tes goûts.'));
        if (i === 0 && page.kept.length) lines.push(...row('Gardé pour après', page.kept, filmCard));
        return lines;
      }), ...imagesRow()];
    }
    if (!page.items) return [h('div', { class: 'filmGrid' }, ...[1, 2, 3, 4, 5, 6].map(() => h('i', { class: 'film wait' })))];
    if (!page.items.length) return [h('p', { class: 'hint' }, filmQuery ? 'Aucun titre pour « ' + filmQuery + ' ».' : 'Rien ne correspond à ce choix.')];
    const service = state.cinema.services.find(s => s.key === filmPick.service);
    const app = !filmQuery && service && state.apps.find(a => CATALOGUES[a.pkg] === service.key);
    return [filmPick.rent && !filmQuery && h('p', { class: 'hint tip' }, 'Zappette montre où louer. La location se valide toujours sur la TV, par toi.'),
      app && h('button', { class: 'wide openApp', onclick: () => launch(app) }, 'Ouvrir ' + service.name + ' sur la TV'),
      h('div', { class: 'filmGrid' }, ...page.items.map(filmCard)),
      !page.end && h('button', { class: 'wide', disabled: !!page.busy, onclick: () => loadFilms(true) }, page.busy ? 'Chargement…' : 'En voir plus')];
  });
}
async function loadFilms(more = false) {
  const key = filmKeyOf();
  const turn = ++filmTurn;
  const old = filmPages[key];
  if (more && old.busy || !more && loadFilms.key === key) return;
  loadFilms.key = key;
  if (more) { filmPages[key] = { ...old, busy: true }; drawFilms(); }
  let next;
  try {
    if (filmQuery) next = { items: await call('cinemaSearch', { query: filmQuery }), end: true };
    else if (filmHome()) next = { at: Date.now(), ...await call('cinemaHome', { kind: filmPick.kind }) };
    else {
      const page = more ? old.page + 1 : 1;
      const items = await call('cinemaList', { ...filmPick, page });
      const known = new Set(more ? old.items.map(f => f.kind + f.id) : []);
      next = { page, items: [...(more ? old.items : []), ...items.filter(f => !known.has(f.kind + f.id))], end: !items.length };
    }
  } catch (e) { next = more ? old : { at: Date.now(), error: e.message }; if (more) toast(e.message, true); }
  if (loadFilms.key === key) loadFilms.key = '';
  filmPages[key] = next;
  if (tab === 'films' && key === filmKeyOf()) drawFilms(turn);
}
function findFilms(query) {
  query = query.trim();
  if (!query) return;
  filmQuery = query;
  $('filmInput').value = query;
  $('filmInput').blur();
  mainOf('films').scrollTop = 0;
  renderFilms();
}
$('filmForm').onsubmit = e => { e.preventDefault(); findFilms($('filmInput').value); };
$('filmInput').oninput = () => { if (!$('filmInput').value && filmQuery) { filmQuery = ''; renderFilms(); } };
$('filmMic').onclick = async () => { try { const text = await platform('speech'); if (text) findFilms(text); } catch (e) { toast(e.message, true); } };

let filmOpen = 0;
/** Fiche d'un titre : le résumé connu s'affiche tout de suite, le reste arrive ensuite. */
async function filmSheet(brief) {
  const turn = ++filmOpen, name = 'film:' + brief.kind + brief.id;
  const cover = brief.cover || brief.poster ? sheetCover('Voir les images', 'Images', box => { const f = box.film; openAlbum({ photo: f.cover || f.poster, name: f.title, text: f.summary }, 'filmImages', { kind: f.kind, id: f.id }, { name: f.title, text: f.summary }, box); }) : null;
  sheetNext = name;
  drawFilm(brief, null, cover);
  let film;
  try { film = await call('film', { kind: brief.kind, id: brief.id }); } catch (e) { if (turn === filmOpen) toast(e.message, true); return; }
  if (turn === filmOpen && sheetName === name) drawFilm(film, film, cover);
}
/** Lance un titre sur la TV dans l'appli [o]. Sans l'accord de la TV, seule l'appli s'ouvre. */
async function watchOn(f, o, b) {
  if (!state.screen) {
    const app = state.apps.find(a => (CATALOGUES[a.pkg] || '') === (state.cinema.services.find(s => s.name === o.name) || {}).key);
    if (app) await launch(app);
    return toast((app ? o.name + ' s’ouvre. ' : '') + 'Pour lancer le titre directement, active « Lire la chaîne affichée sur la TV » dans Réglages > Changement de chaîne.', true);
  }
  b.disabled = true;
  b.textContent = 'La TV cherche le titre…';
  await act('watch', { title: f.title, provider: o.tv });
  b.disabled = false;
  b.textContent = 'Regarder sur ' + o.name;
}
function drawFilm(f, full, cover) {
  const mark = (what, name, label, on) => {
    const b = h('button', { class: 'mark', 'aria-pressed': String(on), onclick: async () => {
      const now = b.getAttribute('aria-pressed') !== 'true';
      if (!(await act('filmMark', { kind: f.kind, id: f.id, title: f.title, poster: f.poster, cover: f.cover, what, on: now })).ok) return;
      filmPages = {}; // les idées et la liste gardée changent
      if (now && (what === 'like' || what === 'no')) marks.querySelectorAll('[data-taste]').forEach(x => x.setAttribute('aria-pressed', 'false'));
      b.setAttribute('aria-pressed', String(now));
      full[what === 'keep' ? 'kept' : what === 'seen' ? 'seen' : 'taste'] = what === 'keep' || what === 'seen' ? now : now ? what : '';
      if (tab === 'films') renderFilms();
      if (tab === 'apps') loadLater();
    } }, icon(name), label);
    if (what === 'like' || what === 'no') b.dataset.taste = what;
    return b;
  };
  const marks = full && h('div', { class: 'marks' }, mark('like', 'heart', 'J’aime', f.taste === 'like'), mark('no', 'nope', 'Pas pour moi', f.taste === 'no'), mark('seen', 'seen', 'Déjà vu', f.seen), mark('keep', 'keep', 'Garder', f.kept));
  const mine = full ? f.offers.filter(o => o.mine) : [];
  const others = full ? f.offers.filter(o => !o.mine) : [];
  const labels = { in: 'Abonnement', rent: 'Location', buy: 'Achat' };
  if (cover) { cover.film = f; cover.swap(f.cover || f.poster); }
  (full ? fillSheet : sheet)(cover,
    h('div', { class: 'filmHead' }, h('h2', {}, f.title), vote(f)),
    h('p', { class: 'hint' }, [f.kind === 'tv' ? 'Série' : 'Film', f.year, f.length, f.genres].filter(Boolean).join(', ') + (f.by ? '. De ' + f.by + '.' : '')),
    ...mine.map((o, i) => h('button', { class: 'wide' + (i ? '' : ' main'), onclick: e => watchOn(f, o, e.currentTarget) }, 'Regarder sur ' + o.name)),
    full && f.trailer && h('div', { class: 'row two' }, h('button', { class: 'key', onclick: () => trailer(f.trailer) }, icon('go'), 'Bande-annonce'), h('button', { class: 'key', onclick: () => act('openLink', { url: 'https://www.youtube.com/watch?v=' + f.trailer }) }, icon('tv'), 'Sur la TV')),
    state.pilot && h('div', { class: 'row two' }, h('button', { class: 'key', onclick: () => pilot({ do: 'film', ...tvFilm(f) }) }, icon('tv'), 'Fiche sur la TV'), f.kind === 'tv' && h('button', { class: 'key', onclick: () => pilot({ do: 'follow', on: true, ...tvFilm(f) }) }, icon('bell'), 'Suivre sur la TV')),
    marks || h('div', { class: 'marks wait' }),
    h('p', { class: 'story' }, f.summary || 'Pas de résumé en français pour ce titre.'),
    others.length && h('h3', {}, mine.length ? 'Aussi disponible' : 'Où le trouver'),
    others.length && h('div', { class: 'offers' }, ...others.slice(0, 8).map(o => h('span', {}, photo(o.logo) && h('i', {}, photo(o.logo)), h('span', {}, o.name, h('small', {}, labels[o.how]))))),
    full && !f.offers.length && h('p', { class: 'hint' }, 'Aucune plateforme connue en France pour le moment.'),
    full && !mine.length && f.offers.length > 0 && h('button', { class: 'wide', onclick: () => act('searchTv', { app: 'google', query: f.title }) }, 'Voir la fiche sur la TV'),
    full && f.cast.length > 0 && h('h3', {}, 'Avec'),
    full && f.cast.length > 0 && h('div', { class: 'cards cast' }, ...f.cast.map(p => h('button', { onclick: () => personSheet(p) }, h('i', {}, photo(p.photo), !p.photo && initials(p.name)), h('b', {}, p.name), h('small', {}, p.role)))),
    full && f.more.length > 0 && h('h3', {}, 'Dans le même esprit'),
    full && f.more.length > 0 && h('div', { class: 'cards films' }, ...f.more.map(filmCard)));
  $('sheet').className = 'tall';
}
function trailer(id) {
  if (window.ZappetteNative) return platform('trailer', { id }).catch(e => toast(e.message, true));
  window.open('https://www.youtube.com/watch?v=' + id, '_blank', 'noopener');
}

// ---- YouTube sur le téléphone : on cherche ici, la vidéo se lit sur la TV
const YOUTUBE = 'com.google.android.youtube.tv';
/** L'appli elle-même : un raccourci ajouté vers une chaîne ou une vidéo garde son lien. */
const isYoutube = a => a.pkg === YOUTUBE && /^(|https:\/\/www\.youtube\.com\/?|vnd\.youtube.*)$/.test(a.link || '');
const videoOf = link => (/^https:\/\/www\.youtube\.com\/watch\?v=([\w-]{11})$/.exec(link || '') || [])[1];
const thumb = id => photo(`https://i.ytimg.com/vi/${id}/mqdefault.jpg`);
let kept = []; // gardé pour après, sur ce téléphone
let videos = { query: '', items: null, error: '' };
async function loadLater() {
  try { kept = await call('later'); } catch { return; }
  if (tab === 'apps') drawLater();
  if (tab === 'youtube') renderVideos();
}
function openKept(item) {
  return item.link ? act('openLink', { url: item.link }) : act('searchTv', { app: 'google', query: item.title });
}
function keptSheet(item) {
  const id = videoOf(item.link);
  sheet(id && h('div', { class: 'cover' }, thumb(id)), h('h2', {}, item.title), item.app && h('p', { class: 'hint' }, item.app),
    h('button', { class: 'wide main', onclick: () => { closeSheet(); openKept(item); } }, item.link ? 'Lancer sur la TV' : 'Chercher sur la TV'),
    h('button', { class: 'wide danger', onclick: async () => { if ((await act('laterRemove', { id: item.id }, true)).ok) { closeSheet(); loadLater(); } } }, 'Retirer de la liste'));
}
/** L'appli s'ouvre sur la TV, et son catalogue sur le téléphone. */
const CATALOGUES = { 'com.netflix.ninja': 'NETFLIX', 'com.disney.disneyplus': 'DISNEY', 'com.amazon.amazonvideo.livingroom': 'PRIME' };
function openApp(a) {
  const service = /^(|https:\/\/(www\.netflix\.com\/title|www\.disneyplus\.com|app\.primevideo\.com)\/?)$/.test(a.link || '') && CATALOGUES[a.pkg];
  launch(a);
  if (service && state.cinema.hasKey) { pickFilms({ service, rent: false, genre: '' }); show('films'); }
}
function renderLater() { drawLater(); loadLater(); }
function drawLater() {
  $('later').hidden = !kept.length;
  refresh($('later'), kept, () => [h('h2', {}, 'Gardé pour après'), h('div', { class: 'cards small' }, ...kept.map(item => {
    const id = videoOf(item.link);
    if (item.film) return h('button', { class: 'card', onclick: () => filmSheet(item.film) }, photo(item.film.cover || item.film.poster), h('div', {}, h('b', {}, item.title), h('small', {}, item.film.kind === 'tv' ? 'Série' : 'Film')));
    return h('button', { class: 'card', onclick: () => keptSheet(item) }, id && thumb(id), h('div', {}, h('b', {}, item.title), h('small', {}, item.app || 'Titre')));
  }))]);
}
function renderYoutube() { renderAppNow(); renderVideos(); }
function renderVideos() {
  refresh($('ytList'), [videos, kept, state.pilot], () => {
    const row = v => {
      const link = 'https://www.youtube.com/watch?v=' + v.id;
      const saved = kept.find(k => k.link === link);
      return h('div', { class: 'video' },
        h('button', { class: 'thumb', 'aria-label': 'Lire « ' + v.title + ' »', onclick: () => openVideo(v) }, thumb(v.id), v.length && h('em', {}, v.length)),
        h('button', { class: 'about', onclick: () => openVideo(v) }, h('b', {}, v.title), h('small', {}, v.channel)),
        state.pilot && h('button', { class: 'round keep', 'aria-label': 'Dans Zappette TV', onclick: () => tvVideo(v) }, icon('tv')),
        h('button', { class: 'round keep', 'aria-label': saved ? 'Ne plus garder' : 'Garder pour après', 'aria-pressed': String(!!saved), onclick: async () => {
          if ((await act(saved ? 'laterRemove' : 'laterAdd', saved ? { id: saved.id } : { title: v.title, app: 'YouTube', link })).ok) loadLater();
        } }, icon('keep')));
    };
    const mine = kept.map(k => ({ id: videoOf(k.link), title: k.title, channel: 'Gardé pour après' })).filter(v => v.id);
    if (videos.busy) return [h('div', { class: 'video wait' }), h('div', { class: 'video wait' }), h('div', { class: 'video wait' })];
    return [
      videos.error && h('p', { class: 'code' }, videos.error),
      videos.error && h('button', { class: 'wide', onclick: () => act('searchTv', { app: 'youtube', query: videos.query }) }, 'Chercher directement sur la TV'),
      ...(videos.items ? (videos.items.length ? videos.items.map(row) : [h('p', { class: 'hint' }, 'Aucune vidéo pour « ' + videos.query + ' ».')]) : []),
      ...(!videos.items && !videos.error ? (mine.length ? [h('h2', {}, 'Gardé pour après'), ...mine.map(row)] : [h('p', { class: 'hint' }, 'Cherche une vidéo : tu la vois ici et elle se lance sur la TV.')]) : []),
    ];
  });
}
let videoTurn = 0;
async function findVideos(query) {
  query = query.trim();
  if (!query) return;
  $('ytInput').value = query;
  $('ytInput').blur();
  const mine = ++videoTurn;
  videos = { query, busy: true };
  renderVideos();
  let next;
  try { next = { query, items: await call('videos', { query }) }; } catch (e) { next = { query, error: e.message }; }
  if (mine !== videoTurn) return;
  videos = next;
  renderVideos();
}
$('ytForm').onsubmit = e => { e.preventDefault(); findVideos($('ytInput').value); };
$('ytInput').oninput = () => { if (!$('ytInput').value) { videoTurn++; videos = { query: '', items: null, error: '' }; renderVideos(); } };
$('ytMic').onclick = async () => { try { const text = await platform('speech'); if (text) findVideos(text); } catch (e) { toast(e.message, true); } };
$('ytOpen').onclick = () => { const app = state.apps.find(isYoutube); if (app) launch(app); };

/** Logos des applis à choisir, chargés quand leur ligne approche de l'écran. */
const appLogos = new Map();
$('addApp').onclick = async () => {
  const list = h('div', { class: 'list' }, h('p', { class: 'hint' }, 'Lecture des applis…'));
  const note = h('p', { class: 'hint' });
  const allow = h('button', { class: 'wide', hidden: true, onclick: async () => {
    toast('Regarde la TV : coche « Toujours autoriser », puis appuie sur OK avec sa télécommande.');
    if ((await act('screen', { on: true }, true)).ok) $('addApp').click();
  } }, 'Voir les applis de ma TV');
  const current = state.tv.app && !state.apps.some(a => a.pkg === state.tv.app) && state.tv.app !== state.tuner;
  sheet(h('h2', {}, 'Ajouter une appli'), note, h('div', { class: 'pick' }, list), allow,
    current && h('button', { class: 'wide', onclick: () => edit('apps', { name: '', link: '', pkg: state.tv.app, image: '' }, true) }, 'Ajouter celle qui est à l’écran'));
  let found;
  try { found = await call('tvApps'); } catch (e) { return list.replaceChildren(h('p', { class: 'hint' }, e.message)); }
  note.textContent = found.installed ? 'Celles qui sont installées sur ta TV.' : 'Les plus courantes. Avec l’accord de la TV, Zappette peut montrer celles qui y sont vraiment.';
  allow.hidden = found.installed;
  list.replaceChildren(...found.items.map(f => {
    const has = state.apps.some(a => a.pkg === f.pkg);
    const logo = h('i', { class: 'logo letter' }, f.name[0]);
    if (!appLogos.has(f.pkg)) appLogos.set(f.pkg, officialLogo('apps', f).catch(() => { appLogos.delete(f.pkg); return ''; }));
    appLogos.get(f.pkg).then(src => { if (src) { logo.className = 'logo plated'; logo.replaceChildren(h('img', { src, alt: '' })); } });
    const row = h('button', { class: 'item' + (has ? ' has' : ''), onclick: async () => {
      if (state.apps.some(a => a.pkg === f.pkg)) return toast(f.name + ' est déjà dans ta liste.');
      row.disabled = true;
      const src = await appLogos.get(f.pkg);
      const image = src ? await call('saveImage', { data: src }).catch(() => '') : '';
      if ((await act('saveApps', { items: [...state.apps, { name: f.name, link: '', pkg: f.pkg, image }] }, true)).ok) { row.classList.add('has'); row.lastChild.textContent = 'Ajoutée'; }
      row.disabled = false;
    } }, logo, h('span', {}, f.name), h('em', {}, has ? 'Ajoutée' : '+'));
    return row;
  }));
};

// ---- Maison : lumières, interrupteurs et prises Smart Life
let homeAsked = 0, lightsAt = 0;
/** Réglages partis ou en attente, par lumière ou par pièce. Seul le plus récent compte : un curseur ne crée pas de file. */
const lightJobs = new Map();
let dragging = false;
const homeRooms = () => [...new Set(state.home.devices.map(d => d.room))].sort((a, b) => !a - !b || a.localeCompare(b, 'fr'));
/** Couleur de la lumière, pour teinter sa tuile. */
const glow = d => (d.coloured ? `hsl(${d.hue} ${Math.max(35, d.saturation)}% ${75 - d.saturation * .13}%)`
  : d.whites ? `color-mix(in srgb, #ffbe6b ${100 - d.warmth}%, #d3e6ff)` : '#ffd23f');
async function readHome(force) {
  if (!state.home.ready || !force && Date.now() - homeAsked < 15000) return;
  homeAsked = Date.now();
  const { ok, result } = await act('home', {}, true);
  if (ok && !lightJobs.size && lightsAt < homeAsked) { state.home = result; renderHome(); } // un réglage parti entre-temps rend cette réponse déjà vieille
}
// Un interrupteur au mur, la TV ou une autre appli changent aussi les lumières.
setInterval(() => { if (state && tab === 'home' && !setup && !dragging && !document.hidden) readHome(); }, 20000);
const lampIcon = d => icon(d.wall ? 'wall' : d.lamp || d.light ? 'bulb' : 'plug');
/** Ce que l'écran montre en attendant la lampe. */
function expected(d, change) {
  if (change.on === false) return { on: false, effect: '' };
  const mood = MOODS.find(m => m.key === change.mood);
  if (mood && mood.effect) return d.colours ? { on: true, effect: mood.key } : { on: true };
  const c = mood ? { bright: mood.bright, warmth: mood.warmth } : change;
  const next = { on: true, effect: '' };
  if ('bright' in c && d.dims) next.bright = c.bright;
  if ('hue' in c && d.colours) Object.assign(next, { hue: c.hue, saturation: c.saturation, coloured: true });
  if ('warmth' in c && d.whites) Object.assign(next, { warmth: c.warmth, coloured: false });
  return next;
}
/** [target] : { id } pour une lumière, { room } pour une pièce ('' pour toutes). */
const lightsOf = target => state.home.devices.filter(d => (target.id ? d.id === target.id : d.light && (!target.room || d.room === target.room)));
function overlay() {
  for (const job of lightJobs.values()) for (const d of lightsOf(job.target)) {
    Object.assign(d, expected(d, job.shown));
    // L'interrupteur entraîne ses ampoules ; allumer une ampoule lui rend le courant.
    if (d.feeds.length) for (const lamp of state.home.devices.filter(x => d.feeds.includes(x.id))) Object.assign(lamp, { cut: !d.on }, d.on ? {} : { on: false });
    else if (d.cut && d.on) { d.cut = false; d.waking = true; for (const w of state.home.devices) if (w.feeds.includes(d.id)) w.on = true; }
  }
}
/** Réunit deux réglages : un blanc remplace une couleur, une ambiance remplace tout. */
function join(a, b) {
  if (b.on === false || b.mood) return { ...b };
  const both = a.on === false || a.mood ? { ...b } : { ...a, ...b };
  if ('hue' in b) delete both.warmth;
  if ('warmth' in b) { delete both.hue; delete both.saturation; }
  return both;
}
async function setLight(target, change) {
  const key = target.id || 'pièce ' + target.room;
  let job = lightJobs.get(key);
  if (job) {
    job.next = join(job.next || {}, change);
    job.shown = join(job.shown, change);
    drawLights();
    return;
  }
  job = { target, next: change, shown: change };
  lightJobs.set(key, job); lightsAt = Date.now();
  drawLights();
  let failed = false;
  while (job.next && !failed) {
    const now = job.next;
    job.next = null;
    const { ok, result } = await act(target.id ? 'homeSet' : 'homeRoom', target.id ? { id: target.id, change: now } : { room: target.room, change: now }, true);
    if (ok && typeof result === 'string' && result) toast(result, true);
    failed = !ok;
    if (job.next) await new Promise(r => setTimeout(r, 90));
  }
  lightJobs.delete(key); lightsAt = Date.now();
  if (failed) homeAsked = 0;
  state = await call('state');
  render();
}
/** Les tuiles de lumière vivent dans Maison et dans les interfaces de l'IA. */
function drawLights() { if (tab === 'home') renderHome(); else if (tab === 'ai') refreshInterfaces(); }
function lightTile(d) {
  const dead = d.known && !d.via && !d.cut && !d.waking;
  const mood = MOODS.find(m => m.key === d.effect);
  const words = on => (d.cut && !on ? 'Courant coupé' : d.waking && on ? 'Démarre…' : dead ? 'Ne répond pas' : !d.known ? 'Lecture…' : !on ? (d.wall ? 'Éteint' : 'Éteinte') : mood ? mood.name : d.effect ? 'Ambiance de Claude' : d.dims ? d.bright + ' %' : d.wall ? 'Allumé' : 'Allumée');
  const small = h('small', {}, words(d.on));
  const tap = h('button', { class: 'lampTap', 'aria-pressed': String(d.on), onclick: () => { if (!tap.slid) setLight({ id: d.id }, { on: !d.on }); } }, lampIcon(d), h('span', {}, d.name, small));
  const tile = h('div', { class: 'lamp' + (d.wall ? ' wall' : '') + (d.on && !dead ? ' on' : '') + (dead ? ' dead' : '') + (d.on && d.effect ? ' fx-' + d.effect : ''), style: `--glow:${glow(d)};--level:${d.on ? (d.dims && !d.effect ? d.bright : 100) : 0}%` },
    tap, h('button', { class: 'round', 'aria-label': 'Régler ' + d.name, onclick: () => lightSheet({ id: d.id }) }, icon('more')));
  // Glisser sur la tuile règle l'intensité ; un simple appui allume ou éteint.
  if (d.dims && !dead) {
    let from = null, level = 0;
    tap.onpointerdown = e => { tap.slid = false; from = e.clientX; level = d.on ? d.bright : 0; };
    tap.onpointermove = e => {
      if (from === null || !tap.slid && Math.abs(e.clientX - from) < 12) return;
      if (!tap.slid) { tap.slid = dragging = true; tap.setPointerCapture(e.pointerId); from = e.clientX; tile.classList.add('on', 'sliding'); }
      const next = Math.min(100, Math.max(1, Math.round(level + (e.clientX - from) / tile.offsetWidth * 100)));
      if (next === tap.level) return;
      tap.level = next;
      tile.style.setProperty('--level', next + '%');
      small.textContent = next + ' %';
      if (d.via === 'wifi') setLight({ id: d.id }, { bright: next });
    };
    const end = () => {
      if (from === null) return;
      from = null;
      if (!tap.slid) return;
      dragging = false;
      if (tap.level) setLight({ id: d.id }, { bright: tap.level });
      setTimeout(() => { tap.slid = false; }, 60);
      drawLights();
    };
    tap.onpointerup = end;
    tap.onpointercancel = end;
  }
  return tile;
}
function renderHome() {
  if (dragging) return;
  overlay();
  const { home } = state;
  $('homeSettings').hidden = !home.ready;
  if (!home.ready) return refresh($('homeBody'), 'setup', homeSetup);
  readHome();
  refresh($('homeBody'), [home.devices, home.cinema, home.shared, home.follow, home.plans, state.mac.on, state.ai], () => [
    h('button', { class: 'cinema' + (home.cinema ? ' on' : ''), 'aria-pressed': String(!!home.cinema), onclick: async e => {
      const b = e.currentTarget;
      if (!home.cinema && homeRooms().filter(Boolean).length > 1) return cinemaSheet();
      b.classList.add('busy');
      await act('homeCinema', { on: !home.cinema });
      b.classList.remove('busy');
    } }, icon('film'), h('span', {}, 'Ambiance cinéma', h('small', {}, !home.cinema ? 'Baisse les lumières, les remonte pendant une pause'
      : (home.cinema.paused ? 'En pause, lumières remontées' : 'Active') + (home.cinema.room ? ', ' + home.cinema.room : '') + '. Touche pour finir'))),
    followCard(),
    aiCard(),
    ...homeRooms().map(room => {
      const all = home.devices.filter(d => d.room === room);
      const lights = all.filter(d => d.light);
      const on = lights.some(d => d.on);
      return h('div', { class: 'room' }, h('div', { class: 'head' }, h('h2', {}, room || (homeRooms().length > 1 ? 'Sans pièce' : 'Mes lumières')),
        (room || homeRooms().length === 1) && lights.length > 1 && h('span', { class: 'roomTools' },
          h('button', { class: 'link', onclick: () => setLight({ room }, { on: !on }) }, on ? 'Tout éteindre' : 'Tout allumer'),
          h('button', { class: 'round', 'aria-label': 'Régler ' + (room || 'toutes les lumières'), onclick: () => lightSheet({ room }) }, icon('sliders')))),
      h('div', { class: 'lamps' }, ...all.map(lightTile)));
    }),
    plansBlock(),
    !homeRooms().some(Boolean) && home.devices.length > 1 && h('p', { class: 'hint' }, 'Range tes lumières par pièce avec le bouton ⋯ : tu pourras dire « éteins le salon ».'),
    home.others > home.buttons && h('p', { class: 'hint' }, home.others - home.buttons + (home.others - home.buttons > 1 ? ' autres appareils Smart Life ne sont pas pris' : ' autre appareil Smart Life n’est pas pris') + ' en charge : Zappette ne pilote que les lumières, les interrupteurs et les prises.'),
    home.buttons > 0 && h('p', { class: 'hint' }, home.buttons + (home.buttons > 1 ? ' boutons sans fil restent' : ' bouton sans fil reste') + ' dans Smart Life : ' + (home.buttons > 1 ? 'ils envoient des ordres, mais n’en reçoivent pas.' : 'il envoie des ordres, mais n’en reçoit pas.')),
  ]);
}
/** Décrire une ambiance avec ses mots. Claude Code, sur le Mac, a besoin d'un accord avant de recevoir les clés des lampes. */
function aiCard() {
  const { home, mac } = state;
  if (!canTalk()) return null;
  if (mac.on && !home.shared) return h('div', { class: 'aiCard' }, h('b', {}, 'Piloter avec l’IA'),
    h('p', { class: 'hint' }, 'Décris une ambiance, Claude la compose. Pour cela, les clés de tes lumières sont copiées sur ton Mac, pas tes codes Tuya.'),
    h('button', { class: 'wide main', onclick: async e => { const b = e.currentTarget; b.disabled = true; await act('homeShare', { on: true }); b.disabled = false; } }, 'Piloter avec l’IA'));
  const input = h('input', { class: 'calm', placeholder: 'Plage au coucher du soleil…', 'aria-label': 'Décris une ambiance', maxLength: 300 });
  return h('form', { class: 'aiCard aiAsk', onsubmit: e => {
    e.preventDefault();
    const text = input.value.trim();
    if (!text) return input.focus();
    if (busy) return toast('Attends la fin de la réponse en cours.', true);
    input.value = '';
    show('ai');
    ask(/lumi|lamp|ampoul|ambiance|éclair/i.test(text) ? text : 'Règle mes lumières : ' + text);
  } }, icon('ai'), input, h('button', { class: 'round', 'aria-label': 'Demander à Claude' }, icon('send')));
}
const cinemaSheet = () => sheet(h('h2', {}, 'Ambiance cinéma'), h('p', { class: 'hint' }, 'Quelle pièce veux-tu tamiser ?'),
  ...homeRooms().filter(Boolean).concat('').map(room => h('button', { class: 'wide', onclick: () => { closeSheet(); act('homeCinema', { on: true, room }); } }, room || 'Toutes les lumières allumées')));
const TINTS = [['Rouge', 0, 100], ['Orange', 28, 100], ['Jaune', 52, 95], ['Vert', 125, 100], ['Turquoise', 175, 90], ['Bleu', 225, 100], ['Violet', 275, 95], ['Rose', 328, 70]];
/** Les mêmes noms que dans House.kt, qui porte les vrais réglages. */
const MOODS = [
  { key: 'normal', name: 'Normal', bright: 100, warmth: 45 }, { key: 'dim', name: 'Tamisée', bright: 20, warmth: 0 },
  { key: 'read', name: 'Lecture', bright: 85, warmth: 60 }, { key: 'night', name: 'Veilleuse', bright: 2, warmth: 0 },
  { key: 'disco', name: 'Boîte de nuit', effect: true }, { key: 'cycle', name: 'Couleurs alternées', effect: true },
  { key: 'sunset', name: 'Coucher de soleil', effect: true }, { key: 'ocean', name: 'Océan', effect: true },
];
const myTints = () => { try { return JSON.parse(localStorage.getItem('couleurs')) || []; } catch { return []; } };
/** Gros curseur qui suit le doigt. [live] reçoit chaque pas, [done] la valeur finale. */
function bigSlider(label, value, cls, shown, live, done) {
  const out = h('b', {}, shown(value));
  const input = h('input', { type: 'range', class: 'thick ' + cls, min: 1, max: 100, value, 'aria-label': label, style: `--v:${value}%` });
  let step = Math.round(value / 10);
  input.oninput = () => {
    out.textContent = shown(+input.value);
    input.style.setProperty('--v', input.value + '%');
    if (Math.round(input.value / 10) !== step) { step = Math.round(input.value / 10); buzz('tick'); }
    live(+input.value);
  };
  input.onchange = () => done(+input.value);
  const box = h('label', { class: 'lampSlide' }, h('span', {}, label, out), input);
  box.show = v => { input.value = v; input.style.setProperty('--v', v + '%'); out.textContent = shown(v); };
  return box;
}
function lightSheet(target) {
  const list = lightsOf(target);
  if (!list.length) return;
  const one = target.id ? list[0] : null;
  const can = key => list.some(d => d[key]);
  const first = list.find(d => d.on) || list[0];
  const s = { on: list.some(d => d.on), bright: first.bright || 50, warmth: first.warmth, hue: first.hue, saturation: first.saturation, coloured: first.coloured && can('colours'), effect: (list.find(d => d.effect) || {}).effect || '', speed: 50 };
  // Par internet, suivre le doigt épuiserait l'accès gratuit de Tuya : seule la valeur finale part.
  const quick = list.every(d => d.via === 'wifi' || !d.via);
  const send = change => { Object.assign(s, { on: true, effect: '' }, change); draw(); setLight(target, change); };
  const live = change => { Object.assign(s, { on: true, effect: '' }, change); draw(); if (quick) setLight(target, change); };

  const power = h('button', { class: 'round lampPower', 'aria-label': 'Allumer ou éteindre', onclick: () => { s.on = !s.on; if (!s.on) s.effect = ''; draw(); setLight(target, { on: s.on }); } }, icon('power'));
  const status = h('small', {});
  const bulb = h('i', { class: 'lampBulb' }, one ? lampIcon(one) : icon('bulb'));
  const bright = can('dims') && bigSlider('Intensité', s.bright, 'dim', v => v + ' %', v => live({ bright: v }), v => send({ bright: v }));
  const warmWord = v => (v < 20 ? 'Très chaud' : v < 40 ? 'Chaud' : v < 62 ? 'Neutre' : v < 82 ? 'Froid' : 'Très froid');
  const toWarmth = v => (v <= 1 ? 0 : v);
  const white = can('whites') && bigSlider('Teinte du blanc', Math.max(1, s.warmth), 'white', warmWord, v => live({ warmth: toWarmth(v), coloured: false }), v => send({ warmth: toWarmth(v), coloured: false }));

  const dot = h('i', {});
  const wheel = can('colours') && h('div', { class: 'wheel', role: 'img', 'aria-label': 'Roue des couleurs : glisse le doigt pour choisir' }, dot);
  const pick = (hue, saturation) => ({ hue, saturation, coloured: true });
  if (wheel) {
    const at = e => {
      const r = wheel.getBoundingClientRect();
      const x = e.clientX - r.x - r.width / 2, y = e.clientY - r.y - r.height / 2;
      return pick((Math.round(Math.atan2(y, x) * 180 / Math.PI) + 450) % 360, Math.min(100, Math.round(Math.hypot(x, y) / (r.width / 2) * 100)));
    };
    let down = false;
    wheel.onpointerdown = e => { down = true; wheel.setPointerCapture(e.pointerId); buzz('tick'); live(at(e)); };
    wheel.onpointermove = e => { if (down) live(at(e)); };
    wheel.onpointerup = e => { if (down) { down = false; send(at(e)); } };
    wheel.onpointercancel = () => { down = false; };
  }
  const tints = h('div', { class: 'tints' });
  const drawTints = () => tints.replaceChildren(
    ...TINTS.map(([name, hue, saturation]) => h('button', { style: `background:hsl(${hue} ${saturation}% 60%)`, 'aria-label': name, onclick: () => send(pick(hue, saturation)) })),
    ...myTints().map(([hue, saturation], i) => h('button', { style: `background:hsl(${hue} 100% ${100 - saturation / 2}%)`, 'aria-label': 'Ma couleur ' + (i + 1), onclick: () => send(pick(hue, saturation)) })),
    h('button', { class: 'addTint', 'aria-label': 'Garder cette couleur', onclick: () => {
      if (!s.coloured) return toast('Choisis d’abord une couleur sur la roue.', true);
      localStorage.setItem('couleurs', JSON.stringify([[s.hue, s.saturation], ...myTints().filter(([a, b]) => a !== s.hue || b !== s.saturation)].slice(0, 7)));
      drawTints();
      toast('Couleur gardée.');
    } }, icon('plus')));
  drawTints();

  let page = s.effect || !one || !s.on ? 'mood' : s.coloured ? 'colour' : can('whites') ? 'white' : 'mood';
  const pages = [can('dims') || can('colours') ? ['mood', 'Ambiances'] : null, can('whites') && ['white', 'Blanc'], can('colours') && ['colour', 'Couleur']].filter(Boolean);
  const bar = pages.length > 1 && h('div', { class: 'segments', role: 'tablist' }, ...pages.map(([key, name]) => h('button', { role: 'tab', 'data-page': key, onclick: () => { page = key; draw(); } }, name)));
  const moods = h('div', { class: 'moods' }, ...MOODS.filter(m => !m.effect || can('colours')).map(m => h('button', { class: 'mood mood-' + m.key, 'data-mood': m.key, onclick: () => {
    Object.assign(s, { on: true, effect: m.effect ? m.key : '' }, m.effect ? {} : { bright: m.bright, warmth: m.warmth, coloured: false });
    draw();
    setLight(target, m.effect ? { mood: m.key, speed: s.speed } : { mood: m.key });
  } }, m.name)));
  const speed = bigSlider('Vitesse', s.speed, 'dim', v => (v < 34 ? 'Lente' : v < 67 ? 'Moyenne' : 'Rapide'), () => {}, v => { s.speed = v; if (s.effect) setLight(target, { mood: s.effect, speed: v }); });
  const blocks = { mood: h('div', { class: 'lampPage' }, moods, speed, list.some(d => d.colours && !d.autonomous) && h('p', { class: 'hint' }, 'Garde Zappette ouverte pendant ces couleurs : cette lampe ne sait pas les enchaîner seule.')),
    white: white && h('div', { class: 'lampPage' }, white), colour: wheel && h('div', { class: 'lampPage' }, wheel, tints) };

  function draw() {
    const mood = MOODS.find(m => m.key === s.effect);
    power.classList.toggle('on', s.on);
    power.setAttribute('aria-pressed', String(s.on));
    bulb.style.setProperty('--glow', s.on ? glow({ ...first, ...s, whites: can('whites') }) : 'var(--touche)');
    bulb.className = 'lampBulb' + (s.on ? ' on' : '') + (mood ? ' fx-' + mood.key : '');
    status.textContent = !s.on ? (one && one.wall ? 'Éteint' : 'Éteinte') : mood ? mood.name : can('dims') ? s.bright + ' %' : one && one.wall ? 'Allumé' : 'Allumée';
    if (bright) bright.show(s.bright);
    if (white) white.show(Math.max(1, s.warmth));
    if (wheel) {
      const angle = (s.hue - 90) * Math.PI / 180;
      dot.style.left = 50 + Math.cos(angle) * s.saturation / 2 + '%';
      dot.style.top = 50 + Math.sin(angle) * s.saturation / 2 + '%';
      dot.style.background = `hsl(${s.hue} 100% ${100 - s.saturation / 2}%)`;
      dot.hidden = !s.coloured;
    }
    moods.childNodes.forEach(b => b.setAttribute('aria-pressed', String(s.on && b.dataset.mood === s.effect)));
    speed.hidden = !mood;
    if (bar) for (const b of bar.children) b.setAttribute('aria-selected', String(b.dataset.page === page));
    for (const [key, block] of Object.entries(blocks)) if (block) block.hidden = key !== page || !pages.some(p => p[0] === key);
  }
  sheet(h('div', { class: 'lampHead' }, bulb, h('h2', {}, one ? one.name : target.room || 'Toutes les lumières', status), power), bright, bar, ...Object.values(blocks), one && lampIdentity(one));
  draw();
}
/** Nom, pièce, et de quoi comprendre une lampe qui réagit mal. */
function lampIdentity(d) {
  const name = h('input', { class: 'calm', value: d.name, autocomplete: 'off', maxLength: 40 });
  const room = h('input', { class: 'calm', value: d.room, placeholder: 'Salon, chambre…', autocomplete: 'off', maxLength: 40, list: 'rooms' });
  let light = d.light;
  let feeds = d.feeds;
  // Un interrupteur : ses lampes, des ampoules connectées à garder sous tension, ou tout autre chose.
  const bulbs = state.home.devices.filter(x => x.lamp);
  let kind = feeds.length ? 'bulbs' : light ? 'lamps' : 'other';
  const chip = (label, on, tap) => h('button', { type: 'button', class: 'chip', 'aria-pressed': String(on), onclick: tap }, label);
  const wall = d.wall && h('div', { class: 'field', role: 'group', 'aria-label': 'Ce que commande l’interrupteur' });
  const drawWall = () => wall.replaceChildren(h('span', {}, 'Il commande'),
    h('div', { class: 'chips wrap' }, ...[['lamps', 'Des lampes simples'], bulbs.length > 0 && ['bulbs', 'Des ampoules connectées'], ['other', 'Autre chose']].filter(Boolean).map(([key, label]) => chip(label, key === kind, () => {
      kind = key;
      if (kind === 'bulbs' && !feeds.length) feeds = bulbs.filter(b => b.room && b.room === room.value.trim()).map(b => b.id);
      drawWall();
    }))),
    ...(kind !== 'bulbs' ? [] : [h('div', { class: 'chips wrap' }, ...bulbs.map(b => chip(b.name, feeds.includes(b.id), () => { feeds = feeds.includes(b.id) ? feeds.filter(f => f !== b.id) : [...feeds, b.id]; drawWall(); })))]),
    h('p', { class: 'hint' }, kind === 'bulbs' ? 'Choisis les ampoules qu’il alimente. Il reste allumé quand tu éteins la pièce, et se rallume tout seul quand tu allumes l’une d’elles.'
      : kind === 'lamps' ? 'Il suit la pièce et les ambiances, comme une lampe.' : 'Il ne bouge que si tu le touches ou le nommes.'));
  if (wall) drawWall();
  return h('details', { class: 'lampMore', open: !!d.wall }, h('summary', {}, d.wall ? 'Réglages de l’interrupteur' : 'Nom et pièce'),
    h('form', { class: 'field', style: 'gap:14px', onsubmit: async e => {
      e.preventDefault();
      if (wall && kind === 'bulbs' && !feeds.length) return toast('Choisis au moins une ampoule.', true);
      if (wall) light = kind !== 'other';
      if ((await act('homeName', { id: d.id, name: name.value, room: room.value, light, feeds: wall && kind === 'bulbs' ? feeds : [] }, true)).ok) closeSheet();
    } }, h('label', { class: 'field' }, 'Nom', name), h('label', { class: 'field' }, 'Pièce', room), h('datalist', { id: 'rooms' }, ...homeRooms().filter(Boolean).map(r => h('option', { value: r }))),
    wall || toggle('C’est une lumière', light, on => { light = on; }), h('button', { class: 'wide main' }, 'Enregistrer'),
    h('p', { class: 'hint codes' }, `Liaison : ${d.via === 'wifi' ? 'Wi-Fi' : d.via === 'cloud' ? 'internet' : 'aucune'}. Fonctions annoncées : ${d.codes}`)));
}
/** Première liaison, à faire une seule fois. */
function homeSetup() {
  const field = (placeholder, type) => h('input', { class: 'calm', type, placeholder, autocomplete: 'off', autocapitalize: 'off', spellcheck: false });
  const id = field('Access ID', 'text');
  const secret = field('Access Secret', 'password');
  const button = h('button', { class: 'wide main' }, 'Trouver mes lumières');
  const step = (n, title, ...text) => h('li', {}, h('b', {}, String(n)), h('div', {}, h('strong', {}, title), ...text.map(t => h('p', {}, t))));
  return [h('p', { class: 'hint' }, 'Pilote tes lumières, tes interrupteurs et tes prises Smart Life ou Tuya. La liaison demande une dizaine de minutes, une seule fois.'),
    h('ol', { class: 'steps' },
      step(1, 'Crée un projet Tuya', 'Sur platform.tuya.com, crée un compte gratuit, puis Cloud > Create Cloud Project. Choisis « Smart Home » et « Central Europe Data Center ».', 'Accepte les services proposés, dont « IoT Core ».'),
      step(2, 'Relie ton appli Smart Life', 'Dans le projet : Devices > Link App Account > Add App Account. Un QR code s’affiche.', 'Dans Smart Life, onglet Moi, touche l’icône de scan en haut et vise ce code. Un ordinateur aide : le code doit être sur un autre écran que ton téléphone.'),
      step(3, 'Recopie les deux codes', 'Ils sont dans l’onglet Overview du projet. Zappette les garde chiffrés sur ce téléphone.')),
    h('button', { class: 'wide', onclick: () => platform('browse', { page: 'tuya' }).catch(e => toast(e.message, true)) }, 'Ouvrir platform.tuya.com'),
    h('form', { class: 'field homeForm', onsubmit: async e => {
      e.preventDefault();
      if (!id.value.trim() || !secret.value.trim()) return toast('Colle les deux codes.', true);
      button.disabled = true;
      button.textContent = 'Recherche…';
      const { ok } = await act('homeLink', { id: id.value, secret: secret.value });
      button.disabled = false;
      button.textContent = 'Trouver mes lumières';
      if (ok) { homeAsked = 0; id.value = secret.value = ''; }
    } }, id, secret, button)];
}
$('homeSettings').onclick = () => {
  const { home, mac } = state;
  sheet(h('h2', {}, 'Réglages de la maison'),
    h('p', { class: 'hint' }, 'Après l’ajout ou la réinitialisation d’un appareil dans Smart Life, relis la liste. Si l’accès Tuya a expiré, prolonge-le d’abord sur platform.tuya.com, c’est gratuit.'),
    h('button', { class: 'wide main', onclick: async e => { const b = e.currentTarget; b.disabled = true; if ((await act('homeReload')).ok) { homeAsked = 0; closeSheet(); readHome(true); } b.disabled = false; } }, 'Relire mes appareils'),
    h('button', { class: 'wide', onclick: () => platform('browse', { page: 'tuya' }).catch(e => toast(e.message, true)) }, 'Ouvrir platform.tuya.com'),
    mac.paired && toggle('Piloter avec l’IA, par Claude Code', home.shared, async (on, b) => { if (!(await act('homeShare', { on })).ok) b.setAttribute('aria-checked', String(!on)); }),
    mac.paired && h('p', { class: 'hint' }, 'Les clés de tes lumières sont alors copiées sur ton Mac, pas les codes Tuya. Les ordres simples, comme « éteins le salon », marchent sans cela.'),
    h('button', { class: 'wide danger', onclick: async () => { if ((await act('homeForget', {}, true)).ok) { closeSheet(); toast('Lumières oubliées.'); } } }, 'Oublier mes lumières'));
};

function renderScenarios() {
  const e = editState('scenarios', $('scenarioList'));
  refresh($('scenarioList'), [state.scenarios, e], () => state.scenarios.map(s => h('div', { class: 'item split' },
    h('button', { onclick: async b => {
      if (e) return scenarioSheet(s);
      const item = b.currentTarget.parentElement;
      item.classList.add('busy');
      await act('scenario', { name: s.name });
      item.classList.remove('busy');
    } }, icon(e ? 'gear' : 'go'), h('span', {}, s.name, h('small', {}, stepsOf(s.steps).map(stepLabel).join(', ')))),
    !e && h('button', { class: 'round', 'aria-label': 'Programmer ' + s.name, onclick: () => planSheet(s) }, icon('clock')))));
}
const stepsOf = text => text.split(/\s*[,;]\s*/).filter(Boolean);
/** Une chaîne notée par son numéro se lit par son nom. */
function stepLabel(step) {
  const m = /^mets la chaîne (\d+)$/i.exec(step);
  const channel = m && state.channels.find(c => c.number === +m[1]);
  const text = channel ? 'mets ' + channel.name : step;
  return text[0].toUpperCase() + text.slice(1);
}
function planSheet(scenario) {
  const time = h('input', { type: 'time', 'aria-label': 'Heure' });
  sheet(h('h2', {}, 'Programmer « ' + scenario.name + ' »'), h('p', { class: 'hint' }, 'Une seule fois, à la prochaine heure choisie. Le téléphone doit être chez toi à ce moment-là.'),
    h('div', { class: 'inline' }, time, h('button', { class: 'key', onclick: async () => {
      if (!time.value) return toast('Choisis d’abord une heure.', true);
      const [hour, minute] = time.value.split(':').map(Number);
      const date = new Date();
      date.setHours(hour, minute, 0, 0);
      if (date <= new Date()) date.setDate(date.getDate() + 1);
      if ((await act('timer', { at: date.getTime(), command: scenario.name })).ok) closeSheet();
    } }, 'Programmer')));
}
/** Construit un scénario étape par étape. Chaque étape est un ordre en français, que l'on peut aussi écrire. */
function scenarioSheet(scenario) {
  const steps = scenario ? stepsOf(scenario.steps) : [];
  const name = h('input', { value: scenario ? scenario.name : '', placeholder: 'Soirée film', autocomplete: 'off' });
  const list = h('div', { class: 'list' });
  const adder = h('div', { class: 'field' });
  const add = step => { steps.push(step); adder.replaceChildren(); draw(); };
  const choose = (label, options) => {
    const select = h('select', { 'aria-label': label }, ...options.map(([value, text]) => h('option', { value }, text)));
    adder.replaceChildren(h('div', { class: 'inline' }, select, h('button', { type: 'button', class: 'key', onclick: () => add(select.value) }, 'Ajouter')));
  };
  // « mets Arte » ouvrirait l'appli Arte si elle est dans la liste : le numéro lève le doute.
  const channelStep = c => (state.apps.concat(state.stations).some(x => plain(x.name) === plain(c.name)) || /[,;]|\bet\b|\bpuis\b/i.test(c.name) ? 'mets la chaîne ' + c.number : 'mets ' + c.name);
  const kinds = [
    ['Chaîne', () => choose('Chaîne', state.channels.map(c => [channelStep(c), c.name]))],
    ['Appli', () => choose('Appli', state.apps.map(a => ['lance ' + a.name, a.name]))],
    ['Radio', () => choose('Radio', state.stations.map(s => ['écoute la radio ' + s.name, s.name]))],
    ['Volume', () => choose('Volume', [5, 10, 15, 20, 25, 30, 35, 40, 50].map(v => ['volume à ' + v, v + ' %']))],
    ['Éteindre', () => choose('Éteindre', [['éteins', 'Tout de suite'], ...[15, 30, 45, 60, 90, 120].map(m => [`éteins dans ${m} minutes`, 'Dans ' + left(Date.now() + m * 60000 - 1000)])])],
    ['Allumer', () => add('allume la TV')],
    state.home.ready && ['Lumières', () => choose('Lumières', [['mode cinéma', 'Mode cinéma'], ['ambiance normale', 'Ambiance normale'], ['ambiance tamisée', 'Ambiance tamisée'], ['ambiance boîte de nuit', 'Ambiance boîte de nuit'], ['alterne les couleurs', 'Couleurs alternées'], ['fin du mode cinéma', 'Fin du mode cinéma'],
      ...['la lumière', ...homeRooms().filter(Boolean).filter(r => !/[,;]|\bet\b|\bpuis\b/i.test(r)).map(r => 'la lumière de ' + r)].flatMap(w => [['allume ' + w, 'Allumer ' + w], ['tamise ' + w, 'Tamiser ' + w], ['éteins ' + w, 'Éteindre ' + w]])])],
    ['Attendre', () => choose('Attendre', [3, 5, 10, 20, 30, 60].map(n => [`attends ${n} secondes`, n + ' secondes']))],
    ['Écrire', () => {
      const input = h('input', { placeholder: 'Par exemple : coupe le son', autocomplete: 'off', autocapitalize: 'off' });
      adder.replaceChildren(h('div', { class: 'inline' }, input, h('button', { type: 'button', class: 'key', onclick: () => { stepsOf(input.value).forEach(s => steps.push(s)); adder.replaceChildren(); draw(); } }, 'Ajouter')));
      input.focus();
    }],
  ].filter(Boolean);
  const draw = () => list.replaceChildren(...(steps.length ? steps.map((step, i) => h('div', { class: 'item split' }, h('span', {}, stepLabel(step)),
    i > 0 && h('button', { type: 'button', class: 'round', 'aria-label': 'Monter', onclick: () => { steps.splice(i - 1, 0, ...steps.splice(i, 1)); draw(); } }, icon('up')),
    h('button', { type: 'button', class: 'round', 'aria-label': 'Retirer', onclick: () => { steps.splice(i, 1); draw(); } }, icon('minus'))))
    : [h('p', { class: 'hint' }, 'Aucune étape pour l’instant.')]));
  draw();
  const others = state.scenarios.filter(s => s !== scenario);
  const at = scenario ? state.scenarios.indexOf(scenario) : others.length;
  sheet(h('form', { class: 'field', style: 'gap:14px', onsubmit: async e => {
    e.preventDefault();
    if (!name.value.trim() || !steps.length) return toast(name.value.trim() ? 'Ajoute au moins une étape.' : 'Donne un nom au scénario.', true);
    const next = { name: name.value.trim(), steps: steps.join(', ') };
    if ((await act('saveScenarios', { items: [...others.slice(0, at), next, ...others.slice(at)] }, true)).ok) closeSheet();
  } }, h('h2', {}, scenario ? 'Modifier le scénario' : 'Créer un scénario'), h('label', { class: 'field' }, 'Nom', name), list,
  h('p', { class: 'hint' }, 'Ajouter une étape'), h('div', { class: 'row four kinds' }, ...kinds.map(([label, onclick]) => h('button', { type: 'button', class: 'key', onclick }, label))), adder,
  h('button', { class: 'wide main' }, 'Enregistrer'),
  scenario && h('button', { type: 'button', class: 'wide danger', onclick: async () => { if ((await act('saveScenarios', { items: others }, true)).ok) closeSheet(); } }, 'Supprimer')));
}
$('addScenario').onclick = () => scenarioSheet(null);
$('addStation').onclick = () => edit('stations', { name: '', url: '', image: '', favorite: false }, true);

// ---- Recherche unique : tes chaînes, applis et radios, le programme TV, puis la TV elle-même
let lastSearch = null; // la dernière recherche se rouvre comme on l'a laissée
$('searchButton').onclick = () => {
  if (lastSearch && Date.now() - lastSearch.at < 6e5) { sheetNext = 'search'; sheet(...lastSearch.nodes); $('sheet').scrollTop = lastSearch.top; return lastSearch.input.select(); }
  const results = h('div', { class: 'results' });
  let timer;
  let turn = 0;
  const go = app => { const q = input.value.trim(); if (!q) return toast('Écris d’abord un titre.', true); act('searchTv', { app, query: q }); };
  const row = (logo, title, detail, onclick) => h('button', { class: 'item', onclick }, logo, h('span', {}, title, detail && h('small', {}, detail)));
  let films = [];
  const draw = (shows, message) => {
    const wanted = plain(input.value);
    if (lastSearch) lastSearch.at = wanted ? Date.now() : 0;
    const match = list => (wanted ? list.filter(x => plain(x.name).includes(wanted)) : []);
    const own = [
      ...match(state.channels).slice(0, 4).map(c => row(channelLogo(c), c.name, 'Chaîne ' + c.number, () => { closeSheet(); tune(c); })),
      ...match(state.apps).slice(0, 3).map(a => row(plated(a), a.name, 'Appli', () => { closeSheet(); launch(a); })),
      ...match(state.stations).slice(0, 3).map(s => row(plated(s), s.name, 'Radio', () => { closeSheet(); act('radio', { name: s.name }); })),
    ];
    results.replaceChildren(
      ...(own.length ? [h('div', { class: 'list' }, ...own)] : []),
      ...(wanted.length > 1 && films.length ? [h('h3', {}, 'Films et séries'), h('div', { class: 'cards films' }, ...films.slice(0, 12).map(filmCard))] : []),
      ...(wanted.length > 1 ? [h('h3', {}, 'À la télé, jusqu’à demain soir'), shows && shows.length
        ? h('div', { class: 'list' }, ...shows.map(show => {
          const c = state.channels.find(x => x.number === show.number);
          return c && row(channelLogo(c), show.title, [show.start <= Date.now() ? 'En ce moment' : [show.day, show.from].filter(Boolean).join(', '), c.name].join(', '), () => showSheet(c, show));
        }).filter(Boolean))
        : h('p', { class: 'hint' + (shows || message ? '' : ' wait') }, message || (shows ? 'Rien à ce nom sur tes chaînes.' : 'Recherche dans le guide…'))] : []));
  };
  const input = h('input', { class: 'search', placeholder: 'Film, émission, chaîne, appli…', autocomplete: 'off', autocapitalize: 'off', enterKeyHint: 'search', 'aria-label': 'Rechercher', oninput: () => {
    clearTimeout(timer);
    const mine = ++turn;
    films = [];
    draw(null);
    if (plain(input.value).length < 2) return;
    timer = setTimeout(async () => {
      let last = [null];
      const redraw = () => { if (mine === turn) draw(...last); };
      if (state.cinema.hasKey) call('cinemaSearch', { query: input.value }).then(list => { if (mine === turn) { films = list; redraw(); } }, () => {});
      try { last = [await call('search', { query: input.value })]; } catch (e) { last = [[], e.message]; }
      redraw();
    }, 350);
  } });
  const nodes = [h('h2', {}, 'Rechercher'), input, results, h('h3', {}, 'Chercher sur la TV'), h('div', { class: 'row two' },
    state.screen && h('button', { class: 'key', onclick: () => go('oqee') }, 'Replays OQEE'), h('button', { class: 'key', onclick: () => go('youtube') }, 'YouTube'), h('button', { class: 'key', onclick: () => go('google') }, 'Films et séries'))];
  lastSearch = { nodes, input, at: 0, top: 0 };
  results.addEventListener('click', () => { lastSearch.at = Date.now(); lastSearch.top = $('sheet').scrollTop; }, true);
  sheetNext = 'search'; sheet(...nodes);
};

// ---- Assistant
let busy = false;
/** Claude répond librement, par le Mac ou par une clé API. */
const canTalk = () => state.mac.on || state.ai.hasKey;
function renderIntro() {
  const { ai, mac } = state;
  $('askVia').hidden = !mac.paired;
  $('newTalk').hidden = $('camButton').hidden = !canTalk();
  if (!canTalk()) attach('');
  document.querySelectorAll('[data-via]').forEach(b => b.setAttribute('aria-selected', String((b.dataset.via === 'mac') === mac.on)));
  $('askInput').placeholder = mac.on ? 'Pose une question à Claude Code' : 'Mets Arte et baisse le son';
  const chat = $('chat');
  const old = chat.querySelector('.intro');
  if (chat.children.length > (old ? 1 : 0)) return;
  const free = mac.on || ai.hasKey;
  const examples = mac.on ? ['Propose-moi un film sur mes abonnements', 'Mets Stranger Things sur Netflix', 'Mets Arte et baisse le son']
    : free ? ['Qu’est-ce qui vaut le coup ce soir ?', 'Mets les infos, pas trop fort', 'Enregistre le film de France 2 ce soir']
    : ['Qu’est-ce qu’il y a ce soir ?', 'Mets Arte et baisse le son', 'Éteins dans 30 minutes'];
  chat.replaceChildren(h('div', { class: 'intro' },
    h('p', {}, mac.on ? 'Claude Code te répond depuis ' + mac.name + '. Il cherche sur le web et pilote la TV.'
      : free ? 'Demande ce que tu veux, Claude s’occupe des touches.'
      : 'Les ordres simples marchent tout de suite. Pour parler librement avec Claude, associe ton Mac ou ajoute une clé API dans les réglages.'),
    ...examples.map(t => h('button', { class: 'try', onclick: () => ask(t) }, t))));
}
async function newTalk() {
  if (busy) return toast('Attends la fin de la réponse en cours.', true);
  if (!(await act('askReset', {}, true)).ok) return;
  $('chat').replaceChildren();
  lastTalk = null;
  surfaces.clear();
  gxTrouble = '';
  renderIntro();
}
$('newTalk').onclick = newTalk;
document.querySelectorAll('[data-via]').forEach(b => {
  b.onclick = async () => {
    if ((b.dataset.via === 'mac') === state.mac.on) return;
    if (busy) return toast('Attends la fin de la réponse en cours.', true);
    if ((await act('askVia', { mac: b.dataset.via === 'mac' }, true)).ok) newTalk();
  };
});
function say(cls, text) {
  const chat = $('chat');
  const intro = chat.querySelector('.intro');
  if (intro) intro.remove();
  const el = h('div', { class: cls }, text);
  chat.append(el);
  $('chat').scrollTop = $('chat').scrollHeight;
  return el;
}
listeners.notice = n => toast(n.text);
/** Chercher ou lire n'est pas agir sur la TV : sa réponse doit quand même s'y montrer. */
const LOOKING = /^(?:Recherche : |Lecture de |Terminal : |Modification de )/;
listeners.action = a => {
  if (!LOOKING.test(a.text)) acted = true;
  say('did', a.text);
  beamStep(a.text);
  const wait = thinking();
  if (wait) { $('chat').append(wait); $('chat').scrollTop = $('chat').scrollHeight; } // sans cela, l'attente passerait sous le bord de l'écran
};
/** L'attente de la réponse en cours. Les fiches d'une réponse plus ancienne ont aussi des « .wait » : elles ne comptent pas. */
const thinking = () => $('chat').querySelector(':scope > .it.wait');
/** Photo de la TV jointe à la prochaine demande : Netflix cache son écran à toutes les applis, pas à l'appareil photo. */
let snap = '';
function attach(src) {
  snap = src;
  sendKind();
  $('askPhoto').hidden = !src;
  if (src) $('askPhoto').firstChild.src = src;
}
$('askPhoto').querySelector('button').onclick = () => attach('');
/** Au plus 1568 px : de quoi lire les titres, sans alourdir l'envoi. */
async function reduce(src) {
  const img = new Image();
  await new Promise((ok, no) => { img.onload = ok; img.onerror = () => no(new Error('Ce fichier n’est pas une image lisible.')); img.src = src; });
  const scale = Math.min(1, 1568 / Math.max(img.naturalWidth, img.naturalHeight));
  const canvas = h('canvas', { width: Math.round(img.naturalWidth * scale), height: Math.round(img.naturalHeight * scale) });
  const paint = canvas.getContext('2d');
  paint.fillStyle = '#000';
  paint.fillRect(0, 0, canvas.width, canvas.height);
  paint.drawImage(img, 0, 0, canvas.width, canvas.height);
  return canvas.toDataURL('image/jpeg', .8);
}
const camFile = h('input', { type: 'file', accept: 'image/*', onchange: async () => {
  const [chosen] = camFile.files;
  camFile.value = '';
  if (!chosen) return;
  const url = URL.createObjectURL(chosen);
  try { attach(await reduce(url)); } catch (e) { toast(e.message, true); }
  URL.revokeObjectURL(url);
} });
async function snapshot(action) {
  if (!window.ZappetteNative) return camFile.click();
  try {
    const src = await platform(action);
    if (src) attach(action === 'image' ? await reduce(src) : src);
  } catch (e) { toast(e.message, true); }
}
$('camButton').onclick = () => snapshot('camera');
hold($('camButton'), () => snapshot('image')); // une photo déjà prise

/** [voice] demande une réponse courte, à dire à voix haute. [note] : ce qu'un bouton d'interface ajoute pour l'IA. Rend la réponse, ou l'erreur. */
/** Dernière question et sa réponse, pour les montrer sur la TV sans les reposer. */
let lastTalk = null, acted = false;
async function ask(text, voice = false, note = '') {
  text = text.trim();
  const photo = snap;
  let said = '';
  acted = false;
  if (busy || !text && !photo) return said;
  busy = true;
  attach('');
  const mine = say('me', text);
  if (photo) mine.prepend(h('img', { src: photo, alt: 'Photo de la TV' }));
  const wait = say('it wait', '');
  wait.setAttribute('role', 'status');
  wait.append(h('span', { class: 'dots', 'aria-hidden': 'true' }, h('i'), h('i'), h('i')), canTalk() ? 'Claude réfléchit…' : 'Un instant…');
  $('chat').scrollTop = $('chat').scrollHeight;
  beamAsk(text || 'Une photo de la TV');
  try {
    if (gxTrouble && !note && text.length < 3000) note = `\n\n[Erreur A2UI : ${gxTrouble}]`;
    gxTrouble = '';
    const { answer, ui, uiError } = await call('ask', { text, ...(photo && { photo }), ...(voice && { voice }), ...(note && { note }) });
    said = answer;
    if (answer) lastTalk = { q: text || 'Une photo de la TV', a: answer };
    wait.remove();
    lastAnswer = answer || !ui ? say('it', tidy(answer) || answer || 'Je n’ai pas réussi à composer cette interface. Redemande-la.') : mine;
    busy = false; // sinon les images attendraient la prochaine question
    let kinds = new Set();
    if (ui) kinds = showInterface(ui, el => under(h('div', { class: 'gxPlace' }, el)));
    if (uiError) gxTrouble = JSON.stringify({ version: '1.0', error: { code: 'VALIDATION_FAILED', surfaceId: '', path: '/', message: uiError } });
    if (answer) quoted(answer, text, kinds);
    beamAnswer(acted, answer);
  } catch (e) {
    wait.remove();
    say('it bad', e.message);
    beamFail(e.message);
    said = e.message;
  }
  busy = false;
  return said;
}
/** Sous une réponse, en images et à toucher : émissions du moment et du soir, films et séries, vidéos YouTube. */
async function quoted(answer, question = '', kinds = new Set()) {
  const films = kinds.has('Films') || kinds.has('Gallery') ? { found: [] } : citedFilms(answer);
  const shown = await quotedShows(answer);
  if (!kinds.has('Videos')) quotedVideos(answer);
  const { found, note } = await films;
  let most = found.length;
  if (ABOUT_PEOPLE.test(question) && !kinds.has('People') && !kinds.has('Pictures') && !kinds.has('Gallery')) {
    const names = titlesIn(answer).filter(t => !/[\n(]/.test(t) && /\s/.test(t));
    const film = found[0] ? found[0].title + (found[0].year ? ' (' + found[0].year + ')' : '') : '';
    try {
      const { people } = await call('people', { film, names });
      const row = peopleRow(film ? people : people.filter(p => p.photo));
      if (row) { row.classList.add('quoted'); under(row); most = 1; } // un nom d'acteur peut aussi être un titre
    } catch { /* le texte suffit */ }
  }
  if (note) return under(note);
  // Un film qui passe ce soir a déjà sa carte.
  const fresh = found.slice(0, most).filter(f => !shown.includes(plain(f.title)));
  if (fresh.length) under(h('div', { class: 'cards quoted films' }, ...fresh.map(filmCard)));
}
/** Une question sur des acteurs montre leurs visages, même si l'IA n'a pas composé d'interface. */
const ABOUT_PEOPLE = /\b(?:act(?:eur|rice)s?|casting|distribution|com[ée]dien\w*)(?![\wà-ÿ])/i;
/** Une réponse suivante a pu s'afficher entre-temps : les images restent sous la leur. */
let lastAnswer = null;
function under(row) {
  const next = lastAnswer && lastAnswer.isConnected ? [...$('chat').children].slice([...$('chat').children].indexOf(lastAnswer) + 1).find(el => el.matches('.me')) : null;
  const wait = thinking();
  $('chat').insertBefore(row, next || wait);
  if (!next || wait) $('chat').scrollTop = $('chat').scrollHeight;
}
/** Titres d'une réponse, dans l'ordre : entre guillemets, en gras, suivis d'une année, ou en tête d'une ligne de liste. */
function titlesIn(answer) {
  const found = [];
  const add = (at, title, year) => { title = title.replace(/[*_]/g, '').trim(); if (title.length > 1 && title.length < 91) found.push([at, title + (year ? ' (' + year + ')' : '')]); };
  for (const m of answer.matchAll(/(?:«\s*([^«»\n]+?)\s*»|“([^“”\n]+)”|"([^"\n]+)"|\*{1,2}([^*\n]+?)\*{1,2})[\s,]*(?:\((?:[^()\n]*?\D)?(\d{4})\b[^()\n]*\))?/g)) {
    const inside = /^(.+?)\s*\((\d{4})\)$/.exec(m[1] || m[2] || m[3] || m[4]);
    add(m.index, inside ? inside[1] : m[1] || m[2] || m[3] || m[4], inside ? inside[2] : m[5]);
  }
  // « Je te conseille Dune (2021) » : le titre commence à l'une des majuscules, l'année dira laquelle.
  // Ce qui est entre guillemets est déjà pris.
  const rest = answer.replace(/«[^«»\n]+»|“[^“”\n]+”|"[^"\n]+"|\*{1,2}[^*\n]+\*{1,2}/g, all => '\n'.repeat(all.length));
  for (const m of rest.matchAll(/([^\n.!?;«»“”"*()]{2,90}?)[ \t]*\((\d{4})\)/g)) {
    const starts = [...m[1].matchAll(/(?<![\p{L}\p{N}’'-])[\p{Lu}\p{N}]/gu)].slice(-5);
    if (starts.length) found.push([m.index, starts.map(s => m[1].slice(s.index).trim() + ' (' + m[2] + ')').join('\n')]);
  }
  for (const m of answer.matchAll(/^[ \t]*(?:[-•–]|\d{1,2}[.)])[ \t]+([\p{Lu}\p{N}][^\n:–—(«»“”"*]{1,70}?)[ \t]*(?=[:–—]|,|\((?!\d{4}\))|$)/gmu)) add(m.index, m[1], '');
  return [...new Set(found.sort((a, b) => a[0] - b[0]).map(x => x[1]))].slice(0, 24);
}
async function citedFilms(answer) {
  const titles = titlesIn(answer.split('\n').filter(line => !/youtu\.?be/.test(line)).join('\n'));
  if (!titles.length) return { found: [] };
  if (!state.cinema.hasKey) {
    return { found: [], note: (titles.some(t => /\(\d{4}\)$/.test(t)) || /films?\b|s[ée]ries?\b|netflix|prime|disney/i.test(answer)) && h('button', { class: 'try', onclick: () => show('films') }, 'Ajoute ta clé TMDB dans Films pour voir les affiches ici') };
  }
  try { return { found: await call('cinemaFind', { titles }) }; } catch (e) { return { found: [], note: h('div', { class: 'did' }, 'Affiches indisponibles : ' + e.message) }; }
}
const YOUTUBE_LINK = /https?:\/\/(?:www\.|m\.)?(?:youtube\.com\/watch\?v=|youtu\.be\/)([\w-]{11})[^\s)\]]*/g;
function quotedVideos(answer) {
  const found = answer.split('\n').flatMap(line => [...line.matchAll(YOUTUBE_LINK)].map(m => ({ id: m[1], title: tidy(line).replace(/^[\s\-•–\d.)]+|[\s:–—\-(,]+$/g, '').slice(0, 90) }))).slice(0, 8);
  if (!found.length) return;
  under(h('div', { class: 'cards quoted' }, ...found.map(v => h('button', { class: 'card', 'aria-label': 'Lire : ' + (v.title || 'vidéo YouTube'), onclick: () => openVideo(v) }, thumb(v.id),
    h('div', {}, h('b', {}, v.title || 'Vidéo YouTube'), h('small', {}, 'YouTube'))))));
}
/** Le texte sans les adresses que montrent déjà les vignettes, ni les étoiles de mise en forme. */
const tidy = text => text.replace(/\[([^\]\n]+)\]\((https?:[^)\s]+)\)/g, '$1 $2').replace(YOUTUBE_LINK, '').replace(/\*\*([^*\n]+)\*\*/g, '$1').replace(/[ \t]+$/gm, '').trim();
async function quotedShows(answer) {
  const key = text => ' ' + text.toLowerCase().normalize('NFD').replace(/[\u0300-\u036f]/g, '').replace(/[^a-z0-9]+/g, ' ').trim() + ' ';
  const words = key(answer);
  const found = [];
  for (const when of ['tonight', 'now']) {
    try {
      const known = guide[when];
      if (!known || !known.shows || Date.now() - known.at > 300000) guide[when] = { at: Date.now(), shows: await call('guide', { when }) };
    } catch { continue; }
    for (const c of state.channels) {
      const show = guide[when].shows[c.number];
      const title = show ? key(show.title) : '';
      if (title.length > 6 && words.includes(title) && !found.some(x => key(x.show.title) === title)) found.push({ c, show, at: words.indexOf(title) });
    }
  }
  const list = found.sort((a, b) => a.at - b.at).slice(0, 15);
  if (list.length) {
    under(h('div', { class: 'cards quoted' }, ...list.map(({ c, show }) => h('button', { class: 'card', onclick: () => showSheet(c, show) }, photo(show.cover || show.image), channelLogo(c),
      h('div', {}, h('b', {}, show.title), h('small', {}, show.from + ', ' + c.name), stars(show))))));
  }
  return list.map(x => plain(x.show.title));
}
// ---- Conversation mains libres : écouter, réfléchir, répondre à voix haute, écouter de nouveau
let talking = null; // { silent } pendant une conversation
const GOODBYE = /^(?:(?:non |ok |oui )?merci(?:,? (?:c.est (?:tout|bon)|au revoir))?|c.est (?:tout|bon|fini)|au revoir|stop|arr[êe]te(?:-toi)?|termin[ée]r?|fin(?: de (?:la )?conversation)?)[ .!]*$/i;
/** Ce qui se dit : sans liens, mise en forme ni années entre parenthèses. */
const aloud = text => {
  const t = tidy(text).replace(/https?:\S+/g, '').replace(/[«»*_#`>|]/g, ' ').replace(/^\s*(?:[-•]|\d+[.)])\s+/gm, '').replace(/\((?:19|20)\d\d\)/g, '').replace(/\n+/g, '. ').replace(/\s+/g, ' ').replace(/\s+([.,])/g, '$1').replace(/([.!?:])\./g, '$1').trim();
  if (t.length <= 700) return t;
  const cut = t.slice(0, 700);
  return cut.slice(0, Math.max(cut.lastIndexOf('. '), cut.lastIndexOf('? '), cut.lastIndexOf('! ')) + 1 || 700);
};
function talkState(name, text) {
  $('talk').dataset.state = name;
  $('talk').style.setProperty('--level', 0);
  $('talkText').textContent = text;
}
function hear() {
  if (!talking) return;
  talkState('listen', 'Je t’écoute…');
  platform('listen').catch(e => { toast(e.message, true); endTalk(); });
}
function startTalk() {
  if (busy) return toast('Attends la fin de la réponse en cours.', true);
  talking = { silent: 0 };
  document.body.classList.add('talking');
  $('talk').hidden = false;
  hear();
}
function endTalk() {
  if (!talking) return false;
  talking = null;
  platform('voiceEnd').catch(() => {});
  document.body.classList.remove('talking');
  $('talk').hidden = true;
  return true;
}
listeners.voice = async ({ what, text, level }) => {
  const mine = talking;
  if (!mine) return;
  const now = $('talk').dataset.state;
  if (what === 'left') return endTalk();
  if (what === 'error') { toast(text, true); return endTalk(); }
  if (what === 'spoken' && now === 'say') return hear();
  if (now !== 'listen') return;
  if (what === 'level') $('talk').style.setProperty('--level', level);
  if (what === 'partial') $('talkText').textContent = text;
  // Deux silences de suite : on arrête d'écouter, le micro ne reste pas ouvert pour rien.
  if (what === 'silence') return ++mine.silent < 2 ? hear() : talkState('idle', 'Touche la bulle pour parler');
  if (what !== 'heard') return;
  mine.silent = 0;
  if (GOODBYE.test(text.trim())) return endTalk();
  talkState('think', text);
  const answer = await ask(text, true);
  if (talking !== mine) return;
  const words = aloud(answer);
  if (!words) return hear();
  talkState('say', 'Touche la bulle pour m’interrompre');
  platform('say', { text: words }).catch(() => hear());
};
$('talkOrb').onclick = () => {
  const now = $('talk').dataset.state;
  if (now === 'think') return;
  if (now === 'listen') { platform('hush').catch(() => {}); return talkState('idle', 'Touche la bulle pour parler'); }
  if (talking) talking.silent = 0;
  hear();
};
$('talkEnd').onclick = endTalk;
/** Champ vide, le bouton lance la conversation ; dès qu'il y a du texte ou une photo, il envoie. */
function sendKind() {
  const send = !!$('askInput').value.trim() || !!snap;
  $('sendButton').querySelector('use').setAttribute('href', send ? '#i-send' : '#i-wave');
  $('sendButton').setAttribute('aria-label', send ? 'Envoyer' : 'Conversation vocale');
}
$('askInput').addEventListener('input', sendKind);
sendKind();

$('askForm').onsubmit = e => {
  e.preventDefault();
  if (busy) return;
  const { value } = $('askInput');
  if (!value.trim() && !snap) return startTalk();
  $('askInput').value = '';
  sendKind();
  ask(value);
};
$('micButton').onclick = async () => {
  try { const text = await platform('speech'); if (text) ask(text); } catch (e) { toast(e.message, true); }
};

// ---- Réglages
let settingsKey = '';
let fromApps = false; // rubrique ouverte depuis Applis : Retour y ramène
let settingsPage = ''; // rubrique ouverte, ou vide pour le sommaire
function openSettings(page) {
  const deeper = !!page;
  settingsPage = page;
  settingsKey = '';
  renderSettings();
  enter($('view-settings'), deeper ? 1 : -1);
  mainOf('settings').scrollTop = 0;
}
const MODELS = { 'claude-haiku-5-5': 'Haiku 5.5, le plus économique', 'claude-sonnet-5-6': 'Sonnet 5.6, équilibré', 'claude-opus-5-6': 'Opus 5.6, le plus fin' };
async function copy(text, done) { try { await platform('copy', { text }); toast(done); } catch (e) { toast(e.message, true); } }

function renderSettings() {
  const { tv, ai, mcp, mac, tuner, confirmWithOk } = state;
  // On ne reconstruit pas l'écran pour un simple changement de volume : la saisie en cours serait perdue.
  const key = JSON.stringify([settingsPage, tv.host, tv.name, tv.model, ai, mcp, mac, tuner, confirmWithOk, state.oqeeLinks, state.screen, state.lock, state.haptic, state.films, state.update, state.cinema]);
  if (key === settingsKey) return;
  settingsKey = key;
  const bearer = 'Bearer ' + mcp.token;
  const claudeCode = `claude mcp add --transport http zappette ${mcp.url} --header "Authorization: ${bearer}"`;
  const desktop = JSON.stringify({ mcpServers: { zappette: {
    command: 'npx', args: ['-y', 'mcp-remote', mcp.url, '--allow-http', '--no-oauth', '--header', 'Authorization:${ZAPPETTE}'], env: { ZAPPETTE: bearer },
  } } }, null, 2);
  const keyInput = h('input', { type: 'password', autocomplete: 'off', placeholder: ai.hasKey ? 'Clé enregistrée' : 'sk-ant-…' });

  const oqee = tuner.startsWith('net.oqee');
  const pages = {
    tv: ['Télé', 'tv', tv.name || tv.model, () => h('div', { class: 'group' },
      h('p', {}, [tv.model, tv.host].filter(Boolean).join(', adresse ')),
      h('label', { class: 'field' }, 'Nom', h('input', { value: tv.name, onchange: e => act('rename', { name: e.target.value }, true) })),
      toggle('Commandes sur l’écran verrouillé, quand la TV est allumée', state.lock, on => act('lock', { on }, true)),
      h('label', { class: 'field' }, 'Vibration des touches', h('select', { onchange: async e => {
        const force = Number(e.target.value);
        buzz('key', force); // pour la sentir tout de suite
        await act('haptic', { force }, true);
      } }, ...['Aucune', 'Légère', 'Normale', 'Forte'].map((name, i) => h('option', { value: i, selected: i === state.haptic }, name)))),
      h('button', { class: 'wide', onclick: () => { setup = { step: 'search', cancel: true }; startSearch(); render(); } }, 'Changer de TV'),
      h('button', { class: 'wide danger', onclick: () => act('forget', {}, true) }, 'Oublier cette TV'))],
    tuner: ['Changement de chaîne', 'antenna', oqee ? 'Par OQEE' + (state.screen ? ', lecture de l’écran active' : '') : tuner ? 'Par le tuner de la TV' : 'À régler', () => h('div', { class: 'group' },
      h('p', {}, tuner
        ? 'Zappette ouvre la télévision en direct avant de changer de chaîne, si une autre appli est à l’écran.'
        : 'Affiche une chaîne TNT sur la TV, puis touche ce bouton. Zappette saura revenir au direct avant de zapper.'),
      tuner
        ? h('button', { class: 'wide', onclick: () => act('forgetTuner', {}, true) }, 'Oublier l’appli du direct')
        : h('button', { class: 'wide', onclick: () => act('learnTuner') }, 'La TV affiche une chaîne en ce moment'),
      oqee && toggle('Lire la chaîne affichée sur la TV', state.screen, async on => {
        if (on) toast('Regarde la TV : coche « Toujours autoriser », puis appuie sur OK avec sa télécommande.');
        await act('screen', { on });
        settingsKey = '';
        render();
      }),
      oqee && toggle('Ouvrir les chaînes par leur lien OQEE, plus rapide que les numéros', state.oqeeLinks, on => act('oqeeLinks', { on }, true)),
      toggle('Valider le numéro avec OK, si la TV tarde à zapper', confirmWithOk, on => act('confirmWithOk', { on }, true)))],
    notices: ['Notifications', 'bell', ['Films du soir coupés', '', '', '', 'Films dès 4 étoiles', 'Films à 5 étoiles'][state.films], () => h('div', { class: 'group' },
      h('p', {}, 'Vers 20h30, Zappette te signale les films très bien notés par Télérama qui passent le soir même sur tes chaînes. Rien ne s’affiche s’il n’y en a pas.'),
      h('label', { class: 'field' }, 'Films du soir', h('select', { onchange: async e => {
        const stars = +e.target.value;
        if (stars && await platform('notifications').catch(() => true) === false) toast('Autorise les notifications pour être prévenu.');
        act('films', { stars }, true);
      } }, ...[[4, 'À partir de 4 étoiles'], [5, 'Seulement 5 étoiles'], [0, 'Ne pas me prévenir']].map(([v, label]) => h('option', { value: v, selected: v === state.films }, label)))))],
    films: ['Films et séries', 'film', state.cinema.hasKey ? 'Clé TMDB enregistrée' : 'Clé TMDB à ajouter', () => h('div', { class: 'group' },
      h('p', {}, 'Tes abonnements servent à choisir ce que le menu Films te montre. Avec tes goûts, ils sont aussi joints aux questions que tu poses à l’IA sur quoi regarder.'),
      ...state.cinema.services.map(s => toggle(s.name, s.on, on => setService(s.key, on))),
      filmKey(),
      state.cinema.hasKey && h('button', { class: 'wide danger', onclick: async () => { if ((await act('cinemaKey', { key: '' }, true)).ok) toast('Clé supprimée.'); } }, 'Supprimer la clé'))],
    zappetteTv: ['Zappette TV', 'tv', 'Piloter l’appli de la TV, lui envoyer tes réglages', tvApp],
    mac: ['Mac : Claude Code et mises à jour', 'mac', mac.paired ? 'Associé à ' + mac.name : 'Non associé', () => macSettings(mac)],
    ai: ['Assistant Claude', 'key', ai.hasKey ? 'Clé enregistrée' : 'Sans clé API', () => h('div', { class: 'group' },
      h('p', {}, 'La clé se crée sur platform.claude.com. Elle reste chiffrée sur ce téléphone et les demandes sont facturées sur ton compte API.'),
      h('label', { class: 'field' }, 'Clé API', keyInput),
      h('button', { class: 'wide main', onclick: async () => { if (keyInput.value.trim() && (await act('aiSettings', { key: keyInput.value }, true)).ok) toast('Clé enregistrée.'); } }, 'Enregistrer la clé'),
      ai.hasKey && h('button', { class: 'wide danger', onclick: async () => { if ((await act('aiSettings', { key: '' }, true)).ok) toast('Clé supprimée.'); } }, 'Supprimer la clé'),
      h('label', { class: 'field' }, 'Modèle', h('select', { onchange: e => act('aiSettings', { model: e.target.value }, true) },
        ...ai.models.map(m => h('option', { value: m, selected: m === ai.model }, MODELS[m] || m)))))],
    mcp: ['Serveur MCP', 'net', mcp.on ? 'Actif' : 'Arrêté', () => h('div', { class: 'group' },
      h('p', {}, 'Permet à Claude Code, Claude Desktop ou une autre IA de piloter la TV depuis un ordinateur du même Wi-Fi. Le téléphone reste éveillé tant que le serveur est actif, ce qui use la batterie.'),
      toggle('Autoriser les IA du réseau', mcp.on, async on => { if (!(await act('mcp', { on }, true)).ok) { settingsKey = ''; render(); } }),
      ...(mcp.on ? [
        h('div', { class: 'code' }, mcp.url),
        h('button', { class: 'wide', onclick: () => copy(claudeCode, 'Commande copiée. Colle-la dans un terminal.') }, 'Copier la commande pour Claude Code'),
        h('button', { class: 'wide', onclick: () => copy(desktop, 'Configuration copiée. Colle-la dans claude_desktop_config.json.') }, 'Copier la configuration Claude Desktop'),
        h('button', { class: 'wide danger', onclick: () => act('mcpToken') }, 'Révoquer les accès existants'),
      ] : []))],
    report: ['Signaler un problème', 'send', 'Préparer un rapport sans tes données', reportPage],
  };
  const page = pages[settingsPage];
  $('view-settings').replaceChildren(...(page
    ? [h('button', { class: 'link back', onclick: () => (fromApps ? show(previousTab) : openSettings('')) }, icon('left'), fromApps ? (previousTab === 'apps' ? 'Applis' : 'Retour') : 'Réglages'), h('h1', {}, page[0]), page[3]()]
    : [h('div', { class: 'head' }, h('h1', {}, 'Réglages'), h('button', { class: 'link', onclick: () => show(previousTab) }, 'Fermer')),
      h('div', { class: 'list' }, ...Object.entries(pages).map(([id, [title, sign, detail]]) =>
        h('button', { class: 'item', onclick: () => openSettings(id) }, icon(sign), h('span', {}, title, h('small', {}, detail)), icon('right'))))]));
}

/** Association avec le Mac, dont Claude Code répond dans l'onglet Demander. */
function macSettings(mac) {
  if (mac.paired) {
    return h('div', { class: 'group' },
      h('p', {}, 'Associé à ' + mac.name + '. Le Mac doit être allumé, éveillé et sur le même Wi-Fi. Les questions comptent dans ton abonnement Claude.'),
      h('label', { class: 'field' }, 'Adresse du Mac, si elle a changé', h('input', { inputMode: 'url', autocomplete: 'off', autocapitalize: 'off', value: mac.host, onchange: e => act('macMove', { host: e.target.value }, true) })),
      h('p', {}, `Tu as Zappette ${state.version}. Un seul bouton met à jour le Mac, la TV et ce téléphone.`),
      h('button', { class: 'wide', onclick: () => openUpdates() }, 'Mises à jour'),
      h('button', { class: 'wide danger', onclick: () => act('macForget', {}, true) }, 'Dissocier'));
  }
  const host = h('input', { inputMode: 'url', placeholder: 'Par exemple 192.168.1.30', autocomplete: 'off', autocapitalize: 'off' });
  const code = h('input', { placeholder: 'XXXXX-XXXXX', autocomplete: 'off', autocapitalize: 'characters', spellcheck: false });
  const button = h('button', { class: 'wide main' }, 'Associer');
  return h('form', { class: 'group', onsubmit: async e => {
    e.preventDefault();
    button.disabled = true;
    toast('Association…');
    if ((await act('macPair', { host: host.value, code: code.value })).ok) $('chat').replaceChildren();
    button.disabled = false;
  } },
  h('p', {}, 'Pose tes questions à Claude Code depuis l’onglet Demander, sans clé API. Sur le Mac, lance relais.sh, puis recopie l’adresse et le code affichés.'),
  h('label', { class: 'field' }, 'Adresse du Mac', host), h('label', { class: 'field' }, 'Code', code), button);
}

// ---- Appairage
function startSearch() {
  if (!setup) setup = { step: 'search' };
  platform('discover', { on: true }).catch(() => {});
  renderSetup();
}
listeners.devices = d => { devices = d.items; if (setup && setup.step === 'search') renderSetup(); };

function renderSetup() {
  const box = $('view-setup');
  const cancel = setup.cancel && h('button', { class: 'wide', onclick: () => { setup = null; platform('discover', { on: false }).catch(() => {}); call('pairCancel').catch(() => {}); render(); } }, 'Annuler');
  if (setup.step === 'search') {
    const ip = h('input', { inputMode: 'decimal', placeholder: 'Par exemple 192.168.1.20', autocomplete: 'off', value: setup.typed || '', oninput: e => { setup.typed = e.target.value; } });
    const focused = box.contains(document.activeElement) && document.activeElement.tagName === 'INPUT';
    box.replaceChildren(
      h('h1', {}, 'Quelle TV veux-tu piloter ?'),
      h('p', { class: 'hint' }, 'Allume-la et vérifie que ce téléphone est sur le même Wi-Fi.'),
      devices.length
        ? h('div', { class: 'list' }, ...devices.map(d => h('button', { class: 'item', onclick: () => pair(d.host, d.name) }, h('span', {}, d.name, h('small', {}, d.host)))))
        : h('p', { class: 'code' }, 'Recherche en cours…'),
      h('form', { class: 'field', onsubmit: e => { e.preventDefault(); pair(ip.value, ''); } },
        h('label', { class: 'field' }, 'Ou saisis son adresse IP (Paramètres, Réseau et Internet sur la TV)', ip),
        h('button', { class: 'wide main', style: 'margin:0' }, 'Continuer')),
      cancel || '');
    if (focused) { ip.focus(); ip.setSelectionRange(ip.value.length, ip.value.length); }
  } else {
    const code = h('input', { id: 'codeInput', maxLength: 6, autocomplete: 'off', autocapitalize: 'characters', spellcheck: false, 'aria-label': 'Code' });
    const button = h('button', { class: 'wide main', style: 'margin:0' }, 'Appairer');
    box.replaceChildren(
      h('h1', {}, 'Recopie le code affiché sur la TV'),
      h('p', { class: 'hint' }, 'Six caractères : des chiffres et des lettres de A à F.'),
      h('form', { class: 'field', onsubmit: async e => {
        e.preventDefault();
        button.disabled = true;
        if ((await act('pairFinish', { code: code.value })).ok) {
          state = await call('state');
          setup = null;
          tab = 'remote';
          render();
        }
        button.disabled = false;
      } }, code, button),
      h('button', { class: 'wide', style: 'margin:0', onclick: () => pair(setup.host, setup.name) }, 'Afficher un nouveau code'),
      h('button', { class: 'wide', style: 'margin:0', onclick: () => { setup.step = 'search'; call('pairCancel').catch(() => {}); startSearch(); } }, 'Choisir une autre TV'));
    code.focus();
  }
}
async function pair(host, name) {
  const before = setup;
  toast('Connexion à la TV…');
  if (!(await act('pairStart', { host, name }, true)).ok) return;
  $('toast').className = '';
  platform('discover', { on: false }).catch(() => {});
  setup = { ...(before || { cancel: true }), step: 'code', host, name };
  renderSetup();
  render();
}

/** Bouton retour d'Android : renvoie true si l'interface l'a utilisé. */
window.__back = () => {
  if (closeShow() || endTalk() || closeViewer()) return true;
  if (!$('sheetBack').hidden && $('sheetBack').className !== 'closing') { sheetBack(); return true; }
  if (closeTonight() || roomBack()) return true;
  if (quickOpen()) { show('remote'); return true; }
  if (!$('poster').hidden) { closePoster(); return true; }
  if (setup) {
    if (setup.step === 'code') { setup.step = 'search'; call('pairCancel').catch(() => {}); startSearch(); return true; }
    if (setup.cancel) { setup = null; render(); return true; }
    return false;
  }
  if (editing) { editing = null; render(); return true; }
  if (tab === 'settings' && settingsPage) { if (fromApps) show(previousTab); else openSettings(''); return true; }
  if (tab === 'youtube') { show('apps'); return true; }
  if (tab === 'films' && filmsBack()) return true;
  if (tab !== 'remote') { if (tab === 'settings') show(previousTab); else if (MENU_VIEWS.includes(tab)) openMenus(); else show('remote'); return true; }
  return false;
};

// Une erreur de la page doit se voir, pas laisser un bouton muet.
window.addEventListener('error', e => toast('Erreur interne : ' + e.message, true));
window.addEventListener('unhandledrejection', e => toast('Erreur interne : ' + (e.reason && e.reason.message || e.reason), true));
/** Après un arrêt brutal, montre sa cause pour qu'elle puisse être copiée et transmise. */
let crashText = '';
async function showCrash() {
  const report = window.ZappetteNative && await platform('lastCrash').catch(() => '');
  if (!report) return;
  crashText = report;
  sheet(h('h2', {}, 'Zappette s’est arrêtée la dernière fois'),
    h('p', { class: 'hint' }, 'Copie ce rapport et colle-le dans ta conversation avec Claude. Il reste sur ton téléphone tant que tu ne l’envoies pas.'),
    h('button', { class: 'wide main', onclick: () => { platform('copy', { text: report }).then(() => toast('Rapport copié.')); } }, 'Copier le rapport'),
    h('div', { class: 'code', style: 'white-space:pre-wrap;font-size:13px' }, report));
}

showCrash();
call('state').then(s => { listeners.state(s); fetchLogos(); return window.ZappetteNative && platform('opened').then(goPage); }).catch(e => toast(e.message, true));
if (!window.ZappetteNative) pollEvents();
