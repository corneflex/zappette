/* A question asked to Claude on the phone and followed on the TV: loader on both sides, steps, answer.
   node claude.js <zappette folder> <phone_state.json> <tv_state.json> [screenshot folder]. Both states come from /call/state on the dev servers (see screens.sh). */
const { chromium } = require('playwright'), fs = require('fs');
const [dir, ps, ts, shots] = process.argv.slice(2); setTimeout(() => { console.log('TIMEOUT'); process.exit(1); }, 60000).unref();
let bad = 0; const X = (n, ok, x = '') => { if (!ok) bad++; console.log(ok ? 'ok  ' : 'FAIL', n, ok ? '' : JSON.stringify(x)); };
(async () => {
  const b = await chromium.launch({ executablePath: process.env.CHROME || undefined, args: ['--no-sandbox', '--allow-file-access-from-files'] }), errs = [];
  const st = JSON.parse(fs.readFileSync(ps)), tvs = JSON.parse(fs.readFileSync(ts)); tvs.mac = true;
  st.pilot = true; st.mac = { ...st.mac, on: true, paired: true, name: 'Mac' }; st.tv = { ...st.tv, link: 'CONNECTED', on: true, app: 'fr.zappette.tv', appName: 'Zappette', name: 'Séjour', host: '192.168.1.20', volume: 14, volumeMax: 50 };
  const page = async (size, file, init, arg) => { const p = await (await b.newContext({ locale: 'fr-FR', viewport: size })).newPage(); p.setDefaultTimeout(4000); p.on('pageerror', e => errs.push(e.stack.slice(0, 300))); await p.route(/^https/, r => r.abort()); await p.addInitScript(init, arg); await p.goto('file://' + dir + file); return p; };
  async function pair(old) { // [old] : une TV d'avant, qui ne connaît pas l'attente
    const tv = await page({ width: 960, height: 540 }, '/tv/src/main/assets/index.html?direct', st => { window.ZappetteNative = window.Native = { call(id, m) { const v = m === 'state' ? st : m === 'platform' ? null : m === 'claude' ? { text: 'x', films: [] } : null; setTimeout(() => __reply(id, true, v), 10); } }; }, tvs);
    const ph = await page({ width: 390, height: 700 }, '/app/src/main/assets/index.html', st => {
      window.LOG = []; window.ZappetteNative = { call(id, m, a) { const x = typeof a === 'string' ? JSON.parse(a) : a || {};
        if (m === 'ask') { window.ANSWER = (ok, v) => __reply(id, ok, v); return; }
        if (m === 'pilot') { LOG.push(x); return void toTv(x).then(ok => __reply(id, ok, ok ? 'Fait.' : 'Demande inconnue.')); }
        const v = m === 'state' || m === 'start' ? st : m === 'pilotState' ? { open: true, page: 'claude', check: '1' } : ['later', 'logos'].includes(m) ? [] : m === 'guide' ? {} : null; setTimeout(() => __reply(id, true, v), 10); } };
    }, st);
    let n = 0; await ph.exposeFunction('toTv', async x => { if (old && ['asking', 'askStep', 'askFail'].includes(x.do)) return false; await tv.evaluate(o => __event('pilot', o), x.do === 'said' ? { ...x, id: 900 + ++n, turn: x.turn || 0, stay: !!x.stay } : x); return true; });
    await ph.waitForTimeout(500); await ph.evaluate(st => { setup = null; __event('state', st); show('ai'); }, st); await ph.waitForTimeout(300);
    return [ph, tv];
  }
  const inView = ph => ph.evaluate(() => { const w = document.querySelector('#chat > .it.wait'); if (!w) return 'absent'; if (!w.offsetHeight) return 'caché'; const r = w.getBoundingClientRect(), c = document.getElementById('chat').getBoundingClientRect(); return r.bottom <= c.bottom + 1 && r.top >= c.top || [r.top, r.bottom, c.bottom]; });
  const talk = tv => tv.evaluate(() => ((document.querySelector('.talk') || {}).textContent || ''));
  const wait = ms => new Promise(r => setTimeout(r, ms));
  const shot = (p, n) => shots && p.screenshot({ path: shots + '/' + n + '.png' });
  await Promise.all([async () => { // Claude cherche sur le web
    const [ph, tv] = await pair(); await ph.evaluate(() => { beaming = true; beamHere = true; drawBeam(); });
    await ph.evaluate(() => { ask('Quel film ce soir ?'); }); await wait(500);
    X('téléphone : attente visible', await inView(ph) === true, await inView(ph)); X('TV : question et attente aussitôt', (await talk(tv)).includes('Quel film ce soir ?') && await tv.isVisible('.step .loader'), await talk(tv));
    for (let i = 0; i < 14; i++) { await ph.evaluate(i => __event('action', { text: 'Recherche : films du soir, page ' + i }), i); await wait(40); }
    await wait(500); X('téléphone : attente visible après 14 recherches', await inView(ph) === true, await inView(ph)); X('TV : suit les recherches', (await talk(tv)).includes('page 13'), await talk(tv)); await shot(ph, 'tel'); await shot(tv, 'tv');
    await ph.evaluate(() => ANSWER(true, { answer: 'Regarde « Dune » (2021).' })); await wait(700);
    const t = await talk(tv); X('TV : réponse après une recherche', t.includes('Regarde') && !await tv.$('.step'), t); X('TV : question une seule fois', t.split('Quel film').length === 2, t); X('téléphone : attente partie', await inView(ph) === 'absent'); await shot(tv, 'tv-reponse');
    await ph.evaluate(() => { ask('Et demain ?'); }); await wait(300); await ph.evaluate(() => ANSWER(false, 'Le Mac ne répond pas.')); await wait(400); X('TV : échec dit, attente finie', (await talk(tv)).includes('Le Mac ne répond pas.') && !await tv.$('.step .loader'), await talk(tv));
  }, async () => { // Claude agit dans Zappette, puis ouvre une autre appli
    const [ph, tv] = await pair(); await ph.evaluate(() => { beaming = true; beamHere = true; drawBeam(); ask('Montre la météo'); }); await wait(400);
    await tv.evaluate(() => __event('pilot', { do: 'page', page: 'meteo' })); await ph.evaluate(() => __event('action', { text: 'C\'est affiché sur la TV.' })); await ph.evaluate(() => ANSWER(true, { answer: 'Voilà la météo.' })); await wait(500);
    X('ce que Claude a montré reste', await tv.evaluate(() => page.name) === 'meteo'); await tv.evaluate(() => go('claude')); await wait(200); X('sa réponse est rangée', (await talk(tv)).includes('Voilà la météo.') && !await tv.$('.step'), await talk(tv));
    await ph.evaluate(() => { ask('Mets Arte'); }); await wait(300); await tv.evaluate(() => { __event('hidden', { on: true }); __event('hidden', { on: false }); }); await wait(200); X('autre appli : plus d’attente au retour', !await tv.$('.step'), await talk(tv));
  }, async () => { // bouton TV éteint, puis allumé pendant la question
    const [ph, tv] = await pair(); await ph.evaluate(() => { ask('Un bon livre ?'); }); await wait(300); X('bouton éteint : rien sur la TV', await ph.evaluate(() => !LOG.some(x => x.do === 'asking')));
    await ph.evaluate(() => { beamToggle(); }); await wait(500); X('allumé en route : la TV rejoint l’attente', (await talk(tv)).includes('Un bon livre ?') && await tv.isVisible('.step .loader'), await talk(tv));
    await ph.evaluate(() => ANSWER(true, { answer: 'Dune.' })); await wait(500); X('puis la réponse', (await talk(tv)).includes('Dune.'), await talk(tv));
  }, async () => { // TV pas encore à jour
    const [ph, tv] = await pair(true); await ph.evaluate(() => { beaming = true; beamHere = true; drawBeam(); ask('Quoi voir ?'); }); await wait(300); await ph.evaluate(() => __event('action', { text: 'Recherche : x' })); await ph.evaluate(() => ANSWER(true, { answer: 'Arte.' })); await wait(600);
    X('TV plus ancienne : reçoit la réponse', (await talk(tv)).includes('Arte.'), await talk(tv)); X('sans message d’erreur', !(await ph.evaluate(() => (document.getElementById('toast') || {}).textContent || '')).includes('inconnue'));
  }].map(f => f().catch(e => { bad++; console.log('FAIL', String(e).slice(0, 400)); })));
  console.log(errs.join('\n') || 'no errors', 'failed', bad); await b.close(); process.exit(bad ? 1 : 0);
})();
