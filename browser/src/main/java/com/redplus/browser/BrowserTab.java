package com.redplus.browser;

import android.annotation.SuppressLint;
import android.content.Context;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebSettings;
import android.webkit.WebView;

import androidx.webkit.ScriptHandler;
import androidx.webkit.WebSettingsCompat;
import androidx.webkit.WebViewFeature;

/** Una pestaña: su WebView, su estado y su blindaje. */
final class BrowserTab {

    final WebView web;
    final boolean privateTab;
    /** La pestaña de diagnostico recibe el informe del blindaje; ninguna otra. */
    final boolean diagnostic;

    String title = "";
    String url = "";
    int progress = 100;
    private ScriptHandler shieldScript;

    @SuppressLint("SetJavaScriptEnabled")
    BrowserTab(Context ctx, Prefs prefs, ShieldEngine shield, UaProfile ua,
               boolean privateTab, boolean diagnostic) {
        this.privateTab = privateTab;
        this.diagnostic = diagnostic;

        web = new WebView(ctx);
        web.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(prefs.on(Prefs.JAVASCRIPT));
        s.setDomStorageEnabled(true);
        s.setSupportMultipleWindows(true);
        s.setJavaScriptCanOpenWindowsAutomatically(false);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setMediaPlaybackRequiresUserGesture(true);
        s.setGeolocationEnabled(false);
        s.setSaveFormData(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setCacheMode(privateTab ? WebSettings.LOAD_NO_CACHE : WebSettings.LOAD_DEFAULT);

        // El User-Agent del WebView delata el modelo del telefono y que es un
        // WebView; se cambia por el de un Chrome normal de Android.
        if (prefs.on(Prefs.SPOOF_UA)) s.setUserAgentString(ua.userAgent);

        // Safe Browsing manda a Google un resumen de cada URL que visitas.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.SAFE_BROWSING_ENABLE)) {
            WebSettingsCompat.setSafeBrowsingEnabled(s, prefs.on(Prefs.SAFE_BROWSING));
        }
        // Quita la cabecera X-Requested-With, que revela el nombre del paquete.
        if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
            try {
                WebSettingsCompat.setRequestedWithHeaderOriginAllowList(
                        s, java.util.Collections.<String>emptySet());
            } catch (Throwable ignored) {}
        }

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptThirdPartyCookies(web, prefs.on(Prefs.THIRD_PARTY_COOKIES));

        web.setVerticalScrollBarEnabled(true);
        web.setHorizontalScrollBarEnabled(false);

        installShield(shield);
    }

    /** Vuelve a aplicar los ajustes que pueden cambiar en caliente. */
    void applyPrefs(Prefs prefs, UaProfile ua) {
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(prefs.on(Prefs.JAVASCRIPT));
        s.setUserAgentString(prefs.on(Prefs.SPOOF_UA) ? ua.userAgent : null);
        if (WebViewFeature.isFeatureSupported(WebViewFeature.SAFE_BROWSING_ENABLE)) {
            WebSettingsCompat.setSafeBrowsingEnabled(s, prefs.on(Prefs.SAFE_BROWSING));
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(
                web, prefs.on(Prefs.THIRD_PARTY_COOKIES));
    }

    void installShield(ShieldEngine shield) {
        if (shieldScript != null) {
            try { shieldScript.remove(); } catch (Throwable ignored) {}
            shieldScript = null;
        }
        shieldScript = shield.install(web, diagnostic);
    }

    String displayTitle() {
        if (title != null && !title.isEmpty()) return title;
        if (url != null && !url.isEmpty()) return url;
        return "Nueva pestaña";
    }

    void destroy() {
        try {
            web.stopLoading();
            web.loadUrl("about:blank");
            if (web.getParent() instanceof ViewGroup) ((ViewGroup) web.getParent()).removeView(web);
            web.removeAllViews();
            web.destroy();
        } catch (Throwable ignored) {}
    }
}
