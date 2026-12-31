'use strict';
/* Images en plein écran : glisser, pincer ou toucher deux fois pour zoomer, diaporama, descriptif, actions, envoi sur la TV.
 * Une image : { photo, full, name, text, credit, label, page, film, person }. Seules les adresses de GX_IMAGES sont chargées. */

const SLIDE_MS = 5000;
let viewer = null; // { el, close }

/** Place d'une image entière dans [box], centrée. */
function contained(img, box) {
  const ratio = (img.naturalWidth || 3) / (img.naturalHeight || 2);
  const width = Math.min(box.width, box.height * ratio);
  return { left: box.left + (box.width - width) / 2, top: box.top + (box.height - width / ratio) / 2, width, height: width / ratio };
}
/** Fait voler une copie de l'image d'un cadre à l'autre, puis rend la main. */
async function fly(source, src, a, b, round) {
  const copy = h('img', { class: 'vwFly', src, alt: '', decoding: 'sync', referrerPolicy: 'no-referrer' });
  copy.style.objectPosition = getComputedStyle(source).objectPosition;
  document.body.append(copy);
  const at = (r, radius) => ({ left: r.left + 'px', top: r.top + 'px', width: r.width + 'px', height: r.height + 'px', borderRadius: radius });
  try { await copy.animate([at(a, round[0]), at(b, round[1])], { duration: 300, easing: GLIDE, fill: 'both' }).finished; } catch { /* interrompu */ }
  return copy;
}
/** Vignette encore visible à l'écran, d'où l'image part et où elle revient. */
function thumbOf(from, i) {
  const el = from && from(i), img = el && el.isConnected && (el.matches('img') ? el : [...el.querySelectorAll('img')].pop());
  if (!img || !img.naturalWidth || still()) return null;
  const r = img.getBoundingClientRect();
  return r.width > 20 && r.bottom > 0 && r.top < innerHeight && r.right > 0 && r.left < innerWidth ? img : null;
}
const cornerOf = img => { const own = getComputedStyle(img).borderRadius; return own !== '0px' ? own : getComputedStyle(img.parentElement).borderRadius; };

/** [actions] : boutons propres à cette galerie, { label, run(item, bouton) }. [from] rend la vignette d'une image. */
function openViewer(items, start = 0, { actions = [], play = false, cast: toTv = false, from = null } = {}) {
  items = items.filter(i => GX_IMAGES.test(i.photo || i.full || ''));
  if (!items.length) return;
  closeViewer(true);
  let at = -1, playing = false, casting = false, glowing = false, glowTurn = 0, timer = 0, castTimer = 0;
  const slides = items.map(() => h('div', { class: 'vwSlide' }));
  const track = h('div', { class: 'vwTrack' }, ...slides);
  const count = h('span', { class: 'vwCount', 'aria-live': 'polite' });
  const info = h('div', { class: 'vwInfo' });
  const progress = h('i', { class: 'vwProgress', hidden: true });
  const round = (label, sign, run) => h('button', { class: 'round', 'aria-label': label, onclick: run }, icon(sign));
  const playButton = round('Diaporama', 'play', () => setPlaying(!playing));
  const tvButton = round('Montrer sur la TV', 'tv', () => setCasting(!casting));
  const heart = round('Garder cette image', 'heart', async () => { const item = items[at], on = !imageKept(item); if (await keepImage(item, on) && items[at] === item) showHeart(); });
  const showHeart = () => { const on = imageKept(items[at]); heart.classList.toggle('loved', on); heart.setAttribute('aria-pressed', String(on)); };
  const bulb = round('Accorder les lumières', 'bulb', () => setGlowing(!glowing));
  bulb.hidden = !glowable();
  const el = h('div', { id: 'viewer', role: 'dialog', 'aria-modal': 'true', 'aria-label': 'Image en plein écran' }, h('div', { class: 'vwBack' }), track,
    h('div', { class: 'vwTop' }, round('Fermer', 'nope', () => closeViewer()), count, heart, playButton, bulb, tvButton), progress, info);

  const load = i => {
    const item = items[i], slide = slides[i];
    if (!item || slide.firstChild) return;
    const src = GX_IMAGES.test(item.full || '') ? item.full : item.photo;
    const layer = (address, sure) => h('img', { src: address, alt: item.text || item.name || '', decoding: sure ? 'sync' : 'async', draggable: false, referrerPolicy: 'no-referrer' });
    const img = h('div', { class: 'vwZoom' });
    slide.append(img);
    const lost = () => { if (!img.querySelector('.in')) slide.replaceChildren(h('p', { class: 'hint' }, 'Image indisponible.')); };
    const reveal = (pic, under) => { pic.classList.add('in'); if (under) setTimeout(() => under.remove(), 350); };
    // La petite image, déjà en mémoire, s'affiche tout de suite ; la grande se fond par-dessus une fois décodée.
    const small = item.photo && item.photo !== src ? layer(item.photo, true) : null;
    if (small) { small.onload = () => reveal(small); small.onerror = () => small.remove(); img.append(small); }
    const big = layer(src);
    img.append(big);
    big.decode().then(() => reveal(big, small), () => { big.remove(); lost(); });
    img.natural = () => img.querySelector('.in') || big;
    zoomable(slide, img);
  };
  const go = (i, smooth = true) => track.scrollTo({ left: i * track.clientWidth, behavior: smooth && !matchMedia('(prefers-reduced-motion: reduce)').matches ? 'smooth' : 'auto' });
  const settle = () => {
    const i = Math.min(items.length - 1, Math.max(0, Math.round(track.scrollLeft / (track.clientWidth || 1))));
    if (i === at) return;
    if (at >= 0) { buzz('tick'); if (slides[at].reset) slides[at].reset(); }
    at = i;
    for (const n of [i, i + 1, i - 1]) load(n);
    count.textContent = items.length > 1 ? `${i + 1} sur ${items.length}` : '';
    describe();
    showHeart();
    if (glowing) glow();
    if (casting) { clearTimeout(castTimer); castTimer = setTimeout(() => cast(items[at]), 500); }
    if (playing) wait();
  };
  track.addEventListener('scroll', settle, { passive: true });

  let told = '';
  function describe() {
    const item = items[at];
    // Le même texte d'une image à l'autre reste en place : le refaire le ferait clignoter.
    const key = JSON.stringify([item.name, item.label, item.text, item.credit, item.page]);
    if (key === told) return;
    if (told && !still()) info.animate([{ opacity: .2 }, { opacity: 1 }], 240);
    told = key;
    const text = item.text && h('p', { class: 'vwText' }, item.text);
    const leave = run => () => { closeViewer(true); run(); };
    const chips = [
      ...actions.map(a => h('button', { onclick: e => a.run(item, e.currentTarget) }, a.label)),
      item.film && h('button', { onclick: leave(() => filmSheet(item.film)) }, 'Voir la fiche'),
      item.person && h('button', { onclick: leave(() => personSheet(item.person)) }, 'Voir la fiche'),
      canTalk() && item.name && h('button', { onclick: leave(() => { if (busy) return toast('Attends la fin de la réponse en cours.', true); closeSheet(); show('ai'); ask('Parle-moi de « ' + item.name + ' »'); }) }, 'Demander à Claude'),
      item.page && h('button', { onclick: () => GX_ACTS.openUrl({ url: item.page }) }, 'Wikipédia'),
      h('button', { onclick: e => native(e.currentTarget, 'share', {}) }, 'Partager'),
      h('button', { onclick: () => wallpaper() }, 'Fond d’écran'),
    ].filter(Boolean);
    info.classList.remove('open');
    info.hidden = !item.name && !item.text && !chips.length;
    info.replaceChildren(...[item.name && h('b', {}, item.name), item.label && h('small', {}, item.label), text, item.credit && h('small', { class: 'vwCredit' }, item.credit), chips.length > 0 && h('div', { class: 'vwActions' }, ...chips)].filter(Boolean));
    if (text) {
      const toggle = () => {
        const before = info.offsetHeight;
        const open = info.classList.toggle('open');
        if (!still()) info.animate([{ height: before + 'px' }, { height: info.offsetHeight + 'px' }], { duration: 280, easing: GLIDE });
        if (!open) info.scrollTop = 0;
      };
      if (text.scrollHeight > text.clientHeight + 2) text.onclick = toggle;
      if (text.onclick) text.after(h('button', { class: 'vwMore', onclick: toggle }, h('span', {}, 'Lire la suite'), h('span', {}, 'Réduire')));
    }
  }

  /** Partage et fond d'écran : le téléphone télécharge la grande image, puis Android prend le relais. */
  async function native(b, action, args) {
    const item = items[at];
    b.disabled = true;
    try { const said = await platform(action, { url: GX_IMAGES.test(item.full || '') ? item.full : item.photo, title: item.name || '', ...args }); if (typeof said === 'string') toast(said); } catch (e) { toast(e.message, true); }
    b.disabled = false;
  }
  function wallpaper() {
    if (playing) setPlaying(false);
    const bar = info.querySelector('.vwActions'), before = [...bar.childNodes];
    const back = () => { if (bar.isConnected) bar.replaceChildren(...before); };
    const choice = (label, where) => h('button', { onclick: async e => { await native(e.currentTarget, 'wallpaper', { where }); back(); } }, label);
    bar.replaceChildren(choice('Écran d’accueil', 'home'), choice('Écran verrouillé', 'lock'), choice('Les deux', 'both'), h('button', { onclick: back }, 'Annuler'));
    bar.scrollLeft = 0;
  }

  // ---- Lumières accordées à l'image
  async function glow() {
    const mine = ++glowTurn, item = items[at];
    try {
      const colour = await mainColour(GX_IMAGES.test(item.photo || '') ? item.photo : item.full);
      if (mine !== glowTurn || !glowing) return;
      await call('homeTint', colour);
      // Fermé pendant l'envoi : la remise en état est peut-être déjà passée.
      if (!glowing) call('homeUntint').catch(() => {});
    } catch (e) { if (mine === glowTurn && glowing) { setGlowing(false); toast(e.message, true); } }
  }
  function setGlowing(on) {
    if (on === glowing) return;
    glowing = on;
    bulb.classList.toggle('on', on);
    bulb.setAttribute('aria-pressed', String(on));
    if (on) glow(); else { glowTurn++; call('homeUntint').catch(() => {}); }
  }

  // ---- Diaporama
  const pace = () => (casting ? SLIDE_MS * 2 : SLIDE_MS); // la TV met une ou deux secondes à changer d'image
  function wait() {
    clearTimeout(timer);
    progress.hidden = false;
    progress.style.animation = 'none';
    void progress.offsetWidth;
    progress.style.animation = `vwRun ${pace()}ms linear`;
    timer = setTimeout(() => go(at + 1 < items.length ? at + 1 : 0, at + 1 < items.length), pace());
  }
  function setPlaying(on) {
    if (on === playing || on && items.length < 2) return;
    playing = on;
    clearTimeout(timer);
    progress.hidden = !on;
    el.classList.toggle('playing', on);
    playButton.replaceChildren(icon(on ? 'stop' : 'play'));
    playButton.setAttribute('aria-label', on ? 'Arrêter le diaporama' : 'Diaporama');
    if (on) wait();
  }

  // ---- Sur la TV
  const cast = item => act('castImage', { url: GX_IMAGES.test(item.full || '') ? item.full : item.photo, title: item.name || '' }, true);
  async function setCasting(on) {
    if (!state.tv.host) return toast('Associe d’abord ta TV.', true);
    casting = on;
    tvButton.classList.toggle('on', on);
    tvButton.setAttribute('aria-pressed', String(on));
    clearTimeout(castTimer);
    if (!on) { setGlowing(false); return act('castStop', {}, true); }
    if (glowable()) setGlowing(true);
    if (playing) wait();
    if ((await cast(items[at])).ok) toast(items.length > 1 ? 'L’image est sur la TV. Les suivantes suivront.' : 'L’image est sur la TV.');
    else { casting = false; setGlowing(false); tvButton.classList.remove('on'); tvButton.setAttribute('aria-pressed', 'false'); }
  }

  // ---- Zoom : deux doigts, ou deux appuis. Un appui cache ou montre les textes, tirer vers le bas ferme.
  function zoomable(slide, img) {
    let scale = 1, x = 0, y = 0, from = null, last = 0, single = 0;
    const paint = (soft = false) => {
      const full = { left: 0, top: 0, width: slide.clientWidth, height: slide.clientHeight }, size = contained(img.natural(), full);
      const mx = Math.max(0, size.width * scale - full.width) / 2, my = Math.max(0, size.height * scale - full.height) / 2;
      if (!from || !from.drag) { x = Math.min(mx, Math.max(-mx, x)); y = Math.min(my, Math.max(-my, y)); }
      img.style.transition = soft ? 'transform .25s' : 'none';
      img.style.transform = scale === 1 && !y ? '' : `translate(${x}px, ${y}px) scale(${scale})`;
      track.style.overflowX = scale > 1 ? 'hidden' : '';
    };
    slide.reset = () => { scale = 1; x = y = 0; paint(); };
    slide.shift = () => ({ x, y, scale });
    const spot = t => [...t].reduce((s, f) => [s[0] + f.clientX / t.length, s[1] + f.clientY / t.length], [0, 0]);
    const gap = t => Math.hypot(t[0].clientX - t[1].clientX, t[0].clientY - t[1].clientY);
    slide.addEventListener('touchstart', e => {
      if (playing) setPlaying(false);
      from = { at: spot(e.touches), x, y, scale, gap: e.touches.length > 1 ? gap(e.touches) : 0, moved: false, drag: false };
      if (e.touches.length > 1) e.preventDefault();
    }, { passive: false });
    slide.addEventListener('touchmove', e => {
      if (!from) return;
      const p = spot(e.touches), dx = p[0] - from.at[0], dy = p[1] - from.at[1];
      if (Math.hypot(dx, dy) > 8) from.moved = true;
      if (from.gap && e.touches.length > 1) {
        e.preventDefault();
        from.moved = true;
        const next = Math.min(6, Math.max(1, from.scale * gap(e.touches) / from.gap));
        // Le point entre les doigts reste sous les doigts.
        const cx = from.at[0] - slide.clientWidth / 2, cy = from.at[1] - slide.clientHeight / 2;
        x = p[0] - slide.clientWidth / 2 - (cx - from.x) * next / from.scale;
        y = p[1] - slide.clientHeight / 2 - (cy - from.y) * next / from.scale;
        scale = next;
      } else if (from.scale > 1) { e.preventDefault(); x = from.x + dx; y = from.y + dy; }
      else if (!from.gap && (from.drag || dy > 14 && dy > Math.abs(dx) * 1.5)) { if (e.cancelable) e.preventDefault(); from.drag = true; y = Math.max(0, dy); el.style.setProperty('--fade', String(Math.max(.2, 1 - y / 400))); }
      else return;
      paint();
    }, { passive: false });
    const end = e => {
      if (!from || e.touches.length) { if (from && e.touches.length) from = { at: spot(e.touches), x, y, scale, gap: 0, moved: true, drag: false }; return; }
      const done = from;
      from = null;
      el.style.removeProperty('--fade');
      if (done.drag) { if (y > 110) return closeViewer(); y = 0; }
      if (scale < 1.05) { scale = 1; x = y = 0; }
      paint(true);
    };
    slide.addEventListener('touchend', end);
    slide.addEventListener('touchcancel', end);
    slide.addEventListener('click', e => {
      clearTimeout(single);
      if (e.timeStamp - last < 300) {
        last = 0;
        scale = scale > 1 ? 1 : 2.5;
        x = scale > 1 ? (slide.clientWidth / 2 - e.clientX) * (scale - 1) : 0;
        y = scale > 1 ? (slide.clientHeight / 2 - e.clientY) * (scale - 1) : 0;
        return paint(true);
      }
      last = e.timeStamp;
      single = setTimeout(() => el.classList.toggle('bare'), 300);
    });
  }

  const keys = e => { if (e.key === 'ArrowRight') go(at + 1); else if (e.key === 'ArrowLeft') go(at - 1); else if (e.key === 'Escape') closeViewer(); };
  document.addEventListener('keydown', keys);
  const before = document.activeElement;
  const chrome = () => playButton.classList.toggle('gone', items.length < 2);
  chrome();
  document.body.append(el);
  const mine = viewer = { el, close(quick) {
    clearTimeout(timer);
    clearTimeout(castTimer);
    document.removeEventListener('keydown', keys);
    if (casting) act('castStop', {}, true);
    setGlowing(false);
    el.classList.add('closing');
    if (before && before.isConnected) before.focus({ preventScroll: true });
    const thumb = !quick && thumbOf(from, at), zoom = slides[at].querySelector('.vwZoom'), pic = zoom && zoom.querySelector('.in');
    if (still()) return el.remove();
    for (const part of el.querySelectorAll('.vwTop, .vwInfo')) part.animate([{ opacity: getComputedStyle(part).opacity }, { opacity: 0 }], { duration: 90, fill: 'forwards' });
    if (thumb && pic) {
      // L'image retourne dans sa vignette, d'où qu'elle soit : zoomée ou déjà tirée vers le bas.
      const { x, y, scale } = slides[at].shift(), r = contained(pic, track.getBoundingClientRect());
      const a = { left: r.left + r.width / 2 * (1 - scale) + x, top: r.top + r.height / 2 * (1 - scale) + y, width: r.width * scale, height: r.height * scale };
      zoom.style.visibility = 'hidden';
      thumb.style.visibility = 'hidden';
      fly(thumb, pic.currentSrc, a, thumb.getBoundingClientRect(), ['0px', cornerOf(thumb)]).then(copy => { thumb.style.visibility = ''; requestAnimationFrame(() => copy.remove()); });
    } else track.animate([{ transform: 'none' }, { transform: 'scale(.94)' }], { duration: 220, easing: GLIDE });
    el.animate([{ opacity: getComputedStyle(el).opacity }, { opacity: 0 }], { duration: 220, fill: 'forwards' }).finished.then(() => el.remove(), () => el.remove());
  }, extend(more) {
    // La suite de l'album s'ajoute après l'image affichée, qui ne bouge pas.
    const file = u => (u || '').split('/').pop();
    more = more.filter(i => GX_IMAGES.test(i.photo || i.full || ''));
    const same = more.find(i => file(i.photo) === file(items[0].photo));
    if (same) Object.assign(items[0], { ...same, photo: items[0].photo });
    for (const item of more) if (item !== same) { items.push(item); const slide = h('div', { class: 'vwSlide' }); slides.push(slide); track.append(slide); }
    chrome();
    count.textContent = items.length > 1 ? `${at + 1} sur ${items.length}` : '';
    if (!still()) count.animate([{ opacity: 0 }, { opacity: 1 }], 250);
    load(at + 1);
    describe();
  } };
  go(Math.min(start, items.length - 1), false);
  settle();
  el.querySelector('.round').focus({ preventScroll: true });
  const thumb = thumbOf(from, at);
  if (thumb) {
    const zoom = slides[at].querySelector('.vwZoom');
    zoom.style.visibility = 'hidden';
    thumb.style.visibility = 'hidden';
    fly(thumb, thumb.currentSrc, thumb.getBoundingClientRect(), contained(thumb, track.getBoundingClientRect()), [cornerOf(thumb), '0px']).then(copy => {
      thumb.style.visibility = '';
      if (viewer !== mine) return copy.remove();
      zoom.style.visibility = '';
      // La copie ne part qu'une fois la vraie image peinte dessous.
      const ready = () => requestAnimationFrame(() => requestAnimationFrame(() => copy.remove()));
      const wait = (n = 0) => (zoom.querySelector('.in') || n > 40 || viewer !== mine ? ready() : setTimeout(() => wait(n + 1), 50));
      wait();
    });
  } else if (!still()) slides[at].animate([{ opacity: 0, transform: 'scale(.94)' }, { opacity: 1, transform: 'none' }], { duration: 260, easing: GLIDE });
  if (play) setPlaying(true);
  if (toTv) setCasting(true);
  return mine;
}
/** [quick] : sans retour vers la vignette, quand autre chose prend la place. */
function closeViewer(quick = false) {
  if (!viewer) return false;
  const open = viewer;
  viewer = null;
  open.close(quick);
  return true;
}
/** Ouvre tout de suite la première image, puis lui ajoute le reste de l'album dès qu'il arrive. */
async function openAlbum(first, method, args, decorate, cover) {
  const mine = openViewer([first], 0, { from: i => (i === 0 ? cover : null) });
  let more;
  try { more = await call(method, args); } catch (e) { return toast(e.message, true); }
  if (mine && viewer === mine) mine.extend(more.map(i => ({ ...i, ...decorate })));
}

/** Galerie dans la conversation. */
function galleryView(items, layout, options = {}) {
  items = items.filter(i => GX_IMAGES.test(i.photo));
  if (!items.length) return null;
  const thumbnail = (item, i, cls) => h('button', { class: cls, 'aria-label': 'Agrandir : ' + (item.name || 'image ' + (i + 1)), onclick: () => openViewer(items, i, { ...options, from: n => pick(n) }) },
    h('img', { src: item.photo, alt: '', class: 'soft', loading: 'lazy', referrerPolicy: 'no-referrer', onload: e => e.currentTarget.classList.add('in'), onerror: e => e.currentTarget.classList.add('lost') }));
  let whole = null;
  let pick = n => whole.children[n]; // la vignette de chaque image
  const varied = new Set(items.map(i => i.name)).size > 1; // le même nom sous chaque image n'apprend rien
  if (layout === 'grid') {
    const shown = items.slice(0, items.length > 5 ? 6 : items.length > 2 ? 3 : 2); // de quoi remplir les rangées
    const box = whole = h('div', { class: 'vwGrid' + (shown.length < 3 ? ' few' : '') }, ...shown.map((item, i) => thumbnail(item, i, '')));
    if (items.length > shown.length) box.lastChild.append(h('b', {}, '+' + (items.length - shown.length)));
    return box;
  }
  if (layout === 'slideshow') {
    let at = 0;
    const box = h('div', { class: 'vwShow' });
    pick = n => (n === at ? box : null);
    const draw = () => {
      const old = box.querySelectorAll('.vwFrame');
      const frame = thumbnail(items[at], at, 'vwFrame');
      frame.append(h('span', {}, varied && h('b', {}, items[at].name || ''), h('small', {}, `${at + 1} sur ${items.length}`)));
      box.append(frame);
      setTimeout(() => old.forEach(x => x.remove()), 700);
    };
    draw();
    const timer = setInterval(() => {
      if (!box.isConnected) { if (box.seen) clearInterval(timer); return; }
      box.seen = true;
      if (document.hidden || viewer || tab !== 'ai' || matchMedia('(prefers-reduced-motion: reduce)').matches) return;
      at = (at + 1) % items.length;
      draw();
    }, SLIDE_MS);
    return box;
  }
  return whole = h('div', { class: 'cards gxPictures' }, ...items.map((item, i) => { const b = thumbnail(item, i, ''); if (varied && item.name) b.append(h('b', {}, item.name)); return b; }));
}
