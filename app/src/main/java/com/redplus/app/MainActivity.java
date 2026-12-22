package com.redplus.app;

import android.Manifest;
import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.PictureInPictureParams;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Rational;
import android.util.TypedValue;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.view.animation.DecelerateInterpolator;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.core.splashscreen.SplashScreen;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;
import androidx.webkit.ProxyConfig;
import androidx.webkit.ProxyController;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import com.bumptech.glide.Glide;
import com.bumptech.glide.request.RequestOptions;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MainActivity extends Activity {

    static final String ACTION_SEARCH = "com.redplus.app.OPEN_SEARCH";
    private static final int REQ_NOTIF = 2;

    /** Referencia para que el servicio de notificación pueda controlar el reproductor. */
    static MainActivity instance;

    private static LocalProxy proxy;

    // Categorías (la primera es el inicio de YouTube).
    private static final String[][] ACCOUNT_CHIPS = {{"Historial", "@FEhistory"}, {"Suscripciones", "@FEsubscriptions"}};
    private String[][] chips;
    private boolean chipsSignedIn;
    private static final String[][] CHIPS = {
            {"Para ti", ""}, {"Música", "música"}, {"Mixes", "mix música"}, {"Gaming", "gaming"},
            {"Noticias", "noticias"}, {"En vivo", "en vivo ahora"}, {"Deportes", "deportes"},
            {"Comedia", "comedia"}, {"Podcasts", "podcast"}, {"Aprender", "aprender"}, {"Películas", "tráiler película"}
    };

    private enum Mode { NONE, FULL, MINI, FULLSCREEN }

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService net = Executors.newFixedThreadPool(3);
    private SharedPreferences prefs;
    private String injectJs;
    private boolean documentStartSupported;
    private boolean proxyReady;
    private Runnable pendingLoad;

    // Vistas
    private FrameLayout root;
    private View watchLayer, miniBar, searchLayer, splash;
    private TextView queryPill, feedEmpty, miniTitle, miniChannel;
    private ImageView btnBack, miniPlay, miniThumb;
    private ProgressBar miniProgress;
    private View brand, appbarSpace, chipsScroll;
    private LinearLayout chipsBox;
    private RecyclerView feed, watchList, suggestions;
    private SwipeRefreshLayout refresh;
    private ProgressBar feedLoading;
    private EditText searchInput;
    private PlayerView player;

    // Estado de la lista
    private VideoAdapter feedAdapter, watchAdapter;
    private SuggestAdapter suggestAdapter;
    private int chipIndex = 0;
    private String currentQuery;       // null = inicio
    private String feedEndpoint = "browse";
    private String feedContinuation;
    private int feedGen;
    private String lastFeedQuery;
    private boolean lastFeedHome;

    // Estado del reproductor
    private Mode mode = Mode.NONE;
    private Mode modeBeforePip = Mode.NONE;
    private String currentId = "";
    private YouTubeApi.Video currentVideo;
    private YouTubeApi.WatchInfo currentInfo;
    private boolean descExpanded;
    private volatile boolean playing;
    private long lastEndedAt;
    private ValueAnimator anim;

    private final Runnable suggestTask = this::loadSuggestions;

    // Dominios / rutas de publicidad y rastreo que se bloquean en el reproductor.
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

    // =====================================================================
    // Ciclo de vida
    // =====================================================================

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        SplashScreen.installSplashScreen(this);
        super.onCreate(savedInstanceState);
        instance = this;
        prefs = getSharedPreferences("redplus", MODE_PRIVATE);
        injectJs = readAsset("redplus.js");
        setContentView(R.layout.activity_main);
        bindViews();
        setupPlayer();
        setupFeed();
        setupSearch();
        setupWatch();
        addSplash();

        requestNotificationPermission();
        askBatteryOptimizationOnce();
        setupInAppDns();

        selectChip(0);
        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIntent(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        applySettings();
        if (chipsBox != null && chipsSignedIn != Account.signedIn()) onAccountChanged();
    }

    @Override
    protected void onStart() {
        super.onStart();
        appStopped = false;
        runJs("window.__redplusSetBg&&window.__redplusSetBg(false)");
        if (mode == Mode.MINI) {
            runJs("window.__redplusMiniFrames&&window.__redplusMiniFrames(true," + dp(MINI_W) + "," + dp(MINI_H) + ")");
        }
    }

    // IMPORTANTE: no se llama web.onPause()/pauseTimers(): así el audio sigue con la pantalla apagada.
    @Override
    protected void onPause() {
        super.onPause();
        CookieManager.getInstance().flush();
    }

    @Override
    protected void onStop() {
        super.onStop();
        appStopped = true;
        runJs("window.__redplusSetBg&&window.__redplusSetBg(true)");
    }

    @Override
    protected void onDestroy() {
        if (instance == this) instance = null;
        stopService(new Intent(this, PlaybackService.class));
        if (player != null) player.web.destroy();
        net.shutdownNow();
        frameExec.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (searchLayer.getVisibility() == View.VISIBLE) {
            closeSearch();
        } else if (mode == Mode.FULLSCREEN) {
            setMode(Mode.FULL, true);
        } else if (mode == Mode.FULL) {
            setMode(Mode.MINI, true);
        } else if (currentQuery != null) {
            selectChip(chipIndex);
        } else {
            moveTaskToBack(true);
        }
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration c) {
        super.onConfigurationChanged(c);
        // Girar el teléfono con un video abierto = pantalla completa, y al revés.
        if (c.orientation == Configuration.ORIENTATION_LANDSCAPE && mode == Mode.FULL) {
            setMode(Mode.FULLSCREEN, false);
        } else if (c.orientation == Configuration.ORIENTATION_PORTRAIT && mode == Mode.FULLSCREEN
                && getRequestedOrientation() != ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE) {
            setMode(Mode.FULL, false);
        } else {
            root.post(() -> layoutPlayer(false));
        }
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        boolean pip = "pip".equals(prefs.getString("bg_mode", "audio")) || mode == Mode.FULLSCREEN;
        if (pip && playing && mode != Mode.NONE) {
            try {
                modeBeforePip = mode;
                enterPictureInPictureMode(new PictureInPictureParams.Builder()
                        .setAspectRatio(new Rational(16, 9)).build());
            } catch (Exception ignored) {
            }
        }
    }

    @Override
    public void onPictureInPictureModeChanged(boolean inPip, Configuration newConfig) {
        super.onPictureInPictureModeChanged(inPip, newConfig);
        if (inPip) {
            player.setMode(true, false);
            root.post(() -> setRect(0, 0, root.getWidth(), root.getHeight()));
        } else {
            root.post(() -> setMode(modeBeforePip == Mode.NONE ? Mode.MINI : modeBeforePip, false));
        }
    }

    // =====================================================================
    // Vistas
    // =====================================================================

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private void bindViews() {
        root = findViewById(R.id.root);
        watchLayer = findViewById(R.id.watch_layer);
        miniBar = findViewById(R.id.mini_bar);
        searchLayer = findViewById(R.id.search_layer);
        queryPill = findViewById(R.id.query_pill);
        feedEmpty = findViewById(R.id.feed_empty);
        miniTitle = findViewById(R.id.mini_title);
        miniChannel = findViewById(R.id.mini_channel);
        miniPlay = findViewById(R.id.mini_play);
        miniThumb = findViewById(R.id.mini_thumb);
        miniProgress = findViewById(R.id.mini_progress);
        btnBack = findViewById(R.id.btn_back);
        brand = findViewById(R.id.brand);
        appbarSpace = findViewById(R.id.appbar_space);
        chipsScroll = findViewById(R.id.chips_scroll);
        chipsBox = findViewById(R.id.chips);
        feed = findViewById(R.id.feed);
        watchList = findViewById(R.id.watch_list);
        suggestions = findViewById(R.id.suggestions);
        refresh = findViewById(R.id.refresh);
        feedLoading = findViewById(R.id.feed_loading);
        searchInput = findViewById(R.id.search_input);

        findViewById(R.id.btn_search).setOnClickListener(v -> openSearch(currentQuery));
        findViewById(R.id.btn_settings).setOnClickListener(v -> startActivity(new Intent(this, SettingsActivity.class)));
        queryPill.setOnClickListener(v -> openSearch(currentQuery));
        btnBack.setOnClickListener(v -> selectChip(chipIndex));
        feedEmpty.setOnClickListener(v -> reloadFeed());

        miniBar.setOnClickListener(v -> setMode(Mode.FULL, true));
        miniPlay.setOnClickListener(v -> togglePlay());
        findViewById(R.id.mini_next).setOnClickListener(v -> playNext());
        findViewById(R.id.mini_close).setOnClickListener(v -> closePlayer());

        buildChips();
    }

    /** Categorías; con sesión iniciada se agregan Historial y Suscripciones. */
    private void buildChips() {
        chipsSignedIn = Account.signedIn();
        java.util.ArrayList<String[]> list = new java.util.ArrayList<>();
        list.add(CHIPS[0]);
        if (chipsSignedIn) Collections.addAll(list, ACCOUNT_CHIPS);
        for (int i = 1; i < CHIPS.length; i++) list.add(CHIPS[i]);
        chips = list.toArray(new String[0][]);
        chipsBox.removeAllViews();
        for (int i = 0; i < chips.length; i++) {
            final int idx = i;
            TextView chip = new TextView(this);
            chip.setText(chips[i][0]);
            chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            chip.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            chip.setTextColor(getColorStateList(R.color.chip_text));
            chip.setBackgroundResource(R.drawable.bg_chip);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(dp(12), 0, dp(12), 0);
            chip.setOnClickListener(v -> selectChip(idx));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32));
            lp.setMarginEnd(dp(8));
            chipsBox.addView(chip, lp);
        }
        if (chipIndex >= chips.length) chipIndex = 0;
        for (int i = 0; i < chipsBox.getChildCount(); i++) chipsBox.getChildAt(i).setSelected(i == chipIndex);
    }

    /** Se inició o cerró sesión: recarga categorías e inicio. */
    void onAccountChanged() {
        ui.post(() -> {
            Diag.log("cuenta: " + (Account.signedIn() ? "con sesión" : "sin sesión"));
            chipIndex = 0;
            buildChips();
            if (currentQuery == null) selectChip(0);
        });
    }

    /** Registro del reproductor (para el diagnóstico oculto de Ajustes). */
    void playerLog(final java.util.function.Consumer<String> cb) {
        ui.post(() -> {
            if (player == null) { cb.accept(""); return; }
            player.web.evaluateJavascript("(window.__redplusLogs||[]).join('\\n')", res -> {
                String out = "";
                try { out = new org.json.JSONArray("[" + res + "]").optString(0, ""); } catch (Exception ignored) { }
                cb.accept(out);
            });
        });
    }

    private void addSplash() {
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
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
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
        splash = f;
        f.setElevation(dp(30));
        root.addView(f, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        ui.postDelayed(this::hideSplash, 3500);
    }

    private void hideSplash() {
        if (splash == null) return;
        final View s = splash;
        splash = null;
        s.animate().alpha(0f).setDuration(300).withEndAction(() -> root.removeView(s)).start();
    }

    // =====================================================================
    // Inicio, categorías y resultados
    // =====================================================================

    private void setupFeed() {
        feedAdapter = new VideoAdapter(false, new VideoAdapter.Listener() {
            @Override public void onVideo(YouTubeApi.Video v) { openFromFeed(v); }
            @Override public void onLoadMore() { loadMoreFeed(); }
        });
        feed.setLayoutManager(new LinearLayoutManager(this));
        feed.setAdapter(feedAdapter);
        refresh.setColorSchemeColors(0xFFE50914);
        refresh.setProgressBackgroundColorSchemeColor(0xFF212121);
        refresh.setOnRefreshListener(this::reloadFeed);
    }

    private void selectChip(int idx) {
        chipIndex = idx;
        currentQuery = null;
        for (int i = 0; i < chipsBox.getChildCount(); i++) chipsBox.getChildAt(i).setSelected(i == idx);
        showSearchBar(false);
        String q = chips[idx][1];
        if (q.isEmpty()) loadFeed(null, true); else loadFeed(q, false);
    }

    private void showSearchBar(boolean results) {
        btnBack.setVisibility(results ? View.VISIBLE : View.GONE);
        brand.setVisibility(results ? View.GONE : View.VISIBLE);
        queryPill.setVisibility(results ? View.VISIBLE : View.GONE);
        appbarSpace.setVisibility(results ? View.GONE : View.VISIBLE);
        chipsScroll.setVisibility(results ? View.GONE : View.VISIBLE);
        if (results) queryPill.setText(currentQuery);
    }

    private void doSearch(String q) {
        q = q.trim();
        if (q.isEmpty()) return;
        addSearchHistory(q);
        currentQuery = q;
        showSearchBar(true);
        closeSearch();
        if (mode == Mode.FULL) setMode(Mode.MINI, true);
        loadFeed(q, false);
    }

    private List<String> getSearchHistory() {
        List<String> out = new ArrayList<>();
        try {
            org.json.JSONArray arr = new org.json.JSONArray(prefs.getString("search_history", "[]"));
            for (int i = 0; i < arr.length(); i++) {
                String s = arr.optString(i).trim();
                if (!s.isEmpty()) out.add(s);
            }
        } catch (Exception ignored) { }
        return out;
    }

    private void saveSearchHistory(List<String> list) {
        org.json.JSONArray arr = new org.json.JSONArray();
        for (int i = 0; i < list.size() && i < 15; i++) arr.put(list.get(i));
        prefs.edit().putString("search_history", arr.toString()).apply();
    }

    private void addSearchHistory(String q) {
        List<String> list = getSearchHistory();
        list.remove(q);
        list.add(0, q);
        saveSearchHistory(list);
    }

    private void removeSearchHistory(String q) {
        List<String> list = getSearchHistory();
        list.remove(q);
        saveSearchHistory(list);
        if (searchInput.getText().toString().trim().isEmpty()) {
            suggestAdapter.set(list, true);
        }
    }

    private void reloadFeed() {
        loadFeed(lastFeedQuery, lastFeedHome);
    }

    private void loadFeed(final String query, final boolean home) {
        lastFeedQuery = query;
        lastFeedHome = home;
        final int gen = ++feedGen;
        feedEmpty.setVisibility(View.GONE);
        if (!refresh.isRefreshing()) {
            feedAdapter.clear();
            feedLoading.setVisibility(View.VISIBLE);
        }
        feed.scrollToPosition(0);
        net.execute(() -> {
            YouTubeApi.Page page = null;
            String endpoint = "search";
            Exception err = null;
            try {
                if (home) {
                    page = YouTubeApi.home();
                    endpoint = "browse";
                    if (page.videos.size() < 4) {      // inicio vacío (sin cuenta): tendencias
                        page = YouTubeApi.search(Locale.getDefault().getLanguage().equals("en") ? "trending" : "tendencias");
                        endpoint = "search";
                    }
                } else if (query.startsWith("@")) {
                    page = YouTubeApi.browse(query.substring(1));
                    endpoint = "browse";
                } else {
                    page = YouTubeApi.search(query);
                }
            } catch (Exception e) {
                err = e;
            }
            final YouTubeApi.Page p = page;
            final String ep = endpoint;
            final boolean failed = err != null || p == null || p.videos.isEmpty();
            ui.post(() -> {
                if (gen != feedGen) return;
                feedLoading.setVisibility(View.GONE);
                refresh.setRefreshing(false);
                hideSplash();
                if (failed) {
                    boolean account = query != null && query.startsWith("@");
                    feedEmpty.setText(account && !Account.signedIn()
                            ? "Inicia sesión en Ajustes › Cuenta para ver esto"
                            : account && p != null && p.videos.isEmpty()
                            ? ("@FEhistory".equals(query) ? "Tu historial está vacío" : "Sin videos nuevos")
                            : p != null && p.videos.isEmpty() && query != null
                            ? "Sin resultados" : "No se pudo cargar\nToca para reintentar");
                    feedEmpty.setVisibility(View.VISIBLE);
                    return;
                }
                feedEndpoint = ep;
                feedContinuation = p.continuation;
                feedAdapter.set(p.videos, p.continuation != null);
            });
        });
    }

    private void loadMoreFeed() {
        final String token = feedContinuation;
        final String ep = feedEndpoint;
        final int gen = feedGen;
        if (token == null) { feedAdapter.loadMoreFailed(); return; }
        net.execute(() -> {
            YouTubeApi.Page p;
            try {
                p = YouTubeApi.more(ep, token);
            } catch (Exception e) {
                p = null;
            }
            final YouTubeApi.Page page = p;
            ui.post(() -> {
                if (gen != feedGen) return;
                if (page == null || page.videos.isEmpty()) { feedAdapter.loadMoreFailed(); return; }
                feedContinuation = page.continuation;
                feedAdapter.add(page.videos, page.continuation != null);
            });
        });
    }

    // =====================================================================
    // Buscador
    // =====================================================================

    private void setupSearch() {
        suggestAdapter = new SuggestAdapter();
        suggestions.setLayoutManager(new LinearLayoutManager(this));
        suggestions.setAdapter(suggestAdapter);
        findViewById(R.id.search_back).setOnClickListener(v -> closeSearch());
        View clear = findViewById(R.id.search_clear);
        clear.setOnClickListener(v -> searchInput.setText(""));
        searchInput.setOnEditorActionListener((v, actionId, e) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                doSearch(searchInput.getText().toString());
                return true;
            }
            return false;
        });
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                clear.setVisibility(s.length() > 0 ? View.VISIBLE : View.GONE);
                ui.removeCallbacks(suggestTask);
                if (s.toString().trim().isEmpty()) {
                    suggestAdapter.set(getSearchHistory(), true);
                } else {
                    ui.postDelayed(suggestTask, 180);
                }
            }
        });
    }

    private void openSearch(String text) {
        if (mode == Mode.FULL || mode == Mode.FULLSCREEN) setMode(Mode.MINI, true);
        searchLayer.setVisibility(View.VISIBLE);
        searchLayer.setElevation(dp(20));
        searchLayer.bringToFront();
        searchLayer.setAlpha(0f);
        searchLayer.animate().alpha(1f).setDuration(150).start();
        searchInput.setText(text == null ? "" : text);
        searchInput.setSelection(searchInput.getText().length());
        if (text == null || text.trim().isEmpty()) {
            suggestAdapter.set(getSearchHistory(), true);
        }
        searchInput.requestFocus();
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        searchInput.postDelayed(() -> imm.showSoftInput(searchInput, InputMethodManager.SHOW_IMPLICIT), 120);
    }

    private void closeSearch() {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        imm.hideSoftInputFromWindow(searchInput.getWindowToken(), 0);
        searchLayer.setVisibility(View.GONE);
    }

    private void loadSuggestions() {
        final String q = searchInput.getText().toString().trim();
        if (q.isEmpty()) { suggestAdapter.set(getSearchHistory(), true); return; }
        net.execute(() -> {
            List<String> list;
            try {
                list = YouTubeApi.suggestions(q);
            } catch (Exception e) {
                list = Collections.emptyList();
            }
            final List<String> l = list;
            ui.post(() -> {
                if (q.equals(searchInput.getText().toString().trim())) suggestAdapter.set(l, false);
            });
        });
    }

    private class SuggestAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        private final List<String> items = new ArrayList<>();
        private boolean isHistory;

        void set(List<String> l, boolean historyMode) {
            isHistory = historyMode;
            items.clear();
            items.addAll(l);
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup p, int t) {
            return new RecyclerView.ViewHolder(LayoutInflater.from(p.getContext())
                    .inflate(R.layout.item_suggestion, p, false)) {};
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder h, int pos) {
            String s = items.get(pos);
            ((TextView) h.itemView.findViewById(R.id.s_text)).setText(s);
            h.itemView.setOnClickListener(v -> doSearch(s));
            h.itemView.setOnLongClickListener(v -> {
                if (!isHistory) return false;
                removeSearchHistory(s);
                Toast.makeText(MainActivity.this, "Eliminado del historial", Toast.LENGTH_SHORT).show();
                return true;
            });
            h.itemView.findViewById(R.id.s_fill).setOnClickListener(v -> {
                searchInput.setText(s + " ");
                searchInput.setSelection(searchInput.getText().length());
            });
        }

        @Override
        public int getItemCount() { return items.size(); }
    }

    // =====================================================================
    // Pantalla del video y cola de reproducción ordenada
    // =====================================================================

    private void setupWatch() {
        watchAdapter = new VideoAdapter(true, new VideoAdapter.Listener() {
            @Override public void onVideo(YouTubeApi.Video v) { openFromWatch(v); }
            @Override public void onLoadMore() { loadMoreWatch(); }
        });
        watchAdapter.setHeader(new VideoAdapter.HeaderBinder() {
            @Override
            public View create(ViewGroup parent) {
                return LayoutInflater.from(parent.getContext()).inflate(R.layout.item_watch_header, parent, false);
            }

            @Override
            public void bind(View v) { bindHeader(v); }
        });
        watchList.setLayoutManager(new LinearLayoutManager(this));
        watchList.setAdapter(watchAdapter);
    }

    void onSleepTimerChanged() {
        ui.post(() -> {
            if (watchAdapter != null) watchAdapter.refreshHeader();
        });
    }

    private void bindHeader(View v) {
        YouTubeApi.WatchInfo w = currentInfo;
        YouTubeApi.Video c = currentVideo;
        String title = w != null && !w.title.isEmpty() ? w.title : (c != null ? c.title : "");
        final String channel = w != null && !w.channel.isEmpty() ? w.channel : (c != null ? c.channel : "");
        StringBuilder meta = new StringBuilder();
        String views = w != null && !w.views.isEmpty() ? w.views : (c != null ? c.views : "");
        String date = w != null && !w.date.isEmpty() ? w.date : (c != null ? c.published : "");
        meta.append(views);
        if (!date.isEmpty()) meta.append(meta.length() > 0 ? " · " : "").append(date);
        if (w != null && !w.description.isEmpty() && !descExpanded) meta.append("   ...más");
        ((TextView) v.findViewById(R.id.w_title)).setText(title);
        ((TextView) v.findViewById(R.id.w_meta)).setText(meta);
        TextView desc = v.findViewById(R.id.w_desc);
        desc.setText(w != null ? w.description : "");
        desc.setVisibility(descExpanded && w != null && !w.description.isEmpty() ? View.VISIBLE : View.GONE);
        v.findViewById(R.id.title_box).setOnClickListener(x -> {
            descExpanded = !descExpanded;
            watchAdapter.refreshHeader();
        });
        ((TextView) v.findViewById(R.id.w_channel)).setText(channel);
        ((TextView) v.findViewById(R.id.w_subs)).setText(w != null ? w.subscribers : "");
        ImageView av = v.findViewById(R.id.w_avatar);
        String avatar = w != null && !w.avatar.isEmpty() ? w.avatar : (c != null ? c.avatar : "");
        if (!avatar.isEmpty()) Glide.with(av).load(avatar).apply(RequestOptions.circleCropTransform()).into(av);
        else av.setImageDrawable(null);
        v.findViewById(R.id.channel_box).setOnClickListener(x -> { if (!channel.isEmpty()) doSearch(channel); });
        v.findViewById(R.id.btn_share).setOnClickListener(x -> shareVideo());

        TextView loop = v.findViewById(R.id.btn_loop);
        boolean on = prefs.getBoolean("loop", false);
        loop.setTextColor(on ? 0xFFE50914 : 0xFFF1F1F1);
        loop.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(on ? 0xFFE50914 : 0xFFF1F1F1));
        loop.setOnClickListener(x -> {
            prefs.edit().putBoolean("loop", !prefs.getBoolean("loop", false)).apply();
            applySettings();
            watchAdapter.refreshHeader();
        });

        TextView timer = v.findViewById(R.id.btn_timer);
        long leftMin = PlaybackService.sleepAt > 0
                ? Math.max(0, (PlaybackService.sleepAt - SystemClock.elapsedRealtime() + 59_999) / 60_000) : 0;
        boolean timerOn = leftMin > 0;
        timer.setText(timerOn ? leftMin + " min" : "Temporizador");
        timer.setTextColor(timerOn ? 0xFFE50914 : 0xFFF1F1F1);
        timer.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(timerOn ? 0xFFE50914 : 0xFFF1F1F1));
        timer.setOnClickListener(x -> chooseTimer());

        TextView speed = v.findViewById(R.id.btn_speed);
        float sp = prefs.getFloat("speed", 1f);
        boolean spCustom = sp != 1f;
        speed.setText(SettingsActivity.fmtSpeed(sp));
        speed.setTextColor(spCustom ? 0xFFE50914 : 0xFFF1F1F1);
        speed.setCompoundDrawableTintList(android.content.res.ColorStateList.valueOf(spCustom ? 0xFFE50914 : 0xFFF1F1F1));
        speed.setOnClickListener(x -> chooseSpeed());

        TextView qLabel = v.findViewById(R.id.w_queue_label);
        int remaining = queueIndex >= 0 ? Math.max(0, queue.size() - 1 - queueIndex) : 0;
        qLabel.setText(remaining > 0 ? "A continuación · " + remaining + " en cola" : "A continuación");
    }

    private void chooseTimer() {
        final int[] mins = {0, 10, 15, 30, 45, 60, 90, 120};
        String[] labels = new String[mins.length];
        for (int i = 0; i < mins.length; i++) labels[i] = mins[i] == 0 ? "Desactivar" : mins[i] + " minutos";
        new MaterialAlertDialogBuilder(new ContextThemeWrapper(this, R.style.Theme_RedPlus_Settings))
                .setTitle("Pausar la reproducción después de")
                .setItems(labels, (d, i) -> {
                    PlaybackService.setSleepTimer(this, mins[i]);
                    Toast.makeText(this, mins[i] == 0 ? "Temporizador desactivado"
                            : "Se pausará en " + mins[i] + " min", Toast.LENGTH_SHORT).show();
                })
                .show();
    }

    private void chooseSpeed() {
        float cur = prefs.getFloat("speed", 1f);
        String[] labels = new String[SettingsActivity.SPEEDS.length];
        int checked = 2;
        for (int i = 0; i < SettingsActivity.SPEEDS.length; i++) {
            labels[i] = SettingsActivity.fmtSpeed(SettingsActivity.SPEEDS[i])
                    + (SettingsActivity.SPEEDS[i] == 1f ? "  (normal)" : "");
            if (SettingsActivity.SPEEDS[i] == cur) checked = i;
        }
        new MaterialAlertDialogBuilder(new ContextThemeWrapper(this, R.style.Theme_RedPlus_Settings))
                .setTitle("Velocidad")
                .setSingleChoiceItems(labels, checked, (d, i) -> {
                    float chosen = SettingsActivity.SPEEDS[i];
                    prefs.edit().putFloat("speed", chosen).apply();
                    applySettings();
                    setSpeed(chosen);
                    if (player != null) player.setSpeedLabel(SettingsActivity.fmtSpeed(chosen));
                    if (watchAdapter != null) watchAdapter.refreshHeader();
                    d.dismiss();
                })
                .show();
    }

    private static String qualityLabel(String q) {
        if (q == null || q.isEmpty() || "auto".equals(q) || "default".equals(q)) return "Auto";
        switch (q) {
            case "highres": return "4K+";
            case "hd2160": return "2160p";
            case "hd1440": return "1440p";
            case "hd1080": return "1080p";
            case "hd720": return "720p";
            case "large": return "480p";
            case "medium": return "360p";
            case "small": return "240p";
            case "tiny": return "144p";
            default: return q;
        }
    }

    private void chooseQuality() {
        if (player == null) return;
        player.web.evaluateJavascript("window.__redplusQualities?window.__redplusQualities():''", res -> {
            List<String> codes = new ArrayList<>();
            codes.add("auto");
            String active = prefs.getString("quality", "auto");
            try {
                String raw = new org.json.JSONArray("[" + res + "]").optString(0, "");
                if (!raw.isEmpty()) {
                    org.json.JSONObject obj = new org.json.JSONObject(raw);
                    org.json.JSONArray levels = obj.optJSONArray("levels");
                    if (levels != null) {
                        for (int i = 0; i < levels.length(); i++) {
                            String lv = levels.optString(i);
                            if (!lv.isEmpty() && !"auto".equals(lv) && !"default".equals(lv) && !codes.contains(lv)) {
                                codes.add(lv);
                            }
                        }
                    }
                }
            } catch (Exception ignored) { }
            if (codes.size() == 1) {
                Collections.addAll(codes, "hd1080", "hd720", "large", "medium", "small", "tiny");
            }
            String[] labels = new String[codes.size()];
            int checked = 0;
            for (int i = 0; i < codes.size(); i++) {
                String c = codes.get(i);
                labels[i] = "auto".equals(c) ? "Automática" : qualityLabel(c);
                if (c.equals(active)) checked = i;
            }
            new MaterialAlertDialogBuilder(new ContextThemeWrapper(this, R.style.Theme_RedPlus_Settings))
                    .setTitle("Calidad del video")
                    .setSingleChoiceItems(labels, checked, (d, i) -> {
                        String chosen = codes.get(i);
                        prefs.edit().putString("quality", chosen).apply();
                        applySettings();
                        runJs("window.__redplusSetQuality&&window.__redplusSetQuality('" + chosen + "')");
                        player.setQualityLabel(qualityLabel(chosen));
                        d.dismiss();
                    })
                    .show();
        });
    }

    private void shareVideo() {
        if (currentId.isEmpty()) return;
        String title = currentInfo != null && !currentInfo.title.isEmpty() ? currentInfo.title
                : (currentVideo != null ? currentVideo.title : "");
        Intent i = new Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, (title.isEmpty() ? "" : title + "\n") + "https://youtu.be/" + currentId);
        startActivity(Intent.createChooser(i, "Compartir"));
    }

    // Cola secuencial ordenada: al cambiar de canción siempre sigue exactamente la siguiente.
    private final List<YouTubeApi.Video> queue = new ArrayList<>();
    private int queueIndex = -1;
    private String watchContinuation;
    private volatile boolean appStopped;
    private long lastSkipAt;

    /** Abre un video desde el inicio/búsqueda conservando toda la lista en orden como cola. */
    private void openFromFeed(YouTubeApi.Video v) {
        if (v == null || v.id == null || v.id.isEmpty()) return;
        queue.clear();
        int idx = -1;
        for (YouTubeApi.Video item : feedAdapter.items()) {
            if (item == null || item.id == null || item.id.isEmpty()) continue;
            if (idx < 0 && item.id.equals(v.id)) idx = queue.size();
            queue.add(item);
        }
        if (idx < 0) {
            queue.add(0, v);
            idx = 0;
        }
        playAtQueueIndex(idx, 0, false);
    }

    /** Abre un video desde la lista "A continuación" conservando el orden de la cola. */
    private void openFromWatch(YouTubeApi.Video v) {
        if (v == null || v.id == null || v.id.isEmpty()) return;
        for (int i = queueIndex + 1; i < queue.size(); i++) {
            if (v.id.equals(queue.get(i).id)) {
                playAtQueueIndex(i, 0, false);
                return;
            }
        }
        // Video fuera de los pendientes: se inserta justo después del actual junto con los que le siguen.
        int cut = Math.max(0, Math.min(queueIndex + 1, queue.size()));
        while (queue.size() > cut) queue.remove(queue.size() - 1);
        List<YouTubeApi.Video> displayed = new ArrayList<>(watchAdapter.items());
        int pos = -1;
        for (int i = 0; i < displayed.size(); i++) {
            if (displayed.get(i) != null && v.id.equals(displayed.get(i).id)) { pos = i; break; }
        }
        if (pos >= 0) {
            for (int i = pos; i < displayed.size(); i++) {
                YouTubeApi.Video item = displayed.get(i);
                if (item != null && item.id != null && !item.id.isEmpty()) queue.add(item);
            }
        } else {
            queue.add(v);
        }
        playAtQueueIndex(cut, 0, false);
    }

    private void openVideoId(String id, int startSec) {
        YouTubeApi.Video v = new YouTubeApi.Video();
        v.id = id;
        queue.clear();
        queue.add(v);
        playAtQueueIndex(0, startSec, false);
    }

    /** Reproduce exactamente el elemento en la posición `idx` de la cola ordenada. */
    private void playAtQueueIndex(int idx, int startSec, boolean keepMode) {
        if (idx < 0 || idx >= queue.size()) return;
        queueIndex = idx;
        YouTubeApi.Video v = queue.get(idx);
        currentVideo = v;
        currentInfo = null;
        watchContinuation = null;
        descExpanded = false;
        miniTitle.setText(v.title);
        miniChannel.setText(v.channel);
        miniThumbId = "";
        if (miniProgress != null) miniProgress.setProgress(0);
        loadPlayer(v.id, startSec);
        refreshWatchQueue();
        loadWatchInfo(v.id);
        watchList.scrollToPosition(0);
        if (!keepMode || mode == Mode.NONE) setMode(Mode.FULL, true);
    }

    /** Agrega videos nuevos al final de la cola respetando su orden exacto y sin duplicar. */
    private int appendToQueue(List<YouTubeApi.Video> list, boolean skipLive) {
        if (list == null || list.isEmpty()) return 0;
        java.util.HashSet<String> existing = new java.util.HashSet<>();
        for (YouTubeApi.Video q : queue) if (q != null && q.id != null) existing.add(q.id);
        int added = 0;
        for (YouTubeApi.Video v : list) {
            if (v == null || v.id == null || v.id.isEmpty()) continue;
            if (skipLive && v.live) continue;
            if (existing.add(v.id)) {
                queue.add(v);
                added++;
            }
        }
        return added;
    }

    /** Muestra en "A continuación" exactamente las canciones que siguen en la cola. */
    private void refreshWatchQueue() {
        List<YouTubeApi.Video> upcoming = new ArrayList<>();
        if (queueIndex >= 0 && queueIndex + 1 < queue.size()) {
            upcoming.addAll(queue.subList(queueIndex + 1, queue.size()));
        }
        boolean hasMore = watchContinuation != null || (currentInfo == null && upcoming.isEmpty());
        watchAdapter.set(upcoming, hasMore);
        if (player != null) {
            player.setNavState(queueIndex > 0, queueIndex >= 0 && queueIndex + 1 < queue.size());
        }
    }

    /** Siguiente canción/video: avanza estrictamente al siguiente elemento de la cola (nunca al azar). */
    void playNext() {
        ui.post(() -> {
            if (currentId.isEmpty()) return;
            long now = SystemClock.uptimeMillis();
            if (now - lastSkipAt < 600) return;   // doble toque accidental
            lastSkipAt = now;
            if (queueIndex >= 0 && queueIndex + 1 < queue.size()) {
                Diag.log("siguiente en cola (" + (queueIndex + 2) + "/" + queue.size() + "): " + queue.get(queueIndex + 1).id);
                playAtQueueIndex(queueIndex + 1, 0, true);
                return;
            }
            // Se acabó la cola actual: agregamos los relacionados en orden y avanzamos al primero.
            if (currentInfo != null && appendToQueue(currentInfo.related.videos, true) > 0 && queueIndex + 1 < queue.size()) {
                Diag.log("siguiente (relacionados en orden): " + queue.get(queueIndex + 1).id);
                playAtQueueIndex(queueIndex + 1, 0, true);
                return;
            }
            final String id = currentId;
            Diag.log("siguiente: cargando más canciones para la cola");
            net.execute(() -> {
                YouTubeApi.WatchInfo w;
                try { w = YouTubeApi.watch(id); } catch (Exception e) { w = null; }
                final YouTubeApi.WatchInfo info = w;
                ui.post(() -> {
                    if (info == null || !id.equals(currentId)) return;
                    currentInfo = info;
                    watchContinuation = info.related.continuation;
                    if (appendToQueue(info.related.videos, true) > 0 && queueIndex + 1 < queue.size()) {
                        playAtQueueIndex(queueIndex + 1, 0, true);
                    }
                });
            });
        });
    }

    /** Anterior: si ya avanzó más de 5 s, vuelve al inicio; si no, a la canción anterior de la cola. */
    void playPrevious() {
        ui.post(() -> {
            if (currentId.isEmpty()) return;
            if (player.position() > 5000 || queueIndex <= 0) { seekTo(0); return; }
            Diag.log("anterior en cola (" + queueIndex + "/" + queue.size() + "): " + queue.get(queueIndex - 1).id);
            playAtQueueIndex(queueIndex - 1, 0, true);
        });
    }

    private void loadWatchInfo(final String id) {
        net.execute(() -> {
            YouTubeApi.WatchInfo w;
            try {
                w = YouTubeApi.watch(id);
            } catch (Exception e) {
                w = null;
            }
            final YouTubeApi.WatchInfo info = w;
            ui.post(() -> {
                if (!id.equals(currentId)) return;
                if (info == null) {
                    watchAdapter.loadMoreFailed();
                    return;
                }
                currentInfo = info;
                watchContinuation = info.related.continuation;
                if (!info.title.isEmpty()) {
                    miniTitle.setText(info.title);
                    if (currentVideo != null && currentVideo.title.isEmpty()) currentVideo.title = info.title;
                }
                if (!info.channel.isEmpty()) {
                    miniChannel.setText(info.channel);
                    if (currentVideo != null && currentVideo.channel.isEmpty()) currentVideo.channel = info.channel;
                }
                // Si quedan pocas canciones en la cola, rellenamos el final con relacionados en orden
                // sin alterar las canciones que ya estaban en cola.
                int remaining = queueIndex >= 0 ? queue.size() - 1 - queueIndex : 0;
                if (remaining < 3) {
                    appendToQueue(info.related.videos, true);
                }
                refreshWatchQueue();
            });
        });
    }

    private void loadMoreWatch() {
        final String token = watchContinuation;
        final String id = currentId;
        if (token == null) { watchAdapter.loadMoreFailed(); return; }
        net.execute(() -> {
            YouTubeApi.Page p;
            try {
                p = YouTubeApi.more("next", token);
            } catch (Exception e) {
                p = null;
            }
            final YouTubeApi.Page page = p;
            ui.post(() -> {
                if (!id.equals(currentId)) return;
                if (page == null || page.videos.isEmpty()) { watchAdapter.loadMoreFailed(); return; }
                watchContinuation = page.continuation;
                int before = queue.size();
                int added = appendToQueue(page.videos, true);
                if (added > 0) {
                    watchAdapter.add(new ArrayList<>(queue.subList(before, queue.size())), watchContinuation != null);
                    watchAdapter.refreshHeader();
                    if (player != null) player.setNavState(queueIndex > 0, queueIndex + 1 < queue.size());
                } else {
                    watchAdapter.loadMoreFailed();
                }
            });
        });
    }

    // =====================================================================
    // Reproductor: posiciones (completo / mini / pantalla completa)
    // =====================================================================

    @SuppressLint("SetJavaScriptEnabled")
    private void setupPlayer() {
        player = new PlayerView(this);
        player.setVisibility(View.GONE);
        player.setElevation(dp(10));
        player.setSpeedLabel(SettingsActivity.fmtSpeed(prefs.getFloat("speed", 1f)));
        player.setQualityLabel(qualityLabel(prefs.getString("quality", "auto")));
        root.addView(player, new FrameLayout.LayoutParams(dp(10), dp(10), Gravity.TOP | Gravity.START));

        configureWeb(player.web);

        player.setListener(new PlayerView.Listener() {
            @Override public void onMinimize() { setMode(Mode.MINI, true); }
            @Override public void onExpand() { setMode(Mode.FULL, true); }
            @Override public void onFullscreen() { setMode(mode == Mode.FULLSCREEN ? Mode.FULL : Mode.FULLSCREEN, true); }
            @Override public void onTogglePlay() { togglePlay(); }
            @Override public void onSeek(double sec) { seekTo(sec); }
            @Override public void onSeekBy(int sec) { seek(sec); }
            @Override public void onPrevious() { playPrevious(); }
            @Override public void onNext() { playNext(); }
            @Override public void onSpeed() { chooseSpeed(); }
            @Override public void onQuality() { chooseQuality(); }
            @Override public void onRetry() {
                if (currentId.isEmpty()) return;
                player.hideError();
                loadPlayer(currentId, (int) (player.position() / 1000));
            }
        });
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void configureWeb(WebView w) {
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setUserAgentString(s.getUserAgentString().replace("; wv", ""));
        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(w, true);
        LoginActivity.hideRequestedWith(s);
        w.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false);
        w.addJavascriptInterface(new Bridge(), "RedPlusBridge");
        documentStartSupported = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT);
        if (documentStartSupported) {
            WebViewCompat.addDocumentStartJavaScript(w, "window.__redplusCfg=" + cfgJson() + ";" + injectJs,
                    Collections.singleton("*"));
        }
        w.setWebViewClient(new PlayerClient());
        w.setWebChromeClient(new WebChromeClient());
    }

    /** El proceso interno del reproductor se cayó: se crea uno nuevo y el video sigue. */
    private final java.util.ArrayDeque<Long> crashes = new java.util.ArrayDeque<>();
    private void recoverPlayer() {
        long now = SystemClock.uptimeMillis();
        while (!crashes.isEmpty() && now - crashes.peekFirst() > 120_000) crashes.pollFirst();
        crashes.addLast(now);
        Diag.log("reproductor caído (#" + crashes.size() + " en 2 min) id=" + currentId);
        if (crashes.size() > 3) {
            // Se cae una y otra vez: no se reintenta en bucle; se crea limpio y queda en pausa.
            configureWeb(player.recreateWeb());
            root.post(() -> layoutPlayer(false));
            Toast.makeText(this, "El video tuvo un problema. Tócalo para reintentar.", Toast.LENGTH_LONG).show();
            player.reset();
            return;
        }
        final String id = currentId;
        final int pos = (int) (player.position() / 1000);
        configureWeb(player.recreateWeb());
        if (!id.isEmpty() && mode != Mode.NONE) loadPlayer(id, pos);
        root.post(() -> layoutPlayer(false));
    }

    /** Quitar los anuncios del reproductor (si YouTube lo rechaza, se apaga para esta sesión). */
    private volatile boolean pruneAds = true;
    private volatile boolean loadOk;
    private boolean retriedLoad;
    private int loadGen;

    private void handlePlayability(String status, String reason) {
        Diag.log("YouTube: " + status + (reason.isEmpty() ? "" : " - " + reason));
        if ("OK".equals(status) || currentId.isEmpty()) return;
        if ("LIVE_STREAM_OFFLINE".equals(status)) { player.showError(reason.isEmpty() ? "Esta transmisión no ha empezado" : reason); return; }
        if ("LOGIN_REQUIRED".equals(status)) {
            retryOrFail("YouTube pidió iniciar sesión para este video (Ajustes › Cuenta).");
            return;
        }
        retryOrFail(reason);
    }

    /** Primero reintenta sin quitar anuncios; si tampoco, muestra el motivo. */
    private void retryOrFail(String reason) {
        if (!retriedLoad) {
            retriedLoad = true;
            if (pruneAds) {
                pruneAds = false;
                Diag.log("reintento sin quitar anuncios del reproductor");
            } else {
                Diag.log("reintento");
            }
            loadPlayerInternal(currentId, (int) (player.position() / 1000));
            return;
        }
        player.showError(reason == null || reason.isEmpty()
                ? "YouTube no cargó el video." : "YouTube: " + reason);
    }

    private void loadPlayer(final String id, final int startSec) {
        retriedLoad = false;
        if (!pageReady || player == null) { loadPlayerInternal(id, startSec); return; }
        // Rápido: cambiar el video dentro del reproductor que ya está abierto.
        currentId = id;
        player.reset();
        if (mode == Mode.MINI) updateMiniThumb();
        final int gen = ++loadGen;
        player.web.evaluateJavascript("window.__redplusLoad?window.__redplusLoad('" + id + "'," + startSec + "):false", r -> {
            if (gen != loadGen) return;
            if ("true".equals(r)) {
                Diag.log("cambio rápido a " + id);
                loadOk = false;
                ui.postDelayed(() -> {
                    if (gen != loadGen || loadOk || mode == Mode.NONE || !id.equals(currentId)) return;
                    Diag.log("cambio rápido sin respuesta: recargo");
                    loadPlayerInternal(id, startSec);
                }, 8000);
            } else {
                loadPlayerInternal(id, startSec);
            }
        });
    }

    private volatile boolean pageReady;

    private void loadPlayerInternal(final String id, final int startSec) {
        pageReady = false;
        Diag.log("cargar " + id + " t=" + startSec + (pruneAds ? "" : " (sin quitar anuncios)"));
        loadOk = false;
        final int gen = ++loadGen;
        ui.postDelayed(() -> {
            if (gen != loadGen || loadOk || mode == Mode.NONE || !id.equals(currentId)) return;
            Diag.log("no arrancó en 20 s");
            retryOrFail("");
        }, 20_000);
        currentId = id;
        player.reset();
        final String url = "https://m.youtube.com/watch?v=" + id + (startSec > 0 ? "&t=" + startSec + "s" : "");
        Runnable r = () -> player.web.loadUrl(url);
        if (proxyReady) r.run(); else pendingLoad = r;
    }

    private void closePlayer() {
        pause();
        currentId = "";
        stopService(new Intent(this, PlaybackService.class));   // sin video: sin notificación
        player.web.loadUrl("about:blank");
        setMode(Mode.NONE, true);
    }

    private void setMode(Mode m, boolean animate) {
        Mode prev = mode;
        mode = m;
        if (prev != m) Diag.log("modo " + prev + " -> " + m);
        if (m == Mode.MINI && prev != Mode.MINI) miniEnteredAt = SystemClock.uptimeMillis();
        player.setMode(m == Mode.MINI, m == Mode.FULLSCREEN);

        // Orientación y barras del sistema
        if (m == Mode.FULLSCREEN) {
            if (getResources().getConfiguration().orientation != Configuration.ORIENTATION_LANDSCAPE) {
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
            }
            setSystemBars(false);
        } else {
            if (prev == Mode.FULLSCREEN) setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
            setSystemBars(true);
        }

        // Capas
        boolean watch = m == Mode.FULL || m == Mode.FULLSCREEN;
        if (watch && watchLayer.getVisibility() != View.VISIBLE) {
            watchLayer.setVisibility(View.VISIBLE);
            watchLayer.setTranslationY(animate ? root.getHeight() * 0.3f : 0);
            watchLayer.setAlpha(animate ? 0f : 1f);
            watchLayer.animate().translationY(0).alpha(1f).setDuration(animate ? 250 : 0)
                    .setInterpolator(new DecelerateInterpolator()).start();
        } else if (!watch && watchLayer.getVisibility() == View.VISIBLE) {
            watchLayer.animate().translationY(root.getHeight() * 0.3f).alpha(0f).setDuration(animate ? 200 : 0)
                    .withEndAction(() -> {
                        if (mode != Mode.FULL && mode != Mode.FULLSCREEN) watchLayer.setVisibility(View.GONE);
                    }).start();
        }
        miniBar.setVisibility(m == Mode.MINI ? View.VISIBLE : View.GONE);
        if (m == Mode.MINI) updateMiniThumb();
        feed.setPadding(0, 0, 0, m == Mode.MINI ? dp(64) : 0);
        if (m == Mode.NONE) {
            player.setVisibility(View.GONE);
        } else {
            player.setVisibility(View.VISIBLE);
            player.bringToFront();
            if (splash != null) splash.bringToFront();
        }
        root.post(() -> layoutPlayer(animate && prev != Mode.NONE && m != Mode.NONE));
    }

    private static final int MINI_W = 114, MINI_H = 64;
    /** Miniatura con video en movimiento; si en este teléfono se traba, se pasa a la de imagen. */
    private boolean miniLive = false;   // la ventana recortada se traba: se usa la copia de cuadros
    private long miniEnteredAt, miniLastMoveAt, miniLastPos = -1, userPauseAt;

    private void checkMiniLive(long posMs, boolean isPlaying) {
        if (mode != Mode.MINI || !miniLive) { miniLastPos = -1; return; }
        long now = SystemClock.uptimeMillis();
        if (!isPlaying || posMs != miniLastPos) { miniLastPos = posMs; miniLastMoveAt = now; return; }
        if (now - miniLastMoveAt > 3500) miniLiveFailed("trabado");
    }

    private void miniLiveFailed(String why) {
        if (!miniLive) return;
        miniLive = false;
        int fails = prefs.getInt("mini_live_fails", 0) + 1;
        prefs.edit().putInt("mini_live_fails", fails).apply();
        Diag.log("mini en vivo falló (" + why + ", #" + fails + "): uso miniatura con imagen");
        layoutPlayer(false);
        runJs("window.__redplusKick&&window.__redplusKick()");
    }

    private String miniThumbId = "";
    private volatile boolean frameBusy;
    private final ExecutorService frameExec = Executors.newSingleThreadExecutor();
    private void updateMiniThumb() {
        if (miniThumb == null || currentId.isEmpty() || currentId.equals(miniThumbId)) return;
        miniThumbId = currentId;
        try {
            Glide.with(this).load("https://i.ytimg.com/vi/" + currentId + "/mqdefault.jpg").into(miniThumb);
        } catch (Exception ignored) { }
    }

    private void layoutPlayer(boolean animate) {
        int W = root.getWidth(), H = root.getHeight();
        if (W == 0 || mode == Mode.NONE) return;
        int x = 0, y = 0, w = W, h = W * 9 / 16;
        // MINI: igual que YouTube, el reproductor NO se achica ni se recrea. Se queda exactamente
        // igual que en pantalla completa, solo pasa detrás de la lista (así nunca se para);
        // la barra mini muestra la miniatura, el progreso y los controles.
        boolean live = mode == Mode.MINI && miniLive;
        player.setTranslationZ(mode == Mode.MINI && !live ? -dp(30) : 0);
        runJs("window.__redplusMini&&window.__redplusMini(" + live + "," + MINI_W + "," + MINI_H + ")");
        runJs("window.__redplusMiniFrames&&window.__redplusMiniFrames(" + (mode == Mode.MINI && !appStopped) + ","
                + dp(MINI_W) + "," + dp(MINI_H) + ")");
        if (live) {
            // Miniatura en vivo: una "ventana" de 114x64 sobre la esquina del reproductor, que
            // sigue del mismo tamaño (sin escalar); la página dibuja el video pequeño ahí.
            animate = false;
            w = dp(MINI_W);
            h = dp(MINI_H);
            y = H - h;
        } else if (mode == Mode.MINI) {
            if (h > H * 0.45f) h = (int) (H * 0.45f);
        } else if (mode == Mode.FULLSCREEN) {
            h = H;
        } else {
            if (h > H * 0.45f) h = (int) (H * 0.45f);
            watchList.setPadding(0, h, 0, 0);
        }
        if (!animate) {
            if (anim != null) anim.cancel();
            setRect(x, y, w, h);
            return;
        }
        final FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) player.getLayoutParams();
        final float x0 = player.getTranslationX(), y0 = player.getTranslationY();
        final int w0 = lp.width, h0 = lp.height;
        final int fx = x, fy = y, fw = w, fh = h;
        if (anim != null) anim.cancel();
        anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(240);
        anim.setInterpolator(new DecelerateInterpolator());
        anim.addUpdateListener(a -> {
            float t = (float) a.getAnimatedValue();
            setRect((int) (x0 + (fx - x0) * t), (int) (y0 + (fy - y0) * t),
                    (int) (w0 + (fw - w0) * t), (int) (h0 + (fh - h0) * t));
        });
        anim.start();
    }

    private void setRect(int x, int y, int w, int h) {
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) player.getLayoutParams();
        if (lp.width != w || lp.height != h) {
            lp.width = w;
            lp.height = h;
            player.setLayoutParams(lp);
        }
        player.setTranslationX(x);
        player.setTranslationY(y);
        // La página del video nunca se achica: si YouTube ve su ventana de 114 px, rehace el
        // reproductor y el video se queda parado. En la miniatura se dibuja a escala.
        int W = root.getWidth(), H = root.getHeight();
        if (W > 0 && w < W && mode != Mode.FULLSCREEN) {
            // Mismo tamaño que en pantalla normal, sin escala: solo se recorta.
            int fw = W, fh = Math.min(W * 9 / 16, (int) (H * 0.45f));
            player.setWebFrame(fw, fh, 1f, 1f);
        } else {
            player.setWebFrame(0, 0, 1f, 1f);
        }
    }

    private void setSystemBars(boolean show) {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = getWindow().getInsetsController();
            if (c == null) return;
            if (show) {
                c.show(WindowInsets.Type.systemBars());
            } else {
                c.hide(WindowInsets.Type.systemBars());
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        } else {
            getWindow().getDecorView().setSystemUiVisibility(show ? View.SYSTEM_UI_FLAG_VISIBLE
                    : View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        }
    }

    // =====================================================================
    // Control del reproductor (también desde la notificación)
    // =====================================================================

    void runJs(final String js) {
        ui.post(() -> {
            if (player != null) player.web.evaluateJavascript(js, null);
        });
    }

    void togglePlay() {
        boolean wantPlay = !player.isPlaying();
        if (!wantPlay) userPauseAt = SystemClock.uptimeMillis();
        runJs("window.__redplusToggle&&window.__redplusToggle()");
        if (wantPlay) watchPlayStart(); else playRequestAt = 0;
    }

    /** Si el usuario da play y el video sigue parado, se recarga desde el mismo segundo. */
    private long playRequestAt, lastRescueAt;
    private String lastRescueId = "";
    private void watchPlayStart() {
        final long req = playRequestAt = SystemClock.uptimeMillis();
        final String id = currentId;
        final long pos = player.position();
        ui.postDelayed(() -> {
            if (req != playRequestAt || player.isPlaying() || mode == Mode.NONE
                    || id.isEmpty() || !id.equals(currentId)) return;
            long now = SystemClock.uptimeMillis();
            if (id.equals(lastRescueId) && now - lastRescueAt < 30_000) { Diag.log("play sin respuesta (sin recargar otra vez)"); return; }
            lastRescueId = id;
            lastRescueAt = now;
            Diag.log("play sin respuesta: recargo en " + pos / 1000 + "s");
            loadPlayer(id, (int) (pos / 1000));
        }, 3500);
    }

    void play() { runJs("window.__redplusPlay&&window.__redplusPlay()"); if (!player.isPlaying()) watchPlayStart(); }

    void pause() { playRequestAt = 0; userPauseAt = SystemClock.uptimeMillis(); runJs("window.__redplusPause&&window.__redplusPause()"); }

    void seek(int seconds) { runJs("window.__redplusSeek&&window.__redplusSeek(" + seconds + ")"); }

    void seekTo(double seconds) {
        runJs("window.__redplusSeekTo&&window.__redplusSeekTo(" + String.format(Locale.US, "%.2f", seconds) + ")");
    }

    void setSpeed(float speed) { runJs("window.__redplusSpeed&&window.__redplusSpeed(" + speed + ")"); }

    void closeApp() {
        ui.post(() -> {
            pause();
            finishAndRemoveTask();
        });
    }

    /** Aplica los ajustes guardados (también llamado desde la pantalla de Ajustes). */
    void applySettings() {
        runJs("window.__redplusSetCfg&&window.__redplusSetCfg(" + cfgJson() + ")");
        ui.post(() -> {
            if (player != null) {
                player.setSpeedLabel(SettingsActivity.fmtSpeed(prefs.getFloat("speed", 1f)));
                player.setQualityLabel(qualityLabel(prefs.getString("quality", "auto")));
            }
            if (watchAdapter != null) watchAdapter.refreshHeader();
        });
    }

    private String cfgJson() {
        String quality = prefs.getString("quality", "auto").replace("'", "");
        return String.format(Locale.US, "{adblock:%b,sponsorblock:%b,loop:%b,speed:%s,player:true,fullvolume:%b,quality:'%s'}",
                prefs.getBoolean("adblock", true), prefs.getBoolean("sponsorblock", true),
                prefs.getBoolean("loop", false), Float.toString(prefs.getFloat("speed", 1f)),
                prefs.getBoolean("fullvolume", true), quality);
    }

    private class Bridge {
        @JavascriptInterface
        public void onState(boolean isPlaying, String title, String author, String id, long durationMs, long positionMs) {
            // Ignora eventos residuales o cambios no pedidos de YouTube (RedPlus controla la cola).
            if (id != null && !id.isEmpty() && !currentId.isEmpty() && !id.equals(currentId)) return;
            if (!isPlaying) ui.post(() -> {
                long now = SystemClock.uptimeMillis();
                if (mode == Mode.MINI && miniLive && now - miniEnteredAt < 6000 && now - userPauseAt > 2000) {
                    miniLiveFailed("pausa al minimizar");
                }
            });
            playing = isPlaying;
            ui.post(() -> miniPlay.setImageResource(isPlaying ? R.drawable.ic_pause : R.drawable.ic_play));
            String t = currentInfo != null && !currentInfo.title.isEmpty() ? currentInfo.title
                    : (currentVideo != null && !currentVideo.title.isEmpty() ? currentVideo.title : title);
            String a = currentInfo != null && !currentInfo.channel.isEmpty() ? currentInfo.channel
                    : (currentVideo != null && !currentVideo.channel.isEmpty() ? currentVideo.channel : author);
            PlaybackService.updateState(MainActivity.this, isPlaying, t, a, currentId.isEmpty() ? id : currentId, durationMs, positionMs);
        }

        @JavascriptInterface
        public boolean prune() { return pruneAds; }

        @JavascriptInterface
        public void onAd() { loadOk = true; }

        @JavascriptInterface
        public void onFastFail(String id) {
            ui.post(() -> { if (id.equals(currentId)) { Diag.log("cambio rápido falló: recargo"); loadPlayerInternal(id, 0); } });
        }

        @JavascriptInterface
        public String framesWanted() { return (!appStopped && mode == Mode.MINI) ? dp(MINI_W) + "x" + dp(MINI_H) : ""; }

        @JavascriptInterface
        public void onFrame(String jpegBase64) {
            if (appStopped || mode != Mode.MINI || frameBusy) return;   // si va atrasado o en segundo plano, se salta
            frameBusy = true;
            frameExec.execute(() -> {
                try {
                    byte[] data = android.util.Base64.decode(jpegBase64, android.util.Base64.DEFAULT);
                    final android.graphics.Bitmap bmp = android.graphics.BitmapFactory.decodeByteArray(data, 0, data.length);
                    if (bmp != null) ui.post(() -> {
                        if (!appStopped && mode == Mode.MINI && miniThumb != null) {
                            miniThumbId = currentId;   // ya no hace falta la imagen fija
                            miniThumb.setImageBitmap(bmp);
                        }
                    });
                } catch (Exception ignored) {
                } finally {
                    frameBusy = false;
                }
            });
        }

        @JavascriptInterface
        public void onPlayability(String status, String reason) {
            ui.post(() -> handlePlayability(status, reason));
        }

        @JavascriptInterface
        public void onTick(long posMs, long durMs, boolean isPlaying, boolean buffering) {
            ui.post(() -> {
                player.onTick(posMs, durMs, isPlaying, buffering);
                if (durMs > 0) loadOk = true;
                checkMiniLive(posMs, isPlaying);
                if (miniProgress != null) miniProgress.setProgress(durMs > 0 ? (int) (posMs * 1000 / durMs) : 0);
                if (mode == Mode.MINI) updateMiniThumb();
            });
        }

        @JavascriptInterface
        public void onEnded(String id) {
            ui.post(() -> {
                long now = System.currentTimeMillis();
                if (now - lastEndedAt < 3000 || id == null || !id.equals(currentId)) return;
                lastEndedAt = now;
                if (!prefs.getBoolean("autoplay", true) || prefs.getBoolean("loop", false)) return;
                playNext();
            });
        }
    }

    private class PlayerClient extends WebViewClient {
        @Override
        public boolean onRenderProcessGone(WebView view, android.webkit.RenderProcessGoneDetail detail) {
            // Sin esto Android cierra toda la app cuando el sistema mata al reproductor.
            if (player != null && view == player.web) ui.post(MainActivity.this::recoverPlayer);
            else view.destroy();
            return true;
        }

        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            if (prefs.getBoolean("adblock", true) && isBlocked(request.getUrl())) {
                return new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream(new byte[0]));
            }
            return super.shouldInterceptRequest(view, request);
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            String host = request.getUrl().getHost();
            // Dentro del reproductor sólo se permiten páginas de YouTube / Google.
            return host == null || !(host.endsWith("youtube.com") || host.endsWith("google.com"));
        }

        @Override
        public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
            view.evaluateJavascript("window.__redplusCfg=" + cfgJson() + ";", null);
            if (!documentStartSupported) view.evaluateJavascript(injectJs, null);
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            if (url != null && url.contains("youtube.com/watch")) pageReady = true;
            // Video nuevo con la pantalla apagada (siguiente canción): sigue en modo segundo plano.
            if (appStopped) view.evaluateJavascript("window.__redplusBg=true;", null);
            view.evaluateJavascript("window.__redplusCfg=" + cfgJson() + ";" + injectJs, null);
            applySettings();
        }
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

    // =====================================================================
    // Intents (enlaces de YouTube compartidos, atajos)
    // =====================================================================

    private static final Pattern URL_IN_TEXT = Pattern.compile("https?://\\S+");
    private static final Pattern VIDEO_ID = Pattern.compile(
            "(?:v=|youtu\\.be/|/shorts/|/live/|/embed/)([\\w-]{11})");

    private void handleIntent(Intent intent) {
        if (intent == null) return;
        if (ACTION_SEARCH.equals(intent.getAction())) {
            root.post(() -> openSearch(null));
            return;
        }
        String text = null;
        if (Intent.ACTION_VIEW.equals(intent.getAction()) && intent.getData() != null) {
            text = intent.getData().toString();
        } else if (Intent.ACTION_SEND.equals(intent.getAction())) {
            text = intent.getStringExtra(Intent.EXTRA_TEXT);
        }
        if (text == null) return;
        Matcher m = VIDEO_ID.matcher(text);
        if (m.find()) {
            int t = 0;
            Matcher tm = Pattern.compile("[?&]t=(\\d+)").matcher(text);
            if (tm.find()) t = Integer.parseInt(tm.group(1));
            final String id = m.group(1);
            final int start = t;
            root.post(() -> openVideoId(id, start));
        } else if (!URL_IN_TEXT.matcher(text).find()) {
            final String q = text;
            root.post(() -> doSearch(q));
        }
    }

    // =====================================================================
    // Servicios / sistema
    // =====================================================================

    private void setupInAppDns() {
        Runnable ready = () -> {
            proxyReady = true;
            if (pendingLoad != null) {
                pendingLoad.run();
                pendingLoad = null;
            }
        };
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) {
            ready.run();
            return;
        }
        try {
            if (proxy == null) proxy = new LocalProxy();
            ProxyConfig cfg = new ProxyConfig.Builder().addProxyRule("127.0.0.1:" + proxy.port()).build();
            ProxyController.getInstance().setProxyOverride(cfg, ui::post, ready);
        } catch (Exception e) {
            ready.run();
        }
    }


    private void requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
        }
    }

    @SuppressLint("BatteryLife")
    private void askBatteryOptimizationOnce() {
        if (prefs.getBoolean("asked_battery", false)) return;
        prefs.edit().putBoolean("asked_battery", true).apply();
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        try {
            if (pm != null && !pm.isIgnoringBatteryOptimizations(getPackageName())) {
                startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:" + getPackageName())));
            }
        } catch (Exception ignored) {
        }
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
