/* RedPlus: bloqueo de anuncios, segundo plano, SponsorBlock, velocidad, repetir */
(function () {
  if (window.__redplus) return;
  window.__redplus = true;

  var cfg = window.__redplusCfg || {};
  window.__redplusSetCfg = function (c) { cfg = c || {}; window.__redplusCfg = cfg; };
  function on(k, def) { return cfg[k] === undefined ? def : cfg[k]; }
  var bridge = function () { return window.RedPlusBridge; };

  // Registro interno (se ve con una pulsación larga en Ajustes > Acerca de).
  var LOG = window.__redplusLogs = [];
  function log(m) {
    var v = document.querySelector('video');
    var d = new Date();
    LOG.push(d.toTimeString().slice(0, 8) + ' ' + (v ? v.currentTime.toFixed(1) : '-') + ' ' + m);
    if (LOG.length > 150) LOG.shift();
  }
  window.__redplusLog = log;

  // Controlar el video a través del reproductor de YouTube (y no a sus espaldas) evita que
  // YouTube y RedPlus se peleen: si se toca el <video> directamente, YouTube lo vuelve a
  // pausar y queda "como disco rayado".
  function ytp() {
    var p = document.getElementById('movie_player');
    return p && typeof p.playVideo === 'function' ? p : null;
  }
  function doPlay(why) {
    log('play<' + why);
    var p = ytp();
    try { if (p) p.playVideo(); } catch (e) {}
    setTimeout(function () {
      var v = document.querySelector('video');
      if (v && v.paused && !window.__redplusUserPaused) v.play().catch(function () {});
    }, p ? 700 : 0);
  }
  function doPause(why) {
    log('pause<' + why);
    var p = ytp();
    try { if (p) { p.pauseVideo(); } } catch (e) {}
    var v = document.querySelector('video');
    if (v && !v.paused) v.pause();
  }
  function doSeek(sec) {
    var p = ytp();
    try { if (p && p.seekTo) { p.seekTo(sec, true); return; } } catch (e) {}
    var v = document.querySelector('video');
    if (v) v.currentTime = sec;
  }
  // Volumen guardado como "con sonido" y autoplay interno de YouTube apagado
  // (así YouTube no salta a videos aleatorios; RedPlus controla el orden de la cola).
  try {
    var now0 = Date.now();
    localStorage.setItem('yt-player-volume', JSON.stringify({
      data: JSON.stringify({ volume: 100, muted: false }), expiration: now0 + 2592000000, creation: now0 }));
    localStorage.setItem('yt-player-autonav-state', JSON.stringify({
      data: '1', expiration: now0 + 2592000000, creation: now0 }));
  } catch (e) {}

  /* ---------- 1. Reproducción en segundo plano ---------- */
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

  // Estado que controla la app: si está en segundo plano y si el usuario pausó a propósito.
  window.__redplusBg = false;
  window.__redplusUserPaused = false;
  window.__redplusSetBg = function (bg) {
    var v = document.querySelector('video');
    window.__redplusUserPaused = v ? v.paused : true;
    window.__redplusBg = bg;
    if (bg && window.__redplusMiniFrames) window.__redplusMiniFrames(false);
  };

  /* ---------- 2. Quitar anuncios de las respuestas del reproductor ---------- */
  var AD_KEYS = ['adPlacements', 'adSlots', 'playerAds'];
  // Si YouTube rechaza el video con los anuncios quitados, la app recarga sin quitarlos
  // (los anuncios que lleguen se siguen saltando y silenciando).
  var PRUNE = true;
  try { var b0 = bridge(); if (b0 && b0.prune) PRUNE = !!b0.prune(); } catch (e) {}
  var playReported = '';
  function reportPlayability(st, reason) {
    var key = videoId() + '|' + st;
    if (playReported === key) return;
    playReported = key;
    log('playability ' + st + ' ' + (reason || ''));
    try { var b = bridge(); if (b && b.onPlayability) b.onPlayability(String(st), String(reason || '')); } catch (e) {}
  }
  function textOf(r) {
    if (!r) return '';
    if (r.simpleText) return r.simpleText;
    if (r.runs) return r.runs.map(function (x) { return x.text; }).join('');
    return '';
  }
  function checkPlayability(o) {
    var ps = o && o.playabilityStatus;
    if (!ps || !ps.status) return;
    if (ps.status === 'OK' && !o.videoDetails) return;
    var reason = ps.reason || '';
    try {
      var em = ps.errorScreen && ps.errorScreen.playerErrorMessageRenderer;
      if (em) reason = textOf(em.reason) || reason;
      var pi = ps.errorScreen && ps.errorScreen.playerInterstitialRenderer;
      if (pi && pi.content && pi.content.interstitialViewModel && pi.content.interstitialViewModel.title) {
        reason = pi.content.interstitialViewModel.title.content || reason;
      }
    } catch (e) {}
    reportPlayability(ps.status, reason);
  }
  // Sonido completo: YouTube baja el volumen de las canciones fuertes ("normalización");
  // quitando estos datos el video suena a su volumen original.
  function fullSound(o) {
    if (!o || typeof o !== 'object' || !on('fullvolume', true)) return;
    var pc = o.playerConfig && o.playerConfig.audioConfig;
    if (pc) {
      delete pc.loudnessDb; delete pc.perceptualLoudnessDb; delete pc.loudnessTargetLufs;
      pc.enablePerFormatLoudness = false;
    }
    var f = o.streamingData && o.streamingData.adaptiveFormats;
    if (f) for (var i = 0; i < f.length; i++) { if (f[i]) { delete f[i].loudnessDb; delete f[i].trackAbsoluteLoudnessLkfs; } }
  }
  function strip(o, depth) {
    try { if (o && depth === 0) { checkPlayability(o); fullSound(o); if (o.playerResponse) { checkPlayability(o.playerResponse); fullSound(o.playerResponse); } } } catch (e) {}
    if (!on('adblock', true) || !PRUNE) return o;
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

  /* ---------- 3. CSS: ocultar anuncios + modo ventana flotante ---------- */
  var AD_CSS = [
    'ytm-promoted-sparkles-web-renderer', 'ytm-promoted-video-renderer', 'ytm-companion-ad-renderer',
    'ad-slot-renderer', 'ytm-ad-slot-renderer', 'ytd-ad-slot-renderer', 'ytd-in-feed-ad-layout-renderer',
    'ytd-banner-promo-renderer', 'ytd-statement-banner-renderer', 'ytd-promoted-sparkles-web-renderer',
    'ytd-display-ad-renderer', 'ytd-companion-slot-renderer', 'ytd-action-companion-ad-renderer',
    'ytm-mealbar-promo-renderer', 'ytm-open-app-button-renderer', '.mobile-topbar-header-open-app', 'ytm-app-promo-renderer', 'ytm-upsell-dialog-renderer', 'ytm-paid-content-overlay-renderer', 'ytm-statement-banner-renderer',
    '.ytp-ad-overlay-container', '.ytp-ad-message-container', '.ytp-ad-image-overlay',
    '#player-ads', '#masthead-ad', 'ytm-item-section-renderer:has(ad-slot-renderer)',
    'ytm-rich-item-renderer:has(ad-slot-renderer)', 'ytd-rich-item-renderer:has(ytd-ad-slot-renderer)'
  ].join(',') + '{display:none!important}';
  var PIP_CSS =
    'html.redplus-pip,html.redplus-pip body{overflow:hidden!important;background:#000!important}' +
    'html.redplus-pip video{position:fixed!important;top:0!important;left:0!important;width:100vw!important;' +
    'height:100vh!important;z-index:2147483646!important;background:#000!important;object-fit:contain!important}' +
    '#redplus-toast{position:fixed;left:50%;bottom:88px;transform:translateX(-50%);background:rgba(20,20,20,.92);' +
    'color:#fff;font:14px sans-serif;padding:8px 14px;border-radius:18px;z-index:2147483647;pointer-events:none;' +
    'transition:opacity .3s;border:1px solid #e50914}';
  function addCss() {
    var root = document.head || document.documentElement;
    if (!root) return;
    var s = document.getElementById('redplus-css');
    if (!s) { s = document.createElement('style'); s.id = 'redplus-css'; root.appendChild(s); }
    var want = (on('adblock', true) ? AD_CSS : '') + PIP_CSS;
    if (s.textContent !== want) s.textContent = want;
  }
  window.__redplusPip = function (onPip) {
    document.documentElement.classList.toggle('redplus-pip', !!onPip);
  };

  function toast(msg) {
    if (!document.body) return;
    var t = document.getElementById('redplus-toast');
    if (!t) { t = document.createElement('div'); t.id = 'redplus-toast'; document.body.appendChild(t); }
    t.textContent = msg;
    t.style.opacity = '1';
    clearTimeout(t._h);
    t._h = setTimeout(function () { t.style.opacity = '0'; }, 2200);
  }
  window.__redplusToast = toast;

  /* ---------- 4. Video: estado, segundo plano, velocidad, repetir ---------- */
  var hooked = null, resumes = [];
  function videoId() {
    var m = location.href.match(/[?&]v=([\w-]{11})/) || location.pathname.match(/\/(?:shorts|live|embed)\/([\w-]{11})/);
    return m ? m[1] : '';
  }
  function title() {
    var t = document.querySelector('.slim-video-information-title, .slim-video-metadata-header h2, h1.title, ytm-slim-video-information-renderer h2');
    var s = (t && t.textContent.trim()) || document.title || '';
    return s.replace(/ - YouTube$/, '');
  }
  function author() {
    var a = document.querySelector('.slim-owner-channel-name, ytm-slim-owner-renderer .slim-owner-channel-name, .ytm-channel-name');
    return a ? a.textContent.trim() : '';
  }
  function report(v) {
    if (!videoId()) return; // ignora vistas previas
    try {
      var b = bridge();
      if (b) b.onState(!v.paused, title(), author(), videoId(),
        Math.floor((isFinite(v.duration) ? v.duration : 0) * 1000), Math.floor(v.currentTime * 1000));
    } catch (e) {}
  }
  function hookVideo(v) {
    if (hooked === v) return;
    hooked = v;
    ['play', 'playing', 'pause', 'ended', 'loadedmetadata', 'seeked', 'ratechange'].forEach(function (ev) {
      v.addEventListener(ev, function () { report(v); });
    });
    v.addEventListener('loadedmetadata', function () {
      var sp = on('speed', 1);
      if (sp && sp !== 1 && !isAd()) { try { v.playbackRate = sp; } catch (e) {} }
    });
    // Si el sistema pausa el video estando en segundo plano (y no fue el usuario), lo reanudamos.
    v.addEventListener('pause', function () {
      if (window.__redplusBg && !window.__redplusUserPaused && !v.ended && videoId()) {
        var t = Date.now();
        resumes = resumes.filter(function (x) { return t - x < 60000; });
        if (resumes.length >= 3) { log('bg-resume limit'); return; }
        resumes.push(t);
        setTimeout(function () { if (v.paused && !window.__redplusUserPaused) doPlay('bg'); }, 400);
      }
    });
    ['play', 'pause', 'waiting', 'playing', 'stalled', 'seeking', 'emptied', 'error', 'ended'].forEach(function (ev) {
      v.addEventListener(ev, function () { log('ev:' + ev + (ev === 'error' && v.error ? ' ' + v.error.code : '')); });
    });
    v.addEventListener('volumechange', function () {
      log('ev:volume muted=' + v.muted + ' vol=' + v.volume.toFixed(2));
      // RedPlus no tiene control de volumen propio (se usan los botones del teléfono): si YouTube
      // baja el volumen del video por su cuenta, se devuelve al 100 %.
      if (on('fullvolume', true) && !v.muted && v.volume < 0.99 && !isAd()) {
        setTimeout(function () { if (!v.muted && v.volume < 0.99 && !isAd()) v.volume = 1; }, 0);
      }
    });
    v.addEventListener('playing', function () { if (!isAd()) ensureSound(v); });
  }

  /* ---------- 5. Saltar anuncios de video que logren colarse ---------- */
  var mutedByUs = false;
  function isAd() {
    var player = document.querySelector('.html5-video-player, #movie_player');
    var adUi = document.querySelector(
      '.ytp-ad-player-overlay, .ytp-ad-player-overlay-layout, .ytp-ad-text, .ytp-ad-preview-container, ' +
      '.ytp-ad-module .ytp-ad-duration-remaining, .ad-simple-attributed-string, .ytm-ad-overlay');
    return !!(player && player.classList.contains('ad-showing') && adUi);
  }
    function skipAds(v) {
    if (!on('adblock', true)) return;
    if (isAd()) {
      if (!v.muted) { v.muted = true; mutedByUs = true; }
      if (isFinite(v.duration) && v.duration > 0 && v.duration < 180) v.currentTime = v.duration;
    } else {
      if (mutedByUs) { v.muted = false; mutedByUs = false; }
    }
    var btns = document.querySelectorAll(
      '.ytp-ad-skip-button, .ytp-ad-skip-button-modern, .ytp-skip-ad-button, ' +
      '.ytp-ad-skip-button-container button, [id^="skip-button"] button, .ytm-skip-ad-button');
    for (var i = 0; i < btns.length; i++) { try { btns[i].click(); } catch (e) {} }
  }

  /* ---------- 6. SponsorBlock: salta patrocinios, autopromoción, "suscríbete" ---------- */
  var sbId = '', sbSegs = [];
  function loadSponsor(id) {
    sbId = id; sbSegs = [];
    if (!id || !on('sponsorblock', true)) return;
    var cats = encodeURIComponent(JSON.stringify(['sponsor', 'selfpromo', 'interaction', 'music_offtopic']));
    fetch('https://sponsor.ajay.app/api/skipSegments?videoID=' + id + '&categories=' + cats)
      .then(function (r) { return r.ok ? r.text() : '[]'; })
      .then(function (t) {
        if (sbId !== id) return;
        var arr = origParse(t);
        sbSegs = (arr || []).map(function (s) { return { a: s.segment[0], b: s.segment[1], c: s.category, u: s.UUID }; });
      }).catch(function () {});
  }
  function sponsor(v) {
    var id = videoId();
    if (id !== sbId) loadSponsor(id);
    if (!on('sponsorblock', true) || isAd()) return;
    var t = v.currentTime;
    for (var i = 0; i < sbSegs.length; i++) {
      var s = sbSegs[i];
      if (!s.done && t >= s.a && t < s.b - 0.4) {
        s.done = true;   // cada segmento se salta una sola vez: nunca se queda brincando
        log('sponsor ' + s.c + ' -> ' + s.b.toFixed(1));
        if (!isFinite(v.duration) || s.b < v.duration - 1) doSeek(s.b);
        break;
      }
    }
  }

  /* ---------- Bucle principal ---------- */
  /* ---------- 7. Modo reproductor nativo: sólo se ve la imagen del video ---------- */
  var PLAYER_CSS =
    'html.redplus-player,html.redplus-player body{background:#000!important;overflow:hidden!important}' +
    'html.redplus-player body{visibility:hidden!important}' +
    'html.redplus-player video{visibility:visible!important;position:fixed!important;top:0!important;left:0!important;' +
    'width:100vw!important;height:100vh!important;max-width:none!important;max-height:none!important;' +
    'z-index:2147483647!important;object-fit:contain!important;background:#000!important;transform:none!important;' +
    'margin:0!important}' +
    // Miniatura: solo el <video> se dibuja pequeño en la esquina; la página no cambia de tamaño.
    'html.redplus-mini video{width:var(--rp-mw,114px)!important;height:var(--rp-mh,64px)!important;object-fit:cover!important}';
  window.__redplusMini = function (on, w, h) {
    var d = document.documentElement;
    if (w) d.style.setProperty('--rp-mw', w + 'px');
    if (h) d.style.setProperty('--rp-mh', h + 'px');
    d.classList.toggle('redplus-mini', !!on);
    log('mini ' + (on ? 'en vivo' : 'off'));
  };
  // Miniatura en movimiento: el reproductor sigue grande (detrás de la lista) y aquí se copian
  // cuadros pequeños del video para la barra mini, ~10 por segundo.
  var frameCheck = 0, frameTimer = 0, frameCanvas = null, frameLastT = -1, frameFails = 0;
  window.__redplusMiniFrames = function (on, w, h) {
    clearInterval(frameTimer); frameTimer = 0; frameLastT = -1;
    if (!on) return;
    if (!frameCanvas) frameCanvas = document.createElement('canvas');
    frameCanvas.width = w || 228; frameCanvas.height = h || 128;
    var ctx = frameCanvas.getContext('2d');
    frameTimer = setInterval(function () {
      if (window.__redplusBg) return;
      var v = document.querySelector('video'), b = bridge();
      if (!v || v.paused || !b || !b.onFrame || v.readyState < 2 || !v.videoWidth) return;
      if (v.currentTime === frameLastT) return;
      frameLastT = v.currentTime;
      try {
        var cw = frameCanvas.width, ch = frameCanvas.height;
        var s = Math.max(cw / v.videoWidth, ch / v.videoHeight);
        var dw = v.videoWidth * s, dh = v.videoHeight * s;
        ctx.drawImage(v, (cw - dw) / 2, (ch - dh) / 2, dw, dh);
        var url = frameCanvas.toDataURL('image/jpeg', 0.7);
        b.onFrame(url.substring(url.indexOf(',') + 1));
      } catch (e) {
        if (++frameFails <= 3) log('frame error ' + e.name);
        if (frameFails > 20) { clearInterval(frameTimer); frameTimer = 0; }
      }
    }, 100);
  };
  var soundFor = '', soundTries = 0;
  function ensureSound(v) {
    if (!v.muted && v.volume > 0.05) return;
    var id = videoId();
    if (soundFor !== id) { soundFor = id; soundTries = 0; }
    if (soundTries >= 3) return;
    soundTries++;
    log('unmute #' + soundTries);
    var p = ytp();
    try { if (p && p.unMute) p.unMute(); if (p && p.setVolume) p.setVolume(100); } catch (e) {}
    if (v.muted) v.muted = false;
    if (v.volume <= 0.05) v.volume = 1;
    mutedByUs = false;
  }
  function applyQuality(q) {
    var p = ytp();
    if (!p) return;
    try {
      if (!q || q === 'auto' || q === 'default') {
        if (p.setPlaybackQualityRange) p.setPlaybackQualityRange('tiny', 'highres');
        if (p.setPlaybackQuality) p.setPlaybackQuality('default');
      } else {
        if (p.setPlaybackQualityRange) p.setPlaybackQualityRange(q, q);
        if (p.setPlaybackQuality) p.setPlaybackQuality(q);
      }
    } catch (e) {}
  }
  function disableAutonav() {
    var p = ytp();
    try { if (p && p.setAutonavState) p.setAutonavState(1); } catch (e) {}
  }
  // Vigilante: si el video dice "reproduciendo" pero el tiempo no avanza, se destraba
  // solo (máximo 3 veces por video, para no quedar como disco rayado).
  var wdT = -1, wdMove = 0, wdLast = 0, wdId = '', wdCount = 0;
  function watchdog(v, now) {
    var id = videoId();
    if (id !== wdId) { wdId = id; wdCount = 0; }
    if (v.paused || v.ended || isAd() || !id) { wdMove = now; wdT = v.currentTime; return; }
    if (v.currentTime !== wdT) { wdT = v.currentTime; wdMove = now; return; }
    if (now - wdMove < 4000 || now - wdLast < 8000 || wdCount >= 3) return;
    wdLast = now; wdCount++;
    log('trabado rs=' + v.readyState + ' ns=' + v.networkState + ' -> destrabar #' + wdCount);
    doSeek(Math.max(0, v.currentTime - 0.3));
    doPlay('destrabar');
  }
  window.__redplusKick = function () {
    var v = vid(); if (!v) return;
    window.__redplusUserPaused = false;
    log('kick rs=' + v.readyState + ' paused=' + v.paused);
    if (!v.paused && v.readyState < 3) doSeek(Math.max(0, v.currentTime - 0.3));
    doPlay('kick');
  };
  var fixedFor = null, started = false, lastTick = 0, endedFor = '', autonavOffFor = '';
  function playerTick(v) {
    var root = document.head || document.documentElement;
    if (root && !document.getElementById('redplus-player-css')) {
      var st = document.createElement('style'); st.id = 'redplus-player-css'; st.textContent = PLAYER_CSS; root.appendChild(st);
    }
    document.documentElement.classList.add('redplus-player');
    if (!v) return;
    var curId = videoId();
    if (curId && autonavOffFor !== curId) {
      autonavOffFor = curId;
      disableAutonav();
    }
    if (fixedFor !== v) {
      // Quita transformaciones de los contenedores para que el video ocupe toda la vista.
      fixedFor = v; started = false;
      for (var el = v.parentElement; el && el !== document.documentElement; el = el.parentElement) {
        try {
          el.style.setProperty('transform', 'none', 'important');
          el.style.setProperty('contain', 'none', 'important');
          el.style.setProperty('filter', 'none', 'important');
          el.style.setProperty('will-change', 'auto', 'important');
          el.style.setProperty('perspective', 'none', 'important');
        } catch (e) {}
      }
      v.addEventListener('ended', function () {
        var id = videoId();
        if (endedFor === id) return;
        endedFor = id;
        try { bridge() && bridge().onEnded(id); } catch (e) {}
      });
      v.addEventListener('play', function () { endedFor = ''; });
    }
    // Arranca solo (salvo que el usuario haya pausado).
    if (!started && v.readyState >= 2 && !isAd()) {
      started = true;
      disableAutonav();
      var qPref = on('quality', 'auto');
      if (qPref && qPref !== 'auto') applyQuality(qPref);
      var sp = on('speed', 1);
      if (sp && sp !== 1) { try { v.playbackRate = sp; } catch (e) {} }
      if (v.paused && !window.__redplusUserPaused) doPlay('start');
      if (!v.paused) ensureSound(v);
    }
    var now = Date.now();
    watchdog(v, now);
    // Página nueva estando en mini (p. ej. siguiente video): la app sigue pidiendo cuadros.
    if (now - frameCheck > 1000) {
      frameCheck = now;
      try {
        var bb = bridge(), want = !window.__redplusBg && bb && bb.framesWanted ? bb.framesWanted() : '';
        if (want && !frameTimer) { var wh = String(want).split('x'); window.__redplusMiniFrames(true, +wh[0], +wh[1]); }
        else if (!want && frameTimer) window.__redplusMiniFrames(false);
      } catch (e) {}
    }
    if (now - lastTick > 450) {
      lastTick = now;
      try {
        var b = bridge();
        if (b && isAd() && b.onAd) b.onAd();
        if (b && !isAd()) b.onTick(Math.floor(v.currentTime * 1000),
          Math.floor((isFinite(v.duration) ? v.duration : 0) * 1000),
          !v.paused, !v.paused && v.readyState < 3);
      } catch (e) {}
    }
  }

  function domError() {
    try {
      var pr = window.ytInitialPlayerResponse;
      if (pr && pr.playabilityStatus && pr.playabilityStatus.status && pr.playabilityStatus.status !== 'OK') {
        checkPlayability(pr);
        return;
      }
    } catch (e) {}
    var e = document.querySelector('.ytp-error .ytp-error-content-wrap-reason, ytm-player-error-message-renderer, .player-error-message-container, .ytp-error-content');
    var t = e && e.textContent ? e.textContent.trim() : '';
    if (t) reportPlayability('DOM_ERROR', t.slice(0, 200));
  }
  var domErrAt = 0;
  function tick() {
    addCss();
    if (on('player', false) && Date.now() - domErrAt > 1000) { domErrAt = Date.now(); try { domError(); } catch (e) {} }
    var v = document.querySelector('video');
    if (on('player', false)) playerTick(v);
    if (!v) return;
    hookVideo(v);
    skipAds(v);
    sponsor(v);
    var lp = !!on('loop', false);
    if (v.loop !== lp) v.loop = lp;
  }
  setInterval(tick, 250);

  /* ---------- Control desde la notificación / menú ---------- */
  function vid() { return document.querySelector('video'); }
  window.__redplusToggle = function () {
    var v = vid(); if (!v) return;
    if (v.paused) { window.__redplusUserPaused = false; doPlay('user'); }
    else if (v.readyState < 3 && Date.now() - wdMove > 1500) { window.__redplusKick(); } // trabado: no pausar, destrabar
    else { window.__redplusUserPaused = true; doPause('user'); }
  };
  window.__redplusPlay = function () { window.__redplusUserPaused = false; doPlay('cmd'); };
  window.__redplusPause = function () { window.__redplusUserPaused = true; doPause('cmd'); };
  // Cambio rápido de video dentro del mismo reproductor (sin recargar la página): siguiente
  // canción al instante, también con la pantalla apagada. Si no se puede, la app recarga.
  window.__redplusLoad = function (id, start) {
    var p = ytp();
    if (!p || typeof p.loadVideoById !== 'function' || !/^[\w-]{11}$/.test(id)) return false;
    try { history.replaceState(history.state, '', '/watch?v=' + id); } catch (e) {}
    try { window.ytInitialPlayerResponse = null; } catch (e) {}
    window.__redplusUserPaused = false;
    endedFor = '';
    wdCount = 0;
    wdT = -1;
    wdMove = Date.now();
    playReported = '';
    soundFor = '';
    soundTries = 0;
    started = false;
    autonavOffFor = '';
    loadSponsor(id);
    disableAutonav();
    try { p.loadVideoById({ videoId: id, startSeconds: start || 0 }); } catch (e) { log('spa error ' + e); return false; }
    log('spa load ' + id);
    setTimeout(function () {
      var idOk = false;
      try { var d = p.getVideoData && p.getVideoData(); idOk = !!d && d.video_id === id; } catch (e) {}
      var v = document.querySelector('video');
      var mediaOk = !!(v && (v.readyState >= 1 || (isFinite(v.duration) && v.duration > 0)));
      if (idOk && mediaOk) {
        disableAutonav();
        var sp = on('speed', 1);
        if (sp && sp !== 1 && !isAd()) { try { v.playbackRate = sp; } catch (e) {} }
        var qPref = on('quality', 'auto');
        if (qPref && qPref !== 'auto') applyQuality(qPref);
        if (v.paused && !window.__redplusUserPaused) doPlay('spa');
      } else {
        log('spa no arrancó (idOk=' + idOk + ' mediaOk=' + mediaOk + ')');
        try { var b = bridge(); if (b && b.onFastFail) b.onFastFail(id); } catch (e) {}
      }
    }, 3000);
    return true;
  };
  window.__redplusQualities = function () {
    var p = ytp();
    if (!p) return JSON.stringify({ current: 'auto', levels: [] });
    try {
      var levels = p.getAvailableQualityLevels ? p.getAvailableQualityLevels() : [];
      var cur = p.getPlaybackQuality ? p.getPlaybackQuality() : 'auto';
      return JSON.stringify({ current: cur || 'auto', levels: levels || [] });
    } catch (e) {
      return JSON.stringify({ current: 'auto', levels: [] });
    }
  };
  window.__redplusSetQuality = function (q) {
    cfg.quality = q || 'auto';
    applyQuality(cfg.quality);
    log('quality ' + cfg.quality);
  };
  window.__redplusSeek = function (d) { var v = vid(); if (v) doSeek(Math.max(0, v.currentTime + d)); };
  window.__redplusSeekTo = function (s) { doSeek(s); };
  window.__redplusSpeed = function (s) { var v = vid(); if (v) v.playbackRate = s; };
  window.__redplusInfo = function () { var v = vid(); return JSON.stringify({ id: videoId(), title: title(), playing: v ? !v.paused : false }); };
})();
