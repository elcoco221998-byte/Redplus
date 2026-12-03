package com.redplus.browser;

import android.app.Application;
import android.content.res.Configuration;
import android.os.LocaleList;

import java.util.Locale;

/**
 * Arranque de la app. Se hacen aqui dos cosas que TIENEN que pasar antes de que
 * exista el primer WebView.
 *
 * 1. El idioma del proceso. La cabecera Accept-Language la construye el propio
 *    WebView a partir del idioma del proceso, y no hay API para cambiarla
 *    despues. Un idioma poco comun (por ejemplo es-US) te señala en cada
 *    peticion, y eso ningun blindaje de JavaScript lo tapa. Fijando el idioma
 *    aqui, el WebView manda en-US, que es la cabecera mas comun que existe; y
 *    como shield.js saca navigator.languages del mismo sitio, lo que dice el
 *    JavaScript y lo que dice la cabecera siguen coincidiendo (una
 *    incoherencia entre las dos seria peor que el idioma raro).
 *
 * 2. La carga de la lista de bloqueo grande, en segundo plano.
 */
public class App extends Application {

    @Override
    public void onCreate() {
        super.onCreate();

        Prefs prefs = new Prefs(this);
        if (prefs.on(Prefs.FORCE_EN)) {
            Locale en = Locale.US;
            Locale.setDefault(en);
            try {
                Configuration c = new Configuration(getResources().getConfiguration());
                c.setLocale(en);
                c.setLocales(new LocaleList(en));
                getResources().updateConfiguration(c, getResources().getDisplayMetrics());
            } catch (Throwable ignored) {}
        }

        Blocklist.loadBigListAsync(this);
    }
}
