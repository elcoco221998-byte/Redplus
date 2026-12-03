package com.redplus.browser;

import android.content.Context;
import android.webkit.WebView;

import androidx.webkit.WebViewCompat;

/**
 * User-Agent del navegador.
 *
 * El WebView por defecto manda algo como:
 *   Mozilla/5.0 (Linux; Android 14; SM-A546B Build/UP1A.231005.007; wv) ...
 * Ahi van dos regalos: el MODELO EXACTO del telefono y la marca "wv" que dice
 * "soy un WebView dentro de una app". Se reemplaza por el User-Agent reducido
 * que manda Chrome de verdad en Android, que es IDENTICO para todos los
 * telefonos ("Android 10; K") -- justamente para no identificar a nadie.
 */
final class UaProfile {

    final String userAgent;
    final String fullVersion;
    final String major;

    private UaProfile(String ua, String full, String major) {
        this.userAgent = ua;
        this.fullVersion = full;
        this.major = major;
    }

    static UaProfile build(Context ctx) {
        String version = "131.0.6778.81";
        try {
            android.content.pm.PackageInfo pi = WebViewCompat.getCurrentWebViewPackage(ctx);
            if (pi != null && pi.versionName != null && pi.versionName.matches("\\d+(\\.\\d+)*")) {
                version = pi.versionName;
            }
        } catch (Throwable ignored) {}

        String major = version.contains(".") ? version.substring(0, version.indexOf('.')) : version;
        // Chrome en Android manda siempre el mismo UA "reducido": la version
        // mayor real y ceros en el resto.
        String ua = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko)"
                + " Chrome/" + major + ".0.0.0 Mobile Safari/537.36";
        return new UaProfile(ua, version, major);
    }

    /** UA real del WebView, solo para la pantalla de diagnostico. */
    static String deviceDefault(WebView wv) {
        try { return wv.getSettings().getUserAgentString(); } catch (Throwable t) { return "?"; }
    }
}
