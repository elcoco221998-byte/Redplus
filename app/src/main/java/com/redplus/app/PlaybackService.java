package com.redplus.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

/**
 * Servicio en primer plano que mantiene viva la reproducción con la pantalla apagada:
 * - notificación persistente con controles (play/pausa, cerrar)
 * - WakeLock parcial para que la CPU no se duerma
 * - WifiLock para que el Wi-Fi no se apague
 * - MediaSession para controles en pantalla de bloqueo y audífonos
 */
public class PlaybackService extends Service {

    static final String ACTION_TOGGLE = "com.redplus.app.TOGGLE";
    static final String ACTION_CLOSE = "com.redplus.app.CLOSE";
    static final String ACTION_STATE = "com.redplus.app.STATE";

    private static final String CHANNEL = "playback";
    private static final int NOTIF_ID = 42;

    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private MediaSession session;
    private boolean playing;
    private String title = "YouTube sin anuncios";

    static void updateState(Context ctx, boolean playing, String title) {
        Intent i = new Intent(ctx, PlaybackService.class).setAction(ACTION_STATE)
                .putExtra("playing", playing).putExtra("title", title);
        try {
            ctx.startService(i);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(CHANNEL, "Reproducción", NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);

        session = new MediaSession(this, "RedPlus");
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { MainActivity a = MainActivity.instance; if (a != null) a.play(); }
            @Override public void onPause() { MainActivity a = MainActivity.instance; if (a != null) a.pause(); }
            @Override public void onStop() { MainActivity a = MainActivity.instance; if (a != null) a.pause(); }
        });
        session.setActive(true);
        updateSession();

        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } else {
            startForeground(NOTIF_ID, buildNotification());
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        MainActivity a = MainActivity.instance;
        if (ACTION_TOGGLE.equals(action)) {
            if (a != null) a.togglePlay();
        } else if (ACTION_CLOSE.equals(action)) {
            if (a != null) a.closeApp();
            stopSelf();
            return START_NOT_STICKY;
        } else if (ACTION_STATE.equals(action)) {
            playing = intent.getBooleanExtra("playing", false);
            String t = intent.getStringExtra("title");
            if (t != null && !t.isEmpty()) title = t;
            setLocks(playing);
            updateSession();
            getSystemService(NotificationManager.class).notify(NOTIF_ID, buildNotification());
        }
        return START_NOT_STICKY;
    }

    private void setLocks(boolean on) {
        if (on) {
            if (wakeLock == null) {
                PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RedPlus:playback");
                wakeLock.setReferenceCounted(false);
            }
            if (!wakeLock.isHeld()) wakeLock.acquire();
            if (wifiLock == null) {
                WifiManager wm = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
                if (wm != null) {
                    int mode = Build.VERSION.SDK_INT >= 29
                            ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                            : WifiManager.WIFI_MODE_FULL_HIGH_PERF;
                    wifiLock = wm.createWifiLock(mode, "RedPlus:wifi");
                    wifiLock.setReferenceCounted(false);
                }
            }
            if (wifiLock != null && !wifiLock.isHeld()) wifiLock.acquire();
        } else {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
            if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
        }
    }

    private void updateSession() {
        session.setMetadata(new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "RedPlus")
                .build());
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                        | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_STOP)
                .setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED,
                        PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
                .build());
    }

    private Notification buildNotification() {
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), piFlags);
        PendingIntent toggle = PendingIntent.getService(this, 1,
                new Intent(this, PlaybackService.class).setAction(ACTION_TOGGLE), piFlags);
        PendingIntent close = PendingIntent.getService(this, 2,
                new Intent(this, PlaybackService.class).setAction(ACTION_CLOSE), piFlags);

        Notification.Action toggleAction = new Notification.Action.Builder(
                android.graphics.drawable.Icon.createWithResource(this, playing ? R.drawable.ic_pause : R.drawable.ic_play),
                playing ? "Pausa" : "Reproducir", toggle).build();
        Notification.Action closeAction = new Notification.Action.Builder(
                android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_close),
                "Cerrar", close).build();

        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_notif)
                .setContentTitle(title)
                .setContentText(playing ? "Reproduciendo en segundo plano" : "RedPlus listo")
                .setContentIntent(open)
                .setOngoing(true)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(toggleAction)
                .addAction(closeAction)
                .setStyle(new Notification.MediaStyle()
                        .setMediaSession(session.getSessionToken())
                        .setShowActionsInCompactView(0, 1))
                .build();
    }

    @Override
    public void onDestroy() {
        setLocks(false);
        if (session != null) session.release();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
