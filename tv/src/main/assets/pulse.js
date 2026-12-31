/* Le tempo de la musique, tiré du son que joue la TV : de quoi changer les lampes sur le temps, et non au hasard.
   Rien n'est gardé au-delà de huit secondes, et rien ne sort de la TV. */
const pulse = (() => {
  const BIN = 1000 / 30, SIZE = 240; // huit secondes d'attaques, une case par image
  let env = new Float32Array(SIZE), last = -1, before = null, timer = 0, hear = null, fed = 0, loudAt = -1e9, period = 0, beat = 0, sure = 0, thought = 0, slow = 0, quick = 0, heardFor = 0;
  const forget = () => { env.fill(0); last = -1; before = null; period = beat = sure = 0; slow = quick = heardFor = 0; };
  /** [said] : 32 bandes puis l'onde, comme les animations les reçoivent. */
  function feed(said, now) {
    fed = now;
    let loud = 0; if (said.length === 96) for (let i = 0; i < 32; i++) loud = Math.max(loud, said.charCodeAt(i) - 1);
    if (loud <= 6) { if (now - loudAt > 2500 && last >= 0) forget(); return; }
    loudAt = now;
    const bin = Math.floor(now / BIN), band = []; let rise = 0, level = 0;
    for (let i = 0; i < 32; i++) { band[i] = (said.charCodeAt(i) - 1) / 254; level += band[i] / 32; }
    if (before) for (let i = 0; i < 20; i++) rise += Math.max(0, band[i] - before[i]) * (i < 8 ? 1.6 : .7); // les basses portent le temps
    before = band;
    if (last < 0) last = bin - 1;
    if (bin - last > SIZE) { env.fill(0); last = bin - 1; }
    for (let b = last + 1; b <= bin; b++) { env[b % SIZE] = 0; heardFor++; }
    env[bin % SIZE] = Math.max(env[bin % SIZE], rise); last = bin;
    slow += (level - slow) * (slow ? .0025 : 1); quick += (level - quick) * (quick ? .03 : 1);
    if (heardFor > 120 && now - thought > 900) { thought = now; think(); }
  }
  /** Cherche l'écart entre deux temps, puis où ils tombent. */
  function think() {
    const n = Math.min(SIZE, heardFor), e = new Float32Array(n); let mean = 0;
    for (let i = 0; i < n; i++) mean += e[i] = Math.min(6, env[(last - n + 1 + i) % SIZE]);
    mean /= n; if (mean < .004) { sure = 0; return; }
    let power = 0; const d = e.map(v => v - mean); for (const v of d) power += v * v; power /= n;
    const same = lag => { let s = 0, k = 0; const a = Math.floor(lag), f = lag - a; for (let i = 0; i + a + 1 < n; i++) { s += d[i] * (d[i + a] * (1 - f) + d[i + a + 1] * f); k++; } return k ? s / k / power : 0; };
    let best = 0, lag = 0;
    for (let l = 60000 / 180 / BIN; l <= 60000 / 66 / BIN; l += .1) {
      const taste = Math.exp(-.5 * (Math.log2(60000 / (l * BIN) / 118) / .75) ** 2), v = (same(l) + .6 * same(2 * l) + .4 * same(4 * l)) * taste; // entre un temps et son double, celui qu'on tape du pied
      if (v > best) { best = v; lag = l; }
    }
    // Des temps plus lointains donnent l'écart plus finement : une petite erreur finirait par décaler les lampes.
    const far = Math.max(1, Math.floor(n * .7 / lag)); let fine = -9, exact = lag;
    for (let l = lag * .97; l <= lag * 1.03; l += lag * .002) { let v = 0; for (let k = 1; k <= far; k++) v += same(k * l); if (v > fine) { fine = v; exact = l; } }
    lag = exact;
    const found = lag * BIN;
    if (best < .32) { sure = Math.min(sure, 2) - 1; if (sure <= 0) { sure = 0; period = 0; } return; }
    // Le temps tombe là où les attaques s'additionnent.
    const steps = 48; let top = -1, shift = 0;
    for (let s = 0; s < steps; s++) { let v = 0; const from = s / steps * lag; for (let x = n - 1 - from; x >= 1; x -= lag) { const a = Math.floor(x), f = x - a; v += (e[a] || 0) * (1 - f) + (e[a + 1] || 0) * f + .4 * (e[a - 1] || 0); } if (v > top) { top = v; shift = from; } }
    const at = (last - shift + .5) * BIN;
    const close = period && Math.abs(found - period) / period < .05;
    period = close ? period + (found - period) * .4 : found; sure = close ? Math.min(4, sure + 1) : 1; beat = at;
  }
  return {
    feed, forget,
    /** Écoute tant que les lampes en ont besoin. Quand une animation lit déjà le son, elle le partage. */
    start(ears) { hear = ears; if (!timer) timer = setInterval(() => { const now = performance.now(); if (now - fed > 90) feed(hear() || '', now); }, 33); },
    stop() { clearInterval(timer); timer = 0; forget(); },
    /** Écart entre deux temps en millisecondes, ou 0 tant que le rythme n'est pas sûr. */
    get period() { return sure >= 2 && performance.now() - loudAt < 2500 ? period : 0; },
    /** Premier temps à venir après [when]. */
    next(when) { return beat + Math.ceil((when - beat) / period) * period; },
    /** Force du passage par rapport au reste du morceau : autour de 0,5, plus haut sur un refrain. */
    get lift() { return slow ? Math.max(0, Math.min(1, .5 + (quick / slow - 1) * 1.6)) : .5; },
  };
})();
