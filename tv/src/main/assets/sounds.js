'use strict';
// Sons de l'interface, fabriqués par la page : aucun fichier, aucun délai. Très courts et graves, pour rester agréables toute une soirée.

const sounds = (() => {
  let ctx = null, out = null, volume = .5, last = 0;
  function open() {
    if (ctx) { if (ctx.state === 'suspended') ctx.resume().catch(() => {}); return true; }
    try {
      ctx = new (window.AudioContext || window.webkitAudioContext)({ latencyHint: 'interactive' });
      out = ctx.createGain(); out.gain.value = volume;
      const soft = ctx.createBiquadFilter(); soft.type = 'lowpass'; soft.frequency.value = 5200;
      out.connect(soft); soft.connect(ctx.destination);
      return true;
    } catch (e) { return false; }
  }
  /** Une note qui s'éteint : [f] sa hauteur, [at] son départ, [long] sa durée. */
  function note(f, at, long, level, type = 'sine', slide = 0) {
    const t = ctx.currentTime + at, o = ctx.createOscillator(), g = ctx.createGain();
    o.type = type; o.frequency.setValueAtTime(f, t);
    if (slide) o.frequency.exponentialRampToValueAtTime(f * slide, t + long);
    g.gain.setValueAtTime(.0001, t); g.gain.exponentialRampToValueAtTime(level, t + .006); g.gain.exponentialRampToValueAtTime(.0001, t + long);
    o.connect(g); g.connect(out); o.start(t); o.stop(t + long + .02);
  }
  const bell = (f, at, long, level) => { note(f, at, long, level); note(f * 2, at, long * .6, level * .28); note(f * 3.01, at, long * .3, level * .1); };
  const play = {
    move: () => note(520, 0, .045, .07, 'triangle', .8),
    edge: () => note(150, 0, .07, .1, 'sine', .7),
    ok: () => { note(440, 0, .07, .11, 'triangle'); note(660, .045, .1, .1, 'triangle'); },
    back: () => { note(560, 0, .07, .09, 'triangle'); note(390, .045, .1, .08, 'triangle'); },
    open: () => note(300, 0, .16, .07, 'sine', 1.7),
    done: () => { bell(659, 0, .3, .1); bell(988, .09, .45, .1); },
    error: () => { note(220, 0, .12, .12, 'triangle'); note(175, .11, .2, .12, 'triangle'); },
    remind: () => { bell(784, 0, .7, .16); bell(988, .16, .7, .14); bell(1319, .32, 1.1, .14); },
    /** Une note par touche de couleur du logo, puis l'accord. */
    intro: () => { note(98, 0, 1.1, .16, 'sine', 1.5); [392, 494, 587, 784].forEach((f, i) => bell(f, .72 + i * .11, .6, .13)); [196, 392, 587, 988].forEach(f => bell(f, 1.24, 1.9, .1)); },
  };
  return {
    /** [level] : off, soft ou loud. */
    level(level) { volume = { off: 0, soft: .5, loud: 1 }[level] ?? .5; if (out) out.gain.value = volume; },
    play(name) {
      const t = performance.now();
      // En gardant une flèche enfoncée, un son sur deux suffit.
      if (!volume || document.hidden || (name === 'move' && t - last < 70)) return;
      last = t;
      if (open()) play[name]();
    },
    sleep() { if (ctx && ctx.state === 'running') ctx.suspend().catch(() => {}); },
  };
})();
