package com.redplus.app;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.Locale;

/**
 * Reproductor con controles nativos. Por dentro usa un WebView invisible del que sólo se ve
 * la imagen del video; todos los botones, la barra de progreso y los gestos son nativos.
 */
public class PlayerView extends FrameLayout {

    interface Listener {
        void onMinimize();
        void onExpand();
        void onFullscreen();
        void onTogglePlay();
        void onSeek(double seconds);
        void onSeekBy(int seconds);
        default void onPrevious() { }
        default void onNext() { }
        default void onSpeed() { }
        default void onQuality() { }
        default void onRetry() { }
    }

    RedWebView web;
    private TextView errorText;
    private final FrameLayout controls;
    private final ImageView playBtn, prevBtn, nextBtn, fullBtn, downBtn;
    private final TextView speedBtn, qualityBtn;
    private final SeekBar seek;
    private final TextView time;
    private final ProgressBar buffering;
    private final ProgressBar miniProgress;
    private final TextView seekHint;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Listener listener;

    private boolean mini, fullscreen, playing, dragging;
    private long posMs, durMs;
    private final Runnable hideControls = () -> showControls(false);

    @SuppressLint("ClickableViewAccessibility")
    public PlayerView(Context c) {
        super(c);
        setBackgroundColor(Color.BLACK);

        web = new RedWebView(c);
        web.setBackgroundColor(Color.BLACK);
        addView(web, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Capa que recibe todos los toques: la página nunca se toca directamente.
        View touch = new View(c);
        addView(touch, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        buffering = new ProgressBar(c);
        buffering.setIndeterminateTintList(ColorStateList.valueOf(0xFFE50914));
        buffering.setVisibility(GONE);
        addView(buffering, new LayoutParams(dp(44), dp(44), Gravity.CENTER));

        seekHint = new TextView(c);
        seekHint.setTextColor(Color.WHITE);
        seekHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        seekHint.setPadding(dp(14), dp(8), dp(14), dp(8));
        GradientDrawable hb = new GradientDrawable();
        hb.setColor(0x99000000);
        hb.setCornerRadius(dp(20));
        seekHint.setBackground(hb);
        seekHint.setVisibility(GONE);
        addView(seekHint, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        // Mensaje cuando YouTube no deja reproducir (la página está oculta, así que lo mostramos nosotros).
        errorText = new TextView(c);
        errorText.setTextColor(Color.WHITE);
        errorText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        errorText.setGravity(Gravity.CENTER);
        errorText.setPadding(dp(24), dp(12), dp(24), dp(12));
        errorText.setBackgroundColor(0xE6000000);
        errorText.setVisibility(GONE);
        addView(errorText, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // ---- Controles ----
        controls = new FrameLayout(c);
        controls.setBackgroundColor(0x80000000);
        controls.setVisibility(GONE);
        addView(controls, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        downBtn = icon(R.drawable.ic_expand_more, 40);
        downBtn.setOnClickListener(v -> { if (listener != null) listener.onMinimize(); });
        LayoutParams dlp = new LayoutParams(dp(44), dp(44), Gravity.TOP | Gravity.START);
        dlp.setMargins(dp(6), dp(6), 0, 0);
        controls.addView(downBtn, dlp);

        LinearLayout topRight = new LinearLayout(c);
        topRight.setOrientation(LinearLayout.HORIZONTAL);
        topRight.setGravity(Gravity.CENTER_VERTICAL);
        speedBtn = chipBtn("1x");
        speedBtn.setOnClickListener(v -> { if (listener != null) listener.onSpeed(); poke(); });
        qualityBtn = chipBtn("Auto");
        qualityBtn.setOnClickListener(v -> { if (listener != null) listener.onQuality(); poke(); });
        topRight.addView(speedBtn);
        LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        qlp.setMarginStart(dp(6));
        topRight.addView(qualityBtn, qlp);
        LayoutParams trlp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
        trlp.setMargins(0, dp(10), dp(10), 0);
        controls.addView(topRight, trlp);

        LinearLayout center = new LinearLayout(c);
        center.setGravity(Gravity.CENTER);
        prevBtn = icon(R.drawable.ic_skip_previous, 40);
        prevBtn.setOnClickListener(v -> { if (listener != null) listener.onPrevious(); poke(); });
        ImageView rew = icon(R.drawable.ic_replay10, 40);
        rew.setOnClickListener(v -> { seekBy(-10); poke(); });
        playBtn = icon(R.drawable.ic_play, 60);
        playBtn.setOnClickListener(v -> { if (listener != null) listener.onTogglePlay(); poke(); });
        ImageView fwd = icon(R.drawable.ic_forward10, 40);
        fwd.setOnClickListener(v -> { seekBy(10); poke(); });
        nextBtn = icon(R.drawable.ic_skip_next, 40);
        nextBtn.setOnClickListener(v -> { if (listener != null) listener.onNext(); poke(); });

        center.addView(prevBtn, new LinearLayout.LayoutParams(dp(44), dp(44)));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(dp(44), dp(44));
        rlp.setMarginStart(dp(8));
        center.addView(rew, rlp);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(dp(64), dp(64));
        plp.setMargins(dp(16), 0, dp(16), 0);
        center.addView(playBtn, plp);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(dp(44), dp(44));
        flp.setMarginEnd(dp(8));
        center.addView(fwd, flp);
        center.addView(nextBtn, new LinearLayout.LayoutParams(dp(44), dp(44)));
        controls.addView(center, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        LinearLayout bottom = new LinearLayout(c);
        bottom.setGravity(Gravity.CENTER_VERTICAL);
        bottom.setPadding(dp(12), 0, dp(4), 0);
        time = new TextView(c);
        time.setTextColor(0xFFEEEEEE);
        time.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        time.setText("0:00 / 0:00");
        bottom.addView(time);
        seek = new SeekBar(c);
        seek.setProgressTintList(ColorStateList.valueOf(0xFFE50914));
        seek.setThumbTintList(ColorStateList.valueOf(0xFFE50914));
        seek.setProgressBackgroundTintList(ColorStateList.valueOf(0x66FFFFFF));
        seek.setMax(1000);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean user) {
                if (user && durMs > 0) time.setText(fmt(durMs * p / 1000) + " / " + fmt(durMs));
            }
            @Override public void onStartTrackingTouch(SeekBar s) { dragging = true; handler.removeCallbacks(hideControls); }
            @Override public void onStopTrackingTouch(SeekBar s) {
                dragging = false;
                if (listener != null && durMs > 0) listener.onSeek(durMs * s.getProgress() / 1000.0 / 1000.0);
                poke();
            }
        });
        bottom.addView(seek, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        fullBtn = icon(R.drawable.ic_fullscreen, 36);
        fullBtn.setOnClickListener(v -> { if (listener != null) listener.onFullscreen(); poke(); });
        bottom.addView(fullBtn, new LinearLayout.LayoutParams(dp(44), dp(44)));
        controls.addView(bottom, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(48), Gravity.BOTTOM));

        // Barra roja finita (visible en mini y cuando no hay controles).
        miniProgress = new ProgressBar(c, null, android.R.attr.progressBarStyleHorizontal);
        miniProgress.setMax(1000);
        miniProgress.setProgressTintList(ColorStateList.valueOf(0xFFE50914));
        miniProgress.setProgressBackgroundTintList(ColorStateList.valueOf(0x33FFFFFF));
        addView(miniProgress, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(2), Gravity.BOTTOM));

        final GestureDetector gd = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }

            @Override public boolean onSingleTapConfirmed(MotionEvent e) {
                if (mini) { if (listener != null) listener.onExpand(); }
                else if (errorText.getVisibility() == VISIBLE) { if (listener != null) listener.onRetry(); }
                else showControls(controls.getVisibility() != VISIBLE);
                return true;
            }

            @Override public boolean onDoubleTap(MotionEvent e) {
                if (mini) return false;
                seekBy(e.getX() < getWidth() / 2f ? -10 : 10);
                return true;
            }

            @Override public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
                // Deslizar hacia abajo minimiza, como en las apps de video.
                if (!mini && !fullscreen && e1 != null && e2.getY() - e1.getY() > dp(80) && Math.abs(vy) > Math.abs(vx)) {
                    if (listener != null) listener.onMinimize();
                    return true;
                }
                return false;
            }
        });
        touch.setOnTouchListener((v, e) -> gd.onTouchEvent(e));
    }

    void setListener(Listener l) { listener = l; }

    /** Tamaño fijo del WebView (0 = ocupa todo) y escala con la que se dibuja. */
    void setWebFrame(int w, int h, float sx, float sy) {
        int lw = w > 0 ? w : ViewGroup.LayoutParams.MATCH_PARENT;
        int lh = h > 0 ? h : ViewGroup.LayoutParams.MATCH_PARENT;
        ViewGroup.LayoutParams lp = web.getLayoutParams();
        if (lp.width != lw || lp.height != lh) {
            lp.width = lw;
            lp.height = lh;
            web.setLayoutParams(lp);
        }
        web.setPivotX(0);
        web.setPivotY(0);
        web.setScaleX(sx);
        web.setScaleY(sy);
    }

    /** Cambia el WebView por uno nuevo (si el proceso del reproductor se cayó). */
    RedWebView recreateWeb() {
        RedWebView old = web;
        removeView(old);
        try { old.destroy(); } catch (Exception ignored) { }
        web = new RedWebView(getContext());
        web.setBackgroundColor(Color.BLACK);
        addView(web, 0, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return web;
    }

    private void seekBy(int s) {
        if (listener != null) listener.onSeekBy(s);
        seekHint.setText(s < 0 ? "« 10 s" : "10 s »");
        seekHint.setVisibility(VISIBLE);
        handler.removeCallbacks(hideHint);
        handler.postDelayed(hideHint, 700);
    }

    private void hideHintNow() { seekHint.setVisibility(GONE); }
    private final Runnable hideHint = this::hideHintNow;

    /** En modo mini el reproductor queda detrás de la lista: no recibe toques. */
    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        return !mini && super.dispatchTouchEvent(ev);
    }

    void setMode(boolean mini, boolean fullscreen) {
        this.mini = mini;
        this.fullscreen = fullscreen;
        if (mini) showControls(false);
        fullBtn.setImageResource(fullscreen ? R.drawable.ic_fullscreen_exit : R.drawable.ic_fullscreen);
        downBtn.setVisibility(fullscreen ? GONE : VISIBLE);
        miniProgress.setVisibility(controls.getVisibility() == VISIBLE ? GONE : VISIBLE);
    }

    void showControls(boolean show) {
        if (mini) show = false;
        controls.setVisibility(show ? VISIBLE : GONE);
        miniProgress.setVisibility(show ? GONE : VISIBLE);
        handler.removeCallbacks(hideControls);
        if (show && playing) handler.postDelayed(hideControls, 3000);
    }

    private void poke() {
        handler.removeCallbacks(hideControls);
        if (playing) handler.postDelayed(hideControls, 3000);
    }

    void onTick(long pos, long dur, boolean isPlaying, boolean isBuffering) {
        if (dur > 0 && errorText.getVisibility() == VISIBLE) hideError();
        posMs = pos;
        durMs = dur;
        playBtn.setImageResource(isPlaying ? R.drawable.ic_pause : R.drawable.ic_play);
        if (playing != isPlaying) {
            playing = isPlaying;
            if (isPlaying && controls.getVisibility() == VISIBLE) poke();
            if (!isPlaying) handler.removeCallbacks(hideControls);
        }
        buffering.setVisibility(isBuffering && !mini ? VISIBLE : GONE);
        int p = dur > 0 ? (int) (pos * 1000 / dur) : 0;
        miniProgress.setProgress(p);
        if (!dragging) {
            seek.setProgress(p);
            time.setText(fmt(pos) + " / " + fmt(dur));
        }
    }

    void showError(String msg) {
        errorText.setText(msg + "\n\nToca para reintentar");
        errorText.setVisibility(VISIBLE);
        buffering.setVisibility(GONE);
        showControls(false);
    }

    void hideError() { errorText.setVisibility(GONE); }

    void reset() {
        hideError();
        playing = false;
        playBtn.setImageResource(R.drawable.ic_play);
        onTick(0, 0, false, true);
        showControls(false);
    }

    boolean isPlaying() { return playing; }

    long position() { return posMs; }

    void setSpeedLabel(String label) {
        if (speedBtn != null) speedBtn.setText(label);
    }

    void setQualityLabel(String label) {
        if (qualityBtn != null) qualityBtn.setText(label);
    }

    void setNavState(boolean hasPrev, boolean hasNext) {
        if (prevBtn != null) prevBtn.setAlpha(hasPrev ? 1f : 0.4f);
        if (nextBtn != null) nextBtn.setAlpha(hasNext ? 1f : 0.4f);
    }

    private TextView chipBtn(String text) {
        TextView t = new TextView(getContext());
        t.setText(text);
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        t.setPadding(dp(10), dp(4), dp(10), dp(4));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0x99000000);
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), 0x44FFFFFF);
        t.setBackground(bg);
        return t;
    }

    private ImageView icon(int res, int sizeDp) {
        ImageView i = new ImageView(getContext());
        i.setImageResource(res);
        i.setColorFilter(Color.WHITE);
        int pad = Math.max(dp(6), dp(sizeDp) / 6);
        i.setPadding(pad, pad, pad, pad);
        TypedValue tv = new TypedValue();
        getContext().getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true);
        i.setBackgroundResource(tv.resourceId);
        return i;
    }

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    static String fmt(long ms) {
        long s = Math.max(0, ms / 1000);
        long h = s / 3600, m = (s % 3600) / 60, sec = s % 60;
        return h > 0 ? String.format(Locale.US, "%d:%02d:%02d", h, m, sec) : String.format(Locale.US, "%d:%02d", m, sec);
    }
}
