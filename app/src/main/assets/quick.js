/* Zappette tab: every menu under the thumb, each function is only here. It also opens as soon as Zappette is on the TV.
   The menus never move; only the top card follows what the TV shows. */
const QUICK = [['maintenant', 'Programmes', 'programmes', 'jaune'], ['videos', 'YouTube', 'videos', 'rouge'], ['musique', 'Musique', 'musique', 'vert'], ['meteo', 'Météo', 'meteo', 'bleu'], ['agenda', 'Agenda', 'agenda', 'mandarine'], ['photos', 'Photos', 'photos', 'rose'], ['pourtoi', 'Films', 'pourtoi', 'mauve'], ['maison', 'Maison', 'maison', 'tilleul'], ['claude', 'Claude', 'claude', 'ivoire']];
/** The phone's own menus, then the screen opened by each menu already complete in the app. The others have their screen in rooms.js. */
const MORE = [['applis', 'Applis', 'applis', 'bleu'], ['radio', 'Radio', 'radio', 'rouge'], ['scenarios', 'Scénarios', 'scenarios', 'jaune']];
const VIEW_OF = { maintenant: 'channels', pourtoi: 'films', maison: 'home', applis: 'apps', radio: 'radio', scenarios: 'scenarios' };
const MENU_OF = Object.fromEntries(Object.entries(VIEW_OF).map(([menu, view]) => [view, menu]));
const QUICK_OF = { programmes: 'maintenant', platine: 'musique', diaporama: 'photos' };
const QUICK_NAMES = { accueil: 'Accueil', recherche: 'Recherche', reglages: 'Réglages', programmes: 'Programmes', platine: 'Platine', diaporama: 'Diaporama' };
let quickWas = null, quickWant = '', quickWantEnd, quickSeen = false, quickOwn = false, quickCall = false;
function quickOpen() { return tab === 'menus'; }
const onTvApp = () => !!state && state.tv.on && state.tv.app === TV_APP;
function quickAuto(on) {
  try { if (on !== undefined) localStorage.setItem('quick', on ? '' : 'non'); return localStorage.getItem('quick') !== 'non'; } catch { return true; }
}

/** Called on every state change: the screen arrives with Zappette TV and leaves when the TV moves on to something else. */
function quickState() {
  const here = onTvApp(), came = here && quickWas !== true;
  if (state.tv.link === 'CONNECTED') quickWas = here;
  if (quickState.live !== tvLive()) { quickState.live = tvLive(); if (quickOpen() && room) loadRoom(); } // the content changes source
  if (setup) return;
  if (came && quickAuto() && tab === 'remote' && !swipe.on && $('sheetBack').hidden && $('poster').hidden && !document.activeElement.matches('input, textarea')) { openMenus(); quickOwn = true; }
  if (quickOpen()) {
    if (here) quickSeen = true;
    else if (quickOwn && !room && quickSeen && state.tv.on && state.tv.app && !quickWant && !swipe.on) return show('remote'); // opened by hand, it only closes by hand
  }
  drawQuick();
}
/** Goes to a TV page. The menu lights up under the finger, without waiting for its answer. */
async function quickGo(page) {
  quickWant = page; clearTimeout(quickWantEnd); drawQuick();
  const r = await act('tvGo', { page }, true);
  if (quickWant === page) { quickWantEnd = setTimeout(() => { quickWant = ''; drawQuick(); }, r.ok ? 2500 : 0); }
  readTv();
  return r.ok;
}

function buildQuick(box) {
  const round = (label, sign, onclick, cls = '') => h('button', { class: 'round ' + cls, 'aria-label': label, onclick }, icon(sign));
  box.append(
    h('header', {}, h('button', { id: 'qkBack', class: 'round' }, icon('left')), h('div', {}, h('b', { id: 'qkRoom' }), h('strong', { id: 'qkName' }), h('span', { id: 'qkStatus' })),
      h('button', { id: 'qkFind', class: 'round', 'aria-label': 'Chercher', onclick: quickSearch }, icon('search')), round('Réglages de Zappette TV', 'sliders', openTvApp, 'qkOnly'), round('Montrer cet écran sur la TV', 'tvgo', e => { pop(e.currentTarget); beamToggle(); }, 'beam'), h('button', { id: 'qkPower', class: 'round power', 'aria-label': 'Allumer ou éteindre', onclick: () => act('power', {}, true) }, icon('power'))),
    h('div', { id: 'qkCard' }),
    h('div', { class: 'qkMenus', role: 'group', 'aria-label': 'Menus de la TV' }, ),
    h('div', { id: 'qkScenes', class: 'qkScenes' }));
}
function quickIcon(name) {
  const box = document.createElement('span');
  box.innerHTML = `<svg class="i" viewBox="0 0 24 24" aria-hidden="true"><use href="#q-${name}"/></svg>`; // name set in QUICK
  return box.firstChild;
}
const quickSky = (code, day = true) => {
  const star = day ? 'w-sun' : 'w-moon', use = (...l) => l.map(([id, t]) => `<use href="#${id}"${t ? ` transform="${t}"` : ''}/>`).join('');
  const box = document.createElement('span');
  box.innerHTML = `<svg viewBox="0 0 48 48" aria-hidden="true">${code <= 1 ? use([star]) : code === 2 ? use([star, 'translate(12 -4) scale(.75)'], ['w-cloud']) : code === 3 ? use(['w-grey', 'translate(14 -2) scale(.7)'], ['w-cloud']) : code < 50 ? use(['w-grey'], ['w-mist']) : code < 70 || code >= 80 && code < 85 ? use(['w-grey'], ['w-drops']) : code < 90 ? use(['w-grey'], ['w-flakes']) : use(['w-grey'], ['w-bolt'])}</svg>`;
  return box.firstChild;
};
const quickWords = code => code === 0 ? 'Ciel dégagé' : code === 1 ? 'Plutôt dégagé' : code === 2 ? 'Quelques nuages' : code === 3 ? 'Couvert' : code < 50 ? 'Brouillard' : code < 60 ? 'Bruine' : code < 68 ? 'Pluie' : code < 80 ? 'Neige' : code < 83 ? 'Averses' : code < 90 ? 'Averses de neige' : 'Orage';

/** Speak without leaving the screen: question and answer pass over it, and stay in the conversation. */
async function talkOver() {
  let text = '';
  try { text = (await platform('speech') || '').trim(); } catch (e) { return toast(e.message, true); }
  if (!text) return;
  if (busy) return toast('Attends la fin de la réponse en cours.', true);
  const answer = h('p', { class: 'story', id: 'overSaid' }, equalizer());
  sheet(h('h2', {}, '« ' + text + ' »'), answer, h('div', { class: 'tvAsk' }, h('button', { class: 'key main', onclick: talkOver }, icon('mic'), 'Parler'), h('button', { class: 'key', onclick: () => { closeSheet(); show('ai'); } }, icon('ai'), 'Conversation')));
  const said = await ask(text);
  answer.replaceChildren(tidy(said) || said || 'La réponse est dans la conversation.');
  readTv();
}

function quickSearch() {
  const there = tvLive() || beaming, input = h('input', { class: 'search', placeholder: 'Un film, une vidéo, une question…', autocomplete: 'off', enterKeyHint: 'search', 'aria-label': there ? 'Chercher sur la TV' : 'Chercher' });
  const send = (make, here) => () => { const text = input.value.trim(); if (!text) return input.focus(); closeSheet(); if (there) pilot(make(text)); else here(text); };
  const find = send(query => ({ do: 'search', query }), text => { show('films'); findFilms(text); });
  sheet(h('h2', {}, there ? 'Chercher sur la TV' : 'Chercher'), h('form', { class: 'inline', onsubmit: e => { e.preventDefault(); find(); } }, input),
    h('div', { class: 'tvAsk' }, h('button', { class: 'key main', onclick: find }, icon(there ? 'search' : 'film'), there ? 'Chercher' : 'Films'), h('button', { class: 'key', onclick: send(text => ({ do: 'ask', text }), askClaude) }, icon('ai'), 'Claude'), h('button', { class: 'key', onclick: send(query => ({ do: 'video', query }), text => { openRoom('videos'); findRoomVideos(text); }) }, icon('go'), 'Vidéo')));
}

function drawQuick() {
  if (!state || !$('room')) return;
  const n = tvNow || {}, tv = state.tv, asleep = tv.link === 'CONNECTED' && !tv.on, here = onTvApp() || n.open;
  const page = quickWant || (here ? n.page || '' : ''), lit = !quickWant && here && n.player && !n.player.mini ? 'videos' : QUICK_OF[page] || page;
  for (const b of $('quick').querySelectorAll('[data-page]')) { b.classList.toggle('on', b.dataset.page === lit); b.setAttribute('aria-pressed', String(b.dataset.page === lit)); }
  $('quick').classList.toggle('asleep', asleep);
  const name = (QUICK.find(x => x[0] === lit) || [])[1], title = QUICK_NAMES[page] || name || '';
  const where = tv.name || tv.model || 'TV';
  $('qkName').textContent = where;
  $('qkStatus').textContent = tv.link !== 'CONNECTED' ? status(tv) : asleep ? 'En veille' : quickWant && !here ? 'Ouverture sur la TV…' : !here ? tv.appName || 'Allumée' : n.player ? 'Vidéo ' + (n.player.playing ? 'en lecture' : 'en pause') : title ? 'Page ' + title : 'Zappette à l’écran';
  const p = here && !quickWant ? n.player : null, m = here || n.here ? n.music : null, w = n.weather;
  const kind = !here && m && !quickWant ? 'music' : asleep ? 'asleep' : !here ? (quickWant || quickCall ? 'coming' : 'away') : n.ask || tvBusy === 'pair' ? 'ask' : p ? 'video' : page === 'meteo' && w ? 'meteo' : m && !['programmes', 'maintenant', 'agenda', 'maison', 'photos', 'diaporama', 'videos'].includes(page) ? 'music' : 'page';
  refresh($('qkCard'), [kind, kind === 'video' ? [p.id, p.title, p.channel, p.playing, p.speed, p.duration] : kind === 'music' ? [here, m.device, m.title, m.detail, m.playing, m.image, m.source, tvWide('platine')] : kind === 'meteo' ? w : kind === 'ask' ? [tvBusy, n.check] : kind === 'away' ? [tv.appName, tvReady()] : [page, n.evening, n.house, n.silent]], () => {
    $('qkCard').dataset.kind = kind;
    const text = (big, small) => h('div', { class: 'qkSay' }, h('b', {}, big), h('span', {}, small));
    const key = (label, sign, order, cls = '') => h('button', { class: 'round ' + cls, 'aria-label': label, onclick: e => { pop(e.currentTarget); order(); } }, icon(sign));
    const chips = (...l) => h('div', { class: 'qkChips' }, ...l.filter(Boolean).map(([label, onclick, on]) => h('button', { 'aria-pressed': String(!!on), onclick }, label)));
    const pages = (...l) => chips(...l.map(([id, label]) => [label, () => quickGo(id), page === id]));
    if (kind === 'asleep') return [text('La TV dort', 'Tout marche ici sans elle. Le bouton TV, en haut, l’allume.'), icon('power')];
    if (kind === 'coming') return [text('J’ouvre Zappette', 'Encore un instant.'), equalizer()];
    if (kind === 'away') return [text(!tvReady() ? 'Sans la TV' : tv.appName || 'Zappette n’est pas à l’écran', tvReady() ? 'Touche un menu, il s’ouvre ici.' : 'Elle ne répond pas, mais tes menus marchent ici.'), tvReady() && chips(['Ouvrir Zappette sur la TV', async () => { quickCall = true; drawQuick(); if (!beaming) await beamToggle(); quickCall = false; drawQuick(); }, true])];
    if (kind === 'ask') return [text(tvBusy === 'pair' ? 'Vérifie : ' + n.check : 'Relie ce téléphone', tvBusy === 'pair' ? 'Si la TV montre ce nombre, choisis « Autoriser ».' : 'Une seule fois, pour commander musique et vidéos.'),
      tvBusy !== 'pair' && chips(['Relier', async () => { tvBusy = 'pair'; drawTvNow(); await act('pilotPair'); tvBusy = ''; await readTv(); drawTvNow(); }, true])];
    if (kind === 'video') {
      const speeds = [1, 1.25, 1.5, 2, .75], jump = by => { p.at = Math.max(0, tvAt() + by); tvSeen = Date.now(); pilot({ do: 'key', key: by < 0 ? 'back' : 'forward' }, true); };
      return [photo(p.image), roomDoor('videos'), text(p.title || 'Vidéo', p.trailer ? 'Bande-annonce' : p.channel || 'YouTube'), h('div', { class: 'qkBar' }, h('i', { id: 'qkBar' })),
        h('div', { class: 'qkRow' }, key('Reculer de 10 secondes', 'rew', () => jump(-10)), key('Vidéo précédente', 'prev', () => pilot({ do: 'key', key: 'previous' }, true)),
          key(p.playing ? 'Pause' : 'Lecture', p.playing ? 'pause' : 'go', () => { p.at = tvAt(); tvSeen = Date.now(); p.playing = !p.playing; pilot({ do: 'key', key: p.playing ? 'play' : 'pause' }, true); }, 'big'),
          key('Vidéo suivante', 'next', () => pilot({ do: 'key', key: 'next' }, true)), key('Avancer de 10 secondes', 'fwd', () => jump(10)),
          h('button', { class: 'round speed', 'aria-label': 'Vitesse de lecture', onclick: () => { p.speed = speeds[(speeds.indexOf(p.speed) + 1) % speeds.length]; pilot({ do: 'speed', value: p.speed }, true); } }, '×' + String(p.speed || 1).replace('.', ',')))];
    }
    if (kind === 'music') {
      const own = m.source === 'spotify';
      return [h('i', { class: 'qkCover' }, photo(m.image), quickIcon('musique')), roomDoor('musique'), text(m.title, musicLine(m)), h('div', { class: 'qkBar' }, h('i', { id: 'qkBar' })),
        h('div', { class: 'qkRow' }, own && key('Lecture aléatoire', 'shuffle', () => pilot({ do: 'music', key: 'shuffle' }, true)), own && key('Titre précédent', 'prev', () => pilot({ do: 'music', key: 'previous' }, true)),
          key(m.playing ? 'Pause' : 'Lecture', m.playing ? 'pause' : 'go', () => { m.playing = !m.playing; pilot({ do: 'music', key: 'toggle' }, true); }, 'big'),
          own && key('Titre suivant', 'next', () => pilot({ do: 'music', key: 'next' }, true)), here && key(tvWide('platine') ? 'Réduire la platine sur la TV' : 'Platine en grand sur la TV', tvWide('platine') ? 'small' : 'full', () => wideGo('platine'), tvWide('platine') ? 'wideOn' : ''))];
    }
    const day = (place, i) => () => { pilot({ do: 'day', page: place, day: i }, true); for (const b of $('qkCard').querySelectorAll('.qkChips button')) b.setAttribute('aria-pressed', 'false'); };
    const dayWord = i => i === 0 ? 'Auj.' : new Date(Date.now() + i * 864e5).toLocaleDateString('fr-FR', { weekday: 'short' }).replace(/^./, c => c.toUpperCase());
    if (kind === 'meteo') return [h('b', { class: 'qkDeg' }, w.temp + '°'), text(quickWords(w.code), w.city + (w.days[0] ? ', de ' + w.days[0].min + '° à ' + w.days[0].max + '°' : '')), quickSky(w.code, w.day),
      h('div', { class: 'qkDays' }, ...w.days.slice(0, 6).map((d, i) => h('button', { onclick: e => { pop(e.currentTarget); day('meteo', i)(); } }, h('small', {}, dayWord(i)), quickSky(d.code), h('b', {}, d.max + '°'))))];
    if (page === 'agenda') return [text('Agenda', 'Va droit à un jour sur la TV.'), chips(...[0, 1, 2, 3, 4].map(i => [dayWord(i), day('agenda', i)]))];
    if (['programmes', 'maintenant', 'soir', 'demain', 'grille'].includes(page)) return [text('Programmes', 'Choisis le moment.'), pages(['maintenant', 'Là'], ['soir', 'Ce soir'], ['demain', 'Demain'], ['grille', 'Grille'])];
    if (page === 'photos' || page === 'diaporama') return [text(page === 'photos' ? 'Photos' : 'Diaporama', page === 'photos' ? 'Ton album sur la TV.' : 'Balaye le pavé pour changer de photo.'), pages(['photos', 'Album'], ['diaporama', 'Diaporama'])];
    if (page === 'maison') return [text('Maison', n.house ? 'Lumières et interrupteurs.' : 'Envoie d’abord tes lumières à la TV.'), n.house && chips([n.evening ? 'Rallumer les lumières' : 'Soirée film', () => { n.evening = !n.evening; pilot({ do: 'evening', on: n.evening }); drawQuick(); }, n.evening])];
    if (page === 'videos') return [text('YouTube', 'Cherche une vidéo, elle démarre sur la TV.'), chips(['Chercher', quickSearch, true], m && [m.playing ? 'Pause musique' : 'Musique', () => pilot({ do: 'music', key: 'toggle' }, true)])];
    if (page === 'claude' || page === 'recherche') return [text(page === 'claude' ? 'Claude' : 'Recherche', 'Écris ta demande ici, la réponse va sur la TV.'), chips(['Écrire', quickSearch, true])];
    return [text(title || 'Zappette est là', n.silent ? 'Mets Zappette à jour sur la TV pour tout commander.' : 'Touche un menu, il s’ouvre ici.'), pages(['accueil', 'Accueil'], ['recherche', 'Recherche'], ['soir', 'Ce soir'])];
  });
  refresh($('qkScenes'), [state.scenarios, state.scenario], () => { const l = [...state.scenarios.filter(s => scenarioOn(s) && !SCENES.includes(s.name)), ...SCENES.map(name => state.scenarios.find(s => s.name === name)).filter(Boolean)].map(sceneButton); return [...l, h('button', { class: 'order', 'aria-label': 'Organiser les menus', onclick: arrangeSheet }, icon('grip'), !l.length && 'Organiser les menus')]; });
  $('qkFind').setAttribute('aria-label', tvLive() || beaming ? 'Chercher sur la TV' : 'Chercher');
  quickBar(); drawRoom();
}
const SCENES = ['Matin', 'Bonne nuit']; // another one joins them while it is active, to go back with a tap
/** Is this scenario the active one? Here and not in scenarios.js: the first state may arrive before that file. */
const scenarioOn = s => !!state.scenario && !state.scenario.draft && state.scenario.name === s.name;
const sceneButton = s => h('button', { style: `--c:var(--${s.color || 'jaune'})`, 'aria-pressed': String(scenarioOn(s)), 'aria-label': s.name + (scenarioOn(s) ? ', actif : revenir comme avant' : ''), onclick: async e => { pop(e.currentTarget); await tapScenario(s); readTv(); } }, icon(scenarioOn(s) ? 'backtv' : s.icon || 'go'), h('span', {}, s.name));
function quickBar() {
  const bar = $('qkBar'); if (!bar || !tvNow) return;
  const p = tvNow.player, m = tvNow.music;
  const part = p && p.duration ? tvAt() / p.duration : m && m.duration ? Math.min(m.duration, m.progress + (m.playing ? Date.now() - tvSeen : 0)) / m.duration : 0;
  bar.style.transform = `scaleX(${part})`;
}
setInterval(() => { if (quickOpen() && !document.hidden) quickBar(); }, 1000);

// ---- The phone follows the TV

let followed = false, followOwn = '';
function followOn(on) { try { if (on !== undefined) localStorage.setItem('follow', on ? '' : 'non'); return localStorage.getItem('follow') !== 'non'; } catch { return true; } }
/** What it takes to watch the TV even outside its screens: it shows Zappette and this phone is already approved there. */
const followReady = () => !document.hidden && !setup && followOn() && onTvApp() && state.pilot;
/** A video starting on the TV opens its controls here, once. Never over what the person is doing. */
function followTv() {
  const p = tvNow && tvNow.player;
  if (!p) {
    if (!onTvApp() || tvNow && tvNow.open) {
      followed = false;
      // What opened by itself closes by itself, if the person has not touched it.
      const own = followOwn; followOwn = '';
      if (own && quickOpen() && room === 'videos' && !roomSub) { leaveRoom(); if (own === 'keys') show('remote'); }
    }
    return;
  }
  if (followed) return;
  followed = true;
  if (!followOn() || setup || !$('sheetBack').hidden || !$('poster').hidden || document.activeElement.matches('input, textarea, select')) return;
  if (swipe.on || (quickOpen() ? room : tab !== 'remote')) return;
  const own = quickOpen() ? 'menus' : 'keys';
  openRoom('videos'); followOwn = own;
}
$('quick').addEventListener('pointerdown', () => { followOwn = ''; }, true);

// ---- The Zappette tab

/** The menu grid, without resuming the previous screen. */
function openMenus() {
  if (quickOpen()) { if (room) leaveRoom(); return; }
  room = ''; roomSub = null; quickSeen = onTvApp(); quickWant = '';
  show('menus');
}
/** The Zappette tab returns to its page as it was left; tapped again, or after half an hour, it shows all the menus. */
function tapMenus() {
  if (homeOf(tab) === 'menus' && tab !== 'settings' || Date.now() - menusAt > 18e5) return openMenus();
  show(menuView || 'menus');
}
/** TV page showing the same thing as this phone screen. */
const twinPage = view => (view === 'channels' ? { tonight: 'soir', grid: 'grille' }[state.channelView] || 'maintenant' : view === 'films' ? 'pourtoi' : view === 'home' ? 'maison' : '');
/** Already complete screens take the frame of the others: their title and filters move up into the shared header. */
const bands = Object.keys(MENU_OF).map(view => {
  const head = document.querySelector('#view-' + view + ' .head'), next = head.nextElementSibling, band = h('div', { class: 'band', 'data-band': view });
  band.append(head);
  if (next.matches('.segments, #filmForm')) band.append(next);
  return band;
});
