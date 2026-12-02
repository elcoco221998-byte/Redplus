package com.redplus.app;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import androidx.webkit.ProxyConfig;
import androidx.webkit.ProxyController;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MainActivity extends Activity {

    private static final String HOME_URL = "https://m.youtube.com/";
    private static final int REQ_NOTIF = 2;

    /** Referencia para que el servicio de notificación pueda controlar el reproductor. */
    static MainActivity instance;

    private WebView webView;
    private FrameLayout root;
    private View customView;
    private WebChromeClient.CustomViewCallback customViewCallback;
    private String injectJs;
    private boolean documentStartSupported;
    private static LocalProxy proxy;

    // Dominios / rutas de publicidad y rastreo que se bloquean dentro de la app.
    private static final String[] BLOCKED_HOSTS = {
            "doubleclick.net", "googleadservices.com", "googlesyndication.com",
            "google-analytics.com", "googletagservices.com", "googletagmanager.com",
            "imasdk.googleapis.com", "ads.youtube.com", "adservice.google.com",
            "pagead2.googlesyndication.com", "static.doubleclick.net"
    };
    private static final String[] BLOCKED_PATHS = {
            "/pagead/", "/api/stats/ads", "/ptracking", "/get_midroll_info",
            "/youtubei/v1/log_event", "/api/stats/qoe?adformat", "/ad_data_", "/generate_204?ad"
    };

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        instance = this;

        injectJs = readAsset("redplus.js");

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        webView = new WebView(this);
        root.addView(webView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);

        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setSupportMultipleWindows(false);
        // Quita la marca "wv" para que YouTube/Google traten la app como Chrome normal.
        s.setUserAgentString(s.getUserAgentString().replace("; wv", ""));

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(webView, true);

        // Mantiene el proceso del reproductor con prioridad alta aunque la pantalla esté apagada.
        webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false);
        webView.addJavascriptInterface(new Bridge(), "RedPlusBridge");

        documentStartSupported = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT);
        if (documentStartSupported) {
            WebViewCompat.addDocumentStartJavaScript(webView, injectJs, Collections.singleton("*"));
        }

        webView.setWebViewClient(new Client());
        webView.setWebChromeClient(new Chrome());

        startPlaybackService();
        requestNotificationPermission();
        askBatteryOptimizationOnce();

        final Bundle saved = savedInstanceState;
        // DNS de NextDNS sólo para esta app (sin VPN): el WebView sale por un proxy interno
        // que resuelve los dominios con NextDNS. Cuando está listo, se carga YouTube.
        setupInAppDns(() -> {
            if (webView == null) return;
            if (saved != null) webView.restoreState(saved);
            else webView.loadUrl(urlFromIntent(getIntent()));
        });
    }

    private void setupInAppDns(Runnable then) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
            then.run();
            return;
        }
        try {
            if (proxy == null) proxy = new LocalProxy();
            ProxyConfig cfg = new ProxyConfig.Builder()
                    .addProxyRule("127.0.0.1:" + proxy.port())
                    .build();
            ProxyController.getInstance().setProxyOverride(cfg, new android.os.Handler(android.os.Looper.getMainLooper())::post, then);
        } catch (Exception e) {
            then.run();
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        String url = urlFromIntent(intent);
        if (!HOME_URL.equals(url) || webView.getUrl() == null) webView.loadUrl(url);
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        webView.saveState(outState);
    }

    // IMPORTANTE: no llamamos webView.onPause()/pauseTimers() para que el audio siga
    // sonando con la app en segundo plano o con la pantalla apagada.
    @Override
    protected void onPause() {
        super.onPause();
        CookieManager.getInstance().flush();
    }

    @Override
    protected void onDestroy() {
        if (instance == this) instance = null;
        stopService(new Intent(this, PlaybackService.class));
        if (webView != null) {
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (customView != null) {
            exitFullscreen();
        } else if (webView.canGoBack()) {
            webView.goBack();
        } else {
            // Manda la app al fondo en vez de cerrarla, así la música sigue.
            moveTaskToBack(true);
        }
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        // Si hay un video en pantalla completa, pasa a modo imagen en imagen.
        if (customView != null) {
            try {
                enterPictureInPictureMode();
            } catch (Exception ignored) {
            }
        }
    }

    // ---------------- Control del reproductor (desde la notificación) ----------------

    void runJs(final String js) {
        runOnUiThread(() -> {
            if (webView != null) webView.evaluateJavascript(js, null);
        });
    }

    void togglePlay() { runJs("window.__redplusToggle&&window.__redplusToggle()"); }

    void play() { runJs("window.__redplusPlay&&window.__redplusPlay()"); }

    void pause() { runJs("window.__redplusPause&&window.__redplusPause()"); }

    void closeApp() {
        runOnUiThread(() -> {
            pause();
            finishAndRemoveTask();
        });
    }

    private class Bridge {
        @JavascriptInterface
        public void onState(boolean playing, String title) {
            PlaybackService.updateState(MainActivity.this, playing, title);
        }
    }

    // ---------------- Servicios ----------------

    private void startPlaybackService() {
        Intent i = new Intent(this, PlaybackService.class);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
        else startService(i);
    }

    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
        }
    }

    @SuppressLint("BatteryLife")
    private void askBatteryOptimizationOnce() {
        SharedPreferences p = getSharedPreferences("redplus", MODE_PRIVATE);
        if (p.getBoolean("asked_battery", false)) return;
        p.edit().putBoolean("asked_battery", true).apply();
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (pm != null && !pm.isIgnoringBatteryOptimizations(getPackageName())) {
            try {
                startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception ignored) {
            }
        }
    }

    // ---------------- WebView ----------------

    private static boolean isYouTubeOrGoogle(String host) {
        if (host == null) return false;
        return host.endsWith("youtube.com") || host.endsWith("youtu.be")
                || host.endsWith("google.com") || host.endsWith("gstatic.com")
                || host.endsWith("googleusercontent.com") || host.endsWith("ytimg.com")
                || host.endsWith("youtube-nocookie.com") || host.contains("google.");
    }

    private static boolean isBlocked(Uri uri) {
        String host = uri.getHost();
        if (host == null) return false;
        for (String h : BLOCKED_HOSTS) {
            if (host.equals(h) || host.endsWith("." + h)) return true;
        }
        if (host.endsWith("youtube.com") || host.endsWith("google.com")) {
            String full = uri.getPath() + (uri.getQuery() != null ? "?" + uri.getQuery() : "");
            for (String p : BLOCKED_PATHS) {
                if (full.contains(p)) return true;
            }
        }
        return false;
    }

    private class Client extends WebViewClient {
        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            if (isBlocked(request.getUrl())) {
                return new WebResourceResponse("text/plain", "utf-8",
                        new ByteArrayInputStream(new byte[0]));
            }
            return super.shouldInterceptRequest(view, request);
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            Uri uri = request.getUrl();
            String scheme = uri.getScheme();
            if ("http".equals(scheme) || "https".equals(scheme)) {
                if (isYouTubeOrGoogle(uri.getHost())) return false;
                openExternal(uri);
                return true;
            }
            // intent://, vnd.youtube:// etc. -> se ignoran para quedarnos en RedPlus
            return true;
        }

        @Override
        public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
            super.onPageStarted(view, url, favicon);
            if (!documentStartSupported) view.evaluateJavascript(injectJs, null);
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            super.onPageFinished(view, url);
            // Respaldo: el script se protege contra doble inyección.
            view.evaluateJavascript(injectJs, null);
        }
    }

    private class Chrome extends WebChromeClient {
        @Override
        public void onShowCustomView(View view, CustomViewCallback callback) {
            if (customView != null) {
                callback.onCustomViewHidden();
                return;
            }
            customView = view;
            customViewCallback = callback;
            root.addView(view, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            webView.setVisibility(View.GONE);
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
            setFullscreenBars(true);
        }

        @Override
        public void onHideCustomView() {
            exitFullscreen();
        }
    }

    private void exitFullscreen() {
        if (customView == null) return;
        root.removeView(customView);
        customView = null;
        webView.setVisibility(View.VISIBLE);
        if (customViewCallback != null) customViewCallback.onCustomViewHidden();
        customViewCallback = null;
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        setFullscreenBars(false);
    }

    private void setFullscreenBars(boolean on) {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = getWindow().getInsetsController();
            if (c == null) return;
            if (on) {
                c.hide(WindowInsets.Type.systemBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            } else {
                c.show(WindowInsets.Type.systemBars());
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(on
                    ? View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    : View.SYSTEM_UI_FLAG_VISIBLE);
        }
    }

    // ---------------- Utilidades ----------------

    private void openExternal(Uri uri) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, uri));
        } catch (ActivityNotFoundException ignored) {
        }
    }

    private static final Pattern URL_IN_TEXT = Pattern.compile("https?://\\S+");

    private String urlFromIntent(Intent intent) {
        if (intent == null) return HOME_URL;
        String url = null;
        if (Intent.ACTION_VIEW.equals(intent.getAction()) && intent.getData() != null) {
            url = intent.getData().toString();
        } else if (Intent.ACTION_SEND.equals(intent.getAction())) {
            String text = intent.getStringExtra(Intent.EXTRA_TEXT);
            if (text != null) {
                Matcher m = URL_IN_TEXT.matcher(text);
                if (m.find()) url = m.group();
            }
        }
        if (url == null) return HOME_URL;
        Uri u = Uri.parse(url);
        if (!isYouTubeOrGoogle(u.getHost())) return HOME_URL;
        // youtu.be/ID -> m.youtube.com/watch?v=ID
        if ("youtu.be".equals(u.getHost()) && u.getLastPathSegment() != null) {
            return "https://m.youtube.com/watch?v=" + u.getLastPathSegment();
        }
        return url.replace("http://", "https://")
                .replace("://www.youtube.com", "://m.youtube.com")
                .replace("://youtube.com", "://m.youtube.com");
    }

    private String readAsset(String name) {
        try (InputStream in = getAssets().open(name)) {
            byte[] buf = new byte[in.available()];
            int off = 0;
            while (off < buf.length) {
                int r = in.read(buf, off, buf.length - off);
                if (r < 0) break;
                off += r;
            }
            return new String(buf, 0, off, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }
}
