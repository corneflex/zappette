'use strict';
/* Interfaces composées par l'IA, à la norme A2UI 1.0 de Google (https://a2ui.org).
 * L'IA envoie une description en JSON ; ce fichier la dessine avec les composants ci-dessous et rien d'autre.
 * Aucun code, HTML ou style venu de l'IA n'est exécuté, et rien n'agit sans un appui de la personne. */

const GX_BASIC = 'https://a2ui.org/specification/v1_0/catalogs/basic/catalog.json';
const GX_OWN = 'urn:zappette:a2ui:v1';
const GX_DEPTH = 50, GX_NODES = 500;
const surfaces = new Map(); // surfaceId : { id, catalog, parts, model, send, el, watchers }
let gxTrouble = ''; // erreur à signaler à l'IA avec la prochaine question

class GxError extends Error { constructor(code, message, path = '') { super(message); this.code = code; this.path = path; } }
const own = (o, k) => o !== null && typeof o === 'object' && Object.prototype.hasOwnProperty.call(o, k);

// ---- Données : pointeurs JSON, lus et écrits dans le modèle de la surface

const pointer = path => path.split('/').slice(1).map(k => k.replace(/~1/g, '/').replace(/~0/g, '~'));
const absolute = (path, base) => (path.startsWith('/') ? path : path ? base + '/' + path : base);
function readModel(model, path) {
  if (!path || path === '/') return model;
  let at = model;
  for (const k of pointer(path)) { if (!own(at, k)) return undefined; at = at[k]; }
  return at;
}
function writeModel(s, path, value) {
  if (!path || path === '/') { s.model = value === null ? {} : value; return; }
  const keys = pointer(path);
  if (keys.some(k => ['__proto__', 'constructor', 'prototype'].includes(k)) || keys.length > GX_DEPTH) throw new GxError('DATA_ERROR', 'Chemin refusé : ' + path);
  if (s.model === null || typeof s.model !== 'object') s.model = {};
  let at = s.model;
  keys.slice(0, -1).forEach((k, i) => {
    if (!own(at, k) || at[k] === null || typeof at[k] !== 'object') at[k] = /^\d+$/.test(keys[i + 1]) ? [] : {};
    at = at[k];
  });
  const last = keys[keys.length - 1];
  if (Array.isArray(at) && (!/^\d+$/.test(last) || +last > at.length)) throw new GxError('DATA_ERROR', 'Rang refusé : ' + path);
  if (value !== null) at[last] = value;
  else if (Array.isArray(at)) at.splice(+last, 1);
  else delete at[last];
}

// ---- Valeurs : littérales, liées au modèle ou calculées

const words = v => (v === null || v === undefined ? '' : typeof v === 'object' ? JSON.stringify(v) : String(v));
const truth = v => (typeof v === 'boolean' ? v : own(v, 'valid') ? v.valid === true : typeof v === 'string' ? v.toLowerCase() === 'true' : typeof v === 'number' && v !== 0);
const number = v => { const n = typeof v === 'string' && !v.trim() ? NaN : Number(v); return typeof v === 'object' ? NaN : n; };
const digits = (v, a, more) => {
  const n = number(v);
  if (Number.isNaN(n)) return '';
  const d = a.decimals === undefined ? undefined : Math.min(20, Math.max(0, Math.round(number(a.decimals)) || 0));
  return new Intl.NumberFormat('fr-FR', { useGrouping: a.grouping === undefined || truth(a.grouping), ...(d !== undefined && { minimumFractionDigits: d, maximumFractionDigits: d }), ...more }).format(n);
};
/** Une expression qui peut boucler presque sans fin figerait l'appli : au moindre doute, elle est refusée. */
function safeRegex(pattern) {
  if (pattern.length > 256 || /\\[1-9k]|\(\?<|\\p/i.test(pattern)) throw new GxError('EXPRESSION_ERROR', 'Expression régulière refusée.');
  const bare = pattern.replace(/\\./g, 'x').replace(/\[[^\]]*\]/g, 'x');
  if (/\([^()]*[*+{|][^()]*\)[*+{]/.test(bare) || /\)[*+{][^)]*\)[*+{]/.test(bare) || (bare.match(/[*+]|\{\d+,\}/g) || []).length > 4) throw new GxError('EXPRESSION_ERROR', 'Expression régulière trop coûteuse.');
  return new RegExp(pattern, 'u');
}
function dated(value, format) {
  const d = new Date(typeof value === 'string' && /^\d{4}-\d\d-\d\d$/.test(value) ? value + 'T00:00' : typeof value === 'string' && /^\d\d:\d\d/.test(value) ? '1970-01-01T' + value : value);
  if (Number.isNaN(d.getTime())) return '';
  const say = o => d.toLocaleDateString('fr-FR', o);
  const two = n => String(n).padStart(2, '0');
  const parts = { yyyy: d.getFullYear(), yy: two(d.getFullYear() % 100), MMMM: say({ month: 'long' }), MMM: say({ month: 'short' }), MM: two(d.getMonth() + 1), M: d.getMonth() + 1, dd: two(d.getDate()), d: d.getDate(),
    EEEE: say({ weekday: 'long' }), E: say({ weekday: 'short' }), HH: two(d.getHours()), H: d.getHours(), hh: two(d.getHours() % 12 || 12), h: d.getHours() % 12 || 12, mm: two(d.getMinutes()), ss: two(d.getSeconds()), a: d.getHours() < 12 ? 'AM' : 'PM' };
  return format.replace(/'([^']*)'|yyyy|yy|MMMM|MMM|MM|M|dd|d|EEEE|E{1,3}|HH|H|hh|h|mm|ss|a/g, (m, quoted) => (quoted !== undefined ? quoted || "'" : parts[m] ?? parts.E));
}
const verdict = (valid, code, message) => (valid ? { valid } : { valid, code, message });
/** Fonctions de calcul, sans effet : celles qui agissent sont dans GX_ACTS, à part. */
const GX_CALLS = {
  required: a => verdict(!(a.value === null || a.value === undefined || a.value === '' || Array.isArray(a.value) && !a.value.length), 'REQUIRED', 'À remplir.'),
  regex: a => { const re = safeRegex(words(a.pattern)); const text = words(a.value); return verdict(text.length <= 1000 && re.test(text), 'PATTERN', 'Format incorrect.'); },
  length: a => { const n = Array.isArray(a.value) ? a.value.length : [...words(a.value)].length; return verdict((a.min === undefined || n >= a.min) && (a.max === undefined || n <= a.max), 'LENGTH', 'Longueur incorrecte.'); },
  numeric: a => { const n = number(a.value); return verdict(!Number.isNaN(n) && (a.min === undefined || n >= a.min) && (a.max === undefined || n <= a.max), 'OUT_OF_RANGE', 'Valeur hors limites.'); },
  email: a => verdict(/^[^\s@]{1,64}@[^\s@]{1,200}\.[^\s@.]{2,}$/.test(words(a.value).slice(0, 300)), 'EMAIL', 'Adresse incorrecte.'),
  formatString: (a, ctx) => template(words(a.value), ctx),
  formatNumber: a => digits(a.value, a),
  formatCurrency: a => { try { return digits(a.value, a, { style: 'currency', currency: words(a.currency) }); } catch { return words(a.value) + ' ' + words(a.currency); } },
  formatDate: a => dated(a.value, words(a.format)),
  pluralize: a => { const n = number(a.value) || 0; return words({ 0: a.zero, 1: a.one, 2: a.two }[n] ?? a[new Intl.PluralRules('fr').select(n)] ?? a.other); },
  and: a => (a.values || []).every(truth),
  or: a => (a.values || []).some(truth),
  not: a => !truth(a.value),
};
function compute(name, args, ctx) {
  if (name === '@index') {
    if (ctx.index === undefined) throw new GxError('EXPRESSION_ERROR', '@index n’existe que dans un modèle répété.');
    return ctx.index + (Number(args.offset) || 0);
  }
  if (!own(GX_CALLS, name)) throw new GxError(own(GX_ACTS, name) ? 'EXPRESSION_ERROR' : 'CATALOG_ERROR', own(GX_ACTS, name) ? name + ' demande un appui sur un bouton.' : 'Fonction inconnue : ' + name);
  return GX_CALLS[name](args, ctx);
}
function value(v, ctx, depth = 0) {
  if (depth > 100) throw new GxError('RECURSION_LIMIT_EXCEEDED', 'Expression trop imbriquée.');
  if (v === null || typeof v !== 'object') return v;
  if (Array.isArray(v)) return v.map(x => value(x, ctx, depth + 1));
  if (own(v, '@path')) return readModel(ctx.s.model, absolute(words(v['@path']), ctx.base));
  if (own(v, '@call')) return compute(words(v['@call']), value(v.args || {}, ctx, depth + 1), ctx);
  return Object.fromEntries(Object.entries(v).map(([k, x]) => [k, value(x, ctx, depth + 1)]));
}
/** « Bonjour ${/prenom}, il est ${formatDate(value:${/h}, format:'HH:mm')} » */
function template(text, ctx) {
  let i = 0;
  const bad = () => { throw new GxError('EXPRESSION_ERROR', 'Expression mal écrite : ' + text.slice(0, 80)); };
  const space = () => { while (/\s/.test(text[i] || '')) i++; };
  const expression = depth => {
    if (depth > 30) bad();
    space();
    if (text.startsWith('${', i)) { i += 2; const v = expression(depth + 1); space(); if (text[i++] !== '}') bad(); return v; }
    const quote = text[i];
    if (quote === "'" || quote === '"') {
      let out = '';
      for (i++; text[i] !== quote; i++) { if (i >= text.length) bad(); if (text[i] === '\\') i++; out += text[i]; }
      i++;
      return out;
    }
    const call = /^(@?[\p{L}_][\p{L}\p{N}_]*)\s*\(/u.exec(text.slice(i, i + 120));
    if (call) {
      i += call[0].length;
      const args = {};
      for (space(); text[i] !== ')'; space()) {
        const name = /^\s*([\p{L}_][\p{L}\p{N}_]*)\s*:/u.exec(text.slice(i, i + 120));
        if (!name) bad();
        i += name[0].length;
        args[name[1]] = expression(depth + 1);
        space();
        if (text[i] === ',') i++;
        else if (text[i] !== ')') bad();
      }
      i++;
      return compute(call[1], args, ctx);
    }
    const from = i;
    while (i < text.length && !/[,(){}\s]/.test(text[i])) i++;
    const word = text.slice(from, i);
    if (!word) bad();
    if (/^-?\d+(\.\d+)?$/.test(word)) return +word;
    if (['true', 'false', 'null'].includes(word)) return JSON.parse(word);
    return readModel(ctx.s.model, absolute(word, ctx.base));
  };
  let out = '';
  while (i < text.length) {
    if (text.startsWith('\\${', i)) { out += '${'; i += 3; continue; }
    if (!text.startsWith('${', i)) { out += text[i++]; continue; }
    out += words(expression(0));
  }
  return out;
}

// ---- Dessin

/** Une erreur dans un composant n'efface que lui. */
function report(s, e, path) {
  if (!s.error) s.error = { version: '1.0', error: { code: e.code || 'VALIDATION_FAILED', surfaceId: s.id, path: e.path || path || '/', message: String(e.message).slice(0, 160) } };
}
/** Refait [draw] à chaque changement des données. */
function live(ctx, draw) {
  const run = () => { try { draw(); } catch (e) { if (!(e instanceof GxError)) console.warn(e); report(ctx.s, e, ctx.path); } };
  ctx.watch.push(run);
  run();
}
function changed(s) {
  const visit = watch => { for (const w of [...watch]) if (typeof w === 'function') w(); else visit(w); };
  visit(s.watch);
}
const text = (v, ctx) => words(value(v, ctx));
function part(id, ctx, depth) {
  const { s } = ctx;
  const p = s.parts.get(id);
  // Un composant peut arriver dans un message suivant : sa place reste vide en attendant.
  if (!p) { report(s, new GxError('VALIDATION_FAILED', 'Composant absent : ' + id)); return h('span', { hidden: true }); }
  if (depth > GX_DEPTH || ++s.count > GX_NODES) { report(s, new GxError('RECURSION_LIMIT_EXCEEDED', 'Interface trop profonde ou trop longue.')); return h('span', { hidden: true }); }
  const inner = { ...ctx, path: '/components/' + id, id, p, child: (key, more) => part(key, { ...ctx, ...more }, depth + 1) };
  let el;
  try {
    const catalog = p['@catalogId'] || s.catalog;
    if (![GX_BASIC, GX_OWN].includes(catalog)) throw new GxError('CATALOG_NOT_FOUND', 'Catalogue inconnu : ' + catalog);
    if (!own(GX_PARTS, p.component)) throw new GxError('VALIDATION_FAILED', 'Composant inconnu : ' + p.component);
    el = GX_PARTS[p.component](p, inner);
  } catch (e) {
    report(s, e, inner.path);
    return h('span', { hidden: true });
  }
  if (typeof p.weight === 'number' && p.weight > 0) el.style.flex = p.weight + ' 1 0';
  const a11y = p['@accessibility'];
  if (a11y && a11y.label) live(inner, () => el.setAttribute('aria-label', text(a11y.label, inner)));
  return el;
}
/** Enfants fixes, ou un modèle répété pour chaque élément d'une liste. */
function fill(box, children, ctx) {
  if (Array.isArray(children)) return box.append(...children.map(id => ctx.child(words(id))));
  if (!own(children, 'componentId')) throw new GxError('VALIDATION_FAILED', 'children manque.', ctx.path + '/children');
  const base = absolute(words(children.path), ctx.base);
  const inside = [];
  ctx.watch.push(inside);
  let shown = -1;
  const draw = () => {
    const list = readModel(ctx.s.model, base);
    const n = Array.isArray(list) ? Math.min(list.length, 100) : 0;
    if (n === shown) return;
    shown = n;
    inside.length = 0;
    box.replaceChildren(...Array.from({ length: n }, (_, i) => ctx.child(children.componentId, { base: base + '/' + i, index: i, watch: inside })));
  };
  ctx.watch.push(draw);
  draw();
}
const bound = v => (own(v, '@path') ? v['@path'] : null);
/** Lit et écrit la valeur d'un champ. Sans liaison, elle ne vit que dans le champ. */
function field(ctx, v, draw) {
  const path = bound(v);
  live(ctx, () => draw(value(v, ctx)));
  return next => { if (path === null) return draw(next); writeModel(ctx.s, absolute(path, ctx.base), next); changed(ctx.s); };
}
function checks(ctx) {
  for (const c of Array.isArray(ctx.p['@checks']) ? ctx.p['@checks'] : []) {
    let r = value(c.condition, ctx);
    if (!own(r, 'valid')) r = { valid: truth(r) };
    if (!r.valid && (r.severity || 'error') === 'error') return words(own(c.condition, '@path') ? r.message || c.message : c.message || r.message) || 'À corriger.';
  }
  return '';
}
/** Le reproche n'apparaît qu'une fois le champ touché : personne n'aime être grondé d'avance. */
function checked(ctx, el) {
  if (!ctx.p['@checks']) return el;
  const note = h('small', { class: 'gxBad', role: 'alert' });
  let touched = false;
  const draw = () => { const wrong = checks(ctx); note.textContent = touched ? wrong : ''; };
  for (const type of ['change', 'focusout']) el.addEventListener(type, () => { touched = true; live({ ...ctx, watch: [] }, draw); });
  el.append(note);
  live(ctx, draw);
  return el;
}

/** Markdown simple, sans HTML ni lien : titres, listes, gras, italique. */
function rich(source) {
  const inline = line => line.replace(/\[([^\]\n]+)\]\([^)\s]*\)/g, '$1').split(/(\*\*[^*\n]+\*\*|\*[^*\n]+\*|`[^`\n]+`)/).filter(Boolean).map(bit => (/^\*\*.+\*\*$/.test(bit) ? h('b', {}, bit.slice(2, -2)) : /^\*.+\*$/.test(bit) ? h('em', {}, bit.slice(1, -1)) : /^`.+`$/.test(bit) ? bit.slice(1, -1) : bit));
  return source.split('\n').filter(l => l.trim()).map(line => {
    const title = /^(#{1,6})\s+(.*)/.exec(line);
    if (title) return h('span', { class: title[1].length < 3 ? 'gxTitle' : 'gxSub' }, ...inline(title[2]));
    const point = /^\s*[-*•]\s+(.*)/.exec(line);
    return h('span', { class: point ? 'gxPoint' : '' }, ...inline(point ? point[1] : line));
  });
}
/** Les adresses viennent de l'IA : seulement des banques d'images connues, pour qu'aucune image ne serve à faire fuiter des données. */
const GX_IMAGES = /^https:\/\/(upload\.wikimedia\.org|image\.tmdb\.org|i\.ytimg\.com|img\d*\.oqee\.net|focus\.telerama\.fr)\/[^\s\\]+$/;
const gxWeb = url => (/^https:\/\/[a-z0-9.-]+(:\d+)?(\/[^\s\\]*)?$/i.test(url) ? url : '');
const gxTube = url => (/^https:\/\/(?:(?:www\.|m\.)?youtube\.com\/(?:watch\?v=|embed\/|shorts\/)|youtu\.be\/)([\w-]{11})(?![\w-])/.exec(url) || [])[1];
const face = (p, src) => h('i', {}, src && h('img', { src, alt: '', loading: 'lazy', referrerPolicy: 'no-referrer', onerror: e => e.currentTarget.replaceWith(initials(p.name)) }), !src && initials(p.name));
const initials = name => name.split(/\s+/).map(w => w[0]).slice(0, 2).join('');
/** Contenu que le téléphone va chercher lui-même. */
function fetched(ctx, props, ask, draw, shape = '') {
  const box = h('div', { class: 'gxFetched' });
  let asked = '';
  live(ctx, () => {
    const want = JSON.stringify(props());
    if (want === asked) return;
    asked = want;
    // Le contenu arrive après coup : si l'on était en bas de la conversation, on y reste.
    const settle = el => { const chat = box.closest('#chat'), low = chat && chat.scrollHeight - chat.scrollTop - chat.clientHeight < 60; box.replaceChildren(el); if (!still()) el.animate([{ opacity: 0 }, { opacity: 1 }], 300); if (low) chat.scrollTop = chat.scrollHeight; };
    // L'attente a la forme de ce qui arrive : rien ne saute quand les images la remplacent.
    box.replaceChildren(shape ? h('div', { class: 'gxHold gxWait ' + shape }, h('i'), h('i'), h('i')) : h('div', { class: 'cards cast gxWait' }, ...[1, 2, 3, 4].map(() => h('div', {}, h('i')))));
    Promise.resolve().then(() => ask(JSON.parse(want))).then(found => { if (asked === want) settle(draw(found) || h('p', { class: 'hint' }, 'Rien trouvé.')); },
      e => { if (asked === want) settle(h('p', { class: 'hint' }, e.message)); });
  });
  return box;
}
const listed = (v, ctx) => { const l = value(v, ctx); return (Array.isArray(l) ? l : l === undefined || l === '' ? [] : [l]).map(words).filter(Boolean).slice(0, 24); };
function peopleRow(people) {
  return people.length > 0 && h('div', { class: 'cards cast' }, ...people.map(p => h('button', { onclick: () => personSheet(p) }, face(p, p.photo), h('b', {}, p.name), p.role && h('small', {}, p.role))));
}
async function personSheet(p) {
  const cover = p.photo ? sheetCover('Voir les photos', 'Photos', box => (p.id ? openAlbum({ photo: box.large || p.photo, name: p.name }, 'portraits', { id: p.id }, { name: p.name }, box) : openViewer([{ photo: p.photo, name: p.name }], 0, { from: () => box }))) : null;
  if (cover) { cover.classList.add('portrait'); cover.swap(p.photo); }
  const title = h('h2', {}, p.name);
  const role = () => p.role && h('p', { class: 'hint' }, 'Joue ' + p.role);
  sheetNext = 'person:' + (p.id || p.name);
  sheet(cover, title, role(), p.id && h('div', { class: 'marks wait' }));
  if (!p.id) return;
  $('sheet').className = 'tall';
  let o;
  try { o = await call('person', { id: p.id }); } catch (e) { return toast(e.message, true); }
  if (!title.isConnected) return; // fermée, ou remplacée, entre-temps
  if (cover) { cover.swap(o.photo); cover.large = o.photo; }
  const about = [o.born && (o.died ? o.born + ' – ' + o.died : 'Naissance en ' + o.born), o.place].filter(Boolean).join(', ');
  fillSheet(cover, title, role(), about && h('p', { class: 'hint' }, about),
    o.films.length > 0 && h('h3', {}, 'À voir avec ' + o.name), o.films.length > 0 && h('div', { class: 'cards films' }, ...o.films.map(filmCard)), o.story && h('p', { class: 'story' }, o.story));
}

const FLEX = { start: 'flex-start', end: 'flex-end', center: 'center', stretch: 'stretch', spaceBetween: 'space-between', spaceAround: 'space-around', spaceEvenly: 'space-evenly' };
const line = (cls, p, ctx) => {
  const el = h('div', { class: cls });
  if (own(FLEX, p.justify)) el.style.justifyContent = FLEX[p.justify];
  if (own(FLEX, p.align)) el.style.alignItems = FLEX[p.align];
  if (p.justify === 'stretch') el.classList.add('gxEven');
  fill(el, p.children, ctx);
  return el;
};
const labelled = (p, ctx, ...inner) => { const span = h('span', { class: 'gxLabel' }); if (p.label !== undefined) live(ctx, () => { span.textContent = text(p.label, ctx); }); return h('label', { class: 'gxField' }, p.label !== undefined && span, ...inner); };

const GX_PARTS = {
  Text(p, ctx) {
    const el = h('div', { class: 'gxText' + (p.variant === 'caption' ? ' gxCaption' : '') });
    live(ctx, () => el.replaceChildren(...rich(text(p.text, ctx))));
    return el;
  },
  Image(p, ctx) {
    const sizes = ['icon', 'avatar', 'smallFeature', 'mediumFeature', 'largeFeature', 'header'];
    const box = h('div', { class: 'gxImage gx-' + (sizes.includes(p.variant) ? p.variant : 'mediumFeature') });
    live(ctx, () => {
      const src = text(p.url, ctx), alt = text(p.description, ctx);
      const none = () => { box.replaceChildren(h('span', {}, alt)); box.classList.add('gxNone'); };
      if (!GX_IMAGES.test(src)) return none();
      const img = h('img', { alt, decoding: 'async', referrerPolicy: 'no-referrer', onerror: none });
      if (!['icon', 'avatar'].includes(p.variant)) box.picture = { photo: src, name: alt };
      if (p.fit) img.style.objectFit = p.fit === 'scaleDown' ? 'scale-down' : ['contain', 'cover', 'fill', 'none'].includes(p.fit) ? p.fit : '';
      img.src = src;
      box.classList.remove('gxNone');
      box.replaceChildren(img);
    });
    // Les images d'une même interface se suivent en plein écran. Dans un bouton, c'est le bouton qui répond.
    box.onclick = () => {
      if (!box.picture || box.classList.contains('gxNone') || box.closest('button')) return;
      const all = [...ctx.s.el.querySelectorAll('.gxImage')].filter(x => x.picture && !x.classList.contains('gxNone') && !x.closest('button'));
      openViewer(all.map(x => x.picture), Math.max(0, all.indexOf(box)), { from: i => all[i] });
    };
    return box;
  },
  Icon(p, ctx) {
    const svg = icon('more');
    svg.classList.add('gxIcon');
    live(ctx, () => {
      const drawn = own(p.name, 'svgPath');
      const d = drawn ? text(p.name.svgPath, ctx) : GX_ICONS[text(p.name, ctx)] || GX_ICONS.info;
      const path = document.createElementNS('http://www.w3.org/2000/svg', 'path');
      path.setAttribute('d', d.slice(0, 4000));
      svg.classList.toggle('gxSolid', drawn);
      svg.replaceChildren(path);
    });
    return svg;
  },
  Video(p, ctx) {
    const box = h('div', { class: 'gxVideo' });
    live(ctx, () => {
      const src = text(p.url, ctx), id = gxTube(src), poster = text(p.posterUrl, ctx);
      box.replaceChildren(...(id ? [tubeCard({ id, title: 'Lire sur la TV' })] : gxWeb(src) ? [h('video', { src, controls: true, preload: 'none', playsInline: true, ...(GX_IMAGES.test(poster) && { poster }) })] : []));
    });
    return box;
  },
  AudioPlayer(p, ctx) {
    const box = labelled({ label: p.description }, ctx);
    const audio = h('audio', { controls: true, preload: 'none' });
    live(ctx, () => { const src = gxWeb(text(p.url, ctx)); if (audio.src !== src) audio.src = src; });
    box.append(audio);
    return box;
  },
  Row: (p, ctx) => line('gxRow', p, ctx),
  Column: (p, ctx) => line('gxColumn', p, ctx),
  List: (p, ctx) => line(p.direction === 'horizontal' ? 'gxStrip' : 'gxColumn', p, ctx),
  Card: (p, ctx) => h('div', { class: 'gxCard' }, ctx.child(words(p.child))),
  Divider: p => h('div', { class: 'gxDivider' + (p.axis === 'vertical' ? ' gxUpright' : ''), role: 'separator' }),
  Tabs(p, ctx) {
    const tabs = Array.isArray(p.tabs) ? p.tabs.slice(0, 8) : [];
    const pages = tabs.map(t => h('div', { role: 'tabpanel' }, ctx.child(words(t.child))));
    const bar = h('div', { class: 'gxTabs', role: 'tablist' }, ...tabs.map((t, i) => {
      const b = h('button', { role: 'tab', onclick: () => pick(i) });
      live(ctx, () => { b.textContent = text(t.title, ctx); });
      return b;
    }));
    const pick = i => pages.forEach((page, n) => { page.hidden = n !== i; bar.children[n].setAttribute('aria-selected', String(n === i)); });
    pick(0);
    return h('div', { class: 'gxColumn' }, bar, ...pages);
  },
  Modal(p, ctx) {
    const trigger = ctx.child(words(p.trigger));
    const content = h('div', { class: 'gxSurface' }, ctx.child(words(p.content)));
    const box = h('div', {}, trigger);
    // Le premier appui ouvre la fenêtre, même si le déclencheur est un bouton qui a sa propre action.
    box.addEventListener('click', e => { e.stopPropagation(); sheet(content); }, true);
    return box;
  },
  Button(p, ctx) {
    const b = h('button', { type: 'button', class: 'gxButton' + (p.variant === 'primary' ? ' main' : p.variant === 'borderless' ? ' bare' : '') }, ctx.child(words(p.child)));
    b.onclick = () => press(p.action, ctx, b);
    if (p['@checks']) live(ctx, () => { b.disabled = !!checks(ctx); });
    return b;
  },
  TextField(p, ctx) {
    // Un champ secret n'a rien à faire dans une conversation avec une IA.
    if (p.variant === 'obscured') return h('p', { class: 'hint' }, 'Zappette ne demande jamais de mot de passe ni de code ici.');
    const input = h(p.variant === 'longText' ? 'textarea' : 'input', { class: 'calm', maxLength: 1000, autocomplete: 'off', ...(p.variant === 'number' && { inputMode: 'decimal' }), ...(p.variant === 'longText' && { rows: 3 }) });
    const write = field(ctx, p.value, v => { if (input.value !== words(v)) input.value = words(v); });
    if (p.placeholder !== undefined) live(ctx, () => { input.placeholder = text(p.placeholder, ctx); });
    input.oninput = () => write(input.value);
    return checked(ctx, labelled(p, ctx, input));
  },
  CheckBox(p, ctx) {
    let on = false;
    const name = h('span', {});
    const b = h('button', { type: 'button', class: 'switch', role: 'switch', onclick: () => { write(!on); b.dispatchEvent(new Event('change', { bubbles: true })); } }, name, h('i'));
    const write = field(ctx, p.value, v => { on = truth(v); b.setAttribute('aria-checked', String(on)); });
    live(ctx, () => { name.textContent = text(p.label, ctx); });
    return checked(ctx, h('div', {}, b));
  },
  ChoicePicker(p, ctx) {
    const many = p.variant !== 'mutuallyExclusive';
    let picked = [];
    const box = h('div', { class: p.displayStyle === 'chips' ? 'gxChips' : 'gxChoices', role: many ? 'group' : 'radiogroup' });
    const all = (Array.isArray(p.options) ? p.options.slice(0, 60) : []).map(o => {
      const b = h('button', { type: 'button', role: many ? 'checkbox' : 'radio', onclick: () => {
        const v = words(o.value);
        write(!many ? [v] : picked.includes(v) ? picked.filter(x => x !== v) : [...picked, v]);
        b.dispatchEvent(new Event('change', { bubbles: true }));
      } });
      live(ctx, () => { b.textContent = text(o.label, ctx); });
      b.dataset.value = words(o.value);
      return b;
    });
    box.append(...all);
    const write = field(ctx, p.value, v => { picked = (Array.isArray(v) ? v : v === undefined || v === null ? [] : [v]).map(words); all.forEach(b => b.setAttribute('aria-checked', String(picked.includes(b.dataset.value)))); });
    const label = h('span', { class: 'gxLabel' });
    if (p.label !== undefined) live(ctx, () => { label.textContent = text(p.label, ctx); box.setAttribute('aria-label', label.textContent); });
    const search = p.filterable === true && h('input', { class: 'calm', placeholder: 'Filtrer', 'aria-label': 'Filtrer', oninput: () => all.forEach(b => { b.hidden = !plain(b.textContent).includes(plain(search.value)); }) });
    return checked(ctx, h('div', { class: 'gxField' }, p.label !== undefined && label, search, box));
  },
  Slider(p, ctx) {
    const min = Number(p.min) || 0, max = Number.isFinite(+p.max) ? +p.max : 100;
    const out = h('b', {});
    const input = h('input', { type: 'range', class: 'thick gxSlider' });
    Object.assign(input, { min, max, step: p.steps > 0 ? (max - min) / p.steps : Number.isInteger(min) && Number.isInteger(max) && max - min > 2 ? 1 : 'any' });
    const write = field(ctx, p.value, v => {
      const n = Math.min(max, Math.max(min, number(v) || 0));
      if (+input.value !== n) input.value = n;
      input.style.setProperty('--v', (max > min ? (n - min) / (max - min) * 100 : 0) + '%');
      out.textContent = digits(n, {}, { maximumFractionDigits: 2 });
    });
    input.oninput = () => write(+input.value);
    const label = h('span', {});
    if (p.label !== undefined) live(ctx, () => { label.textContent = text(p.label, ctx); input.setAttribute('aria-label', label.textContent); });
    return checked(ctx, h('label', { class: 'lampSlide' }, h('span', {}, label, out), input));
  },
  DateTimeInput(p, ctx) {
    const day = p.enableDate !== false || p.enableTime !== true, time = p.enableTime === true;
    const input = h('input', { type: day && time ? 'datetime-local' : time ? 'time' : 'date', class: 'calm' });
    const cut = v => { const t = words(v); return day && time ? t.slice(0, 16) : time ? (t.includes('T') ? t.split('T')[1] : t).slice(0, 5) : t.slice(0, 10); };
    const write = field(ctx, p.value, v => { if (input.value !== cut(v)) input.value = cut(v); });
    for (const k of ['min', 'max']) if (p[k] !== undefined) live(ctx, () => { input[k] = cut(value(p[k], ctx)); });
    input.onchange = () => write(input.value);
    return checked(ctx, labelled(p, ctx, input));
  },

  // ---- Composants de Zappette : l'IA donne des noms, le téléphone trouve images et réglages.
  People: (p, ctx) => fetched(ctx, () => ({ film: text(p.film, ctx), names: listed(p.names, ctx) }), want => call('people', want), found => peopleRow(found.people)),
  Pictures: (p, ctx) => fetched(ctx, () => listed(p.subjects, ctx), subjects => call('pictures', { subjects }), found => galleryView(found, 'carousel'), 'strip'),
  Gallery: (p, ctx) => fetched(ctx, () => ({ film: text(p.film, ctx), person: text(p.person, ctx), subject: text(p.subject, ctx),
    images: (value(p.images, ctx) || []).slice(0, 30).map(i => ({ photo: words(i.url), full: words(i.url), name: words(i.title), text: words(i.description) })) }), want => {
    if (want.images.length) return { items: want.images };
    if (want.film && !state.cinema.hasKey) throw new Error('Ajoute ta clé TMDB dans Films pour voir ces images.');
    return call('gallery', want);
  }, found => galleryView(found.items.map(i => ({ ...i, film: found.film, person: found.person })), p.layout, {
    actions: (Array.isArray(p.actions) ? p.actions.slice(0, 4) : []).map(a => ({ label: text(a.label, ctx), run: (item, b) => { if (own(a.action, 'event')) closeViewer(); return press(a.action, { ...ctx, image: { title: item.name || '', url: item.full || item.photo } }, b); } })),
  }), p.layout === 'grid' ? 'mosaic' : p.layout === 'slideshow' ? 'show' : 'strip'),
  Films: (p, ctx) => fetched(ctx, () => listed(p.titles, ctx), titles => {
    if (!state.cinema.hasKey) throw new Error('Ajoute ta clé TMDB dans Films pour voir les affiches ici.');
    return call('cinemaFind', { titles });
  }, found => found.length > 0 && h('div', { class: 'cards films' }, ...found.map(filmCard)), 'posters'),
  Videos(p, ctx) {
    const box = h('div', { class: 'cards' });
    live(ctx, () => box.replaceChildren(...(value(p.videos, ctx) || []).slice(0, 12).map(v => ({ id: gxTube(words(v.url)), title: words(v.title) })).filter(v => v.id).map(tubeCard)));
    return box;
  },
  Channels: (p, ctx) => fetched(ctx, () => listed(p.channels, ctx), async names => {
    let shows = {};
    try { shows = await call('guide', { when: 'now' }); } catch { /* sans programme, la chaîne reste utile */ }
    return names.map(channelOf).filter(Boolean).map(c => ({ c, show: shows[c.number] }));
  }, found => found.length > 0 && h('div', { class: 'cards' }, ...found.map(({ c, show }) => h('button', { class: 'card', onclick: () => (show ? showSheet(c, show) : tune(c)) }, show && photo(show.cover || show.image), channelLogo(c),
    h('div', {}, h('b', {}, show ? show.title : c.name), h('small', {}, show ? 'En ce moment, ' + c.name : 'Mettre la chaîne')))))),
  Lights(p, ctx) {
    const box = h('div', { class: 'lamps gxLamps' });
    const draw = () => {
      if (dragging) return;
      if (!state.home.ready) return box.replaceChildren(h('p', { class: 'hint' }, 'Relie d’abord tes lumières dans Zappette, Maison.'));
      const names = listed(p.names, ctx).map(plain);
      overlay();
      const mine = state.home.devices.filter(d => (names.length ? names.some(n => n === plain(d.name) || d.room && n === plain(d.room)) : d.light));
      refresh(box, mine, () => (mine.length ? mine.map(lightTile) : [h('p', { class: 'hint' }, 'Aucune lumière de ce nom.')]));
    };
    live(ctx, draw);
    ctx.s.house = true;
    return box;
  },
};
const tubeCard = v => h('button', { class: 'card gxTube', 'aria-label': 'Lire sur la TV : ' + (v.title || 'vidéo YouTube'), onclick: () => act('openLink', { url: 'https://www.youtube.com/watch?v=' + v.id }) }, thumb(v.id), h('div', {}, h('b', {}, v.title || 'Vidéo YouTube'), h('small', {}, 'YouTube, à lire sur la TV')));
const channelOf = name => state.channels.find(c => String(c.number) === name.trim()) || state.channels.find(c => plain(c.name) === plain(name));

// ---- Boutons

/** Gestes que l'IA peut mettre sur un bouton. Ils ne partent que d'un appui. */
const GX_ACTS = {
  tune(a) { const c = channelOf(words(a.channel)); if (!c) throw new Error('Cette chaîne n’est pas dans ta liste.'); return tune(c); },
  playVideo(a) { const id = gxTube(words(a.url)); if (!id) throw new Error('Cette vidéo n’est pas sur YouTube.'); return act('openLink', { url: 'https://www.youtube.com/watch?v=' + id }); },
  async openFilm(a) { const [f] = await call('cinemaFind', { titles: [words(a.title)] }); if (!f) throw new Error('Titre introuvable.'); return filmSheet(f); },
  openApp(a) { const app = state.apps.find(x => plain(x.name) === plain(words(a.name))); if (!app) throw new Error('Cette appli n’est pas dans ta liste.'); return launch(app); },
  pressKey(a) {
    if (!['PLAY_PAUSE', 'REWIND', 'FORWARD', 'STOP', 'MUTE', 'VOLUME_UP', 'VOLUME_DOWN', 'CHANNEL_UP', 'CHANNEL_DOWN', 'HOME', 'BACK'].includes(a.key)) throw new Error('Touche refusée.');
    return act('key', { key: a.key, press: 'SHORT' }, true);
  },
  setLights(a) {
    if (!state.home.ready) throw new Error('Relie d’abord tes lumières dans Zappette, Maison.');
    const name = plain(words(a.target));
    const lamp = name && state.home.devices.find(d => plain(d.name) === name);
    const room = name ? homeRooms().find(r => r && plain(r) === name) : '';
    if (!lamp && room === undefined) throw new Error('Aucune lumière ni pièce de ce nom.');
    const change = {};
    const put = (key, min, max) => { const n = number(a[key]); if (a[key] !== undefined && !Number.isNaN(n)) change[key] = Math.round(Math.min(max, Math.max(min, n))); };
    if (a.on !== undefined && !truth(a.on)) change.on = false;
    else if (MOODS.some(m => m.key === a.mood)) change.mood = a.mood;
    else { put('bright', 1, 100); put('hue', 0, 359); put('saturation', 0, 100); if (!('hue' in change)) { delete change.saturation; put('warmth', 0, 100); } else if (!('saturation' in change)) change.saturation = 100; if (!Object.keys(change).length) change.on = true; }
    return setLight(lamp ? { id: lamp.id } : { room }, change);
  },
  openUrl(a) {
    const url = gxWeb(words(a.url));
    if (!url) throw new Error('Cette adresse est refusée.');
    if (window.ZappetteNative) return platform('browse', { url });
    window.open(url, '_blank', 'noopener');
  },
};
async function press(action, ctx, b) {
  buzz('key');
  try {
    if (own(action, 'functionCall')) {
      const f = action.functionCall;
      if (!own(GX_ACTS, f['@call'])) throw new GxError('INVALID_ACTION', 'Action inconnue : ' + f['@call']);
      b.classList.add('busy');
      await GX_ACTS[f['@call']](value(f.args || {}, ctx));
    } else if (own(action, 'event')) {
      if (busy) return toast('Attends la fin de la réponse en cours.', true);
      const { s } = ctx;
      const said = action.event.userMessage === undefined ? '' : text(action.event.userMessage, ctx).trim();
      const message = { version: '1.0', action: { name: words(action.event.name), ...(said && { userMessage: said }), surfaceId: s.id, sourceComponentId: ctx.id, timestamp: new Date().toISOString(), context: { ...value(action.event.context || {}, ctx), ...(ctx.image && { image: ctx.image }) } } };
      let note = `\n\n[Action A2UI : ${JSON.stringify(message)}]`;
      const data = `\n[Données A2UI : ${JSON.stringify({ version: '1.0', surfaces: { [s.id]: s.model } })}]`;
      if (s.send && note.length + data.length < 2600) note += data;
      if (note.length > 2800) return toast('Il y a trop de texte pour l’envoyer d’un coup.', true);
      ask((said || b.textContent.trim() || message.action.name).slice(0, 400), false, note);
    } else throw new GxError('INVALID_ACTION', 'Ce bouton n’a pas d’action.');
  } catch (e) {
    if (e instanceof GxError) report(ctx.s, e, ctx.path);
    toast(e instanceof GxError ? 'Ce bouton ne fonctionne pas : ' + e.message : e.message, true);
  } finally { b.classList.remove('busy'); }
}

// ---- Messages de l'IA

const compose = s => {
  s.watch.length = 0;
  s.count = 0;
  s.error = null;
  s.el.replaceChildren(part('root', { s, base: '', watch: s.watch }, 0));
};
function store(s, components) {
  if (!Array.isArray(components)) throw new GxError('VALIDATION_FAILED', 'components doit être une liste.', '/components');
  components.forEach((c, i) => {
    if (!own(c, 'id') || typeof c.id !== 'string' || typeof c.component !== 'string') throw new GxError('VALIDATION_FAILED', 'id ou component manque.', '/components/' + i);
    s.parts.set(c.id, c);
  });
}
/** Dessine les nouvelles interfaces avec [place], met les autres à jour. Rend les composants utilisés. */
function showInterface(messages, place) {
  const fresh = [], touched = new Set(), kinds = new Set();
  let trouble = null;
  for (const m of messages) {
    let id = '';
    try {
      if (m.version !== '1.0') throw new GxError('VALIDATION_FAILED', 'version doit valoir "1.0".', '/version');
      const body = m.createSurface || m.updateComponents || m.updateDataModel || m.deleteSurface;
      if (!body) throw new GxError('VALIDATION_FAILED', 'Message inconnu.');
      id = words(body.surfaceId);
      if (!id) throw new GxError('VALIDATION_FAILED', 'surfaceId manque.', '/surfaceId');
      let s = surfaces.get(id);
      if (m.createSurface) {
        // La norme refuse un nom déjà pris. Ici l'ancienne interface reste dans la conversation, la nouvelle prend son nom.
        s = { id, catalog: body.catalogId || GX_OWN, parts: new Map(), model: own(body, 'dataModel') ? body.dataModel : {}, send: body.sendDataModel === true, el: h('div', { class: 'gxSurface' }), watch: [], count: 0, error: null };
        if (![GX_BASIC, GX_OWN].includes(s.catalog)) throw new GxError('CATALOG_NOT_FOUND', 'Catalogue inconnu : ' + s.catalog);
        if (body.components) store(s, body.components);
        surfaces.set(id, s);
        fresh.push(s);
        touched.add(s);
        continue;
      }
      if (!s) throw new GxError('INTEGRITY_ERROR', 'Interface inconnue : ' + id);
      if (m.updateComponents) { store(s, body.components); touched.add(s); }
      else if (m.updateDataModel) { writeModel(s, words(body.path), body.value === undefined ? null : body.value); touched.add(s); }
      else { surfaces.delete(id); s.el.remove(); touched.delete(s); }
    } catch (e) {
      trouble = trouble || { version: '1.0', error: { code: e.code || 'VALIDATION_FAILED', surfaceId: id, path: e.path || '/', message: String(e.message).slice(0, 160) } };
    }
  }
  for (const s of touched) {
    compose(s);
    if (s.error) trouble = trouble || s.error;
    if (!surfaces.has(s.id)) continue;
    s.parts.forEach(p => kinds.add(p.component));
    // Rien de visible : mieux vaut aucune bulle qu'une bulle vide.
    if (fresh.includes(s) && s.parts.has('root') && s.el.firstChild && !s.el.firstChild.hidden) place(s.el);
    else if (!fresh.includes(s)) { s.el.classList.remove('gxFlash'); void s.el.offsetWidth; s.el.classList.add('gxFlash'); }
  }
  if (trouble) gxTrouble = JSON.stringify(trouble);
  return kinds;
}
/** L'état des lampes a changé : les tuiles affichées dans la conversation suivent. */
function refreshInterfaces() { surfaces.forEach(s => { if (s.house && s.el.isConnected) changed(s); }); }

/** Dessins de la liste d'icônes de la norme, au trait, sur 24 × 24. */
const GX_ICONS = {
  accountCircle: 'M12 3a9 9 0 100 18 9 9 0 000-18zM12 7a3 3 0 100 6 3 3 0 000-6zM6.5 18.5c1-2.5 3-3.5 5.5-3.5s4.5 1 5.5 3.5', add: 'M12 5v14M5 12h14', arrowBack: 'M19 12H5M11 6l-6 6 6 6', arrowForward: 'M5 12h14M13 6l6 6-6 6',
  attachFile: 'M8 12l6-6a3 3 0 014 4l-8 8a4.5 4.5 0 01-6-6l7-7', calendarToday: 'M4 6h16v14H4zM4 10h16M8 3v4M16 3v4', event: 'M4 6h16v14H4zM4 10h16M8 3v4M16 3v4M13 14h3v3h-3z', call: 'M5 4h4l2 5-2.5 1.5a11 11 0 005 5L15 13l5 2v4a1 1 0 01-1 1A15 15 0 014 5a1 1 0 011-1z',
  camera: 'M4 8h4l1.5-3h5L16 8h4v11H4zM12 10a3.5 3.5 0 100 7 3.5 3.5 0 000-7z', check: 'M5 12.5l4.5 4.5L19 7', close: 'M6 6l12 12M18 6L6 18', delete: 'M5 7h14M9 7V4h6v3M7 7l1 13h8l1-13M10 11v5M14 11v5', download: 'M12 4v11M7 11l5 5 5-5M5 20h14', upload: 'M12 16V5M7 9l5-5 5 5M5 20h14',
  edit: 'M4 20l1-4L16 5l3 3L8 19zM14 7l3 3', error: 'M12 3a9 9 0 100 18 9 9 0 000-18zM12 7v6M12 16.5v.1', warning: 'M12 4l9 16H3zM12 10v4M12 17v.1', info: 'M12 3a9 9 0 100 18 9 9 0 000-18zM12 11v6M12 7.5v.1', help: 'M12 3a9 9 0 100 18 9 9 0 000-18zM9.5 9.5a2.5 2.5 0 113.5 2.300c-.7.4-1 .8-1 1.700M12 16.800v.1',
  fastForward: 'M4 6l8 6-8 6zM12 6l8 6-8 6z', rewind: 'M20 6l-8 6 8 6zM12 6l-8 6 8 6z', favorite: 'M12 20C5 15 3 12 3 9a4.5 4.5 0 019-1.5A4.5 4.5 0 0121 9c0 3-2 6-9 11z', favoriteOff: 'M12 20C5 15 3 12 3 9a4.5 4.5 0 019-1.5A4.5 4.5 0 0121 9c0 3-2 6-9 11zM4 4l16 16', folder: 'M3 6h7l2 2h9v11H3z', home: 'M4 11l8-7 8 7v9h-5v-6H9v6H4z',
  locationOn: 'M12 21c5-5.5 7-8.5 7-11.5a7 7 0 00-14 0C5 12.5 7 15.5 12 21zM12 7a2.5 2.5 0 100 5 2.5 2.5 0 000-5z', lock: 'M6 11h12v9H6zM8.5 11V8a3.5 3.5 0 017 0v3', lockOpen: 'M6 11h12v9H6zM8.5 11V8a3.5 3.5 0 016.5-1.800', mail: 'M3 6h18v12H3zM3 7l9 6 9-6', menu: 'M4 7h16M4 12h16M4 17h16', moreVert: 'M12 6v.1M12 12v.1M12 18v.1', moreHoriz: 'M6 12h.1M12 12h.1M18 12h.1',
  notifications: 'M6 17V11a6 6 0 0112 0v6l1.5 1.5h-15zM10.5 21h3', notificationsOff: 'M6 17V11a6 6 0 0112 0v6l1.5 1.5h-15zM10.5 21h3M4 4l16 16', pause: 'M8 5v14M16 5v14', payment: 'M3 6h18v12H3zM3 10h18M6 15h4', person: 'M12 4a4 4 0 100 8 4 4 0 000-8zM4 20c1-4 4-5.5 8-5.5s7 1.5 8 5.5', phone: 'M7 3h10v18H7zM11 18h2', photo: 'M3 5h18v14H3zM3 16l5-5 5 5 3-3 5 4M15.5 9v.1',
  play: 'M7 5l12 7-12 7z', print: 'M7 9V4h10v5M7 17H4V9h16v8h-3M7 14h10v6H7z', refresh: 'M19 12a7 7 0 11-2-5M18 3v5h-5', search: 'M10.5 4a6.5 6.5 0 100 13 6.5 6.5 0 000-13zM15.5 15.5L20 20', send: 'M4 4l17 8-17 8 3-8zM7 12h8', settings: 'M4 7h9M17 7h3M4 17h3M11 17h9M15 5a2 2 0 100 4 2 2 0 000-4zM9 15a2 2 0 100 4 2 2 0 000-4z', share: 'M6 9.5a2.5 2.5 0 100 5 2.5 2.5 0 000-5zM17 3.5a2.5 2.5 0 100 5 2.5 2.5 0 000-5zM17 15.5a2.5 2.5 0 100 5 2.5 2.5 0 000-5zM8.200 10.800l6.600-3.600M8.200 13.200l6.600 3.600',
  shoppingCart: 'M3 4h3l2.5 11h10L21 7H7M10 19v.1M17 19v.1', skipNext: 'M6 5l10 7-10 7zM18 5v14', skipPrevious: 'M18 5L8 12l10 7zM6 5v14', star: 'M12 3.5l2.600 5.5 6 .8-4.400 4.100 1.100 6L12 17l-5.300 2.900 1.100-6L3.400 9.800l6-.8z', starHalf: 'M12 3.5L9.400 9l-6 .8 4.400 4.100-1.100 6L12 17zM12 3.5l2.600 5.5 6 .8-4.400 4.100 1.100 6L12 17', starOff: 'M12 3.5l2.600 5.5 6 .8-4.400 4.100 1.100 6L12 17l-5.300 2.900 1.100-6L3.400 9.800l6-.8zM4 4l16 16', stop: 'M6 6h12v12H6z',
  visibility: 'M2.5 12C5 7.5 8.5 5.5 12 5.5s7 2 9.5 6.5c-2.5 4.5-6 6.5-9.5 6.5S5 16.5 2.5 12zM12 9a3 3 0 100 6 3 3 0 000-6z', visibilityOff: 'M2.5 12C5 7.5 8.5 5.5 12 5.5s7 2 9.5 6.5c-2.5 4.5-6 6.5-9.5 6.5S5 16.5 2.5 12zM4 4l16 16',
  volumeDown: 'M4 9v6h4l5 4V5L8 9zM16 9.5a4 4 0 010 5', volumeUp: 'M4 9v6h4l5 4V5L8 9zM16 9.5a4 4 0 010 5M18.5 7a8 8 0 010 10', volumeMute: 'M6 9v6h4l5 4V5l-5 4z', volumeOff: 'M4 9v6h4l5 4V5L8 9zM16.5 9.5l5 5M21.5 9.5l-5 5',
};
