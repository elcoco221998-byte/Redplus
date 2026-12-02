package com.redplus.app;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.webkit.WebSettingsCompat;
import androidx.webkit.WebViewFeature;

import com.google.android.material.appbar.MaterialToolbar;

import java.util.Collections;

/** Inicio de sesión con la cuenta de Google/YouTube dentro de la app. */
public class LoginActivity extends AppCompatActivity {

    private static final String URL = "https://accounts.google.com/ServiceLogin?service=youtube&uilel=3&passive=true&hl=es"
            + "&continue=" + Uri.encode("https://m.youtube.com/?app=m&persist_app=1");

    private WebView web;
    private View progress;
    private boolean done;

    /** User agent de Chrome normal: sin las marcas de WebView, que Google rechaza al iniciar sesión. */
    static String chromeUa(String ua) {
        return ua.replace("; wv", "")
                .replaceAll(" Version/\\d+(\\.\\d+)*", "")
                .replaceAll(" Build/[^;)]+", "");
    }

    @SuppressLint("RestrictedApi")
    static void hideRequestedWith(WebSettings s) {
        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
                WebSettingsCompat.setRequestedWithHeaderOriginAllowList(s, Collections.emptySet());
            }
        } catch (Throwable ignored) { }
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_login);
        MaterialToolbar tb = findViewById(R.id.toolbar);
        tb.setNavigationOnClickListener(v -> finish());
        progress = findViewById(R.id.progress);

        web = new WebView(this);
        ((FrameLayout) findViewById(R.id.web_box)).addView(web,
                new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setUserAgentString(chromeUa(s.getUserAgentString()));
        hideRequestedWith(s);
        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(web, true);
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                String scheme = req.getUrl().getScheme();
                return !"https".equals(scheme) && !"http".equals(scheme);
            }

            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                progress.setVisibility(View.VISIBLE);
                check(url);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                progress.setVisibility(View.GONE);
                check(url);
            }
        });
        web.loadUrl(URL);
    }

    private void check(String url) {
        if (done || url == null) return;
        String host = Uri.parse(url).getHost();
        if (host == null || !host.endsWith("youtube.com")) return;
        CookieManager.getInstance().flush();
        if (!Account.signedIn()) return;
        done = true;
        Toast.makeText(this, "Sesión iniciada ✓", Toast.LENGTH_SHORT).show();
        setResult(Activity.RESULT_OK);
        MainActivity a = MainActivity.instance;
        if (a != null) a.onAccountChanged();
        finish();
    }

    @Override
    protected void onDestroy() {
        if (web != null) {
            web.stopLoading();
            web.destroy();
        }
        super.onDestroy();
    }
}
