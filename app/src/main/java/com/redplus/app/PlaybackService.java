package com.redplus.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.Icon;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import okhttp3.Request;
import okhttp3.Response;

/**
 * Servicio en primer plano que mantiene viva la reproducción con la pantalla apagada:
 * notificación con controles, controles en pantalla de bloqueo con carátula, WakeLock,
 * WifiLock, foco de audio, temporizador de apagado y pausa al desconectar audífonos.
 */
public class PlaybackService extends Service {

    static final String ACTION_TOGGLE = "com.redplus.app.TOGGLE";
    static final String ACTION_REWIND = "com.redplus.app.REWIND";
    static final String ACTION_FORWARD = "com.redplus.app.FORWARD";
    static final String ACTION_CLOSE = "com.redplus.app.CLOSE";
    static final String ACTION_STATE = "com.redplus.app.STATE";
    static final String ACTION_SLEEP = "com.redplus.app.SLEEP";
    static final String ACTION_NEXT = "com.redplus.app.NEXT";
    static final String ACTION_PREV = "com.redplus.app.PREV";

    private static final String CHANNEL = "playback";
    private static final int NOTIF_ID = 42;

    /** Momento (elapsedRealtime) en que se apagará la música; 0 = sin temporizador. */
    static volatile long sleepAt = 0;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService artExec = Executors.newSingleThreadExecutor();
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private AudioManager audioManager;
    private AudioFocusRequest focusRequest;
    private boolean hasAudioFocus;
    private boolean pausedByFocusLoss;
    private MediaSession session;
    private boolean playing;
    private boolean noisyRegistered;
    private String title = "RedPlus";
    private String author = "Hecho por Zeus28";
    private String videoId = "";
    private long duration, position;
    private Bitmap artwork;

    private final AudioManager.OnAudioFocusChangeListener focusListener = change -> {
        MainActivity a = MainActivity.instance;
        if (change == AudioManager.AUDIOFOCUS_LOSS) {
            hasAudioFocus = false;
            pausedByFocusLoss = false;
            if (a != null && playing) a.pause();
        } else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
                || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
            if (a != null && playing) {
                pausedByFocusLoss = true;
                a.pause();
            }
        } else if (change == AudioManager.AUDIOFOCUS_GAIN) {
            hasAudioFocus = true;
            if (pausedByFocusLoss) {
                pausedByFocusLoss = false;
                if (a != null) a.play();
            }
        }
    };

    private final BroadcastReceiver noisy = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            // Se desconectaron los audífonos / Bluetooth: pausamos para no sonar por el altavoz.
            pausedByFocusLoss = false;
            MainActivity a = MainActivity.instance;
            if (a != null) a.pause();
        }
    };

    private final Runnable sleepRunnable = () -> {
        sleepAt = 0;
        pausedByFocusLoss = false;
        MainActivity a = MainActivity.instance;
        if (a != null) {
            a.pause();
            a.onSleepTimerChanged();
        }
        refresh();
    };

    static void updateState(Context ctx, boolean playing, String title, String author, String id,
                            long duration, long position) {
        Intent i = new Intent(ctx, PlaybackService.class).setAction(ACTION_STATE)
                .putExtra("playing", playing).putExtra("title", title).putExtra("author", author)
                .putExtra("id", id).putExtra("duration", duration).putExtra("position", position);
        if (running) {
            send(ctx, i);
        } else if (playing) {
            // La notificación aparece solo cuando de verdad empieza a sonar algo.
            try { ctx.startForegroundService(i); } catch (Exception ignored) { }
        }
    }

    static void setSleepTimer(Context ctx, int minutes) {
        sleepAt = minutes > 0 ? SystemClock.elapsedRealtime() + minutes * 60_000L : 0;
        if (running) {
            send(ctx, new Intent(ctx, PlaybackService.class).setAction(ACTION_SLEEP).putExtra("minutes", minutes));
        }
        MainActivity a = MainActivity.instance;
        if (a != null) a.onSleepTimerChanged();
    }

    private static void send(Context ctx, Intent i) {
        try {
            ctx.startService(i);
        } catch (Exception ignored) {
        }
    }

    /** true mientras el servicio (y su notificación) existen. */
    static volatile boolean running;

    @Override
    public void onCreate() {
        super.onCreate();
        running = true;
        audioManager = (AudioManager) getSystemService(AUDIO_SERVICE);
        if (audioManager != null) {
            AudioAttributes attrs = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build();
            focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(attrs)
                    .setOnAudioFocusChangeListener(focusListener, handler)
                    .build();
        }

        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(CHANNEL, "Reproducción", NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);

        session = new MediaSession(this, "RedPlus");
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { act(MainActivity::play); }
            @Override public void onPause() { pausedByFocusLoss = false; act(MainActivity::pause); }
            @Override public void onStop() { pausedByFocusLoss = false; act(MainActivity::pause); }
            @Override public void onFastForward() { act(a -> a.seek(10)); }
            @Override public void onRewind() { act(a -> a.seek(-10)); }
            @Override public void onSkipToNext() { act(MainActivity::playNext); }
            @Override public void onSkipToPrevious() { act(MainActivity::playPrevious); }
            @Override public void onSeekTo(long pos) { act(a -> a.seekTo(pos / 1000.0)); }
        });
        session.setActive(true);
        updateSession();

        // Si el usuario programó el temporizador antes de iniciar la reproducción, se arma aquí.
        if (sleepAt > 0) {
            long delay = sleepAt - SystemClock.elapsedRealtime();
            if (delay > 0) handler.postDelayed(sleepRunnable, delay);
            else sleepAt = 0;
        }

        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } else {
            startForeground(NOTIF_ID, buildNotification());
        }
    }

    private interface Act { void run(MainActivity a); }

    private static void act(Act f) {
        MainActivity a = MainActivity.instance;
        if (a != null) f.run(a);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        if (ACTION_TOGGLE.equals(action)) {
            pausedByFocusLoss = false;
            act(MainActivity::togglePlay);
        } else if (ACTION_REWIND.equals(action)) {
            act(a -> a.seek(-10));
        } else if (ACTION_FORWARD.equals(action)) {
            act(a -> a.seek(10));
        } else if (ACTION_NEXT.equals(action)) {
            act(MainActivity::playNext);
        } else if (ACTION_PREV.equals(action)) {
            act(MainActivity::playPrevious);
        } else if (ACTION_CLOSE.equals(action)) {
            act(MainActivity::closeApp);
            stopSelf();
            return START_NOT_STICKY;
        } else if (ACTION_SLEEP.equals(action)) {
            int min = intent.getIntExtra("minutes", 0);
            handler.removeCallbacks(sleepRunnable);
            if (min > 0) {
                sleepAt = SystemClock.elapsedRealtime() + min * 60_000L;
                handler.postDelayed(sleepRunnable, min * 60_000L);
            } else {
                sleepAt = 0;
            }
            refresh();
        } else if (ACTION_STATE.equals(action)) {
            playing = intent.getBooleanExtra("playing", false);
            String t = intent.getStringExtra("title");
            if (t != null && !t.isEmpty()) title = t;
            String au = intent.getStringExtra("author");
            author = au != null && !au.isEmpty() ? au : "RedPlus";
            duration = intent.getLongExtra("duration", 0);
            position = intent.getLongExtra("position", 0);
            String id = intent.getStringExtra("id");
            if (id != null && !id.equals(videoId)) {
                videoId = id;
                artwork = null;
                if (!id.isEmpty()) loadArtwork(id);
            }
            setAudioFocus(playing);
            setLocks(playing);
            setNoisy(playing);
            refresh();
        }
        return START_NOT_STICKY;
    }

    private void setAudioFocus(boolean on) {
        if (audioManager == null || focusRequest == null) return;
        if (on) {
            if (!hasAudioFocus) {
                int res = audioManager.requestAudioFocus(focusRequest);
                hasAudioFocus = (res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED);
            }
            pausedByFocusLoss = false;
        } else if (hasAudioFocus && !pausedByFocusLoss) {
            audioManager.abandonAudioFocusRequest(focusRequest);
            hasAudioFocus = false;
        }
    }

    private void refresh() {
        updateSession();
        getSystemService(NotificationManager.class).notify(NOTIF_ID, buildNotification());
    }

    private void loadArtwork(final String id) {
        artExec.execute(() -> {
            Bitmap bmp = null;
            for (String q : new String[]{"hqdefault", "mqdefault"}) {
                try {
                    Request req = new Request.Builder()
                            .url("https://i.ytimg.com/vi/" + id + "/" + q + ".jpg")
                            .build();
                    try (Response r = App.http.newCall(req).execute()) {
                        if (r.isSuccessful() && r.body() != null) {
                            byte[] bytes = r.body().bytes();
                            BitmapFactory.Options opts = new BitmapFactory.Options();
                            opts.inJustDecodeBounds = true;
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
                            int sample = 1;
                            while (opts.outWidth / sample > 512 || opts.outHeight / sample > 512) sample *= 2;
                            opts.inJustDecodeBounds = false;
                            opts.inSampleSize = sample;
                            bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
                        }
                    }
                    if (bmp != null) break;
                } catch (Exception ignored) {
                }
            }
            final Bitmap result = bmp;
            handler.post(() -> {
                if (id.equals(videoId) && result != null) {
                    artwork = result;
                    refresh();
                }
            });
        });
    }

    private void setNoisy(boolean on) {
        if (on && !noisyRegistered) {
            IntentFilter f = new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(noisy, f, Context.RECEIVER_EXPORTED);
            else registerReceiver(noisy, f);
            noisyRegistered = true;
        } else if (!on && noisyRegistered) {
            unregisterReceiver(noisy);
            noisyRegistered = false;
        }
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
        MediaMetadata.Builder mb = new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, author);
        if (duration > 0) mb.putLong(MediaMetadata.METADATA_KEY_DURATION, duration);
        if (artwork != null) mb.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, artwork);
        session.setMetadata(mb.build());
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                        | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_STOP
                        | PlaybackState.ACTION_SEEK_TO | PlaybackState.ACTION_FAST_FORWARD
                        | PlaybackState.ACTION_REWIND | PlaybackState.ACTION_SKIP_TO_NEXT
                        | PlaybackState.ACTION_SKIP_TO_PREVIOUS)
                .setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED,
                        position, playing ? 1f : 0f)
                .build());
    }

    private Notification buildNotification() {
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), piFlags);

        String text;
        if (sleepAt > 0) {
            long min = Math.max(1, (sleepAt - SystemClock.elapsedRealtime() + 59_999) / 60_000);
            text = author + " · se pausa en " + min + " min";
        } else {
            text = author;
        }

        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_notif)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(open)
                .setOngoing(true)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(action(R.drawable.ic_skip_previous, "Anterior", ACTION_PREV, 1))
                .addAction(action(playing ? R.drawable.ic_pause : R.drawable.ic_play,
                        playing ? "Pausa" : "Reproducir", ACTION_TOGGLE, 2))
                .addAction(action(R.drawable.ic_skip_next, "Siguiente", ACTION_NEXT, 3))
                .addAction(action(R.drawable.ic_close, "Cerrar", ACTION_CLOSE, 4))
                .addAction(new Notification.Action.Builder(
                        Icon.createWithResource(this, R.drawable.ic_settings), "Ajustes",
                        PendingIntent.getActivity(this, 5, new Intent(this, SettingsActivity.class)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE)).build())
                .setStyle(new Notification.MediaStyle()
                        .setMediaSession(session.getSessionToken())
                        .setShowActionsInCompactView(0, 1, 2));
        if (artwork != null) b.setLargeIcon(artwork);
        return b.build();
    }

    private Notification.Action action(int icon, String label, String act, int req) {
        PendingIntent pi = PendingIntent.getService(this, req,
                new Intent(this, PlaybackService.class).setAction(act),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Action.Builder(Icon.createWithResource(this, icon), label, pi).build();
    }

    @Override
    public void onDestroy() {
        running = false;
        handler.removeCallbacksAndMessages(null);
        sleepAt = 0;
        pausedByFocusLoss = false;
        setAudioFocus(false);
        setLocks(false);
        setNoisy(false);
        artExec.shutdownNow();
        if (session != null) session.release();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
