/* Le bouton TV, le même en haut de tous les écrans. Allumé, la TV montre l'écran du téléphone et le suit ; ses commandes arrivent en bas.
   Éteint, parcourir l'appli ne change rien sur la TV. Il s'éteint à chaque ouverture de l'appli. */
let beaming = false, beamSent = null, beamTalk = null, beamWait, beamHere = false, beamGone = 0, beamSleep = 0;
/** Page de la TV qui correspond à l'écran du téléphone. Vide : la TV garde la sienne. Null : on ne fait que passer. */
const beamPage = () => (setup || tab === 'settings' ? null : tab === 'ai' ? 'claude' : tab === 'menus' ? room : tab === 'remote' ? '' : twinPage(tab));

async function beamToggle() {
  if (beaming) { beaming = false; buzz('tick'); return drawBeam(); }
  beaming = true; beamHere = onTvApp(); beamGone = 0; drawBeam();
  const page = beamSent = beamPage();
  const ok = page ? await beamShow(page) : onTvApp() || (await act('tvLaunch', {}, true)).ok;
  if (!ok) { beaming = false; drawBeam(); }
  readTv();
}
/** Montre [page] sur la TV. Si elle y est déjà, la recharger fermerait la vidéo ou la platine en cours. */
async function beamShow(page) {
  if (page === 'claude' && beamTurn && !beamTurn.sent) { // une question attend sa réponse : la TV l'attend aussi
    if (!onTvApp() && !await quickGo('claude')) return false;
    return await beamPose() || quickGo('claude');
  }
  if (page === 'claude' && !beamTurn && lastTalk && lastTalk !== beamTalk) return beamSay();
  if (page !== 'maintenant' && tvPageNow() === page) return true;
  if (roomDay && room === page && (page === 'agenda' || page === 'meteo') && onTvApp()) return (await pilot({ do: 'day', page, day: roomDay }, true)).ok;
  return quickGo(page);
}
/** La dernière question et sa réponse, telles quelles : Claude n'est pas interrogé une deuxième fois. */
async function beamSay(turn) {
  const t = beamTalk = lastTalk;
  if (!onTvApp() && !await quickGo('claude')) { beamTalk = null; return false; }
  return (await pilot({ do: 'said', q: t.q.slice(0, 300), a: t.a.slice(0, 12000), ...(turn && { turn }) }, true)).ok || quickGo('claude'); // une TV plus ancienne montre au moins la page de Claude
}
/** À chaque dessin : un autre écran sur le téléphone, et la TV le suit. Ce qui change sur la TV seule ne déclenche rien ici. */
function beamSync() {
  if (!beaming || beamPage() === beamSent) return;
  clearTimeout(beamWait);
  beamWait = setTimeout(() => { // traverser un écran ne l'envoie pas
    const page = beamPage();
    if (!beaming || page === null || page === beamSent) return;
    beamSent = page;
    if (page && (onTvApp() || tvNow && tvNow.open)) beamShow(page);
  }, 260);
}
// ---- Une question posée ici se suit sur la TV : la question et l'attente aussitôt, ce que Claude cherche, puis la réponse

let beamTurn = null; // question en cours : { id, q, step, sent }, « sent » promet de dire si la TV l'a prise
const beamTalks = () => beaming && (tab === 'ai' || quickOpen() && room === 'claude');
/** Sans jamais rouvrir Zappette : si Claude vient de mettre une chaîne, elle reste. Une TV plus ancienne refuse, et reçoit la réponse à la fin. */
const beamCalm = order => call('pilot', { ...order, calm: true }).then(() => true, () => false);
function beamAsk(q) { beamTurn = { id: Date.now(), q: q.slice(0, 300), step: '', sent: null }; if (beamTalks()) beamPose(); }
function beamPose() {
  const t = beamTurn;
  t.sent = beamCalm({ do: 'asking', turn: t.id, q: t.q });
  if (t.step) beamStep(t.step);
  return t.sent;
}
/** Une étape à la fois : si Claude va plus vite que la TV, seule la dernière part. */
async function beamStep(text) {
  const t = beamTurn; if (!t) return;
  t.step = text;
  if (!t.sent || t.telling) return;
  t.telling = true;
  if (await t.sent) for (let told = ''; t === beamTurn && told !== t.step;) { told = t.step; await beamCalm({ do: 'askStep', turn: t.id, text: told }); }
  t.telling = false;
}
/** La réponse est là. Si Claude a agi sur la TV, ce qu'il y a montré reste : la réponse se range sans passer devant. */
async function beamAnswer(acted, answer) {
  const t = beamTurn; beamTurn = null;
  const taken = !!t && !!t.sent && await t.sent;
  if (answer && !acted && beamTalks()) return beamSay(t && t.id);
  if (taken) beamCalm({ do: 'said', turn: t.id, stay: true, q: t.q, a: answer ? answer.slice(0, 12000) : 'La réponse est sur ton téléphone.' });
}
async function beamFail(why) {
  const t = beamTurn; beamTurn = null;
  if (t && t.sent && await t.sent) beamCalm({ do: 'askFail', turn: t.id, text: why });
}

/** La TV s'est endormie ou montre une autre appli : le bouton s'éteint. */
function beamState() {
  const tv = state.tv;
  if (!beaming || tv.link !== 'CONNECTED') return;
  if (onTvApp()) { beamHere = true; beamGone = 0; return; }
  if (!beamHere || tv.on && !tv.app) return;
  if (!beamGone) { beamGone = Date.now(); setTimeout(() => state && beamState(), 6200); }
  if (!tv.on || Date.now() - beamGone > 6000) { beaming = false; drawBeam(); }
}
document.addEventListener('visibilitychange', () => {
  if (document.hidden) { beamSleep = Date.now(); return; }
  if (beaming && beamSleep && Date.now() - beamSleep > 120000) { beaming = false; drawBeam(); } // la dictée quitte l'appli un instant, ce n'est pas une ouverture
});

// ---- La télécommande du bas

/** Grande ou petite, la télécommande du bas garde la taille choisie sur ce téléphone, dans tous les écrans. */
let dockSmall = false;
try { dockSmall = localStorage.getItem('dock') === 'petite'; } catch { /* sans mémoire, elle s'ouvre en grand */ }
function dockSize(small, lent) {
  dockSmall = small;
  if (!lent) try { localStorage.setItem('dock', small ? 'petite' : ''); } catch { /* le choix vaut pour cette visite */ }
  drawDock(); if ($('room')) drawRoom();
}
function drawDock() {
  document.body.classList.toggle('petite', dockSmall);
  for (const b of document.querySelectorAll('.grip')) { b.setAttribute('aria-expanded', String(!dockSmall)); b.setAttribute('aria-label', dockSmall ? 'Agrandir les commandes' : 'Réduire les commandes'); }
}
/** Un appui change la taille ; tirée vers le bas elle réduit, vers le haut elle agrandit. */
function dockGrip() {
  let y = null, moved = false;
  return h('button', { class: 'grip', 'aria-expanded': String(!dockSmall), 'aria-label': dockSmall ? 'Agrandir les commandes' : 'Réduire les commandes', onclick: () => { if (!moved) dockSize(!dockSmall); moved = false; },
    onpointerdown: e => { y = e.clientY; moved = false; e.currentTarget.setPointerCapture(e.pointerId); }, onpointerup: () => { y = null; }, onpointercancel: () => { y = null; },
    onpointermove: e => { if (y === null || Math.abs(e.clientY - y) < 16) return; const small = e.clientY > y; y = null; moved = true; if (small !== dockSmall) dockSize(small); } }, h('i'), icon('down'));
}
const decks = ['pane-menus', 'pane-ai'].map(id => {
  const pad = h('div', { class: 'qkPad', role: 'group', 'aria-label': 'Pavé : balaye pour te déplacer, touche pour valider' }, ...['up', 'down', 'left', 'right'].map(d => h('b', { class: d }, icon(d))), h('i', {}, 'OK'));
  touchArea(pad, pad.lastChild, true);
  const key = (name, label, sign, repeat) => bindKey(h('button', { class: 'round', 'data-key': name, 'data-repeat': repeat ? '' : undefined, 'aria-label': label }, icon(sign)));
  const where = h('span'), level = h('span');
  $(id).append(h('div', { class: 'deck', role: 'group', 'aria-label': 'Télécommande de Zappette' }, dockGrip(), h('div', { class: 'deckName' }, h('b', {}, 'Télécommande de Zappette'), where), pad,
    h('div', { class: 'deckKeys' }, key('BACK', 'Retour sur la TV', 'backtv'), h('button', { class: 'round', 'aria-label': 'Accueil de Zappette', onclick: e => { pop(e.currentTarget); quickGo('accueil'); } }, icon('home')),
      h('div', { class: 'rmVol', role: 'group', 'aria-label': 'Volume' }, key('VOLUME_DOWN', 'Volume moins', 'minus', true), level, key('VOLUME_UP', 'Volume plus', 'plus', true)),
      id === 'pane-menus' && h('button', { class: 'round deckMic', 'aria-label': 'Parler', onclick: () => talkOver() }, icon('mic')))));
  return { where, level };
});
drawDock();
function drawBeam() {
  if (!state) return;
  document.body.classList.toggle('beaming', beaming);
  for (const b of document.querySelectorAll('.beam')) { b.setAttribute('aria-pressed', String(beaming)); b.setAttribute('aria-label', beaming ? 'Ne plus suivre sur la TV' : 'Montrer cet écran sur la TV'); }
  const tv = state.tv;
  for (const d of decks) { d.where.textContent = tv.name || tv.model || 'TV'; d.level.textContent = volumeWord(tv); }
}
const volumeWord = tv => (tv.muted ? 'Muet' : tv.volumeMax > 0 ? String(tv.volume) : 'Son');
$('beamButton').onclick = e => { pop(e.currentTarget); beamToggle(); };

// ---- Plein écran : un appui l'ouvre sur la TV, le suivant le referme

const tvWide = page => (quickWant || tvNow && tvNow.open && tvNow.page || '') === page;
async function wideGo(page) {
  if (!tvWide(page)) return quickGo(page);
  const back = quickWant = page === 'platine' ? 'musique' : 'photos';
  clearTimeout(quickWantEnd); drawQuick();
  try { await call('pilot', { do: 'small' }); } catch { await act('tvGo', { page: back }, true); } // une TV plus ancienne ne sait que changer de page
  if (quickWant === back) quickWantEnd = setTimeout(() => { quickWant = ''; drawQuick(); }, 1500);
  setTimeout(readTv, 400);
}
