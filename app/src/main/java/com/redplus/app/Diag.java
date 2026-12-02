package com.redplus.app;

import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;

/** Registro interno corto del reproductor (oculto: pulsación larga en Ajustes > Acerca de). */
final class Diag {
    private static final ArrayDeque<String> LINES = new ArrayDeque<>();
    private static final SimpleDateFormat FMT = new SimpleDateFormat("HH:mm:ss", Locale.US);

    private Diag() {}

    static synchronized void log(String msg) {
        LINES.addLast(FMT.format(new Date()) + " " + msg);
        while (LINES.size() > 120) LINES.removeFirst();
    }

    static synchronized String dump() {
        StringBuilder sb = new StringBuilder();
        for (String l : LINES) sb.append(l).append('\n');
        return sb.toString();
    }
}
