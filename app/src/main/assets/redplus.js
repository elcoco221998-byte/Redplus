/* RedPlus: bloqueo de anuncios + reproducción en segundo plano para YouTube */
(function () {
  if (window.__redplus) return;
  window.__redplus = true;

  /* ---------- 1. Reproducción en segundo plano ----------
   * YouTube pausa el video cuando la página deja de ser visible.
   * Hacemos que la página crea que siempre está visible. */
  try {
    var dp = Document.prototype;
    Object.defineProperty(dp, 'hidden', { get: function () { return false; }, configurable: true });
    Object.defineProperty(dp, 'webkitHidden', { get: function () { return false; }, configurable: true });
    Object.defineProperty(dp, 'visibilityState', { get: function () { return 'visible'; }, configurable: true });
    Object.defineProperty(dp, 'webkitVisibilityState', { get: function () { return 'visible'; }, configurable: true });
    dp.hasFocus = function () { return true; };
  } catch (e) {}
  ['visibilitychange', 'webkitvisibilitychange', 'pagehide', 'blur', 'freeze'].forEach(function (ev) {
    var stop = function (e) { e.stopImmediatePropagation(); };
    window.addEventListener(ev, stop, true);
    document.addEventListener(ev, stop, true);
  });

  /* ---------- 2. Quitar anuncios de las respuestas del reproductor ---------- */
  var AD_KEYS = ['adPlacements', 'adSlots', 'playerAds', 'adBreakHeartbeatParams'];
  function strip(o, depth) {
    if (!o || typeof o !== 'object' || depth > 4) return o;
    for (var i = 0; i < AD_KEYS.length; i++) {
      if (AD_KEYS[i] in o) { try { delete o[AD_KEYS[i]]; } catch (e) {} }
    }
    if (o.playerResponse) strip(o.playerResponse, depth + 1);
    if (Array.isArray(o)) for (var j = 0; j < o.length && j < 10; j++) strip(o[j], depth + 1);
    return o;
  }
  var origParse = JSON.parse;
  JSON.parse = function () {
    var r = origParse.apply(this, arguments);
    try { strip(r, 0); } catch (e) {}
    return r;
  };
  if (window.Response && Response.prototype.json) {
    var origJson = Response.prototype.json;
    Response.prototype.json = function () {
      return origJson.apply(this, arguments).then(function (r) { try { strip(r, 0); } catch (e) {} return r; });
    };
  }
  ['ytInitialPlayerResponse', 'playerResponse'].forEach(function (name) {
    var val = window[name];
    try {
      Object.defineProperty(window, name, {
        configurable: true,
        get: function () { return val; },
        set: function (v) { val = strip(v, 0); }
      });
    } catch (e) {}
  });

  /* ---------- 3. Ocultar banners / anuncios del feed ---------- */
  var CSS = [
    'ytm-promoted-sparkles-web-renderer', 'ytm-promoted-video-renderer', 'ytm-companion-ad-renderer',
    'ad-slot-renderer', 'ytm-ad-slot-renderer', 'ytd-ad-slot-renderer', 'ytd-in-feed-ad-layout-renderer',
    'ytd-banner-promo-renderer', 'ytd-statement-banner-renderer', 'ytd-promoted-sparkles-web-renderer',
    'ytd-display-ad-renderer', 'ytd-companion-slot-renderer', 'ytd-action-companion-ad-renderer',
    'ytd-player-legacy-desktop-watch-ads-renderer', 'ytm-mealbar-promo-renderer',
    'ytm-paid-content-overlay-renderer', 'ytm-statement-banner-renderer',
    '.ytp-ad-overlay-container', '.ytp-ad-message-container', '.ytp-ad-image-overlay',
    '#player-ads', '#masthead-ad', '.ytd-merch-shelf-renderer', 'ytm-item-section-renderer:has(ad-slot-renderer)',
    'ytm-rich-item-renderer:has(ad-slot-renderer)', 'ytd-rich-item-renderer:has(ytd-ad-slot-renderer)'
  ].join(',') + '{display:none!important}';
  function addCss() {
    if (document.getElementById('redplus-css')) return;
    var root = document.head || document.documentElement;
    if (!root) return;
    var s = document.createElement('style');
    s.id = 'redplus-css';
    s.textContent = CSS;
    root.appendChild(s);
  }

  /* ---------- 4. Saltar anuncios de video que logren colarse ---------- */
  var mutedByUs = false;
  var hooked = null;
  function report(v) {
    try {
      if (window.RedPlusBridge) {
        var t = (document.title || '').replace(/ - YouTube$/, '');
        window.RedPlusBridge.onState(!v.paused, t);
      }
    } catch (e) {}
  }
  function hookVideo(v) {
    if (hooked === v) return;
    hooked = v;
    ['play', 'playing', 'pause', 'ended', 'loadedmetadata'].forEach(function (ev) {
      v.addEventListener(ev, function () { report(v); });
    });
  }
  function tick() {
    addCss();
    var v = document.querySelector('video');
    if (v) hookVideo(v);
    var player = document.querySelector('.html5-video-player, #movie_player');
    // Sólo se considera anuncio si el reproductor lo marca Y se ve la interfaz del anuncio.
    // (Así nunca se adelanta un video normal.)
    var adUi = document.querySelector(
      '.ytp-ad-player-overlay, .ytp-ad-player-overlay-layout, .ytp-ad-text, .ytp-ad-preview-container, ' +
      '.ytp-ad-module .ytp-ad-duration-remaining, .ad-simple-attributed-string, .ytm-ad-overlay, ytm-companion-ad-renderer');
    var adShowing = player && player.classList.contains('ad-showing') && adUi;
    if (adShowing && v) {
      if (!v.muted) { v.muted = true; mutedByUs = true; }
      // Los anuncios duran poco; nunca se adelanta algo de más de 3 minutos.
      if (isFinite(v.duration) && v.duration > 0 && v.duration < 180) v.currentTime = v.duration;
    } else if (v && mutedByUs) {
      v.muted = false;
      mutedByUs = false;
    }
    var btns = document.querySelectorAll(
      '.ytp-ad-skip-button, .ytp-ad-skip-button-modern, .ytp-skip-ad-button, ' +
      '.ytp-ad-skip-button-container button, [id^="skip-button"] button, .ytm-skip-ad-button');
    for (var i = 0; i < btns.length; i++) { try { btns[i].click(); } catch (e) {} }
  }
  setInterval(tick, 250);

  /* ---------- 5. Control desde la notificación ---------- */
  window.__redplusToggle = function () {
    var v = document.querySelector('video');
    if (!v) return;
    if (v.paused) v.play(); else v.pause();
  };
  window.__redplusPlay = function () { var v = document.querySelector('video'); if (v) v.play(); };
  window.__redplusPause = function () { var v = document.querySelector('video'); if (v) v.pause(); };
})();
