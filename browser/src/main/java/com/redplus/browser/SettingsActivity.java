package com.redplus.browser;

import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SwitchCompat;

/** Ajustes del navegador: nivel de blindaje e interruptores finos. */
public class SettingsActivity extends AppCompatActivity {

    private static final String[] DOH_NAMES = {
            "Quad9 (9.9.9.9)", "Cloudflare (1.1.1.1)", "Mullvad", "AdGuard (bloquea anuncios)", "NextDNS"
    };
    private static final String[] DOH_URLS = {
            "https://dns.quad9.net/dns-query",
            "https://cloudflare-dns.com/dns-query",
            "https://dns.mullvad.net/dns-query",
            "https://dns.adguard-dns.com/dns-query",
            "https://dns.nextdns.io"
    };
    private static final String[] SEARCH_NAMES = {
            "DuckDuckGo", "Startpage", "Brave Search", "Mojeek", "Google"
    };
    private static final String[] SEARCH_URLS = {
            "https://duckduckgo.com/?q=%s",
            "https://www.startpage.com/sp/search?query=%s",
            "https://search.brave.com/search?q=%s",
            "https://www.mojeek.com/search?q=%s",
            "https://www.google.com/search?q=%s"
    };

    private Prefs prefs;
    private LinearLayout box;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        setTitle(R.string.settings);
        prefs = new Prefs(this);
        box = findViewById(R.id.settings_container);
        build();
    }

    private void build() {
        box.removeAllViews();

        header(getString(R.string.shield));
        note("El blindaje va dentro del navegador: se aplica antes del primer "
                + "script de cada página y también en los iframes. No hace falta "
                + "instalar ninguna extensión.");
        levelSelector();

        header("Qué se protege");
        note("Si un sitio se rompe, apaga aquí solo lo que haga falta en vez de "
                + "bajar el nivel entero.");
        sw(Prefs.F_CANVAS, "Canvas", "Ruido ±1 en los píxeles que la página sale a leer. El dibujo en pantalla no cambia.");
        sw(Prefs.F_WEBGL, "WebGL", "Oculta el modelo exacto de GPU y mete ruido en los píxeles leídos del 3D.");
        sw(Prefs.F_AUDIO, "Audio", "Ruido de 1e-7 en el audio renderizado: inaudible, rompe la huella de audio.");
        sw(Prefs.F_RECTS, "Medidas de texto", "Evita que midiendo texto se deduzca qué fuentes tienes.");
        sw(Prefs.F_FONTS, "Lista de fuentes", "Solo admite las fuentes que trae cualquier Android y las que cargue la página.");
        sw(Prefs.F_TIMING, "Reloj de precisión", "Redondea performance.now() para que no se mida la velocidad de tu CPU.");
        sw(Prefs.F_NAVIGATOR, "Datos del aparato", "Núcleos, RAM, idiomas, plataforma y lista de plugins iguales para todos.");
        sw(Prefs.F_SCREEN, "Pantalla", "Cuantiza resolución y densidad de píxeles, que casi son un número de serie.");
        sw(Prefs.F_DEVICES, "Cámara y micrófono", "Oculta la lista de dispositivos y sus identificadores.");
        sw(Prefs.F_WEBRTC, "Fuga de IP por WebRTC", "Descarta los candidatos ICE con tu IP local y limpia el SDP.");
        sw(Prefs.F_WEBRTC_HARD, "Desactivar WebRTC del todo", "Máxima protección; rompe videollamadas en el navegador.");
        sw(Prefs.SHIELD_WORKERS, "Blindar los workers", "Cierra la puerta de atrás: medir la huella dentro de un Worker. Puede romper webs complejas.");
        sw(Prefs.FORCE_TZ, "Forzar zona horaria UTC", "Tu zona horaria dice en qué país estás aunque uses VPN. Cambia las horas que muestran los sitios.");

        header("Identidad");
        sw(Prefs.ROTATE_SALT, "Identidad nueva en cada arranque",
                "Al abrir el navegador cambian todas las huellas. Si lo apagas, son estables (más compatible, menos privado).");
        sw(Prefs.FORCE_EN, "Pedir las páginas en inglés (en-US)",
                "La cabecera Accept-Language la pone el WebView con el idioma del teléfono y no hay forma de cambiarla después. Si el tuyo es poco común (es-US, por ejemplo), te señala en cada petición. Con esto el navegador se presenta como en-US, la cabecera más común que hay. Las webs se verán en inglés. Hay que cerrar y abrir la app.");
        sw(Prefs.SPOOF_UA, "User-Agent de Chrome normal",
                "El WebView manda el modelo exacto del teléfono y la marca \"wv\". Se sustituye por el User-Agent reducido de Chrome, idéntico para todos.");

        header("Red");
        sw(Prefs.BLOCK_ADS, "Bloquear anuncios y rastreadores", "No se descargan: la petición no sale del teléfono.");
        sw(Prefs.BLOCK_FP_SCRIPTS, "Bloquear servicios de huella", "FingerprintJS, iovation, ThreatMetrix y compañía.");
        sw(Prefs.THIRD_PARTY_COOKIES, "Permitir cookies de terceros", "Desactivado es lo recomendable: son las que te siguen entre sitios.");
        sw(Prefs.HTTPS_ONLY, "Solo HTTPS", "Las direcciones que escribas se abren cifradas.");
        sw(Prefs.SAFE_BROWSING, "Navegación segura de Google", "Avisa de sitios peligrosos, pero manda a Google un resumen de lo que visitas.");
        sw(Prefs.DOH, "DNS cifrado (DoH)", "Sin VPN: solo este navegador resuelve los nombres por HTTPS, el resto del teléfono no cambia.");
        picker("Servidor DNS", DOH_NAMES, DOH_URLS, Prefs.DOH_URL, prefs.dohUrl());
        picker("Buscador", SEARCH_NAMES, SEARCH_URLS, Prefs.SEARCH_ENGINE, prefs.searchEngine());

        header("Al salir");
        sw(Prefs.CLEAR_ON_EXIT, "Borrar cookies al cerrar la app", null);
        sw(Prefs.JAVASCRIPT, "JavaScript", "Apagarlo es la defensa definitiva contra el fingerprinting, y rompe casi todo.");

        header("Lo que esto NO puede tapar");
        note("Honestidad por delante: este navegador usa el motor del Android "
                + "System WebView, y hay capas que desde una app no se pueden "
                + "cambiar.\n\n"
                + "• Client Hints (Sec-CH-UA): los manda el propio WebView y pueden "
                + "no coincidir con el User-Agent que declaramos.\n"
                + "• Huella de TLS y de HTTP/2 (JA3/JA4): la pone la pila de red del "
                + "sistema.\n"
                + "• Accept-Language: sale del idioma del teléfono, pero se puede "
                + "igualar a en-US con la opción de arriba.\n"
                + "• Tu dirección IP: para eso hace falta VPN o Tor, no un navegador.\n\n"
                + "Para cerrar también esas capas hay que compilar un Chromium "
                + "propio con los parches dentro del motor; eso no se puede hacer "
                + "desde una app con WebView.");
    }

    /* ------------------------------------------------------------- */

    private void levelSelector() {
        RadioGroup g = new RadioGroup(this);
        g.setOrientation(RadioGroup.VERTICAL);
        String[] names = {
                getString(R.string.level_off),
                getString(R.string.level_balanced),
                getString(R.string.level_aggressive)
        };
        String[] desc = {
                "Sin protección: el navegador se comporta como cualquier otro.",
                "Recomendado. Canvas, WebGL, audio, medidas, fuentes, reloj y datos del aparato. Rompe muy poco.",
                "Todo lo anterior más pantalla = ventana, WebGL sin extensión de GPU, sin batería ni mandos, lista de dispositivos vacía, workers blindados y zona horaria UTC."
        };
        for (int i = 0; i < names.length; i++) {
            RadioButton b = new RadioButton(this);
            b.setId(1000 + i);
            b.setText(names[i] + " — " + desc[i]);
            b.setTextColor(getColor(R.color.text));
            b.setTextSize(14);
            b.setPadding(8, 10, 0, 10);
            g.addView(b);
        }
        g.check(1000 + prefs.level());
        g.setOnCheckedChangeListener((group, checkedId) -> {
            prefs.setLevel(checkedId - 1000);
            Toast.makeText(this, R.string.identity_rotated, Toast.LENGTH_SHORT).show();
            build();   // los valores por defecto de algunos interruptores dependen del nivel
        });
        box.addView(g);
    }

    private void sw(String key, String title, @Nullable String subtitle) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, 10, 0, 10);

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(getColor(R.color.text));
        t.setTextSize(15);
        texts.addView(t);

        if (subtitle != null) {
            TextView s = new TextView(this);
            s.setText(subtitle);
            s.setTextColor(getColor(R.color.text_dim));
            s.setTextSize(12);
            texts.addView(s);
        }

        SwitchCompat check = new SwitchCompat(this);
        check.setChecked(prefs.on(key));
        check.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton v, boolean checked) {
                prefs.set(key, checked);
            }
        });

        row.addView(texts);
        row.addView(check);
        row.setOnClickListener(v -> check.toggle());
        box.addView(row);
    }

    private void picker(String title, String[] names, String[] values,
                        String key, String currentValue) {
        int sel = 0;
        for (int i = 0; i < values.length; i++) if (values[i].equals(currentValue)) sel = i;

        TextView t = new TextView(this);
        t.setPadding(0, 14, 0, 14);
        t.setTextSize(15);
        t.setTextColor(getColor(R.color.text));
        t.setText(title + ": " + names[sel]);
        final int[] selected = {sel};
        t.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setTitle(title)
                .setSingleChoiceItems(names, selected[0], (d, which) -> {
                    selected[0] = which;
                    prefs.setString(key, values[which]);
                    t.setText(title + ": " + names[which]);
                    d.dismiss();
                })
                .show());
        box.addView(t);
    }

    private void header(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(getColor(R.color.accent));
        t.setTextSize(13);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setAllCaps(true);
        t.setPadding(0, 26, 0, 6);
        box.addView(t);
    }

    private void note(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(getColor(R.color.text_dim));
        t.setTextSize(12);
        t.setPadding(0, 0, 0, 8);
        box.addView(t);
    }
}
