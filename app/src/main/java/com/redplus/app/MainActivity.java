package com.redplus.app;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.PictureInPictureParams;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Rational;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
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
import android.widget.TextView;

import androidx.webkit.ProxyConfig;
import androidx.webkit.ProxyController;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MainActivity extends Activity {

    private static final String HOME_URL = "https://m.youtube.com/";
    private static final String MUSIC_URL = "https://music.youtube.com/";
    private static final int REQ_NOTIF = 2;

    /** Referencia para que el servicio de notificación pueda controlar el reproductor. */
    static MainActivity instance;

    // Estadísticas
    static final AtomicInteger blockedRequests = new AtomicInteger();
    static final AtomicInteger adsSkipped = new AtomicInteger();
    static final AtomicInteger sponsorsSkipped = new AtomicInteger();

    private static LocalProxy proxy;
    private static boolean dnsActive;

    private RedWebView webView;
    private FrameLayout root;
    private TextView fab;
    private View customView;
    private WebChromeClient.CustomViewCallback customViewCallback;
    private String injectJs;
    private boolean documentStartSupported;
    private SharedPreferences prefs;

    private volatile boolean adblock = true;
    private volatile boolean playing;
    private volatile String videoId = "";
    private volatile String videoTitle = "";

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
        prefs = getSharedPreferences("redplus", MODE_PRIVATE);
        adblock = prefs.getBoolean("adblock", true);

        injectJs = readAsset("redplus.js");

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        webView = new RedWebView(this);
        root.addView(webView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);
        addFloatingButton();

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
            ProxyController.getInstance().setProxyOverride(cfg,
                    new Handler(Looper.getMainLooper())::post, () -> {
                        dnsActive = true;
                        then.run();
                    });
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

    @Override
    protected void onStart() {
        super.onStart();
        runJs("window.__redplusSetBg&&window.__redplusSetBg(false)");
    }

    // IMPORTANTE: no llamamos webView.onPause()/pauseTimers() para que el audio siga
    // sonando con la app en segundo plano o con la pantalla apagada.
    @Override
    protected void onPause() {
        super.onPause();
        CookieManager.getInstance().flush();
    }

    @Override
    protected void onStop() {
        super.onStop();
        // Avisa al script que estamos en segundo plano: si algo pausa el video, se reanuda solo.
        runJs("window.__redplusSetBg&&window.__redplusSetBg(true)");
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
        boolean wantPip = customView != null || ("pip".equals(prefs.getString("bg_mode", "audio")) && playing);
        if (wantPip) {
            try {
                enterPictureInPictureMode(new PictureInPictureParams.Builder()
                        .setAspectRatio(new Rational(16, 9)).build());
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    public void onPictureInPictureModeChanged(boolean inPip, Configuration newConfig) {
        super.onPictureInPictureModeChanged(inPip, newConfig);
        fab.setVisibility(inPip || customView != null ? View.GONE : View.VISIBLE);
        if (customView == null) runJs("window.__redplusPip&&window.__redplusPip(" + inPip + ")");
    }

    // ---------------- Control del reproductor ----------------

    void runJs(final String js) {
        runOnUiThread(() -> {
            if (webView != null) webView.evaluateJavascript(js, null);
        });
    }

    void togglePlay() { runJs("window.__redplusToggle&&window.__redplusToggle()"); }

    void play() { runJs("window.__redplusPlay&&window.__redplusPlay()"); }

    void pause() { runJs("window.__redplusPause&&window.__redplusPause()"); }

    void seek(int seconds) { runJs("window.__redplusSeek&&window.__redplusSeek(" + seconds + ")"); }

    void seekTo(double seconds) {
        runJs("window.__redplusSeekTo&&window.__redplusSeekTo(" + String.format(Locale.US, "%.2f", seconds) + ")");
    }

    void closeApp() {
        runOnUiThread(() -> {
            pause();
            finishAndRemoveTask();
        });
    }

    private void pushConfig() {
        String js = String.format(Locale.US,
                "window.__redplusCfg={adblock:%b,sponsorblock:%b,loop:%b,speed:%s};" +
                        "window.__redplusSetCfg&&window.__redplusSetCfg(window.__redplusCfg);",
                prefs.getBoolean("adblock", true), prefs.getBoolean("sponsorblock", true),
                prefs.getBoolean("loop", false), Float.toString(prefs.getFloat("speed", 1f)));
        runJs(js);
    }

    private class Bridge {
        @JavascriptInterface
        public void onState(boolean isPlaying, String title, String author, String id, long durationMs, long positionMs) {
            playing = isPlaying;
            videoId = id == null ? "" : id;
            videoTitle = title == null ? "" : title;
            PlaybackService.updateState(MainActivity.this, isPlaying, title, author, videoId, durationMs, positionMs);
        }

        @JavascriptInterface
        public void onAdSkipped() { adsSkipped.incrementAndGet(); }

        @JavascriptInterface
        public void onSponsorSkipped() { sponsorsSkipped.incrementAndGet(); }
    }

    // ---------------- Botón flotante y menú ----------------

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    @SuppressLint("ClickableViewAccessibility")
    private void addFloatingButton() {
        fab = new TextView(this);
        fab.setText("R+");
        fab.setTextColor(Color.WHITE);
        fab.setTypeface(Typeface.DEFAULT_BOLD);
        fab.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        fab.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(0xFFE50914);
        bg.setStroke(dp(2), 0x55FFFFFF);
        fab.setBackground(bg);
        fab.setElevation(dp(6));
        fab.setAlpha(0.88f);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(dp(48), dp(48), Gravity.BOTTOM | Gravity.END);
        lp.setMargins(0, 0, dp(14), dp(130));
        root.addView(fab, lp);

        // Se puede arrastrar para que no tape nada; un toque abre el menú.
        fab.setOnTouchListener(new View.OnTouchListener() {
            float dx, dy, sx, sy;
            boolean moved;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        dx = v.getX() - e.getRawX();
                        dy = v.getY() - e.getRawY();
                        sx = e.getRawX();
                        sy = e.getRawY();
                        moved = false;
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (Math.abs(e.getRawX() - sx) > dp(8) || Math.abs(e.getRawY() - sy) > dp(8)) moved = true;
                        if (moved) {
                            v.setX(Math.max(0, Math.min(root.getWidth() - v.getWidth(), e.getRawX() + dx)));
                            v.setY(Math.max(0, Math.min(root.getHeight() - v.getHeight(), e.getRawY() + dy)));
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (!moved) showMenu();
                        return true;
                }
                return false;
            }
        });
    }

    private AlertDialog.Builder dialog() {
        return new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert);
    }

    private static String onOff(boolean b) { return b ? "✅ activado" : "⬜ desactivado"; }

    private void showMenu() {
        long sleepLeft = PlaybackService.sleepAt > 0
                ? Math.max(1, (PlaybackService.sleepAt - SystemClock.elapsedRealtime() + 59_999) / 60_000) : 0;
        String[] items = {
                "🏠  Inicio de YouTube",
                "🎵  YouTube Music",
                "⏱  Temporizador de apagado" + (sleepLeft > 0 ? "  (" + sleepLeft + " min)" : ""),
                "⚡  Velocidad: " + fmtSpeed(prefs.getFloat("speed", 1f)),
                "🔁  Repetir video: " + onOff(prefs.getBoolean("loop", false)),
                "🛡  Bloquear anuncios: " + onOff(prefs.getBoolean("adblock", true)),
                "⏭  Saltar patrocinios (SponsorBlock): " + onOff(prefs.getBoolean("sponsorblock", true)),
                "📱  Al salir de la app: " + ("pip".equals(prefs.getString("bg_mode", "audio"))
                        ? "ventana flotante" : "solo audio"),
                "🔗  Compartir video",
                "🔄  Recargar página",
                "ℹ️  Estadísticas y acerca de"
        };
        dialog().setTitle("RedPlus").setItems(items, (d, which) -> {
            switch (which) {
                case 0: webView.loadUrl(HOME_URL); break;
                case 1: webView.loadUrl(MUSIC_URL); break;
                case 2: showSleepTimer(); break;
                case 3: showSpeed(); break;
                case 4: toggle("loop", false, "Repetir video"); break;
                case 5:
                    toggle("adblock", true, "Bloqueo de anuncios");
                    adblock = prefs.getBoolean("adblock", true);
                    break;
                case 6: toggle("sponsorblock", true, "SponsorBlock"); break;
                case 7: showBgMode(); break;
                case 8: shareVideo(); break;
                case 9: webView.reload(); break;
                case 10: showAbout(); break;
            }
        }).show();
    }

    private void toggle(String key, boolean def, String label) {
        boolean v = !prefs.getBoolean(key, def);
        prefs.edit().putBoolean(key, v).apply();
        pushConfig();
        toast(label + (v ? " activado" : " desactivado"));
    }

    private void toast(String msg) {
        runJs("window.__redplusToast&&window.__redplusToast(" + jsString(msg) + ")");
    }

    private static String jsString(String s) {
        return "'" + s.replace("\\", "\\\\").replace("'", "\\'") + "'";
    }

    private static final float[] SPEEDS = {0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f};

    private static String fmtSpeed(float f) {
        return (f == (int) f ? String.valueOf((int) f) : String.valueOf(f)) + "x";
    }

    private void showSpeed() {
        float cur = prefs.getFloat("speed", 1f);
        String[] labels = new String[SPEEDS.length];
        int checked = 2;
        for (int i = 0; i < SPEEDS.length; i++) {
            labels[i] = fmtSpeed(SPEEDS[i]) + (SPEEDS[i] == 1f ? " (normal)" : "");
            if (SPEEDS[i] == cur) checked = i;
        }
        dialog().setTitle("Velocidad de reproducción").setSingleChoiceItems(labels, checked, (d, i) -> {
            prefs.edit().putFloat("speed", SPEEDS[i]).apply();
            pushConfig();
            runJs("window.__redplusSpeed&&window.__redplusSpeed(" + SPEEDS[i] + ")");
            d.dismiss();
        }).show();
    }

    private void showSleepTimer() {
        final int[] mins = {0, 10, 15, 30, 45, 60, 90, 120};
        String[] labels = new String[mins.length];
        for (int i = 0; i < mins.length; i++) labels[i] = mins[i] == 0 ? "Desactivar" : mins[i] + " minutos";
        dialog().setTitle("Pausar la música después de…").setItems(labels, (d, i) -> {
            PlaybackService.setSleepTimer(this, mins[i]);
            toast(mins[i] == 0 ? "Temporizador desactivado" : "Se pausará en " + mins[i] + " min");
        }).show();
    }

    private void showBgMode() {
        boolean pip = "pip".equals(prefs.getString("bg_mode", "audio"));
        String[] labels = {"🎧  Solo audio (pantalla apagada / otras apps)", "🖼  Ventana flotante con el video"};
        dialog().setTitle("Al salir de la app").setSingleChoiceItems(labels, pip ? 1 : 0, (d, i) -> {
            prefs.edit().putString("bg_mode", i == 1 ? "pip" : "audio").apply();
            d.dismiss();
        }).show();
    }

    private void shareVideo() {
        String url = videoId.isEmpty() ? webView.getUrl() : "https://youtu.be/" + videoId;
        if (url == null) return;
        Intent i = new Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, (videoTitle.isEmpty() ? "" : videoTitle + "\n") + url);
        startActivity(Intent.createChooser(i, "Compartir video"));
    }

    private void showAbout() {
        String version;
        try {
            version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            version = "";
        }
        String msg = "Versión " + version + "\n\n"
                + "🛡 Peticiones de anuncios/rastreo bloqueadas: " + blockedRequests.get() + "\n"
                + "⏩ Anuncios de video saltados: " + adsSkipped.get() + "\n"
                + "⏭ Patrocinios saltados: " + sponsorsSkipped.get() + "\n\n"
                + "🌐 DNS: NextDNS (4e68f6) "
                + (dnsActive ? "activo solo dentro de RedPlus" : "no disponible en este WebView") + "\n\n"
                + "Consejo: para que el audio no se corte con la pantalla apagada, deja RedPlus "
                + "\"sin restricciones\" en Ajustes › Batería.";
        dialog().setTitle("RedPlus").setMessage(msg)
                .setPositiveButton("OK", null)
                .setNeutralButton("Ajustes de batería", (d, w) -> openBatterySettings())
                .show();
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

    private void askBatteryOptimizationOnce() {
        if (prefs.getBoolean("asked_battery", false)) return;
        prefs.edit().putBoolean("asked_battery", true).apply();
        openBatterySettings();
    }

    @SuppressLint("BatteryLife")
    private void openBatterySettings() {
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        try {
            if (pm != null && !pm.isIgnoringBatteryOptimizations(getPackageName())) {
                startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:" + getPackageName())));
            } else {
                startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getPackageName())));
            }
        } catch (Exception ignored) {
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
            if (adblock && isBlocked(request.getUrl())) {
                blockedRequests.incrementAndGet();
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
            pushConfig();
            if (!documentStartSupported) view.evaluateJavascript(injectJs, null);
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            super.onPageFinished(view, url);
            // Respaldo: el script se protege contra doble inyección.
            view.evaluateJavascript(injectJs, null);
            pushConfig();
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
            fab.setVisibility(View.GONE);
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
        fab.setVisibility(View.VISIBLE);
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
