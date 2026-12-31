/* The scenario editor, with the real core, a simulated TV, simulated lamps and a simulated Claude.
   node scenarios.js <fake_tv.py log> [screenshot folder]. Needs :core:devHome (8081), fake_tuya.py (8097) and fake_tv.py (see screens.sh). */
const { chromium } = require('playwright'), fs = require('fs'), http = require('http');
const [tvLog, shots] = process.argv.slice(2); setTimeout(() => { console.log('TIMEOUT'); process.exit(1); }, 100000).unref();
let bad = 0; const X = (n, ok, x = '') => { if (!ok) bad++; console.log(ok ? 'ok  ' : 'FAIL', n, ok ? '' : JSON.stringify(x)); };
const wait = ms => new Promise(r => setTimeout(r, ms));
const until = async (test, ms = 8000) => { for (const end = Date.now() + ms; Date.now() < end; await wait(80)) { const v = await test(); if (v) return v; } return false; };
const api = async (method, args = {}) => { const r = await (await fetch('http://localhost:8081/call/' + method, { method: 'POST', body: JSON.stringify(args) })).json(); if (!r.ok) throw new Error(method + ' : ' + r.value); return r.value; };
const state = () => api('state'), lamp = async name => (await api('home')).devices.find(d => d.name === name);

// What Claude is asked, and what it answers.
const asked = []; let reply = '';
const claude = http.createServer((q, r) => { let body = ''; q.on('data', d => body += d).on('end', () => { const said = reply; asked.push(JSON.parse(body)); setTimeout(() => { r.setHeader('content-type', 'application/json'); r.end(JSON.stringify({ role: 'assistant', stop_reason: 'end_turn', content: [{ type: 'text', text: said }] })); }, 500); }); });

(async () => {
  await new Promise(r => claude.listen(8098, '127.0.0.1', r));
  await api('homeLink', { id: 'accessidfake12345678', secret: '0123456789abcdef0123456789abcdef' });
  const id = {}; for (const d of (await state()).home.devices) id[d.name] = d.id;
  for (const [name, room] of [['Plafonnier', 'Salon'], ['Ruban télé', 'Salon'], ['Prise sapin', 'Salon'], ['Lampe de lecture', 'Chambre'], ['Veilleuse Zigbee', 'Chambre']]) await api('homeName', { id: id[name], name, room, light: name !== 'Prise sapin' });
  if (!(await state()).tv.host) {
    await api('pairStart', { host: '127.0.0.1', name: 'Séjour' });
    const code = await until(() => (fs.readFileSync(tvLog, 'utf8').trim().split('\n').map(l => { try { return JSON.parse(l); } catch { return {}; } }).filter(l => l.kind === 'code').pop() || {}).code);
    await api('pairFinish', { code });
  }
  X('TV simulée reliée', await until(async () => (await state()).tv.link === 'CONNECTED'), (await state()).tv);
  await api('homeSet', { id: id.Plafonnier, change: { bright: 80, warmth: 30 } });

  const b = await chromium.launch({ executablePath: process.env.CHROME || undefined, args: ['--no-sandbox'] }), errs = [];
  const p = await (await b.newContext({ locale: 'fr-FR', viewport: { width: 390, height: 800 }, hasTouch: true })).newPage(); p.setDefaultTimeout(5000); p.on('pageerror', e => errs.push(e.stack));
  const shot = n => shots && p.screenshot({ path: `${shots}/${n}.png` });
  const tap = async (text, within = '#sheet') => { await p.locator(`${within} button`, { hasText: text }).first().click(); await wait(330); };
  const rows = () => p.$$eval('.scnStep', l => l.map(e => e.querySelector('b').textContent + ' | ' + e.querySelector('small').textContent + ((e.querySelector('.scnWhen.set') || {}).textContent || '')));
  // The dev server replays its past events, from before the TV was paired: let them pass.
  const ready = async () => { await p.waitForFunction(() => document.querySelector('#tvName').textContent); await wait(1200); await p.evaluate(async () => { setup = null; state = await call('state'); render(); }); };
  await p.goto('http://localhost:8081/'); await ready();
  const list = async () => { await p.evaluate(() => { closeSheet(); show('scenarios'); }); await wait(500); };
  await list(); await shot('liste');

  await (async () => { // A scenario built by hand
    await p.click('#addScenario'); await wait(400); await shot('vide');
    await tap('Ajouter une étape'); await shot('familles');
    await tap('Lumières et appareils'); await tap('Salon'); await tap('Lampe de lecture'); await shot('appareils');
    X('la pièce coche ses lampes, pas sa prise', JSON.stringify(await p.$$eval('.scnThings [aria-pressed=true]', l => l.map(e => e.textContent)).then(l => l.sort())) === '["Lampe de lecture","Plafonnier","Ruban télé"]');
    await tap('Continuer avec 3 appareils'); await tap('Couleur'); await p.click('[aria-label=Violet]'); await shot('couleur');
    await tap('Ajouter');
    X('une pièce et une lampe font deux étapes', JSON.stringify(await rows()) === '["Salon | Violet, 60 %","Lampe de lecture | Violet, 60 %"]', await rows());
    await tap('Ajouter une étape'); await tap('Appli'); await shot('applis'); await tap('Netflix');
    await tap('Ajouter une étape'); await tap('Volume'); await p.$eval('#sheet .thick', e => { e.value = 40; e.dispatchEvent(new Event('input')); e.dispatchEvent(new Event('change')); }); await tap('Ajouter');
    await tap('Ajouter une étape'); await tap('Éteindre'); await p.locator('.scnWhen').nth(4).click(); await wait(300); await shot('quand'); await tap('Après 2 h');
    await tap('Ajouter une étape'); await tap('Lumières et appareils'); await tap('Prise sapin'); await tap('Continuer avec 1 appareil');
    X('une prise s’allume ou s’éteint, rien d’autre', JSON.stringify(await p.$$eval('.chip', l => l.map(e => e.textContent))) === '["Allumer","Éteindre"]'); await tap('Éteindre'); await shot('prise'); await tap('Ajouter');
    await p.click('.scnFace'); await wait(300); await p.click('[aria-label=Fête]'); await p.click('[aria-label=Mauve]'); await shot('style'); await tap('C’est bon');
    // Reordering, with the keyboard then with the finger.
    await p.locator('.rmGrip').nth(5).focus(); await p.keyboard.press('ArrowUp'); X('déplacée au clavier', (await rows())[4].startsWith('Prise sapin'), await rows());
    const from = await p.locator('.rmGrip').nth(4).boundingBox(), to = await p.locator('.rmGrip').nth(0).boundingBox();
    await p.mouse.move(from.x + 20, from.y + 20); await p.mouse.down(); await p.mouse.move(from.x + 20, from.y - 60, { steps: 5 }); await p.mouse.move(to.x + 20, to.y + 10, { steps: 8 }); await shot('glisser'); await p.mouse.up(); await wait(300);
    X('déplacée au doigt', (await rows())[0].startsWith('Prise sapin'), await rows()); await shot('editeur');
  })();

  await (async () => { // Trying it, then giving everything back
    await tap('Essayer'); X('l’essai peut être arrêté aussitôt', await until(() => p.isVisible('.scnFoot .back')));
    const s = await until(async () => { const s = await state(); return s.scenario && !s.scenario.running && s; }, 25000);
    X('essai : TV', s && s.tv.app === 'com.netflix.ninja' && Math.round(s.tv.volume * 100 / s.tv.volumeMax) === 40, s && s.tv); X('essai : lampes', (await lamp('Plafonnier')).coloured && !(await lamp('Prise sapin')).on); X('essai : extinction prévue et nommée', s.timers.length === 1 && s.timers[0].label === 'Éteindre la TV', s.timers);
    await shot('essai'); await tap('Remettre comme avant');
    const z = await until(async () => { const s = await state(); return !s.scenario && s.tv.volume === 23 && s; }, 25000), l = await lamp('Plafonnier');
    X('tout est rendu', z && !z.timers.length && z.tv.app !== 'com.netflix.ninja' && !l.coloured && l.bright === 80 && l.warmth === 30 && (await lamp('Prise sapin')).on, [z && z.tv, z && z.timers, l]);
  })();

  await (async () => { // Drafts
    await tap('Enregistrer'); X('un nom est demandé', (await p.textContent('#toast')).includes('Donne un nom'));
    await p.evaluate(() => __back()); await wait(300); X('fermé sans enregistrer : le brouillon attend', await p.isVisible('.scnCard.kept')); await shot('brouillon');
    await p.reload(); await ready(); await list();
    await p.click('.scnCard.kept .scnGo'); await wait(400); X('et survit à un redémarrage', (await rows()).length === 6, await rows());
    await p.fill('.scnHead input', 'Soirée fête'); await tap('Enregistrer'); await wait(300);
    X('enregistré', (await state()).scenarios.some(s => s.name === 'Soirée fête' && s.icon === 'party' && s.color === 'mauve' && s.actions.length === 6) && !await p.isVisible('.scnCard.kept'));
  })();

  await (async () => { // One tap starts, the next one goes back
    const card = p.locator('.scnCard', { hasText: 'Soirée fête' });
    await card.locator('.scnGo').click(); X('la carte s’allume aussitôt', await until(() => p.isVisible('.scnCard.on'), 1500)); await shot('en-cours');
    await until(async () => { const s = await state(); return s.scenario && !s.scenario.running; }, 25000); await wait(200); await shot('actif');
    await p.evaluate(() => show('menus')); await wait(500); await shot('zappette'); X('il rejoint les raccourcis de Zappette', (await p.textContent('#qkScenes')).includes('Soirée fête'));
    await p.click('#qkScenes [aria-pressed=true]'); X('un second appui revient', await until(async () => { const s = await state(); return !s.scenario && s.tv.volume === 23; }, 25000));
    // Stopped halfway.
    await list(); await card.locator('.scnGo').click(); await wait(500); await card.locator('.scnGo').click();
    X('arrêté en route', await until(async () => { const s = await state(); return !s.scenario && s.tv.volume === 23 && !s.timers.length; }, 25000)); X('la lampe aussi', await until(async () => { const l = await lamp('Plafonnier'); return !l.coloured && l.bright === 80; }));
  })();

  await (async () => { // Changing, copying, deleting
    await p.click('[aria-label="Modifier Soirée fête"]'); await wait(400); await p.locator('.scnWhat').nth(1).click(); await wait(300);
    X('une étape se rouvre avec son choix', JSON.stringify(await p.$$eval('.scnRoom[aria-pressed=true]', l => l.map(e => e.textContent.slice(0, 5)))) === '["Salon"]');
    await tap('Ruban télé'); X('décocher une lampe garde les autres', JSON.stringify(await p.$$eval('.scnThings [aria-pressed=true]', l => l.map(e => e.textContent))) === '["Plafonnier"]'); await tap('Continuer'); await tap('Blanc'); await shot('blanc'); await tap('Valider');
    X('étape changée', (await rows())[1] === 'Plafonnier | Blanc chaud, 60 %', await rows());
    await p.evaluate(() => closeSheet()); await wait(300); await p.click('[aria-label="Modifier Soirée fête"]'); await wait(400); X('les changements sont repris', (await rows())[1].startsWith('Plafonnier')); await tap('Revenir à la version d’avant'); X('ou abandonnés', (await rows())[1].startsWith('Salon'), await rows());
    X('sans laisser de brouillon', await p.evaluate(() => scnKept() === null));
    await tap('Dupliquer'); await tap('Enregistrer'); await wait(300); X('dupliqué', (await state()).scenarios.some(s => s.name === 'Soirée fête (copie)'));
    await p.click('[aria-label="Modifier Soirée fête (copie)"]'); await wait(400); await tap('Supprimer'); await shot('supprimer'); await tap('Supprimer'); await wait(300); X('supprimé', !(await state()).scenarios.some(s => s.name.endsWith('(copie)')));
  })();

  await (async () => { // Orders in words
    await p.click('#addScenario'); await wait(300); await tap('Ajouter une étape'); await tap('Écrire un ordre'); await p.fill('#sheet input', 'fais un café'); await tap('Ajouter'); X('un ordre incompris est refusé', (await p.textContent('#toast')).includes('comprends pas')); await p.fill('#sheet input', 'mets Arte et baisse le son'); await tap('Ajouter'); X('un ordre compris est gardé', (await rows()).length === 1);
    for (const kind of ['Chaîne', 'Page de Zappette', 'Touche', 'Radio', 'Musique', 'Vidéo YouTube', 'Attendre', 'Ambiance cinéma']) { await tap('Ajouter une étape'); await tap(kind); await shot('form-' + kind.toLowerCase().replace(/ .*/, '')); await p.evaluate(() => scnHome()); await wait(250); }
    await tap('Jeter');
  })();

  await (async () => { // Claude
    await p.click('#askScenario'); await wait(400); await shot('ia-sans'); X('sans Claude, l’appli dit comment le relier', (await p.textContent('#sheet')).includes('associe ton Mac'));
    await p.evaluate(() => closeSheet()); await api('aiSettings', { key: 'clef-de-test' }); await until(() => p.evaluate(() => canTalk())); await wait(300);
    reply = 'Je ne sais pas.'; let turn = 0;
    await p.click('#askScenario'); await wait(400); await shot('ia'); await p.fill('textarea', 'Soirée jazz dans le salon');
    const good = JSON.stringify({ scenario: { name: 'Soirée jazz', icon: 'music', color: 'mandarine', actions: [{ do: 'lights', room: 'salon', set: { bright: 25, warmth: 0 } }, { do: 'app', name: 'Spotify' }, { do: 'app', name: 'Appli inventée' }, { do: 'volume', level: 30 }] }, note: 'Lumières basses et chaudes, puis Spotify.' });
    const flip = setInterval(() => { if (asked.length > turn) { turn = asked.length; reply = good; } }, 20);
    await tap('Écrire le scénario'); await shot('ia-attente'); X('le brouillon s’ouvre dans l’éditeur', await until(() => p.isVisible('.scnStep'), 6000)); clearInterval(flip); await wait(400); await shot('ia-brouillon');
    X('réponse illisible : redemandée une fois', asked.length === 2 && JSON.stringify(asked[1]).includes('n\'était pas utilisable'), asked.length); X('sans aucun outil', !asked.some(a => a.tools && a.tools.length)); X('Claude reçoit les appareils réels', JSON.stringify(asked[0]).includes('Lampe de lecture'));
    X('ce qui n’existe pas est dit et retiré', (await p.textContent('.scnNote')).includes('Appli inventée') && (await rows()).length === 3, await rows()); X('rien n’est lancé ni enregistré', !(await state()).scenario && !(await state()).scenarios.some(s => s.name === 'Soirée jazz'));
    reply = JSON.stringify({ scenario: { name: 'Soirée jazz', icon: 'music', color: 'mandarine', actions: [{ do: 'volume', level: 15 }] }, note: 'Plus calme.' });
    await tap('Demander un changement'); await tap('Rends-le plus calme'); await tap('Modifier'); await until(async () => (await rows()).length === 1); X('changement demandé à Claude', (await rows()).length === 1 && JSON.stringify(asked[2]).includes('Soirée jazz')); await wait(300); await shot('ia-change');
    await tap('Revenir à la version d’avant'); X('et annulé', (await rows()).length === 3); await tap('Jeter');
    await p.evaluate(() => { show('ai'); }); await wait(400); await p.fill('#askInput', 'Crée un scénario pour une soirée calme'); await p.keyboard.press('Enter'); X('« crée un scénario » dans Demander', await until(() => p.isVisible('#chat .try >> text=Voir et modifier'), 6000)); await wait(300); await shot('demander'); await p.locator('#chat .try', { hasText: 'Voir et modifier' }).click(); await wait(400); X('s’ouvre dans l’éditeur', (await rows()).length === 1); await tap('Jeter');
  })();

  await (async () => { // Small and large screens: nothing sticks out
    for (const [width, height] of [[320, 568], [844, 390]]) {
      await p.setViewportSize({ width, height }); await list(); await shot('liste-' + width); await p.click('[aria-label="Modifier Soirée fête"]'); await wait(400); await shot('editeur-' + width);
      X('rien ne déborde à ' + width, await p.evaluate(() => [...document.querySelectorAll('#sheet, #sheet *')].every(e => { const r = e.getBoundingClientRect(); return !r.width || e.closest('svg') || r.right <= innerWidth + 1 && r.left >= -1; }))); await tap('Ajouter une étape'); await tap('Lumières et appareils'); await shot('appareils-' + width);
    }
  })();
  console.log(errs.join('\n') || 'no errors', 'failed', bad); await b.close(); process.exit(bad || errs.length ? 1 : 0);
})().catch(e => { console.log('FAIL', e.stack.slice(0, 900)); process.exit(1); });
