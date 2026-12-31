'use strict';
/* Lumières qui suivent la TV, horaires, « Ce soir », images gardées et radio. */

// ---- Maison : suivre la TV
const timeOf = m => String(Math.floor(m / 60)).padStart(2, '0') + ':' + String(m % 60).padStart(2, '0');
const hourWords = m => Math.floor(m / 60) + ' h' + (m % 60 ? ' ' + String(m % 60).padStart(2, '0') : '');
const minutesOf = text => { const [a, b] = text.split(':').map(Number); return a * 60 + b; };
const setFollow = change => { Object.assign(state.home.follow, change); return act('homeFollow', { change }, true); };
/** Choix d'une pièce parmi celles qui ont des lumières. */
function roomChips(value, pick) {
  const rooms = ['', ...homeRooms().filter(Boolean)];
  if (rooms.length < 2) return null;
  const box = h('div', { class: 'chips wrap', role: 'group', 'aria-label': 'Pièce' });
  const draw = () => box.replaceChildren(...rooms.map(r => h('button', { type: 'button', class: 'chip', 'aria-pressed': String(r === value), onclick: () => { value = r; draw(); pick(r); } }, r || 'Toutes les pièces')));
  draw();
  return box;
}
function followCard() {
  const f = state.home.follow;
  const words = [f.dim && 'baissent pour un film', f.pause && 'remontent en pause', f.off && 's’éteignent avec la TV'].filter(Boolean);
  return h('div', { class: 'cinema follow' + (f.on ? ' on' : '') },
    h('button', { class: 'followMain', onclick: followSheet }, icon('tv'), h('span', {}, 'Suivre la TV', h('small', {}, !f.on ? 'Les lumières accompagnent tes films, toutes seules'
      : words.length ? 'Elles ' + words.join(', ') : 'Rien n’est choisi. Touche pour régler'))),
    h('button', { class: 'switch', role: 'switch', 'aria-checked': String(f.on), 'aria-label': 'Suivre la TV', onclick: async () => {
      const on = !f.on;
      if (!(await setFollow({ on })).ok) return;
      if (on && !localStorage.getItem('suivre')) { localStorage.setItem('suivre', '1'); followSheet(); }
    } }, h('i')));
}
function followSheet() {
  const f = state.home.follow;
  const time = (key, label) => h('label', { class: 'field' }, label, h('input', { type: 'time', value: timeOf(f[key]), onchange: e => { if (e.target.value) setFollow({ [key]: minutesOf(e.target.value) }); } }));
  const level = bigSlider('Lumière pendant un film', f.level, 'dim', v => v + ' %', () => {}, v => setFollow({ level: v }));
  const need = !state.screen && h('div', { class: 'aiCard' }, h('b', {}, 'Netflix, Prime Video et Disney+'), h('p', { class: 'hint' }, 'Pour voir qu’un film y démarre ou s’arrête, Zappette doit pouvoir lire la TV. Sans cela, elle ne suit que les films des chaînes.'),
    h('button', { class: 'wide main', onclick: async e => {
      e.currentTarget.disabled = true;
      toast('Regarde la TV : coche « Toujours autoriser », puis appuie sur OK avec sa télécommande.');
      const { ok } = await act('screen', { on: true }, true);
      if (ok) need.remove(); else need.querySelector('button').disabled = false;
    } }, 'Autoriser sur la TV'));
  sheet(h('h2', {}, 'Lumières et TV'),
    toggle('Suivre la TV', f.on, on => setFollow({ on })),
    toggle('Baisser quand un film démarre', f.dim, dim => setFollow({ dim })),
    toggle('Remonter pendant une pause', f.pause, pause => setFollow({ pause })),
    toggle('Éteindre avec la TV', f.off, off => setFollow({ off })),
    level, homeRooms().filter(Boolean).length > 0 && h('h3', {}, 'Pièce de la TV'), roomChips(f.room, room => setFollow({ room })),
    h('h3', {}, 'Seulement entre'), h('div', { class: 'row two' }, time('from', 'De'), time('to', 'À')),
    need, !state.lock && h('p', { class: 'hint' }, 'Active aussi les commandes sur l’écran verrouillé dans les réglages : elles gardent Zappette à l’écoute quand ton téléphone est en veille.'),
    h('p', { class: 'hint' }, 'Un film est reconnu au bout d’une minute environ, pour ignorer les extraits des menus. Si tu règles une lumière pendant un film, Zappette n’y touche plus jusqu’au suivant.'));
}

// ---- Horaires
const DAYS = ['L', 'M', 'M', 'J', 'V', 'S', 'D'];
const DAY_NAMES = ['lundi', 'mardi', 'mercredi', 'jeudi', 'vendredi', 'samedi', 'dimanche'];
const PLAN_ACTS = () => [['on', 'Allumer'], ['off', 'Éteindre'], ['cinema', 'Cinéma'], ...MOODS.filter(m => !m.effect || state.home.devices.some(d => d.colours)).map(m => [m.key, m.name])];
const daysWords = days => (days.length === 7 ? 'Tous les jours' : days.join() === '1,2,3,4,5' ? 'En semaine' : days.join() === '6,7' ? 'Le week-end' : days.map(d => DAY_NAMES[d - 1].slice(0, 3)).join(', '));
const savePlans = items => act('homePlans', { items }, true);
function plansBlock() {
  const plans = state.home.plans;
  const name = p => (PLAN_ACTS().find(a => a[0] === p.act) || ['', 'Ambiance'])[1];
  return h('div', { class: 'room' }, h('div', { class: 'head' }, h('h2', {}, 'Horaires'), h('button', { class: 'link', onclick: () => planEditor(null) }, 'Ajouter')),
    plans.length ? h('div', { class: 'list' }, ...plans.map((p, i) => h('div', { class: 'item split plan' + (p.on ? '' : ' off') },
      h('button', { onclick: () => planEditor(p, i) }, h('b', {}, hourWords(p.at)), h('span', {}, name(p) + (p.room ? ', ' + p.room : ''), h('small', {}, daysWords(p.days)))),
      h('button', { class: 'switch', role: 'switch', 'aria-checked': String(p.on), 'aria-label': 'Horaire de ' + hourWords(p.at), onclick: () => savePlans(plans.map((x, n) => (n === i ? { ...x, on: !x.on } : x))) }, h('i')))))
      : h('p', { class: 'hint' }, 'Par exemple, une lumière tamisée à 21 h et tout éteint à minuit.'));
}
function planEditor(plan, at) {
  const next = plan ? { ...plan, days: [...plan.days] } : { at: 21 * 60, days: [1, 2, 3, 4, 5, 6, 7], room: state.home.follow.room, act: 'dim', on: true };
  const others = state.home.plans.filter((_, i) => i !== at || !plan);
  const time = h('input', { type: 'time', value: timeOf(next.at), 'aria-label': 'Heure' });
  const days = h('div', { class: 'days', role: 'group', 'aria-label': 'Jours' }, ...DAYS.map((d, i) => h('button', { type: 'button', 'aria-label': DAY_NAMES[i], 'aria-pressed': String(next.days.includes(i + 1)), onclick: e => {
    next.days = next.days.includes(i + 1) ? next.days.filter(x => x !== i + 1) : [...next.days, i + 1].sort();
    e.currentTarget.setAttribute('aria-pressed', String(next.days.includes(i + 1)));
  } }, d)));
  const acts = h('div', { class: 'chips wrap' });
  const draw = () => acts.replaceChildren(...PLAN_ACTS().map(([key, label]) => h('button', { type: 'button', class: 'chip', 'aria-pressed': String(key === next.act), onclick: () => { next.act = key; draw(); } }, label)));
  draw();
  sheet(h('h2', {}, plan ? 'Modifier l’horaire' : 'Nouvel horaire'), h('div', { class: 'field bigTime' }, time), days, h('h3', {}, 'Ambiance'), acts,
    homeRooms().filter(Boolean).length > 0 && h('h3', {}, 'Pièce'), roomChips(next.room, room => { next.room = room; }),
    h('button', { class: 'wide main', onclick: async () => {
      if (!time.value) return toast('Choisis une heure.', true);
      if (!next.days.length) return toast('Choisis au moins un jour.', true);
      next.at = minutesOf(time.value);
      if ((await savePlans([...others, next].sort((a, b) => a.at - b.at))).ok) closeSheet();
    } }, 'Enregistrer'),
    plan && h('button', { class: 'wide danger', onclick: async () => { if ((await savePlans(others)).ok) closeSheet(); } }, 'Supprimer'));
}

// ---- Ce soir : trois idées en un écran
let evening = null; // { el, turn }
const lasting = m => (m >= 60 ? Math.floor(m / 60) + ' h ' + String(m % 60).padStart(2, '0') : m + ' min');
const tonightEntry = () => h('button', { class: 'tonightEntry', onclick: openTonight }, h('b', {}, 'Ce soir'), h('span', {}, 'Trois idées, prêtes à lancer'), icon('go'));
function openTonight() {
  if (evening) return;
  const list = h('div', { class: 'tnList' });
  const again = h('button', { class: 'wide main', onclick: () => { evening.turn++; loadTonight(); } }, 'Trois autres idées');
  const el = h('section', { id: 'tonight', 'aria-label': 'Ce soir' }, h('div', { class: 'tnTop' }, h('h1', {}, 'Ce soir'), h('button', { class: 'round', 'aria-label': 'Fermer', onclick: closeTonight }, icon('nope'))), list, again);
  document.body.append(el);
  evening = { el, list, again, turn: 0 };
  loadTonight();
}
function closeTonight() {
  if (!evening) return false;
  const { el } = evening;
  evening = null;
  if (still()) el.remove();
  else el.animate([{ opacity: 1, transform: 'none' }, { opacity: 0, transform: 'translateY(30px)' }], { duration: 220, easing: GLIDE, fill: 'forwards' }).finished.then(() => el.remove(), () => el.remove());
  return true;
}
async function loadTonight() {
  const mine = evening, turn = mine.turn, { list, again } = mine;
  again.disabled = true;
  if (!list.firstChild) list.replaceChildren(...[1, 2, 3].map(() => h('i', { class: 'tnCard wait' })));
  let data;
  try { data = await call('tonight', { turn }); } catch (e) {
    if (evening === mine) { again.disabled = false; again.textContent = 'Réessayer'; list.replaceChildren(h('p', { class: 'hint' }, e.message)); }
    return;
  }
  if (evening !== mine || mine.turn !== turn) return;
  again.textContent = 'Trois autres idées';
  again.disabled = false;
  again.hidden = !data.more;
  const cards = data.items.map(tonightCard);
  if (!state.cinema.hasKey) cards.push(h('p', { class: 'hint' }, 'Ajoute ta clé TMDB dans Films pour avoir aussi des idées sur Netflix, Prime Video et Disney+.'));
  list.replaceChildren(...cards);
  if (!still()) cards.forEach((c, i) => c.animate([{ opacity: 0, transform: 'translateY(26px)' }, { opacity: 1, transform: 'none' }], { duration: 380, delay: i * 80, easing: GLIDE, fill: 'backwards' }));
}
function tonightCard(item) {
  const card = (src, title, place, why, open, label, run) => {
    const button = h('button', { class: 'tnGo', onclick: () => run(button) }, label);
    return h('article', { class: 'tnCard' }, photo(src), h('button', { class: 'tnOpen', 'aria-label': 'Détails : ' + title, onclick: open }), h('div', {}, h('small', {}, place), h('h2', {}, title), why && h('p', {}, why), button));
  };
  if (item.source === 'tv') {
    const channel = state.channels.find(c => c.number === item.number) || { number: item.number, name: item.channel, image: '' };
    const why = item.rating > 0 ? '★'.repeat(item.rating) + ' dans Télérama' : item.favorite ? 'Sur une de tes chaînes favorites' : '';
    const soon = !item.now && item.start > Date.now();
    return card(item.cover || item.image, item.title, [item.channel, (soon ? 'à ' : 'depuis ') + item.from, lasting(item.minutes)].join(', '), why, () => showSheet(channel, item),
      soon ? 'Me prévenir à ' + item.from : 'Mettre ' + item.channel, async b => {
        if (!soon) { closeTonight(); show('remote'); return tune(channel); }
        const granted = await platform('notifications').catch(() => true);
        if (!(await act('remind', { number: channel.number, title: item.title, start: item.start }, granted === false)).ok) return;
        if (granted === false) toast('C’est noté. Autorise les notifications pour recevoir le rappel.');
        b.textContent = 'Rappel noté';
        b.disabled = true;
      });
  }
  const f = item.film;
  const why = f.saved ? 'Tu l’avais gardé pour plus tard' : f.because ? 'Parce que tu aimes « ' + f.because + ' »' : f.vote ? 'Noté ' + String(f.vote).replace('.', ',') + ' sur 10' : '';
  return card(f.cover || f.poster, f.title, [item.service, f.kind === 'tv' ? 'série' : 'film', f.length].filter(Boolean).join(', '), why, () => filmSheet(f), 'Regarder sur ' + item.service, b => watchOn(f, { name: item.service, tv: item.tv }, b));
}

// ---- Images gardées
let myImages = [];
const imageKey = i => i.full || i.photo;
const imageKept = item => myImages.some(i => imageKey(i) === imageKey(item));
async function loadImages() { try { myImages = await call('images'); } catch { /* la prochaine fois */ } }
async function keepImage(item, on) {
  const { photo, full, name, label, text, credit, page, film, person } = item;
  if (!(await act('imageKeep', { item: JSON.parse(JSON.stringify({ photo, full, name, label, text, credit, page, film, person })), on })).ok) return false;
  await loadImages();
  if (tab === 'films') drawFilms();
  return true;
}
function imagesRow() {
  if (!myImages.length) return [];
  const box = h('div', { class: 'cards myImages' }, ...myImages.slice(0, 20).map((item, i) => h('button', { 'aria-label': 'Agrandir : ' + (item.name || 'image'), onclick: () => openViewer([...myImages], i, { from: n => box.children[n] }) },
    h('img', { src: item.photo || item.full, alt: '', loading: 'lazy', referrerPolicy: 'no-referrer' }))));
  return [h('div', { class: 'rowHead' }, h('h2', {}, 'Mes images'), h('button', { class: 'link', onclick: () => openViewer([...myImages], 0, { play: true, cast: true, from: n => box.children[n] }) }, 'Diaporama sur la TV')), box];
}
/** Lampes en couleur que l'on peut accorder à une image, dans la pièce de la TV. */
const glowable = () => state.home.ready && state.home.devices.some(d => d.light && d.colours && (!d.known || d.via === 'wifi') && (!state.home.follow.room || d.room === state.home.follow.room));
/** Couleur qui domine une image : la teinte la plus présente, sans compter les gris et les noirs. */
async function mainColour(url) {
  const img = new Image();
  const data = await call('imageData', { url });
  await new Promise((ok, no) => { img.onload = ok; img.onerror = () => no(new Error('Image illisible.')); img.src = data; });
  const canvas = h('canvas', { width: 36, height: 36 });
  const paint = canvas.getContext('2d', { willReadFrequently: true });
  paint.drawImage(img, 0, 0, 36, 36);
  const px = paint.getImageData(0, 0, 36, 36).data;
  const bins = Array.from({ length: 24 }, () => ({ weight: 0, x: 0, y: 0, s: 0 }));
  let total = 0;
  for (let i = 0; i < px.length; i += 4) {
    const [r, g, b] = [px[i] / 255, px[i + 1] / 255, px[i + 2] / 255];
    const top = Math.max(r, g, b), gap = top - Math.min(r, g, b);
    if (top < .15 || gap < .08) continue;
    const hue = 60 * (top === r ? ((g - b) / gap + 6) % 6 : top === g ? (b - r) / gap + 2 : (r - g) / gap + 4);
    const weight = gap * top, bin = bins[Math.floor(hue / 15) % 24];
    bin.weight += weight; bin.s += gap / top * weight; bin.x += Math.cos(hue * Math.PI / 180) * weight; bin.y += Math.sin(hue * Math.PI / 180) * weight;
    total += weight;
  }
  const best = bins.reduce((a, b) => (b.weight > a.weight ? b : a));
  if (total < 12) return { hue: 32, saturation: 35 }; // image grise ou sombre : un blanc chaud
  // Une lampe rend les couleurs plus pâles qu'un écran.
  return { hue: (Math.round(Math.atan2(best.y, best.x) * 180 / Math.PI) + 360) % 360, saturation: Math.min(100, Math.round(best.s / best.weight * 100 * 1.25)) };
}

// ---- Radio
const RADIO_TAGS = [['jazz', 'Jazz'], ['classical', 'Classique'], ['rock', 'Rock'], ['electro', 'Électro'], ['rap', 'Rap'], ['80s', 'Années 80'], ['news', 'Infos'], ['lounge', 'Calme']];
const SLEEP = 'arrete la radio';
let radioTitle = '', radioFor = '', radioFind = null; // { label, items, error }
const lastStation = { name: '', url: '' };
/** La radio en cours : lancée d'ici, ou depuis Zappette sur la TV. */
const radioOn = () => { const m = tvNow && tvNow.open && tvNow.music; return state.radio || (m && m.source === 'radio' && m.playing ? m.title : ''); };
const radioStop = () => (state.radio ? act('radioStop') : pilot({ do: 'music', key: 'toggle' }, true));
const nowStation = () => state.stations.find(s => s.name === radioOn()) || (lastStation.name === radioOn() ? lastStation : { name: radioOn(), url: '' });
const myStations = () => [...state.stations].sort((a, b) => !!b.favorite - !!a.favorite);
const stationLogo = s => (s.image && s.image !== 'none' ? plated(s) : h('i', { class: 'logo letter' }, (s.name || '?')[0].toUpperCase()));
async function playStation(s, el) {
  if (el) el.classList.add('busy');
  Object.assign(lastStation, { name: s.name, url: s.url });
  await act('radioPlay', { name: s.name, url: s.url });
  if (el) el.classList.remove('busy');
}
async function readTitle() {
  const name = state && state.radio;
  if (!name || tab !== 'radio' || document.hidden || setup) return;
  let title = '';
  try { title = await call('radioTitle'); } catch { return; }
  if (state.radio !== name) return;
  radioFor = name;
  if (title !== radioTitle) { radioTitle = title; if (tab === 'radio') renderRadio(); }
}
setInterval(readTitle, 20000);
async function sleepRadio(m) {
  for (const t of state.timers.filter(t => t.command === SLEEP)) await call('timerCancel', { id: t.id }).catch(() => {});
  if (m) await act('timer', { minutes: m, command: SLEEP }, true);
  if (m) toast('La radio s’arrêtera dans ' + left(Date.now() + m * 60000 - 1000) + '.');
}
function radioHero() {
  if (!radioOn()) return [h('div', { class: 'rdIdle' }, icon('radio'), h('p', {}, 'Choisis une radio : elle joue sur la TV et continue si tu fermes Zappette.'))];
  const s = nowStation();
  const list = myStations(), at = list.findIndex(x => x.name === s.name);
  const go = by => playStation(list[(at + by + list.length) % list.length]);
  const { volume, volumeMax } = state.tv;
  const percent = volumeMax > 0 ? Math.max(1, Math.round(volume * 100 / volumeMax)) : 0;
  const timer = state.timers.find(t => t.command === SLEEP);
  const own = at >= 0;
  return [h('div', { class: 'rdHero' }, h('div', { class: 'rdDisc' }, stationLogo(s)),
    h('h2', {}, s.name), h('p', { class: 'rdTitle' }, equalizer(), h('span', {}, radioTitle && radioFor === s.name ? radioTitle : 'En direct sur la TV')),
    h('div', { class: 'rdKeys' }, own && list.length > 1 && h('button', { class: 'round', 'aria-label': 'Radio précédente', onclick: () => go(-1) }, icon('left')),
      h('button', { class: 'round rdStop', 'aria-label': 'Arrêter la radio', onclick: () => radioStop() }, icon('stop')),
      own && list.length > 1 && h('button', { class: 'round', 'aria-label': 'Radio suivante', onclick: () => go(1) }, icon('right'))),
    percent > 0 && bigSlider('Volume', percent, 'dim', v => v + ' %', () => {}, v => act('volume', { percent: v }, true)),
    h('div', { class: 'rdSleep' }, h('span', {}, timer ? 'S’arrête dans ' + left(timer.at) : 'Arrêt programmé'),
      timer ? h('button', { class: 'chip', onclick: () => sleepRadio(0) }, 'Annuler') : h('div', { class: 'chips' }, ...[15, 30, 60, 90].map(m => h('button', { class: 'chip', onclick: () => sleepRadio(m) }, left(Date.now() + m * 60000 - 1000))))),
    own ? h('button', { class: 'chip', 'aria-pressed': String(!!s.favorite), onclick: () => act('saveStations', { items: state.stations.map(x => (x.name === s.name ? { ...x, favorite: !x.favorite } : x)) }, true) }, s.favorite ? '★ Favorite' : '☆ Mettre en favorite')
      : s.url && h('button', { class: 'chip', onclick: () => addStation(s) }, 'Ajouter à mes radios'))];
}
/** Ajoute une radio de l'annuaire, avec son logo s'il est lisible. */
async function addStation(s, el) {
  if (state.stations.some(x => x.name === s.name)) return toast(s.name + ' est déjà dans tes radios.');
  if (el) el.disabled = true;
  let image = '';
  try { const data = s.logo && await call('radioLogo', { url: s.logo }); if (data) image = await call('saveImage', { data: await plate(data, 198) }); } catch { /* une lettre la remplacera */ }
  if ((await act('saveStations', { items: [...state.stations, { name: s.name, url: s.url, image, favorite: false }] }, true)).ok) toast(s.name + ' est dans tes radios.');
  if (el) el.disabled = false;
}
let radioTurn = 0;
async function findRadio(query, tag, label) {
  const mine = ++radioTurn;
  radioFind = { label, tag, busy: true };
  renderRadio();
  let next;
  try { next = { label, tag, items: await call('radioSearch', { query, tag }) }; } catch (e) { next = { label, tag, error: e.message }; }
  if (mine !== radioTurn) return;
  radioFind = next;
  if (tab === 'radio') renderRadio();
}
function renderRadio() {
  const e = editState('stations', $('stationList'));
  refresh($('radioNow'), [radioOn(), state.stations, state.tv.volume, state.tv.volumeMax, state.timers.filter(t => t.command === SLEEP).map(t => left(t.at)), radioTitle, radioFor], radioHero);
  if (radioOn() && radioFor !== radioOn() && readTitle.asked !== radioOn()) { readTitle.asked = radioOn(); readTitle(); }
  refresh($('stationList'), [state.stations, radioOn(), e], () => myStations().map(s => {
    const now = !e && s.name === radioOn();
    return h('button', { class: 'tile rdTile' + (now ? ' now' : ''), 'aria-label': (e ? 'Modifier ' : now ? 'Arrêter ' : 'Écouter ') + s.name, onclick: b => (e ? edit('stations', state.stations.find(x => x.name === s.name)) : now ? radioStop() : playStation(s, b.currentTarget)) },
      stationLogo(s), h('span', {}, s.name), s.favorite && h('em', {}, '★'), now && equalizer());
  }));
  refresh($('radioTags'), [radioFind && radioFind.tag], () => RADIO_TAGS.map(([tag, label]) => h('button', { class: 'chip', 'aria-pressed': String(!!radioFind && radioFind.tag === tag), onclick: () => {
    $('radioInput').value = '';
    if (radioFind && radioFind.tag === tag) { radioTurn++; radioFind = null; return renderRadio(); }
    findRadio('', tag, label);
  } }, label)));
  refresh($('radioFound'), [radioFind, radioOn(), state.stations.map(s => s.name)], () => {
    if (!radioFind) return [];
    if (radioFind.busy) return [1, 2, 3].map(() => h('i', { class: 'item wait' }));
    if (radioFind.error) return [h('p', { class: 'hint' }, radioFind.error)];
    if (!radioFind.items.length) return [h('p', { class: 'hint' }, 'Aucune radio pour « ' + radioFind.label + ' ».')];
    return radioFind.items.map((s, i) => {
      const has = state.stations.some(x => x.name === s.name), now = s.name === radioOn();
      const logo = h('i', { class: 'logo letter' }, s.name[0].toUpperCase());
      if (s.logo && i < 14) call('radioLogo', { url: s.logo }).then(data => { if (data) { const img = h('img', { src: data, alt: '' }); img.decode().then(() => { logo.className = 'logo plated'; logo.replaceChildren(img); }, () => {}); } }).catch(() => {});
      return h('div', { class: 'item split' + (now ? ' now' : '') }, h('button', { onclick: b => (now ? radioStop() : playStation(s, b.currentTarget.parentElement)) }, logo, h('span', {}, s.name, h('small', {}, s.tags || s.country)), now && equalizer()),
        h('button', { class: 'round', 'aria-label': has ? s.name + ' est dans tes radios' : 'Ajouter ' + s.name, disabled: has, onclick: b => addStation(s, b.currentTarget) }, icon(has ? 'seen' : 'plus')));
    });
  });
}
$('radioForm').onsubmit = e => { e.preventDefault(); const q = $('radioInput').value.trim(); if (!q) return; $('radioInput').blur(); findRadio(q, '', q); };
$('radioInput').oninput = () => { if (!$('radioInput').value && radioFind && !radioFind.tag) { radioTurn++; radioFind = null; renderRadio(); } };
loadImages().then(() => { if (state && tab === 'films') drawFilms(); });

// ---- Zappette TV : l'appli installée sur la TV, pilotée d'ici
const TV_APP = 'fr.zappette.tv';
const TV_PAGES = [['accueil', 'Accueil'], ['maintenant', 'En ce moment'], ['soir', 'Ce soir'], ['demain', 'Demain soir'], ['grille', 'Grille'], ['pourtoi', 'Pour toi'], ['videos', 'YouTube'], ['musique', 'Musique'], ['platine', 'Platine'], ['photos', 'Photos'], ['diaporama', 'Diaporama'], ['meteo', 'Météo'], ['agenda', 'Agenda'], ['maison', 'Maison'], ['claude', 'Claude'], ['recherche', 'Recherche']];
let tvNow = null, tvSeen = 0, tvAsking = false, tvDrag = false, tvBusy = '';
const tvFilm = f => ({ kind: f.kind, id: f.id, title: f.title, poster: f.poster || '', cover: f.cover || '' });
const onTvPage = () => !document.hidden && !setup && (typeof quickOpen === 'function' && quickOpen() || tab === 'settings' && settingsPage === 'zappetteTv');
function openTvApp() { show('settings'); fromApps = true; openSettings('zappetteTv'); }
$('tvAppOpen').onclick = openTvApp;
/** Envoie une demande à l'appli de la TV, puis relit ce qu'elle montre. */
async function pilot(order, quiet) {
  tvBusy = order.do; drawTvNow(); tvHold(3000);
  const r = await act('pilot', order, quiet);
  tvBusy = ''; tvHold(400);
  setTimeout(readTv, 500);
  if (/^(music|scene)$/.test(order.do)) setTimeout(readTv, 1500); // Spotify met une seconde à dire le nouveau titre
  return r;
}
/** Une commande part : ce que la TV disait juste avant ne doit pas défaire ce que le doigt vient de changer. */
let tvHeld = 0, tvMissed = 0;
function tvHold(ms) { tvHeld = Date.now() + ms; tvAsking = 0; }
async function readTv() {
  if (Date.now() < tvHeld || tvAsking && Date.now() - tvAsking < 9000 || !onTvPage() && !beaming && !followReady()) return;
  const mine = tvAsking = Date.now();
  let said; try { said = await call('pilotState'); } catch (e) { said = { open: false, error: e.message }; }
  if (tvAsking !== mine) return; // une demande plus récente est partie
  tvAsking = false;
  // Une réponse perdue sur le Wi-Fi n'efface pas l'écran : il en faut trois de suite.
  if (!said.open && !said.ask && tvNow && tvNow.open && onTvApp() && ++tvMissed < 3) return;
  tvMissed = 0;
  const was = tvNow; tvNow = said; tvSeen = Date.now();
  tvChanged(was || {}, tvNow);
  followTv();
  if (onTvPage()) drawTvNow();
}
/** Ce qui a changé sur la TV périme ce que l'écran d'ici en montrait. */
function tvChanged(was, now) {
  const stale = key => { const d = roomData[key]; if (d && !d.busy) d.at = 0; };
  if (was.open && now.open && (was.player || {}).id !== (now.player || {}).id) { stale('mine'); if (room === 'videos') loadRoom(); }
  if (now.weather && was.weather && was.weather.city !== now.weather.city) { stale('weather'); if (room === 'meteo') loadRoom(); }
  if (was.open && now.open && was.evening !== now.evening) { homeAsked = 0; if (tab === 'home') readHome(); }
  if (tab === 'radio') renderRadio();
}
setInterval(readTv, 2000);
/** Le titre est arrivé au bout : le suivant joue déjà, on le demande sans attendre. */
let songEnd = 0;
setInterval(() => { const m = onTvPage() && tvNow && tvNow.music; if (m && m.playing && m.duration > 0 && m.progress + Date.now() - tvSeen > m.duration + 400 && Date.now() - songEnd > 1200) { songEnd = Date.now(); readTv(); } }, 300);
setInterval(() => { if (onTvPage() && tvNow && tvNow.player && tvNow.player.playing && !tvDrag) tvProgress(); }, 500);
listeners.pilotAsk = a => { toast('Sur la TV, vérifie le nombre ' + a.check + ' puis choisis « Autoriser ».'); };

const tvClock = s => { s = Math.max(0, Math.floor(s)); const two = n => String(n).padStart(2, '0'), hours = Math.floor(s / 3600); return (hours ? hours + ':' + two(Math.floor(s / 60) % 60) : Math.floor(s / 60)) + ':' + two(s % 60); };
const tvAt = () => { const p = tvNow.player; return Math.min(p.duration, p.at + (p.playing ? (Date.now() - tvSeen) / 1000 * (p.speed || 1) : 0)); };
function tvProgress() {
  const bar = $('tvBar'); if (!bar) return;
  bar.value = tvAt(); $('tvTime').textContent = tvClock(tvAt()) + ' sur ' + tvClock(tvNow.player.duration);
}
function drawTvNow() {
  drawQuick();
  const box = $('tvNow'); if (!box) return;
  const n = tvNow || {}, p = n.player, m = n.music;
  const evening = $('tvEvening');
  if (evening) { evening.hidden = !(n.open && n.house); evening.setAttribute('aria-checked', String(!!n.evening)); }
  refresh(box, [!!tvNow, n.open, n.ask, n.silent, n.error, n.page, n.title, tvBusy === 'pair', p && [p.id, p.title, p.playing, p.duration, p.speed, p.captions, p.next, p.trailer], m && [m.title, m.detail, m.playing, m.image, m.source]], () => {
    const key = (name, label, sign, order) => h('button', { class: 'round', 'aria-label': label, onclick: e => { pop(e.currentTarget); pilot(order, true); } }, icon(sign));
    const line = (image, title, detail, lit) => h('div', { class: 'nowHead' }, h('i', { class: 'tvPic' }, photo(image), icon('tv')), h('span', {}, h('b', {}, title), h('small', {}, detail)), lit && equalizer());
    if (!tvNow) return [line('', 'Zappette TV', 'Je regarde ce qu’elle montre…')];
    if (n.ask || tvBusy === 'pair') return [line('', 'Relier ce téléphone', tvBusy === 'pair' ? 'Sur la TV, vérifie le nombre ' + n.check + ' puis choisis « Autoriser ».' : 'La TV te demandera de l’autoriser, une seule fois.'),
      h('button', { class: 'wide main', disabled: tvBusy === 'pair', onclick: async () => { tvBusy = 'pair'; drawTvNow(); await act('pilotPair'); tvBusy = ''; readTv(); drawTvNow(); } }, tvBusy === 'pair' ? 'J’attends ta réponse sur la TV…' : 'Relier')];
    if (!n.open) return [line('', n.error ? 'La TV ne répond pas' : n.silent ? 'Zappette TV est à mettre à jour' : 'Pas à l’écran', n.error || (n.silent ? 'Pour la piloter, il faut la version 1.3 sur la TV.' : 'Tes menus marchent ici sans elle.')),
      !n.silent && !n.error && h('button', { class: 'wide main', onclick: e => { e.currentTarget.disabled = true; act('tvLaunch').then(() => { tvNow = null; drawTvNow(); readTv(); }); } }, 'Ouvrir sur la TV')];
    const page = (TV_PAGES.find(x => x[0] === n.page) || [, { programmes: 'Programmes', reglages: 'Réglages' }[n.page] || 'Accueil'])[1];
    if (p) {
      const speeds = [1, 1.25, 1.5, 2, .75];
      return [line(p.image, p.title || 'Vidéo', [p.trailer ? 'Bande-annonce' : p.channel, p.playing ? '' : 'en pause'].filter(Boolean).join(', '), p.playing),
        p.duration > 0 && h('div', { class: 'tvSeek' }, h('input', { type: 'range', id: 'tvBar', min: 0, max: p.duration, step: 1, value: tvAt(), 'aria-label': 'Position dans la vidéo', oninput: e => { tvDrag = true; $('tvTime').textContent = tvClock(e.target.value) + ' sur ' + tvClock(p.duration); }, onchange: async e => { p.at = +e.target.value; tvSeen = Date.now(); await pilot({ do: 'seek', at: p.at }, true); tvDrag = false; } }), h('small', { id: 'tvTime' }, tvClock(tvAt()) + ' sur ' + tvClock(p.duration))),
        h('div', { class: 'tvKeys' }, key('previous', 'Vidéo précédente', 'prev', { do: 'key', key: 'previous' }), key('back', 'Reculer de 10 secondes', 'rew', { do: 'key', key: 'back' }),
          h('button', { class: 'round big', 'aria-label': p.playing ? 'Pause' : 'Lecture', onclick: e => { pop(e.currentTarget); p.at = tvAt(); tvSeen = Date.now(); p.playing = !p.playing; pilot({ do: 'key', key: p.playing ? 'play' : 'pause' }, true); } }, icon(p.playing ? 'pause' : 'go')),
          key('forward', 'Avancer de 10 secondes', 'fwd', { do: 'key', key: 'forward' }), key('next', 'Vidéo suivante', 'next', { do: 'key', key: 'next' })),
        h('div', { class: 'chips' }, h('button', { class: 'chip', 'aria-pressed': String(p.speed !== 1), onclick: () => { p.speed = speeds[(speeds.indexOf(p.speed) + 1) % speeds.length]; pilot({ do: 'speed', value: p.speed }, true); } }, 'Vitesse ' + String(p.speed || 1).replace('.', ',')),
          h('button', { class: 'chip', 'aria-pressed': String(!!p.captions), onclick: () => { p.captions = !p.captions; pilot({ do: 'captions', on: p.captions }, true); } }, 'Sous-titres'), h('button', { class: 'chip', onclick: () => pilot({ do: 'stop' }) }, 'Fermer')),
        p.next && h('small', { class: 'tvNext' }, 'À suivre : ' + p.next)];
    }
    if (m) return [line(m.image, m.title, m.detail || 'Musique', m.playing),
      h('div', { class: 'tvKeys' }, m.source === 'spotify' && key('previous', 'Titre précédent', 'prev', { do: 'music', key: 'previous' }),
        h('button', { class: 'round big', 'aria-label': m.playing ? 'Pause' : 'Lecture', onclick: e => { pop(e.currentTarget); m.playing = !m.playing; pilot({ do: 'music', key: 'toggle' }, true); } }, icon(m.playing ? 'pause' : 'go')), m.source === 'spotify' && key('next', 'Titre suivant', 'next', { do: 'music', key: 'next' }))];
    return [line('', page, n.title ? '« ' + n.title + ' »' : 'À l’écran')];
  });
  if (p && !tvDrag) tvProgress();
}

/** Une vidéo trouvée sur le téléphone : la lire tout de suite, ou après celle en cours. */
function tvVideo(v) {
  const video = { id: v.id, title: v.title, channel: v.channel || '', length: v.length || '' };
  const send = add => { closeSheet(); pilot({ do: 'video', video, add }); };
  sheet(h('div', { class: 'cover' }, thumb(v.id)), h('h2', {}, v.title), h('p', { class: 'hint' }, 'Le lecteur de Zappette TV garde ta place et se pilote d’ici.'),
    h('button', { class: 'wide main', onclick: () => send(false) }, 'Lancer dans Zappette TV'), h('button', { class: 'wide', onclick: () => send(true) }, 'Ajouter à la suite'), h('button', { class: 'wide', onclick: () => videoHere(v) }, 'Lire sur ce téléphone'));
}

function tvApp() {
  const code = h('input', { autocomplete: 'off', autocapitalize: 'characters', spellcheck: false, placeholder: 'XXXXX-XXXXX', 'aria-label': 'Code affiché par la TV' });
  const input = h('input', { class: 'search calm', placeholder: 'Un film, une vidéo, une question…', autocomplete: 'off', enterKeyHint: 'search', 'aria-label': 'Chercher sur la TV' });
  const send = make => async () => { const text = input.value.trim(); if (!text) return input.focus(); input.blur(); if ((await pilot(make(text))).ok) input.value = ''; };
  const find = send(query => ({ do: 'search', query }));
  setTimeout(() => { drawTvNow(); readTv(); drawAccounts(); });
  return h('div', { class: 'tvApp' },
    h('div', { id: 'tvNow', class: 'appNow' }),
    h('form', { class: 'inline', onsubmit: e => { e.preventDefault(); find(); } }, input,
      h('button', { type: 'button', class: 'round', 'aria-label': 'Dicter', onclick: async () => { try { const text = await platform('speech'); if (text) { input.value = text; } } catch (e) { toast(e.message, true); } } }, icon('mic'))),
    h('div', { class: 'tvAsk' }, h('button', { class: 'key main', onclick: find }, icon('search'), 'Chercher'), h('button', { class: 'key', onclick: send(text => ({ do: 'ask', text })) }, icon('ai'), 'Claude'), h('button', { class: 'key', onclick: send(query => ({ do: 'video', query })) }, icon('go'), 'Vidéo')),
    h('button', { type: 'button', id: 'tvEvening', class: 'switch', role: 'switch', 'aria-checked': 'false', hidden: true, onclick: e => { const on = e.currentTarget.getAttribute('aria-checked') !== 'true'; e.currentTarget.setAttribute('aria-checked', String(on)); pilot({ do: 'evening', on }); } }, h('span', {}, 'Soirée film, lumières baissées'), h('i')),
    h('h3', {}, 'Afficher'),
    h('div', { class: 'tvPages' }, ...TV_PAGES.map(([id, name]) => h('button', { class: 'chip', onclick: async e => { const b = e.currentTarget; pop(b); b.disabled = true; await act('tvPage', { page: id }); b.disabled = false; setTimeout(readTv, 600); } }, name))),
    h('p', { class: 'hint' }, 'Tu peux aussi le dire : « cherche Miyazaki dans Zappette », « affiche la météo sur la TV », « demande à Claude un film court sur la TV ».'),
    h('button', { type: 'button', class: 'switch', role: 'switch', 'aria-checked': String(quickAuto()), onclick: e => { const on = !quickAuto(); quickAuto(on); e.currentTarget.setAttribute('aria-checked', String(on)); } }, h('span', {}, 'Montrer l’écran rapide dès que Zappette est sur la TV'), h('i')),
    h('button', { type: 'button', class: 'switch', role: 'switch', 'aria-checked': String(followOn()), onclick: e => { const on = !followOn(); followOn(on); e.currentTarget.setAttribute('aria-checked', String(on)); } }, h('span', {}, 'Suivre la TV : une vidéo qui démarre ouvre ses commandes ici'), h('i')),
    h('div', { class: 'group' }, h('h3', {}, 'Sur ce téléphone, sans la TV'), h('p', {}, 'YouTube, météo, agenda, photos et musique marchent aussi quand la TV est éteinte.'), h('div', { id: 'phoneAccounts', class: 'accounts' }),
      h('button', { class: 'wide', onclick: e => copyAccounts(e.currentTarget).then(() => drawAccounts()) }, 'Copier agenda et album depuis la TV')),
    h('div', { class: 'group' }, h('h3', {}, 'Envoyer tes réglages'),
      h('p', {}, 'Tes chaînes, tes favorites, tes lumières et tes films (abonnements, avis et clé TMDB). Si ton Mac est associé et allumé, la TV y trouvera aussi ses mises à jour et les réponses de Claude. Ouvre Zappette > Réglages sur la TV, laisse-les à l’écran, puis recopie le code affiché.'),
      h('label', { class: 'field' }, 'Code affiché par la TV', code),
      h('button', { class: 'wide', onclick: async e => { const b = e.currentTarget; if (!code.value.trim()) return code.focus(); b.disabled = true; if ((await act('tvSend', { code: code.value })).ok) code.value = ''; b.disabled = false; readTv(); } }, 'Envoyer à la TV')));
}
