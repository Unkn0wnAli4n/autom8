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
  var W = 360, H = 780, HOLE_Y = 18, STEP_MS = 1300;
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
    speak: 'M4 9v6h4l5 4V5L8 9zM16 9a4 4 0 0 1 0 6M19 6a8 8 0 0 1 0 12'
  };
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
    this.variation = 0; this.scene = 0; this.step = 0; this.playing = false; this.timer = null;
    this.view = 'home'; this.pageScene = null; this.shade = false; this.notes = []; this.watchNotes = [];
    this.frames = {};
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
    var fine = el('p', 'sim-fine', 'Simulated with sample data. Tap the phone to look around: pull down from the top, open apps, go back with the bar at the bottom.' + (p.partial ? ' Some steps are not shown.' : ''));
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
    body.appendChild(el('i', 'sim-key sim-key-power'));
    body.appendChild(el('i', 'sim-key sim-key-up'));
    body.appendChild(el('i', 'sim-key sim-key-down'));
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
      var b = el('span', 'sim-qs' + (t[2] ? ' on' : ''));
      b.appendChild(svg(ICON[t[1]], 18)); b.appendChild(el('span', null, t[0]));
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
    crown.addEventListener('click', function () { self.watchView = self.watchView === 'face' ? 'list' : 'face'; self.drawWatch(); });
    c.appendChild(crown);
    var face = el('div', 'sim-face');
    face.addEventListener('click', function () { self.watchView = self.watchView === 'face' ? 'list' : 'face'; self.drawWatch(); });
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
    var vars = this.p.variations || [];
    if (vars.length) {
      var vr = el('div', 'sim-chips');
      vr.appendChild(el('span', 'sim-l', 'Settings'));
      this.varChips = [];
      [{ label: 'As it comes' }].concat(vars).forEach(function (v, i) {
        var c = el('button', 'sim-chip', v.label); c.type = 'button';
        c.addEventListener('click', function () { self.variation = i; self.drawChips(); self.pick(0, true); });
        vr.appendChild(c); self.varChips.push(c);
      });
      side.appendChild(vr);
    }
    this.sceneRow = el('div', 'sim-chips');
    side.appendChild(this.sceneRow);
    this.when = el('p', 'sim-when');
    side.appendChild(this.when);
    this.stepList = el('ol', 'sim-steps');
    if (this.o.compact) this.stepList.hidden = true;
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
  Sim.prototype.drawChips = function () {
    var self = this;
    (this.varChips || []).forEach(function (c, i) { c.classList.toggle('on', i === self.variation); c.setAttribute('aria-pressed', i === self.variation); });
    this.sceneRow.textContent = '';
    var list = this.scenes();
    var shown = list.filter(function (s) { return s.kind !== 'press'; });
    if (shown.length < 2) { this.sceneRow.hidden = true; return; }
    this.sceneRow.hidden = false;
    this.sceneRow.appendChild(el('span', 'sim-l', 'When'));
    list.forEach(function (s, i) {
      if (s.kind === 'press') return;
      var c = el('button', 'sim-chip', s.label); c.type = 'button';
      c.classList.toggle('on', i === self.scene); c.setAttribute('aria-pressed', i === self.scene);
      c.addEventListener('click', function () { self.pick(i, true); });
      self.sceneRow.appendChild(c);
    });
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
      li.appendChild(el('span', null, s.line || s.title || s.kind));
      if (s.times) li.appendChild(el('span', 'sim-x', ' ' + s.times + ' times'));
      li.addEventListener('click', function () { self.stop(); self.seek(n + 1); });
      self.stepList.appendChild(li);
    });
    if (sc && sc.page) { this.showPage(sc); }
    var any = sc && sc.steps && sc.steps.length;
    this.hint.textContent = !sc ? '' : any ? '' : sc.page ? (this.pressable(sc) ? 'Press a button on the page to see what it does.' : 'This is how it looks in the app.') : 'Nothing else happens.';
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
    this.notes = []; this.watchNotes = []; this.watchView = 'face';
    this.shade = false; this.shadeEl.classList.remove('on');
    ['heads', 'fx', 'say', 'dialog', 'call'].forEach(function (k) { this[k].textContent = ''; this[k].classList.remove('on'); }, this);
    this.toast.classList.remove('on'); this.torch.classList.remove('on'); this.edge.classList.remove('on');
    if (this.tiles) this.tiles.torch.classList.remove('on');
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
      var wait = s && s.kind === 'wait' ? 1800 : s && s.kind === 'vibrate' ? Math.max(STEP_MS, Math.min(4000, (s.ms || 0) + 600)) : STEP_MS;
      self.timer = setTimeout(go, wait);
    };
    this.timer = setTimeout(go, 500);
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
    else if (k === 'message' || k === 'email') { if (loud) this.headsUp(this.sentCard(s)); }
    else if (k === 'call') { if (loud) this.showCall(s.to); }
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
    this.view = 'home';
    this.app.classList.remove('on'); this.app.textContent = '';
    this.home.classList.remove('away');
    this.drawPlace();
  };
  Sim.prototype.back = function () {
    if (this.shade) { this.openShade(false); return; }
    if (this.dialog.classList.contains('on')) { this.dialog.classList.remove('on'); return; }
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
  Sim.prototype.openApp = function (name, icon, colour, quiet) {
    this.view = 'app';
    this.app.textContent = '';
    this.app.appendChild(this.appBar(name, colour));
    var body = el('div', 'sim-appbody sim-splash');
    var t = el('span', 'sim-tile sim-tile-big'); t.style.background = colour; t.appendChild(svg(ICON[icon] || ICON.web, 40));
    body.appendChild(t);
    body.appendChild(el('p', 'sim-apptitle', name));
    body.appendChild(el('p', 'sim-dim', 'Opens here'));
    this.app.appendChild(body);
    this.app.classList.add('on'); this.home.classList.add('away');
    if (!quiet) { this.app.classList.remove('sim-rise'); void this.app.offsetWidth; this.app.classList.add('sim-rise'); }
  };
  // The item's own icon: its first page, or a short note when it has none.
  Sim.prototype.openItem = function () {
    var list = this.scenes(), idx = -1;
    for (var i = 0; i < list.length; i++) if (list[i].page && !list[i].page.place) { idx = i; break; }
    if (idx >= 0) { if (idx !== this.scene) this.pick(idx, false); else this.showPage(list[idx]); return; }
    this.view = 'app';
    this.app.textContent = '';
    this.app.appendChild(this.appBar(this.o.name || 'Autom8'));
    var body = el('div', 'sim-appbody');
    body.appendChild(el('p', 'sim-text', (this.o.name || 'It') + ' works in the background. Switch it on in Autom8 and it does what is listed beside the phone.'));
    this.app.appendChild(body);
    this.app.classList.add('on'); this.home.classList.add('away');
  };
  Sim.prototype.showPage = function (sc) {
    var self = this, page = sc.page;
    if (page.place) { this.goHome(); return; }
    this.view = 'page';
    this.app.textContent = '';
    this.app.appendChild(this.appBar(page.title || this.o.name || 'Autom8'));
    var body = el('div', 'sim-appbody sim-page');
    (page.elements || []).forEach(function (e) { body.appendChild(self.element(e)); });
    this.app.appendChild(body);
    if (page.input) { var inp = el('p', 'sim-input', page.input); this.app.appendChild(inp); }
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
    var f = this.watchFace, self = this;
    f.textContent = '';
    if (this.watchView === 'now' && this.watchNow) {
      var s = this.watchNow;
      f.appendChild(el('p', 'sim-w-app', this.o.name || 'Autom8'));
      if (s.kind === 'vibrate') { f.appendChild(el('p', 'sim-w-title', s.title || 'Buzzes')); if (s.text) f.appendChild(el('p', 'sim-w-text', s.text)); if (s.bars) f.appendChild(bars(s)); }
      else { if (s.title) f.appendChild(el('p', 'sim-w-title', s.title)); if (s.text) f.appendChild(el('p', 'sim-w-text', s.text)); }
      return;
    }
    if (this.watchView === 'list') {
      f.appendChild(el('p', 'sim-w-app', 'Notifications'));
      if (!this.watchNotes.length) f.appendChild(el('p', 'sim-w-text', 'None'));
      this.watchNotes.slice(0, 3).forEach(function (s) { f.appendChild(el('p', 'sim-w-text', (s.title || s.text || '').slice(0, 40))); });
      return;
    }
    f.appendChild(el('p', 'sim-w-date', today()));
    f.appendChild(el('p', 'sim-w-time', now()));
    void self;
  };

  Sim.prototype.tick = function () {
    var t = now();
    this.barTime.textContent = t; this.homeTime.textContent = t;
    if (this.watchView === 'face') this.drawWatch();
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
