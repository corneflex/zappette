/* Du téléphone à la TV et retour, rappels, diaporama, signalement, et l'ordre des menus. */

// ---- Passer d'un écran à l'autre, sans perdre sa place

/** La vidéo de la TV continue ici : elle s'y arrête, et reprend à la même seconde. */
async function videoToPhone() {
  const p = tvNow && tvNow.player; if (!p) return;
  const v = { id: p.id, title: p.title, channel: p.channel, channelId: p.channelId, image: p.image, at: tvAt(), part: 0 };
  if (!(await pilot({ do: 'stop' }, true)).ok) return;
  videoHere(v);
}
/** La musique change d'appareil au même endroit du titre. [button] tourne pendant que Spotify s'ouvre là-bas. */
async function musicHand(to, button) {
  if (button.disabled) return;
  const linked = (await act('accounts', {}, true)).result; if (!linked) return;
  if (!linked.musique) return sheet(...needCard('musique'));
  button.disabled = true; button.classList.add('busy');
  toast(to === 'tv' ? 'Je passe la musique sur la TV…' : 'Je passe la musique ici…');
  const { ok } = await act('musicHand', { to });
  button.disabled = false; button.classList.remove('busy');
  if (!ok) return readTv();
  // La musique a quitté la TV : le bouton TV s'éteint, sinon il ferait croire qu'elle y est encore.
  if (to === 'phone' && beaming) { beaming = false; drawBeam(); }
  freeRoom('musique'); readTv(); setTimeout(readTv, 1800);
}
listeners.spotifyOpen = () => platform('spotify', {}).catch(e => toast(e.message, true));
/** La musique sort d'ailleurs que de la TV : de ce téléphone, d'une enceinte. */
const musicAway = () => !!(tvNow && (tvNow.here || tvNow.music && tvNow.music.elsewhere));
const canHandMusic = () => !!(tvNow && tvNow.music && tvNow.music.source === 'spotify' && (musicAway() ? tvReady() : tvLive()));
const musicHandKey = () => canHandMusic() && h('button', { class: 'round', 'aria-label': musicAway() ? 'Continuer sur la TV' : 'Continuer sur ce téléphone', onclick: e => musicHand(musicAway() ? 'tv' : 'phone', e.currentTarget) }, icon(musicAway() ? 'tv' : 'remote'));

// ---- Rappels d'agenda

const LEADS = [[5, '5 minutes avant'], [10, '10 minutes avant'], [30, '30 minutes avant'], [60, 'Une heure avant'], [0, 'Aucun rappel']];
async function setLead(minutes) {
  if (minutes && await platform('notifications').catch(() => true) === false) toast('Autorise les notifications pour recevoir tes rappels.');
  return (await act('agendaLead', { minutes }, true)).ok;
}
async function leadSheet() {
  const a = (await act('accounts', {}, true)).result; if (!a) return;
  if (!a.agenda) return sheet(h('h2', {}, 'Rappels sur ce téléphone'), h('p', { class: 'hint' }, 'Il lui faut son propre accès à ton agenda, pour te prévenir même TV éteinte.'),
    tvReady() && h('button', { class: 'wide main', onclick: async e => { const l = await copyAccounts(e.currentTarget, 'agenda'); if (l && l.agenda) leadSheet(); } }, 'Copier depuis la TV'), h('button', { class: 'wide', onclick: () => accountSheet('agenda') }, 'Coller une adresse'));
  sheet(h('h2', {}, 'Rappels de rendez-vous'), h('p', { class: 'hint' }, 'Une notification sur ce téléphone, même TV éteinte. Les journées entières n’en ont pas.'),
    ...LEADS.map(([n, label]) => h('button', { class: 'rmChoice' + (n === a.lead ? ' on' : ''), onclick: async () => { if (await setLead(n)) { closeSheet(); toast(n ? 'Rappel ' + label.toLowerCase() + '.' : 'Plus de rappel de rendez-vous.'); if (drawAccounts.box) drawAccounts(); } } }, icon(n ? 'bell' : 'nope'), label)));
}
/** L'agenda du téléphone vient d'apparaître : Android demande une seule fois l'accord pour les rappels. */
function askReminders() {
  try { if (localStorage.getItem('rappels')) return; localStorage.setItem('rappels', 'oui'); } catch { return; }
  platform('notifications').catch(() => {});
}

// ---- Écran demandé par une notification ou par le widget

function goPage(page) { if (state && !setup && ROOM_NAME[page]) { closeSheet(); closeShow(); openRoom(page); } }
listeners.openPage = a => goPage(a.page);

// ---- Diaporama

let slides = null;
function openShow(from = 0) {
  const list = ((roomData.album || {}).data || {}).photos || []; if (!list.length || slides) return;
  const side = Math.min(2048, Math.round(Math.max(innerWidth, innerHeight) * Math.min(devicePixelRatio, 2.5)));
  const date = h('p', {}), hold = h('button', { class: 'round', onclick: e => { e.stopPropagation(); play(!me.playing); } }), stage = h('div', { class: 'swStage' });
  const box = h('div', { id: 'show', role: 'dialog', 'aria-label': 'Diaporama' }, stage, h('div', { class: 'swBar' }, date, hold, h('button', { class: 'round', 'aria-label': 'Fermer le diaporama', onclick: e => { e.stopPropagation(); closeShow(); } }, icon('small'))));
  const me = slides = { box, at: from, playing: true, timer: 0, bad: 0, turn: 0, rest: 0 };
  /** Montre la photo une fois chargée : l'ancienne reste jusque-là, jamais d'écran noir. */
  function go(i, ahead = 1) {
    clearTimeout(me.timer);
    const at = (i + list.length) % list.length, p = list[at], turn = ++me.turn;
    const img = h('img', { alt: '', referrerPolicy: 'no-referrer', draggable: false, src: shotUrl(p, `w${side}-h${side}`) });
    img.decode().then(() => {
      if (slides !== me || turn !== me.turn) return;
      me.at = at; me.bad = 0;
      const face = h('figure', { class: at % 2 ? 'far' : '' }, h('i', { style: `background-image:url("${shotUrl(p, 'w48-h48')}")` }), img), old = [...stage.children];
      stage.append(face); setTimeout(() => old.forEach(x => x.remove()), still() ? 0 : 1100);
      date.textContent = p.at ? new Date(p.at).toLocaleDateString('fr-FR', { weekday: 'long', day: 'numeric', month: 'long', year: 'numeric' }).replace(/^./, c => c.toUpperCase()) : '';
      next();
      if (list.length > 1) new Image().src = shotUrl(list[(at + 1) % list.length], `w${side}-h${side}`);
    }, () => {
      if (slides !== me || turn !== me.turn) return;
      if (++me.bad > 4) { closeShow(); return toast('Les photos n’arrivent pas. Vérifie ta connexion.', true); }
      me.timer = setTimeout(() => go(at + ahead, ahead), 400);
    });
  }
  function next() { clearTimeout(me.timer); if (me.playing && list.length > 1) me.timer = setTimeout(() => go(me.at + 1), 6500); }
  function play(on) { me.playing = on; hold.replaceChildren(icon(on ? 'pause' : 'go')); hold.setAttribute('aria-label', on ? 'Pause' : 'Reprendre'); box.classList.toggle('held', !on); next(); wake(); }
  function wake() { box.classList.add('awake'); clearTimeout(me.rest); if (me.playing) me.rest = setTimeout(() => box.classList.remove('awake'), 3500); }
  let x = 0, y = 0;
  box.ondragstart = e => e.preventDefault();
  box.onpointerdown = e => { x = e.clientX; y = e.clientY; };
  box.onpointerup = e => {
    if (e.target.closest('button')) return;
    const dx = e.clientX - x, dy = e.clientY - y;
    if (Math.abs(dx) > 45 && Math.abs(dx) > Math.abs(dy)) { buzz('key'); go(me.at + (dx < 0 ? 1 : -1), dx < 0 ? 1 : -1); } else if (dy > 90) closeShow(); else if (box.classList.contains('awake') && me.playing) box.classList.remove('awake'); else wake();
  };
  document.body.append(box);
  platform('immerse', { on: true }).catch(() => {});
  play(true); go(from);
}
function closeShow() {
  if (!slides) return false;
  const me = slides; slides = null;
  clearTimeout(me.timer); clearTimeout(me.rest);
  me.box.classList.add('gone'); setTimeout(() => me.box.remove(), still() ? 0 : 240);
  platform('immerse', { on: false }).catch(() => {});
  return true;
}

// ---- Signaler un problème

let reportWords = '';
/** Retire ce qui pourrait désigner quelqu'un ou quelque chose : titres, adresses, clés. */
const veil = text => String(text).replace(/«[^»]*»|“[^”]*”|"[^"\n]*"/g, '« … »').replace(/[\w.+-]+@[\w-]+(\.[\w-]+)+/g, '[adresse]').replace(/\b[a-z][a-z+.-]*:\/\/\S+/gi, '[lien]').replace(/\b\d{1,3}(\.\d{1,3}){3}(:\d+)?\b/g, '[réseau]').replace(/\b[\w-]{24,}\b/g, x => (/\d/.test(x) ? '[clé]' : x));
async function reportText() {
  let r = {}; try { r = await call('report') || {}; } catch { /* le rapport reste utile sans l'état de la TV */ }
  const yes = v => (v ? 'oui' : 'non'), a = r.accounts || {}, agent = (/Android [\d.]+[^)]*/.exec(navigator.userAgent) || ['Navigateur'])[0].replace(/; wv$/, ''), engine = (/Chrome\/(\d+)/.exec(navigator.userAgent) || [])[1];
  return ['Zappette ' + (r.version || state.version) + ', ' + new Date().toLocaleString('fr-FR', { dateStyle: 'short', timeStyle: 'short' }),
    'Téléphone : ' + agent + (engine ? ', affichage ' + engine : '') + ', écran ' + innerWidth + ' x ' + innerHeight,
    'TV : ' + ({ CONNECTED: r.on ? 'allumée' : 'en veille', CONNECTING: 'connexion en cours', UNREACHABLE: 'injoignable', NEEDS_PAIRING: 'à appairer' }[r.tv] || r.tv || 'inconnue') + (r.model ? ', ' + r.model : ''),
    'Zappette sur la TV : ' + (r.zappette ? 'à l’écran' + (r.tvVersion ? ', version ' + r.tvVersion : '') + (r.page ? ', page ' + r.page : '') + (r.scene ? ', fond ' + r.scene : '') + (r.sound ? ', son ' + r.sound : '') : 'pas à l’écran') + ', téléphone autorisé : ' + yes(r.known),
    'Mac associé : ' + yes(r.mac) + ', lecture de l’écran : ' + yes(r.screen), 'Comptes du téléphone : agenda ' + yes(a.agenda) + ', photos ' + yes(a.photos) + ', musique ' + yes(a.musique),
    'Derniers messages d’erreur :' + (troubles.length ? '' : ' aucun'), ...troubles.map(t => '- ' + t.time + ', ' + t.where + ' : ' + veil(t.text)), ...(crashText ? ['Dernier arrêt :', veil(crashText).slice(0, 3000)] : [])].join('\n');
}
function reportPage() {
  const preview = h('div', { class: 'code report' }, 'Je prépare le rapport…'); let facts = '';
  const whole = () => (reportWords.trim() ? 'Ce qui ne va pas : ' + reportWords.trim() + '\n\n' : '') + facts, draw = () => { preview.textContent = whole(); };
  reportText().then(t => { facts = t; draw(); });
  return h('div', { class: 'group' }, h('p', {}, 'Décris ce qui ne va pas, puis envoie le rapport à la personne de ton choix. Rien ne part tout seul.'),
    h('textarea', { rows: 4, placeholder: 'Je touche… et il se passe…', 'aria-label': 'Ce qui ne va pas', value: reportWords, oninput: e => { reportWords = e.target.value; draw(); } }),
    h('button', { class: 'wide main', onclick: () => facts && copy(whole(), 'Rapport copié.') }, 'Copier le rapport'),
    window.ZappetteNative && h('button', { class: 'wide', onclick: () => facts && platform('shareText', { text: whole() }).catch(e => toast(e.message, true)) }, 'Partager…'),
    h('p', {}, 'Voici tout ce qu’il contient. Ni nom, ni adresse, ni titre, ni clé.'), preview);
}

// ---- L'ordre des menus

function menuChoice(set) {
  try { if (set) localStorage.setItem('menus', JSON.stringify(set)); const o = JSON.parse(localStorage.getItem('menus') || '{}'); return { order: Array.isArray(o.order) ? o.order : [], off: Array.isArray(o.off) ? o.off : [] }; } catch { return { order: [], off: [] }; }
}
/** Tous les menus dans l'ordre choisi. Un menu arrivé avec une mise à jour se place à la fin. */
function allMenus() {
  const { order } = menuChoice(), rank = m => (order.includes(m[0]) ? order.indexOf(m[0]) : 99);
  return [...QUICK, ...MORE].map((m, i) => [m, i]).sort((a, b) => rank(a[0]) - rank(b[0]) || a[1] - b[1]).map(x => x[0]);
}
const shownMenus = () => { const { off } = menuChoice(); return allMenus().filter(m => !off.includes(m[0])); };
function menuTile([page, name, sign, colour]) {
  let timer = 0, held = false, x = 0, y = 0;
  const stop = () => clearTimeout(timer);
  return h('button', { 'data-page': page, style: `--c:var(--${colour})`, onclick: () => { if (held) { held = false; return; } enterMenu(page); }, oncontextmenu: e => e.preventDefault(),
    onpointerdown: e => { held = false; x = e.clientX; y = e.clientY; stop(); timer = setTimeout(() => { held = true; buzz('ok'); arrangeSheet(); }, 600); }, onpointermove: e => { if (Math.hypot(e.clientX - x, e.clientY - y) > 9) stop(); }, onpointerup: stop, onpointercancel: stop, onpointerleave: stop },
  h('svg-icon', {}, quickIcon(sign)), h('span', {}, name));
}
const menuDot = ([page, name, sign]) => h('button', { 'data-room': page, 'aria-label': name, onclick: () => enterMenu(page) }, quickIcon(sign));
/** Remet la grille et la bande d'accord avec le choix. */
function drawMenus() {
  const list = shownMenus(), grid = document.querySelector('.qkMenus'), strip = $('rmStrip'), cols = list.length > 4 ? 3 : 2;
  grid.style.setProperty('--cols', cols); grid.style.setProperty('--rows', Math.max(2, Math.ceil(list.length / cols)));
  grid.replaceChildren(...list.map(menuTile));
  strip.replaceChildren(strip.firstElementChild, ...list.map(menuDot));
  drawQuick(); if (room) drawRoom();
}
function arrangeSheet() {
  const box = h('div', { class: 'arrange' });
  const save = (order, off) => { menuChoice({ order: order.map(m => m[0]), off }); drawMenus(); draw(); };
  const move = (from, to) => { const l = allMenus(); l.splice(to, 0, ...l.splice(from, 1)); save(l, menuChoice().off); };
  function draw() {
    const { off } = menuChoice(), list = allMenus();
    box.replaceChildren(...list.map((m, i) => {
      const [page, name, sign, colour] = m, on = !off.includes(page);
      return h('div', { class: 'rmTune next' + (on ? '' : ' off') }, h('span', { style: `--c:var(--${colour})` }, quickIcon(sign)), h('b', {}, name),
        h('button', { class: 'round', 'aria-label': (on ? 'Masquer ' : 'Montrer ') + name, 'aria-pressed': String(on), onclick: () => { if (on && list.length - off.length <= 1) return toast('Garde au moins un menu.', true); buzz('key'); save(list, on ? [...off, page] : off.filter(x => x !== page)); } }, icon(on ? 'seen' : 'plus')),
        h('button', { class: 'rmGrip', 'aria-label': 'Déplacer ' + name, onpointerdown: e => grabLine(e, $('sheet'), () => { const r = $('sheet').getBoundingClientRect(); return [r.top + 30, Math.min(innerHeight, r.bottom) - 10]; }, move),
          onkeydown: e => { const by = { ArrowUp: -1, ArrowDown: 1 }[e.key]; if (!by || !list[i + by]) return; e.preventDefault(); move(i, i + by); box.querySelectorAll('.rmGrip')[i + by].focus(); } }, icon('grip')));
    }));
  }
  draw(); sheetNext = 'menus';
  sheet(h('h2', {}, 'Tes menus'), h('p', { class: 'hint' }, 'Glisse une poignée pour changer l’ordre. Un menu masqué reste ici, prêt à revenir.'), box,
    h('button', { class: 'wide', onclick: () => { try { localStorage.removeItem('menus'); } catch { /* rien à oublier */ } drawMenus(); draw(); } }, 'Remettre l’ordre d’origine'));
}
