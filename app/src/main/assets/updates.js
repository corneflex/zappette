/* Tout mettre à jour d'un seul bouton : le Mac, puis la TV par le Mac, puis ce téléphone, qui se ferme en dernier. */
const UP = [['mac', 'Mac', 'mac'], ['tv', 'TV', 'tv'], ['phone', 'Ce téléphone', 'remote']];
let upInfo = null, upPack = false, upSteps = {}, upRunning = false;
const upShown = () => !!$('upList') && !$('sheetBack').hidden;
const upNeeds = d => !!(upInfo && upInfo[d] && upInfo[d].to && upInfo[d].has && upInfo[d].to !== upInfo[d].has);

function updateStep(device, text, look = '') { upSteps[device] = { text, look }; drawUpdates(); }
listeners.sending = ({ percent }) => updateStep('mac', `Envoi du paquet, ${percent} %`, 'busy');
listeners.package = () => openUpdates();

async function openUpdates(start) {
  if (!upRunning) { upInfo = null; upSteps = {}; }
  sheet(h('h2', {}, 'Mises à jour'), h('p', { class: 'hint', id: 'upSay' }), h('div', { class: 'list', id: 'upList' }), h('button', { class: 'wide main', id: 'upGo', onclick: updateAll }), h('button', { class: 'link', id: 'upPick', onclick: pickPackage }, 'J’ai un paquet zappette-mac dans ce téléphone'));
  drawUpdates();
  if (upRunning) return;
  await readUpdates();
  if (start && upShown() && !upRunning && (upPack || UP.some(([d]) => upNeeds(d)))) updateAll();
}
async function readUpdates() {
  try { upPack = !!((await platform('package')) || {}).waiting; } catch { upPack = false; }
  try { upInfo = await call('updates'); } catch (e) { upInfo = { error: e.message }; }
  drawUpdates();
}
async function pickPackage() {
  try { if (await platform('package', { pick: true })) { upPack = true; drawUpdates(); } } catch (e) { toast(e.message, true); }
}
function drawUpdates() {
  if (!upShown()) return;
  const n = upInfo, any = UP.some(([d]) => upNeeds(d)), done = !upRunning && Object.keys(upSteps).length > 0;
  $('upSay').textContent = !n ? 'Je demande au Mac…' : n.error || (n.old ? 'Le Mac a une version trop ancienne pour se mettre à jour seul. Installe la nouvelle une dernière fois avec installer.sh.' : upRunning ? 'Garde Zappette ouverte. La TV se ferme un instant, puis ce téléphone.'
    : upPack ? 'Paquet reçu. Le Mac en vérifie la signature avant de l’installer.' : done ? '' : any ? 'Une nouvelle version est prête.' : 'Tout est à jour.');
  $('upList').replaceChildren(...UP.map(([id, name, sign]) => {
    const d = n && n[id], step = upSteps[id];
    const line = step ? step.text : !n ? '…' : !d || !d.has ? (id === 'tv' && !n.error && !n.old ? 'Version inconnue : TV éteinte, ou Mac non autorisé' : 'Version inconnue') : upNeeds(id) ? `${d.has}, la ${d.to} est prête` : `${d.has}, à jour`;
    return h('div', { class: 'item upLine ' + (step ? step.look : upNeeds(id) ? 'new' : '') }, icon(sign), h('span', {}, id === 'mac' && n && n.name || name, h('small', {}, line)), step && step.look === 'done' ? icon('check') : null);
  }));
  $('upGo').textContent = upRunning ? 'Mise à jour en cours…' : 'Tout mettre à jour';
  $('upGo').disabled = upRunning || !n || !(any || upPack) || !!n.old;
  $('upPick').hidden = upRunning || upPack || !n || !!n.error || !!n.old;
}
const upWait = ms => new Promise(ok => setTimeout(ok, ms));
async function updateAll() {
  if (upRunning) return;
  upRunning = true; upSteps = {}; drawUpdates();
  const wasThere = onTvApp();
  try {
    if (upPack) {
      updateStep('mac', 'Envoi du paquet…', 'busy');
      try { await call('packageSend'); upPack = false; delete upSteps.mac; } catch (e) { upPack = false; updateStep('mac', e.message, 'bad'); }
      await readUpdates();
    }
    if (upInfo && upInfo.mac && upNeeds('mac')) {
      const to = upInfo.mac.to;
      try {
        updateStep('mac', 'Vérification et installation…', 'busy');
        await call('updateMac');
        updateStep('mac', 'Le Mac redémarre Zappette…', 'busy');
        // Le relais se coupe quelques secondes, puis répond avec sa nouvelle version.
        let back = null;
        for (let i = 0; i < 25 && !back; i++) { await upWait(2500); try { const v = await call('updates'); if (v.mac && v.mac.has === to) back = v; } catch {} }
        if (!back) throw new Error('Le Mac n’a pas répondu avec sa nouvelle version. Il revient seul à l’ancienne si elle ne démarre pas.');
        upInfo = back; updateStep('mac', `Zappette ${to} est installée`, 'done');
      } catch (e) { updateStep('mac', e.message, 'bad'); await readUpdates(); }
    }
    if (upNeeds('tv')) {
      const to = upInfo.tv.to;
      try {
        updateStep('tv', 'Installation sur la TV…', 'busy');
        const r = await call('updateTv');
        if (r.confirm) {
          updateStep('tv', r.text, 'busy');
          let has = '';
          for (let i = 0; i < 30 && has !== to; i++) { await upWait(3000); try { const v = await call('pilotState'); has = v.version || has; if (has !== to) has = (await call('updates')).tv.has; } catch {} }
          if (has !== to) throw new Error('La TV attend toujours ta confirmation.');
        }
        updateStep('tv', `Zappette ${to} est installée`, 'done');
        if (wasThere) act('tvLaunch', {}, true);
      } catch (e) { updateStep('tv', e.message, 'bad'); }
    }
    if (upNeeds('phone')) {
      try { updateStep('phone', 'Téléchargement…', 'busy'); updateStep('phone', await call('install'), 'busy'); } catch (e) { updateStep('phone', e.message, 'bad'); }
    }
  } finally { upRunning = false; drawUpdates(); }
}
/** Un paquet partagé vers Zappette ouvre cet écran. */
setTimeout(async () => { try { const p = await platform('package'); if (p && p.open) openUpdates(); } catch {} }, 600);
