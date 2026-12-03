package com.redplus.browser;

import android.content.Context;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Listas incorporadas de dominios bloqueados. Se comparan por sufijo de
 * dominio, asi que "doubleclick.net" tapa tambien "a.b.doubleclick.net".
 *
 * Bloquear la peticion es la primera linea de defensa y la mas barata: el
 * script de huellas no llega a ejecutarse. shield.js es la segunda, para los
 * sitios que se miden la huella con su propio codigo y no con un tercero.
 */
final class Blocklist {

    /** Publicidad y analitica. */
    private static final String[] ADS = {
            "doubleclick.net", "googlesyndication.com", "googleadservices.com",
            "google-analytics.com", "googletagmanager.com", "googletagservices.com",
            "analytics.google.com", "adservice.google.com", "amazon-adsystem.com",
            "connect.facebook.net", "scorecardresearch.com", "quantserve.com",
            "quantcast.com", "criteo.com", "criteo.net", "taboola.com", "outbrain.com",
            "adnxs.com", "rubiconproject.com", "pubmatic.com", "openx.net",
            "33across.com", "sharethrough.com", "smartadserver.com", "casalemedia.com",
            "bidswitch.net", "adsrvr.org", "moatads.com", "adsafeprotected.com",
            "media.net", "revcontent.com", "mgid.com", "propellerads.com",
            "popads.net", "adcash.com", "exoclick.com", "juicyads.com",
            "ad-maven.com", "zedo.com", "adform.net", "teads.tv", "inmobi.com",
            "applovin.com", "unityads.unity3d.com", "vungle.com", "chartboost.com",
            "mopub.com", "startappservice.com", "smaato.net", "adcolony.com",
            "hotjar.com", "hotjar.io", "mouseflow.com", "fullstory.com",
            "clarity.ms", "mixpanel.com", "segment.com", "segment.io",
            "amplitude.com", "branch.io", "appsflyer.com", "adjust.com",
            "kochava.com", "singular.net", "onesignal.com", "mc.yandex.ru",
            "demdex.net", "omtrdc.net", "2o7.net", "everesttech.net", "krxd.net",
            "bluekai.com", "exelator.com", "rlcdn.com", "agkn.com", "mathtag.com",
            "tapad.com", "sitescout.com", "simpli.fi", "nr-data.net",
            "newrelic.com", "bugsnag.com", "crazyegg.com", "luckyorange.com",
            "inspectlet.com", "smartlook.com", "heap.io", "heapanalytics.com",
            "statcounter.com", "histats.com", "chartbeat.com", "parsely.com",
            "sail-horizon.com", "braze.com", "iterable.com", "klaviyo.com",
            "attentivemobile.com", "bounceexchange.com", "privy.com"
    };

    /**
     * Servicios cuyo unico producto es identificar el aparato. Aqui no hay
     * matiz: si cargan, te ponen un identificador persistente.
     */
    private static final String[] FINGERPRINT = {
            "fingerprintjs.com", "fpjs.io", "fpjscdn.net", "fpnpmcdn.net",
            "api.fpjs.io", "iovation.com", "iesnare.com", "threatmetrix.com",
            "online-metrix.net", "siftscience.com", "sift.com",
            "deviceinfo.me", "augur.io", "clientjs.org", "maxmind.com",
            "whitepages.com", "trustpid.com", "id5-sync.com", "crwdcntrl.net",
            "liadm.com", "liveintent.com", "zeotap.com", "permutive.com",
            "tapjoy.com", "device-id.com"
    };

    /**
     * Antibot / antifraude. Tambien te ponen huella, pero bloquearlos rompe
     * pagos y registros en sitios reales, asi que solo caen en nivel agresivo.
     */
    private static final String[] ANTIBOT = {
            "perimeterx.net", "px-cdn.net", "px-cloud.net", "datadome.co",
            "forter.com", "castle.io", "arkoselabs.com", "funcaptcha.com",
            "shape.io", "f5.com", "humansecurity.com"
    };

    /** Nombres de archivo tipicos de scripts de huella servidos desde el propio sitio. */
    private static final String[] FP_FILES = {
            "fingerprint2.js", "fingerprint2.min.js", "fingerprintjs",
            "fp.min.js", "fpjs", "clientjs.min.js", "deviceprint", "device_print",
            "iovation.js", "tmx.js", "canvasfp"
    };

    /**
     * Lista grande (formato hosts) empaquetada en la APK. Las ~130 entradas
     * escritas a mano de aqui abajo se quedan corchas frente a los miles de
     * dominios que usan los rastreadores de verdad. Se carga en segundo plano
     * para no retrasar el arranque; hasta que termina manda la lista interna.
     *
     * Va dentro de la APK a proposito: descargarla al vuelo significaria
     * anunciarle a un servidor cada vez que abres el navegador.
     */
    private static volatile Set<String> big;

    static void loadBigListAsync(final Context ctx) {
        if (big != null) return;
        final Context app = ctx.getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                Set<String> out = new HashSet<>(1 << 17);
                try (InputStream in = app.getAssets().open("hosts.txt");
                     BufferedReader r = new BufferedReader(
                             new InputStreamReader(in, StandardCharsets.UTF_8), 1 << 16)) {
                    String line;
                    while ((line = r.readLine()) != null) {
                        if (line.isEmpty() || line.charAt(0) == '#') continue;
                        int sp = line.indexOf(' ');
                        if (sp < 0) sp = line.indexOf('\t');
                        String host = (sp < 0 ? line : line.substring(sp + 1)).trim();
                        int c = host.indexOf('#');
                        if (c >= 0) host = host.substring(0, c).trim();
                        if (host.isEmpty() || host.indexOf('.') < 0) continue;
                        if (host.equals("localhost") || host.endsWith(".localdomain")) continue;
                        if (host.startsWith("www.")) host = host.substring(4);
                        out.add(host.toLowerCase());
                    }
                } catch (Throwable ignored) {
                    // Sin lista empaquetada: sigue valiendo la interna.
                }
                if (!out.isEmpty()) big = out;
            }
        }, "blocklist").start();
    }

    /** Cuantos dominios tiene la lista grande ya cargada (0 si aun no esta). */
    static int bigSize() {
        Set<String> b = big;
        return b == null ? 0 : b.size();
    }

    private final Set<String> ads = set(ADS);
    private final Set<String> fp = set(FINGERPRINT);
    private final Set<String> antibot = set(ANTIBOT);

    private static Set<String> set(String[] arr) {
        Set<String> s = new HashSet<>(arr.length * 2);
        Collections.addAll(s, arr);
        return s;
    }

    /** ¿Esta el host (o alguno de sus dominios padre) en la lista? */
    private static boolean matches(Set<String> list, String host) {
        if (host == null) return false;
        String h = host.toLowerCase();
        int from = 0;
        while (true) {
            if (list.contains(h.substring(from))) return true;
            int dot = h.indexOf('.', from);
            if (dot < 0) return false;
            from = dot + 1;
            if (from >= h.length()) return false;
        }
    }

    boolean isAd(String host) {
        if (matches(ads, host)) return true;
        Set<String> b = big;
        return b != null && matches(b, host);
    }

    boolean isFingerprinter(String host, boolean aggressive) {
        if (matches(fp, host)) return true;
        return aggressive && matches(antibot, host);
    }

    /** Script de huella servido desde el propio sitio (por el nombre del archivo). */
    static boolean looksLikeFpScript(String path) {
        if (path == null) return false;
        String p = path.toLowerCase();
        for (String f : FP_FILES) if (p.contains(f)) return true;
        return false;
    }
}
