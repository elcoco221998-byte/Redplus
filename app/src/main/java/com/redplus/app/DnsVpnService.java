package com.redplus.app;

import android.content.Intent;
import android.net.VpnService;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.util.Base64;
import android.util.Log;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * "VPN" local que SOLO intercepta las consultas DNS del teléfono y las envía cifradas
 * (DNS-over-TLS) a NextDNS: 4e68f6.dns.nextdns.io
 *
 * El resto del tráfico NO pasa por aquí (sólo se enruta la IP del DNS virtual),
 * así que no afecta la velocidad de internet.
 */
public class DnsVpnService extends VpnService {

    static final String ACTION_START = "com.redplus.app.DNS_START";
    static final String ACTION_STOP = "com.redplus.app.DNS_STOP";

    static final String NEXTDNS_HOST = "4e68f6.dns.nextdns.io";
    /** IPs anycast de NextDNS (no hace falta DNS para encontrarlas). */
    private static final byte[][] NEXTDNS_IPS = {
            {45, 90, 28, 0},
            {45, 90, 30, 0},
    };

    private static final String TAG = "RedPlusDNS";
    private static final String VPN_ADDRESS = "10.111.222.1";
    private static final String VPN_DNS = "10.111.222.2";
    private static final long CACHE_TTL_MS = 60_000;

    private ParcelFileDescriptor tun;
    private Thread reader;
    private ExecutorService workers;
    private volatile boolean running;
    private FileOutputStream tunOut;

    private final ThreadLocal<SSLSocket> connection = new ThreadLocal<>();
    private final Map<String, CacheEntry> cache = new LinkedHashMap<String, CacheEntry>(256, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, CacheEntry> eldest) {
            return size() > 500;
        }
    };

    private static final class CacheEntry {
        final byte[] response;
        final long expires;

        CacheEntry(byte[] r, long e) {
            response = r;
            expires = e;
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            shutdown();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!running) start();
        return START_STICKY;
    }

    private void start() {
        try {
            Builder b = new Builder()
                    .setSession("RedPlus DNS (NextDNS)")
                    .addAddress(VPN_ADDRESS, 32)
                    .addDnsServer(VPN_DNS)
                    .addRoute(VPN_DNS, 32)
                    .setMtu(1500);
            if (Build.VERSION.SDK_INT >= 29) {
                b.setBlocking(true);
                b.setMetered(false);
            }
            tun = b.establish();
        } catch (Exception e) {
            Log.e(TAG, "No se pudo iniciar", e);
            tun = null;
        }
        if (tun == null) {
            stopSelf();
            return;
        }
        running = true;
        tunOut = new FileOutputStream(tun.getFileDescriptor());
        workers = Executors.newFixedThreadPool(4);
        reader = new Thread(this::readLoop, "RedPlusDNS-reader");
        reader.start();
    }

    private void readLoop() {
        FileInputStream in = new FileInputStream(tun.getFileDescriptor());
        byte[] buf = new byte[32767];
        while (running) {
            int n;
            try {
                n = in.read(buf);
            } catch (IOException e) {
                if (running) Log.w(TAG, "read", e);
                break;
            }
            if (n <= 0) {
                try {
                    Thread.sleep(10);
                } catch (InterruptedException e) {
                    break;
                }
                continue;
            }
            handlePacket(buf, n);
        }
    }

    private void handlePacket(byte[] buf, int len) {
        if (len < 28) return;
        int version = (buf[0] >> 4) & 0xF;
        if (version != 4) return;
        int ihl = (buf[0] & 0xF) * 4;
        int proto = buf[9] & 0xFF;
        if (proto != 17 || len < ihl + 8) return; // sólo UDP

        int srcPort = u16(buf, ihl);
        int dstPort = u16(buf, ihl + 2);
        if (dstPort != 53) return;
        int udpLen = u16(buf, ihl + 4);
        int payloadLen = Math.min(udpLen - 8, len - ihl - 8);
        if (payloadLen < 12) return;

        final byte[] query = new byte[payloadLen];
        System.arraycopy(buf, ihl + 8, query, 0, payloadLen);
        final byte[] srcIp = new byte[4];
        final byte[] dstIp = new byte[4];
        System.arraycopy(buf, 12, srcIp, 0, 4);
        System.arraycopy(buf, 16, dstIp, 0, 4);

        try {
            workers.execute(() -> {
                byte[] resp = resolve(query);
                if (resp == null) resp = servFail(query);
                byte[] packet = buildUdpPacket(dstIp, srcIp, 53, srcPort, resp);
                synchronized (this) {
                    try {
                        if (running) tunOut.write(packet);
                    } catch (IOException e) {
                        Log.w(TAG, "write", e);
                    }
                }
            });
        } catch (Exception ignored) {
            // pool cerrado
        }
    }

    // ---------------- DNS-over-TLS hacia NextDNS ----------------

    private byte[] resolve(byte[] query) {
        String key = Base64.encodeToString(query, 2, query.length - 2, Base64.NO_WRAP);
        long now = System.currentTimeMillis();
        synchronized (cache) {
            CacheEntry e = cache.get(key);
            if (e != null && e.expires > now) {
                byte[] r = e.response.clone();
                r[0] = query[0];
                r[1] = query[1];
                return r;
            }
        }
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                SSLSocket s = getConnection(attempt);
                DataOutputStream out = new DataOutputStream(s.getOutputStream());
                byte[] msg = new byte[query.length + 2];
                msg[0] = (byte) (query.length >> 8);
                msg[1] = (byte) query.length;
                System.arraycopy(query, 0, msg, 2, query.length);
                out.write(msg);
                out.flush();
                DataInputStream in = new DataInputStream(s.getInputStream());
                int rlen = in.readUnsignedShort();
                byte[] resp = new byte[rlen];
                in.readFully(resp);
                if (rlen >= 12) {
                    int rcode = resp[3] & 0x0F;
                    if (rcode == 0 || rcode == 3) {
                        synchronized (cache) {
                            cache.put(key, new CacheEntry(resp.clone(), now + CACHE_TTL_MS));
                        }
                    }
                }
                return resp;
            } catch (IOException e) {
                closeConnection();
            }
        }
        return null;
    }

    private SSLSocket getConnection(int attempt) throws IOException {
        SSLSocket s = connection.get();
        if (s != null && !s.isClosed()) return s;
        byte[] ip = NEXTDNS_IPS[attempt % NEXTDNS_IPS.length];
        Socket raw = new Socket();
        // protect(): este socket sale directo a internet, no vuelve a entrar en la VPN.
        if (!protect(raw)) {
            raw.close();
            throw new IOException("protect failed");
        }
        raw.connect(new InetSocketAddress(InetAddress.getByAddress(NEXTDNS_HOST, ip), 853), 5000);
        raw.setSoTimeout(6000);
        SSLSocket ssl = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault())
                .createSocket(raw, NEXTDNS_HOST, 853, true);
        ssl.startHandshake();
        if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(NEXTDNS_HOST, ssl.getSession())) {
            ssl.close();
            throw new IOException("certificado inválido");
        }
        connection.set(ssl);
        return ssl;
    }

    private void closeConnection() {
        SSLSocket s = connection.get();
        connection.remove();
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }

    // ---------------- Construcción de paquetes ----------------

    private static byte[] servFail(byte[] q) {
        byte[] r = q.clone();
        r[2] = (byte) (0x80 | (q[2] & 0x01)); // QR=1, conserva RD
        r[3] = (byte) 0x82;                    // RA=1, RCODE=SERVFAIL
        return r;
    }

    private static byte[] buildUdpPacket(byte[] src, byte[] dst, int srcPort, int dstPort, byte[] payload) {
        int total = 20 + 8 + payload.length;
        byte[] p = new byte[total];
        p[0] = 0x45;
        p[2] = (byte) (total >> 8);
        p[3] = (byte) total;
        p[6] = 0x40; // Don't fragment
        p[8] = 64;   // TTL
        p[9] = 17;   // UDP
        System.arraycopy(src, 0, p, 12, 4);
        System.arraycopy(dst, 0, p, 16, 4);
        int sum = 0;
        for (int i = 0; i < 20; i += 2) sum += u16(p, i);
        while ((sum >> 16) != 0) sum = (sum & 0xFFFF) + (sum >> 16);
        sum = ~sum & 0xFFFF;
        p[10] = (byte) (sum >> 8);
        p[11] = (byte) sum;
        p[20] = (byte) (srcPort >> 8);
        p[21] = (byte) srcPort;
        p[22] = (byte) (dstPort >> 8);
        p[23] = (byte) dstPort;
        int udpLen = 8 + payload.length;
        p[24] = (byte) (udpLen >> 8);
        p[25] = (byte) udpLen;
        // checksum UDP = 0 (opcional en IPv4)
        System.arraycopy(payload, 0, p, 28, payload.length);
        return p;
    }

    private static int u16(byte[] b, int off) {
        return ((b[off] & 0xFF) << 8) | (b[off + 1] & 0xFF);
    }

    // ---------------- Ciclo de vida ----------------

    private void shutdown() {
        running = false;
        if (workers != null) workers.shutdownNow();
        if (reader != null) reader.interrupt();
        try {
            if (tun != null) tun.close();
        } catch (IOException ignored) {
        }
        tun = null;
    }

    @Override
    public void onRevoke() {
        shutdown();
        stopSelf();
        super.onRevoke();
    }

    @Override
    public void onDestroy() {
        shutdown();
        super.onDestroy();
    }
}
