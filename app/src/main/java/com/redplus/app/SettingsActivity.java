package com.redplus.app;

import android.annotation.SuppressLint;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;

/** Pantalla de ajustes de RedPlus (se abre desde la notificación o manteniendo pulsado el ícono). */
public class SettingsActivity extends AppCompatActivity {

    static final float[] SPEEDS = {0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f};
    private static final int[] TIMER_MIN = {0, 10, 15, 30, 45, 60, 90, 120};

    private SharedPreferences prefs;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        prefs = getSharedPreferences("redplus", MODE_PRIVATE);

        MaterialToolbar tb = findViewById(R.id.toolbar);
        tb.setNavigationOnClickListener(v -> finish());

        bindSwitch(R.id.row_adblock, R.id.sw_adblock, "adblock", true);
        bindSwitch(R.id.row_sponsor, R.id.sw_sponsor, "sponsorblock", true);
        bindSwitch(R.id.row_loop, R.id.sw_loop, "loop", false);
        bindSwitch(R.id.row_mini, R.id.sw_mini, "miniplayer", true);

        findViewById(R.id.row_speed).setOnClickListener(v -> chooseSpeed());
        findViewById(R.id.row_bg).setOnClickListener(v -> chooseBgMode());
        findViewById(R.id.row_timer).setOnClickListener(v -> chooseTimer());
        findViewById(R.id.row_battery).setOnClickListener(v -> openBattery());
        findViewById(R.id.row_music).setOnClickListener(v -> {
            startActivity(new Intent(this, MainActivity.class)
                    .setAction(Intent.ACTION_VIEW).setData(Uri.parse("https://music.youtube.com/"))
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP));
            finish();
        });
        findViewById(R.id.row_about).setOnClickListener(v -> about());
        refresh();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    private void bindSwitch(int rowId, int swId, String key, boolean def) {
        MaterialSwitch sw = findViewById(swId);
        sw.setChecked(prefs.getBoolean(key, def));
        findViewById(rowId).setOnClickListener(v -> {
            boolean val = !prefs.getBoolean(key, def);
            prefs.edit().putBoolean(key, val).apply();
            sw.setChecked(val);
            notifyPlayer();
        });
    }

    private void refresh() {
        ((TextView) findViewById(R.id.sub_speed)).setText(fmtSpeed(prefs.getFloat("speed", 1f))
                + (prefs.getFloat("speed", 1f) == 1f ? " · normal" : ""));
        ((TextView) findViewById(R.id.sub_bg)).setText("pip".equals(prefs.getString("bg_mode", "audio"))
                ? "Ventana flotante con el video" : "Solo audio, incluso con la pantalla apagada");
        long left = PlaybackService.sleepAt > 0
                ? Math.max(1, (PlaybackService.sleepAt - SystemClock.elapsedRealtime() + 59_999) / 60_000) : 0;
        ((TextView) findViewById(R.id.sub_timer)).setText(left > 0 ? "Se pausa en " + left + " min" : "Desactivado");
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        boolean ok = pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        ((TextView) findViewById(R.id.sub_battery)).setText(ok
                ? "Listo ✓" : "Toca para permitir: evita que se corte el audio");
        ((TextView) findViewById(R.id.sub_about)).setText("Versión " + version());
    }

    private void notifyPlayer() {
        MainActivity a = MainActivity.instance;
        if (a != null) a.applySettings();
    }

    static String fmtSpeed(float f) {
        return (f == (int) f ? String.valueOf((int) f) : String.valueOf(f)) + "x";
    }

    private void chooseSpeed() {
        float cur = prefs.getFloat("speed", 1f);
        String[] labels = new String[SPEEDS.length];
        int checked = 2;
        for (int i = 0; i < SPEEDS.length; i++) {
            labels[i] = fmtSpeed(SPEEDS[i]) + (SPEEDS[i] == 1f ? "  (normal)" : "");
            if (SPEEDS[i] == cur) checked = i;
        }
        new MaterialAlertDialogBuilder(this).setTitle("Velocidad")
                .setSingleChoiceItems(labels, checked, (d, i) -> {
                    prefs.edit().putFloat("speed", SPEEDS[i]).apply();
                    MainActivity a = MainActivity.instance;
                    if (a != null) {
                        a.applySettings();
                        a.setSpeed(SPEEDS[i]);
                    }
                    refresh();
                    d.dismiss();
                }).show();
    }

    private void chooseBgMode() {
        boolean pip = "pip".equals(prefs.getString("bg_mode", "audio"));
        String[] labels = {"Solo audio", "Ventana flotante con el video"};
        new MaterialAlertDialogBuilder(this).setTitle("Al salir de la app")
                .setSingleChoiceItems(labels, pip ? 1 : 0, (d, i) -> {
                    prefs.edit().putString("bg_mode", i == 1 ? "pip" : "audio").apply();
                    refresh();
                    d.dismiss();
                }).show();
    }

    private void chooseTimer() {
        String[] labels = new String[TIMER_MIN.length];
        for (int i = 0; i < TIMER_MIN.length; i++) {
            labels[i] = TIMER_MIN[i] == 0 ? "Desactivar" : TIMER_MIN[i] + " minutos";
        }
        new MaterialAlertDialogBuilder(this).setTitle("Pausar la reproducción después de")
                .setItems(labels, (d, i) -> {
                    PlaybackService.setSleepTimer(this, TIMER_MIN[i]);
                    getWindow().getDecorView().postDelayed(this::refresh, 300);
                }).show();
    }

    @SuppressLint("BatteryLife")
    private void openBattery() {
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

    private String version() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "";
        }
    }

    private void about() {
        new MaterialAlertDialogBuilder(this)
                .setTitle("RedPlus")
                .setMessage("Versión " + version() + "\n\nYouTube sin anuncios y en segundo plano.\n\nHecho por Zeus28")
                .setPositiveButton("OK", null)
                .show();
    }
}
