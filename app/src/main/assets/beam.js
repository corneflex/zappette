/* The TV button, the same at the top of every screen. When lit, the TV shows the phone's screen and follows it; its controls come up at the bottom.
   When off, browsing the app changes nothing on the TV. It goes off each time the app opens. */
let beaming = false, beamSent = null, beamTalk = null, beamWait, beamHere = false, beamGone = 0, beamSleep = 0;
/** TV page matching the phone's screen. Empty: the TV keeps its own. Null: just passing through. */
const beamPage = () => (setup || tab === 'settings' ? null : tab === 'ai' ? 'claude' : tab === 'menus' ? room : tab === 'remote' ? '' : twinPage(tab));

async function beamToggle() {
  if (beaming) { beaming = false; buzz('tick'); return drawBeam(); }
  beaming = true; beamHere = onTvApp(); beamGone = 0; drawBeam();
  const page = beamSent = beamPage();
  const ok = page ? await beamShow(page) : onTvApp() || (await act('tvLaunch', {}, true)).ok;
  if (!ok) { beaming = false; drawBeam(); }
  readTv();
}
/** Shows [page] on the TV. If it is already there, reloading it would close the current video or turntable. */
async function beamShow(page) {
  if (page === 'claude' && beamTurn && !beamTurn.sent) { // a question is waiting for its answer: the TV waits for it too
    if (!onTvApp() && !await quickGo('claude')) return false;
    return await beamPose() || quickGo('claude');
  }
  if (page === 'claude' && !beamTurn && lastTalk && lastTalk !== beamTalk) return beamSay();
  if (page !== 'maintenant' && tvPageNow() === page) return true;
  if (roomDay && room === page && (page === 'agenda' || page === 'meteo') && onTvApp()) return (await pilot({ do: 'day', page, day: roomDay }, true)).ok;
  return quickGo(page);
}
/** The last question and its answer, as they are: Claude is not asked a second time. */
async function beamSay(turn) {
  const t = beamTalk = lastTalk;
  if (!onTvApp() && !await quickGo('claude')) { beamTalk = null; return false; }
  return (await pilot({ do: 'said', q: t.q.slice(0, 300), a: t.a.slice(0, 12000), ...(turn && { turn }) }, true)).ok || quickGo('claude'); // an older TV at least shows Claude's page
}
/** On every draw: another screen on the phone, and the TV follows. Changes made on the TV alone trigger nothing here. */
function beamSync() {
  if (!beaming || beamPage() === beamSent) return;
  clearTimeout(beamWait);
  beamWait = setTimeout(() => { // passing through a screen does not send it
    const page = beamPage();
    if (!beaming || page === null || page === beamSent) return;
    beamSent = page;
    if (page && (onTvApp() || tvNow && tvNow.open)) beamShow(page);
  }, 260);
}
// ---- A question asked here is followed on the TV: the question and loader at once, what Claude looks up, then the answer

let beamTurn = null; // current question: { id, q, step, sent }, "sent" promises to say whether the TV took it
const beamTalks = () => beaming && (tab === 'ai' || quickOpen() && room === 'claude');
/** Without ever reopening Zappette: if Claude has just put a channel on, it stays. An older TV refuses, and gets the answer at the end. */
const beamCalm = order => call('pilot', { ...order, calm: true }).then(() => true, () => false);
function beamAsk(q) { beamTurn = { id: Date.now(), q: q.slice(0, 300), step: '', sent: null }; if (beamTalks()) beamPose(); }
function beamPose() {
  const t = beamTurn;
  t.sent = beamCalm({ do: 'asking', turn: t.id, q: t.q });
  if (t.step) beamStep(t.step);
  return t.sent;
}
/** One step at a time: if Claude goes faster than the TV, only the last one is sent. */
async function beamStep(text) {
  const t = beamTurn; if (!t) return;
  t.step = text;
  if (!t.sent || t.telling) return;
  t.telling = true;
  if (await t.sent) for (let told = ''; t === beamTurn && told !== t.step;) { told = t.step; await beamCalm({ do: 'askStep', turn: t.id, text: told }); }
  t.telling = false;
}
/** The answer is here. If Claude acted on the TV, what it showed stays: the answer is filed without coming to the front. */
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

/** The TV fell asleep or shows another app: the button goes off. */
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
  if (beaming && beamSleep && Date.now() - beamSleep > 120000) { beaming = false; drawBeam(); } // dictation leaves the app for a moment, that is not an opening
});

// ---- The bottom remote

/** Large or small, the bottom remote keeps the size chosen on this phone, on every screen. */
let dockSmall = false;
try { dockSmall = localStorage.getItem('dock') === 'petite'; } catch { /* without storage, it opens large */ }
function dockSize(small, lent) {
  dockSmall = small;
  if (!lent) try { localStorage.setItem('dock', small ? 'petite' : ''); } catch { /* the choice holds for this visit */ }
  drawDock(); if ($('room')) drawRoom();
}
function drawDock() {
  document.body.classList.toggle('petite', dockSmall);
  for (const b of document.querySelectorAll('.grip')) { b.setAttribute('aria-expanded', String(!dockSmall)); b.setAttribute('aria-label', dockSmall ? 'Agrandir les commandes' : 'Réduire les commandes'); }
}
/** A tap changes the size; pulled down it shrinks, pulled up it grows. */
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

// ---- Full screen: one tap opens it on the TV, the next closes it

const tvWide = page => (quickWant || tvNow && tvNow.open && tvNow.page || '') === page;
async function wideGo(page) {
  if (!tvWide(page)) return quickGo(page);
  const back = quickWant = page === 'platine' ? 'musique' : 'photos';
  clearTimeout(quickWantEnd); drawQuick();
  try { await call('pilot', { do: 'small' }); } catch { await act('tvGo', { page: back }, true); } // an older TV can only change page
  if (quickWant === back) quickWantEnd = setTimeout(() => { quickWant = ''; drawQuick(); }, 1500);
  setTimeout(readTv, 400);
}
