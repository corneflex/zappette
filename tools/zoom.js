// The TV interface never zooms. As on Android, a page that overflows gets zoomed out to be shown whole, then back in: watched at every frame, on every page.
// Needs no server: the content comes from screenshots/demo.js.
const { chromium } = require('playwright'), fs = require('fs'), path = require('path');
const A = path.resolve(__dirname, '../tv/src/main/assets'), DEMO = fs.readFileSync(__dirname + '/screenshots/demo.js', 'utf8');
const PIXEL = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==', 'base64');
const STATE = { channels: [{ number: 1, name: 'TF1', open: 'x' }, { number: 2, name: 'France 2', open: 'x' }], reminders: [], menu: '', sounds: 'off', scene: 'disc', version: '1', name: 'Séjour', city: 'Lyon' };
const PAGES = ['accueil', 'recherche', 'programmes', 'soir', 'grille', 'pourtoi', 'videos', 'musique', 'platine', 'fonds', 'photos', 'meteo', 'agenda', 'maison', 'reglages', 'plus', 'claude', 'matin', 'diaporama'];
setTimeout(() => { console.log('TIMEOUT'); process.exit(1); }, 90000).unref();
let bad = 0;
(async () => {
  const b = await chromium.launch(), c = await b.newContext({ locale: 'fr-FR', viewport: { width: 960, height: 540 }, isMobile: true, hasTouch: true });
  async function check(name) {
    const p = await c.newPage(), errs = []; p.on('pageerror', e => errs.push(e.message.slice(0, 200)));
    await p.route('**/*', r => {
      const u = new URL(r.request().url());
      if (u.pathname === '/call/state') return r.fulfill({ json: { ok: true, value: STATE } });
      if (u.host !== 'tv.test') return r.fulfill({ contentType: 'image/png', body: PIXEL });
      const f = A + (u.pathname === '/' ? '/index.html' : u.pathname);
      return fs.existsSync(f) ? r.fulfill({ path: f }) : r.fulfill({ status: 404, json: { ok: false, value: 'Non.' } });
    });
    await p.addInitScript(() => { // before demo.js, which replaces requestAnimationFrame
      const raf = requestAnimationFrame.bind(window); window.STEP = 'arrivée'; window.WIDEST = {}; window.FRAMES = 0; window.__platform = () => null;
      (function look() { raf(look); const d = document.documentElement; if (!d) return; FRAMES++; WIDEST[STEP] = Math.max(WIDEST[STEP] || 0, d.scrollWidth, Math.round(visualViewport.width)); })();
    });
    await p.addInitScript(DEMO);
    await p.goto('http://tv.test/?direct#accueil'); await p.waitForTimeout(700);
    const step = async (k, code, ms = 300) => { await p.evaluate(([k, code]) => { STEP = k; (0, eval)(code); }, [k, code]); await p.waitForTimeout(ms); };
    await step('ouverture', `go('${name}')`, 800);
    for (const k of ['ArrowRight', 'ArrowDown', 'ArrowRight', 'ArrowDown', 'ArrowUp']) await step(k, `__key('${k}')`, 220);
    await step('options', `__key('ContextMenu')`); await step('retour', '__back()');
    await step('OK', `__key('Enter');__keyup('Enter')`, 450); await step('second retour', '__back()', 450);
    await step('fiche', `openSheet('', h('h2', '', 'Une fiche'), button('', 'Fermer', closeSheet))`);
    const r = await p.evaluate(() => ({ wide: Object.entries(WIDEST).filter(e => e[1] !== 960), frames: FRAMES }));
    let ok = !r.wide.length && r.frames > 60 && !errs.length;
    if (name === 'meteo') { await step('jours', `closeSheet(); go('meteo')`, 900); const last = await p.evaluate(() => Math.max(...[...document.querySelectorAll('.day')].map(e => e.getBoundingClientRect().right))); if (!(last > 0 && last <= 960)) { ok = false; r.lastDay = last; } }
    if (!ok) bad++; console.log(ok ? 'ok  ' : 'FAIL', name, ok ? '' : JSON.stringify(r), errs.join(' | ')); await p.close();
  }
  await Promise.all([0, 1, 2, 3].map(async i => { for (let j = i; j < PAGES.length; j += 4) await check(PAGES[j]); }));
  await b.close(); console.log('failed', bad); process.exit(bad ? 1 : 0);
})().catch(e => { console.log(String(e).slice(0, 400)); process.exit(1); });
