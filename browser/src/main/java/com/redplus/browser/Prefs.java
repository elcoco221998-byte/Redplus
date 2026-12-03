package com.redplus.browser;

import android.content.Context;
import android.content.SharedPreferences;

/** Preferencias del navegador. Un solo sitio donde se definen los valores por defecto. */
final class Prefs {

    static final int OFF = 0, BALANCED = 1, AGGRESSIVE = 2;

    static final String LEVEL = "shield_level";
    static final String ROTATE_SALT = "rotate_salt";
    static final String SPOOF_UA = "spoof_ua";
    static final String BLOCK_ADS = "block_ads";
    static final String BLOCK_FP_SCRIPTS = "block_fp_scripts";
    static final String THIRD_PARTY_COOKIES = "third_party_cookies";
    static final String JAVASCRIPT = "javascript";
    static final String DOH = "doh";
    static final String DOH_URL = "doh_url";
    static final String SAFE_BROWSING = "safe_browsing";
    static final String SEARCH_ENGINE = "search_engine";
    static final String HTTPS_ONLY = "https_only";
    static final String CLEAR_ON_EXIT = "clear_on_exit";
    static final String FORCE_TZ = "force_tz";
    static final String SHIELD_WORKERS = "shield_workers";
    static final String FORCE_EN = "force_en";

    // Cada interruptor fino puede apagarse aparte si un sitio se rompe.
    static final String F_CANVAS = "f_canvas";
    static final String F_WEBGL = "f_webgl";
    static final String F_AUDIO = "f_audio";
    static final String F_RECTS = "f_rects";
    static final String F_FONTS = "f_fonts";
    static final String F_TIMING = "f_timing";
    static final String F_NAVIGATOR = "f_navigator";
    static final String F_SCREEN = "f_screen";
    static final String F_DEVICES = "f_devices";
    static final String F_WEBRTC = "f_webrtc";
    static final String F_WEBRTC_HARD = "f_webrtc_hard";

    static final String DEFAULT_DOH = "https://dns.quad9.net/dns-query";

    private final SharedPreferences sp;

    Prefs(Context ctx) {
        sp = ctx.getApplicationContext().getSharedPreferences("shield", Context.MODE_PRIVATE);
    }

    int level() { return sp.getInt(LEVEL, BALANCED); }

    boolean on(String key) {
        switch (key) {
            // Activados de fabrica.
            case ROTATE_SALT: case SPOOF_UA: case BLOCK_ADS: case BLOCK_FP_SCRIPTS:
            case JAVASCRIPT: case F_CANVAS: case F_WEBGL: case F_AUDIO: case F_RECTS:
            case F_FONTS: case F_TIMING: case F_NAVIGATOR: case F_SCREEN:
            case F_DEVICES: case F_WEBRTC: case HTTPS_ONLY:
                return sp.getBoolean(key, true);
            // Apagados de fabrica: rompen sitios o mandan datos afuera.
            case THIRD_PARTY_COOKIES: case SAFE_BROWSING: case F_WEBRTC_HARD:
            case DOH: case CLEAR_ON_EXIT: case FORCE_EN:
                return sp.getBoolean(key, false);
            // Dependen del nivel.
            case FORCE_TZ: case SHIELD_WORKERS:
                return sp.getBoolean(key, level() >= AGGRESSIVE);
            default:
                return sp.getBoolean(key, false);
        }
    }

    String dohUrl() { return sp.getString(DOH_URL, DEFAULT_DOH); }

    String searchEngine() {
        return sp.getString(SEARCH_ENGINE, "https://duckduckgo.com/?q=%s");
    }

    void setLevel(int level) { sp.edit().putInt(LEVEL, level).apply(); }
    void set(String key, boolean value) { sp.edit().putBoolean(key, value).apply(); }
    void setString(String key, String value) { sp.edit().putString(key, value).apply(); }
}
