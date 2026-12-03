package com.redplus.browser;

import android.net.Uri;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;

import java.io.ByteArrayInputStream;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;

/** Decide que peticiones no salen del telefono. */
final class RequestFilter {

    private final Prefs prefs;
    private final Blocklist list = new Blocklist();
    private final AtomicInteger blockedAds = new AtomicInteger();
    private final AtomicInteger blockedFp = new AtomicInteger();

    RequestFilter(Prefs prefs) { this.prefs = prefs; }

    int adCount() { return blockedAds.get(); }
    int fpCount() { return blockedFp.get(); }
    void resetCounters() { blockedAds.set(0); blockedFp.set(0); }

    /** @return respuesta vacia si la peticion se bloquea, null si pasa. */
    WebResourceResponse check(WebResourceRequest req) {
        try {
            Uri uri = req.getUrl();
            if (uri == null) return null;
            String scheme = uri.getScheme();
            if (scheme == null || !(scheme.equals("http") || scheme.equals("https"))) return null;

            String host = uri.getHost();
            if (host == null) return null;

            boolean aggressive = prefs.level() >= Prefs.AGGRESSIVE;

            // La navegacion principal nunca se bloquea: dejaria la pantalla en
            // blanco sin explicacion. Se filtran los recursos que carga la pagina.
            if (req.isForMainFrame()) return null;

            if (prefs.on(Prefs.BLOCK_FP_SCRIPTS)) {
                if (list.isFingerprinter(host, aggressive)
                        || Blocklist.looksLikeFpScript(uri.getPath())) {
                    blockedFp.incrementAndGet();
                    return empty();
                }
            }
            if (prefs.on(Prefs.BLOCK_ADS) && list.isAd(host)) {
                blockedAds.incrementAndGet();
                return empty();
            }
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static WebResourceResponse empty() {
        WebResourceResponse r = new WebResourceResponse(
                "text/plain", "utf-8", new ByteArrayInputStream(new byte[0]));
        r.setStatusCodeAndReasonPhrase(204, "No Content");
        r.setResponseHeaders(Collections.<String, String>emptyMap());
        return r;
    }
}
