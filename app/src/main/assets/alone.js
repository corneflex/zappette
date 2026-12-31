/* Le téléphone sans la TV : quand Zappette n'y est pas à l'écran, il lit lui-même météo, YouTube, agenda, photos et musique.
   Il garde alors ses propres comptes, copiés une fois depuis la TV ou reliés ici. */

/** La TV est allumée et répond : on peut lui proposer quelque chose. */
const tvReady = () => !!state && state.tv.link === 'CONNECTED' && state.tv.on;
/** Zappette est à l'écran de la TV : le contenu vient d'elle, et ce qu'on touche s'y montre. */
const tvLive = () => onTvApp() && state.tv.link === 'CONNECTED';
const freeRoom = page => {
  for (const k of Object.keys(roomData)) if (page === 'musique' ? /^(music|sound|queue)/.test(k) : page === 'agenda' ? k === 'agenda' : page === 'photos' ? k === 'album' : page === 'meteo' ? k === 'weather' : false) delete roomData[k];
  if (page === 'musique') queueDraft = queueUndo = null;
  if (room === page) setTimeout(loadRoom); // l'écran ouvert se relit de lui-même
};

// ---- Vidéos

/** Lit sur ce téléphone, là où on s'était arrêté. [next] : les vidéos d'après. */
function videoHere(v, next = []) {
  closeSheet();
  const brief = x => ({ id: x.id, title: x.title || '', channel: x.channel || '', channelId: x.channelId || '', length: x.length || '', info: x.info || '', image: x.image || '', at: x.at || 0, part: x.part || 0 });
  if (!window.ZappetteNative) return trailer(v.id);
  videoHere.on = true;
  return platform('video', { video: brief(v), at: v.at > 10 && !(v.part > .95) ? Math.floor(v.at) : 0, next: next.slice(0, 50).map(brief) }).catch(e => toast(e.message, true));
}
/** Une vidéo touchée hors de l'écran YouTube : sur la TV si elle est allumée, sinon ici. */
const openVideo = v => (tvReady() ? act('openLink', { url: 'https://www.youtube.com/watch?v=' + v.id }) : videoHere(v));
document.addEventListener('visibilitychange', () => {
  if (document.hidden || !videoHere.on) return;
  videoHere.on = false; delete roomData.mine; // la place vient de changer
  setTimeout(loadRoom);
});

// ---- Proposer Zappette sur la TV, sans jamais bloquer

let offerOff = false;
/** Une ligne, dans les écrans où la TV apporte quelque chose. Écartée, elle ne revient qu'à la prochaine ouverture de l'appli. */
function tvOffer() {
  if (offerOff || beaming || tvLive() || !tvReady() || !['videos', 'musique', 'photos'].includes(room)) return false;
  if ((roomData[{ videos: 'ideas', musique: 'music', photos: 'album' }[room]] || {}).need) return false; // d'abord relier le compte
  const words = { videos: 'Les voir en grand ?', musique: 'La pochette en grand ?', photos: 'Les voir en grand ?' }[room];
  return h('div', { class: 'offer' }, icon('tv'), h('span', {}, words), h('button', { class: 'offerGo', onclick: e => { pop(e.currentTarget); beamToggle(); } }, 'Ouvrir sur la TV'),
    h('button', { class: 'round', 'aria-label': 'Ne plus proposer', onclick: () => { offerOff = true; drawRoom(); } }, icon('nope')));
}
const offerKey = () => [offerOff, beaming, tvLive(), tvReady()];

// ---- Comptes de ce téléphone

const ACCOUNT = {
  agenda: ['Relie ton agenda', 'Ce téléphone pourra le montrer seul, même TV éteinte.', 'Coller une adresse'],
  photos: ['Relie ton album', 'Ce téléphone pourra le montrer seul, même TV éteinte.', 'Coller un lien'],
  musique: ['Relie Spotify', 'Une seule fois sur ce téléphone, pour lancer ta musique même TV éteinte.', 'Saisir l’identifiant'],
};
/** Il manque un compte : le copier de la TV, ou le relier ici. */
function needCard(what) {
  const [big, small, by] = ACCOUNT[what];
  return [h('div', { class: 'rmSay' }, quickIcon(ROOM_SIGN[what]), h('b', {}, big), h('p', {}, small),
    what === 'musique' ? h('button', { onclick: e => linkSpotify(e.currentTarget) }, 'Relier Spotify') : tvReady() ? h('button', { onclick: e => copyAccounts(e.currentTarget, what) }, 'Copier depuis la TV') : h('button', { onclick: () => accountSheet(what) }, by),
    (what === 'musique' || tvReady()) && h('button', { class: 'plain', onclick: () => accountSheet(what) }, by),
    what !== 'musique' && !tvReady() && h('p', { class: 'hint' }, 'Déjà relié sur la TV ? Allume-la et reviens ici pour le copier.'))];
}
/** Copie agenda, album et identifiant Spotify. Zappette s'ouvre sur la TV le temps de répondre, et l'y annonce. */
async function copyAccounts(button, what) {
  const was = button.textContent; button.disabled = true; button.textContent = 'Je demande à la TV…';
  const r = await act('accountsCopy', {}, true);
  button.disabled = false; button.textContent = was;
  if (!r.ok) return null;
  const { done, linked } = r.result;
  if (linked.agenda) askReminders();
  freeRoom('agenda'); freeRoom('photos');
  if (what !== 'musique') {
    if (what && !linked[what]) toast('La TV n’a pas ' + (what === 'agenda' ? 'd’agenda relié.' : 'd’album relié.'), true);
    else toast(done.length ? 'Copié : ' + done.join(' et ') + '.' : 'La TV n’a ni agenda ni album relié.');
    loadRoom();
  }
  return linked;
}
/** Le téléphone a sa propre autorisation : partager celle de la TV finirait par déconnecter l'un des deux. */
async function linkSpotify(button) {
  let linked = (await act('accounts', {}, true)).result; if (!linked) return;
  if (!linked.client && tvReady() && button) { linked = await copyAccounts(button, 'musique'); if (!linked) return; }
  if (!linked.client) return accountSheet('musique');
  const r = await act('spotifyStart', {}, true); if (!r.ok) return;
  const input = h('input', { class: 'calm', autocomplete: 'off', autocapitalize: 'off', spellcheck: false, placeholder: 'http://127.0.0.1:8899/…', 'aria-label': 'Adresse de la page de Spotify' });
  const open = () => platform('browse', { url: r.result }).catch(e => toast(e.message, true));
  const done = async () => { if (!input.value.trim()) return input.focus(); if ((await act('spotifyFinish', { value: input.value.trim() }, true)).ok) spotifyLinked(); };
  sheetNext = 'spotify';
  sheet(h('h2', {}, 'Relier Spotify'), h('p', { class: 'hint' }, 'Accepte dans la page de Spotify, puis reviens dans Zappette.'), h('button', { class: 'wide main', onclick: open }, 'Ouvrir la page de Spotify'),
    h('details', {}, h('summary', {}, 'La page affiche une erreur ?'), h('p', { class: 'hint' }, 'Copie son adresse entière et colle-la ici.'), input, h('button', { class: 'wide', onclick: done }, 'Valider')));
  open();
}
function spotifyLinked() { if (sheetName === 'spotify') closeSheet(); toast('Spotify est relié à ce téléphone.'); freeRoom('musique'); loadRoom(); if (drawAccounts.box) drawAccounts(); }
listeners.spotify = a => (a.error ? toast(a.error, true) : spotifyLinked());

function accountSheet(what) {
  const city = what === 'ville', music = what === 'musique';
  const [big, small, holder] = { agenda: ['Relier ton agenda', 'L’adresse secrète au format iCal, dans les paramètres de ton agenda. Pour plusieurs agendas, une adresse par ligne.', 'https://…'], photos: ['Relier ton album', 'Le lien de partage de l’album, dans Google Photos.', 'https://photos.app.goo.gl/…'],
    musique: ['Ton identifiant Spotify', 'Le même « Client ID » que sur la TV, visible sur developer.spotify.com.', '32 caractères'], ville: ['Ta ville', 'Pour la météo de ce téléphone. Quand Zappette est à l’écran de la TV, c’est la ville de la TV qui s’affiche.', 'Nom de la ville'] }[what];
  const input = h(what === 'agenda' ? 'textarea' : 'input', { autocomplete: 'off', autocapitalize: city ? 'words' : 'off', spellcheck: false, placeholder: holder, 'aria-label': big, rows: what === 'agenda' ? 3 : undefined });
  const save = async e => {
    const value = input.value.trim(); if (!value) return input.focus();
    const b = e.currentTarget; b.disabled = true;
    const r = await act('accountSet', { what, value }, music); b.disabled = false;
    if (!r.ok) return;
    if (what === 'agenda') askReminders();
    closeSheet(); freeRoom(city ? 'meteo' : what);
    if (music) return linkSpotify();
    loadRoom(); if (drawAccounts.box) drawAccounts();
  };
  sheet(h('h2', {}, big), h('p', { class: 'hint' }, small), input, h('button', { class: 'wide main', onclick: save }, music ? 'Continuer' : 'Enregistrer'));
}
/** Dans les réglages : ce que ce téléphone peut montrer sans la TV. */
async function drawAccounts() {
  const box = drawAccounts.box = $('phoneAccounts'); if (!box) return;
  let a; try { a = await call('accounts'); } catch { return; } if (!a) return;
  const line = (what, sign, name, detail, on) => h('button', { class: 'item', onclick: () => {
    if (what === 'rappels') return leadSheet();
    if (what === 'ville' || !on) return what === 'musique' ? linkSpotify() : accountSheet(what);
    sheet(h('h2', {}, name), h('p', { class: 'hint' }, 'Ce téléphone oubliera ce compte. La TV garde le sien.'), h('button', { class: 'wide', onclick: () => (what === 'musique' ? linkSpotify() : accountSheet(what)) }, 'Changer'),
      h('button', { class: 'wide danger', onclick: async () => { if ((await act('accountForget', { what })).ok) { closeSheet(); freeRoom(what); drawAccounts(); } } }, 'Retirer de ce téléphone'));
  } }, quickIcon(sign), h('span', {}, name, h('small', {}, detail)), icon('right'));
  box.replaceChildren(...[line('agenda', 'agenda', 'Agenda', a.agenda ? a.agenda > 1 ? a.agenda + ' agendas reliés' : 'Relié' : 'À relier', a.agenda), line('photos', 'photos', 'Album photo', a.photos ? 'Relié' : 'À relier', a.photos), line('musique', 'musique', 'Spotify', a.musique ? 'Relié' : 'À relier', a.musique), line('ville', 'meteo', 'Ville de la météo', a.city, true),
    a.agenda > 0 && line('rappels', 'agenda', 'Rappels de rendez-vous', (LEADS.find(l => l[0] === a.lead) || [0, a.lead + ' minutes avant'])[1], true)].filter(Boolean));
  if (a.agenda) askReminders();
}
