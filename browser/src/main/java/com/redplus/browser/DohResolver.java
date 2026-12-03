package com.redplus.browser;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Resolutor DNS del navegador por DNS-over-HTTPS.
 *
 * Sin esto, el nombre de cada sitio que visitas viaja en claro al DNS de tu
 * operadora, que puede registrarlo y venderlo: la huella del navegador no es
 * el unico rastro. Con DoH la consulta va cifrada al servidor que elijas.
 * Solo afecta a este navegador, no al resto del telefono (no es una VPN).
 */
final class DohResolver {

    /** Servidor DoH en uso. Lo fija el navegador desde los ajustes. */
    static volatile String dohUrl = Prefs.DEFAULT_DOH;
    private static final int MIN_TTL = 30, MAX_TTL = 600;

    private static final class CacheItem {
        final InetAddress[] addrs;
        final long expires;
        CacheItem(InetAddress[] a, long e) { addrs = a; expires = e; }
    }

    private static final Map<String, CacheItem> cache = new LinkedHashMap<String, CacheItem>(256, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, CacheItem> eldest) { return size() > 1000; }
    };

    private DohResolver() {}

    static InetAddress[] resolve(String host) throws UnknownHostException {
        host = host.toLowerCase();
        if (isIpLiteral(host)) return InetAddress.getAllByName(host);
        long now = System.currentTimeMillis();
        synchronized (cache) {
            CacheItem e = cache.get(host);
            if (e != null && e.expires > now) {
                if (e.addrs.length == 0) throw new UnknownHostException(host + " no resuelto");
                return e.addrs;
            }
        }

        Result r;
        try {
            r = query(host, 1);                 // A
            if (r.addrs.isEmpty() && !r.blocked) {
                Result r6 = query(host, 28);    // AAAA
                if (!r6.addrs.isEmpty() || r6.blocked) r = r6;
            }
        } catch (IOException ex) {
            // El servidor DoH no responde (sin internet, red cautiva...):
            // se usa el DNS del sistema para no dejar al navegador sin red.
            return InetAddress.getAllByName(host);
        }

        if (r.blocked || r.addrs.isEmpty()) {
            // El servidor DoH dice que no existe o lo tiene bloqueado.
            put(host, new InetAddress[0], r.ttl);
            throw new UnknownHostException(host + " no resuelto");
        }
        InetAddress[] out = r.addrs.toArray(new InetAddress[0]);
        put(host, out, r.ttl);
        return out;
    }

    private static void put(String host, InetAddress[] a, int ttl) {
        int t = Math.max(MIN_TTL, Math.min(MAX_TTL, ttl));
        synchronized (cache) {
            cache.put(host, new CacheItem(a, System.currentTimeMillis() + t * 1000L));
        }
    }

    private static final class Result {
        final List<InetAddress> addrs = new ArrayList<>();
        boolean blocked;
        int ttl = MAX_TTL;
    }

    private static Result query(String host, int type) throws IOException {
        byte[] q = buildQuery(host, type);
        String b64 = Base64.getUrlEncoder().withoutPadding().encodeToString(q);
        HttpURLConnection c = (HttpURLConnection) new URL(dohUrl + "?dns=" + b64).openConnection();
        c.setConnectTimeout(5000);
        c.setReadTimeout(5000);
        c.setRequestProperty("Accept", "application/dns-message");
        try {
            if (c.getResponseCode() != 200) throw new IOException("DoH HTTP " + c.getResponseCode());
            try (InputStream in = c.getInputStream()) {
                return parse(readAll(in), type);
            }
        } finally {
            c.disconnect();
        }
    }

    private static byte[] buildQuery(String host, int type) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(0); o.write(0);          // id
        o.write(1); o.write(0);          // RD
        o.write(0); o.write(1);          // QDCOUNT
        for (int i = 0; i < 6; i++) o.write(0);
        for (String label : host.split("\\.")) {
            if (label.isEmpty()) continue;
            byte[] b = label.getBytes();
            o.write(b.length);
            o.write(b, 0, b.length);
        }
        o.write(0);
        o.write(type >> 8); o.write(type);
        o.write(0); o.write(1);          // IN
        return o.toByteArray();
    }

    private static Result parse(byte[] m, int wanted) throws IOException {
        Result r = new Result();
        if (m.length < 12) throw new IOException("respuesta corta");
        int rcode = m[3] & 0x0F;
        if (rcode == 3) { r.blocked = true; r.ttl = 60; return r; }   // NXDOMAIN
        if (rcode != 0) throw new IOException("rcode " + rcode);
        int qd = u16(m, 4), an = u16(m, 6);
        int p = 12;
        for (int i = 0; i < qd; i++) p = skipName(m, p) + 4;
        boolean sawZero = false;
        for (int i = 0; i < an; i++) {
            p = skipName(m, p);
            int type = u16(m, p);
            int ttl = (int) (((m[p + 4] & 0xFFL) << 24) | ((m[p + 5] & 0xFF) << 16) | ((m[p + 6] & 0xFF) << 8) | (m[p + 7] & 0xFF));
            int len = u16(m, p + 8);
            p += 10;
            if (type == wanted && (len == 4 || len == 16)) {
                byte[] ip = new byte[len];
                System.arraycopy(m, p, ip, 0, len);
                boolean zero = true;
                for (byte b : ip) if (b != 0) { zero = false; break; }
                if (zero) sawZero = true;      // 0.0.0.0 / :: = bloqueado por el servidor DoH
                else r.addrs.add(InetAddress.getByAddress(ip));
                r.ttl = Math.min(r.ttl, ttl);
            }
            p += len;
        }
        if (sawZero && r.addrs.isEmpty()) r.blocked = true;
        return r;
    }

    private static int skipName(byte[] m, int p) {
        while (p < m.length) {
            int len = m[p] & 0xFF;
            if (len == 0) return p + 1;
            if ((len & 0xC0) == 0xC0) return p + 2;
            p += len + 1;
        }
        return p;
    }

    private static int u16(byte[] b, int o) { return ((b[o] & 0xFF) << 8) | (b[o + 1] & 0xFF); }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
        return o.toByteArray();
    }

    private static boolean isIpLiteral(String h) {
        return h.matches("[0-9.]+") || h.contains(":");
    }
}
