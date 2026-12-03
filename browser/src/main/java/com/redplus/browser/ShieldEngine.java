package com.redplus.browser;

import android.content.Context;
import android.webkit.WebView;

import androidx.webkit.ScriptHandler;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.security.SecureRandom;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;

/**
 * Motor anti-fingerprint del navegador.
 *
 * Prepara shield.js con la configuracion del usuario y lo registra para que el
 * WebView lo ejecute al INICIO de cada documento y en TODOS los marcos, antes
 * de cualquier script de la pagina. Eso es lo que permite que la pagina nunca
 * llegue a ver los valores reales, sin usar extensiones.
 *
 * La semilla (salt) es el secreto del que cuelga toda la huella: dentro de un
 * mismo sitio los valores son estables (nada de ruido al azar, que seria
 * detectable), entre sitios distintos son diferentes, y al reiniciar el
 * navegador cambian todas.
 */
final class ShieldEngine {

    /** Semilla compartida por todas las pestañas de esta sesion. */
    private static String sessionSalt;

    private final Context ctx;
    private final Prefs prefs;
    private final UaProfile ua;

    private String raw;             // shield.js tal cual
    private String cached;          // payload listo
    private String cachedReport;    // payload para la pagina de diagnostico
    private String cachedKey = "";  // estado de ajustes con el que se genero

    ShieldEngine(Context ctx, Prefs prefs, UaProfile ua) {
        this.ctx = ctx.getApplicationContext();
        this.prefs = prefs;
        this.ua = ua;
    }

    /** Vuelve a leer los ajustes en la siguiente inyeccion. */
    void invalidate() { cachedKey = ""; cached = null; cachedReport = null; }

    /**
     * ¿Cambiaron los ajustes desde la ultima inyeccion? Si cambiaron, los
     * WebViews tienen registrado un blindaje viejo y hay que volver a ponerlo.
     */
    boolean changed() { return !stateKey().equals(cachedKey); }

    /** Cambia la semilla: toda huella anterior deja de servir para seguirte. */
    void rotateSalt() {
        sessionSalt = newSalt();
        invalidate();
    }

    String salt() {
        if (sessionSalt == null) {
            if (prefs.on(Prefs.ROTATE_SALT)) {
                sessionSalt = newSalt();
            } else {
                // Semilla fija: la huella es estable entre sesiones (mas
                // compatible, menos privado).
                String stored = ctx.getSharedPreferences("shield", Context.MODE_PRIVATE)
                        .getString("fixed_salt", null);
                if (stored == null) {
                    stored = newSalt();
                    ctx.getSharedPreferences("shield", Context.MODE_PRIVATE)
                            .edit().putString("fixed_salt", stored).apply();
                }
                sessionSalt = stored;
            }
        }
        return sessionSalt;
    }

    private static String newSalt() {
        byte[] b = new byte[16];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder(32);
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    /**
     * Registra el blindaje en un WebView.
     * @return el registro (para quitarlo si cambian los ajustes), o null si esta
     *         apagado o si este WebView es demasiado viejo para inyectar al inicio.
     */
    ScriptHandler install(WebView wv, boolean reportPage) {
        if (prefs.level() == Prefs.OFF) return null;
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return null;
        Set<String> rules = new HashSet<>();
        rules.add("*");   // todos los origenes, incluidos los iframes
        try {
            return WebViewCompat.addDocumentStartJavaScript(wv, payload(reportPage), rules);
        } catch (Throwable t) {
            return null;
        }
    }

    /** ¿Puede este WebView inyectar antes de los scripts de la pagina? */
    static boolean canInjectAtStart() {
        return WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT);
    }

    String payload(boolean reportPage) {
        String key = stateKey();
        if (!key.equals(cachedKey)) {
            cachedKey = key;
            cached = build(false);
            cachedReport = build(true);
        }
        return reportPage ? cachedReport : cached;
    }

    private String stateKey() {
        StringBuilder sb = new StringBuilder();
        sb.append(prefs.level()).append('|').append(salt()).append('|');
        String[] keys = {
                Prefs.F_CANVAS, Prefs.F_WEBGL, Prefs.F_AUDIO, Prefs.F_RECTS, Prefs.F_FONTS,
                Prefs.F_TIMING, Prefs.F_NAVIGATOR, Prefs.F_SCREEN, Prefs.F_DEVICES,
                Prefs.F_WEBRTC, Prefs.F_WEBRTC_HARD, Prefs.FORCE_TZ, Prefs.SHIELD_WORKERS
        };
        for (String k : keys) sb.append(prefs.on(k) ? '1' : '0');
        return sb.toString();
    }

    private String build(boolean reportPage) {
        try {
            if (raw == null) raw = readAsset("shield.js");
            boolean workers = prefs.on(Prefs.SHIELD_WORKERS);

            // Copia interior para los workers: sin informe, sin anidar otra
            // copia y con el sitio del documento padre ya resuelto.
            String inner = null;
            if (workers) {
                JSONObject c = config(false);
                c.put("src", JSONObject.NULL);
                c.put("report", false);
                c.put("workers_inner", true);
                c.put("site", "__SITE__");
                inner = raw.replace("__SHIELD_CONFIG__", c.toString());
            }

            JSONObject outer = config(reportPage);
            outer.put("src", inner == null ? JSONObject.NULL : inner);
            outer.put("site", JSONObject.NULL);
            return raw.replace("__SHIELD_CONFIG__", outer.toString());
        } catch (Throwable t) {
            return "/* shield no disponible */";
        }
    }

    private JSONObject config(boolean reportPage) throws Exception {
        int level = prefs.level();
        boolean l2 = level >= Prefs.AGGRESSIVE;

        JSONObject flags = new JSONObject();
        flags.put("canvas", prefs.on(Prefs.F_CANVAS));
        flags.put("webgl", prefs.on(Prefs.F_WEBGL));
        flags.put("audio", prefs.on(Prefs.F_AUDIO));
        flags.put("rects", prefs.on(Prefs.F_RECTS));
        flags.put("fonts", prefs.on(Prefs.F_FONTS));
        flags.put("timing", prefs.on(Prefs.F_TIMING));
        flags.put("navigator", prefs.on(Prefs.F_NAVIGATOR));
        flags.put("screen", prefs.on(Prefs.F_SCREEN));
        flags.put("devices", prefs.on(Prefs.F_DEVICES));
        flags.put("webrtc", prefs.on(Prefs.F_WEBRTC));
        flags.put("webrtcHard", prefs.on(Prefs.F_WEBRTC_HARD));
        flags.put("tz", l2 && prefs.on(Prefs.FORCE_TZ));
        flags.put("workers", prefs.on(Prefs.SHIELD_WORKERS));

        // Valores que se declaran al sitio. Son los MISMOS para todos los
        // usuarios del navegador: en estos campos lo que protege es parecerse
        // a la mayoria, no ser distinto.
        JSONObject uaObj = new JSONObject();
        uaObj.put("platform", "Linux armv8l");
        uaObj.put("vendor", "Google Inc.");
        uaObj.put("model", "K");
        uaObj.put("platformVersion", "10");
        uaObj.put("fullVersion", ua.fullVersion);
        JSONArray brands = new JSONArray();
        brands.put(new JSONArray().put("Not_A Brand").put("24"));
        brands.put(new JSONArray().put("Chromium").put(ua.major));
        brands.put(new JSONArray().put("Google Chrome").put(ua.major));
        uaObj.put("brands", brands);

        JSONObject cfg = new JSONObject();
        cfg.put("level", level);
        cfg.put("salt", salt());
        cfg.put("cores", 8);        // el valor mas comun en Android
        cfg.put("memory", 8);       // Chrome nunca informa mas de 8
        cfg.put("langs", languages());
        cfg.put("ua", uaObj);
        cfg.put("flags", flags);
        cfg.put("report", reportPage);
        if (l2 && prefs.on(Prefs.FORCE_TZ)) {
            cfg.put("tz", "UTC");
            cfg.put("tzOffset", 0);
        } else {
            cfg.put("tz", JSONObject.NULL);
            cfg.put("tzOffset", -TimeZone.getDefault().getRawOffset() / 60000);
        }
        return cfg;
    }

    /**
     * Idiomas declarados. Se derivan del idioma del telefono a proposito: la
     * cabecera Accept-Language que manda el propio WebView no se puede cambiar
     * desde aqui, y declarar en JavaScript un idioma distinto al de la cabecera
     * seria una incoherencia facil de detectar.
     */
    private JSONArray languages() {
        JSONArray a = new JSONArray();
        Locale l = Locale.getDefault();
        String tag = l.toLanguageTag();
        if (tag == null || tag.isEmpty() || "und".equals(tag)) tag = "en-US";
        a.put(tag);
        String base = l.getLanguage();
        if (base != null && !base.isEmpty() && !base.equals(tag)) a.put(base);
        return a;
    }

    private String readAsset(String name) throws Exception {
        try (InputStream in = ctx.getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(48 * 1024);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toString("UTF-8");
        }
    }

    /** Lista de orígenes para la inyeccion (todos). */
    static Set<String> allOrigins() { return Collections.singleton("*"); }
}
