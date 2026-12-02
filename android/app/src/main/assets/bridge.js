// Keep the browser's own requestAnimationFrame for measuring screen refreshes (before anything wraps it).
window.__spoonerNativeRaf = window.__spoonerNativeRaf || window.requestAnimationFrame.bind(window);

// Android port of Spooner Systems: stands in for the Windows app's WebView2 bridge.
// The page talks to its host with window.chrome.webview.postMessage(...) and listens for
// "message" events. Here those go to the Android app (AndroidHost) instead.
// Injected before the page's own scripts; his page files are not changed.
// The app zooms the page out to fit a phone screen; the WebView keeps reporting the phone's full
// devicePixelRatio. Report the real one (physical pixels per page pixel), so Spooner renders its 3D views
// at exactly the screen's resolution, like on a PC, instead of ~1.6x larger and shrunk (moire flicker).
(function () {
  var r = Number(window.__spoonerTrueDpr || 0);
  if (r > 0) {
    try { Object.defineProperty(window, "devicePixelRatio", { get: function () { return r; }, configurable: true }); } catch (e) { }
  }
})();

(function () {
  if (window.chrome && window.chrome.webview) return;
  var listeners = [];
  window.chrome = window.chrome || {};
  window.chrome.webview = {
    postMessage: function (m) {
      try { AndroidHost.post(typeof m === "string" ? m : JSON.stringify(m)); } catch (e) { console.log("bridge: " + e); }
    },
    addEventListener: function (type, fn) { if (type === "message" && listeners.indexOf(fn) < 0) listeners.push(fn); },
    removeEventListener: function (type, fn) { var i = listeners.indexOf(fn); if (i >= 0) listeners.splice(i, 1); }
  };
  // Android -> page (like WebView2's PostWebMessageAsString: event.data is the string)
  window.__spoonerHostDeliver = function (s) {
    var ev = { data: s };
    listeners.slice().forEach(function (fn) { try { fn(ev); } catch (e) { console.log("bridge listener: " + e); } });
  };
})();

// Android-only fix for the 3D hologram flickering on phones (whole hologram blinks).
// Spooner draws each ship twice: an invisible depth-only copy, then the hologram only where its depth is
// <= that copy (depthFunc LessEqual). Desktop GPUs compute identical depths in both passes; phone GPUs may
// round differently between the two shader programs, so the test fails on changing parts of the ship each
// frame. window.__spoonerGlFix (gear menu > "3D flicker fix") picks the fix:
//   "invariant" - declare gl_Position invariant in every vertex shader, so both passes must compute
//                 the same position (the standard GLSL fix for multi-pass depth mismatches)
//   "offset"    - while the invisible depth-only copy is drawn (colour writes off), push its depth back by
//                 the smallest amount, so tiny rounding differences can't fail the <= test
//   "off"       - as on Windows
// His files are not changed; this only adjusts how the phone draws.
(function () {
  var mode = String(window.__spoonerGlFix || "off");
  window.__spoonerGlStats = { invariantShaders: 0, offsetPasses: 0 };
  var protos = [window.WebGL2RenderingContext, window.WebGLRenderingContext]
    .filter(Boolean).map(function (c) { return c.prototype; });

  if (mode.indexOf("invariant") >= 0) protos.forEach(function (P) {
    var shaderSource = P.shaderSource;
    P.shaderSource = function (shader, src) {
      try {
        if (typeof src === "string" && src.indexOf("gl_Position") >= 0 && src.indexOf("invariant gl_Position") < 0
            && this.getShaderParameter(shader, this.SHADER_TYPE) === this.VERTEX_SHADER) {
          var m = /^\s*#version[^\n]*\n/.exec(src);
          src = m ? src.slice(0, m[0].length) + "invariant gl_Position;\n" + src.slice(m[0].length)
                  : "invariant gl_Position;\n" + src;
          window.__spoonerGlStats.invariantShaders++;
        }
      } catch (e) { }
      return shaderSource.call(this, shader, src);
    };
  });

  if (mode.indexOf("offset") >= 0) protos.forEach(function (P) {
    var colorMask = P.colorMask;
    P.colorMask = function (r, g, b, a) {
      var depthOnly = !r && !g && !b && !a;
      try {
        if (depthOnly) { this.enable(this.POLYGON_OFFSET_FILL); this.polygonOffset(1.0, 1.0); window.__spoonerGlStats.offsetPasses++; }
        else this.disable(this.POLYGON_OFFSET_FILL);
      } catch (e) { }
      return colorMask.apply(this, arguments);
    };
  });
})();



// 3D canvas settings to test against phone graphics-driver bugs (gear menu > 3D flicker fix). Spooner's own
// frames are smooth and in order (measured), but the phone sometimes SHOWS an older one while a 3D view redraws
// ~60x a second. How a canvas reaches the screen depends on these WebGL context settings:
//   ctx-noaa    antialias off (no multisample resolve step)
//   ctx-opaque  no transparent background (alpha off) - the 3D view gets a solid dark background
//   ctx-nopdb   don't keep the last frame (preserveDrawingBuffer off)
//   ctx-hp      ask for the high-performance GPU mode
//   ctx-lowlat  low-latency canvas (desynchronized)
(function () {
  var mode = String(window.__spoonerDisplayFix || "");
  if (mode.indexOf("ctx-") < 0) return;
  var orig = HTMLCanvasElement.prototype.getContext;
  HTMLCanvasElement.prototype.getContext = function (type, attrs) {
    if (/webgl/.test(String(type))) {
      var a = {};
      if (attrs) for (var k in attrs) a[k] = attrs[k];
      if (mode.indexOf("ctx-noaa") >= 0) a.antialias = false;
      if (mode.indexOf("ctx-opaque") >= 0) a.alpha = false;
      if (mode.indexOf("ctx-nopdb") >= 0) a.preserveDrawingBuffer = false;
      if (mode.indexOf("ctx-hp") >= 0) a.powerPreference = "high-performance";
      if (mode.indexOf("ctx-lowlat") >= 0) a.desynchronized = true;
      return orig.call(this, type, a);
    }
    return orig.apply(this, arguments);
  };
})();

// "steady" (gear menu > 3D flicker fix > steady 30 fps): Spooner draws its 3D views at 24-30 fps and decides on
// every screen refresh whether enough time has passed. On a 120 Hz phone that check falls either side of the
// line by fractions of a millisecond, so frames come out unevenly (33 / 42 ms) and the swaying hologram
// stutters. This hands the page's animation loop an even 30 fps clock: callbacks run on every Nth refresh
// (N = refresh / 30) with timestamps exactly 33.33 ms apart. Applies to the whole page, which then animates
// at a steady 30 fps.
(function () {
  if (String(window.__spoonerDisplayFix || "").indexOf("steady") < 0) return;
  var raf = window.requestAnimationFrame.bind(window);
  var queue = new Map(), nextId = 1, ticking = false, lastT = 0, period = 1000 / 60, vs = 0, clock = null;
  var STEP = 1000 / 30;
  function tick(t) {
    ticking = false;
    if (lastT) { var d = t - lastT; if (d > 4 && d < 40) period = period * 0.9 + d * 0.1; }
    lastT = t;
    var k = Math.max(1, Math.round(STEP / period));
    vs++;
    if (queue.size && vs % k === 0) {
      clock = clock === null ? t : Math.max(clock + STEP, t - 2 * STEP);   // even steps; re-sync after a long pause
      var cbs = Array.from(queue.values()); queue.clear();
      for (var i = 0; i < cbs.length; i++) { try { cbs[i](clock); } catch (e) { setTimeout(function () { throw e; }); } }
    }
    // only ever one tick scheduled (callbacks above may already have scheduled it)
    if (queue.size && !ticking) { ticking = true; raf(tick); }
  }
  window.requestAnimationFrame = function (cb) { var id = nextId++; queue.set(id, cb); if (!ticking) { ticking = true; raf(tick); } return id; };
  window.cancelAnimationFrame = function (id) { queue.delete(id); };
})();


// "keepalive" (gear menu > 3D flicker fix): the flicker happens on the screen refreshes where Spooner does NOT
// redraw its 3D view (it draws at 24-30 fps; the phone refreshes at up to 120 Hz) - on those, some phones show
// an older copy of the canvas. Drawing on every refresh made it disappear, but changes his animation timing.
// Instead, on every refresh we make a WebGL call that changes nothing (a 1-pixel clear with colour writes
// masked off), so the browser presents the canvas's CURRENT picture again. Spooner keeps his last frame
// (preserveDrawingBuffer: true), so the picture is exactly his; his timing and animations are untouched.
(function () {
  if (String(window.__spoonerDisplayFix || "").indexOf("keepalive") < 0) return;
  var contexts = [];
  window.__spoonerKeepalive = { touches: 0 };
  var getContext = HTMLCanvasElement.prototype.getContext;
  HTMLCanvasElement.prototype.getContext = function (type) {
    var ctx = getContext.apply(this, arguments);
    // Only views that keep their last frame (preserveDrawingBuffer) - re-showing any other would show an empty buffer.
    if (ctx && /webgl/.test(type) && contexts.indexOf(ctx) < 0) {
      var a = ctx.getContextAttributes && ctx.getContextAttributes();
      if (a && a.preserveDrawingBuffer) contexts.push(ctx);
    }
    return ctx;
  };
  function touch(gl) {
    if (gl.isContextLost()) return;
    var two = typeof WebGL2RenderingContext !== "undefined" && gl instanceof WebGL2RenderingContext;
    var fbParam = two ? gl.DRAW_FRAMEBUFFER_BINDING : gl.FRAMEBUFFER_BINDING;
    var fb = gl.getParameter(fbParam), mask = gl.getParameter(gl.COLOR_WRITEMASK);
    var scissorOn = gl.isEnabled(gl.SCISSOR_TEST), box = gl.getParameter(gl.SCISSOR_BOX);
    gl.__spoonerTouching = true;
    gl.bindFramebuffer(two ? gl.DRAW_FRAMEBUFFER : gl.FRAMEBUFFER, null);
    gl.enable(gl.SCISSOR_TEST);
    gl.scissor(0, 0, 1, 1);
    gl.colorMask(false, false, false, false);
    gl.clear(gl.COLOR_BUFFER_BIT);                 // writes nothing, but marks the canvas for presenting
    gl.colorMask(mask[0], mask[1], mask[2], mask[3]);
    gl.scissor(box[0], box[1], box[2], box[3]);
    if (!scissorOn) gl.disable(gl.SCISSOR_TEST);
    gl.bindFramebuffer(two ? gl.DRAW_FRAMEBUFFER : gl.FRAMEBUFFER, fb);
    gl.__spoonerTouching = false;
    window.__spoonerKeepalive.touches++;
  }
  var raf = window.__spoonerNativeRaf;
  (function loop() {
    for (var i = 0; i < contexts.length; i++) {
      var gl = contexts[i];
      if (!gl.canvas || !gl.canvas.isConnected) continue;
      if (gl.__spoonerDrewThisFrame) { gl.__spoonerDrewThisFrame = false; continue; }   // Spooner drew: nothing to do
      try { touch(gl); } catch (e) { }
    }
    raf(loop);
  })();
  // note when Spooner really draws
  [window.WebGL2RenderingContext, window.WebGLRenderingContext].filter(Boolean).forEach(function (C) {
    ["drawArrays", "drawElements", "drawArraysInstanced", "drawElementsInstanced", "drawRangeElements"].forEach(function (name) {
      var f = C.prototype[name]; if (!f) return;
      C.prototype[name] = function () { this.__spoonerDrewThisFrame = true; return f.apply(this, arguments); };
    });
  });
})();

// Diagnostics for the 3D flicker on phones: reports to Android Studio's Logcat (tag SpoonerAndroid,
// lines starting "page:") when a 3D view loses its drawing context or changes size, plus a summary every 10 s.
(function () {
  function report(t) { try { AndroidHost.post(JSON.stringify({ type: "debug", t: "3d " + t })); } catch (e) { } }
  var n = 0, lost = 0, restored = 0, resizes = 0, seen = new WeakSet();
  // pacing: screen refreshes (native rAF, before any steady-pacing wrapper) and 3D frames (WebGL clear calls)
  var nativeRaf = (window.__spoonerNativeRaf = window.__spoonerNativeRaf || window.requestAnimationFrame.bind(window));
  var vsyncs = 0, vsT0 = 0;
  (function vs(t) { if (!vsT0) vsT0 = t; vsyncs++; nativeRaf(vs); })(0);
  var frameTimes = [];
  [window.WebGL2RenderingContext, window.WebGLRenderingContext].filter(Boolean).forEach(function (C) {
    var clear = C.prototype.clear;
    C.prototype.clear = function () {
      var now = performance.now();
      if (!this.__spoonerTouching && (!frameTimes.length || now - frameTimes[frameTimes.length - 1] > 3)) frameTimes.push(now);
      if (frameTimes.length > 600) frameTimes.splice(0, 300);
      return clear.apply(this, arguments);
    };
  });
  function pacing() {
    var now = performance.now(), recent = frameTimes.filter(function (x) { return now - x < 10000; });
    var hz = vsT0 ? (vsyncs * 1000 / (now - vsT0)).toFixed(0) : "?";
    vsyncs = 0; vsT0 = now;
    if (recent.length < 3) return "screen ~" + hz + " Hz, 3D frames: none drawn";
    var buckets = {};
    for (var i = 1; i < recent.length; i++) { var d = Math.round(recent[i] - recent[i - 1]); var b = d > 100 ? ">100" : String(Math.round(d / 4) * 4); buckets[b] = (buckets[b] || 0) + 1; }
    var top = Object.keys(buckets).sort(function (a, b) { return buckets[b] - buckets[a]; }).slice(0, 5).map(function (k) { return k + "ms x" + buckets[k]; });
    return "screen ~" + hz + " Hz, 3D frames " + (recent.length / 10).toFixed(1) + "/s, spacing " + top.join(", ");
  }
  var orig = HTMLCanvasElement.prototype.getContext;
  HTMLCanvasElement.prototype.getContext = function (type) {
    var ctx = orig.apply(this, arguments);
    if (ctx && /webgl/.test(type) && !seen.has(this)) {
      seen.add(this);
      var id = ++n, c = this, last = "";
      c.addEventListener("webglcontextlost", function () { lost++; report("canvas" + id + " CONTEXT LOST"); });
      c.addEventListener("webglcontextrestored", function () { restored++; report("canvas" + id + " context restored"); });
      try {
        new ResizeObserver(function () {
          var s = c.clientWidth + "x" + c.clientHeight + " (backing " + c.width + "x" + c.height + ")";
          if (s !== last) { resizes++; last = s; if (resizes <= 20) report("canvas" + id + " size " + s); }
        }).observe(c);
      } catch (e) { }
      var a = ctx.getContextAttributes ? ctx.getContextAttributes() : {};
      report("canvas" + id + " created: " + type + " alpha=" + a.alpha + " preserveDrawingBuffer=" + a.preserveDrawingBuffer + " antialias=" + a.antialias);
    }
    return ctx;
  };
  // Live data feed timing: how evenly Spooner's service pushes updates to the page (api/stream).
  var feed = [];
  var ES = window.EventSource;
  if (ES) {
    window.EventSource = function (url, opts) {
      var es = opts !== undefined ? new ES(url, opts) : new ES(url);
      if (/api\/stream/.test(String(url))) es.addEventListener("message", function () { feed.push(performance.now()); if (feed.length > 2000) feed.splice(0, 1000); });
      return es;
    };
    window.EventSource.prototype = ES.prototype;
    ["CONNECTING", "OPEN", "CLOSED"].forEach(function (k) { window.EventSource[k] = ES[k]; });
  }
  function feedStats() {
    var now = performance.now(), r = feed.filter(function (x) { return now - x < 10000; });
    if (r.length < 3) return "live feed: " + r.length + " updates in 10 s";
    var d = []; for (var i = 1; i < r.length; i++) d.push(r[i] - r[i - 1]);
    d.sort(function (a, b) { return a - b; });
    var pct = function (p) { return Math.round(d[Math.min(d.length - 1, Math.floor(d.length * p))]); };
    return "live feed: " + (r.length / 10).toFixed(1) + " updates/s, gap median " + pct(0.5) + " ms, 90% " + pct(0.9) + " ms, max " + Math.round(d[d.length - 1]) + " ms";
  }

  setInterval(function () {
    report(feedStats());
    // How many pixels each 3D view is drawn at vs how many phone pixels it covers. 1.00 = crisp, like a PC.
    var tdpr = Number(window.__spoonerTrueDpr || 0) || window.devicePixelRatio;
    document.querySelectorAll("canvas").forEach(function (c, i) {
      var r = c.getBoundingClientRect();
      if (c.width > 1 && r.width > 1) report("canvas#" + (i + 1) + " drawn " + c.width + "px, shown on " + Math.round(r.width * tdpr) + " phone px -> x" + (r.width * tdpr / c.width).toFixed(2));
    });
    if (n) report("pacing: " + pacing() + (window.__spoonerKeepalive ? ", keepalive re-presents " + window.__spoonerKeepalive.touches : ""));
    if (n) report("summary: canvases=" + n + " lost=" + lost + " restored=" + restored + " sizeChanges=" + resizes
      + " dpr=" + window.devicePixelRatio + (window.__spoonerTrueDpr ? "(true)" : "") + " viewport=" + innerWidth + "x" + innerHeight + " displayFix=" + (window.__spoonerDisplayFix || "-") + " glFix=" + (window.__spoonerGlFix || "off")
      + " invariantShaders=" + (window.__spoonerGlStats ? window.__spoonerGlStats.invariantShaders : "-")
      + " offsetPasses=" + (window.__spoonerGlStats ? window.__spoonerGlStats.offsetPasses : "-"));
  }, 10000);
})();

// Diagnostics: watch Spooner's ship viewer (window.__viewer) from the inside. After every frame it draws,
// record the ship's position/rotation, camera and hologram brightness, plus the motion inputs from telemetry.
// Every 10 s, report which values snapped back and forth (A -> B -> A within two frames) - that is the flicker.
(function () {
  function report(t) { try { AndroidHost.post(JSON.stringify({ type: "debug", t: "3d motion " + t })); } catch (e) { } }
  var hist = [], fields = null, patched = null;
  function sample(v) {
    var m = v.model, c = v.camera, mo = v.mot || {}, u = v.holo && v.holo.uniforms;
    if (!m || !c) return null;
    return {
      "pos.x": m.position.x, "pos.y": m.position.y, "pos.z": m.position.z,
      "rot.x": m.rotation.x, "rot.y": m.rotation.y, "rot.z": m.rotation.z,
      "pivot.y": v.pivot ? v.pivot.rotation.y : 0,
      "cam.x": c.position.x, "cam.y": c.position.y, "cam.z": c.position.z,
      "yaw": v.yaw || 0, "pitch": v.pitch || 0,
      "holo.base": u && u.uBase ? u.uBase.value : 0, "holo.alpha": u && u.uAlpha ? u.uAlpha.value : 0,
      "in.still": mo.still ? 1 : 0, "in.turnRaw": mo.turnRaw || 0, "in.climbRaw": mo.climbRaw || 0,
      "in.fwd": mo.fwd || 0, "in.vs": mo.vs || 0, "in.speed": mo.sp || 0,
      "showcase": v.showcase ? 1 : 0, "gearUp": v.gearUp ? 1 : 0, "hullHit": v.hullHit || 0
    };
  }
  function patch() {
    var v = window.__viewer;
    if (!v || v === patched || typeof v.frame !== "function") return;
    var frame = v.frame;
    v.frame = function (t) {
      var r = frame.apply(this, arguments);
      var s = sample(this);
      if (s) { s.t = performance.now(); hist.push(s); if (hist.length > 1200) hist.splice(0, 600); }
      return r;
    };
    patched = v;
    report("watching the ship viewer");
  }
  setInterval(patch, 1000);
  setInterval(function () {
    var now = performance.now(), h = hist.filter(function (s) { return now - s.t < 10000; });
    if (!patched) return;
    if (h.length < 5) { report(h.length + " ship frames in 10 s"); return; }
    var keys = Object.keys(h[0]).filter(function (k) { return k !== "t"; }), out = [];
    keys.forEach(function (k) {
      var spikes = 0, biggest = 0, changes = 0, ex = "";
      for (var i = 2; i < h.length; i++) {
        var a = h[i - 2][k], b = h[i - 1][k], c = h[i][k];
        if (b !== a) changes++;
        var up = b - a, down = c - b, size = Math.min(Math.abs(up), Math.abs(down));
        // snapped away and back: opposite directions, and back to (nearly) where it was
        if (up * down < 0 && size > 1e-5 && Math.abs(c - a) < size * 0.5) {
          spikes++;
          if (size > biggest) { biggest = size; ex = a.toFixed(4) + ">" + b.toFixed(4) + ">" + c.toFixed(4); }
        }
      }
      if (spikes) out.push(k + " x" + spikes + " (biggest " + biggest.toPrecision(2) + ": " + ex + ")");
      else if (/^in\.|showcase|gearUp/.test(k) && changes) out.push(k + " changed " + changes + "x");
    });
    report(h.length + " ship frames in 10 s; snaps: " + (out.length ? out.join("; ") : "none"));
  }, 10000);
})();
