// The weather header follows the chosen day; a film asks for the TV's consent, then starts.  node film_weather.js [screenshot folder]
const { chromium } = require('playwright'), fs = require('fs'), shots = process.argv[2]; setTimeout(() => { console.log('TIMEOUT'); process.exit(1); }, 50000).unref();
let bad = 0; const X = (n, ok, x = '') => { if (!ok) bad++; console.log(ok ? 'ok  ' : 'FAIL', n, ok ? '' : JSON.stringify(x)); };
(async () => {
  const b = await chromium.launch({ executablePath: process.env.CHROME || undefined, args: ['--no-sandbox'] }), errs = [];
  const st = JSON.parse(fs.readFileSync((process.env.CHECKS_DIR || '/tmp/zappette-checks') + '/phone_state.json'));
  st.tv = { ...st.tv, link: 'CONNECTED', on: true, app: 'com.tcl.tv', host: '192.168.1.20', name: 'Séjour' }; st.screen = false; st.pilot = false;
  st.apps = [{ name: 'Netflix', pkg: 'com.netflix.ninja', link: 'https://www.netflix.com/title', image: 'none' }]; st.cinema = { ...st.cinema, hasKey: true, services: [{ key: 'NETFLIX', name: 'Netflix', on: true }] };
  const date = i => { const d = new Date(); d.setHours(12, 0, 0, 0); d.setDate(d.getDate() + i); return d.toLocaleDateString('sv-SE'); };
  const weather = { city: 'Lyon', temp: 3, feels: 1, code: 3, day: true, days: Array.from({ length: 7 }, (_, i) => ({ date: date(i), code: i === 2 ? 61 : 0, max: 10 + i, min: i, rain: i === 2 ? 70 : 0 })), hours: Array.from({ length: 168 }, (_, i) => ({ time: date(Math.floor((i + 9) / 24)) + 'T' + String((i + 9) % 24).padStart(2, '0') + ':00', temp: Math.floor((i + 9) / 24) * 10, code: 0, rain: 0, day: true })) };
  const film = { kind: 'movie', id: 1, title: 'Dune', year: 2021, summary: 'Du sable.', genres: '', cast: [], more: [], offers: [{ name: 'Netflix', tv: 'Netflix', how: 'in', mine: true }], vote: 0 };
  const open = async weather => {
    const p = await (await b.newContext({ locale: 'fr-FR', viewport: { width: 390, height: 800 }, hasTouch: true })).newPage(); p.setDefaultTimeout(4000); p.on('pageerror', e => errs.push(e.stack)); await p.route(/^https/, r => r.abort());
    await p.addInitScript(([st, weather, film]) => { window.LOG = []; window.CONSENT = false; window.ZappetteNative = { call(id, m, a) { const x = typeof a === 'string' ? JSON.parse(a) : a || {}; LOG.push(m);
      const v = m === 'state' || m === 'start' ? st : m === 'pilotRead' ? { data: x.what === 'weather' ? weather : {} } : m === 'film' ? film : m === 'pilotState' ? { open: false } : ['later', 'logos'].includes(m) ? [] : m === 'guide' ? {} : null;
      setTimeout(() => m === 'screen' && !CONSENT ? __reply(id, false, 'La TV n’a pas donné son accord.') : __reply(id, true, v), 30); } }; }, [st, weather, film]);
    await p.goto('file://' + require('path').resolve(__dirname, '../app/src/main/assets/index.html')); await p.waitForTimeout(500); await p.evaluate(st => { setup = null; __event('state', st); }, st); await p.waitForTimeout(300); return p;
  };
  await Promise.all([async () => { // Weather
    const p = await open(weather), head = () => p.textContent('#rmHead'), hours = () => p.$$eval('.rmHours div b', l => [...new Set(l.map(e => e.textContent))].join());
    await p.evaluate(() => openRoom('meteo')); await p.waitForTimeout(600); X('aujourd’hui : le temps qu’il fait', (await head()).includes('3°') && (await head()).includes('ressenti 1°'), await head());
    await p.click('.rmTemp[data-day="2"]'); await p.waitForTimeout(400); X('l’en-tête suit le jour choisi', (await head()).startsWith('12°') && (await head()).replace(/\u00a0/g, ' ').includes('de 2° à 12°') && (await head()).includes('pluie 70 %'), await head()); X('avec ses propres heures', await hours() === '20°', await hours()); if (shots) await p.screenshot({ path: shots + '/meteo.png' });
    await p.click('[aria-label="Jour suivant"]'); await p.waitForTimeout(300); X('et les flèches aussi', (await head()).startsWith('13°'), await head());
    await p.click('.rmTemp[data-day="0"]'); await p.waitForTimeout(300); X('retour à maintenant', (await head()).includes('ressenti'), await head());
  }, async () => { // An older TV app: 25 hours only
    const p = await open({ ...weather, hours: weather.hours.slice(0, 25) }); await p.evaluate(() => openRoom('meteo')); await p.waitForTimeout(600); await p.click('.rmTemp[data-day="1"]'); await p.waitForTimeout(300); X('TV plus ancienne : le jour, sans heures tronquées', (await p.textContent('#rmHead')).startsWith('11°') && !await p.$('.rmHours'));
  }, async () => { // Film
    const p = await open(weather), log = m => p.evaluate(m => LOG.filter(x => x === m).length, m), tap = async t => { await p.locator('#sheet button', { hasText: t }).first().click(); await p.waitForTimeout(400); };
    await p.evaluate(f => { filmSheet({ kind: f.kind, id: f.id, title: f.title }); }, film); await p.waitForTimeout(500); await tap('Regarder sur Netflix'); if (shots) await p.screenshot({ path: shots + '/accord.png' });
    X('l’accord est demandé, Netflix ne s’ouvre pas seul', await p.isVisible('text=Autoriser et lancer') && await log('launch') === 0); await tap('Autoriser et lancer'); X('refusé : rien n’est lancé, on peut réessayer', await log('watch') === 0 && await p.isEnabled('text=Autoriser et lancer'));
    await p.evaluate(() => { CONSENT = true; }); await tap('Autoriser et lancer'); X('accordé : le film démarre', await log('watch') === 1); X('la fiche du film revient', await p.isVisible('text=Regarder sur Netflix'));
    await p.evaluate(() => { state.screen = false; }); await tap('Regarder sur Netflix'); await tap('Ouvrir seulement Netflix'); X('ou seulement l’appli', await log('launch') === 1 && await log('watch') === 1);
  }].map(f => f().catch(e => { bad++; console.log('FAIL', String(e).slice(0, 400)); })));
  console.log(errs.join('\n') || 'no errors', 'failed', bad); await b.close(); process.exit(bad || errs.length ? 1 : 0);
})();
