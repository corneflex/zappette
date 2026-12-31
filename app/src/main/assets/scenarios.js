// Scenarios: the list, the editor, and the drafts Claude writes. The actions and their fields are described in docs/scenarios.md.

const SCENARIO_ASK = /^(?:s.il te pla[iî]t,? )?(?:peux-tu |tu peux |je veux |je voudrais )?(?:cr[ée]{1,2}r?|invente[rz]?|compose[rz]?|pr[ée]pare[rz]?|fais|faire|[ée]cri[st]?|[ée]crire|ajoute[rz]?)(?:[- ]moi)? (?:un |le |mon )(?:nouveau )?sc[ée]nario\b/i;
const SCN_ICONS = ['film', 'sun', 'moon', 'music', 'bulb', 'tv', 'game', 'book', 'party', 'food', 'heart', 'home'];
const SCN_COLOURS = ['jaune', 'mandarine', 'rouge', 'rose', 'mauve', 'bleu', 'vert', 'tilleul'];
const SCN_ICON_WORDS = { film: 'Film', sun: 'Soleil', moon: 'Lune', music: 'Musique', bulb: 'Lumière', tv: 'TV', game: 'Jeu', book: 'Livre', party: 'Fête', food: 'Repas', heart: 'Cœur', home: 'Maison' };
const SCN_KEYS = { PLAY: ['Lecture', 'play'], PAUSE: ['Pause', 'pause'], HOME: ['Accueil de la TV', 'home'], BACK: ['Retour', 'back'], CHANNEL_UP: ['Chaîne suivante', 'up'], CHANNEL_DOWN: ['Chaîne précédente', 'down'] };
const SCN_PAGES = { matin: 'Page Matin', accueil: 'Accueil de Zappette', maintenant: 'Programmes en cours', soir: 'Programmes de ce soir', grille: 'Grille des programmes', meteo: 'Météo', agenda: 'Agenda', musique: 'Musique', platine: 'Platine en grand', photos: 'Photos', diaporama: 'Diaporama', pourtoi: 'Films pour toi', videos: 'Vidéos', maison: 'Maison' };
const SCN_MOST = 30;
const copyOf = o => JSON.parse(JSON.stringify(o));

// ---- Starting, and going back

const scenarioOn = s => !!state.scenario && !state.scenario.draft && state.scenario.name === s.name;
/** A tap starts; on the active scenario, it gives everything back as it was, even while its steps are still running. */
const tapScenario = s => (scenarioOn(s) ? act('scenarioUndo') : act('scenario', { name: s.name }));

// ---- The list

/** The draft left unsaved in the editor. It survives a restart. */
function scnKept(draft) {
  try {
    if (draft === null) localStorage.removeItem('scenarioDraft');
    else if (draft) localStorage.setItem('scenarioDraft', JSON.stringify(draft));
    return JSON.parse(localStorage.getItem('scenarioDraft'));
  } catch { return null; }
}
function renderScenarios() {
  const kept = scnKept();
  refresh($('scenarioList'), [state.scenarios, state.scenario, kept && [kept.name, kept.actions.length]], () => {
    const card = (cls, colour, sign, name, detail, onclick, ...keys) => h('div', { class: 'scnCard' + cls, style: `--c:var(--${colour})` }, h('button', { class: 'scnGo', onclick }, h('i', {}, icon(sign)), h('span', {}, h('b', {}, name), h('small', {}, detail))), ...keys);
    return [
      state.scenario && state.scenario.draft && card(' on', 'rose', 'backtv', 'Essai en cours', 'Touche pour remettre comme avant.', () => act('scenarioUndo')),
      kept && card(' kept', 'mandarine', 'pencil', kept.name || 'Brouillon sans nom', 'Pas encore enregistré. Touche pour reprendre.', () => scnOpen(kept), h('button', { class: 'round', 'aria-label': 'Jeter le brouillon', onclick: () => { scnKept(null); renderScenarios(); toast('Brouillon jeté.'); } }, icon('minus'))),
      ...state.scenarios.map(s => {
        const on = scenarioOn(s), running = on && state.scenario.running;
        const el = card((on ? ' on' : '') + (running ? ' running' : '') + (s.actions.some(a => !['lights', 'cinema', 'wait'].includes(a.do)) ? ' needsTv' : ''), s.color || 'bleu', s.icon || 'go', s.name, running ? 'En cours… Touche pour arrêter et revenir.' : on ? 'Actif. Touche pour revenir comme avant.' : s.summary, () => tapScenario(s),
          h('button', { class: 'round', 'aria-label': 'Modifier ' + s.name, onclick: () => scnEdit(s) }, icon('pencil')), h('button', { class: 'round', 'aria-label': 'Programmer ' + s.name, onclick: () => planSheet(s) }, icon('clock')));
        el.querySelector('.scnGo').setAttribute('aria-pressed', String(on));
        return el;
      }),
      !state.scenarios.length && h('p', { class: 'hint' }, 'Un scénario fait plusieurs choses d’un seul geste : baisser les lumières, ouvrir Netflix, régler le son. Un second appui remet tout comme avant.'),
    ];
  });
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

// ---- An action in words and in colour

const TINT_WORDS = [[14, 'rouge'], [42, 'orange'], [68, 'jaune'], [155, 'vert'], [195, 'turquoise'], [250, 'bleu'], [295, 'violet'], [345, 'rose'], [360, 'rouge']];
const tintWord = (hue, saturation) => (saturation < 15 ? 'blanc' : TINT_WORDS.find(([to]) => hue <= to)[1]);
const whiteWord = v => (v < 20 ? 'blanc très chaud' : v < 40 ? 'blanc chaud' : v < 62 ? 'blanc neutre' : v < 82 ? 'blanc froid' : 'blanc très froid');
const cap = t => t[0].toUpperCase() + t.slice(1);
const afterWord = m => (m < 60 ? m + ' min' : Math.floor(m / 60) + ' h' + (m % 60 ? ' ' + String(m % 60).padStart(2, '0') : ''));
function scnWho(a) {
  if (a.room) return a.room;
  if (!a.ids) return 'Toutes les lumières';
  const names = a.ids.map(id => state.home.devices.find(d => d.id === id)).filter(Boolean).map(d => d.name);
  return !names.length ? 'Appareil absent' : names.length < 4 ? names.join(', ') : names.slice(0, 2).join(', ') + ' et ' + (names.length - 2) + ' autres';
}
function scnSet(s) {
  if (s.on === false) return 'Éteindre';
  if (s.on) return 'Allumer';
  if (s.mood) return 'Ambiance ' + MOODS.find(m => m.key === s.mood).name.toLowerCase();
  const level = s.bright ? s.bright + ' %' : '';
  return cap(['hue' in s ? tintWord(s.hue, s.saturation) : 'warmth' in s ? whiteWord(s.warmth) : '', level].filter(Boolean).join(', '));
}
const scnGlow = s => (s.on === false ? 'var(--touche-on)' : 'hue' in s ? `hsl(${s.hue} ${Math.max(35, s.saturation)}% ${75 - s.saturation * .13}%)` : 'warmth' in s ? `color-mix(in srgb, #ffbe6b ${100 - s.warmth}%, #d3e6ff)`
  : { disco: '#ff8fd0', cycle: '#b9a0ff', sunset: '#ff9c78', ocean: '#6fcfe6', night: '#a8713f', dim: '#e79a4a' }[s.mood] || 'var(--jaune)');
/** [icon, colour, title, detail] */
function scnFace(a) {
  switch (a.do) {
    case 'lights': { const one = a.ids && a.ids.length === 1 && state.home.devices.find(d => d.id === a.ids[0]); return [one && !one.light ? 'plug' : 'bulb', scnGlow(a.set), scnWho(a), scnSet(a.set)]; }
    case 'cinema': return ['film', 'var(--mandarine)', 'Ambiance cinéma', a.room || 'Toutes les lumières allumées'];
    case 'power': return ['power', a.on ? 'var(--vert)' : 'var(--rouge)', a.on ? 'Allumer la TV' : 'Éteindre la TV', 'TV'];
    case 'channel': return ['antenna', 'var(--bleu)', a.name || 'Chaîne ' + a.number, 'Chaîne ' + a.number];
    case 'app': return ['apps', 'var(--bleu)', a.name || a.pkg, 'Ouvrir l’appli'];
    case 'page': return ['tv', 'var(--bleu)', SCN_PAGES[a.page] || a.page, 'Afficher sur la TV'];
    case 'key': return [(SCN_KEYS[a.key] || [])[1] || 'remote', 'var(--bleu)', (SCN_KEYS[a.key] || [a.key])[0], 'Touche de la télécommande'];
    case 'video': return ['go', 'var(--rouge)', a.title || a.query || 'Vidéo', a.url ? 'Vidéo YouTube' : 'Première vidéo trouvée sur YouTube'];
    case 'radio': return ['radio', 'var(--rose)', a.stop ? 'Arrêter la radio' : a.name, 'Radio'];
    case 'music': return ['music', 'var(--vert)', a.stop ? 'Mettre la musique en pause' : a.name || 'Musique', a.stop ? 'Spotify' : a.on === 'phone' ? 'Spotify, sur le téléphone' : 'Spotify, sur la TV'];
    case 'volume': return ['speaker', 'var(--rose)', 'Volume à ' + a.level + ' %', 'Son de la TV'];
    case 'mute': return ['mute', 'var(--rose)', a.on ? 'Couper le son' : 'Remettre le son', 'Son de la TV'];
    case 'wait': return ['clock', 'var(--brume)', 'Attendre', a.seconds + ' seconde' + (a.seconds > 1 ? 's' : '')];
    default: return ['keyboard', 'var(--tilleul)', cap(a.text || '…'), 'Ordre écrit'];
  }
}

// ---- The editor. It lives in a sheet; choices open over it and Back returns to it, as it was.

/** What is being written: { name, icon, color, actions, was: name of the saved scenario, note, problems, back: the version before Claude's change or before resuming }. */
let scn = null;
let scnAt = -1; // the step being changed, -1 for a new one
let scnParts = null;
const scnPlain = d => ({ name: d.name.trim(), icon: d.icon || '', color: d.color || '', actions: d.actions });
const scnFrom = s => ({ ...copyOf(scnPlain(s)), was: s.name });
const scnShown = () => !!scn && !$('sheetBack').hidden && $('sheetBack').className !== 'closing' && (sheetName === 'scenario' || sheetPile.some(p => p.name === 'scenario'));

function scnEdit(s) {
  const kept = scnKept();
  // Its own unsaved changes come back, with a way to drop them.
  if (kept && kept.was === s.name) return scnOpen({ ...kept, note: 'Tes changements non enregistrés sont repris.', problems: [], back: scnFrom(s) });
  scnReplace(scnFrom(s));
}
/** Opens a new draft. Another one waiting is never lost without asking. */
function scnReplace(draft, dirty) {
  const kept = scnKept(), open = () => { scnKept(null); scnOpen(draft, dirty); };
  if (!kept) return open();
  sheet(h('h2', {}, 'Un brouillon t’attend'), h('p', { class: 'hint' }, `« ${kept.name || 'Sans nom'} » n’est pas enregistré. Tu peux le finir d’abord, ou le jeter.`),
    h('button', { class: 'wide main', onclick: () => scnOpen(kept) }, 'Reprendre le brouillon'), h('button', { class: 'wide danger', onclick: open }, 'Le jeter et continuer'));
}
function scnSheet(name, ...nodes) { sheetNext = name; sheet(...nodes); $('sheet').classList.add('scn'); }
function scnHome() { while (sheetName !== 'scenario' && sheetPile.length) sheetBack(); }
const scnSame = (a, b) => !!b && JSON.stringify(scnPlain(a)) === JSON.stringify(scnPlain(b));
const scnSaved = d => state.scenarios.find(s => s.name === d.was);
/** Keeps every change as a draft, unless there is nothing to lose. */
function scnChanged() {
  const nothing = scn.was ? scnSame(scn, scnSaved(scn)) : !scn.name.trim() && !scn.actions.length;
  scnKept(nothing ? null : { ...scnPlain(scn), was: scn.was }); drawScenario(); renderScenarios();
}

function scnOpen(draft, dirty) {
  scn = { note: '', problems: [], ...copyOf(draft) };
  const face = h('button', { class: 'scnFace', 'aria-label': 'Icône et couleur', onclick: scnStyle });
  const name = h('input', { class: 'calm', value: scn.name, maxLength: 60, placeholder: 'Nom du scénario', 'aria-label': 'Nom du scénario', autocomplete: 'off', enterKeyHint: 'done', oninput: () => { scn.name = name.value; scnChanged(); }, onkeydown: e => { if (e.key === 'Enter') name.blur(); } });
  const note = h('div', {}), steps = h('div', { class: 'scnSteps' });
  const tryIt = h('button', { class: 'wide', onclick: scnTry }), save = h('button', { class: 'wide main', onclick: scnSave }, 'Enregistrer');
  const more = h('div', { class: 'scnRow' }, h('button', { class: 'wide', onclick: scnCopy }, 'Dupliquer'), h('button', { class: 'wide danger', onclick: scnDelete }, scn.was ? 'Supprimer' : 'Jeter'));
  const ai = h('button', { class: 'scnAi', onclick: () => scnAsk(scn.actions.length > 0) }, icon('ai'), h('span', {}));
  scnParts = { face, name, note, steps, tryIt, save, ai, more, shown: '' };
  sheetPile = []; sheetName = '';
  scnSheet('scenario', h('div', { class: 'scnHead' }, face, name), note, steps, h('button', { class: 'scnAdd', onclick: () => scnFamilies() }, icon('plus'), 'Ajouter une étape'),
    ai, more, h('div', { class: 'scnFoot' }, tryIt, save));
  if (dirty) scnChanged(); else drawScenario();
}
/** Redraws the open editor. Called on every state change too: the trial button follows the active scenario. */
function drawScenario() {
  if (!scnShown()) return;
  const { face, name, note, steps, tryIt, ai, more } = scnParts, trial = !!state.scenario && state.scenario.draft;
  const key = JSON.stringify([scnPlain(scn), scn.note, scn.problems, !!scn.back, trial, state.home.devices.map(d => d.name)]);
  if (key === scnParts.shown || steps.querySelector('.held')) return;
  scnParts.shown = key;
  face.style.setProperty('--c', `var(--${scn.color || 'bleu'})`); face.replaceChildren(icon(scn.icon || 'go'));
  if (name.value !== scn.name && document.activeElement !== name) name.value = scn.name;
  note.className = scn.note || scn.problems.length ? 'scnNote' : '';
  note.hidden = !note.className;
  note.replaceChildren(...[scn.note && h('p', {}, scn.note), ...scn.problems.map(p => h('p', { class: 'warn' }, p)), scn.back && h('button', { onclick: () => { const back = scn.back; scnOpen(back, true); } }, 'Revenir à la version d’avant')].filter(Boolean));
  const move = (from, to) => { scn.actions.splice(to, 0, ...scn.actions.splice(from, 1)); scnChanged(); };
  steps.replaceChildren(...(scn.actions.length ? scn.actions.map((a, i) => {
    const [sign, colour, title, detail] = scnFace(a);
    return h('div', { class: 'rmTune next scnStep' }, h('span', { style: `--c:${colour}` }, icon(sign)),
      h('button', { class: 'scnWhat', 'aria-label': `Étape ${i + 1} : ${title}, ${detail}. Modifier`, onclick: () => { scnAt = i; scnForms[a.do](a); } }, h('b', {}, title), h('small', {}, detail)),
      a.do !== 'wait' && h('button', { class: 'scnWhen' + (a.after ? ' set' : ''), 'aria-label': a.after ? 'Après ' + afterWord(a.after) + '. Changer' : 'Tout de suite. Changer', onclick: () => scnWhen(i) }, icon('clock'), a.after && '+ ' + afterWord(a.after)),
      h('button', { class: 'rmGrip', 'aria-label': 'Déplacer l’étape ' + (i + 1), onpointerdown: e => grabLine(e, $('sheet'), () => { const r = $('sheet').getBoundingClientRect(); return [r.top + 30, Math.min(innerHeight, r.bottom) - 90]; }, move),
        onkeydown: e => { const by = { ArrowUp: -1, ArrowDown: 1 }[e.key]; if (!by || !scn.actions[i + by]) return; e.preventDefault(); move(i, i + by); steps.querySelectorAll('.rmGrip')[i + by].focus(); } }, icon('grip')));
  }) : [h('p', { class: 'hint' }, 'Ajoute ce qui doit se passer : une lampe, une chaîne, une appli, un son…')]));
  ai.lastChild.textContent = scn.actions.length ? 'Demander un changement à Claude' : 'Décrire à Claude, il l’écrit'; more.hidden = !scn.was && !scn.actions.length;
  tryIt.textContent = trial ? 'Remettre comme avant' : 'Essayer';
  tryIt.classList.toggle('back', trial);
}
async function scnTry() {
  if (state.scenario && state.scenario.draft) return act('scenarioUndo');
  if (!scn.actions.length) return toast('Ajoute d’abord une étape.', true);
  scnParts.tryIt.disabled = true; setTimeout(() => { scnParts.tryIt.disabled = false; }, 700); // then it can stop the trial
  await act('scenarioTry', { scenario: scnPlain(scn) });
}
/** The saved list with [next] in the place of the scenario being edited. */
function scnListWith(next) {
  const list = state.scenarios.map(scnPlain), at = list.findIndex(s => s.name === scn.was);
  if (at >= 0) list.splice(at, 1, ...next); else list.push(...next);
  return list;
}
async function scnSave() {
  const next = scnPlain(scn);
  if (!next.name) { scnParts.name.focus(); return toast('Donne un nom au scénario.', true); }
  if (!next.actions.length) return toast('Ajoute au moins une étape.', true);
  if (state.scenarios.some(s => s.name !== scn.was && plain(s.name) === plain(next.name))) return toast('Un autre scénario porte déjà ce nom.', true);
  if (!(await act('saveScenarios', { items: scnListWith([next]) }, true)).ok) return;
  scnKept(null); closeSheet(); renderScenarios(); toast('« ' + next.name + ' » est enregistré.');
}
function scnCopy() {
  let name = (scn.name.trim() || 'Scénario') + ' (copie)';
  for (let i = 2; state.scenarios.some(s => plain(s.name) === plain(name)); i++) name = (scn.name.trim() || 'Scénario') + ` (copie ${i})`;
  const draft = { ...copyOf(scnPlain(scn)), name: name.slice(0, 60), was: '' };
  const changed = scn.was && !scnSame(scn, scnSaved(scn));
  scnOpen({ ...draft, note: changed ? 'C’est une copie, avec tes derniers changements. L’original reste comme il était.' : 'C’est une copie. L’original ne change pas.' }, true);
}
async function scnDelete() {
  if (!scn.was) { scnKept(null); closeSheet(); renderScenarios(); return toast('Brouillon jeté.'); }
  const was = scn.was;
  scnSheet('scnSure', h('h2', {}, 'Supprimer « ' + was + ' » ?'), h('p', { class: 'hint' }, 'Tu ne pourras pas le retrouver ensuite.'), h('button', { class: 'wide danger', onclick: async () => {
    if (!(await act('saveScenarios', { items: scnListWith([]) }, true)).ok) return;
    scnKept(null); closeSheet(); renderScenarios(); toast('« ' + was + ' » est supprimé.');
  } }, 'Supprimer'), h('button', { class: 'wide', onclick: sheetBack }, 'Garder'));
  $('sheet').classList.remove('scn');
}
function scnStyle() {
  const icons = h('div', { class: 'scnMarks', role: 'group', 'aria-label': 'Icône' }), colours = h('div', { class: 'scnMarks round8', role: 'group', 'aria-label': 'Couleur' });
  const draw = () => {
    icons.style.setProperty('--c', `var(--${scn.color || 'bleu'})`);
    icons.replaceChildren(...SCN_ICONS.map(k => h('button', { 'aria-label': SCN_ICON_WORDS[k], 'aria-pressed': String(scn.icon === k), onclick: () => { scn.icon = k; scnChanged(); draw(); } }, icon(k))));
    colours.replaceChildren(...SCN_COLOURS.map(k => h('button', { style: `--c:var(--${k})`, 'aria-label': cap(k), 'aria-pressed': String(scn.color === k), onclick: () => { scn.color = k; scnChanged(); draw(); } })));
  };
  draw();
  scnSheet('scnStyle', h('h2', {}, 'Icône et couleur'), icons, colours, h('button', { class: 'wide main', onclick: scnHome }, 'C’est bon'));
  $('sheet').classList.remove('scn');
}
function scnWhen(i) {
  const a = scn.actions[i], set = m => { if (m) a.after = m; else delete a.after; scnChanged(); scnHome(); };
  const own = h('input', { type: 'number', class: 'calm search', min: 1, max: 720, inputMode: 'numeric', placeholder: 'Minutes', 'aria-label': 'Nombre de minutes', value: a.after || '' });
  scnSheet('scnWhen', h('h2', {}, 'Quand ?'), h('p', { class: 'hint' }, 'Compté à partir du lancement. Revenir comme avant annule aussi ce qui n’est pas encore fait.'),
    h('div', { class: 'chips wrap' }, ...[0, 5, 10, 15, 30, 45, 60, 90, 120].map(m => h('button', { class: 'chip', 'aria-pressed': String((a.after || 0) === m), onclick: () => set(m) }, m ? 'Après ' + afterWord(m) : 'Tout de suite'))),
    h('form', { class: 'inline', onsubmit: e => { e.preventDefault(); const m = Math.round(+own.value); if (!(m >= 1 && m <= 720)) return toast('Entre 1 et 720 minutes.', true); set(m); } }, own, h('button', { class: 'key' }, 'Valider')));
  $('sheet').classList.remove('scn');
}

// ---- Adding or changing a step

/** Puts the chosen actions in place, then returns to the editor. */
function scnPut(...list) {
  const old = scnAt >= 0 && scn.actions[scnAt];
  if (scn.actions.length - (old ? 1 : 0) + list.length > SCN_MOST) return toast(`Un scénario compte ${SCN_MOST} étapes au plus.`, true);
  if (old && old.after) for (const a of list) if (a.do !== 'wait') a.after = old.after;
  if (old) scn.actions.splice(scnAt, 1, ...list); else scn.actions.push(...list);
  scnHome(); scnChanged(); buzz('ok');
  const row = scnParts.steps.children[old ? scnAt : scn.actions.length - 1];
  if (row) { row.scrollIntoView({ block: 'nearest' }); if (!still()) row.animate([{ transform: 'scale(.92)', opacity: .4 }, { transform: 'none', opacity: 1 }], { duration: 320, easing: GLIDE }); }
}
/** Common to every choice: its title, its content, and the way out of the step. */
function scnForm(title, nodes, main) {
  const at = scnAt;
  scnSheet('scnForm:' + title, h('h2', {}, title), ...nodes, at >= 0 && h('button', { class: 'wide danger', onclick: () => { scn.actions.splice(at, 1); scnHome(); scnChanged(); } }, 'Retirer cette étape'), main && h('div', { class: 'scnFoot' }, main));
}
const scnOk = (onclick, word = scnAt >= 0 ? 'Valider' : 'Ajouter') => h('button', { class: 'wide main', onclick }, word);
/** A list where a tap chooses: [picture, title, detail, action, chosen]. */
const scnRows = rows => h('div', { class: 'list scnList' }, ...rows.map(([pic, title, detail, a, on]) => h('button', { class: 'item' + (on ? ' sel' : ''), onclick: () => (typeof a === 'function' ? a() : scnPut(a)) }, pic, h('span', {}, title, detail && h('small', {}, detail)), on && icon('check'))));
/** The same, filtered by a few letters. */
function scnFind(words, all) {
  const box = h('div', {}), draw = () => { const q = plain(input.value), rows = q ? all.filter(r => plain(r[1]).includes(q) || plain(r[2] || '').includes(q)) : all; box.replaceChildren(rows.length ? scnRows(rows) : h('p', { class: 'hint' }, 'Rien à ce nom.')); };
  const input = h('input', { class: 'search calm', placeholder: words, 'aria-label': words, autocomplete: 'off', autocapitalize: 'off', oninput: () => draw() });
  draw();
  return all.length > 8 ? [input, box] : [box];
}
function scnFamilies() {
  scnAt = -1;
  const kind = (sign, colour, name, go) => h('button', { style: `--c:var(--${colour})`, onclick: () => { scnAt = -1; go(); } }, icon(sign), name);
  const family = (name, ...kinds) => [h('h3', { class: 'scnTitle' }, name), h('div', { class: 'scnKinds' }, ...kinds.filter(Boolean))];
  const f = scnForms;
  scnSheet('scnAdd', h('h2', {}, 'Que doit-il se passer ?'),
    ...(state.home.ready ? family('Maison', kind('bulb', 'jaune', 'Lumières et appareils', f.lights), kind('film', 'mandarine', 'Ambiance cinéma', f.cinema)) : [h('h3', { class: 'scnTitle' }, 'Maison'), h('button', { class: 'scnAi', onclick: () => { closeSheet(); show('home'); } }, icon('bulb'), 'Relie tes lumières et tes prises pour les choisir ici')]),
    ...family('TV', kind('power', 'vert', 'Allumer', () => scnPut({ do: 'power', on: true })), kind('power', 'rouge', 'Éteindre', () => scnPut({ do: 'power', on: false })), kind('antenna', 'bleu', 'Chaîne', f.channel), kind('apps', 'bleu', 'Appli', f.app), kind('tv', 'bleu', 'Page de Zappette', f.page), kind('remote', 'bleu', 'Touche', f.key)),
    ...family('Son', kind('radio', 'rose', 'Radio', f.radio), kind('music', 'vert', 'Musique', f.music), kind('go', 'rouge', 'Vidéo YouTube', f.video), kind('speaker', 'rose', 'Volume', f.volume), kind('mute', 'rose', 'Couper le son', () => scnPut({ do: 'mute', on: true })), kind('speaker', 'rose', 'Remettre le son', () => scnPut({ do: 'mute', on: false }))),
    ...family('Autre', kind('clock', 'mauve', 'Attendre', f.wait), kind('keyboard', 'tilleul', 'Écrire un ordre', f.order)));
}
const scnSign = (name, colour) => h('i', { class: 'logo letter', style: `color:var(--${colour})` }, icon(name));
/** One form per action. Each receives the action to change, or nothing. */
const scnForms = {
  lights: a => scnDevices(a),
  cinema: a => scnForm('Ambiance cinéma', [h('p', { class: 'hint' }, 'Les lumières allumées baissent pour le film, et remontent un peu pendant une pause.'),
    scnRows([['', 'Toutes les lumières allumées'], ...[...new Set(state.home.devices.filter(d => d.light && d.room).map(d => d.room))].sort((x, y) => x.localeCompare(y, 'fr')).map(r => [r, r])].map(([room, name]) => [scnSign('bulb', 'mandarine'), name, '', { do: 'cinema', room }, !!a && a.room === room]))]),
  power: a => scnForm('La TV', [scnRows([[scnSign('power', 'vert'), 'Allumer la TV', '', { do: 'power', on: true }, !!a && a.on], [scnSign('power', 'rouge'), 'Éteindre la TV', '', { do: 'power', on: false }, !!a && !a.on]])]),
  mute: a => scnForm('Le son de la TV', [scnRows([[scnSign('mute', 'rose'), 'Couper le son', '', { do: 'mute', on: true }, !!a && a.on], [scnSign('speaker', 'rose'), 'Remettre le son', '', { do: 'mute', on: false }, !!a && !a.on]])]),
  channel: a => scnForm('Quelle chaîne ?', scnFind('Nom ou numéro', state.channels.map(c => [channelLogo(c), c.name, 'Chaîne ' + c.number, { do: 'channel', number: c.number, name: c.name }, !!a && a.number === c.number]))),
  app: a => scnForm('Quelle appli ?', scnFind('Nom de l’appli', state.apps.map(x => [plated(x), x.name, '', { do: 'app', name: x.name, pkg: x.pkg || '' }, !!a && plain(a.name) === plain(x.name)]))),
  page: a => scnForm('Quelle page de Zappette ?', [scnRows(Object.entries(SCN_PAGES).map(([page, name]) => [scnSign('tv', 'bleu'), name, page === 'matin' ? 'Météo, agenda et RTL2' : '', { do: 'page', page }, !!a && a.page === page]))]),
  key: a => scnForm('Quelle touche ?', [scnRows(Object.entries(SCN_KEYS).map(([key, [name, sign]]) => [scnSign(sign, 'bleu'), name, '', { do: 'key', key }, !!a && a.key === key]))]),
  radio: a => {
    const mine = scnFind('Dans tes radios', [[scnSign('stop', 'rouge'), 'Arrêter la radio', '', { do: 'radio', stop: true }, !!a && !!a.stop], ...state.stations.map(s => [stationLogo(s), s.name, '', { do: 'radio', name: s.name, url: s.url }, !!a && a.name === s.name])]);
    scnForm('Quelle radio ?', [...mine, h('h3', { class: 'scnTitle' }, 'Une autre radio'), ...scnSearch('Chercher dans l’annuaire', async query => (await call('radioSearch', { query, tag: '' })).map(s => [h('i', { class: 'logo letter' }, s.name[0].toUpperCase()), s.name, s.tags || s.country, { do: 'radio', name: s.name, url: s.url }]), 'Aucune radio à ce nom.')]);
  },
  video: a => scnForm('Quelle vidéo ?', scnSearch('Chercher sur YouTube', async query => [
    ...(await call('videos', { query })).map(v => [h('i', { class: 'wide16' }, thumb(v.id)), v.title, v.channel, { do: 'video', url: 'https://www.youtube.com/watch?v=' + v.id, title: v.title }]),
    [scnSign('search', 'rouge'), 'La première trouvée au lancement', '« ' + query + ' »', { do: 'video', query, title: query }]], 'Aucune vidéo.', a && (a.query || a.title))),
  music: a => scnMusic(a),
  volume: a => {
    let level = a ? a.level : state.tv.volumeMax > 0 ? Math.round(state.tv.volume * 100 / state.tv.volumeMax) : 25;
    scnForm('Volume de la TV', [bigSlider('Volume', Math.max(1, level), 'dim', v => (v <= 1 ? 0 : v) + ' %', v => { level = v <= 1 ? 0 : v; }, v => { level = v <= 1 ? 0 : v; })], scnOk(() => scnPut({ do: 'volume', level })));
  },
  wait: a => scnForm('Attendre combien de temps ?', [h('p', { class: 'hint' }, 'Avant l’étape suivante. Utile si une appli met du temps à s’ouvrir.'), h('div', { class: 'chips wrap' }, ...[1, 2, 3, 5, 10, 20, 30, 60].map(seconds => h('button', { class: 'chip', 'aria-pressed': String(!!a && a.seconds === seconds), onclick: () => scnPut({ do: 'wait', seconds }) }, seconds + ' s')))]),
  order: a => {
    const input = h('input', { class: 'search', value: a ? a.text : '', maxLength: 300, placeholder: 'Mets Arte et baisse le son', 'aria-label': 'Ordre', autocomplete: 'off', enterKeyHint: 'done' });
    const go = async () => {
      const text = input.value.trim();
      if (!text) return toast('Écris un ordre.', true);
      if ((await act('scenarioSay', { actions: [{ do: 'order', text }] }, true)).ok) scnPut({ do: 'order', text });
    };
    scnForm('Écrire un ordre', [h('p', { class: 'hint' }, 'Comme à la voix, pour ce qui n’est pas dans les listes.'), h('form', { onsubmit: e => { e.preventDefault(); go(); } }, input)], scnOk(go));
  },
};
/** A search field and its results. [find] returns rows for scnRows. */
function scnSearch(words, find, none, first = '') {
  const box = h('div', { class: 'scnIdeas' });
  let turn = 0;
  const go = async () => {
    const query = input.value.trim(), mine = ++turn;
    if (!query) return;
    input.blur();
    box.replaceChildren(h('div', { class: 'list' }, ...[1, 2, 3].map(() => h('i', { class: 'item wait' }))));
    let next;
    try { const rows = await find(query); next = rows.length ? scnRows(rows) : h('p', { class: 'hint' }, none); } catch (e) { next = h('p', { class: 'hint' }, e.message); }
    if (mine === turn) box.replaceChildren(...[next].flat());
  };
  const input = h('input', { class: 'search calm', type: 'search', value: first, placeholder: words, 'aria-label': words, autocomplete: 'off', autocapitalize: 'off', enterKeyHint: 'search' });
  return [h('form', { class: 'inline', onsubmit: e => { e.preventDefault(); go(); } }, input, h('button', { class: 'key', 'aria-label': 'Chercher' }, icon('search'))), box];
}
function scnMusic(a) {
  let on = a && a.on === 'phone' ? 'phone' : 'tv';
  const where = h('div', { class: 'segments', role: 'tablist' }), draw = () => where.replaceChildren(...[['tv', 'Sur la TV'], ['phone', 'Sur le téléphone']].map(([key, name]) => h('button', { role: 'tab', 'aria-selected': String(on === key), onclick: () => { on = key; draw(); } }, name)));
  draw();
  const row = m => [h('i', { class: 'pic' }, photo(m.tiny || m.image)), m.title, m.detail, () => scnPut({ do: 'music', uri: m.uri, name: m.title, on })];
  const read = async (what, args = {}) => { const r = await within(call('pilotRead', { what, ...args }), 40000); if (r.need) throw new Error('Relie d’abord Spotify, dans Musique.'); if (!r.data) throw new Error('Spotify ne répond pas pour l’instant.'); return r.data; };
  const mine = h('div', {}, h('p', { class: 'hint' }, 'Lecture de tes playlists…'));
  const nodes = [where, a && !a.stop && h('button', { class: 'wide', onclick: () => scnPut({ ...a, on }) }, 'Garder « ' + (a.name || 'cette musique') + ' »'),
    ...scnSearch('Titre, artiste, playlist, album', async query => { const d = await read('musicSearch', { query }); return [...(d.playlists || []).slice(0, 5), ...(d.tracks || []).slice(0, 6), ...(d.artists || []).slice(0, 3), ...(d.albums || []).slice(0, 5)].map(row); }, 'Rien à ce nom sur Spotify.'),
    h('h3', { class: 'scnTitle' }, 'Tes playlists'), mine, h('h3', { class: 'scnTitle' }, 'Ou bien'), scnRows([[scnSign('pause', 'vert'), 'Mettre la musique en pause', '', { do: 'music', stop: true }, !!a && !!a.stop]])];
  scnForm('Quelle musique ?', nodes.filter(Boolean));
  read('music').then(d => mine.replaceChildren((d.playlists || []).length ? scnRows(d.playlists.map(row)) : h('p', { class: 'hint' }, 'Aucune playlist pour l’instant.')), e => mine.replaceChildren(h('p', { class: 'hint' }, e.message)));
}

// ---- Lamps, switches and plugs: first which ones, then what they do

function scnDevices(a) {
  const devices = state.home.devices;
  if (!devices.length) return toast('Relie d’abord tes lumières, dans Maison.', true);
  const sel = { all: !!a && !!a.all, rooms: new Set(a && a.room ? [a.room] : []), ids: new Set(a && a.ids || []) };
  const by = d => d.light && (sel.all || !!d.room && sel.rooms.has(d.room)), has = d => by(d) || sel.ids.has(d.id);
  /** A whole designation gives way to its parts, so that one of them can be left out. */
  const open = room => {
    if (sel.all) { sel.all = false; for (const d of devices) if (d.light) { if (d.room) sel.rooms.add(d.room); else sel.ids.add(d.id); } }
    if (room !== undefined && sel.rooms.delete(room)) for (const d of devices) if (d.light && d.room === room) sel.ids.add(d.id);
  };
  const tick = () => h('i', { class: 'scnTick' }, icon('check'));
  const box = h('div', { class: 'scnIdeas' }), next = h('button', { class: 'wide main', onclick: () => { if (!devices.some(has)) return toast('Choisis au moins un appareil.', true); scnSetting(a, devices.filter(has), set => scnPut(...act(set))); } });
  const act = set => [sel.all && { do: 'lights', all: true, set }, ...[...sel.rooms].map(room => ({ do: 'lights', room, set })), sel.ids.size > 0 && { do: 'lights', ids: devices.filter(d => sel.ids.has(d.id)).map(d => d.id), set }].filter(Boolean).map(copyOf);
  const draw = () => {
    const count = devices.filter(has).length;
    next.textContent = count ? `Continuer avec ${count} appareil${count > 1 ? 's' : ''}` : 'Continuer';
    next.disabled = !count;
    const room = (name, detail, on, some, onclick) => h('button', { class: 'scnRoom', 'aria-pressed': on ? 'true' : some ? 'mixed' : 'false', onclick }, h('span', {}, name, detail && h('small', {}, detail)), tick());
    box.replaceChildren(...[
      devices.some(d => d.light) && room('Toutes les lumières', 'Même celles que tu ajouteras plus tard', sel.all, false, () => { sel.all = !sel.all; if (sel.all) { sel.rooms.clear(); for (const d of devices) if (d.light) sel.ids.delete(d.id); } draw(); }),
      ...homeRooms().flatMap(r => {
        const here = devices.filter(d => d.room === r), lights = here.filter(d => d.light), whole = r && (sel.all && lights.length > 0 || sel.rooms.has(r));
        return [r && lights.length ? room(r, 'Toutes les lumières de la pièce', whole, here.some(has), () => { if (whole) { open(); sel.rooms.delete(r); } else { open(); sel.rooms.add(r); for (const d of lights) sel.ids.delete(d.id); } draw(); }) : h('h3', { class: 'scnTitle' }, r || 'Sans pièce'),
          h('div', { class: 'scnThings' }, ...here.map(d => h('button', { 'aria-pressed': String(has(d)), onclick: () => { if (by(d)) open(d.room); if (!sel.ids.delete(d.id)) sel.ids.add(d.id); draw(); } }, lampIcon(d), h('span', {}, d.name), tick())))];
      }),
    ].filter(Boolean));
  };
  draw();
  scnForm('Quels appareils ?', [box], next);
}
function scnSetting(a, list, done) {
  const can = key => list.some(d => d[key]), old = a ? a.set : {};
  const s = { bright: old.bright || 60, warmth: old.warmth ?? 20, hue: old.hue ?? 28, saturation: old.saturation ?? 100, mood: old.mood || (can('dims') || can('colours') ? 'dim' : ''), speed: old.speed || 50 };
  const kinds = [['on', 'Allumer'], ['off', 'Éteindre'], (can('dims') || can('colours')) && ['mood', 'Ambiance'], (can('dims') || can('whites')) && ['white', can('whites') ? 'Blanc' : 'Intensité'], can('colours') && ['colour', 'Couleur']].filter(Boolean);
  let kind = !a ? '' : old.on === false ? 'off' : old.on ? 'on' : old.mood ? 'mood' : 'hue' in old ? 'colour' : 'white';
  if (!kinds.some(k => k[0] === kind)) kind = kinds.length > 2 ? 'mood' : 'on';
  const bar = h('div', { class: 'chips wrap', role: 'group', 'aria-label': 'Réglage' }, ...kinds.map(([key, name]) => h('button', { class: 'chip', 'data-kind': key, onclick: () => { kind = key; draw(); } }, name)));
  const bulb = h('i', { class: 'lampBulb on' }, icon(list.every(d => !d.light) ? 'plug' : 'bulb')), words = h('small', {});
  const keep = key => v => { s[key] = v; draw(); };
  const bright = can('dims') && bigSlider('Intensité', s.bright, 'dim', v => v + ' %', keep('bright'), keep('bright'));
  const white = can('whites') && bigSlider('Teinte du blanc', Math.max(1, s.warmth), 'white', v => cap(whiteWord(v).replace('blanc ', '')), v => keep('warmth')(v <= 1 ? 0 : v), v => keep('warmth')(v <= 1 ? 0 : v));
  const tint = (hue, saturation) => { Object.assign(s, { hue, saturation }); draw(); };
  const wheel = can('colours') && colourWheel(tint, tint);
  const tints = h('div', { class: 'tints' }, ...TINTS.map(([name, hue, saturation]) => h('button', { style: `background:hsl(${hue} ${saturation}% 60%)`, 'aria-label': name, onclick: () => tint(hue, saturation) })), ...myTints().map(([hue, saturation], i) => h('button', { style: `background:hsl(${hue} 100% ${100 - saturation / 2}%)`, 'aria-label': 'Ma couleur ' + (i + 1), onclick: () => tint(hue, saturation) })));
  const moods = h('div', { class: 'moods' }, ...MOODS.filter(m => !m.effect || can('colours')).map(m => h('button', { class: 'mood mood-' + m.key, 'data-mood': m.key, onclick: () => { s.mood = m.key; draw(); } }, m.name)));
  const speed = bigSlider('Vitesse', s.speed, 'dim', v => (v < 34 ? 'Lente' : v < 67 ? 'Moyenne' : 'Rapide'), v => { s.speed = v; }, v => { s.speed = v; });
  const some = h('p', { class: 'hint' }), slow = h('p', { class: 'hint' }, 'Garde Zappette ouverte pendant ces couleurs : une de ces lampes ne sait pas les enchaîner seule.');
  const shows = () => (MOODS.find(m => m.key === s.mood) || {}).effect;
  const value = () => (kind === 'off' ? { on: false } : kind === 'on' ? { on: true } : kind === 'mood' ? { mood: s.mood, ...(shows() && { speed: s.speed }) }
    : kind === 'white' ? { ...(bright && { bright: s.bright }), ...(white && { warmth: s.warmth }) } : { hue: s.hue, saturation: s.saturation, bright: s.bright });
  function draw() {
    const v = value();
    bulb.style.setProperty('--glow', scnGlow(v)); bulb.classList.toggle('on', kind !== 'off'); words.textContent = scnSet(v);
    for (const b of bar.children) b.setAttribute('aria-pressed', String(b.dataset.kind === kind));
    for (const b of moods.children) b.setAttribute('aria-pressed', String(b.dataset.mood === s.mood));
    moods.hidden = kind !== 'mood'; speed.hidden = kind !== 'mood' || !shows(); slow.hidden = speed.hidden || !list.some(d => d.colours && !d.autonomous);
    if (bright) bright.hidden = kind !== 'white' && kind !== 'colour'; if (white) white.hidden = kind !== 'white';
    if (wheel) { wheel.hidden = tints.hidden = kind !== 'colour'; wheel.show(s.hue, s.saturation); } else tints.hidden = true;
    // Each device takes what it can: better to say it here than to be surprised later.
    const need = { mood: shows() ? 'colours' : 'dims', white: white ? 'whites' : 'dims', colour: 'colours' }[kind], without = need ? list.filter(d => !d[need]) : [];
    some.hidden = !without.length; some.textContent = without.length ? (without.length > 3 ? without.length + ' appareils s’allumeront' : without.map(d => d.name).join(', ') + (without.length > 1 ? ' s’allumeront' : ' s’allumera')) + ' simplement, sans ce réglage.' : '';
  }
  scnForm('Que doivent-ils faire ?', [h('div', { class: 'lampHead' }, bulb, h('h2', {}, list.length > 3 ? list.length + ' appareils' : list.map(d => d.name).join(', '), words)), bar, moods, speed, bright, white, wheel, tints, some, slow], scnOk(() => done(value())));
  $('sheet').querySelector('h2').remove(); // the devices already say it
  draw();
}

// ---- Claude writes a draft

const SCN_IDEAS = ['Soirée film : lumières basses et chaudes, Netflix, volume à 25', 'Réveil en douceur : lumières douces, météo sur la TV et une radio', 'Apéro : musique tranquille et lumières orange dans le salon'];
const SCN_CHANGES = ['Rends-le plus calme', 'Éteins tout au bout de deux heures', 'Ajoute de la musique douce'];
let scnTurn = 0;
const scnDraftOf = r => ({ ...r.scenario, note: r.note, problems: r.problems });
/** [change]: about the scenario being edited, otherwise a new one. */
function scnAsk(change) {
  if (!canTalk()) {
    scnSheet('scnAsk', h('h2', {}, 'Créer avec l’IA'), h('p', {}, 'Claude peut écrire le scénario à partir d’une phrase. Pour cela, associe ton Mac ou ajoute une clé API dans les réglages.'), h('button', { class: 'wide main', onclick: () => { closeSheet(); show('settings'); } }, 'Ouvrir les réglages'));
    return $('sheet').classList.remove('scn');
  }
  const about = change ? scn : null;
  const text = h('textarea', { rows: 4, maxLength: 1500, placeholder: change ? 'Que veux-tu changer ?' : 'Décris le moment : l’ambiance, ce qui passe à la TV, le son…', 'aria-label': change ? 'Changement voulu' : 'Description du scénario' });
  const ideas = h('div', { class: 'scnIdeas' }, ...(change ? SCN_CHANGES : SCN_IDEAS).map(t => h('button', { onclick: () => { text.value = t; text.focus(); } }, t)));
  const wait = h('div', { class: 'scnBusy', role: 'status', hidden: true }, h('span', { class: 'dots', 'aria-hidden': 'true' }, h('i'), h('i'), h('i')), 'Claude écrit le scénario…');
  const mic = h('button', { class: 'round', 'aria-label': 'Dicter', onclick: async () => { try { const said = await platform('speech'); if (said) text.value = (text.value + ' ' + said).trim(); } catch (e) { toast(e.message, true); } } }, icon('mic'));
  const go = h('button', { class: 'wide main', onclick: async () => {
    const said = text.value.trim();
    if (!said) return toast('Décris d’abord ce que tu veux.', true);
    const mine = ++scnTurn;
    text.blur(); text.disabled = go.disabled = mic.disabled = true; ideas.hidden = true; wait.hidden = false;
    const { ok, result } = await act('scenarioDraft', { text: said, ...(about && { current: scnPlain(about) }) }, true);
    text.disabled = go.disabled = mic.disabled = false; ideas.hidden = false; wait.hidden = true;
    if (!ok || mine !== scnTurn) return;
    const here = text.isConnected && $('sheetBack').className !== 'closing' && !$('sheetBack').hidden;
    if (about) { if (scn === about && scnShown()) scnOpen({ ...scnDraftOf(result), was: about.was, back: { ...scnPlain(about), was: about.was } }, true); return; }
    if (here) return scnReplace({ ...scnDraftOf(result), was: '' }, true);
    // The person went elsewhere: the draft waits in the list, unless one is already there.
    if (!scnKept()) { scnKept({ ...scnPlain(result.scenario), was: '' }); renderScenarios(); toast('« ' + result.scenario.name + ' » est prêt, dans Scénarios.'); }
  } }, change ? 'Modifier' : 'Écrire le scénario');
  scnSheet('scnAsk', h('h2', {}, change ? 'Demander un changement' : 'Créer avec l’IA'), h('p', { class: 'hint' }, 'Claude choisit parmi tes appareils, tes chaînes et tes applis. Tu relis et tu essaies avant d’enregistrer.'), h('div', { class: 'scnAsk' }, text), ideas, wait, h('div', { class: 'inline' }, mic, go));
  $('sheet').classList.remove('scn');
  text.focus();
}
/** "Crée un scénario…" in Demander: the same draft, shown in the conversation. */
async function scenarioTalk(text) {
  const r = await call('scenarioDraft', { text });
  const steps = r.scenario.actions.map(a => { const [, , title, detail] = scnFace(a); return '• ' + title + ' : ' + detail + (a.after ? ', après ' + afterWord(a.after) : ''); });
  return { answer: [`Voici « ${r.scenario.name} ». Rien n’est enregistré ni lancé.`, steps.join('\n'), r.note, ...r.problems].filter(Boolean).join('\n\n'), open: () => scnReplace({ ...scnDraftOf(r), was: '' }, true) };
}
$('addScenario').onclick = () => scnReplace({ name: '', icon: '', color: '', actions: [], was: '' });
$('askScenario').onclick = () => scnAsk(false);
