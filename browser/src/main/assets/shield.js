/*
 * shield.js - Motor anti-fingerprint nativo del navegador.
 *
 * Se inyecta desde el propio navegador (no es una extension) con
 * WebViewCompat.addDocumentStartJavaScript, en TODOS los frames, ANTES de que
 * corra cualquier script de la pagina. Por eso la pagina nunca ve los valores
 * reales: cuando su primer script se ejecuta, las APIs ya estan parcheadas.
 *
 * Idea central (igual que el "farbling" de Brave): no se devuelven valores
 * aleatorios en cada llamada -- eso seria detectable y te marcaria como raro --
 * sino valores ESTABLES dentro de un mismo sitio y DISTINTOS entre sitios,
 * derivados de  seed = hash(secreto_de_sesion + eTLD+1).  Resultado: cada sitio
 * ve una huella coherente y creible, pero ninguna sirve para cruzarte con otro
 * sitio, y al reiniciar el navegador (o rotar el secreto) la huella cambia.
 */
(function () {
    'use strict';

    var CFG = __SHIELD_CONFIG__;
    if (!CFG || !CFG.level) return;

    // Vale igual para la pagina y para dentro de un Worker (abajo se parchea
    // el constructor Worker para que el blindaje viaje a los workers: si no,
    // una pagina mide la huella dentro de un worker y se salta todo esto).
    var win = typeof window !== 'undefined' ? window : self;
    var doc = typeof document !== 'undefined' ? document : null;
    var IN_WORKER = typeof WorkerGlobalScope !== 'undefined' && self instanceof WorkerGlobalScope;
    var L2 = CFG.level >= 2;              // nivel agresivo
    var F = CFG.flags || {};
    var errors = [];

    /* ------------------------------------------------------------------ *
     * Referencias nativas guardadas antes de tocar nada.                 *
     * ------------------------------------------------------------------ */
    var nativeFnToString = Function.prototype.toString;
    var defineProperty = Object.defineProperty;
    var getOwnPropertyDescriptor = Object.getOwnPropertyDescriptor;
    var createElement = doc ? Document.prototype.createElement : null;
    var fround = Math.fround || function (x) { return x; };

    /* ------------------------------------------------------------------ *
     * Camuflaje: toda funcion o getter que reemplacemos debe verse        *
     * "[native code]". Las librerias de fingerprinting (FingerprintJS,    *
     * CreepJS...) justamente buscan funciones parcheadas, y encontrarlas  *
     * es MAS delator que la huella original.                             *
     * ------------------------------------------------------------------ */
    var fakeSource = new WeakMap();

    function cloak(fn, name, arity) {
        try {
            defineProperty(fn, 'name', { value: name, configurable: true });
            defineProperty(fn, 'length', { value: arity === undefined ? 0 : arity, configurable: true });
            fakeSource.set(fn, 'function ' + name + '() { [native code] }');
        } catch (e) {}
        return fn;
    }

    var patchedToString = function toString() {
        var s = fakeSource.get(this);
        if (s !== undefined) return s;
        return nativeFnToString.call(this);
    };
    cloak(patchedToString, 'toString', 0);
    try { Function.prototype.toString = patchedToString; } catch (e) { errors.push('toString'); }

    // Reemplaza un metodo de un prototipo dejandolo indistinguible de nativo.
    function replace(obj, key, factory) {
        try {
            var desc = getOwnPropertyDescriptor(obj, key);
            if (!desc) return false;
            if (typeof desc.value === 'function') {
                var orig = desc.value;
                var repl = factory(orig);
                if (!repl) return false;
                cloak(repl, key, orig.length);
                defineProperty(obj, key, {
                    value: repl,
                    writable: desc.writable !== false,
                    enumerable: desc.enumerable,
                    configurable: true
                });
                return true;
            }
            if (typeof desc.get === 'function') {
                var origGet = desc.get;
                var replGet = factory(origGet);
                if (!replGet) return false;
                cloak(replGet, 'get ' + key, 0);
                defineProperty(obj, key, {
                    get: replGet,
                    set: desc.set,
                    enumerable: desc.enumerable,
                    configurable: true
                });
                return true;
            }
        } catch (e) { errors.push(key); }
        return false;
    }

    // Define un getter nuevo (o sustituye un valor) con camuflaje.
    function defineGetter(obj, key, getter) {
        try {
            var g = cloak(function () { return getter.call(this); }, 'get ' + key, 0);
            defineProperty(obj, key, { get: g, set: undefined, enumerable: true, configurable: true });
            return true;
        } catch (e) { errors.push(key); return false; }
    }

    /* ------------------------------------------------------------------ *
     * eTLD+1 del documento. Sin esto, cada subdominio veria otra huella   *
     * (login.banco.com vs www.banco.com) y los sitios se romperian.      *
     * ------------------------------------------------------------------ */
    var MULTI_SUFFIX = {
        'co': 1, 'com': 1, 'net': 1, 'org': 1, 'gov': 1, 'edu': 1, 'ac': 1,
        'mil': 1, 'gob': 1, 'nom': 1, 'or': 1, 'ne': 1, 'go': 1, 'in': 1,
        'info': 1, 'biz': 1, 'web': 1, 'sch': 1, 'firm': 1, 'gen': 1, 'ltd': 1,
        'plc': 1, 'me': 1, 'tv': 1, 'eu': 1, 'priv': 1, 'pro': 1, 'int': 1
    };

    function siteKey() {
        // Dentro de un Worker la URL es blob:... y no hay hostname que mirar,
        // asi que el sitio llega ya resuelto en la configuracion inyectada.
        if (CFG.site) return CFG.site;
        var host = '';
        try { host = win.location.hostname || ''; } catch (e) {}
        if (!host) {
            // about:blank, data:, blob:, srcdoc... heredan el sitio del padre.
            try { host = (win.top !== win && win.top.location.hostname) || ''; } catch (e) {}
        }
        if (!host) return 'opaque-origin';
        if (/^\[|^(\d{1,3}\.){3}\d{1,3}$/.test(host)) return host;   // IP literal
        var parts = host.toLowerCase().split('.');
        if (parts.length <= 2) return parts.join('.');
        var last = parts[parts.length - 1];
        var prev = parts[parts.length - 2];
        // "co.uk", "com.ar", "gob.mx"...: hace falta una etiqueta mas.
        if (last.length <= 3 && MULTI_SUFFIX[prev] && parts.length >= 3) {
            return parts.slice(-3).join('.');
        }
        return parts.slice(-2).join('.');
    }

    var SITE = siteKey();

    /* ------------------------------------------------------------------ *
     * PRNG determinista. cyrb128 para la semilla + sfc32 para el flujo.   *
     * Misma semilla => misma secuencia => la huella del sitio no cambia   *
     * entre llamadas ni entre recargas, solo entre sitios y sesiones.     *
     * ------------------------------------------------------------------ */
    function cyrb128(str) {
        var h1 = 1779033703, h2 = 3144134277, h3 = 1013904242, h4 = 2773480762;
        for (var i = 0, k; i < str.length; i++) {
            k = str.charCodeAt(i);
            h1 = h2 ^ Math.imul(h1 ^ k, 597399067);
            h2 = h3 ^ Math.imul(h2 ^ k, 2869860233);
            h3 = h4 ^ Math.imul(h3 ^ k, 951274213);
            h4 = h1 ^ Math.imul(h4 ^ k, 2716044179);
        }
        h1 = Math.imul(h3 ^ (h1 >>> 18), 597399067);
        h2 = Math.imul(h4 ^ (h2 >>> 22), 2869860233);
        h3 = Math.imul(h1 ^ (h3 >>> 17), 951274213);
        h4 = Math.imul(h2 ^ (h4 >>> 19), 2716044179);
        return [(h1 ^ h2 ^ h3 ^ h4) >>> 0, (h2 ^ h1) >>> 0, (h3 ^ h1) >>> 0, (h4 ^ h1) >>> 0];
    }

    function sfc32(a, b, c, d) {
        return function () {
            a |= 0; b |= 0; c |= 0; d |= 0;
            var t = ((a + b) | 0) + d | 0;
            d = (d + 1) | 0;
            a = b ^ (b >>> 9);
            b = (c + (c << 3)) | 0;
            c = (c << 21) | (c >>> 11);
            c = (c + t) | 0;
            return t >>> 0;
        };
    }

    // Flujo de enteros para un "dominio de uso" (canvas, audio, webgl...).
    function rng(purpose) {
        var s = cyrb128(CFG.salt + '|' + SITE + '|' + purpose);
        return sfc32(s[0], s[1], s[2], s[3]);
    }

    // Numero estable en [0,1) a partir de una clave (no consume un flujo).
    function unit(purpose) {
        return (rng(purpose)() >>> 8) / 16777216;
    }

    // Elige de forma estable un elemento de una lista.
    function pick(purpose, list) {
        return list[rng(purpose)() % list.length];
    }

    /* ------------------------------------------------------------------ *
     * Cada proteccion va aislada: si una falla (API ausente en esta       *
     * version de WebView), las demas siguen puestas.                      *
     * ------------------------------------------------------------------ */
    function guard(name, fn) {
        try { fn(); } catch (e) { errors.push(name + ':' + (e && e.message ? e.message : e)); }
    }

    /* ================================================================== *
     * 1. CANVAS  (toDataURL / toBlob / getImageData / measureText)        *
     *                                                                    *
     * El vector clasico: la pagina dibuja texto y formas y saca el hash   *
     * de los pixeles; minimas diferencias de GPU y fuentes te identifican *
     * casi unicamente. Aqui los pixeles que sale a leer llevan un ruido   *
     * de +-1 en canales sueltos: invisible a la vista, pero rompe el hash.*
     * El canvas original NUNCA se modifica (se trabaja sobre una copia),  *
     * asi que lo que se ve en pantalla queda intacto.                     *
     * ================================================================== */
    var internal = typeof WeakSet !== 'undefined' ? new WeakSet() : null;
    var nat2dList = [];

    function nat2dFor(ctx) {
        for (var i = 0; i < nat2dList.length; i++) {
            try { if (ctx instanceof nat2dList[i].ctor) return nat2dList[i]; } catch (e) {}
        }
        return null;
    }

    function c8(v) { return v < 0 ? 0 : (v > 255 ? 255 : v); }

    function noiseTyped(px, tag, maxTouch) {
        var r = rng('canvas|' + tag);
        var n = px.length >> 2;
        if (n <= 0) return;
        var touch = n < maxTouch ? n : maxTouch;
        var step = Math.floor(n / touch);
        if (step < 1) step = 1;
        for (var i = 0; i < n; i += step) {
            var o = i << 2;
            var v = r();
            // Se recorta a mano: readPixels entrega Uint8Array (sin clamp) y
            // 255+1 daria la vuelta a 0, que si se notaria en pantalla.
            px[o] = c8(px[o] + ((v & 1) ? 1 : -1));
            px[o + 1] = c8(px[o + 1] + ((v & 2) ? 1 : -1));
            px[o + 2] = c8(px[o + 2] + ((v & 4) ? 1 : -1));
        }
    }

    // Copia del canvas con los pixeles ya perturbados.
    function farbledCopy(src) {
        try {
            var w = src.width | 0, h = src.height | 0;
            if (w <= 0 || h <= 0) return null;
            var tmp = null;
            if (doc && win.HTMLCanvasElement && src instanceof win.HTMLCanvasElement) {
                tmp = createElement.call(doc, 'canvas');
                tmp.width = w; tmp.height = h;
            } else if (win.OffscreenCanvas) {
                tmp = new win.OffscreenCanvas(w, h);
            }
            if (!tmp) return null;
            if (internal) internal.add(tmp);
            var tctx = tmp.getContext('2d', { willReadFrequently: true });
            if (!tctx) return null;
            var nat = nat2dFor(tctx);
            if (!nat) return null;
            nat.drawImage.call(tctx, src, 0, 0);

            if (w * h <= 262144) {
                // Canvas chico (el caso tipico de fingerprinting): todo.
                var img = nat.getImageData.call(tctx, 0, 0, w, h);
                noiseTyped(img.data, 'full', 4096);
                nat.putImageData.call(tctx, img, 0, 0);
            } else {
                // Canvas grande: una region de 64x64 en una posicion estable.
                var rw = w < 64 ? w : 64, rh = h < 64 ? h : 64;
                var rx = (rng('canvas|rx')() % (w - rw + 1));
                var ry = (rng('canvas|ry')() % (h - rh + 1));
                var reg = nat.getImageData.call(tctx, rx, ry, rw, rh);
                noiseTyped(reg.data, 'region', 4096);
                nat.putImageData.call(tctx, reg, rx, ry);
            }
            return tmp;
        } catch (e) {
            return null;   // canvas contaminado por imagen de otro origen, etc.
        }
    }

    guard('canvas', function () {
        if (!F.canvas) return;

        var ctors = [];
        if (win.CanvasRenderingContext2D) ctors.push(win.CanvasRenderingContext2D);
        if (win.OffscreenCanvasRenderingContext2D) ctors.push(win.OffscreenCanvasRenderingContext2D);

        for (var i = 0; i < ctors.length; i++) {
            var proto = ctors[i].prototype;
            nat2dList.push({
                ctor: ctors[i],
                getImageData: proto.getImageData,
                putImageData: proto.putImageData,
                drawImage: proto.drawImage
            });
        }

        for (var j = 0; j < nat2dList.length; j++) {
            (function (nat) {
                var proto = nat.ctor.prototype;

                replace(proto, 'getImageData', function (orig) {
                    return function getImageData(sx, sy, sw, sh) {
                        var out = orig.apply(this, arguments);
                        try {
                            if (internal && internal.has(this.canvas)) return out;
                            noiseTyped(out.data, 'full', 4096);
                        } catch (e) {}
                        return out;
                    };
                });

                replace(proto, 'measureText', function (orig) {
                    return function measureText(text) {
                        var m = orig.apply(this, arguments);
                        try {
                            if (internal && internal.has(this.canvas)) return m;
                            var f = 1 + (unit('measure|' + String(text).length) - 0.5) * 0.0004;
                            return new Proxy(m, {
                                get: function (t, k) {
                                    var v = t[k];
                                    if (typeof v === 'number' && v !== 0) return v * f;
                                    if (typeof v === 'function') return v.bind(t);
                                    return v;
                                }
                            });
                        } catch (e) { return m; }
                    };
                });
            })(nat2dList[j]);
        }

        if (win.HTMLCanvasElement) {
            replace(win.HTMLCanvasElement.prototype, 'toDataURL', function (orig) {
                return function toDataURL() {
                    if (internal && internal.has(this)) return orig.apply(this, arguments);
                    var copy = farbledCopy(this);
                    return orig.apply(copy || this, arguments);
                };
            });
            replace(win.HTMLCanvasElement.prototype, 'toBlob', function (orig) {
                return function toBlob() {
                    if (internal && internal.has(this)) return orig.apply(this, arguments);
                    var copy = farbledCopy(this);
                    return orig.apply(copy || this, arguments);
                };
            });
        }
        if (win.OffscreenCanvas) {
            replace(win.OffscreenCanvas.prototype, 'convertToBlob', function (orig) {
                return function convertToBlob() {
                    if (internal && internal.has(this)) return orig.apply(this, arguments);
                    var copy = farbledCopy(this);
                    return orig.apply(copy || this, arguments);
                };
            });
        }
    });

    /* ================================================================== *
     * 2. WebGL                                                           *
     * Dos fugas: los strings de GPU (UNMASKED_RENDERER te da el modelo    *
     * exacto del telefono) y el hash de los pixeles renderizados.         *
     * Los strings se fijan a un valor comun para TODOS los usuarios del   *
     * navegador -- aqui mezclarse vale mas que aleatorizar -- y a los     *
     * pixeles leidos se les mete el mismo ruido que al canvas.            *
     * ================================================================== */
    var GL_GENERIC = {
        0x1F00: 'WebKit',                                     // VENDOR
        0x1F01: 'WebKit WebGL',                               // RENDERER
        0x9245: 'Google Inc. (Qualcomm)',                     // UNMASKED_VENDOR_WEBGL
        0x9246: 'ANGLE (Qualcomm, Adreno (TM) 640, OpenGL ES 3.2)' // UNMASKED_RENDERER_WEBGL
    };

    guard('webgl', function () {
        if (!F.webgl) return;
        var ctors = [];
        if (win.WebGLRenderingContext) ctors.push(win.WebGLRenderingContext);
        if (win.WebGL2RenderingContext) ctors.push(win.WebGL2RenderingContext);

        for (var i = 0; i < ctors.length; i++) {
            var proto = ctors[i].prototype;

            replace(proto, 'getParameter', function (orig) {
                return function getParameter(p) {
                    if (GL_GENERIC[p] !== undefined) return GL_GENERIC[p];
                    return orig.apply(this, arguments);
                };
            });

            replace(proto, 'readPixels', function (orig) {
                return function readPixels(x, y, w, h, fmt, type, pixels) {
                    var out = orig.apply(this, arguments);
                    try {
                        if (pixels && typeof pixels.length === 'number' && pixels.BYTES_PER_ELEMENT === 1) {
                            noiseTyped(pixels, 'gl', 2048);
                        }
                    } catch (e) {}
                    return out;
                };
            });

            if (L2) {
                // Nivel agresivo: la extension que revela el modelo de GPU
                // deja de existir, no solo de responder.
                replace(proto, 'getSupportedExtensions', function (orig) {
                    return function getSupportedExtensions() {
                        var list = orig.apply(this, arguments);
                        if (!list) return list;
                        return list.filter(function (n) { return n !== 'WEBGL_debug_renderer_info'; });
                    };
                });
                replace(proto, 'getExtension', function (orig) {
                    return function getExtension(name) {
                        if (name === 'WEBGL_debug_renderer_info') return null;
                        return orig.apply(this, arguments);
                    };
                });
            }
        }
    });

    /* ================================================================== *
     * 3. AUDIO (AudioContext / OfflineAudioContext / AnalyserNode)        *
     * La huella de audio renderiza un oscilador y suma las muestras con   *
     * precision de float: el resultado depende del DSP del aparato. Un    *
     * ruido relativo de 1e-7 cambia esa suma y es del todo inaudible      *
     * (muy por debajo del paso de un PCM de 16 bits).                     *
     * ================================================================== */
    guard('audio', function () {
        if (!F.audio) return;

        var doneChannels = typeof WeakMap !== 'undefined' ? new WeakMap() : null;

        function noiseFloat(arr, tag) {
            var r = rng('audio|' + tag);
            for (var i = 0; i < arr.length; i++) {
                if (arr[i] === 0) continue;
                arr[i] = fround(arr[i] * (1 + ((r() >>> 8) / 16777216 - 0.5) * 2e-7));
            }
        }

        function noiseBytes(arr, tag) {
            var r = rng('audio|' + tag);
            for (var i = 0; i < arr.length; i += 7) {
                var v = arr[i] + ((r() & 1) ? 1 : -1);
                arr[i] = c8(v);
            }
        }

        if (win.AudioBuffer) {
            replace(win.AudioBuffer.prototype, 'getChannelData', function (orig) {
                return function getChannelData(ch) {
                    var data = orig.apply(this, arguments);
                    try {
                        // Se perturba una sola vez por (buffer, canal): si se
                        // repitiera en cada lectura el audio iria derivando.
                        if (!doneChannels) return data;
                        var seen = doneChannels.get(this);
                        if (!seen) { seen = {}; doneChannels.set(this, seen); }
                        if (!seen[ch]) {
                            seen[ch] = 1;
                            noiseFloat(data, 'chan' + ch);
                        }
                    } catch (e) {}
                    return data;
                };
            });

            replace(win.AudioBuffer.prototype, 'copyFromChannel', function (orig) {
                return function copyFromChannel(dest, ch) {
                    var out = orig.apply(this, arguments);
                    try { noiseFloat(dest, 'copy' + ch); } catch (e) {}
                    return out;
                };
            });
        }

        if (win.AnalyserNode) {
            var ap = win.AnalyserNode.prototype;
            replace(ap, 'getFloatFrequencyData', function (orig) {
                return function getFloatFrequencyData(a) {
                    var out = orig.apply(this, arguments);
                    try { noiseFloat(a, 'freq'); } catch (e) {}
                    return out;
                };
            });
            replace(ap, 'getFloatTimeDomainData', function (orig) {
                return function getFloatTimeDomainData(a) {
                    var out = orig.apply(this, arguments);
                    try { noiseFloat(a, 'time'); } catch (e) {}
                    return out;
                };
            });
            replace(ap, 'getByteFrequencyData', function (orig) {
                return function getByteFrequencyData(a) {
                    var out = orig.apply(this, arguments);
                    try { noiseBytes(a, 'bfreq'); } catch (e) {}
                    return out;
                };
            });
            replace(ap, 'getByteTimeDomainData', function (orig) {
                return function getByteTimeDomainData(a) {
                    var out = orig.apply(this, arguments);
                    try { noiseBytes(a, 'btime'); } catch (e) {}
                    return out;
                };
            });
        }

        // sampleRate: en Android suele ser 48000, pero hay aparatos con 44100
        // y eso es un bit de entropia gratis. Se fija a 48000 para todos.
        if (L2 && win.BaseAudioContext) {
            replace(win.BaseAudioContext.prototype, 'sampleRate', function () {
                return function () { return 48000; };
            });
        }
    });

    /* ================================================================== *
     * 4. RECTANGULOS DE DISEÑO (getBoundingClientRect / getClientRects)   *
     * Midiendo el ancho exacto de un texto con varias fuentes se deduce   *
     * que fuentes tienes instaladas, sin pedir permiso de nada. Un factor *
     * estable del orden de 1e-4 arruina esa medicion y no mueve nada que  *
     * el ojo pueda ver.                                                   *
     * ================================================================== */
    guard('rects', function () {
        if (!F.rects || !win.DOMRect) return;
        var f = 1 + (unit('rects') - 0.5) * 0.0002;

        function fuzz(r) {
            try {
                return new win.DOMRect(r.x * f, r.y * f, r.width * f, r.height * f);
            } catch (e) { return r; }
        }

        function fuzzList(list) {
            try {
                var out = [];
                for (var i = 0; i < list.length; i++) out.push(fuzz(list[i]));
                out.item = function (i) { return this[i] === undefined ? null : this[i]; };
                return out;
            } catch (e) { return list; }
        }

        var targets = [];
        if (win.Element) targets.push(win.Element.prototype);
        if (win.Range) targets.push(win.Range.prototype);
        for (var i = 0; i < targets.length; i++) {
            replace(targets[i], 'getBoundingClientRect', function (orig) {
                return function getBoundingClientRect() { return fuzz(orig.apply(this, arguments)); };
            });
            replace(targets[i], 'getClientRects', function (orig) {
                return function getClientRects() { return fuzzList(orig.apply(this, arguments)); };
            });
        }
    });

    /* ================================================================== *
     * 5. FUENTES INSTALADAS                                              *
     * document.fonts.check() permite preguntar "¿tienes Helvetica?" mil   *
     * veces y armar la lista de fuentes del aparato. Se responde solo por *
     * las fuentes que trae cualquier Android y por las que la propia      *
     * pagina cargo (si no, se romperian los iconos tipo FontAwesome).     *
     * ================================================================== */
    var SAFE_FONTS = {
        'roboto': 1, 'noto sans': 1, 'noto serif': 1, 'noto color emoji': 1,
        'droid sans': 1, 'droid serif': 1, 'droid sans mono': 1,
        'sans-serif': 1, 'serif': 1, 'monospace': 1, 'cursive': 1,
        'fantasy': 1, 'system-ui': 1, 'sans-serif-condensed': 1,
        'sans-serif-medium': 1, 'sans-serif-thin': 1, 'sans-serif-light': 1,
        'arial': 1, 'helvetica': 1, 'times new roman': 1, 'courier new': 1
    };

    guard('fonts', function () {
        if (!F.fonts || !win.FontFaceSet || !doc) return;

        replace(win.FontFaceSet.prototype, 'check', function (orig) {
            return function check(font, text) {
                try {
                    var m = String(font).match(/(?:"([^"]+)"|'([^']+)'|([A-Za-z0-9_\- ]+))\s*$/);
                    var fam = m ? (m[1] || m[2] || m[3] || '').trim().toLowerCase() : '';
                    if (!fam) return orig.apply(this, arguments);
                    if (SAFE_FONTS[fam]) return orig.apply(this, arguments);
                    // ¿La cargo la propia pagina? Entonces es legitimo saberlo.
                    var own = false;
                    this.forEach(function (ff) {
                        var f2 = String(ff.family).replace(/["']/g, '').trim().toLowerCase();
                        if (f2 === fam) own = true;
                    });
                    if (own) return orig.apply(this, arguments);
                    return false;
                } catch (e) { return orig.apply(this, arguments); }
            };
        });
    });

    /* ================================================================== *
     * 6. RELOJ DE ALTA PRECISION                                         *
     * performance.now() con precision de microsegundos sirve para medir   *
     * cuanto tarda tu CPU/GPU en tareas concretas: otra huella. Se        *
     * redondea (0,1 ms en equilibrado, 1 ms en agresivo).                 *
     * ================================================================== */
    guard('timing', function () {
        if (!F.timing || !win.Performance) return;
        var q = L2 ? 1 : 0.1;
        replace(win.Performance.prototype, 'now', function (orig) {
            return function now() {
                var v = orig.apply(this, arguments);
                return Math.floor(v / q) * q;
            };
        });
    });

    /* ================================================================== *
     * 7. NAVIGATOR                                                       *
     * Nucleos de CPU, RAM, plataforma, idiomas, lista de plugins... cada  *
     * uno vale pocos bits, pero juntos te identifican. Se fijan a valores *
     * COMUNES e iguales para todos los usuarios del navegador: aqui lo    *
     * que conviene es parecerse al monton, no ser original.               *
     * ================================================================== */
    guard('navigator', function () {
        if (!F.navigator) return;

        var navProtos = [];
        if (win.Navigator) navProtos.push(win.Navigator.prototype);
        if (win.WorkerNavigator) navProtos.push(win.WorkerNavigator.prototype);

        function setNav(key, value) {
            for (var i = 0; i < navProtos.length; i++) {
                if (getOwnPropertyDescriptor(navProtos[i], key)) {
                    defineGetter(navProtos[i], key, function () { return value; });
                }
            }
        }

        setNav('hardwareConcurrency', CFG.cores);
        setNav('deviceMemory', CFG.memory);
        setNav('platform', CFG.ua.platform);
        setNav('vendor', CFG.ua.vendor);
        setNav('maxTouchPoints', 5);
        setNav('webdriver', false);
        setNav('language', CFG.langs[0]);
        setNav('languages', Object.freeze(CFG.langs.slice()));
        setNav('pdfViewerEnabled', true);

        // navigator.userAgentData (client hints en JS) debe decir lo mismo que
        // el User-Agent que pone el navegador; si no, la incoherencia canta.
        guard('uaData', function () {
            if (!win.NavigatorUAData) return;
            var brands = Object.freeze(CFG.ua.brands.map(function (b) {
                return Object.freeze({ brand: b[0], version: b[1] });
            }));
            var p = win.NavigatorUAData.prototype;
            defineGetter(p, 'brands', function () { return brands; });
            defineGetter(p, 'mobile', function () { return true; });
            defineGetter(p, 'platform', function () { return 'Android'; });
            replace(p, 'getHighEntropyValues', function () {
                return function getHighEntropyValues(hints) {
                    var all = {
                        architecture: '', bitness: '', model: CFG.ua.model,
                        platform: 'Android', platformVersion: CFG.ua.platformVersion,
                        uaFullVersion: CFG.ua.fullVersion, wow64: false,
                        fullVersionList: brands, formFactors: ['Mobile'],
                        brands: brands, mobile: true
                    };
                    var out = { brands: brands, mobile: true, platform: 'Android' };
                    try {
                        (hints || []).forEach(function (h) {
                            if (all[h] !== undefined) out[h] = all[h];
                        });
                    } catch (e) {}
                    return Promise.resolve(out);
                };
            });
        });

        // Lista de plugins: un WebView normal la devuelve VACIA, y eso delata
        // al instante que no eres Chrome. Se devuelve el juego de 5 entradas
        // del visor de PDF que trae cualquier Chrome.
        guard('plugins', function () {
            if (IN_WORKER || !win.Navigator || !win.Plugin || !win.PluginArray) return;
            var NAMES = ['PDF Viewer', 'Chrome PDF Viewer', 'Chromium PDF Viewer',
                         'Microsoft Edge PDF Viewer', 'WebKit built-in PDF'];
            var types = [
                { type: 'application/pdf', suffixes: 'pdf', description: 'Portable Document Format' },
                { type: 'text/pdf', suffixes: 'pdf', description: 'Portable Document Format' }
            ];
            function fakeArray(items, nameKey) {
                var arr = Object.create(win.PluginArray.prototype);
                items.forEach(function (it, i) {
                    defineProperty(arr, i, { value: it, enumerable: true, configurable: true });
                    defineProperty(arr, it[nameKey], { value: it, enumerable: false, configurable: true });
                });
                defineProperty(arr, 'length', { value: items.length, enumerable: false });
                arr.item = cloak(function item(i) { return items[i] || null; }, 'item', 1);
                arr.namedItem = cloak(function namedItem(n) {
                    for (var i = 0; i < items.length; i++) if (items[i][nameKey] === n) return items[i];
                    return null;
                }, 'namedItem', 1);
                arr.refresh = cloak(function refresh() {}, 'refresh', 0);
                return arr;
            }
            function ro(obj, key, value) {
                defineProperty(obj, key, { value: value, enumerable: true, configurable: true });
            }
            var mimes = types.map(function (t) {
                var m = Object.create(win.MimeType ? win.MimeType.prototype : Object.prototype);
                ro(m, 'type', t.type); ro(m, 'suffixes', t.suffixes);
                ro(m, 'description', t.description);
                return m;
            });
            var plugins = NAMES.map(function (n) {
                var p = Object.create(win.Plugin.prototype);
                ro(p, 'name', n);
                ro(p, 'filename', 'internal-pdf-viewer');
                ro(p, 'description', 'Portable Document Format');
                mimes.forEach(function (m, i) { ro(p, i, m); ro(p, m.type, m); });
                defineProperty(p, 'length', { value: mimes.length, enumerable: false });
                return p;
            });
            var pluginArray = fakeArray(plugins, 'name');
            var mimeArray = fakeArray(mimes, 'type');
            defineGetter(win.Navigator.prototype, 'plugins', function () { return pluginArray; });
            defineGetter(win.Navigator.prototype, 'mimeTypes', function () { return mimeArray; });
        });

        // Tipo de conexion: redondeado, para no exponer la calidad exacta del
        // enlace (que varia por usuario y momento).
        guard('connection', function () {
            if (!win.NetworkInformation) return;
            var p = win.NetworkInformation.prototype;
            defineGetter(p, 'effectiveType', function () { return '4g'; });
            defineGetter(p, 'rtt', function () { return 100; });
            defineGetter(p, 'downlink', function () { return 10; });
            defineGetter(p, 'saveData', function () { return false; });
        });

        // Cuota de almacenamiento: el espacio libre exacto del telefono es
        // practicamente un numero de serie. Se redondea a GB.
        guard('storage', function () {
            if (!win.StorageManager) return;
            replace(win.StorageManager.prototype, 'estimate', function (orig) {
                return function estimate() {
                    return orig.apply(this, arguments).then(function (r) {
                        var GB = 1024 * 1024 * 1024;
                        return {
                            quota: Math.round((r.quota || 0) / GB) * GB,
                            usage: Math.round((r.usage || 0) / (10 * 1024 * 1024)) * 10 * 1024 * 1024,
                            usageDetails: {}
                        };
                    });
                };
            });
        });

        if (L2) {
            // Bateria: el nivel con 2 decimales mas el tiempo restante es un
            // identificador que persiste entre pestañas y entre sitios.
            guard('battery', function () {
                if (win.Navigator && getOwnPropertyDescriptor(win.Navigator.prototype, 'getBattery')) {
                    delete win.Navigator.prototype.getBattery;
                }
            });
            guard('gamepad', function () {
                if (win.Navigator && win.Navigator.prototype.getGamepads) {
                    replace(win.Navigator.prototype, 'getGamepads', function () {
                        return function getGamepads() { return []; };
                    });
                }
            });
            guard('voices', function () {
                if (win.SpeechSynthesis) {
                    replace(win.SpeechSynthesis.prototype, 'getVoices', function () {
                        return function getVoices() { return []; };
                    });
                }
            });
        }
    });

    /* ================================================================== *
     * 8. CAMARA / MICROFONO: la lista de dispositivos (y sus ids) es otra *
     * huella estable. Sin permiso concedido se devuelven etiquetas vacias;*
     * en agresivo, lista vacia.                                           *
     * ================================================================== */
    guard('devices', function () {
        if (!F.devices || !win.MediaDevices) return;
        replace(win.MediaDevices.prototype, 'enumerateDevices', function (orig) {
            return function enumerateDevices() {
                if (L2) return Promise.resolve([]);
                return orig.apply(this, arguments).then(function (list) {
                    return list.map(function (d) {
                        return {
                            deviceId: d.kind === 'audioinput' ? 'default' : '',
                            kind: d.kind, label: '', groupId: '',
                            toJSON: function () { return this; }
                        };
                    });
                });
            };
        });
    });

    /* ================================================================== *
     * 9. WebRTC                                                          *
     * Una pagina puede abrir una conexion WebRTC sin permiso y leer en    *
     * los candidatos ICE tu IP local (192.168.x.x) y la publica, saltando *
     * el proxy o la VPN. Se descartan los candidatos de tipo host y las    *
     * IPs privadas, y se limpia el SDP local.                             *
     * ================================================================== */
    guard('webrtc', function () {
        if (!F.webrtc || !win.RTCPeerConnection) return;

        if (F.webrtcHard) {
            var blocked = cloak(function RTCPeerConnection() {
                throw new DOMException('WebRTC deshabilitado', 'NotSupportedError');
            }, 'RTCPeerConnection', 1);
            try {
                win.RTCPeerConnection = blocked;
                if (win.webkitRTCPeerConnection) win.webkitRTCPeerConnection = blocked;
            } catch (e) {}
            return;
        }

        var PRIVATE = /(\s|^)(10\.|127\.|192\.168\.|169\.254\.|172\.(1[6-9]|2\d|3[01])\.|fe80:|fc00:|fd)/i;

        function leaky(cand) {
            if (!cand) return false;
            var s = String(cand);
            if (s.indexOf('typ host') >= 0) return true;
            if (s.indexOf('.local') >= 0) return true;
            return PRIVATE.test(s);
        }

        function cleanSdp(sdp) {
            if (!sdp) return sdp;
            return String(sdp).split('\n').filter(function (line) {
                return !(line.indexOf('a=candidate') === 0 && leaky(line));
            }).map(function (line) {
                return line.indexOf('c=IN IP4 ') === 0 && PRIVATE.test(line) ? 'c=IN IP4 0.0.0.0' : line;
            }).join('\n');
        }

        var Orig = win.RTCPeerConnection;

        function harden(pc) {
            var realAdd = Orig.prototype.addEventListener.bind(pc);
            var userHandler = null;

            pc.addEventListener = cloak(function addEventListener(type, fn, opts) {
                if (type === 'icecandidate' && typeof fn === 'function') {
                    return realAdd(type, function (ev) {
                        if (ev && ev.candidate && leaky(ev.candidate.candidate)) return;
                        return fn.call(pc, ev);
                    }, opts);
                }
                return realAdd(type, fn, opts);
            }, 'addEventListener', 2);

            try {
                defineProperty(pc, 'onicecandidate', {
                    configurable: true,
                    get: function () { return userHandler; },
                    set: function (fn) {
                        userHandler = fn;
                        if (typeof fn !== 'function') return;
                        realAdd('icecandidate', function (ev) {
                            if (ev && ev.candidate && leaky(ev.candidate.candidate)) return;
                            return fn.call(pc, ev);
                        });
                    }
                });
            } catch (e) {}

            ['localDescription', 'currentLocalDescription', 'pendingLocalDescription'].forEach(function (k) {
                try {
                    var d = getOwnPropertyDescriptor(Orig.prototype, k);
                    if (!d || !d.get) return;
                    defineProperty(pc, k, {
                        configurable: true,
                        get: function () {
                            var v = d.get.call(pc);
                            if (!v) return v;
                            return { type: v.type, sdp: cleanSdp(v.sdp), toJSON: function () { return this; } };
                        }
                    });
                } catch (e) {}
            });
            return pc;
        }

        try {
            var Wrapped = new Proxy(Orig, {
                construct: function (T, args) { return harden(new T(args[0], args[1])); }
            });
            win.RTCPeerConnection = Wrapped;
            if (win.webkitRTCPeerConnection) win.webkitRTCPeerConnection = Wrapped;
        } catch (e) { errors.push('webrtc-proxy'); }
    });

    /* ================================================================== *
     * 10. PANTALLA Y VENTANA                                             *
     * La resolucion exacta mas la densidad de pixeles (2.625, 3.5...) es  *
     * uno de los datos mas discriminantes que existen, porque casi nadie  *
     * comparte modelo exacto de telefono. Se cuantiza.                    *
     * ================================================================== */
    guard('screen', function () {
        if (!F.screen || IN_WORKER || !win.Screen) return;

        function vp(which) {
            return which === 'w' ? (win.innerWidth || 412) : (win.innerHeight || 915);
        }
        function q(v, step) { return Math.round(v / step) * step; }

        var sp = win.Screen.prototype;

        // Hay que guardar los getters originales ANTES de reemplazarlos: si el
        // getter nuevo leyera win.screen.width, se llamaria a si mismo y
        // desbordaria la pila.
        var realGet = {};
        ['width', 'height', 'availWidth', 'availHeight'].forEach(function (k) {
            var d = getOwnPropertyDescriptor(sp, k);
            if (d && typeof d.get === 'function') realGet[k] = d.get;
        });

        function real(k, fallback) {
            try { return realGet[k] ? realGet[k].call(win.screen) : fallback; }
            catch (e) { return fallback; }
        }

        // Agresivo: la pantalla "es" el area visible (como hace Brave).
        // Equilibrado: medidas reales redondeadas a 10 px.
        defineGetter(sp, 'width', function () { return L2 ? vp('w') : q(real('width', vp('w')), 10); });
        defineGetter(sp, 'height', function () { return L2 ? vp('h') : q(real('height', vp('h')), 10); });
        defineGetter(sp, 'availWidth', function () { return L2 ? vp('w') : q(real('availWidth', vp('w')), 10); });
        defineGetter(sp, 'availHeight', function () { return L2 ? vp('h') : q(real('availHeight', vp('h')), 10); });
        defineGetter(sp, 'availLeft', function () { return 0; });
        defineGetter(sp, 'availTop', function () { return 0; });
        defineGetter(sp, 'colorDepth', function () { return 24; });
        defineGetter(sp, 'pixelDepth', function () { return 24; });

        var realDpr = win.devicePixelRatio || 2;
        var dpr = L2 ? Math.round(realDpr) : Math.round(realDpr * 4) / 4;
        if (dpr < 1) dpr = 1;
        defineGetter(win, 'devicePixelRatio', function () { return dpr; });

        defineGetter(win, 'outerWidth', function () { return win.innerWidth; });
        defineGetter(win, 'outerHeight', function () { return win.innerHeight; });
        defineGetter(win, 'screenX', function () { return 0; });
        defineGetter(win, 'screenY', function () { return 0; });
        defineGetter(win, 'screenLeft', function () { return 0; });
        defineGetter(win, 'screenTop', function () { return 0; });
    });

    /* ================================================================== *
     * 11. ZONA HORARIA (solo nivel agresivo)                             *
     * Tu zona horaria dice en que pais estas aunque uses VPN. Se fuerza   *
     * la que diga la configuracion (UTC por defecto).                    *
     * ================================================================== */
    guard('tz', function () {
        if (!F.tz || !CFG.tz) return;

        if (win.Intl && win.Intl.DateTimeFormat) {
            replace(win.Intl.DateTimeFormat.prototype, 'resolvedOptions', function (orig) {
                return function resolvedOptions() {
                    var o = orig.apply(this, arguments);
                    o.timeZone = CFG.tz;
                    return o;
                };
            });
        }
        replace(Date.prototype, 'getTimezoneOffset', function () {
            return function getTimezoneOffset() { return CFG.tzOffset | 0; };
        });
    });

    /* ================================================================== *
     * 12. WORKERS                                                        *
     * Sin esto hay una puerta trasera enorme: la pagina crea un Worker y  *
     * dentro mide la huella con OffscreenCanvas y WorkerNavigator, donde  *
     * nada de lo anterior esta puesto. El constructor Worker se envuelve  *
     * para que el blindaje se cargue ANTES del script de la pagina.        *
     * ================================================================== */
    guard('workers', function () {
        if (!F.workers || !CFG.src || !win.Worker || IN_WORKER) return;
        var OrigWorker = win.Worker;

        var Wrapped = new Proxy(OrigWorker, {
            construct: function (T, args) {
                try {
                    var opts = args[1];
                    // Los workers de tipo module no admiten importScripts.
                    if (opts && opts.type === 'module') return new T(args[0], opts);
                    var abs = new URL(String(args[0]), win.location.href).href;
                    // Se fija el sitio en la copia que corre dentro del worker:
                    // sin esto el worker usaria la misma semilla en todos los
                    // sitios y seria un canal para cruzarte entre dominios.
                    var inner = CFG.src.replace('"__SITE__"', JSON.stringify(SITE));
                    var boot = inner + '\ntry{importScripts(' + JSON.stringify(abs) + ');}catch(e){}';
                    var url = URL.createObjectURL(new Blob([boot], { type: 'text/javascript' }));
                    var w = new T(url, opts);
                    try { URL.revokeObjectURL(url); } catch (e) {}
                    return w;
                } catch (e) {
                    return new T(args[0], args[1]);
                }
            }
        });
        try { win.Worker = Wrapped; } catch (e) { errors.push('worker'); }
    });

    /* ------------------------------------------------------------------ *
     * Informe: SOLO en la pagina interna de diagnostico del navegador.    *
     * En un sitio normal no se deja ninguna variable global: una pista    *
     * como window.__shield seria, ella sola, una huella perfecta.         *
     * ------------------------------------------------------------------ */
    if (CFG.report) {
        try {
            defineProperty(win, '__SHIELD_REPORT__', {
                value: Object.freeze({
                    level: CFG.level,
                    site: SITE,
                    flags: F,
                    errors: errors,
                    inWorker: IN_WORKER
                }),
                enumerable: false, configurable: false, writable: false
            });
        } catch (e) {}
    }
})();
