package com.redplus.app;

import android.content.Context;
import android.view.View;
import android.webkit.WebView;

/**
 * WebView que nunca se entera de que la app está en segundo plano o la pantalla apagada.
 *
 * Cuando la actividad deja de verse, Android llama onWindowVisibilityChanged(INVISIBLE / GONE)
 * y el motor de Chrome pausa los videos. Aquí le decimos siempre "VISIBLE",
 * así el audio sigue sonando con la pantalla apagada.
 */
public class RedWebView extends WebView {

    public RedWebView(Context context) {
        super(context);
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(View.VISIBLE);
    }
}
