package com.redplus.browser;

import android.Manifest;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Message;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.GeolocationPermissions;
import android.webkit.PermissionRequest;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.webkit.ProxyConfig;
import androidx.webkit.ProxyController;
import androidx.webkit.WebViewFeature;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Navegador liviano con anti-fingerprint nativo.
 *
 * El blindaje no es una extension: lo pone el navegador en cada WebView con
 * WebViewCompat.addDocumentStartJavaScript, asi que esta activo antes del
 * primer script de la pagina y tambien dentro de los iframes.
 */
public class BrowserActivity extends AppCompatActivity {

    private static final String BASE_INTERNAL = "https://shield.local/";
    private static final int REQ_FILE = 21;
    private static final int REQ_STORAGE = 22;

    private final List<BrowserTab> tabs = new ArrayList<>();
    private int current = -1;

    private Prefs prefs;
    private ShieldEngine shield;
    private UaProfile ua;
    private RequestFilter filter;

    private FrameLayout webContainer;
    private EditText omnibox;
    private ProgressBar progress;
    private TextView tabsButton;
    private LinearLayout tabsPanel, tabsList;

    private ValueCallback<Uri[]> fileCallback;
    private String pendingDownloadUrl;
    private static DohProxy dohProxy;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_browser);

        prefs = new Prefs(this);
        ua = UaProfile.build(this);
        shield = new ShieldEngine(this, prefs, ua);
        filter = new RequestFilter(prefs);

        WebView.setWebContentsDebuggingEnabled(false);

        webContainer = findViewById(R.id.web_container);
        omnibox = findViewById(R.id.omnibox);
        progress = findViewById(R.id.progress);
        tabsButton = findViewById(R.id.btn_tabs);
        tabsPanel = findViewById(R.id.tabs_panel);
        tabsList = findViewById(R.id.tabs_list);

        ImageButton shieldBtn = findViewById(R.id.btn_shield);
        ImageButton menuBtn = findViewById(R.id.btn_menu);

        shieldBtn.setOnClickListener(v -> showShieldDialog());
        menuBtn.setOnClickListener(v -> showMenu());
        tabsButton.setOnClickListener(v -> toggleTabsPanel(true));
        findViewById(R.id.btn_close_panel).setOnClickListener(v -> toggleTabsPanel(false));
        findViewById(R.id.btn_new_tab).setOnClickListener(v -> {
            openTab(null, false);
            toggleTabsPanel(false);
        });
        findViewById(R.id.btn_new_private).setOnClickListener(v -> {
            openTab(null, true);
            toggleTabsPanel(false);
            Toast.makeText(this, R.string.private_tab_notice, Toast.LENGTH_LONG).show();
        });

        omnibox.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_NULL) {
                go(omnibox.getText().toString());
                return true;
            }
            return false;
        });

        applyDoh();

        String initial = urlFromIntent(getIntent());
        openTab(initial, false);

        if (!ShieldEngine.canInjectAtStart() && prefs.level() != Prefs.OFF) {
            new AlertDialog.Builder(this)
                    .setTitle(R.string.shield)
                    .setMessage(R.string.no_doc_start)
                    .setPositiveButton(android.R.string.ok, null)
                    .show();
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        String url = urlFromIntent(intent);
        if (url != null) openTab(url, false);
    }

    @Nullable
    private String urlFromIntent(@Nullable Intent intent) {
        if (intent == null) return null;
        if (Intent.ACTION_VIEW.equals(intent.getAction()) && intent.getData() != null) {
            return intent.getData().toString();
        }
        if (Intent.ACTION_SEND.equals(intent.getAction())) {
            String text = intent.getStringExtra(Intent.EXTRA_TEXT);
            if (!TextUtils.isEmpty(text)) return normalize(text);
        }
        if (Intent.ACTION_WEB_SEARCH.equals(intent.getAction())) {
            String q = intent.getStringExtra("query");
            if (!TextUtils.isEmpty(q)) return normalize(q);
        }
        return null;
    }

    /* ---------------------------------------------------------------- *
     * Pestañas                                                          *
     * ---------------------------------------------------------------- */

    private BrowserTab openTab(@Nullable String url, boolean privateTab) {
        return openTab(url, privateTab, false);
    }

    private BrowserTab openTab(@Nullable String url, boolean privateTab, boolean diagnostic) {
        BrowserTab tab = new BrowserTab(this, prefs, shield, ua, privateTab, diagnostic);
        wire(tab);
        tabs.add(tab);
        select(tabs.size() - 1);
        if (diagnostic) {
            loadInternal(tab, "test.html");
        } else if (url != null) {
            tab.web.loadUrl(normalize(url));
        } else {
            loadInternal(tab, "home.html");
        }
        return tab;
    }

    private void select(int index) {
        if (index < 0 || index >= tabs.size()) return;
        current = index;
        webContainer.removeAllViews();
        BrowserTab tab = tabs.get(index);
        if (tab.web.getParent() instanceof FrameLayout) {
            ((FrameLayout) tab.web.getParent()).removeView(tab.web);
        }
        webContainer.addView(tab.web);
        updateBars(tab);
    }

    @Nullable
    private BrowserTab tab() {
        if (current < 0 || current >= tabs.size()) return null;
        return tabs.get(current);
    }

    private void closeTab(int index) {
        if (index < 0 || index >= tabs.size()) return;
        BrowserTab selected = tab();
        BrowserTab tab = tabs.remove(index);
        boolean wasPrivate = tab.privateTab;
        tab.destroy();
        if (wasPrivate && !hasPrivateTabs()) {
            // Al cerrar la ultima pestaña privada se van sus cookies.
            CookieManager.getInstance().removeAllCookies(null);
            WebStorage.getInstance().deleteAllData();
        }
        if (tabs.isEmpty()) {
            openTab(null, false);
        } else if (selected == tab) {
            select(Math.min(index, tabs.size() - 1));
        } else {
            // Se cerro otra pestaña: hay que seguir en la misma de antes.
            int again = tabs.indexOf(selected);
            current = again < 0 ? Math.min(index, tabs.size() - 1) : again;
            select(current);
        }
        renderTabsPanel();
    }

    private boolean hasPrivateTabs() {
        for (BrowserTab t : tabs) if (t.privateTab) return true;
        return false;
    }

    private void toggleTabsPanel(boolean show) {
        if (show) renderTabsPanel();
        tabsPanel.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    private void renderTabsPanel() {
        tabsList.removeAllViews();
        LayoutInflater inf = LayoutInflater.from(this);
        for (int i = 0; i < tabs.size(); i++) {
            final int index = i;
            BrowserTab t = tabs.get(i);
            View row = inf.inflate(R.layout.item_tab, tabsList, false);
            TextView title = row.findViewById(R.id.tab_title);
            TextView url = row.findViewById(R.id.tab_url);
            title.setText((t.privateTab ? "🕶 " : "") + t.displayTitle());
            url.setText(t.url == null || t.url.isEmpty() ? getString(R.string.new_tab) : t.url);
            if (i == current) title.setTextColor(getColor(R.color.accent));
            row.setOnClickListener(v -> {
                select(index);
                toggleTabsPanel(false);
            });
            row.findViewById(R.id.tab_close).setOnClickListener(v -> closeTab(index));
            tabsList.addView(row);
        }
    }

    private void updateBars(@Nullable BrowserTab tab) {
        tabsButton.setText(String.valueOf(tabs.size()));
        if (tab == null) return;
        if (!omnibox.hasFocus()) {
            String shown = tab.url == null ? "" : tab.url;
            if (shown.startsWith(BASE_INTERNAL)) shown = "";
            omnibox.setText(shown);
        }
        progress.setProgress(tab.progress);
        progress.setVisibility(tab.progress >= 100 ? View.GONE : View.VISIBLE);
    }

    /* ---------------------------------------------------------------- *
     * Clientes del WebView                                              *
     * ---------------------------------------------------------------- */

    private void wire(final BrowserTab tab) {
        tab.web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                WebResourceResponse blocked = filter.check(request);
                return blocked != null ? blocked : super.shouldInterceptRequest(view, request);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                String scheme = uri.getScheme();
                if (scheme == null) return false;

                // La pestaña de diagnostico no navega a ningun sitio: si lo
                // hiciera, ese sitio podria leer el informe del blindaje.
                if (tab.diagnostic && !uri.toString().startsWith(BASE_INTERNAL)) {
                    openTab(uri.toString(), false);
                    return true;
                }
                if (scheme.equals("http") && prefs.on(Prefs.HTTPS_ONLY)) {
                    view.loadUrl(uri.buildUpon().scheme("https").build().toString());
                    return true;
                }
                if (!scheme.equals("http") && !scheme.equals("https")
                        && !scheme.equals("about") && !scheme.equals("data")) {
                    // tel:, mailto:, intent:... los atiende otra app.
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, uri));
                    } catch (ActivityNotFoundException | SecurityException e) {
                        Toast.makeText(BrowserActivity.this, uri.toString(), Toast.LENGTH_SHORT).show();
                    }
                    return true;
                }
                return false;
            }

            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                tab.url = url;
                tab.progress = 5;
                filter.resetCounters();
                // Red de seguridad para WebViews viejos que no admiten
                // inyeccion al inicio: llega tarde, pero algo cubre.
                if (!ShieldEngine.canInjectAtStart() && prefs.level() != Prefs.OFF) {
                    view.evaluateJavascript(shield.payload(tab.diagnostic), null);
                }
                updateBars(tab);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                tab.url = url;
                tab.progress = 100;
                tab.title = view.getTitle() == null ? "" : view.getTitle();
                updateBars(tab);
            }
        });

        tab.web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                tab.progress = newProgress;
                if (tab == tab()) updateBars(tab);
            }

            @Override
            public void onReceivedTitle(WebView view, String title) {
                tab.title = title == null ? "" : title;
            }

            @Override
            public boolean onCreateWindow(WebView view, boolean isDialog,
                                          boolean isUserGesture, Message resultMsg) {
                if (!isUserGesture) return false;   // nada de ventanas sorpresa
                BrowserTab child = new BrowserTab(BrowserActivity.this, prefs, shield, ua,
                        tab.privateTab, false);
                wire(child);
                tabs.add(child);
                select(tabs.size() - 1);
                WebView.WebViewTransport transport = (WebView.WebViewTransport) resultMsg.obj;
                transport.setWebView(child.web);
                resultMsg.sendToTarget();
                return true;
            }

            @Override
            public void onPermissionRequest(PermissionRequest request) {
                // Camara y microfono: siempre no. La app ni los pide al sistema.
                request.deny();
            }

            @Override
            public void onGeolocationPermissionsShowPrompt(String origin,
                                                           GeolocationPermissions.Callback callback) {
                callback.invoke(origin, false, false);
            }

            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = callback;
                try {
                    startActivityForResult(params.createIntent(), REQ_FILE);
                    return true;
                } catch (Exception e) {
                    fileCallback = null;
                    return false;
                }
            }
        });

        tab.web.setDownloadListener((url, userAgent, contentDisposition, mimetype, contentLength) ->
                startDownload(url, contentDisposition, mimetype));
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        if (requestCode == REQ_FILE) {
            if (fileCallback != null) {
                fileCallback.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data));
                fileCallback = null;
            }
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    /* ---------------------------------------------------------------- *
     * Navegacion                                                        *
     * ---------------------------------------------------------------- */

    private void go(String input) {
        BrowserTab t = tab();
        if (t == null) return;
        String url = normalize(input);
        if (url == null) return;
        t.web.loadUrl(url);
        omnibox.clearFocus();
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(omnibox.getWindowToken(), 0);
    }

    /** Decide si lo escrito es una dirección o una búsqueda. */
    @Nullable
    private String normalize(String input) {
        if (input == null) return null;
        String s = input.trim();
        if (s.isEmpty()) return null;
        if (s.matches("(?i)^[a-z][a-z0-9+.\\-]*:.*")) return s;
        boolean host = !s.contains(" ") && s.matches("[^\\s/:]+\\.[^\\s/:]{2,}(/.*)?");
        if (host) return (prefs.on(Prefs.HTTPS_ONLY) ? "https://" : "http://") + s;
        return String.format(prefs.searchEngine(), Uri.encode(s));
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        if (tabsPanel.getVisibility() == View.VISIBLE) {
            toggleTabsPanel(false);
            return;
        }
        BrowserTab t = tab();
        if (t != null && t.web.canGoBack()) {
            t.web.goBack();
            return;
        }
        if (tabs.size() > 1) {
            closeTab(current);
            return;
        }
        super.onBackPressed();
    }

    /* ---------------------------------------------------------------- *
     * Menu y blindaje                                                   *
     * ---------------------------------------------------------------- */

    private void showMenu() {
        final String[] items = {
                getString(R.string.new_tab),
                getString(R.string.new_private_tab),
                getString(R.string.reload),
                getString(R.string.share),
                getString(R.string.desktop_site),
                getString(R.string.diagnostics),
                getString(R.string.rotate_identity),
                getString(R.string.clear_data),
                getString(R.string.settings)
        };
        new AlertDialog.Builder(this).setItems(items, (d, which) -> {
            BrowserTab t = tab();
            switch (which) {
                case 0: openTab(null, false); break;
                case 1:
                    openTab(null, true);
                    Toast.makeText(this, R.string.private_tab_notice, Toast.LENGTH_LONG).show();
                    break;
                case 2: if (t != null) t.web.reload(); break;
                case 3: share(); break;
                case 4: toggleDesktop(); break;
                case 5: openTab(null, false, true); break;
                case 6:
                    shield.rotateSalt();
                    reinstallShield();
                    Toast.makeText(this, R.string.identity_rotated, Toast.LENGTH_LONG).show();
                    break;
                case 7: clearData(); break;
                case 8: startActivity(new Intent(this, SettingsActivity.class)); break;
            }
        }).show();
    }

    private void showShieldDialog() {
        String[] names = {
                getString(R.string.level_off),
                getString(R.string.level_balanced),
                getString(R.string.level_aggressive)
        };
        StringBuilder msg = new StringBuilder();
        msg.append(getString(R.string.shield)).append(": ").append(names[prefs.level()]).append('\n');
        msg.append(getString(R.string.blocked_summary, filter.adCount(), filter.fpCount())).append('\n');
        int listSize = Blocklist.bigSize();
        if (listSize > 0) msg.append(getString(R.string.blocklist_size, listSize)).append('\n');
        if (!ShieldEngine.canInjectAtStart()) msg.append('\n').append(getString(R.string.no_doc_start));

        new AlertDialog.Builder(this)
                .setTitle(R.string.app_name)
                .setMessage(msg.toString())
                .setPositiveButton(R.string.settings,
                        (d, w) -> startActivity(new Intent(this, SettingsActivity.class)))
                .setNeutralButton(R.string.diagnostics, (d, w) -> openTab(null, false, true))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void toggleDesktop() {
        BrowserTab t = tab();
        if (t == null) return;
        WebSettings s = t.web.getSettings();
        boolean desktop = s.getUserAgentString() != null && s.getUserAgentString().contains("X11");
        if (desktop) {
            s.setUserAgentString(prefs.on(Prefs.SPOOF_UA) ? ua.userAgent : null);
            s.setUseWideViewPort(true);
        } else {
            s.setUserAgentString("Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko)"
                    + " Chrome/" + ua.major + ".0.0.0 Safari/537.36");
        }
        t.web.reload();
    }

    private void share() {
        BrowserTab t = tab();
        if (t == null || t.url == null || t.url.isEmpty()) return;
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("text/plain");
        i.putExtra(Intent.EXTRA_TEXT, t.url);
        startActivity(Intent.createChooser(i, getString(R.string.share)));
    }

    void reinstallShield() {
        shield.invalidate();
        for (BrowserTab t : tabs) t.installShield(shield);
    }

    private void clearData() {
        CookieManager.getInstance().removeAllCookies(null);
        CookieManager.getInstance().flush();
        WebStorage.getInstance().deleteAllData();
        for (BrowserTab t : tabs) {
            t.web.clearCache(true);
            t.web.clearHistory();
            t.web.clearFormData();
        }
        Toast.makeText(this, R.string.data_cleared, Toast.LENGTH_SHORT).show();
    }

    /* ---------------------------------------------------------------- *
     * DoH, descargas y paginas internas                                 *
     * ---------------------------------------------------------------- */

    private void applyDoh() {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)) return;
        try {
            if (prefs.on(Prefs.DOH)) {
                DohResolver.dohUrl = prefs.dohUrl();
                if (dohProxy == null) dohProxy = new DohProxy();
                ProxyConfig cfg = new ProxyConfig.Builder()
                        .addProxyRule("127.0.0.1:" + dohProxy.port())
                        .build();
                ProxyController.getInstance().setProxyOverride(cfg, Runnable::run, () -> {});
            } else {
                ProxyController.getInstance().clearProxyOverride(Runnable::run, () -> {});
            }
        } catch (Exception ignored) {}
    }

    private void startDownload(String url, String contentDisposition, String mimetype) {
        if (Build.VERSION.SDK_INT < 29
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            pendingDownloadUrl = url;
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_STORAGE);
            return;
        }
        try {
            String name = URLUtil.guessFileName(url, contentDisposition, mimetype);
            DownloadManager.Request req = new DownloadManager.Request(Uri.parse(url));
            req.setMimeType(mimetype);
            BrowserTab cur = tab();
            req.addRequestHeader("User-Agent",
                    (prefs.on(Prefs.SPOOF_UA) || cur == null)
                            ? ua.userAgent : UaProfile.deviceDefault(cur.web));
            String cookie = CookieManager.getInstance().getCookie(url);
            if (cookie != null) req.addRequestHeader("Cookie", cookie);
            req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name);
            DownloadManager dm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
            if (dm != null) {
                dm.enqueue(req);
                Toast.makeText(this, R.string.downloading, Toast.LENGTH_SHORT).show();
            }
        } catch (Exception e) {
            Toast.makeText(this, String.valueOf(e.getMessage()), Toast.LENGTH_LONG).show();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_STORAGE && pendingDownloadUrl != null) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startDownload(pendingDownloadUrl, null, null);
            }
            pendingDownloadUrl = null;
        }
    }

    /** Paginas propias del navegador: se sirven con un origen fijo propio. */
    private void loadInternal(BrowserTab tab, String asset) {
        try (InputStream in = getAssets().open(asset)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            tab.web.loadDataWithBaseURL(BASE_INTERNAL, out.toString("UTF-8"),
                    "text/html", "utf-8", null);
        } catch (Exception e) {
            tab.web.loadData("<h1>" + e.getMessage() + "</h1>", "text/html", "utf-8");
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        applyDoh();
        // Al volver de Ajustes: reaplicar lo que cambie en caliente y, si el
        // blindaje cambio, volver a registrarlo en cada pestaña.
        boolean shieldChanged = shield.changed();
        for (BrowserTab t : tabs) {
            t.applyPrefs(prefs, ua);
            if (shieldChanged) t.installShield(shield);
        }
    }

    @Override
    protected void onDestroy() {
        if (prefs.on(Prefs.CLEAR_ON_EXIT) && isFinishing()) {
            CookieManager.getInstance().removeAllCookies(null);
            WebStorage.getInstance().deleteAllData();
        }
        for (BrowserTab t : tabs) t.destroy();
        tabs.clear();
        super.onDestroy();
    }
}
