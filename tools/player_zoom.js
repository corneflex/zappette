// Emulated touch screen: as on Android, a page wider than the screen gets zoomed out.
const { chromium } = require('playwright'); const fs = require('fs'), A = __dirname + '/../tv/src/main/assets/';
(async () => { const b = await chromium.launch();
  const c = await b.newContext({ viewport: { width: 960, height: 540 }, isMobile: true, hasTouch: true }), p = await c.newPage();
  await p.route('**/*', r => { const u = new URL(r.request().url()); if (u.host !== 'fr.zappette.tv') return r.abort(); const f = A + u.pathname.slice(1); return fs.existsSync(f) ? r.fulfill({ path: f }) : r.fulfill({ status: 404 }); });
  let bad = 0; const m = async n => { const x = await p.evaluate(() => ({ w: document.documentElement.scrollWidth, h: document.documentElement.scrollHeight, s: visualViewport.width, i: innerWidth })); const ok = x.w <= 960 && x.h <= 540 && x.s === 960 && x.i === 960; if (!ok) bad++; console.log(ok ? 'ok   ' : 'FAIL ', n, JSON.stringify(x)); };
  await p.addInitScript(() => { window.YT = { Player: function (id) { document.getElementById(id).outerHTML = '<iframe id=yt width=960 height=540></iframe>'; Object.assign(this, { getCurrentTime: () => 5, getDuration: () => 99, getVideoLoadedFraction: () => 1, playVideo() {}, pauseVideo() {}, getPlayerState: () => 1 }); } }; });
  await p.goto('https://fr.zappette.tv/player.html'); const q = Array.from({ length: 20 }, (_, i) => ({ id: 'video' + (100000 + i), title: 'Vidéo ' + i, length: '14:47' }));
  await p.evaluate(l => __load(l), { queue: q, index: 0, sounds: 'off' }); await p.waitForTimeout(400); await m('lecture');
  await p.evaluate(() => { __key('up'); }); await p.waitForTimeout(500); await m('commandes');
  await p.evaluate(() => { __key('down'); __key('right'); }); await p.waitForTimeout(500); await m('à suivre');
  await p.evaluate(() => { state(1); state(0); }); await p.waitForTimeout(60); await m('vidéo suivante, début'); await p.waitForTimeout(700); await m('vidéo suivante, fin');
  await b.close(); process.exit(bad ? 1 : 0); })().catch(x => { console.log(String(x).slice(0, 300)); process.exit(1); });
