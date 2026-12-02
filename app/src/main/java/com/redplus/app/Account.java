package com.redplus.app;

import android.webkit.CookieManager;

import java.security.MessageDigest;

/** Sesión de YouTube: usa las cookies que deja el inicio de sesión de Google en la app. */
final class Account {
    static final String ORIGIN = "https://www.youtube.com";

    private Account() {}

    static String cookies() {
        try {
            return CookieManager.getInstance().getCookie(ORIGIN);
        } catch (Throwable t) {
            return null;
        }
    }

    static String cookie(String all, String name) {
        if (all == null) return null;
        for (String part : all.split(";")) {
            String p = part.trim();
            if (p.startsWith(name + "=")) return p.substring(name.length() + 1);
        }
        return null;
    }

    static String sapisid(String all) {
        String s = cookie(all, "SAPISID");
        if (s == null) s = cookie(all, "__Secure-3PAPISID");
        return s;
    }

    static boolean signedIn() {
        String c = cookies();
        return c != null && sapisid(c) != null && (cookie(c, "SID") != null || cookie(c, "__Secure-3PSID") != null);
    }

    /** Cabecera Authorization que usa youtube.com para las peticiones con sesión. */
    static String authHeader(String sapisid) {
        try {
            long ts = System.currentTimeMillis() / 1000;
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] h = md.digest((ts + " " + sapisid + " " + ORIGIN).getBytes("UTF-8"));
            StringBuilder hex = new StringBuilder();
            for (byte b : h) hex.append(String.format("%02x", b));
            String v = ts + "_" + hex;
            return "SAPISIDHASH " + v + " SAPISID1PHASH " + v + " SAPISID3PHASH " + v;
        } catch (Exception e) {
            return null;
        }
    }

    static void signOut(Runnable done) {
        CookieManager cm = CookieManager.getInstance();
        cm.removeAllCookies(ok -> {
            cm.flush();
            if (done != null) done.run();
        });
    }
}
