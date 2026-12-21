// What Autom8 gives a page it draws over the screen (overlay.show), as a stand-in for previews. The page runs shut in a
// frame; anything it asks of its window (resize, close, send) is passed to the simulator around it, which acts it out.
(function () {
  var cfg = JSON.parse(document.getElementById('cfg').textContent);
  var listeners = [];
  function nothing() {}
  var W = (cfg.screen && cfg.screen.w) || 360, H = (cfg.screen && cfg.screen.h) || 780;
  var fakeScreen = { width: W, height: H, availWidth: W, availHeight: H, colorDepth: 24, pixelDepth: 24,
    orientation: { type: 'portrait-primary', angle: 0, addEventListener: nothing, removeEventListener: nothing } };
  try { Object.defineProperty(window, 'screen', { value: fakeScreen, configurable: true }); } catch (e) { try { window.screen = fakeScreen; } catch (e2) {} }
  try { Object.defineProperty(window, 'devicePixelRatio', { value: 3, configurable: true }); } catch (e) {}
  function post(m) { m.autom8sim = 1; try { parent.postMessage(m, '*'); } catch (e) {} }
  window.autom8 = {
    send: function (kind, data) { post({ type: 'send', kind: String(kind), data: data === undefined ? null : data }); },
    close: function () { post({ type: 'close' }); },
    resize: function (w, h, shift) { post({ type: 'resize', w: +w || 0, h: +h || 0, shift: +shift || 0 }); },
    focus: nothing, outside: nothing, region: nothing, sensors: nothing,
    haptic: function () { post({ type: 'haptic' }); },
    on: function (fn) { if (typeof fn === 'function') listeners.push(fn); },
    _deliver: function (json) { var d; try { d = typeof json === 'string' ? JSON.parse(json) : json; } catch (e) { return; } listeners.forEach(function (f) { try { f(d); } catch (e) {} }); },
    canRegion: false, hole: cfg.hole || null
  };
  window.addEventListener('message', function (e) {
    var m = e.data;
    if (e.source === parent && m && m.autom8sim === 'deliver') window.autom8._deliver(m.data);
  });
  var world = new Proxy({}, { get: function () { return function () { return world; }; } });
  var base = {
    width: innerWidth, height: innerHeight, sensor: { ax: 0, ay: 0, az: 9.8, gx: 0, gy: 0, gz: 0, pitch: 0, roll: 0, azimuth: 0, tiltX: 0, tiltY: 0 },
    loop: function (fn) { var last = performance.now(); function tick(now) { try { fn((now - last) / 1000); } catch (e) { return; } last = now; requestAnimationFrame(tick); } requestAnimationFrame(tick); },
    physics: function () { return world; }
  };
  window.fx = new Proxy(base, { get: function (t, k) { return k in t ? t[k] : nothing; } });
  var user = document.getElementById('user');
  if (cfg.html) user.innerHTML = cfg.html;
  Array.prototype.forEach.call(user.querySelectorAll('script'), function (old) { var s = document.createElement('script'); s.textContent = old.textContent; old.replaceWith(s); });
  if (cfg.script) { var s = document.createElement('script'); s.textContent = '(function(autom8, fx){' + cfg.script + '\n})(window.autom8, window.fx)'; document.body.appendChild(s); }
  (cfg.pre || []).forEach(function (d) { window.autom8._deliver(d); });
  (cfg.sends || []).forEach(function (d, i) { setTimeout(function () { window.autom8._deliver(d); }, 1400 * (i + 1)); });
})();
