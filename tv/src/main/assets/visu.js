'use strict';
/* Animations de la musique. Un seul canevas en petite définition, agrandi par la TV, 30 images par seconde au plus : c'est ce que sa puce tient sans saccader.
   Le son vient de la TV elle-même (32 bandes et une onde, relues à chaque image). Sans ce son, le mouvement est inventé à partir du titre. */
const BASICS = [['spectre', 'Spectre', 'Rétro'], ['onde', 'Onde', 'Rétro'], ['tunnel', 'Tunnel', 'Formes'], ['soleil', 'Soleil', 'Ciel'], ['nebuleuse', 'Nébuleuse', 'Calme']];
/** Toutes les animations dessinées, rangées par famille : [id, nom, famille]. */
const DRAWN = FAMILIES.flatMap(f => [...BASICS, ...Object.entries(LIBRARY).map(([id, x]) => [id, x.name, x.family])].filter(x => x[2] === f));
const SCENES = [['auto', 'Automatique'], ['disc', 'Platine'], ['clip', 'Clip'], ...DRAWN];
const visu = (() => {
  const HEAD = `precision highp float; varying vec2 u; uniform sampler2D son, avant; uniform float t, grave, aigu, coup, ratio, vie; uniform vec3 a, b, c;
float bande(float x) { return texture2D(son, vec2(x, .17)).r; } float onde(float x) { return texture2D(son, vec2(x, .5)).r * 2. - 1.; } float crete(float x) { return texture2D(son, vec2(x, .83)).r; }
// Comme smoothstep, mais définie aussi quand a dépasse b : les puces ne s'accordent pas sur ce cas.
float pente(float a, float b, float x) { float k = clamp((x - a) / (b - a), 0., 1.); return k * k * (3. - 2. * k); }
vec3 teinte(float x) { x = fract(x) * 3.; return x < 1. ? mix(a, b, x) : x < 2. ? mix(b, c, x - 1.) : mix(c, a, x - 2.); }
float bruit(vec2 p) { vec2 i = floor(p), f = fract(p); f = f * f * (3. - 2. * f); vec2 k = vec2(127.1, 311.7);
  #define H(q) fract(sin(dot(mod(q, 289.), k)) * 4375.85)
  return mix(mix(H(i), H(i + vec2(1, 0)), f.x), mix(H(i + vec2(0, 1)), H(i + vec2(1, 1)), f.x), f.y); }
const vec3 nuit = vec3(.039, .051, .169);
`;
  const SCENE = {
    // Les barres de Winamp : segments, crêtes qui retombent, reflet au sol.
    spectre: `void main() { vec2 p = u; float sol = .30; bool bas = p.y < sol; float y = bas ? (sol - p.y) * 1.9 : (p.y - sol) / .62;
  float n = 32., x = (p.x - .05) / .9 * n, i = floor(x), f = fract(x); vec3 col = nuit + a * .10 * (1. - p.y) + teinte(t * .02) * .10 * grave * (1. - abs(p.x - .5) * 2.);
  if (x > 0. && x < n && f > .12 && f < .88) { float q = (i + .5) / n, v = bande(q), k = crete(q), s = floor(y * 26.); float h = (s + .5) / 26.; float trait = step(.16, fract(y * 26.));
    vec3 feu = h < .55 ? mix(a, b, h / .55) : mix(b, c, (h - .55) / .45); float force = bas ? .26 * (1. - y * 1.3) : 1.;
    if (y >= 0. && y < 1.) { col += feu * .07 * trait * force; if (h < v) col = mix(col, feu * (.86 + .2 * coup), trait * max(force, 0.)); if (!bas && abs(h - k) < .021 && k > .03) col = vec3(1., .95, .87); } }
  gl_FragColor = vec4(col, 1.); }`,
    // L'oscilloscope, avec sa traînée.
    onde: `void main() { vec2 q = (u - .5) * vec2(ratio, 1.); vec2 z = u + (vec2(.5) - u) * .012 + vec2(0., .0015 * sin(t + u.x * 6.)); vec3 col = max(texture2D(avant, z).rgb * .86 - .010, nuit * .55);
  float x = u.x, e = pente(0., .12, x) * pente(1., .88, x), v = onde(x) * .30 * e; float g = .5 + v; float d = abs(u.y - g), d2 = abs(u.y - (.5 - v * .7));
  col += teinte(x * .6 + t * .05) * (pente(.011, .0, d) * 1.05 + .0024 / (d + .014)); col += teinte(x * .6 + .4 + t * .05) * (pente(.007, .0, d2) * .5 + .0012 / (d2 + .012));
  gl_FragColor = vec4(min(col, 1.), 1.); }`,
    // Façon MilkDrop : l'image d'avant s'enfonce en tournant, l'onde dessine un anneau par-dessus.
    tunnel: `void main() { vec2 q = (u - .5) * vec2(ratio, 1.); float r = length(q), g = atan(q.y, q.x); float tour = .018 * sin(t * .23) + .010 * grave, zoom = .972 - .022 * grave - .010 * coup + .012 * sin(g * 3. + t * .6);
  vec2 w = mat2(cos(tour), -sin(tour), sin(tour), cos(tour)) * q * zoom; vec3 col = texture2D(avant, w / vec2(ratio, 1.) + .5).rgb; float lum = dot(col, vec3(.33)); col = mix(vec3(lum), col, 1.03) * .915 - .006;
  float k = abs(g) / 3.14159; float rayon = .15 + .10 * grave + .09 * onde(k * .96 + .02); float d = abs(r - rayon); col += teinte(k * .5 + t * .06 + r) * (pente(.013, 0., d) * .80 + .0011 / (d + .012));
  float s = sin(g * 6. + t * .8) * .5 + .5; col += teinte(t * .09 + .5) * .05 * s * aigu * pente(.10, 0., abs(r - .42)); col += c * .05 * exp(-r * 14.) * grave;
  gl_FragColor = vec4(clamp(col, nuit * .35, vec3(1.)), 1.); }`,
    // Des rayons tout autour de la pochette.
    soleil: `void main() { vec2 q = (u - vec2(.5, .56)) * vec2(ratio, 1.); float r = length(q), g = atan(q.x, q.y); float n = 64., m = abs(g) / 3.14159, i = floor(m * n * .5), v = bande((i + .5) / (n * .5)); float bord = .225 + .012 * grave;
  vec3 col = nuit + teinte(t * .03 + m * .3) * .22 * exp(-max(r - bord, 0.) * 4.5) * (.35 + .65 * grave); float f = abs(fract(m * n * .5) - .5); float large = .5 * r * 6.283 / n;
  float h = bord + .012 + v * .25; if (r > bord + .012 && r < h && f * large * 2. < .34 * large) col = mix(teinte(m * .55 + t * .04), vec3(1., .95, .87), pente(h - .010, h, r) * .55);
  float o = fract(g * 9. / 6.283 + .5), id = floor(g * 9. / 6.283 + .5); float av = fract(t * (.05 + .03 * fract(id * .37)) + fract(id * .71)); float pr = bord + .05 + av * .75; vec2 pt = vec2((o - .5) * r * .698, r - pr); col += teinte(id * .13) * .55 * (1. - av) * pente(.011, .0, length(pt)) * (.4 + aigu);
  col *= pente(bord - .004, bord + .004, r) * .75 + .25; gl_FragColor = vec4(col, 1.); }`,
    // La plus calme : de grands voiles qui respirent avec les basses.
    nebuleuse: `void main() { vec2 q = (u - .5) * vec2(ratio, 1.) * (2.3 - .25 * grave); float s = t * .10; vec2 w = vec2(bruit(q + s), bruit(q * 1.1 - s + 7.)); float n = bruit(q * 1.4 + w * 2.6 + vec2(s, -s * .7)); float m = bruit(q * 3.1 - w * 1.8 + n * 1.5 - s);
  float voile = pente(.28, .95, n * .72 + m * .42 + .16 * grave); vec3 col = mix(nuit, teinte(w.x * .9 + t * .02), voile * (.62 + .30 * grave)); col += teinte(w.y + .5) * .30 * pow(m, 3.) * (.3 + aigu);
  vec2 e = u * vec2(60. * ratio, 60.); vec2 id = floor(e); float h = fract(sin(dot(id, vec2(12.98, 78.23))) * 437.58); if (h > .975) { float d = length(fract(e) - .5); col += vec3(1., .95, .87) * pente(.34, .0, d) * (.25 + .75 * bande(fract(h * 91.))) * .8; }
  gl_FragColor = vec4(min(col, 1.), 1.); }`,
  };
  for (const [id, x] of Object.entries(LIBRARY)) SCENE[id] = x.paint;
  const KEEPS = Object.assign({ onde: 1, tunnel: 1 }, ...Object.entries(LIBRARY).filter(e => e[1].keeps).map(e => ({ [e[0]]: 1 }))); // celles qui repeignent sur l'image d'avant
  const hex = h => [1, 3, 5].map(i => parseInt(h.slice(i, i + 2), 16) / 255);
  const TRIOS = [['#2fd6a3', '#ffd23f', '#ff6b57'], ['#46b9ff', '#ff82c0', '#ffd23f'], ['#ff82c0', '#ff9f43', '#46b9ff'], ['#2fd6a3', '#46b9ff', '#ff82c0'], ['#ff9f43', '#ff6b57', '#ffd23f'], ['#46b9ff', '#2fd6a3', '#ffd23f']];
  const SIZES = [[480, 270], [384, 216], [320, 180]], sizes = {}; // une animation lourde ne fait pas baisser les autres
  let box = null, gl, progs = {}, tex, layers = [], flip = 0, size = 0, mode = '', raf = 0, last = 0, began = 0, want = TRIOS[0].map(hex), trio = TRIOS[0].map(hex), dress = null, fresh = true, sum = 0, sums = 0, seed = 1, slow = [], lost = false;
  const band = new Float32Array(32), peak = new Float32Array(32), wave = new Float32Array(64), data = new Uint8Array(64 * 3 * 4);
  let bass = 0, high = 0, beat = 0, mean = 0, deaf = 0, real = false, still = 0, playing = false, hear = () => '';

  function program(name) {
    if (progs[name]) return progs[name];
    // La puce de la TV a peu de mémoire : quatre animations prêtes suffisent, les autres se refont à la demande.
    const old = Object.keys(progs).filter(n => n !== 'copie' && n !== mode); if (old.length > 3) { gl.deleteProgram(progs[old[0]].p); delete progs[old[0]]; }
    const make = (kind, text) => { const s = gl.createShader(kind); gl.shaderSource(s, text); gl.compileShader(s); if (!gl.getShaderParameter(s, gl.COMPILE_STATUS) && !gl.isContextLost()) throw new Error(gl.getShaderInfoLog(s)); return s; };
    const p = gl.createProgram();
    gl.attachShader(p, make(gl.VERTEX_SHADER, 'attribute vec2 p; varying vec2 u; void main() { u = p * .5 + .5; gl_Position = vec4(p, 0., 1.); }'));
    gl.attachShader(p, make(gl.FRAGMENT_SHADER, name === 'copie' ? 'precision mediump float; varying vec2 u; uniform sampler2D avant; void main() { gl_FragColor = vec4(texture2D(avant, u).rgb, 1.); }' : HEAD + SCENE[name]));
    gl.bindAttribLocation(p, 0, 'p'); gl.linkProgram(p);
    const at = {}; for (const n of ['son', 'avant', 't', 'grave', 'aigu', 'coup', 'ratio', 'vie', 'a', 'b', 'c']) at[n] = gl.getUniformLocation(p, n);
    return progs[name] = { p, at };
  }
  function texture(w, h, pixels) {
    const x = gl.createTexture(); gl.bindTexture(gl.TEXTURE_2D, x);
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, w, h, 0, gl.RGBA, gl.UNSIGNED_BYTE, pixels || null);
    for (const [k, v] of [[gl.TEXTURE_MIN_FILTER, gl.LINEAR], [gl.TEXTURE_MAG_FILTER, gl.LINEAR], [gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE], [gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE]]) gl.texParameteri(gl.TEXTURE_2D, k, v);
    return x;
  }
  function measure() {
    const [w, h] = SIZES[size]; box.width = w; box.height = h;
    for (const l of layers) { gl.deleteFramebuffer(l.f); gl.deleteTexture(l.x); }
    layers = [0, 1].map(() => { const x = texture(w, h), f = gl.createFramebuffer(); gl.bindFramebuffer(gl.FRAMEBUFFER, f); gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, x, 0); gl.clearColor(.02, .03, .09, 1); gl.clear(gl.COLOR_BUFFER_BIT); return { x, f }; });
  }
  function setup() {
    gl = box.getContext('webgl', { alpha: false, antialias: false, depth: false, stencil: false, powerPreference: 'low-power' });
    if (!gl) return false;
    progs = {}; layers = []; lost = false;
    const b = gl.createBuffer(); gl.bindBuffer(gl.ARRAY_BUFFER, b); gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 3, -1, -1, 3]), gl.STATIC_DRAW); gl.enableVertexAttribArray(0); gl.vertexAttribPointer(0, 2, gl.FLOAT, false, 0, 0);
    tex = texture(64, 3, data); measure();
    return true;
  }

  // ---- Le son

  /** Mouvement inventé quand la TV n'entend rien (musique jouée sur un autre appareil, ou accord refusé) : un rythme et des accords propres au titre. */
  function invent(now) {
    const s = now / 1000, bpm = 92 + seed % 38, step = s * bpm / 60, kick = Math.exp(-(step % 1) * 5), snare = Math.exp(-((step + 1) % 2) * 6), lift = .55 + .45 * Math.sin(s * .21 + seed);
    for (let i = 0; i < 32; i++) {
      const x = i / 31, wob = .5 + .5 * Math.sin(s * (1.7 + i * .37) + i * 1.9 + seed) * Math.sin(s * .9 + i * .7);
      const v = playing ? (1 - x * .55) * (.18 + .42 * wob * lift) + kick * .55 * Math.max(0, 1 - x * 4.5) + snare * .32 * Math.exp(-Math.pow((x - .55) * 4, 2)) : 0;
      target[i] = Math.min(1, v);
    }
    for (let i = 0; i < 64; i++) next[i] = playing ? (Math.sin(i * .21 + s * 5.1) * .45 * (1 + kick) + Math.sin(i * .53 - s * 7.7 + seed) * .25 + Math.sin(i * 1.13 + s * 11) * .12) * (.5 + .5 * lift) : 0;
  }
  const target = new Float32Array(32), next = new Float32Array(64);
  function listen(now, dt) {
    const said = playing ? hear() : '';
    if (playing) pulse.feed(said, now);
    let loud = 0;
    if (said.length === 96) for (let i = 0; i < 32; i++) loud = Math.max(loud, said.charCodeAt(i) - 1);
    if (loud > 6) { deaf = 0; real = true; for (let i = 0; i < 32; i++) target[i] = (said.charCodeAt(i) - 1) / 254; for (let i = 0; i < 64; i++) next[i] = (said.charCodeAt(32 + i) - 128) / 127; }
    else { deaf += dt; if (!real || deaf > 2500) { real = false; invent(now); } else { target.fill(0); next.fill(0); } } // un silence dans le morceau n'est pas une TV sourde
    const up = 1 - Math.exp(-dt / 28), down = 1 - Math.exp(-dt / 150);
    let low = 0, top = 0;
    for (let i = 0; i < 32; i++) {
      band[i] += (target[i] - band[i]) * (target[i] > band[i] ? up : down);
      peak[i] = Math.max(band[i], peak[i] - dt / 2300);
      if (i < 6) low += band[i] / 6; else if (i > 18) top += band[i] / 13;
    }
    for (let i = 0; i < 64; i++) wave[i] += (next[i] - wave[i]) * .72;
    // Un coup se marque par un mouvement, jamais par un éclair : rien ne clignote à l'écran.
    mean += (low - mean) * (1 - Math.exp(-dt / 900));
    beat = Math.max(beat - dt / 420, low > mean * 1.22 && low > .22 ? Math.min(1, (low - mean) * 3.4) : 0);
    bass += (low - bass) * (1 - Math.exp(-dt / 90)); high += (top - high) * (1 - Math.exp(-dt / 110));
    for (let i = 0; i < 64; i++) {
      const k = i / 63 * 31, j = Math.floor(k), f = k - j, z = mode === 'spectre' || mode === 'soleil' ? [Math.min(31, i >> 1), 0] : [j, f], m = Math.min(31, z[0] + 1);
      const put = (row, v) => { const o = (row * 64 + i) * 4; data[o] = data[o + 1] = data[o + 2] = Math.max(0, Math.min(255, v * 255)); data[o + 3] = 255; };
      put(0, band[z[0]] * (1 - z[1]) + band[m] * z[1]); put(1, wave[i] * .5 + .5); put(2, peak[z[0]] * (1 - z[1]) + peak[m] * z[1]);
    }
  }

  // ---- Une image

  function paint(now) {
    const p = program(mode), keeps = KEEPS[mode], to = layers[flip ^ 1], from = layers[flip];
    gl.activeTexture(gl.TEXTURE0); gl.bindTexture(gl.TEXTURE_2D, tex); gl.texSubImage2D(gl.TEXTURE_2D, 0, 0, 0, 64, 3, gl.RGBA, gl.UNSIGNED_BYTE, data);
    gl.activeTexture(gl.TEXTURE1); gl.bindTexture(gl.TEXTURE_2D, from.x);
    gl.bindFramebuffer(gl.FRAMEBUFFER, keeps ? to.f : null); gl.viewport(0, 0, box.width, box.height);
    gl.useProgram(p.p); gl.uniform1i(p.at.son, 0); gl.uniform1i(p.at.avant, 1);
    gl.uniform1f(p.at.t, (now - began) / 1000 % 3600 + seed % 50); gl.uniform1f(p.at.grave, bass); gl.uniform1f(p.at.aigu, high); gl.uniform1f(p.at.coup, beat); gl.uniform1f(p.at.ratio, 16 / 9);
    gl.uniform3fv(p.at.a, trio[0]); gl.uniform3fv(p.at.b, trio[1]); gl.uniform3fv(p.at.c, trio[2]);
    gl.drawArrays(gl.TRIANGLES, 0, 3);
    if (!keeps) return;
    const q = program('copie'); gl.bindFramebuffer(gl.FRAMEBUFFER, null); gl.bindTexture(gl.TEXTURE_2D, to.x); gl.useProgram(q.p); gl.uniform1i(q.at.avant, 1); gl.drawArrays(gl.TRIANGLES, 0, 3); flip ^= 1;
  }
  function frame(now) {
    raf = 0;
    if (!mode || lost || document.hidden) return;
    const dt = now - last;
    if (dt < 30) { raf = requestAnimationFrame(frame); return; } // la TV affiche 60 images par seconde : une sur deux
    last = now;
    listen(now, Math.min(dt, 120));
    // D'un titre à l'autre, les couleurs glissent.
    const k = fresh ? 1 : 1 - Math.exp(-dt / 450); fresh = false;
    for (let i = 0; i < 3; i++) for (let j = 0; j < 3; j++) trio[i][j] += (want[i][j] - trio[i][j]) * k;
    sum += bass; sums++;
    paint(now);
    visu.count++;
    // En pause, tout retombe puis plus rien ne se dessine.
    still = playing ? 0 : still + dt;
    slow.push(dt); if (slow.length > 60) { const s = slow.slice(10).sort((x, y) => x - y)[38]; visu.pace = Math.round(s); slow = []; if (s > 46 && size < SIZES.length - 1) { sizes[mode] = ++size; measure(); } }
    if (still < 2600) raf = requestAnimationFrame(frame);
  }
  const wake = () => { if (mode && !raf) { last = performance.now() - 33; slow = []; raf = requestAnimationFrame(frame); } };
  // Zappette quittée, l'animation rend sa place dans la puce ; elle repart à neuf au retour.
  let napping = null, nap = 0;
  document.addEventListener('visibilitychange', () => {
    clearTimeout(nap);
    if (document.hidden) { nap = setTimeout(() => { if (!mode || !document.hidden) return; napping = { name: mode, ears: hear, dress }; const n = napping; visu.stop(); napping = n; }, 12000); return; }
    if (napping && !mode) { const n = napping; napping = null; if (visu.start(n.name, n.ears)) dress = n.dress; }
    wake();
  });
  return {
    count: 0, pace: 0, names: Object.keys(SCENE),
    get on() { return !!mode; },
    get real() { return real; }, get size() { return SIZES[size].join('x'); },
    /** [ears] rend le son du moment, ou une chaîne vide. Rend faux si cette TV ne sait pas dessiner. */
    start(name, ears) {
      if (!SCENE[name]) return false;
      hear = ears; real = false; deaf = 0;
      if (!box) {
        box = document.createElement('canvas'); box.id = 'visu'; document.querySelector('#sky').after(box);
        // Une animation qu'on vient de quitter annonce sa fin en retard : seul le canevas en service compte.
        const mine = box;
        mine.addEventListener('webglcontextlost', e => {
          if (mine !== box) return;
          e.preventDefault(); lost = true;
          setTimeout(() => { if (mine === box && lost) { const name = mode; this.stop(); this.start(name, ears); } }, 2500); // la puce ne l'a pas rendu : on repart à neuf
        });
        mine.addEventListener('webglcontextrestored', () => { if (mine === box && setup()) wake(); });
        began = performance.now();
      }
      try { if (!gl && !setup()) throw new Error('webgl'); program(name); const fit = sizes[name] || 0, other = fit !== size; size = fit; slow = []; if (KEEPS[name]) program('copie'); if (KEEPS[name] || other) measure(); } catch (e) { this.stop(); return false; }
      mode = name; wake();
      return true;
    },
    /** [colours] : trois couleurs tirées de la pochette ; null tant qu'elle arrive ; absent pour les couleurs de l'animation. */
    track(title, on, colours) {
      let n = 7; for (const x of title) n = (n * 31 + x.charCodeAt(0)) % 9973;
      seed = n; dress = colours === undefined ? null : colours || dress;
      if (colours !== null || !dress) want = (dress || (mode === 'spectre' ? TRIOS[0] : TRIOS[n % TRIOS.length])).map(hex);
      playing = on; if (on) still = 0; wake();
    },
    /** Passe à une autre animation dans le même canevas : l'image s'efface, puis revient. */
    swap(name, done) {
      const mine = box; if (!mine) return;
      mine.style.transition = 'opacity .4s'; mine.style.opacity = 0;
      setTimeout(() => { if (mine !== box) return; if (!this.start(name, hear)) return; done(); mine.style.opacity = 1; }, 420);
    },
    /** Couleurs du moment et force moyenne des basses depuis la dernière question, pour la lampe. */
    mood() { const force = sums ? sum / sums : 0; sum = sums = 0; return { colours: want.map(c => [...c]), force }; },
    stop() { napping = null; mode = ''; fresh = true; dress = null; cancelAnimationFrame(raf); raf = 0; if (box) { box.remove(); box = null; if (gl) { const x = gl.getExtension('WEBGL_lose_context'); if (x) x.loseContext(); } gl = null; progs = {}; layers = []; } },
  };
})();

/** Trois couleurs vives tirées d'une pochette, distinctes et assez claires pour ressortir sur la nuit. Rend null si l'image ne se lit pas. */
async function coverTrio(src) {
  const pic = new Image(); pic.src = src;
  try { await pic.decode(); } catch (e) { return null; }
  const c = document.createElement('canvas'); c.width = c.height = 28;
  const x = c.getContext('2d', { willReadFrequently: true }); x.drawImage(pic, 0, 0, 28, 28);
  let px; try { px = x.getImageData(0, 0, 28, 28).data; } catch (e) { return null; }
  const bins = Array.from({ length: 24 }, () => [0, 0, 0]); let grey = 0;
  for (let i = 0; i < px.length; i += 4) {
    const [h, s, v] = toHsv(px[i] / 255, px[i + 1] / 255, px[i + 2] / 255), w = s * s * v;
    if (s < .16 || v < .12) { grey++; continue; }
    const b = bins[Math.floor(h / 15) % 24]; b[0] += w; b[1] += w * (h % 15); b[2] += w * s;
  }
  const near = (a, b) => { const d = Math.abs(a - b); return Math.min(d, 360 - d); };
  const all = bins.map((b, i) => ({ w: b[0], h: i * 15 + (b[0] ? b[1] / b[0] : 0), s: b[0] ? b[2] / b[0] : 0 })).filter(b => b.w > .6).sort((a, b) => b.w - a.w);
  // Une pochette en noir et blanc garde son caractère : ivoire, acier, et un peu de bleu nuit.
  if (!all.length || grey > px.length / 4 * .97) return ['#fff3df', '#8f9bd8', '#c9d2ff'];
  const picks = [all[0]];
  for (const b of all) if (picks.length < 3 && b.w > all[0].w * .05 && picks.every(p => near(p.h, b.h) >= 32)) picks.push(b);
  const lead = picks[0].h;
  while (picks.length < 3) picks.push({ h: (lead + (picks.length === 1 ? 34 : 326)) % 360, s: picks[0].s });
  return picks.map((p, i) => fromHsv(p.h, Math.max(.45, Math.min(.86, p.s * 1.15)), [.96, 1, .92][i]));
}
function toHsv(r, g, b) { const v = Math.max(r, g, b), d = v - Math.min(r, g, b); const h = !d ? 0 : v === r ? ((g - b) / d + 6) % 6 : v === g ? (b - r) / d + 2 : (r - g) / d + 4; return [h * 60, v ? d / v : 0, v]; }
function fromHsv(h, s, v) { const f = n => { const k = (n + h / 60) % 6; return Math.round((v - v * s * Math.max(0, Math.min(k, 4 - k, 1))) * 255).toString(16).padStart(2, '0'); }; return '#' + f(5) + f(3) + f(1); }
