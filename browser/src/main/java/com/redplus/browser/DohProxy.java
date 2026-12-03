package com.redplus.browser;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Proxy HTTP local (127.0.0.1) que usa SOLO el WebView de este navegador.
 * Su unica funcion es resolver los nombres por DoH y conectar directo.
 * El trafico HTTPS pasa cifrado de punta a punta (tunel CONNECT): aqui no se
 * descifra, no se lee y no se guarda nada.
 */
final class DohProxy {

    private final ServerSocket server;
    private final ExecutorService pool = Executors.newCachedThreadPool();

    DohProxy() throws IOException {
        server = new ServerSocket();
        server.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 128);
        Thread t = new Thread(this::acceptLoop, "Shield-proxy");
        t.setDaemon(true);
        t.start();
    }

    int port() { return server.getLocalPort(); }

    private void acceptLoop() {
        while (!server.isClosed()) {
            try {
                Socket s = server.accept();
                pool.execute(() -> handle(s));
            } catch (IOException e) {
                if (server.isClosed()) return;
            }
        }
    }

    private void handle(Socket client) {
        Socket remote = null;
        try {
            client.setTcpNoDelay(true);
            BufferedInputStream cin = new BufferedInputStream(client.getInputStream());
            OutputStream cout = client.getOutputStream();
            String head = readHead(cin);
            if (head == null) { client.close(); return; }
            int eol = head.indexOf("\r\n");
            String first = eol >= 0 ? head.substring(0, eol) : head;
            String[] parts = first.split(" ");
            if (parts.length < 3) { client.close(); return; }

            if ("CONNECT".equalsIgnoreCase(parts[0])) {
                String hp = parts[1];
                int c = hp.lastIndexOf(':');
                String host = c > 0 ? hp.substring(0, c) : hp;
                int port = c > 0 ? Integer.parseInt(hp.substring(c + 1)) : 443;
                if (host.startsWith("[") && host.endsWith("]")) host = host.substring(1, host.length() - 1);
                try {
                    remote = connect(host, port);
                } catch (IOException e) {
                    cout.write("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                    cout.flush();
                    client.close();
                    return;
                }
                cout.write("HTTP/1.1 200 Connection Established\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                cout.flush();
                pipe(client, cin, remote);
            } else {
                // HTTP simple: "GET http://host/ruta HTTP/1.1"
                URI uri = URI.create(parts[1]);
                String host = uri.getHost();
                if (host == null) { client.close(); return; }
                int port = uri.getPort() > 0 ? uri.getPort() : 80;
                String path = uri.getRawPath() == null || uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
                if (uri.getRawQuery() != null) path += "?" + uri.getRawQuery();
                StringBuilder sb = new StringBuilder();
                sb.append(parts[0]).append(' ').append(path).append(' ').append(parts[2]).append("\r\n");
                for (String line : head.substring(eol + 2).split("\r\n")) {
                    if (line.isEmpty() || line.toLowerCase().startsWith("proxy-")) continue;
                    sb.append(line).append("\r\n");
                }
                sb.append("\r\n");
                remote = connect(host, port);
                remote.getOutputStream().write(sb.toString().getBytes(StandardCharsets.ISO_8859_1));
                pipe(client, cin, remote);
            }
        } catch (Exception e) {
            closeQuietly(client);
            closeQuietly(remote);
        }
    }

    private static Socket connect(String host, int port) throws IOException {
        InetAddress[] addrs = DohResolver.resolve(host);
        IOException last = new IOException("sin direcciones");
        for (InetAddress a : addrs) {
            Socket s = new Socket();
            try {
                s.connect(new InetSocketAddress(a, port), 8000);
                s.setTcpNoDelay(true);
                return s;
            } catch (IOException e) {
                last = e;
                closeQuietly(s);
            }
        }
        throw last;
    }

    private void pipe(Socket client, InputStream cin, Socket remote) throws IOException {
        final InputStream rin = remote.getInputStream();
        final OutputStream rout = remote.getOutputStream();
        final OutputStream cout = client.getOutputStream();
        pool.execute(() -> {
            copy(rin, cout);
            closeQuietly(client);
            closeQuietly(remote);
        });
        copy(cin, rout);
        closeQuietly(client);
        closeQuietly(remote);
    }

    private static void copy(InputStream in, OutputStream out) {
        byte[] buf = new byte[32 * 1024];
        try {
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                out.flush();
            }
        } catch (IOException ignored) {
        }
    }

    /** Lee la cabecera de la petición hasta la línea en blanco. */
    private static String readHead(InputStream in) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        int state = 0;
        while (o.size() < 32 * 1024) {
            int b = in.read();
            if (b < 0) return null;
            o.write(b);
            if (b == '\r' && (state == 0 || state == 2)) state++;
            else if (b == '\n' && (state == 1 || state == 3)) state++;
            else state = 0;
            if (state == 4) return o.toString("ISO-8859-1");
        }
        return null;
    }

    private static void closeQuietly(Socket s) {
        if (s == null) return;
        try { s.close(); } catch (IOException ignored) { }
    }
}
