// Screenshots for docs/setup.md: the real setup screens, with invented names, addresses and codes. Usage: node setup.js [name …]
// Needs "bash tools/screens.sh --servers" running in another terminal.
const { chromium } = require('playwright'); const fs = require('fs'), path = require('path');
const ROOT = path.resolve(__dirname, '../..'), OUT = ROOT + '/docs/screenshots/', DEMO = fs.readFileSync(__dirname + '/demo.js', 'utf8');
const base = JSON.parse(fs.readFileSync((process.env.CHECKS_DIR || '/tmp/zappette-checks') + '/phone_state.json'));
const TV = { ...base.tv, link: 'CONNECTED', on: true, app: 'net.oqee.androidtv', appName: 'OQEE', name: 'Séjour', model: 'TCL', host: '192.168.1.20' };
const NONE = { agenda: 0, photos: false, musique: false, client: false, city: 'Lyon', lead: 30 };

// Each one: what differs from the sample state, then what to do on the page.
const SHOTS = {
  tv: { state: { tv: { ...TV, host: '', name: '' } }, run: `__event('devices',{items:[{host:'192.168.1.20',name:'TV du séjour'}]})` },
  code: { state: { tv: { ...TV, host: '', name: '' } }, run: `setup={step:'code',host:'192.168.1.20',name:'TV du séjour'};renderSetup();$('codeInput').value='1A2B3C'` },
  channel: { state: { tuner: '' }, run: `show('settings');openSettings('tuner')` },
  films: { run: `show('settings');openSettings('films')`, end: `document.querySelector('[aria-label="Clé TMDB"]').scrollIntoView({block:'center'})` },
  spotify: { run: `accountSheet('musique')`, room: 'musique' },
  calendar: { run: `accountSheet('agenda')`, room: 'agenda' },
  album: { run: `accountSheet('photos')`, room: 'photos' },
  lights: { state: { home: { ...base.home, ready: false, devices: [] } }, run: `show('home')` },
  mac: { run: `show('settings');openSettings('mac')` },
  accounts: { accounts: { agenda: 1, photos: true, musique: true, client: true, city: 'Lyon', lead: 30 }, run: `show('settings');openSettings('zappetteTv')`, end: `$('phoneAccounts').closest('.group').scrollIntoView({block:'start'})` },
};
(async () => {
  const all = process.argv.length > 2 ? process.argv.slice(2) : [...Object.keys(SHOTS), 'on-tv'], b = await chromium.launch();
  for (const name of all) {
    const s = SHOTS[name], phone = !!s, errs = [];
    const p = await (await b.newContext({ locale: 'fr-FR', timezoneId: 'Europe/Paris', viewport: phone ? { width: 390, height: 844 } : { width: 960, height: 540 }, deviceScaleFactor: 2 })).newPage();
    p.on('pageerror', e => errs.push(e.message));
    await p.route('**/*', r => (/^(file:|http:\/\/localhost:8090)/.test(r.request().url()) ? r.continue() : r.fulfill({ status: 404, body: '' })));
    await p.addInitScript(DEMO);
    if (phone) {
      const st = { ...base, tv: TV, pilot: false, lastChannel: 0, cinema: { ...base.cinema, hasKey: false }, mac: { host: '', name: '', paired: false, on: false }, ...s.state };
      await p.addInitScript(([st, accounts]) => {
        window.ZappetteNative = { call(id, m, a) { const x = typeof a === 'string' ? JSON.parse(a) : a || {}, r = m === 'state' || m === 'start' ? st : m === 'home' ? st.home : m === 'accounts' ? accounts : m === 'pilotState' ? { open: false } : m === 'pilotRead' ? { need: { album: 'photos', agenda: 'agenda' }[x.what] || 'musique' } : ['images', 'gallery', 'later', 'picks'].includes(m) ? [] : null; setTimeout(() => __reply(id, true, r), 20); } };
      }, [st, s.accounts || NONE]);
      await p.goto('file://' + ROOT + '/app/src/main/assets/index.html'); await p.waitForTimeout(500);
      await p.evaluate(st => __event('state', st), st); await p.waitForTimeout(600);
      if (s.room) { await p.click('#tabs button >> nth=1'); await p.waitForTimeout(600); await p.click(`.qkMenus [data-page=${s.room}]`); await p.waitForTimeout(900); }
      await p.evaluate(x => { (0, eval)(x); }, s.run); await p.waitForTimeout(900);
      if (s.end) { await p.evaluate(x => { (0, eval)(x); }, s.end); await p.waitForTimeout(500); }
      await p.evaluate(() => { const a = document.activeElement; if (a) a.blur(); });
    } else {
      await p.addInitScript(() => {
        window.__platform = () => null;
        const real = window.fetch; window.fetch = (u, o) => (u === '/call/setup' ? Promise.resolve({ json: () => ({ ok: true, value: { url: 'http://192.168.1.20:8770/example', code: 'EXAMP1ECDE' } }) }) : real(u, o));
      });
      await p.goto('http://localhost:8090/?direct#reglages'); await p.waitForTimeout(2500);
    }
    await p.evaluate(() => { const t = document.querySelector('#toast'); if (t) t.className = ''; }); await p.waitForTimeout(300);
    await p.screenshot({ path: OUT + 'setup-' + name + '.jpg', type: 'jpeg', quality: 85 });
    console.log(name, errs.length ? errs : 'ok'); await p.context().close();
  }
  await b.close();
})();
