'use strict';
/* Sous la vidéo du téléphone : la passer sur la TV, ses chapitres, la suite. La vidéo elle-même est dans une autre fenêtre, sans accès à celle-ci.
   Android appelle __start, __state et __reply ; cette page l'appelle par ZappetteVideo. */
const $ = id => document.getElementById(id);
let video = {}, queue = [], ideas = [], marks = [], facts = {}, now = { at: 0, duration: 0, playing: false }, soon = 0, turn = 0, leaving = false, ended = false;
function h(tag, props, ...kids) { const e = document.createElement(tag); for (const [k, v] of Object.entries(props || {})) if (k.startsWith('on')) e.addEventListener(k.slice(2), v); else if (v !== undefined && v !== false) e.setAttribute(k, v); e.append(...kids.filter(x => x !== null && x !== undefined && x !== false)); return e; }
const PATHS = { full: ['M4 9V5.5A1.5 1.5 0 0 1 5.5 4H9M15 4h3.5A1.5 1.5 0 0 1 20 5.5V9M20 15v3.5a1.5 1.5 0 0 1-1.5 1.5H15M9 20H5.5A1.5 1.5 0 0 1 4 18.5V15'], keep: ['M7 4h10a1 1 0 0 1 1 1v15l-6-4-6 4V5a1 1 0 0 1 1-1z'], bell: ['M6 10a6 6 0 0 1 12 0v4l2 3H4l2-3zM10 20h4'], next: ['M6 5l9 7-9 7zM18 5v14'] };
function icon(name) { const s = document.createElementNS('http://www.w3.org/2000/svg', 'svg'); s.setAttribute('viewBox', '0 0 24 24'); for (const d of PATHS[name]) { const p = document.createElementNS('http://www.w3.org/2000/svg', 'path'); p.setAttribute('d', d); s.append(p); } return s; }
const clock = s => { s = Math.max(0, Math.floor(s)); const two = n => String(n).padStart(2, '0'), hours = Math.floor(s / 3600); return (hours ? hours + ':' + two(Math.floor(s / 60) % 60) : Math.floor(s / 60)) + ':' + two(s % 60); };

let calls = {}, count = 0;
const call = (method, args = {}) => new Promise((ok, no) => { const id = String(++count); calls[id] = [ok, no]; ZappetteVideo.call(id, method, JSON.stringify(args)); });
window.__reply = (id, good, value) => { const c = calls[id]; delete calls[id]; if (c) good ? c[0](value) : c[1](new Error(value)); };
let sayEnd;
function say(text, bad) { const s = $('say'); s.textContent = text; s.className = 'on' + (bad ? ' bad' : ''); clearTimeout(sayEnd); sayEnd = setTimeout(() => { s.className = ''; }, 2600 + text.length * 30); }
const attempt = p => p.catch(e => say(e.message, true));

window.__start = o => { queue = o.next || []; open(o.video, false); };
/** Montre [v] sous la vidéo. [play] : c'est cette page qui demande à la lire. */
function open(v, play = true) {
  const mine = ++turn;
  video = v; ideas = []; marks = []; facts = {}; now = { at: v.at || 0, duration: 0, playing: true }; ended = false; cancelSoon();
  if (play) call('play', { video: v, at: v.at > 10 && !(v.part > .94) ? v.at : 0 });
  document.querySelector('main').scrollTop = 0;
  draw(true);
  call('around', { id: v.id, title: v.title, channel: v.channel, channelId: v.channelId || '' }).then(a => { if (mine !== turn) return; facts = a; marks = a.chapters || []; ideas = a.items || []; if (a.channelId) video.channelId = a.channelId; draw(); }, () => { if (mine === turn) draw(); });
}
const following = () => [...queue, ...ideas.filter(v => !queue.some(q => q.id === v.id))].filter(v => v.id !== video.id);
function go(v) { queue = queue.includes(v) ? queue.slice(queue.indexOf(v) + 1) : queue; open(v); }

function draw(waiting = false) {
  $('title').textContent = video.title || 'Vidéo'; $('by').textContent = [video.channel, video.info].filter(Boolean).join(', ');
  const key = (sign, label, onclick, on) => h('button', { onclick, 'aria-pressed': on === undefined ? undefined : String(!!on) }, icon(sign), label);
  const next = following();
  $('do').replaceChildren(key('full', 'Plein écran', () => call('full')),
    key('keep', facts.kept ? 'Gardée' : 'Garder', () => attempt(call('keep', { video }).then(text => { facts.kept = !facts.kept; say(text); draw(); })), facts.kept),
    key('bell', facts.followed ? 'Suivie' : 'Suivre', () => (video.channelId ? attempt(call('follow', { id: video.channelId, name: video.channel }).then(text => { facts.followed = !facts.followed; say(text); draw(); })) : say('YouTube n’a pas donné cette chaîne.', true)), facts.followed),
    key('next', 'Suivante', () => (next[0] ? go(next[0]) : say('Rien ne suit pour le moment.'))));
  $('chapters').hidden = !marks.length;
  $('marks').replaceChildren(...marks.map(m => h('button', { onclick: () => { call('seek', { at: m.at }); now.at = m.at; lit(); } }, h('small', {}, clock(m.at)), h('b', {}, m.title))));
  const row = v => h('button', { class: 'v', onclick: () => go(v) }, h('i', {}, h('img', { src: v.image, alt: '', loading: 'lazy' }), v.length && h('em', {}, v.length), v.part > 0 && h('u', { style: `width:${v.part * 100}%` })), h('span', {}, h('b', {}, v.title), h('small', {}, v.channel || '')));
  $('next').replaceChildren(...(next.length ? next.slice(0, 20).map(row) : waiting ? [h('div', { class: 'wait' }), h('div', { class: 'wait' }), h('div', { class: 'wait' })] : [h('p', {}, 'YouTube n’a rien proposé.')]));
  lit();
}
/** Allume le chapitre en cours et le garde en vue. */
function lit() {
  const at = marks.reduce((k, m, i) => (m.at <= now.at + .5 ? i : k), -1);
  [...$('marks').children].forEach((b, i) => { const on = i === at; if (on && !b.classList.contains('on')) $('marks').scrollTo({ left: b.offsetLeft - 16, behavior: 'smooth' }); b.classList.toggle('on', on); });
}

/** Chaque seconde, où en est la vidéo. */
window.__state = s => {
  if (s.id && s.id !== video.id) return;
  now = s; lit();
  if (s.ended && !ended && !leaving) { ended = true; announce(); }
  if (!s.ended && ended) { ended = false; cancelSoon(); }
};
function announce() {
  const v = following()[0]; if (!v) return;
  let left = 6; const n = h('small', {}, '');
  const tick = () => { n.textContent = 'À suivre dans ' + left + ' s'; if (left-- <= 0) go(v); };
  $('soon').replaceChildren(h('div', {}, n, h('b', {}, v.title)), h('button', { onclick: cancelSoon }, 'Rester'), h('button', { class: 'go', onclick: () => go(v) }, 'Lire'));
  $('soon').hidden = false; document.querySelector('main').scrollTop = 0; tick(); soon = setInterval(tick, 1000);
}
function cancelSoon() { clearInterval(soon); soon = 0; $('soon').hidden = true; }

$('tv').onclick = async () => {
  const b = $('tv'), label = b.lastElementChild; if (leaving) return;
  leaving = true; b.disabled = true; label.textContent = 'J’ouvre Zappette sur la TV…'; cancelSoon();
  try { await call('tv', { video, at: Math.floor(now.at) }); } catch (e) { say(e.message, true); }
  leaving = false; b.disabled = false; label.textContent = 'Continuer sur la TV';
};
call('ready').then(window.__start);
