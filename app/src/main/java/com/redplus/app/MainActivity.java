package com.redplus.app;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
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
import android.provider.Settings;
import android.util.Rational;
import android.util.TypedValue;
import android.view.Gravity;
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
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.core.splashscreen.SplashScreen;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;
import androidx.webkit.ProxyConfig;
import androidx.webkit.ProxyController;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MainActivity extends Activity {

    private static final String HOME_URL = "https://m.youtube.com/";
    private static final int REQ_NOTIF = 2;

    /** Referencia para que el servicio de notificación pueda controlar el reproductor. */
    static MainActivity instance;

    private static LocalProxy proxy;

    private RedWebView webView;
    private FrameLayout root;
    private SwipeRefreshLayout swipe;
    private ProgressBar progress;
    private View splash;
    private View offline;
    private boolean splashGone;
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
        SplashScreen.installSplashScreen(this);
        super.onCreate(savedInstanceState);
        instance = this;
        prefs = getSharedPreferences("redplus", MODE_PRIVATE);
        adblock = prefs.getBoolean("adblock", true);

        injectJs = readAsset("redplus.js");

        buildUi();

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
        // Tema oscuro de YouTube por defecto (si el usuario no eligió otro).
        String ck = cm.getCookie("https://m.youtube.com");
        if (ck == null || !ck.contains("PREF=")) {
            cm.setCookie("https://m.youtube.com", "PREF=f6=400; domain=.youtube.com; path=/; max-age=31536000");
        }

        // Mantiene el proceso del reproductor con prioridad alta aunque la pantalla esté apagada.
        webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false);
        webView.addJavascriptInterface(new Bridge(false), "RedPlusBridge");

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
                    new Handler(Looper.getMainLooper())::post, then);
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
    protected void onResume() {
        super.onResume();
        applySettings();
    }

    /** Aplica los ajustes guardados (llamado también desde la pantalla de Ajustes). */
    void applySettings() {
        adblock = prefs.getBoolean("adblock", true);
        pushConfig();
    }

    void setSpeed(float speed) {
        runJs("window.__redplusSpeed&&window.__redplusSpeed(" + speed + ")");
    }

    @Override
    protected void onStart() {
        super.onStart();
        allJs("window.__redplusSetBg&&window.__redplusSetBg(false)");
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
        allJs("window.__redplusSetBg&&window.__redplusSetBg(true)");
    }

    @Override
    protected void onDestroy() {
        if (instance == this) instance = null;
        stopService(new Intent(this, PlaybackService.class));
        if (mini != null) {
            mini.destroy();
            mini = null;
        }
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
        if (customView == null) mainJs("window.__redplusPip&&window.__redplusPip(" + inPip + ")");
    }

    // ---------------- Control del reproductor ----------------

    /** Ejecuta JS en el reproductor activo (el mini reproductor si está abierto). */
    void runJs(final String js) {
        runOnUiThread(() -> {
            WebView w = mini != null ? mini : webView;
            if (w != null) w.evaluateJavascript(js, null);
        });
    }

    /** Ejecuta JS en la página principal. */
    private void mainJs(final String js) {
        runOnUiThread(() -> {
            if (webView != null) webView.evaluateJavascript(js, null);
        });
    }

    /** Ejecuta JS en ambas vistas (página principal y mini reproductor). */
    private void allJs(final String js) {
        runOnUiThread(() -> {
            if (webView != null) webView.evaluateJavascript(js, null);
            if (mini != null) mini.evaluateJavascript(js, null);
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

    private String configJs(boolean forMini) {
        return String.format(Locale.US,
                "window.__redplusCfg={adblock:%b,sponsorblock:%b,loop:%b,speed:%s,mini:%b,miniplayer:%b};" +
                        "window.__redplusSetCfg&&window.__redplusSetCfg(window.__redplusCfg);",
                prefs.getBoolean("adblock", true), prefs.getBoolean("sponsorblock", true),
                prefs.getBoolean("loop", false), Float.toString(prefs.getFloat("speed", 1f)),
                forMini, prefs.getBoolean("miniplayer", true));
    }

    private void pushConfig() {
        mainJs(configJs(false));
        if (mini != null) {
            final String js = configJs(true);
            runOnUiThread(() -> { if (mini != null) mini.evaluateJavascript(js, null); });
        }
    }

    private class Bridge {
        private final boolean isMini;

        Bridge(boolean isMini) { this.isMini = isMini; }

        @JavascriptInterface
        public void onState(boolean isPlaying, String title, String author, String id, long durationMs, long positionMs) {
            if (isMini) {
                runOnUiThread(() -> {
                    if (mini == null) return;
                    miniPlaying = isPlaying;
                    miniPlay.setImageResource(isPlaying ? R.drawable.ic_pause : R.drawable.ic_play);
                    if (title != null && !title.isEmpty()) miniTitle.setText(title);
                });
            } else if (isPlaying && id != null && !id.isEmpty() && mini != null) {
                // Se abrió otro video en la página: el mini reproductor se cierra.
                runOnUiThread(MainActivity.this::closeMini);
            }
            playing = isPlaying;
            videoId = id == null ? "" : id;
            videoTitle = title == null ? "" : title;
            PlaybackService.updateState(MainActivity.this, isPlaying, title, author, videoId, durationMs, positionMs);
        }

        /** La página principal salió de un video que se estaba reproduciendo. */
        @JavascriptInterface
        public void onLeaveWatch(String id, double position, String title) {
            if (isMini || id == null || id.isEmpty()) return;
            if (!prefs.getBoolean("miniplayer", true)) return;
            runOnUiThread(() -> openMini(id, position, title));
        }
    }

    // ---------------- Mini reproductor ----------------

    private RedWebView mini;
    private FrameLayout miniCard;
    private TextView miniTitle;
    private ImageView miniPlay;
    private String miniId = "";
    private boolean miniPlaying;

    @SuppressLint({"SetJavaScriptEnabled", "ClickableViewAccessibility"})
    private void openMini(String id, double position, String title) {
        if (mini != null && id.equals(miniId)) return;
        closeMini();
        // Pausa el video de la página principal para que no suenen dos a la vez.
        mainJs("window.__redplusPause&&window.__redplusPause()");

        miniId = id;
        int w = Math.min(root.getWidth(), root.getHeight()) * 56 / 100;
        if (w <= 0) w = dp(220);
        int vh = w * 9 / 16;
        int barH = dp(44);

        miniCard = new FrameLayout(this);
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(0xFF212121);
        cardBg.setCornerRadius(dp(12));
        miniCard.setBackground(cardBg);
        miniCard.setClipToOutline(true);
        miniCard.setElevation(dp(12));

        mini = new RedWebView(this);
        mini.setBackgroundColor(Color.BLACK);
        WebSettings ms = mini.getSettings();
        ms.setJavaScriptEnabled(true);
        ms.setDomStorageEnabled(true);
        ms.setMediaPlaybackRequiresUserGesture(false);
        ms.setUserAgentString(webView.getSettings().getUserAgentString());
        CookieManager.getInstance().setAcceptThirdPartyCookies(mini, true);
        mini.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false);
        mini.addJavascriptInterface(new Bridge(true), "RedPlusBridge");
        final String cfg = configJs(true);
        if (documentStartSupported) {
            WebViewCompat.addDocumentStartJavaScript(mini, cfg + injectJs, Collections.singleton("*"));
        }
        mini.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                if (adblock && isBlocked(request.getUrl())) {
                    return new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream(new byte[0]));
                }
                return super.shouldInterceptRequest(view, request);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return !isYouTubeOrGoogle(request.getUrl().getHost());
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                view.evaluateJavascript(cfg, null);
                if (!documentStartSupported) view.evaluateJavascript(injectJs, null);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                view.evaluateJavascript(cfg + injectJs, null);
            }
        });
        miniCard.addView(mini, new FrameLayout.LayoutParams(w, vh, Gravity.TOP));

        // Capa transparente encima del video: tocar = ampliar, arrastrar = mover.
        View touch = new View(this);
        miniCard.addView(touch, new FrameLayout.LayoutParams(w, vh, Gravity.TOP));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(12), 0, dp(4), 0);
        miniTitle = new TextView(this);
        miniTitle.setText(title == null ? "" : title);
        miniTitle.setTextColor(0xFFF1F1F1);
        miniTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        miniTitle.setSingleLine(true);
        miniTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        bar.addView(miniTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        miniPlay = miniButton(R.drawable.ic_pause);
        miniPlay.setOnClickListener(v -> runJs("window.__redplusToggle&&window.__redplusToggle()"));
        bar.addView(miniPlay, new LinearLayout.LayoutParams(dp(40), dp(40)));
        ImageView close = miniButton(R.drawable.ic_close);
        close.setOnClickListener(v -> closeMini());
        bar.addView(close, new LinearLayout.LayoutParams(dp(40), dp(40)));
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(w, barH, Gravity.TOP);
        blp.topMargin = vh;
        miniCard.addView(bar, blp);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(w, vh + barH, Gravity.BOTTOM | Gravity.END);
        lp.setMargins(0, 0, dp(10), dp(72));
        root.addView(miniCard, lp);
        if (splash != null) splash.bringToFront();

        touch.setOnTouchListener(new View.OnTouchListener() {
            float dx, dy, sx, sy;
            boolean moved;

            @Override
            public boolean onTouch(View v, android.view.MotionEvent e) {
                switch (e.getActionMasked()) {
                    case android.view.MotionEvent.ACTION_DOWN:
                        dx = miniCard.getX() - e.getRawX();
                        dy = miniCard.getY() - e.getRawY();
                        sx = e.getRawX();
                        sy = e.getRawY();
                        moved = false;
                        return true;
                    case android.view.MotionEvent.ACTION_MOVE:
                        if (Math.abs(e.getRawX() - sx) > dp(8) || Math.abs(e.getRawY() - sy) > dp(8)) moved = true;
                        if (moved) {
                            miniCard.setX(Math.max(0, Math.min(root.getWidth() - miniCard.getWidth(), e.getRawX() + dx)));
                            miniCard.setY(Math.max(0, Math.min(root.getHeight() - miniCard.getHeight(), e.getRawY() + dy)));
                        }
                        return true;
                    case android.view.MotionEvent.ACTION_UP:
                        if (!moved) expandMini();
                        return true;
                }
                return false;
            }
        });

        miniCard.setAlpha(0f);
        miniCard.setScaleX(0.85f);
        miniCard.setScaleY(0.85f);
        miniCard.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(220).start();

        int t = (int) Math.max(0, Math.floor(position));
        mini.loadUrl("https://m.youtube.com/watch?v=" + id + (t > 0 ? "&t=" + t + "s" : ""));
    }

    private ImageView miniButton(int icon) {
        ImageView b = new ImageView(this);
        b.setImageResource(icon);
        b.setPadding(dp(8), dp(8), dp(8), dp(8));
        android.util.TypedValue tv = new android.util.TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true);
        b.setBackgroundResource(tv.resourceId);
        return b;
    }

    /** Toca el mini reproductor: el video vuelve a la pantalla grande en el mismo segundo. */
    private void expandMini() {
        if (mini == null) return;
        final String id = miniId;
        mini.evaluateJavascript("(function(){var v=document.querySelector('video');return v?v.currentTime:0})()", r -> {
            double pos = 0;
            try { pos = Double.parseDouble(r); } catch (Exception ignored) { }
            closeMini();
            int t = (int) Math.max(0, Math.floor(pos));
            webView.loadUrl("https://m.youtube.com/watch?v=" + id + (t > 0 ? "&t=" + t + "s" : ""));
        });
    }

    void closeMini() {
        if (mini == null) return;
        final FrameLayout card = miniCard;
        final RedWebView w = mini;
        mini = null;
        miniCard = null;
        miniId = "";
        miniPlaying = false;
        w.evaluateJavascript("window.__redplusPause&&window.__redplusPause()", null);
        card.animate().alpha(0f).scaleX(0.85f).scaleY(0.85f).setDuration(180).withEndAction(() -> {
            root.removeView(card);
            w.destroy();
        }).start();
    }

    // ---------------- Interfaz ----------------

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private void buildUi() {
        int bg = 0xFF0F0F0F;
        root = new FrameLayout(this);
        root.setBackgroundColor(bg);

        webView = new RedWebView(this);
        webView.setBackgroundColor(bg);
        swipe = new SwipeRefreshLayout(this);
        swipe.setColorSchemeColors(0xFFE50914);
        swipe.setProgressBackgroundColorSchemeColor(0xFF212121);
        swipe.setDistanceToTriggerSync(dp(140));
        swipe.setOnChildScrollUpCallback((parent, child) -> webView.getScrollY() > 0);
        swipe.setOnRefreshListener(() -> {
            webView.reload();
            swipe.postDelayed(() -> swipe.setRefreshing(false), 1200);
        });
        swipe.addView(webView, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(swipe, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Barra de carga fina y roja arriba.
        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.setProgressTintList(android.content.res.ColorStateList.valueOf(0xFFE50914));
        progress.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0x00000000));
        root.addView(progress, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3), Gravity.TOP));

        offline = buildOfflineView();
        offline.setVisibility(View.GONE);
        root.addView(offline, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        splash = buildSplash();
        root.addView(splash, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.postDelayed(this::hideSplash, 4000);

        setContentView(root);
    }

    private View buildSplash() {
        FrameLayout f = new FrameLayout(this);
        f.setBackgroundColor(0xFF0F0F0F);
        f.setClickable(true);

        LinearLayout center = new LinearLayout(this);
        center.setOrientation(LinearLayout.VERTICAL);
        center.setGravity(Gravity.CENTER);
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_launcher_foreground_small);
        logo.setBackgroundResource(R.drawable.bg_logo);
        logo.setElevation(dp(8));
        center.addView(logo, new LinearLayout.LayoutParams(dp(96), dp(96)));
        TextView name = new TextView(this);
        name.setText("RedPlus");
        name.setTextColor(0xFFF1F1F1);
        name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30);
        name.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        name.setLetterSpacing(-0.02f);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nlp.topMargin = dp(18);
        center.addView(name, nlp);
        f.addView(center, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        TextView by = new TextView(this);
        by.setText("Hecho por Zeus28");
        by.setTextColor(0xFF9E9E9E);
        by.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        by.setLetterSpacing(0.12f);
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        blp.bottomMargin = dp(48);
        f.addView(by, blp);

        logo.setScaleX(0.7f);
        logo.setScaleY(0.7f);
        logo.setAlpha(0f);
        logo.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(450).start();
        name.setAlpha(0f);
        name.setTranslationY(dp(10));
        name.animate().alpha(1f).translationY(0).setStartDelay(150).setDuration(450).start();
        by.setAlpha(0f);
        by.animate().alpha(1f).setStartDelay(350).setDuration(500).start();
        return f;
    }

    private void hideSplash() {
        if (splashGone || splash == null) return;
        splashGone = true;
        splash.animate().alpha(0f).setDuration(350).withEndAction(() -> {
            root.removeView(splash);
            splash = null;
        }).start();
    }

    private View buildOfflineView() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setGravity(Gravity.CENTER);
        l.setBackgroundColor(0xFF0F0F0F);
        l.setClickable(true);
        ImageView ic = new ImageView(this);
        ic.setImageResource(R.drawable.ic_wifi_off);
        ic.setImageTintList(android.content.res.ColorStateList.valueOf(0xFF717171));
        l.addView(ic, new LinearLayout.LayoutParams(dp(72), dp(72)));
        TextView t = new TextView(this);
        t.setText("Sin conexión");
        t.setTextColor(0xFFF1F1F1);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(20);
        l.addView(t, tlp);
        TextView sub = new TextView(this);
        sub.setText("Revisa tu conexión a internet");
        sub.setTextColor(0xFFAAAAAA);
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(6);
        l.addView(sub, slp);
        TextView btn = new TextView(this);
        btn.setText("Reintentar");
        btn.setTextColor(0xFF0F0F0F);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        btn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        btn.setGravity(Gravity.CENTER);
        btn.setPadding(dp(24), dp(10), dp(24), dp(10));
        GradientDrawable b = new GradientDrawable();
        b.setColor(0xFFF1F1F1);
        b.setCornerRadius(dp(20));
        btn.setBackground(b);
        btn.setOnClickListener(v -> {
            offline.setVisibility(View.GONE);
            webView.reload();
        });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(24);
        l.addView(btn, blp);
        return l;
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
            hideSplash();
            swipe.setRefreshing(false);
        }

        @Override
        public void doUpdateVisitedHistory(WebView view, String url, boolean isReload) {
            super.doUpdateVisitedHistory(view, url, isReload);
            // Deslizar para recargar sólo en listas (no mientras se ve un video o en Shorts).
            swipe.setEnabled(url != null && !url.contains("/watch") && !url.contains("/shorts"));
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest request, android.webkit.WebResourceError error) {
            super.onReceivedError(view, request, error);
            if (request.isForMainFrame()) {
                offline.setVisibility(View.VISIBLE);
                hideSplash();
            }
        }
    }

    private class Chrome extends WebChromeClient {
        @Override
        public void onProgressChanged(WebView view, int p) {
            progress.setProgress(p);
            progress.setVisibility(p >= 100 ? View.GONE : View.VISIBLE);
        }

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
            swipe.setVisibility(View.GONE);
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
        swipe.setVisibility(View.VISIBLE);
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
