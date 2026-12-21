// A simulated phone (and watch) that plays what an automation or add-on does, from its preview: the scenes it was run
// through, the steps it took in each, the pages it shows and what it draws over the screen. Nothing here is written for one
// item. Used by the website and, as the same file, by the app's Try page.
//
//   Autom8Sim.mount(element, preview, {name, frameBase})
//
// preview: {scenes: [{kind, label, steps: [{kind, line, title, text, …, device?}], screen: [{frame, at, gone}], page?}],
//           frames: [{area, fit, w, h, lift, zoom, url | html, script, pre, sends}], variations: [{label, scenes}], summary, watch, partial}
(function () {
  'use strict';
  var W = 360, H = 780, HOLE_Y = 18, STEP_MS = 1000, QUIET_MS = 350;
  var SVG = 'http://www.w3.org/2000/svg';
  var reduced = window.matchMedia && matchMedia('(prefers-reduced-motion: reduce)').matches;
  var standInUrl = (function () {
    var s = document.currentScript && document.currentScript.src;
    return s ? s.replace(/sim\.js(\?.*)?$/, 'sim-frame.js') : 'sim-frame.js';
  })();

  function el(tag, cls, text) {
    var e = document.createElement(tag);
    if (cls) e.className = cls;
    if (text != null) e.textContent = text;
    return e;
  }
  function svg(path, size) {
    var s = document.createElementNS(SVG, 'svg');
    s.setAttribute('viewBox', '0 0 24 24'); s.setAttribute('width', size || 20); s.setAttribute('height', size || 20); s.setAttribute('aria-hidden', 'true');
    var p = document.createElementNS(SVG, 'path');
    p.setAttribute('d', path); p.setAttribute('fill', 'none'); p.setAttribute('stroke', 'currentColor'); p.setAttribute('stroke-width', '1.8');
    p.setAttribute('stroke-linecap', 'round'); p.setAttribute('stroke-linejoin', 'round');
    s.appendChild(p);
    return s;
  }
  var ICON = {
    phone: 'M5 4h4l2 5-2.5 1.5a11 11 0 0 0 5 5L15 13l5 2v4a2 2 0 0 1-2 2A16 16 0 0 1 3 6a2 2 0 0 1 2-2z',
    chat: 'M4 5h16v11H8l-4 4z',
    camera: 'M4 8h3l2-3h6l2 3h3v11H4zM12 17a4 4 0 1 0 0-8 4 4 0 0 0 0 8z',
    photo: 'M4 5h16v14H4zM4 16l5-5 4 4 3-3 4 4M15 9h.01',
    gear: 'M12 15a3 3 0 1 0 0-6 3 3 0 0 0 0 6zM19 12l2-1-1-3-2 .3-1.4-1.4L17 5l-3-1-1 2h-2L10 4 7 5l.3 2L6 8.6 4 8.3 3 11l2 1v0l-2 1 1 3 2-.3 1.4 1.4L7 19l3 1 1-2h2l1 2 3-1-.3-2 1.4-1.4 2 .3 1-3z',
    clock: 'M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18zM12 7v5l3 2',
    map: 'M9 4 3 6v14l6-2 6 2 6-2V4l-6 2zM9 4v14M15 6v14',
    music: 'M9 18V5l11-2v13M9 18a3 3 0 1 1-6 0 3 3 0 0 1 6 0zM20 16a3 3 0 1 1-6 0 3 3 0 0 1 6 0z',
    web: 'M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18zM3 12h18M12 3a14 14 0 0 1 0 18M12 3a14 14 0 0 0 0 18',
    mail: 'M3 6h18v12H3zM3 7l9 6 9-6',
    bolt: 'M13 3 5 13h6l-1 8 8-10h-6z',
    back: 'M15 5l-7 7 7 7',
    bell: 'M6 16V11a6 6 0 1 1 12 0v5l2 2H4zM10 20a2 2 0 0 0 4 0',
    wifi: 'M2 9a15 15 0 0 1 20 0M5 12.5a10 10 0 0 1 14 0M8.5 16a5 5 0 0 1 7 0M12 19.5h.01',
    bt: 'M7 7l10 10-5 4V3l5 4L7 17',
    torch: 'M8 3h8l-1 6H9zM9 9h6v12H9z',
    moon: 'M20 14A8 8 0 1 1 10 4a7 7 0 0 0 10 10z',
    rotate: 'M4 12a8 8 0 0 1 14-5l2-2v6h-6l2-2a5 5 0 1 0 1 6',
    play: 'M7 4v16l13-8z', pause: 'M7 4h3v16H7zM14 4h3v16h-3z', again: 'M4 12a8 8 0 1 0 3-6L4 9M4 4v5h5',
    prev: 'M18 5v14l-10-7zM6 5v14', next: 'M6 5v14l10-7zM18 5v14',
    hang: 'M3 14c5-5 13-5 18 0l-2 3-4-1v-3a10 10 0 0 0-6 0v3l-4 1z',
    speak: 'M4 9v6h4l5 4V5L8 9zM16 9a4 4 0 0 1 0 6M19 6a8 8 0 0 1 0 12',
    mic: 'M12 3a3 3 0 0 0-3 3v6a3 3 0 0 0 6 0V6a3 3 0 0 0-3-3zM5 11a7 7 0 0 0 14 0M12 18v3',
    close: 'M6 6l12 12M18 6 6 18', min: 'M6 12h12', send: 'M4 12l16-8-6 16-2-7z', chevron: 'M9 5l7 7-7 7',
    battery: 'M3 8h15v8H3zM20 11v2', bell2: 'M6 16V11a6 6 0 1 1 12 0v5l2 2H4z', apps: 'M5 5h4v4H5zM15 5h4v4h-4zM5 15h4v4H5zM15 15h4v4h-4z',
    info: 'M12 21a9 9 0 1 0 0-18 9 9 0 0 0 0 18zM12 11v6M12 7.5h.01', heart: 'M12 20s-7-4.4-7-10a4 4 0 0 1 7-2.6A4 4 0 0 1 19 10c0 5.6-7 10-7 10z',
    steps: 'M8 4c2 0 3 2 3 5s-1 5-3 5-3-2-3-5 1-5 3-5zM16 10c2 0 3 2 3 5s-1 5-3 5-3-2-3-5 1-5 3-5z', sun: 'M12 17a5 5 0 1 0 0-10 5 5 0 0 0 0 10zM12 1v3M12 20v3M1 12h3M20 12h3M4.2 4.2l2.1 2.1M17.7 17.7l2.1 2.1M4.2 19.8l2.1-2.1M17.7 6.3l2.1-2.1',
    timer: 'M12 21a8 8 0 1 0 0-16 8 8 0 0 0 0 16zM12 9v4l2 2M9 2h6', search: 'M11 18a7 7 0 1 0 0-14 7 7 0 0 0 0 14zM20 20l-4-4', pin: 'M12 22s7-7 7-12a7 7 0 0 0-14 0c0 5 7 12 7 12zM12 12a2 2 0 1 0 0-4 2 2 0 0 0 0 4z',
    vol: 'M4 9v6h4l5 4V5L8 9z', plus: 'M12 5v14M5 12h14'
  };
  // The assistant's colours, as the app draws them (Face.kt).
  var THEMES = { aurora: ['#6C5CFF', '#2FC4C0', '#4F8DFF', '#E85A9E', '#FFB86B'], ocean: ['#1E6BFF', '#00C2D1', '#3FE0C5', '#0A4FD1'], sunset: ['#FF6B6B', '#FFA94D', '#FFD43B', '#F06595'],
    forest: ['#2B8A3E', '#69DB7C', '#20C997', '#94D82D'], neon: ['#FF00E5', '#00F0FF', '#7CFF00'], red: ['#E03131', '#FF6B6B', '#C92A2A', '#FF8787'],
    rose: ['#F783AC', '#E599F7', '#FFC9DE', '#DA77F2'], mono: ['#9AA0B4', '#E9ECF5', '#5C6275', '#C5CAD8'] };
  // Something the assistant's bubble wears, drawn in a 100 x 100 box over a face of radius 40 in the middle.
  var WEAR = {
    cat_ears: '<path d="M22 30 28 4 46 20z" fill="#2a2633"/><path d="M78 30 72 4 54 20z" fill="#2a2633"/><path d="M28 24 30 11 39 19z" fill="#f4a3c0"/><path d="M72 24 70 11 61 19z" fill="#f4a3c0"/>',
    bunny_ears: '<ellipse cx="36" cy="6" rx="8" ry="20" fill="#f1eef6"/><ellipse cx="64" cy="6" rx="8" ry="20" fill="#f1eef6"/><ellipse cx="36" cy="8" rx="4" ry="14" fill="#f4a3c0"/><ellipse cx="64" cy="8" rx="4" ry="14" fill="#f4a3c0"/>',
    crown: '<path d="M28 22 32 4 42 15 50 0 58 15 68 4 72 22z" fill="#ffd43b" stroke="#e0a800" stroke-width="2"/>',
    party_hat: '<path d="M38 20 52 -12 64 18z" fill="#ff6fa6"/><path d="M42 12 59 6M45 4 57 0" stroke="#ffd43b" stroke-width="3"/><circle cx="52" cy="-12" r="5" fill="#ffd43b"/>',
    witch_hat: '<path d="M22 22h56" stroke="#3b2a55" stroke-width="7" stroke-linecap="round"/><path d="M34 20 58 -14 66 20z" fill="#3b2a55"/>',
    santa_hat: '<path d="M26 22 50 -6 76 14 74 22z" fill="#e03131"/><rect x="22" y="16" width="56" height="9" rx="4" fill="#fff"/><circle cx="78" cy="12" r="6" fill="#fff"/>',
    halo: '<ellipse cx="50" cy="2" rx="22" ry="6" fill="none" stroke="#ffe066" stroke-width="4"/>',
    devil_horns: '<path d="M28 22 22 2 38 16z" fill="#e03131"/><path d="M72 22 78 2 62 16z" fill="#e03131"/>',
    headphones: '<path d="M14 54a36 36 0 0 1 72 0" fill="none" stroke="#2a2633" stroke-width="6"/><rect x="6" y="46" width="14" height="24" rx="6" fill="#2a2633"/><rect x="80" y="46" width="14" height="24" rx="6" fill="#2a2633"/>',
    bow: '<path d="M50 14 30 4v20zM50 14l20-10v20z" fill="#ff6fa6"/><circle cx="50" cy="14" r="5" fill="#e64980"/>',
    flower: '<g transform="translate(74 18)"><circle r="6" cx="0" cy="-8" fill="#ffc9de"/><circle r="6" cx="8" cy="0" fill="#ffc9de"/><circle r="6" cx="0" cy="8" fill="#ffc9de"/><circle r="6" cx="-8" cy="0" fill="#ffc9de"/><circle r="5" fill="#ffd43b"/></g>',
    glasses: '<circle cx="36" cy="46" r="11" fill="none" stroke="#1d1b24" stroke-width="4"/><circle cx="64" cy="46" r="11" fill="none" stroke="#1d1b24" stroke-width="4"/><path d="M47 46h6" stroke="#1d1b24" stroke-width="4"/>'
  };
  function faceSvg(look, size, mood) {
    var pal = THEMES[look.theme] || THEMES.aurora, id = 'sf' + Math.random().toString(36).slice(2, 8);
    var face = look.showFace === false ? '' : (mood === 'talk'
      ? '<ellipse cx="38" cy="46" rx="4.5" ry="6" fill="#fff"/><ellipse cx="62" cy="46" rx="4.5" ry="6" fill="#fff"/><ellipse class="sim-mouth" cx="50" cy="62" rx="7" ry="4" fill="#fff"/>'
      : '<ellipse cx="38" cy="46" rx="4.5" ry="6" fill="#fff"/><ellipse cx="62" cy="46" rx="4.5" ry="6" fill="#fff"/><path d="M41 60q9 7 18 0" fill="none" stroke="#fff" stroke-width="3.5" stroke-linecap="round"/><circle cx="31" cy="56" r="4" fill="#fff" opacity=".25"/><circle cx="69" cy="56" r="4" fill="#fff" opacity=".25"/>');
    var div = document.createElement('div');
    div.className = 'sim-face-blob';
    div.style.width = size + 'px'; div.style.height = size + 'px';
    div.innerHTML = '<svg viewBox="0 -16 100 116" width="100%" height="100%" aria-hidden="true" overflow="visible"><defs><radialGradient id="' + id + '" cx="35%" cy="30%" r="80%"><stop offset="0" stop-color="' + pal[1] + '"/><stop offset=".55" stop-color="' + pal[0] + '"/><stop offset="1" stop-color="' + (pal[2] || pal[0]) + '"/></radialGradient></defs>' +
      '<circle class="sim-blob" cx="50" cy="50" r="40" fill="url(#' + id + ')"/>' + face + (WEAR[look.accessory] || '') + '</svg>';
    return div;
  }
  function shortLabel(l) { l = l || ''; if (/^When /.test(l)) l = l.slice(5); return l.charAt(0).toUpperCase() + l.slice(1); }
  var APPS = [['Phone', 'phone', '#3c8d5a'], ['Messages', 'chat', '#3f6fd8'], ['Camera', 'camera', '#55585e'], ['Photos', 'photo', '#c9693f'],
    ['Clock', 'clock', '#3b4150'], ['Maps', 'map', '#2f8f86'], ['Music', 'music', '#b5476b'], ['Settings', 'gear', '#5b6270']];

  function now() { var d = new Date(); return ('0' + d.getHours()).slice(-2) + ':' + ('0' + d.getMinutes()).slice(-2); }
  function today() { return new Date().toLocaleDateString(undefined, { weekday: 'short', day: 'numeric', month: 'short' }); }

  // ------------------------------------------------------------------ frames: what an item draws over the screen
  function frameNode(f, frameBase, standIn) {
    var i = document.createElement('iframe');
    i.className = 'sim-frame';
    i.setAttribute('sandbox', 'allow-scripts');
    i.setAttribute('referrerpolicy', 'no-referrer');
    i.setAttribute('scrolling', 'no');
    i.setAttribute('tabindex', '-1');
    i.title = 'What it draws';
    i.width = f.w; i.height = f.h;
    if (f.url) i.src = (frameBase || '') + f.url;
    else i.srcdoc = inlinePage(f, standIn);
    return i;
  }
  function inlinePage(f, standIn) {
    var y = f.fit === 'hole' ? f.h / 2 : (f.lift || 0);
    var hole = f.area === 'camera' ? { x: f.w / 2, y: y, r: 12.3, left: W / 2 - f.w / 2, top: HOLE_Y - y } : null;
    var cfg = JSON.stringify({ html: f.html || '', script: f.script || '', pre: f.pre || [], sends: f.sends || [], hole: hole, screen: { w: W, h: H } })
      .replace(/</g, '\\u003c').replace(/>/g, '\\u003e').replace(/&/g, '\\u0026');
    return '<!doctype html><html><head><meta charset="utf-8"><style>html,body{margin:0;height:100%;background:transparent;overflow:hidden;font-family:system-ui,sans-serif;user-select:none}#user{position:fixed;inset:0}#fx{position:fixed;inset:0;width:100vw;height:100vh;pointer-events:none}</style></head>' +
      '<body><div id="user"></div><canvas id="fx"></canvas><script type="application/json" id="cfg">' + cfg + '</script>' + (standIn ? '<script>' + standIn.replace(/<\//g, '<\\/') + '</script>' : '<script src="' + standInUrl + '"></script>') + '</body></html>';
  }
  // Where a frame goes on the screen, in points.
  function place(node, f, w, h, shift) {
    w = w || f.w; h = h || f.h;
    node.width = w; node.height = h;
    node.style.width = w + 'px'; node.style.height = h + 'px';
    if (f.area !== 'camera') { node.style.left = '0px'; node.style.top = '0px'; return; }
    var top = f.fit === 'hole' ? HOLE_Y - f.h / 2 : HOLE_Y - (f.lift || 0);
    node.style.left = (W / 2 - w / 2 + (shift || 0)) + 'px';
    node.style.top = top + 'px';
  }

  // ------------------------------------------------------------------ the simulator
  function Sim(root, preview, opts) {
    this.root = root; this.p = preview; this.o = opts || {};
    this.speed = Math.max(0.25, Math.min(4, +this.o.speed || 1));
    this.variation = 0; this.scene = 0; this.step = 0; this.playing = false; this.timer = null;
    this.view = 'home'; this.pageScene = null; this.shade = false; this.notes = []; this.watchNotes = [];
    this.frames = {}; this.values = {}; this.openGroups = {}; this.wifi = true; this.bt = true; this.dnd = false; this.photos = 0; this.sent = []; this.calls = [];
    this.build();
    var first = this.scenes().findIndex(function (s) { return s.kind !== 'press'; });
    this.pick(first < 0 ? 0 : first, true);
    var self = this;
    this.clock = setInterval(function () { self.tick(); }, 15000);
    window.addEventListener('message', function (e) { self.onFrame(e); });
  }
  Sim.prototype.scenes = function () {
    return this.variation === 0 ? this.p.scenes : ((this.p.variations || [])[this.variation - 1] || {}).scenes || [];
  };
  Sim.prototype.cur = function () { return this.scenes()[this.scene] || null; };

  Sim.prototype.build = function () {
    var self = this, p = this.p;
    this.root.textContent = '';
    this.root.classList.add('sim');
    if (p.summary && p.summary.length) {
      var sum = el('div', 'sim-sum');
      p.summary.forEach(function (l) { sum.appendChild(el('p', null, l)); });
      this.root.appendChild(sum);
    }
    var row = el('div', 'sim-row');
    var devices = el('div', 'sim-devices');
    devices.appendChild(this.buildPhone());
    if (this.hasZoom()) devices.appendChild(this.buildZoom());
    if (p.watch) devices.appendChild(this.buildWatch());
    row.appendChild(devices);
    row.appendChild(this.buildSide());
    this.root.appendChild(row);
    if (this.o.compact) return;
    var fine = el('p', 'sim-fine', 'Simulated with sample data. The phone works: open apps, pull down from the top, change its settings in Settings, hold the side button, go home with the bar at the bottom.' + (p.partial ? ' Some steps are not shown.' : ''));
    this.root.appendChild(fine);
    this.root.addEventListener('keydown', function (e) {
      if (e.target.closest && e.target.closest('input,textarea')) return;
      if (e.key === 'ArrowRight') { self.next(); e.preventDefault(); }
      else if (e.key === 'ArrowLeft') { self.prev(); e.preventDefault(); }
      else if (e.key === 'Escape') { self.back(); }
    });
  };

  Sim.prototype.buildPhone = function () {
    var self = this;
    var fig = el('figure', 'sim-dev');
    var body = el('div', 'sim-phone');
    var power = el('button', 'sim-key sim-key-power'); power.type = 'button'; power.setAttribute('aria-label', 'Side button: press to turn the screen off or on, hold for the assistant');
    var up = el('button', 'sim-key sim-key-up'); up.type = 'button'; up.setAttribute('aria-label', 'Volume up');
    var down = el('button', 'sim-key sim-key-down'); down.type = 'button'; down.setAttribute('aria-label', 'Volume down');
    var held = null, longDone = false;
    power.addEventListener('pointerdown', function () { longDone = false; held = setTimeout(function () { longDone = true; self.assist(); }, 550); });
    power.addEventListener('pointerup', function () { clearTimeout(held); if (!longDone) self.screenOff(!self.off); });
    power.addEventListener('pointerleave', function () { clearTimeout(held); });
    up.addEventListener('click', function () { self.volume(1); });
    down.addEventListener('click', function () { self.volume(-1); });
    body.appendChild(power); body.appendChild(up); body.appendChild(down);
    var screen = el('div', 'sim-screen');
    var vp = el('div', 'sim-vp');
    this.vp = vp;
    // Home
    var home = el('div', 'sim-home');
    var wid = el('div', 'sim-widget');
    this.homeTime = el('p', 'sim-big', now());
    this.homeDate = el('p', 'sim-date', today());
    wid.appendChild(this.homeDate); wid.appendChild(this.homeTime);
    home.appendChild(wid);
    this.placeCard = el('div', 'sim-place');
    home.appendChild(this.placeCard);
    var grid = el('div', 'sim-grid');
    APPS.forEach(function (a) { grid.appendChild(self.appIcon(a[0], a[1], a[2], function () { self.openApp(a[0], a[1], a[2]); })); });
    grid.appendChild(this.appIcon(this.o.name || 'Autom8', 'bolt', '#14161b', function () { self.openItem(); }, true));
    home.appendChild(grid);
    var dock = el('div', 'sim-dock');
    [['Phone', 'phone', '#3c8d5a'], ['Messages', 'chat', '#3f6fd8'], ['Browser', 'web', '#3d7bd9'], ['Mail', 'mail', '#c4473b'], ['Camera', 'camera', '#55585e']].forEach(function (a) {
      dock.appendChild(self.appIcon(null, a[1], a[2], function () { self.openApp(a[0], a[1], a[2]); }));
    });
    home.appendChild(dock);
    vp.appendChild(home);
    this.home = home;
    // An app or the item's page
    this.app = el('div', 'sim-app');
    vp.appendChild(this.app);
    // Over everything the item puts on the screen
    this.layer = el('div', 'sim-layer'); vp.appendChild(this.layer);
    this.torch = el('div', 'sim-torch'); vp.appendChild(this.torch);
    this.edge = el('div', 'sim-edge'); vp.appendChild(this.edge);
    this.fx = el('div', 'sim-fx'); vp.appendChild(this.fx);
    this.heads = el('div', 'sim-heads'); vp.appendChild(this.heads);
    this.toast = el('p', 'sim-toast'); vp.appendChild(this.toast);
    this.say = el('div', 'sim-say'); vp.appendChild(this.say);
    this.dialog = el('div', 'sim-dialog'); vp.appendChild(this.dialog);
    this.call = el('div', 'sim-call'); vp.appendChild(this.call);
    this.floatEl = el('div', 'sim-float'); vp.appendChild(this.floatEl);
    this.volEl = el('div', 'sim-vol'); this.volEl.appendChild(svg(ICON.vol, 16)); this.volBar = el('i'); var vt = el('span'); vt.appendChild(this.volBar); this.volEl.appendChild(vt); vp.appendChild(this.volEl);
    this.offEl = el('div', 'sim-off'); this.offTime = el('p', null, now()); this.offEl.appendChild(this.offTime); this.offEl.appendChild(el('p', 'sim-dim', today()));
    this.offEl.addEventListener('click', function (e) { e.stopPropagation(); self.screenOff(false); });
    // Status bar and the shade pulled down from it
    var bar = el('div', 'sim-status');
    this.barTime = el('span', 'sim-time', now());
    var icons = el('span', 'sim-icons');
    this.bell = svg(ICON.bell, 13); this.bell.classList.add('sim-bell');
    icons.appendChild(this.bell); icons.appendChild(svg(ICON.wifi, 13));
    var batt = el('span', 'sim-batt'); batt.appendChild(el('i')); icons.appendChild(batt); icons.appendChild(el('span', null, '80%'));
    bar.appendChild(this.barTime); bar.appendChild(icons);
    vp.appendChild(bar);
    this.shadeEl = this.buildShade(); vp.appendChild(this.shadeEl);
    vp.appendChild(this.offEl);
    vp.appendChild(el('i', 'sim-hole'));
    // Gesture bar: home
    var nav = el('button', 'sim-nav'); nav.type = 'button'; nav.setAttribute('aria-label', 'Home');
    nav.appendChild(el('i'));
    nav.addEventListener('click', function () { self.goHome(); });
    vp.appendChild(nav);
    // Pull down from the top for the shade, up to close it
    var start = null;
    vp.addEventListener('pointerdown', function (e) { start = { y: e.clientY, top: self.local(e).y }; });
    vp.addEventListener('pointerup', function (e) {
      if (!start) return;
      var dy = e.clientY - start.y; var top = start.top; start = null;
      if (!self.shade && top < 60 && dy > 25) self.openShade(true);
      else if (self.shade && dy < -25) self.openShade(false);
    });
    bar.addEventListener('click', function () { self.openShade(!self.shade); });
    screen.appendChild(vp);
    body.appendChild(screen);
    fig.appendChild(body);
    fig.appendChild(el('figcaption', null, 'Phone'));
    this.phone = body; this.screen = screen;
    var fit = function () { var k = screen.clientWidth / W; vp.style.transform = 'scale(' + k + ')'; self.k = k; };
    if (window.ResizeObserver) new ResizeObserver(fit).observe(screen); else window.addEventListener('resize', fit);
    setTimeout(fit, 0);
    return fig;
  };
  Sim.prototype.local = function (e) {
    var r = this.vp.getBoundingClientRect(), k = this.k || 1;
    return { x: (e.clientX - r.left) / k, y: (e.clientY - r.top) / k };
  };
  Sim.prototype.appIcon = function (label, icon, colour, onClick, mine) {
    var b = el('button', 'sim-icon' + (mine ? ' sim-mine' : '')); b.type = 'button';
    var tile = el('span', 'sim-tile'); tile.style.background = colour; tile.appendChild(svg(ICON[icon], 26));
    b.appendChild(tile);
    if (label) b.appendChild(el('span', 'sim-label', label)); else b.setAttribute('aria-label', 'App');
    if (label) b.setAttribute('aria-label', label);
    b.addEventListener('click', function (e) { e.stopPropagation(); onClick(); });
    return b;
  };
  Sim.prototype.buildShade = function () {
    var self = this;
    var s = el('div', 'sim-shade');
    var top = el('div', 'sim-shade-top');
    top.appendChild(el('p', 'sim-shade-time', now()));
    top.appendChild(el('p', 'sim-shade-date', today()));
    s.appendChild(top);
    var tiles = el('div', 'sim-tiles');
    this.tiles = {};
    [['Wi-Fi', 'wifi', true], ['Bluetooth', 'bt', true], ['Torch', 'torch', false], ['Do not disturb', 'moon', false], ['Auto-rotate', 'rotate', false], [this.o.name || 'Autom8', 'bolt', false]].forEach(function (t) {
      var b = el('button', 'sim-qs' + (t[2] ? ' on' : '')); b.type = 'button';
      b.appendChild(svg(ICON[t[1]], 18)); b.appendChild(el('span', null, t[0]));
      b.addEventListener('click', function (e) { e.stopPropagation(); self.tile(t[1]); });
      tiles.appendChild(b); self.tiles[t[1]] = b;
    });
    s.appendChild(tiles);
    this.noteList = el('div', 'sim-notes');
    s.appendChild(this.noteList);
    var close = el('button', 'sim-shade-close'); close.type = 'button'; close.setAttribute('aria-label', 'Close'); close.appendChild(el('i'));
    close.addEventListener('click', function (e) { e.stopPropagation(); self.openShade(false); });
    s.appendChild(close);
    return s;
  };
  Sim.prototype.buildZoom = function () {
    var fig = el('figure', 'sim-dev sim-dev-zoom');
    var z = el('div', 'sim-zoom');
    this.zoomVp = el('div', 'sim-zoom-vp');
    this.zoomVp.appendChild(el('i', 'sim-hole'));
    this.zoomLayer = el('div', 'sim-layer');
    this.zoomVp.appendChild(this.zoomLayer);
    z.appendChild(this.zoomVp);
    fig.appendChild(z);
    fig.appendChild(el('figcaption', null, 'Around the camera'));
    return fig;
  };
  Sim.prototype.hasZoom = function () { return (this.p.frames || []).some(function (f) { return f && f.zoom; }); };
  Sim.prototype.buildWatch = function () {
    var self = this;
    var fig = el('figure', 'sim-dev');
    var w = el('div', 'sim-watch');
    w.appendChild(el('i', 'sim-strap sim-strap-top'));
    w.appendChild(el('i', 'sim-strap sim-strap-bottom'));
    var c = el('div', 'sim-case');
    var crown = el('button', 'sim-crown'); crown.type = 'button'; crown.setAttribute('aria-label', 'Watch button');
    crown.addEventListener('click', function () { clearInterval(self.watchTimer); self.watchView = self.watchView === 'face' ? 'apps' : 'face'; self.drawWatch(); });
    c.appendChild(crown);
    var face = el('div', 'sim-face');
    face.addEventListener('click', function (e) { if (e.target.closest('button')) return; if (self.watchView === 'face' || self.watchView === 'now') { self.watchView = 'apps'; self.drawWatch(); } });
    this.watchFace = face;
    c.appendChild(face);
    w.appendChild(c);
    fig.appendChild(w);
    fig.appendChild(el('figcaption', null, 'Watch'));
    this.watch = c; this.watchView = 'face';
    return fig;
  };
  Sim.prototype.buildSide = function () {
    var self = this;
    var side = el('div', 'sim-side');
    this.menu = el('div', 'sim-menu');
    side.appendChild(this.menu);
    this.when = el('p', 'sim-when');
    side.appendChild(this.when);
    this.stepList = el('ol', 'sim-steps');
    if (this.o.compact) this.stepList.classList.add('sim-steps-one');   // compact: only the step that is playing, under the phone
    this.stepList.setAttribute('aria-live', 'polite');
    side.appendChild(this.stepList);
    this.hint = el('p', 'sim-hint');
    side.appendChild(this.hint);
    var ctl = el('div', 'sim-ctl');
    function btn(icon, label, fn) { var b = el('button', 'sim-btn'); b.type = 'button'; b.setAttribute('aria-label', label); b.title = label; b.appendChild(svg(ICON[icon], 18)); b.addEventListener('click', fn); ctl.appendChild(b); return b; }
    btn('prev', 'Previous step', function () { self.prev(); });
    this.playBtn = btn('pause', 'Pause', function () { self.toggle(); });
    btn('next', 'Next step', function () { self.next(); });
    btn('again', 'Play again', function () { self.pick(self.scene, true); });
    side.appendChild(ctl);
    this.ctl = ctl;
    this.drawChips();
    return side;
  };
  Sim.prototype.hasSettings = function () { return (this.p.settings || []).length > 0 || (this.p.variations || []).length > 0; };
  // Beside the phone: what can be played, in groups, and the item's settings.
  Sim.prototype.drawChips = function () {
    var self = this, list = this.scenes(), LIMIT = 4;
    this.menu.textContent = '';
    var shown = list.filter(function (s) { return s.kind !== 'press'; }).length;
    [['When', ['trigger', 'start']], ['Pages', ['page']]].forEach(function (g) {
      var rows = [];
      list.forEach(function (s, i) { if (g[1].indexOf(s.kind) >= 0) rows.push([s, i]); });
      if (!rows.length || (shown < 2 && !self.hasSettings())) return;
      var box = el('div', 'sim-group');
      box.appendChild(el('p', 'sim-l', g[0] === 'Pages' ? (rows.some(function (r) { return r[0].page && r[0].page.float; }) ? 'Opens' : 'Pages') : 'When'));
      var opts = el('div', 'sim-opts'), open = self.openGroups[g[0]], hidden = 0;
      rows.forEach(function (r, n) {
        var on = r[1] === self.scene;
        var b = el('button', 'sim-opt' + (on ? ' on' : '')); b.type = 'button'; b.setAttribute('aria-pressed', on);
        b.appendChild(el('span', null, g[0] === 'When' ? shortLabel(r[0].label) : r[0].label));
        if (r[0].steps && r[0].steps.length) b.appendChild(el('small', null, r[0].steps.length + (r[0].steps.length === 1 ? ' step' : ' steps')));
        if (n >= LIMIT && !open && !on) { b.hidden = true; hidden++; }
        b.addEventListener('click', function () { self.pick(r[1], true); });
        opts.appendChild(b);
      });
      box.appendChild(opts);
      if (hidden) {
        var more = el('button', 'sim-more', 'Show ' + hidden + ' more'); more.type = 'button';
        more.addEventListener('click', function () { self.openGroups[g[0]] = true; self.drawChips(); });
        box.appendChild(more);
      }
      self.menu.appendChild(box);
    });
    if (this.hasSettings()) {
      var box = el('div', 'sim-group');
      box.appendChild(el('p', 'sim-l', 'Settings'));
      var v = this.variation ? (this.p.variations || [])[this.variation - 1] : null;
      var b = el('button', 'sim-opt sim-opt-set'); b.type = 'button';
      b.appendChild(el('span', null, v ? v.label : 'As it comes'));
      b.appendChild(el('small', null, 'Change on the phone'));
      b.addEventListener('click', function () { self.openSettings(); });
      box.appendChild(b);
      if (v) {
        var r = el('button', 'sim-more', 'Back to as it comes'); r.type = 'button';
        r.addEventListener('click', function () { self.values = {}; self.useVariation(0); });
        r.textContent = 'Back to as it comes';
        box.appendChild(r);
      }
      this.menu.appendChild(box);
    }
    this.menu.hidden = !this.menu.children.length;
  };
  // Plays the same moment with other settings.
  Sim.prototype.useVariation = function (n, stay) {
    var label = (this.cur() || {}).label;
    this.variation = n;
    var list = this.scenes(), idx = 0;
    for (var i = 0; i < list.length; i++) if (list[i].label === label) { idx = i; break; }
    this.pick(idx, !stay);
    if (stay) this.openSettings(true);
  };

  // ------------------------------------------------------------------ playing a scene
  Sim.prototype.pick = function (i, play) {
    this.stop();
    this.scene = i; this.step = 0;
    this.reset();
    var sc = this.cur();
    this.drawChips();
    this.when.textContent = sc ? sc.label : '';
    this.stepList.textContent = '';
    var self = this;
    (sc && sc.steps || []).forEach(function (s, n) {
      var li = el('li', s.kind === 'wait' ? 'sim-step-wait' : null);
      li.value = n + 1;
      if (self.o.compact) li.appendChild(el('span', 'sim-of', (n + 1) + ' of ' + sc.steps.length + '  '));
      li.appendChild(el('span', null, s.line || s.title || s.kind));
      if (s.times) li.appendChild(el('span', 'sim-x', ' ' + s.times + ' times'));
      li.addEventListener('click', function () { self.stop(); self.seek(n + 1); });
      self.stepList.appendChild(li);
    });
    if (sc && sc.page) { this.showPage(sc); }
    var any = sc && sc.steps && sc.steps.length;
    this.hint.textContent = !sc ? '' : any ? '' : sc.page && sc.page.float ? 'It floats over whatever app is open. Tap the bubble to open it, drag it anywhere, and hold the side button to bring it back.'
      : sc.page ? (this.pressable(sc) ? 'Press a button on the page to see what it does.' : 'This is how it looks in the app.') : 'Nothing else happens.';
    this.ctl.hidden = !any;
    this.frameState(0);
    if (any && play) this.play();
  };
  Sim.prototype.pressable = function (sc) {
    var found = false;
    (sc.page.elements || []).forEach(function (e) { if (e.press) found = true; (e.rows || []).forEach(function (r) { if (r.press) found = true; }); });
    return found;
  };
  Sim.prototype.reset = function () {
    this.notes = []; this.watchNotes = []; this.watchView = 'face'; this.sent = []; this.calls = []; this.floatTalk = [];
    this.shade = false; this.shadeEl.classList.remove('on');
    ['heads', 'fx', 'say', 'dialog', 'call'].forEach(function (k) { this[k].textContent = ''; this[k].classList.remove('on'); }, this);
    this.toast.classList.remove('on'); this.torch.classList.remove('on'); this.edge.classList.remove('on');
    if (this.tiles) this.tiles.torch.classList.remove('on');
    this.hideFloat(); this.screenOff(false);
    this.phone.classList.remove('sim-buzz');
    if (this.watch) this.watch.classList.remove('sim-buzz');
    this.goHome(true);
    this.drawNotes(); this.drawWatch();
  };
  Sim.prototype.play = function () {
    var self = this, sc = this.cur();
    if (!sc || !sc.steps) return;
    this.playing = true; this.playIcon();
    var go = function () {
      if (!self.playing) return;
      if (self.step >= sc.steps.length) { self.playing = false; self.playIcon(); return; }
      self.seek(self.step + 1, true);
      var s = sc.steps[self.step - 1];
      // Steps that show nothing on the screen pass quickly; opts.speed makes the whole run faster (2 = twice as fast).
      var quiet = s && (s.kind === 'do' || s.kind === 'redraw' || s.kind === 'undraw');
      var wait = s && s.kind === 'wait' ? 1500 : s && s.kind === 'vibrate' ? Math.max(STEP_MS, Math.min(4000, (s.ms || 0) + 600)) : quiet ? QUIET_MS : STEP_MS;
      self.timer = setTimeout(go, wait / self.speed);
    };
    this.timer = setTimeout(go, 300 / this.speed);
  };
  Sim.prototype.stop = function () { this.playing = false; clearTimeout(this.timer); this.playIcon(); };
  Sim.prototype.toggle = function () {
    var sc = this.cur();
    if (this.playing) this.stop();
    else { if (sc && this.step >= (sc.steps || []).length) this.pick(this.scene, true); else this.play(); }
  };
  Sim.prototype.playIcon = function () {
    if (!this.playBtn) return;
    this.playBtn.textContent = '';
    this.playBtn.appendChild(svg(this.playing ? ICON.pause : ICON.play, 18));
    this.playBtn.setAttribute('aria-label', this.playing ? 'Pause' : 'Play');
    this.playBtn.title = this.playing ? 'Pause' : 'Play';
  };
  Sim.prototype.next = function () { this.stop(); var sc = this.cur(); if (sc && this.step < (sc.steps || []).length) this.seek(this.step + 1, true); };
  Sim.prototype.prev = function () { this.stop(); if (this.step > 0) this.seek(this.step - 1); };
  // Shows the scene as it is after step n: steps before it are replayed quietly, the last one is acted out.
  Sim.prototype.seek = function (n, animate) {
    var sc = this.cur(); if (!sc) return;
    if (n < this.step || !animate) { var keep = n; this.step = 0; this.reset(); if (sc.page) this.showPage(sc); for (var i = 1; i <= keep; i++) this.act(sc.steps[i - 1], i === keep && animate); this.step = keep; }
    else { this.act(sc.steps[n - 1], true); this.step = n; }
    var items = this.stepList.children;
    for (var j = 0; j < items.length; j++) { items[j].classList.toggle('done', j < this.step - 1); items[j].classList.toggle('now', j === this.step - 1); }
    this.frameState(this.step);
  };
  Sim.prototype.act = function (s, loud) {
    if (!s) return;
    var self = this, k = s.kind, watch = s.device !== undefined;
    if (watch) { this.onWatch(s, loud); return; }
    if (k === 'notify') { this.notes.unshift(s); this.drawNotes(); if (loud) this.headsUp(this.noteCard(s, true)); }
    else if (k === 'toast') { if (loud) this.showToast(s.text); }
    else if (k === 'vibrate') { if (loud) this.buzz(this.phone, s.ms); }
    else if (k === 'message' || k === 'email') { this.sent.push(s); if (loud) this.headsUp(this.sentCard(s)); }
    else if (k === 'call') { this.calls.unshift(s.to || 'A contact'); if (loud) this.showCall(s.to); }
    else if (k === 'speak') { if (loud) this.showSay(s.text); }
    else if (k === 'sound') { if (loud) this.showToast('\u266A ' + (s.text || 'A sound plays')); }
    else if (k === 'open') { this.openApp(s.text || 'An app', 'web', '#4a5160', !loud); }
    else if (k === 'ask') { if (loud) this.showDialog(s.text); }
    else if (k === 'flash') { var on = s.text !== 'off'; this.torch.classList.toggle('on', on); this.tiles.torch.classList.toggle('on', on); }
    else if (k === 'effect') { if (loud) this.showEffect(s); }
    else if (k === 'edge') { if (loud) { this.edge.className = 'sim-edge on' + (s.text ? ' sim-edge-' + s.text : ''); if (s.colours) this.edge.style.borderImage = 'linear-gradient(135deg,' + s.colours.join(',') + ') 1'; setTimeout(function () { self.edge.classList.remove('on'); }, 2600); } }
  };

  // ------------------------------------------------------------------ what the item draws, by step
  Sim.prototype.frameState = function (n) {
    var sc = this.cur(), want = {}, self = this;
    (sc && sc.screen || []).forEach(function (e) {
      var at = e.at || 0, gone = e.gone || 0;
      if (at <= n && (!gone || gone > n)) want[e.frame] = true;
    });
    Object.keys(this.frames).forEach(function (k) { if (!want[k]) { self.frames[k].forEach(function (x) { x.node.remove(); }); delete self.frames[k]; } });
    Object.keys(want).forEach(function (k) {
      if (self.frames[k]) return;
      var f = (self.p.frames || [])[k]; if (!f) return;
      var list = [];
      var main = frameNode(f, self.o.frameBase, self.o.standIn); place(main, f); self.layer.appendChild(main); list.push({ node: main, f: f });
      if (f.zoom && self.zoomLayer) { var z = frameNode(f, self.o.frameBase, self.o.standIn); place(z, f); self.zoomLayer.appendChild(z); list.push({ node: z, f: f }); }
      self.frames[k] = list;
    });
    this.fitZoom();
  };
  // The enlarged view fits what is drawn around the camera now, however wide it has grown.
  Sim.prototype.fitZoom = function () {
    if (!this.zoomVp) return;
    var self = this, wide = 0;
    Object.keys(this.frames).forEach(function (k) { self.frames[k].forEach(function (x) { if (x.f.area === 'camera') wide = Math.max(wide, x.w || x.f.w); }); });
    var zoom = Math.max(1.2, Math.min(3, 140 / Math.max(1, wide + 8)));
    this.zoomVp.style.transform = 'translate(-50%, -' + HOLE_Y * zoom + 'px) scale(' + zoom + ')';
  };
  // A frame asked for something of its window.
  Sim.prototype.onFrame = function (e) {
    var m = e.data; if (!m || m.autom8sim !== 1) return;
    var self = this;
    Object.keys(this.frames).forEach(function (k) {
      self.frames[k].forEach(function (x) {
        if (x.node.contentWindow !== e.source) return;
        if (m.type === 'resize' && x.f.area === 'camera' && m.w > 0 && m.h > 0) { x.w = Math.min(2400, m.w); place(x.node, x.f, x.w, Math.min(2400, m.h), m.shift); self.fitZoom(); }
        else if (m.type === 'close') x.node.style.visibility = 'hidden';
        else if (m.type === 'haptic') self.buzz(self.phone, 60);
      });
    });
  };

  // ------------------------------------------------------------------ the phone's own screens
  Sim.prototype.goHome = function (quiet) {
    this.view = 'home'; this.stack = [];
    clearInterval(this.appTimer);
    this.app.classList.remove('on'); this.app.textContent = '';
    this.home.classList.remove('away');
    this.drawPlace();
  };
  Sim.prototype.back = function () {
    if (this.shade) { this.openShade(false); return; }
    if (this.dialog.classList.contains('on')) { this.dialog.classList.remove('on'); return; }
    if (this.floatOpen === 'panel') { this.floatTo('bubble'); return; }
    if (this.stack && this.stack.length) { var f = this.stack.pop(); f(); return; }
    if (this.view !== 'home') this.goHome();
  };
  Sim.prototype.openShade = function (on) { this.shade = on; this.shadeEl.classList.toggle('on', on); if (on) this.drawNotes(); };
  Sim.prototype.appBar = function (title, colour) {
    var self = this;
    var bar = el('div', 'sim-appbar');
    if (colour) bar.style.background = colour;
    var b = el('button', 'sim-back'); b.type = 'button'; b.setAttribute('aria-label', 'Back'); b.appendChild(svg(ICON.back, 20));
    b.addEventListener('click', function (e) { e.stopPropagation(); self.back(); });
    bar.appendChild(b);
    bar.appendChild(el('p', 'sim-apptitle', title));
    return bar;
  };
  // A screen of an app: the bar with its title and a body. `sub` keeps where it came from, for Back.
  Sim.prototype.screen_ = function (title, colour, sub, quiet) {
    var self = this;
    if (sub && this.view !== 'home') { var was = this.app.cloneNode(false), kids = Array.prototype.slice.call(this.app.childNodes); this.stack.push(function () { self.app.textContent = ''; kids.forEach(function (k) { self.app.appendChild(k); }); }); void was; }
    else this.stack = [];
    clearInterval(this.appTimer);
    this.view = 'app';
    this.app.textContent = '';
    this.app.appendChild(this.appBar(title, colour));
    var body = el('div', 'sim-appbody');
    this.app.appendChild(body);
    this.app.classList.add('on'); this.home.classList.add('away');
    if (!quiet && !sub) { this.app.classList.remove('sim-rise'); void this.app.offsetWidth; this.app.classList.add('sim-rise'); }
    return body;
  };
  Sim.prototype.openApp = function (name, icon, colour, quiet) {
    var make = this['app' + name];
    if (typeof make === 'function') { make.call(this, this.screen_(name, null, false, quiet), quiet); return; }
    var body = this.screen_(name, colour, false, quiet);
    body.classList.add('sim-splash');
    var t = el('span', 'sim-tile sim-tile-big'); t.style.background = colour; t.appendChild(svg(ICON[icon] || ICON.web, 40));
    body.appendChild(t);
    body.appendChild(el('p', 'sim-apptitle', name));
    body.appendChild(el('p', 'sim-dim', 'Opens here'));
  };
  function row(title, detail, right, onClick) {
    var r = el(onClick ? 'button' : 'div', 'sim-set-row'); if (onClick) r.type = 'button';
    var t = el('span'); t.appendChild(el('span', null, title)); if (detail) t.appendChild(el('small', null, detail));
    r.appendChild(t);
    if (right) r.appendChild(typeof right === 'string' ? el('b', null, right) : right);
    if (onClick) r.addEventListener('click', function (e) { e.stopPropagation(); onClick(e); });
    return r;
  }
  function toggle(on, fn) {
    var t = el('i', 'sim-tog' + (on ? ' on' : ''));
    t.setAttribute('role', 'switch'); t.setAttribute('aria-checked', on);
    t.addEventListener('click', function (e) { e.stopPropagation(); on = !on; t.classList.toggle('on', on); t.setAttribute('aria-checked', on); fn(on); });
    return t;
  }
  function tabs(body, names, draw) {
    var bar = el('div', 'sim-tabs'), box = el('div', 'sim-tabbox');
    names.forEach(function (n, i) {
      var b = el('button', i === 0 ? 'on' : null, n); b.type = 'button';
      b.addEventListener('click', function (e) { e.stopPropagation(); Array.prototype.forEach.call(bar.children, function (x) { x.classList.remove('on'); }); b.classList.add('on'); box.textContent = ''; draw(n, box); });
      bar.appendChild(b);
    });
    body.appendChild(bar); body.appendChild(box); draw(names[0], box);
  }
  function field(placeholder, onEnter) {
    var f = el('form', 'sim-field'), i = el('input'); i.placeholder = placeholder; i.maxLength = 200; i.autocomplete = 'off';
    var go = el('button'); go.type = 'submit'; go.setAttribute('aria-label', 'Send'); go.appendChild(svg(ICON.send, 18));
    f.appendChild(i); f.appendChild(go);
    f.addEventListener('submit', function (e) { e.preventDefault(); var t = i.value.trim(); if (t) { i.value = ''; onEnter(t); } });
    f.addEventListener('click', function (e) { e.stopPropagation(); });
    return f;
  }
  Sim.prototype.appPhone = function (body) {
    var self = this;
    tabs(body, ['Keypad', 'Recents', 'Contacts'], function (t, box) {
      if (t === 'Keypad') {
        var shown = el('p', 'sim-dial', ''), keys = el('div', 'sim-keys');
        box.appendChild(shown);
        '123456789*0#'.split('').forEach(function (k) { var b = el('button', null, k); b.type = 'button'; b.addEventListener('click', function (e) { e.stopPropagation(); if (shown.textContent.length < 15) shown.textContent += k; }); keys.appendChild(b); });
        box.appendChild(keys);
        var call = el('button', 'sim-callbtn'); call.type = 'button'; call.setAttribute('aria-label', 'Call'); call.appendChild(svg(ICON.phone, 26));
        call.addEventListener('click', function (e) { e.stopPropagation(); if (shown.textContent) { self.calls.unshift(shown.textContent); self.showCall(shown.textContent); } });
        box.appendChild(call);
      } else if (t === 'Recents') {
        self.calls.forEach(function (c) { box.appendChild(row(c, 'Just now', null, function () { self.showCall(c); })); });
        box.appendChild(row('Sam', 'Yesterday, 18:20', null, function () { self.showCall('Sam'); }));
        box.appendChild(row('Mum', 'Monday', null, function () { self.showCall('Mum'); }));
      } else {
        ['Alex', 'Mum', 'Sam', 'Work'].forEach(function (c) { var a = el('span', 'sim-av', c.charAt(0)); box.appendChild(row(c, null, a, function () { self.showCall(c); })); });
      }
    });
  };
  Sim.prototype.appMessages = function (body) {
    var self = this, threads = [{ to: 'Sam', msgs: [{ from: 'them', text: 'Running late, there in ten.' }] }, { to: 'Mum', msgs: [{ from: 'them', text: 'Call me when you can' }] }];
    this.sent.forEach(function (s) { if (s.kind !== 'email') { var t = threads.filter(function (x) { return x.to === (s.to || 'A contact'); })[0]; if (!t) { t = { to: s.to || 'A contact', msgs: [] }; threads.unshift(t); } t.msgs.push({ from: 'me', text: s.text }); } });
    threads.forEach(function (t) {
      var last = t.msgs[t.msgs.length - 1];
      body.appendChild(row(t.to, (last.from === 'me' ? 'You: ' : '') + last.text, el('span', 'sim-av', t.to.charAt(0)), function () {
        var b = self.screen_(t.to, null, true), chat = el('div', 'sim-chat');
        t.msgs.forEach(function (m) { chat.appendChild(el('p', 'sim-msg sim-msg-' + m.from, m.text)); });
        b.appendChild(chat);
        self.app.appendChild(field('Message', function (text) { t.msgs.push({ from: 'me', text: text }); chat.appendChild(el('p', 'sim-msg sim-msg-me', text)); b.scrollTop = 1e5; }));
      }));
    });
  };
  Sim.prototype.appMail = function (body) {
    var self = this, mails = [{ from: 'Sam', subject: 'Sample subject', text: 'Sample email text.' }, { from: 'Bank', subject: 'Your statement is ready', text: 'Sign in to see it.' }];
    this.sent.forEach(function (s) { if (s.kind === 'email') mails.unshift({ from: 'To ' + (s.to || 'a contact'), subject: s.subject || '(no subject)', text: s.text }); });
    mails.forEach(function (m) { body.appendChild(row(m.from, m.subject, null, function () { var b = self.screen_(m.subject, null, true); b.appendChild(el('p', 'sim-dim', m.from)); b.appendChild(el('p', 'sim-text sim-mailtext', m.text)); })); });
  };
  Sim.prototype.appCamera = function (body) {
    var self = this;
    body.classList.add('sim-cam');
    var view = el('div', 'sim-view'); body.appendChild(view);
    body.appendChild(el('p', 'sim-cam-modes', 'Video    PHOTO    Portrait'));
    var shot = el('button', 'sim-shutter'); shot.type = 'button'; shot.setAttribute('aria-label', 'Take a photo');
    shot.addEventListener('click', function (e) { e.stopPropagation(); self.photos++; view.classList.remove('sim-snap'); void view.offsetWidth; view.classList.add('sim-snap'); self.showToast('Saved to Photos'); });
    body.appendChild(shot);
  };
  Sim.prototype.appPhotos = function (body) {
    var self = this, grid = el('div', 'sim-photos'), n = 12 + this.photos;
    for (var i = 0; i < n; i++) {
      (function (i) {
        var t = el('button', 'sim-ph'); t.type = 'button';
        t.style.background = 'linear-gradient(' + (i * 47 % 360) + 'deg, hsl(' + (i * 67 % 360) + ' 45% 40%), hsl(' + ((i * 67 + 60) % 360) + ' 50% 22%))';
        t.addEventListener('click', function (e) { e.stopPropagation(); var b = self.screen_(i < self.photos ? 'Just now' : 'Photo', null, true); var big = el('div', 'sim-ph sim-ph-big'); big.style.background = t.style.background; b.appendChild(big); });
        grid.appendChild(t);
      })(i);
    }
    body.appendChild(grid);
  };
  Sim.prototype.appClock = function (body) {
    var self = this;
    tabs(body, ['Alarm', 'Timer', 'Stopwatch'], function (t, box) {
      clearInterval(self.appTimer);
      if (t === 'Alarm') {
        [['07:00', 'Weekdays', true], ['08:30', 'Weekends', false], ['22:00', 'Wind down', false]].forEach(function (a) { var r = row(a[0], a[1], toggle(a[2], function () {})); r.classList.add('sim-alarm'); box.appendChild(r); });
      } else {
        var big = el('p', 'sim-clockbig', t === 'Timer' ? '05:00' : '00:00.0'), left = t === 'Timer' ? 300 : 0, running = false, started = 0, ctl = el('div', 'sim-clockctl');
        box.appendChild(big);
        var go = el('button', 'sim-button', 'Start'); go.type = 'button';
        var reset = el('button', 'sim-button sim-button-plain', 'Reset'); reset.type = 'button';
        function show(sec) { var m = Math.floor(sec / 60), x = sec % 60; big.textContent = ('0' + m).slice(-2) + ':' + (t === 'Timer' ? ('0' + Math.ceil(x) % 60).slice(-2) : ('0' + x.toFixed(1)).slice(-4)); }
        go.addEventListener('click', function (e) {
          e.stopPropagation(); running = !running; go.textContent = running ? 'Pause' : 'Start';
          clearInterval(self.appTimer);
          if (!running) return;
          started = Date.now();
          var base = left;
          self.appTimer = setInterval(function () {
            var d = (Date.now() - started) / 1000;
            left = t === 'Timer' ? Math.max(0, base - d) : base + d;
            show(left);
            if (t === 'Timer' && left <= 0) { clearInterval(self.appTimer); running = false; go.textContent = 'Start'; self.buzz(self.phone, 800); self.showToast('Time is up'); left = 300; }
          }, 100);
        });
        reset.addEventListener('click', function (e) { e.stopPropagation(); clearInterval(self.appTimer); running = false; go.textContent = 'Start'; left = t === 'Timer' ? 300 : 0; show(left); });
        ctl.appendChild(reset); ctl.appendChild(go); box.appendChild(ctl);
        if (t === 'Timer') { var pre = el('div', 'sim-presets'); [1, 5, 10, 25].forEach(function (m) { var b = el('button', null, m + ' min'); b.type = 'button'; b.addEventListener('click', function (e) { e.stopPropagation(); if (!running) { left = m * 60; show(left); } }); pre.appendChild(b); }); box.appendChild(pre); }
      }
    });
  };
  Sim.prototype.appMaps = function (body) {
    body.classList.add('sim-mapbody');
    var m = el('div', 'sim-map');
    m.innerHTML = '<svg viewBox="0 0 360 600" preserveAspectRatio="xMidYMid slice" width="100%" height="100%" aria-hidden="true"><rect width="360" height="600" fill="#1b2230"/>' +
      '<path d="M0 420 360 300M60 0 140 600M0 160 360 210M250 0 300 600M0 540 360 500" stroke="#3a4558" stroke-width="16" fill="none"/><path d="M0 420 360 300M60 0 140 600" stroke="#c9a54a" stroke-width="5" fill="none"/>' +
      '<rect x="170" y="60" width="60" height="80" rx="6" fill="#20402f"/><rect x="20" y="230" width="80" height="60" rx="6" fill="#20402f"/><path d="M290 380q30 40 70 20v80h-90z" fill="#1d3350"/>' +
      '<circle cx="180" cy="330" r="22" fill="#4f8dff" opacity=".25"/><circle cx="180" cy="330" r="8" fill="#4f8dff" stroke="#fff" stroke-width="3"/></svg>';
    body.appendChild(m);
    var self = this;
    body.appendChild(field('Search here', function (t) { self.showToast('Searching for ' + t); }));
  };
  Sim.prototype.appMusic = function (body) {
    var self = this, songs = [['Sample song', 'Sample artist', 200], ['Another song', 'Another artist', 170], ['Third song', 'Sample band', 230]], k = 0, playing = false, at = 0;
    body.classList.add('sim-music');
    var art = el('div', 'sim-art'), title = el('p', 'sim-note-title'), who = el('p', 'sim-dim'), bar = el('div', 'sim-prog'), fill = el('i'), times = el('p', 'sim-dim sim-times');
    bar.appendChild(fill);
    var ctl = el('div', 'sim-mctl'), play = el('button', 'sim-mplay'); play.type = 'button';
    function draw() {
      var s = songs[k]; title.textContent = s[0]; who.textContent = s[1];
      art.style.background = 'linear-gradient(135deg, hsl(' + (k * 120 + 300) % 360 + ' 60% 55%), hsl(' + (k * 120 + 200) % 360 + ' 55% 30%))';
      fill.style.width = (at / s[2] * 100) + '%';
      times.textContent = Math.floor(at / 60) + ':' + ('0' + Math.floor(at % 60)).slice(-2) + ' / ' + Math.floor(s[2] / 60) + ':' + ('0' + s[2] % 60).slice(-2);
      play.textContent = ''; play.appendChild(svg(playing ? ICON.pause : ICON.play, 26)); play.setAttribute('aria-label', playing ? 'Pause' : 'Play');
    }
    function skip(d) { k = (k + d + songs.length) % songs.length; at = 0; draw(); }
    play.addEventListener('click', function (e) {
      e.stopPropagation(); playing = !playing; clearInterval(self.appTimer);
      if (playing) self.appTimer = setInterval(function () { at += 0.5; if (at >= songs[k][2]) skip(1); else draw(); }, 500);
      draw();
    });
    [['prev', -1], null, ['next', 1]].forEach(function (x) { if (!x) { ctl.appendChild(play); return; } var b = el('button'); b.type = 'button'; b.setAttribute('aria-label', x[0] === 'prev' ? 'Previous' : 'Next'); b.appendChild(svg(ICON[x[0]], 22)); b.addEventListener('click', function (e) { e.stopPropagation(); skip(x[1]); }); ctl.appendChild(b); });
    [art, title, who, bar, times, ctl].forEach(function (n) { body.appendChild(n); });
    draw();
  };
  Sim.prototype.appBrowser = function (body) {
    var self = this;
    body.appendChild(field('example.com', function (t) { page.firstChild.textContent = t; }));
    var page = el('div', 'sim-web'); page.appendChild(el('p', 'sim-text sim-text-heading', 'Example Domain'));
    page.appendChild(el('p', 'sim-text', 'This page is part of the simulated phone. Links and pages open here.'));
    body.appendChild(page); void self;
  };
  Sim.prototype.appSettings = function (body) {
    var self = this, name = this.o.name || 'Autom8';
    var search = el('p', 'sim-search'); search.appendChild(svg(ICON.search, 16)); search.appendChild(el('span', null, 'Search settings')); body.appendChild(search);
    var g = el('div', 'sim-set-group');
    g.appendChild(row('Wi-Fi', this.wifi ? 'Home Wi-Fi' : 'Off', toggle(this.wifi, function (on) { self.tile('wifi', on); })));
    g.appendChild(row('Bluetooth', this.bt ? 'Headphones connected' : 'Off', toggle(this.bt, function (on) { self.tile('bt', on); })));
    g.appendChild(row('Do not disturb', null, toggle(this.dnd, function (on) { self.tile('moon', on); })));
    body.appendChild(g);
    g = el('div', 'sim-set-group');
    g.appendChild(row('Sounds and vibration', 'Ring, media and notification volume', null, function () {
      var b = self.screen_('Sounds and vibration', null, true);
      ['Ringtone', 'Media', 'Notifications'].forEach(function (n) { var r = el('input'); r.type = 'range'; r.min = 0; r.max = 15; r.value = self.vol || 9; r.addEventListener('click', function (e) { e.stopPropagation(); }); b.appendChild(row(n, null, r)); });
    }));
    g.appendChild(row('Battery', '80% \u00B7 about 14 hours left', null, function () {
      var b = self.screen_('Battery', null, true), big = el('div', 'sim-battbig'); big.appendChild(el('i')); b.appendChild(big);
      b.appendChild(el('p', 'sim-text sim-text-heading', '80%')); b.appendChild(el('p', 'sim-dim', 'About 14 hours left'));
      b.appendChild(row('Power saving', null, toggle(false, function () {})));
    }));
    g.appendChild(row('Notifications', 'Recent and app notifications', null, function () { self.openShade(true); }));
    body.appendChild(g);
    g = el('div', 'sim-set-group');
    g.appendChild(row(name, this.hasSettings() ? 'Its settings' : 'Runs in Autom8', el('span', 'sim-mini', ''), function () { self.openSettings(); }));
    if (this.floatScene() >= 0) g.appendChild(row('Digital assistant app', name, null, function () { self.showToast('Holding the side button opens ' + name); }));
    body.appendChild(g);
    g = el('div', 'sim-set-group');
    g.appendChild(row('About phone', 'Simulated phone', null, function () {
      var b = self.screen_('About phone', null, true);
      b.appendChild(row('Model', 'Simulated phone')); b.appendChild(row('Android version', '16')); b.appendChild(row('What this is', 'A stand-in phone that plays what this item does with sample data.'));
    }));
    body.appendChild(g);
  };
  // The item's settings page, as Autom8 shows it, from the item's own list of settings.
  Sim.prototype.openSettings = function (quiet) {
    var self = this, specs = this.p.settings || [], vars = this.p.variations || [], name = this.o.name || 'Autom8';
    this.shade && this.openShade(false);
    var body = this.screen_(name, null, false, quiet);
    if (!specs.length) {
      var l = el('div', 'sim-set-group');
      [{ label: 'As it comes' }].concat(vars).forEach(function (v, i) { var on = i === self.variation; l.appendChild(row(v.label, null, el('i', 'sim-radio' + (on ? ' on' : '')), function () { self.useVariation(i, true); })); });
      body.appendChild(l);
      return;
    }
    var playing = this.variation ? vars[this.variation - 1] : null;
    if (playing) { var n = el('p', 'sim-set-note', 'The preview plays with ' + playing.label + '.'); body.appendChild(n); }
    var groups = [], by = {};
    specs.forEach(function (s) { var g = s.group || ''; if (!by[g]) { by[g] = []; groups.push(g); } by[g].push(s); });
    groups.forEach(function (g) {
      if (g) body.appendChild(el('p', 'sim-l sim-set-head', g));
      var box = el('div', 'sim-set-group');
      by[g].forEach(function (s) { box.appendChild(self.settingRow(s)); });
      body.appendChild(box);
    });
  };
  Sim.prototype.valueOf = function (s) { return Object.prototype.hasOwnProperty.call(this.values, s.key) ? this.values[s.key] : s.default; };
  Sim.prototype.settingRow = function (s) {
    var self = this, v = this.valueOf(s), r;
    if (s.type === 'switch') r = row(s.label, s.help, toggle(v === true, function (on) { self.setSetting(s, on); }));
    else if (s.type === 'number') {
      var shown = el('b', null, v + (s.unit ? ' ' + s.unit : '')), slider = el('input');
      slider.type = 'range'; slider.min = s.min != null ? s.min : 0; slider.max = s.max != null ? s.max : 100; slider.step = s.step || 1; slider.value = v;
      slider.addEventListener('input', function () { shown.textContent = slider.value + (s.unit ? ' ' + s.unit : ''); });
      slider.addEventListener('change', function () { self.setSetting(s, Number(slider.value)); });
      slider.addEventListener('click', function (e) { e.stopPropagation(); });
      r = el('div', 'sim-set-row sim-set-num'); var top = el('span'); top.appendChild(el('span', null, s.label)); if (s.help) top.appendChild(el('small', null, s.help));
      var head = el('div', 'sim-set-numhead'); head.appendChild(top); head.appendChild(shown); r.appendChild(head); r.appendChild(slider);
    } else if (s.type === 'choice') {
      var cur = (s.options || []).filter(function (o) { return String(o.value) === String(v); })[0];
      r = row(s.label, s.help, cur ? cur.label : String(v), function () {
        var b = self.screen_(s.label, null, true), box = el('div', 'sim-set-group');
        (s.options || []).forEach(function (o) { var on = String(o.value) === String(self.valueOf(s)); box.appendChild(row(o.label, null, el('i', 'sim-radio' + (on ? ' on' : '')), function () { self.setSetting(s, o.value); })); });
        b.appendChild(box);
        if (s.help) b.appendChild(el('p', 'sim-dim sim-set-help', s.help));
      });
    } else {
      var inp = el('input', 'sim-set-text'); inp.value = v || ''; inp.maxLength = 80;
      inp.addEventListener('click', function (e) { e.stopPropagation(); });
      inp.addEventListener('change', function () { self.setSetting(s, inp.value); });
      r = el('div', 'sim-set-row sim-set-num'); var t = el('span'); t.appendChild(el('span', null, s.label)); if (s.help) t.appendChild(el('small', null, s.help)); r.appendChild(t); r.appendChild(inp);
    }
    return r;
  };
  // A setting changed on the phone. Settings add up as they would in the app; the preview plays the run that was worked out with the
  // setting just changed (or one changed before), and anything the page draws from a setting, such as the assistant's look, follows it.
  Sim.prototype.setSetting = function (s, value) {
    var vars = this.p.variations || [], self = this, n = 0, i, page = (this.scenes()[this.floatScene()] || {}).page;
    var before = page ? JSON.stringify(this.lookOf(page)) : '';
    if (String(value) === String(s.default)) delete this.values[s.key]; else this.values[s.key] = value;
    function holds(v) { return v && Object.prototype.hasOwnProperty.call(self.values, v.key) && String(self.values[v.key]) === String(v.value); }
    for (i = 0; i < vars.length; i++) if (vars[i].key === s.key && holds(vars[i])) { n = i + 1; break; }
    if (!n && holds(vars[this.variation - 1])) n = this.variation;
    if (!n) for (i = 0; i < vars.length; i++) if (holds(vars[i])) { n = i + 1; break; }
    var looks = page && JSON.stringify(this.lookOf(page)) !== before;
    var changed = n !== this.variation;
    if (changed) this.useVariation(n, true); else this.openSettings(true);
    this.showToast(looks ? 'Hold the side button to see it' : changed ? 'The preview now plays with this' : vars.some(function (v) { return v.key === s.key; }) || String(value) === String(s.default) ? 'Saved' : 'Saved. This one changes how it works in the app');
  };
  Sim.prototype.tile = function (k, on) {
    var t = this.tiles[k]; if (!t) return;
    on = on == null ? !t.classList.contains('on') : on;
    t.classList.toggle('on', on);
    if (k === 'torch') this.torch.classList.toggle('on', on);
    if (k === 'wifi') this.wifi = on;
    if (k === 'bt') this.bt = on;
    if (k === 'moon') this.dnd = on;
    if (k === 'bolt') { this.openShade(false); this.openItem(); }
  };
  Sim.prototype.screenOff = function (on) {
    this.off = on; this.offEl.classList.toggle('on', !!on);
    if (on) this.offTime.textContent = now();
  };
  Sim.prototype.volume = function (d) {
    var self = this;
    this.vol = Math.max(0, Math.min(15, (this.vol == null ? 9 : this.vol) + d));
    this.volBar.style.height = (this.vol / 15 * 100) + '%';
    this.volEl.classList.add('on');
    clearTimeout(this.volTimer); this.volTimer = setTimeout(function () { self.volEl.classList.remove('on'); }, 1400);
  };
  // ------------------------------------------------------------------ a page that floats over other apps (the assistant)
  Sim.prototype.floatScene = function () { var l = this.scenes(); for (var i = 0; i < l.length; i++) if (l[i].page && l[i].page.float) return i; return -1; };
  Sim.prototype.assist = function () {
    this.screenOff(false);
    var i = this.floatScene();
    if (i < 0) { this.showToast('No assistant app is set'); return; }
    if (i !== this.scene) this.pick(i, false); else this.showFloat(this.cur().page);
  };
  // What it looks like now: as the page gave it, with any setting changed on the phone put in where its old value was.
  Sim.prototype.lookOf = function (page) {
    var look = {}, self = this;
    Object.keys(page.look || {}).forEach(function (k) { look[k] = page.look[k]; });
    (this.p.settings || []).forEach(function (s) {
      if (!Object.prototype.hasOwnProperty.call(self.values, s.key)) return;
      Object.keys(look).forEach(function (k) { if (look[k] === s.default) look[k] = typeof look[k] === 'number' ? Number(self.values[s.key]) : self.values[s.key]; });
      if (s.key === 'face' && typeof self.values[s.key] === 'boolean') look.showFace = self.values[s.key];
    });
    return look;
  };
  Sim.prototype.hideFloat = function () { if (!this.floatEl) return; this.floatEl.textContent = ''; this.floatEl.className = 'sim-float'; this.floatOpen = null; };
  Sim.prototype.showFloat = function (page) {
    this.floatPage = page;
    this.floatTalk = this.floatTalk || [];
    this.floatTo(page.start === 'panel' ? 'panel' : 'bubble');
  };
  Sim.prototype.floatTo = function (how) {
    var self = this, page = this.floatPage, look = this.lookOf(page), f = this.floatEl, pal = THEMES[look.theme] || THEMES.aurora;
    f.textContent = ''; this.floatOpen = how;
    f.className = 'sim-float on sim-float-' + how;
    f.style.setProperty('--sim-pal', 'conic-gradient(from var(--sim-turn, 0deg), ' + pal.concat([pal[0]]).join(', ') + ')');
    if (how === 'bubble') {
      var size = Math.max(48, Math.min(96, Number(look.bubble) || 64));
      var b = faceSvg(look, size, 'listen'); b.classList.add('sim-bubble-face');
      this.bubbleAt = this.bubbleAt || { x: 360 - size - 14, y: 420 };
      b.style.left = this.bubbleAt.x + 'px'; b.style.top = this.bubbleAt.y + 'px';
      b.setAttribute('role', 'button'); b.setAttribute('aria-label', 'Open ' + (page.title || 'the assistant'));
      var start = null, moved = false;
      b.addEventListener('pointerdown', function (e) { e.stopPropagation(); start = { x: e.clientX, y: e.clientY, bx: self.bubbleAt.x, by: self.bubbleAt.y }; moved = false; b.setPointerCapture(e.pointerId); });
      b.addEventListener('pointermove', function (e) {
        if (!start) return;
        var k = self.k || 1, dx = (e.clientX - start.x) / k, dy = (e.clientY - start.y) / k;
        if (Math.abs(dx) + Math.abs(dy) > 6) moved = true;
        self.bubbleAt = { x: Math.max(4, Math.min(356 - size, start.bx + dx)), y: Math.max(40, Math.min(740 - size, start.by + dy)) };
        b.style.left = self.bubbleAt.x + 'px'; b.style.top = self.bubbleAt.y + 'px';
      });
      b.addEventListener('pointerup', function (e) {
        e.stopPropagation(); if (!start) return; start = null;
        if (!moved) { self.floatTo('panel'); return; }
        self.bubbleAt.x = self.bubbleAt.x + size / 2 < 180 ? 8 : 352 - size; b.style.left = self.bubbleAt.x + 'px';
      });
      b.addEventListener('click', function (e) { e.stopPropagation(); });
      f.appendChild(b);
      return;
    }
    var panel = el('div', 'sim-glass');
    panel.addEventListener('click', function (e) { e.stopPropagation(); });
    panel.addEventListener('pointerdown', function (e) { e.stopPropagation(); });
    var head = el('div', 'sim-glass-head'), face = faceSvg(look, 46, 'listen'), words = el('div');
    words.appendChild(el('p', 'sim-note-title', page.title || this.o.name || 'Assistant'));
    var state = el('p', 'sim-dim', page.live ? 'Listening' : 'Ready'); words.appendChild(state);
    head.appendChild(face); head.appendChild(words);
    var minB = el('button', 'sim-glass-btn'); minB.type = 'button'; minB.setAttribute('aria-label', 'Make it small'); minB.appendChild(svg(ICON.min, 18));
    minB.addEventListener('click', function () { self.floatTo('bubble'); });
    var closeB = el('button', 'sim-glass-btn'); closeB.type = 'button'; closeB.setAttribute('aria-label', 'Close'); closeB.appendChild(svg(ICON.close, 18));
    closeB.addEventListener('click', function () { self.hideFloat(); });
    head.appendChild(minB); head.appendChild(closeB);
    panel.appendChild(head);
    var talk = el('div', 'sim-chat sim-glass-talk');
    if (!this.floatTalk.length) talk.appendChild(el('p', 'sim-dim sim-glass-hint', page.live ? 'Talk naturally: it listens until you stop, and you can interrupt it.' : 'Type or speak a question.'));
    this.floatTalk.forEach(function (m) { talk.appendChild(el('p', 'sim-msg sim-msg-' + m.from, m.text)); });
    panel.appendChild(talk);
    if (page.live) { var w = el('span', 'sim-wave sim-glass-wave'); for (var i = 0; i < 7; i++) w.appendChild(el('i')); panel.appendChild(w); }
    var input = field(page.input || 'Message', function (t) {
      self.floatTalk.push({ from: 'me', text: t });
      var hint = talk.querySelector('.sim-glass-hint'); if (hint) hint.remove();
      talk.appendChild(el('p', 'sim-msg sim-msg-me', t));
      state.textContent = 'Thinking';
      setTimeout(function () {
        var reply = 'In the app, ' + (page.title || 'it') + ' answers here using your AI model.';
        self.floatTalk.push({ from: 'them', text: reply });
        talk.appendChild(el('p', 'sim-msg sim-msg-them sim-msg-note', reply));
        state.textContent = page.live ? 'Listening' : 'Ready';
        talk.scrollTop = 1e5;
      }, 900);
    });
    var mic = el('button', 'sim-mic'); mic.type = 'button'; mic.setAttribute('aria-label', 'Microphone'); mic.appendChild(svg(ICON.mic, 18));
    mic.addEventListener('click', function (e) { e.preventDefault(); e.stopPropagation(); mic.classList.toggle('off'); state.textContent = mic.classList.contains('off') ? 'Microphone off' : 'Listening'; });
    input.appendChild(mic);
    panel.appendChild(input);
    f.appendChild(panel);
  };

  // The item's own icon: its first page, or a short note when it has none.
  Sim.prototype.openItem = function () {
    var list = this.scenes(), idx = -1;
    for (var i = 0; i < list.length; i++) if (list[i].page && !list[i].page.place && !list[i].page.float) { idx = i; break; }
    if (idx >= 0) { if (idx !== this.scene) this.pick(idx, false); else this.showPage(list[idx]); return; }
    if (this.floatScene() >= 0) { this.assist(); return; }
    this.view = 'app';
    this.app.textContent = '';
    this.app.appendChild(this.appBar(this.o.name || 'Autom8'));
    var body = el('div', 'sim-appbody');
    body.appendChild(el('p', 'sim-text', (this.o.name || 'It') + ' works in the background. Switch it on in Autom8 and it does what is listed beside the phone.'));
    var self = this;
    if (this.hasSettings()) { var b = el('button', 'sim-button sim-button-plain', 'Its settings'); b.type = 'button'; b.addEventListener('click', function (e) { e.stopPropagation(); self.openSettings(); }); body.appendChild(el('div', 'sim-space')); body.appendChild(b); }
    this.app.appendChild(body);
    this.app.classList.add('on'); this.home.classList.add('away');
  };
  Sim.prototype.showPage = function (sc) {
    var self = this, page = sc.page;
    if (page.place) { this.goHome(); return; }
    if (page.float) { this.goHome(); this.showFloat(page); return; }
    this.view = 'page';
    this.app.textContent = '';
    this.app.appendChild(this.appBar(page.title || this.o.name || 'Autom8'));
    var body = el('div', 'sim-appbody sim-page');
    (page.elements || []).forEach(function (e) { body.appendChild(self.element(e)); });
    this.app.appendChild(body);
    if (page.input) {
      var chat = body.querySelector('.sim-chat');
      this.app.appendChild(field(page.input, function (t) {
        if (!chat) { chat = el('div', 'sim-chat'); body.appendChild(chat); }
        chat.appendChild(el('p', 'sim-msg sim-msg-me', t));
        setTimeout(function () { chat.appendChild(el('p', 'sim-msg sim-msg-them sim-msg-note', 'In the app, ' + (self.o.name || 'it') + ' handles this.')); body.scrollTop = 1e5; }, 700);
        body.scrollTop = 1e5;
      }));
    }
    this.app.classList.add('on'); this.home.classList.add('away');
  };
  // A page shown in a place on the home screen (a card) when the current scene has one.
  Sim.prototype.drawPlace = function () {
    var sc = this.cur(), self = this;
    this.placeCard.textContent = '';
    if (!sc || !sc.page || !sc.page.place) { this.placeCard.hidden = true; return; }
    this.placeCard.hidden = false;
    if (sc.page.title) this.placeCard.appendChild(el('p', 'sim-l', sc.page.title));
    (sc.page.elements || []).forEach(function (e) { self.placeCard.appendChild(self.element(e)); });
  };
  Sim.prototype.pressTo = function (node, n) {
    var self = this;
    if (!n) return;
    node.classList.add('sim-press');
    node.addEventListener('click', function (e) { e.stopPropagation(); self.pick(n - 1, true); });
  };
  Sim.prototype.element = function (e) {
    var self = this, n;
    if (e.kind === 'text') return el('p', 'sim-text' + (e.style ? ' sim-text-' + e.style : ''), e.text);
    if (e.kind === 'stat') { n = el('div', 'sim-stat'); n.appendChild(el('b', null, e.value || '\u2013')); n.appendChild(el('span', null, e.label)); return n; }
    if (e.kind === 'button') { n = el('button', 'sim-button' + (e.style ? ' sim-button-' + e.style : ''), e.label); n.type = 'button'; this.pressTo(n, e.press); return n; }
    if (e.kind === 'switch') { n = el('div', 'sim-switch'); n.appendChild(el('span', null, e.label)); n.appendChild(el('i', e.on ? 'on' : null)); this.pressTo(n, e.press); return n; }
    if (e.kind === 'list') {
      n = el('div', 'sim-list');
      if (e.title) n.appendChild(el('p', 'sim-l', e.title));
      (e.rows || []).forEach(function (r) {
        var row = el('div', 'sim-rowi');
        var t = el('span'); t.appendChild(el('span', null, r.title)); if (r.detail) t.appendChild(el('small', null, r.detail));
        row.appendChild(t); if (r.value) row.appendChild(el('b', null, r.value));
        self.pressTo(row, r.press); n.appendChild(row);
      });
      if (!(e.rows || []).length && e.empty) n.appendChild(el('p', 'sim-note', e.empty));
      if (e.more) n.appendChild(el('p', 'sim-note', 'and ' + e.more + ' more'));
      if (e.note) n.appendChild(el('p', 'sim-note', e.note));
      return n;
    }
    if (e.kind === 'chat') { n = el('div', 'sim-chat'); (e.messages || []).forEach(function (m) { n.appendChild(el('p', 'sim-msg sim-msg-' + m.from, m.text)); }); return n; }
    if (e.kind === 'divider') return el('hr', 'sim-rule');
    return el('div', 'sim-space');
  };

  // ------------------------------------------------------------------ what a step looks like
  Sim.prototype.noteCard = function (s, heads) {
    var c = el('div', 'sim-note-card');
    var top = el('p', 'sim-note-app'); top.appendChild(svg(ICON.bolt, 12)); top.appendChild(el('span', null, (this.o.name || 'Autom8') + ' \u00B7 now'));
    c.appendChild(top);
    if (s.title) c.appendChild(el('p', 'sim-note-title', s.title));
    if (s.text) c.appendChild(el('p', 'sim-note-text', s.text));
    if (s.buttons && s.buttons.length) { var b = el('p', 'sim-note-btns'); s.buttons.forEach(function (x) { b.appendChild(el('span', null, x)); }); c.appendChild(b); }
    if (s.times && !heads) c.appendChild(el('p', 'sim-dim', s.times + ' times'));
    return c;
  };
  Sim.prototype.sentCard = function (s) {
    var c = el('div', 'sim-note-card');
    var top = el('p', 'sim-note-app'); top.appendChild(svg(s.kind === 'email' ? ICON.mail : ICON.chat, 12));
    top.appendChild(el('span', null, (s.kind === 'email' ? 'Email' : (s.via || 'Message')) + ' to ' + (s.to || 'a contact')));
    c.appendChild(top);
    if (s.subject) c.appendChild(el('p', 'sim-note-title', s.subject));
    c.appendChild(el('p', 'sim-bubble', s.text || ''));
    return c;
  };
  Sim.prototype.headsUp = function (card) {
    var h = this.heads, self = this;
    h.textContent = ''; h.appendChild(card);
    h.classList.remove('on'); void h.offsetWidth; h.classList.add('on');
    clearTimeout(this.headsTimer);
    this.headsTimer = setTimeout(function () { h.classList.remove('on'); }, 3200);
    this.bell.classList.toggle('on', this.notes.length > 0);
    void self;
  };
  Sim.prototype.drawNotes = function () {
    var self = this;
    this.noteList.textContent = '';
    if (!this.notes.length) this.noteList.appendChild(el('p', 'sim-dim sim-none', 'No notifications'));
    this.notes.forEach(function (s) { self.noteList.appendChild(self.noteCard(s, false)); });
    this.bell.classList.toggle('on', this.notes.length > 0);
  };
  Sim.prototype.showToast = function (text) {
    var t = this.toast;
    t.textContent = text || '';
    t.classList.remove('on'); void t.offsetWidth; t.classList.add('on');
    clearTimeout(this.toastTimer);
    this.toastTimer = setTimeout(function () { t.classList.remove('on'); }, 2600);
  };
  Sim.prototype.buzz = function (node, ms) {
    if (reduced) return;
    node.classList.remove('sim-buzz'); void node.offsetWidth; node.classList.add('sim-buzz');
    clearTimeout(node._buzz);
    node._buzz = setTimeout(function () { node.classList.remove('sim-buzz'); }, Math.max(300, Math.min(3000, ms || 500)));
  };
  Sim.prototype.showCall = function (to) {
    var c = this.call, self = this;
    c.textContent = '';
    c.appendChild(el('p', 'sim-dim', 'Calling'));
    c.appendChild(el('p', 'sim-call-name', to || 'A contact'));
    var av = el('span', 'sim-avatar', (to || '?').trim().charAt(0).toUpperCase()); c.appendChild(av);
    var end = el('button', 'sim-hang'); end.type = 'button'; end.setAttribute('aria-label', 'End call'); end.appendChild(svg(ICON.hang, 24));
    end.addEventListener('click', function (e) { e.stopPropagation(); c.classList.remove('on'); });
    c.appendChild(end);
    c.classList.add('on');
    setTimeout(function () { c.classList.remove('on'); }, 3600);
    void self;
  };
  Sim.prototype.showSay = function (text) {
    var s = this.say;
    s.textContent = '';
    var wave = el('span', 'sim-wave'); for (var i = 0; i < 5; i++) wave.appendChild(el('i'));
    s.appendChild(wave); s.appendChild(el('p', null, '\u201C' + (text || '') + '\u201D'));
    s.classList.add('on');
    clearTimeout(this.sayTimer);
    this.sayTimer = setTimeout(function () { s.classList.remove('on'); }, 3400);
  };
  Sim.prototype.showDialog = function (text) {
    var d = this.dialog;
    d.textContent = '';
    var box = el('div', 'sim-dialog-box');
    box.appendChild(el('p', 'sim-note-title', this.o.name || 'Autom8'));
    box.appendChild(el('p', 'sim-text', text || ''));
    var row = el('p', 'sim-dialog-btns');
    ['Cancel', 'OK'].forEach(function (l) { var b = el('button', null, l); b.type = 'button'; b.addEventListener('click', function (e) { e.stopPropagation(); d.classList.remove('on'); }); row.appendChild(b); });
    box.appendChild(row);
    d.appendChild(box);
    d.classList.add('on');
  };
  Sim.prototype.showEffect = function (s) {
    var f = this.fx;
    f.textContent = '';
    for (var i = 0; i < 26; i++) {
      var dot = el('i');
      dot.style.left = (Math.random() * 100) + '%';
      dot.style.animationDelay = (Math.random() * 0.8) + 's';
      dot.style.background = s.colour || ['#f2c14e', '#5fd4c4', '#e8667a', '#8e7cf0'][i % 4];
      f.appendChild(dot);
    }
    if (s.words) f.appendChild(el('p', 'sim-fx-words', s.words));
    f.classList.remove('on'); void f.offsetWidth; f.classList.add('on');
    clearTimeout(this.fxTimer);
    this.fxTimer = setTimeout(function () { f.classList.remove('on'); }, 3200);
  };

  // ------------------------------------------------------------------ watch
  // A buzz pattern as bars: [on ms, off ms, strength %] each.
  function bars(s) {
    var total = 0; s.bars.forEach(function (b) { total += (b[0] || 0) + (b[1] || 0); });
    var g = document.createElementNS(SVG, 'svg'); g.setAttribute('class', 'sim-bars'); g.setAttribute('viewBox', '0 0 ' + Math.max(total, 1500) + ' 24'); g.setAttribute('preserveAspectRatio', 'none'); g.setAttribute('aria-hidden', 'true');
    var x = 0;
    s.bars.forEach(function (b) { var r = document.createElementNS(SVG, 'rect'); var h = Math.max(3, (b[2] || 100) * 24 / 100); r.setAttribute('x', x); r.setAttribute('y', 24 - h); r.setAttribute('width', b[0] || 0); r.setAttribute('height', h); g.appendChild(r); x += (b[0] || 0) + (b[1] || 0); });
    return g;
  }
  Sim.prototype.onWatch = function (s, loud) {
    if (s.kind === 'vibrate') { if (loud) this.buzz(this.watch, s.ms); this.watchNow = s; }
    else { this.watchNotes.unshift(s); this.watchNow = s; }
    this.watchView = 'now';
    this.drawWatch();
  };
  Sim.prototype.drawWatch = function () {
    if (!this.watchFace) return;
    var f = this.watchFace, self = this, v = this.watchView;
    f.textContent = '';
    clearInterval(this.watchTimer);
    function back() { var b = el('button', 'sim-w-back'); b.type = 'button'; b.setAttribute('aria-label', 'Back'); b.appendChild(svg(ICON.back, 14)); b.addEventListener('click', function (e) { e.stopPropagation(); self.watchView = 'apps'; self.drawWatch(); }); f.appendChild(b); }
    if (v === 'now' && this.watchNow) {
      var s = this.watchNow;
      f.appendChild(el('p', 'sim-w-app', this.o.name || 'Autom8'));
      if (s.kind === 'vibrate') { f.appendChild(el('p', 'sim-w-title', s.title || 'Buzzes')); if (s.text) f.appendChild(el('p', 'sim-w-text', s.text)); if (s.bars) f.appendChild(bars(s)); }
      else { if (s.title) f.appendChild(el('p', 'sim-w-title', s.title)); if (s.text) f.appendChild(el('p', 'sim-w-text', s.text)); }
      return;
    }
    if (v === 'apps') {
      var grid = el('div', 'sim-w-apps');
      [['Alerts', 'bell2', '#3f6fd8', 'list'], ['Heart', 'heart', '#d9485f', 'heart'], ['Steps', 'steps', '#3fa77a', 'steps'], ['Timer', 'timer', '#d8893f', 'timer'], ['Weather', 'sun', '#3d7bd9', 'weather'], [this.o.name || 'Autom8', 'bolt', '#14161b', 'mine']].forEach(function (a) {
        var b = el('button', 'sim-w-icon'); b.type = 'button'; b.setAttribute('aria-label', a[0]); b.style.background = a[2]; b.appendChild(svg(ICON[a[1]], 18));
        b.addEventListener('click', function (e) { e.stopPropagation(); self.watchView = a[3]; self.drawWatch(); });
        grid.appendChild(b);
      });
      f.appendChild(grid);
      return;
    }
    if (v === 'list') {
      back();
      f.appendChild(el('p', 'sim-w-app', 'Notifications'));
      if (!this.watchNotes.length) f.appendChild(el('p', 'sim-w-text', 'None'));
      this.watchNotes.slice(0, 3).forEach(function (s) { f.appendChild(el('p', 'sim-w-text', (s.title || s.text || '').slice(0, 40))); });
      return;
    }
    if (v === 'heart') {
      back();
      var h = el('span', 'sim-w-heart'); h.appendChild(svg(ICON.heart, 28)); f.appendChild(h);
      f.appendChild(el('p', 'sim-w-big', '68')); f.appendChild(el('p', 'sim-w-text', 'bpm \u00B7 resting'));
      return;
    }
    if (v === 'steps') {
      back();
      var ring = document.createElementNS(SVG, 'svg'); ring.setAttribute('viewBox', '0 0 40 40'); ring.setAttribute('class', 'sim-w-ring');
      ring.innerHTML = '<circle cx="20" cy="20" r="16" fill="none" stroke="#24302a" stroke-width="4"/><circle cx="20" cy="20" r="16" fill="none" stroke="#3fa77a" stroke-width="4" stroke-linecap="round" stroke-dasharray="42 101" transform="rotate(-90 20 20)"/>';
      f.appendChild(ring); f.appendChild(el('p', 'sim-w-big', '4,200')); f.appendChild(el('p', 'sim-w-text', 'of 10,000 steps'));
      return;
    }
    if (v === 'timer') {
      back();
      var left = this.wTimer == null ? 60 : this.wTimer, big = el('p', 'sim-w-big', ''), go = el('button', 'sim-w-go', this.wRun ? 'Pause' : 'Start'); go.type = 'button';
      function show() { big.textContent = Math.floor(left / 60) + ':' + ('0' + Math.floor(left % 60)).slice(-2); }
      function run() { self.watchTimer = setInterval(function () { left = Math.max(0, left - 1); self.wTimer = left; show(); if (!left) { clearInterval(self.watchTimer); self.wRun = false; self.wTimer = 60; self.buzz(self.watch, 900); go.textContent = 'Start'; } }, 1000); }
      go.addEventListener('click', function (e) { e.stopPropagation(); self.wRun = !self.wRun; go.textContent = self.wRun ? 'Pause' : 'Start'; clearInterval(self.watchTimer); if (self.wRun) run(); });
      show(); f.appendChild(big); f.appendChild(go);
      if (this.wRun) run();
      return;
    }
    if (v === 'weather') {
      back();
      var sun = el('span', 'sim-w-sun'); sun.appendChild(svg(ICON.sun, 26)); f.appendChild(sun);
      f.appendChild(el('p', 'sim-w-big', '18\u00B0')); f.appendChild(el('p', 'sim-w-text', 'Partly cloudy \u00B7 sample'));
      return;
    }
    if (v === 'mine') {
      back();
      f.appendChild(el('p', 'sim-w-app', this.o.name || 'Autom8'));
      var last = this.watchNotes[0] || this.watchNow;
      f.appendChild(el('p', 'sim-w-text', last ? (last.title || last.text || 'Sent from the phone') : 'What it sends to the watch shows here.'));
      return;
    }
    f.appendChild(el('p', 'sim-w-date', today()));
    f.appendChild(el('p', 'sim-w-time', now()));
    var comp = el('p', 'sim-w-comp'); comp.appendChild(svg(ICON.heart, 11)); comp.appendChild(el('span', null, '68')); comp.appendChild(svg(ICON.steps, 11)); comp.appendChild(el('span', null, '4.2k'));
    f.appendChild(comp);
  };

  Sim.prototype.tick = function () {
    var t = now();
    this.barTime.textContent = t; this.homeTime.textContent = t;
    if (this.watchView === 'face') this.drawWatch();
    if (this.offTime) this.offTime.textContent = t;
  };

  window.Autom8Sim = {
    mount: function (root, preview, opts) { return new Sim(root, preview, opts); }
  };
  // On the website: every <div data-sim> with its preview in a <script type="application/json"> inside it.
  function auto() {
    document.querySelectorAll('[data-sim]').forEach(function (box) {
      var data = box.querySelector('script[type="application/json"]');
      if (!data) return;
      var p; try { p = JSON.parse(data.textContent); } catch (e) { return; }
      var host = el('div');
      box.parentNode.insertBefore(host, box);
      box.hidden = true;
      new Sim(host, p, { name: box.getAttribute('data-name') || '' });
    });
  }
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', auto); else auto();
})();
