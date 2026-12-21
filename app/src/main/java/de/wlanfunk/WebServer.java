package de.wlanfunk;

import java.io.BufferedInputStream;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

/** Kleiner Webserver: Startseite ueber HTTP, Funkseite und Vermittlung ueber HTTPS. */
final class WebServer {
    static final int HTTP = 8080, HTTPS = 8443;
    private static final int MAX_BODY = 64 * 1024;

    final Rooms rooms = new Rooms();
    private final byte[] page, landing;
    private final ServerSocket http = new ServerSocket(), https;
    private final Set<Socket> open = ConcurrentHashMap.newKeySet();
    private final ExecutorService pool =
            new ThreadPoolExecutor(0, 120, 30, TimeUnit.SECONDS, new SynchronousQueue<>());

    WebServer(File keyFile, byte[] page, byte[] landing) throws IOException, GeneralSecurityException {
        this.page = page;
        this.landing = landing;
        https = Certificate.context(keyFile).getServerSocketFactory().createServerSocket();
        try {
            http.setReuseAddress(true);
            https.setReuseAddress(true);
            http.bind(new InetSocketAddress(HTTP));
            https.bind(new InetSocketAddress(HTTPS));
        } catch (IOException e) {
            stop();
            throw e;
        }
        new Thread(() -> accept(http), "http").start();
        new Thread(() -> accept(https), "https").start();
    }

    /** Gibt die Ports sofort frei; offene Verbindungen enden im Hintergrund, weil TLS dabei noch sendet. */
    void stop() {
        close(http);
        close(https);
        pool.shutdownNow();
        new Thread(() -> {
            for (Socket s : open) close(s);
        }, "server-ende").start();
    }

    private static void close(Closeable c) {
        try {
            c.close();
        } catch (IOException ignored) {
            // wird ohnehin verworfen
        }
    }

    private void accept(ServerSocket server) {
        while (!server.isClosed()) {
            Socket s;
            try {
                s = server.accept();
            } catch (IOException e) {
                LockSupport.parkNanos(50_000_000); // etwa zu viele offene Verbindungen
                continue;
            }
            InetAddress a = s.getInetAddress();
            // Nur das eigene Netz, nichts aus dem Internet
            if (!a.isLoopbackAddress() && !a.isSiteLocalAddress() && !a.isLinkLocalAddress()) {
                close(s);
                continue;
            }
            open.add(s);
            try {
                pool.execute(() -> serve(s, server == http && !a.isLoopbackAddress()));
            } catch (RejectedExecutionException e) {
                open.remove(s);
                close(s);
            }
        }
    }

    private void serve(Socket s, boolean insecure) {
        try {
            s.setSoTimeout(30_000);
            s.setTcpNoDelay(true);
            InputStream in = new BufferedInputStream(s.getInputStream());
            OutputStream out = s.getOutputStream();
            while (handle(in, out, insecure)) { /* naechste Anfrage derselben Verbindung */ }
        } catch (IOException | InterruptedException | RuntimeException ignored) {
            // Verbindung beendet oder ungueltige Anfrage
        } finally {
            open.remove(s);
            close(s);
        }
    }

    private boolean handle(InputStream in, OutputStream out, boolean insecure) throws IOException, InterruptedException {
        String request = line(in);
        if (request == null) return false;
        String[] parts = request.split(" ");
        if (parts.length != 3) return false;
        int length = 0;
        boolean keep = true;
        String h;
        for (int i = 0; (h = line(in)) != null && !h.isEmpty(); i++) {
            if (i > 100) return false;
            String l = h.toLowerCase(Locale.ROOT);
            if (l.startsWith("content-length:")) length = Integer.parseInt(l.substring(15).trim());
            if (l.startsWith("connection:") && l.contains("close")) keep = false;
        }
        if (length < 0 || length > MAX_BODY) return false;
        byte[] body = new byte[length];
        for (int n = 0; n < length; ) {
            int r = in.read(body, n, length - n);
            if (r < 0) return false;
            n += r;
        }
        int q = parts[1].indexOf('?');
        String path = q < 0 ? parts[1] : parts[1].substring(0, q);
        Map<String, String> args = q < 0 ? new HashMap<>() : query(parts[1].substring(q + 1));
        String token = args.getOrDefault("token", "");
        boolean post = parts[0].equals("POST");

        if (path.equals("/") && !post) {
            reply(out, 200, "text/html", insecure ? landing : page);
        } else if (insecure) {
            reply(out, 404, "text/plain", new byte[0]);
        } else if (path.equals("/join") && post) {
            int channel = Math.max(1, Math.min(16, Integer.parseInt(args.getOrDefault("channel", "1"))));
            json(out, rooms.join(channel, args.getOrDefault("name", "")), 503);
        } else if (path.equals("/poll") && post) {
            json(out, rooms.poll(token), 410);
        } else if (path.equals("/send") && post) {
            boolean ok = rooms.send(token, Integer.parseInt(args.getOrDefault("to", "0")),
                    new String(body, StandardCharsets.UTF_8));
            json(out, ok ? "{}" : null, 410);
        } else if (path.equals("/leave") && post) {
            rooms.leave(token);
            json(out, "{}", 200);
        } else {
            reply(out, 404, "text/plain", new byte[0]);
        }
        return keep;
    }

    private static void json(OutputStream out, String json, int errorCode) throws IOException {
        reply(out, json == null ? errorCode : 200, "application/json",
                (json == null ? "{}" : json).getBytes(StandardCharsets.UTF_8));
    }

    private static void reply(OutputStream out, int code, String type, byte[] body) throws IOException {
        byte[] head = ("HTTP/1.1 " + code + " X\r\nContent-Type: " + type + "; charset=utf-8\r\nContent-Length: "
                + body.length + "\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\n"
                + "X-Frame-Options: DENY\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
        byte[] all = new byte[head.length + body.length];
        System.arraycopy(head, 0, all, 0, head.length);
        System.arraycopy(body, 0, all, head.length, body.length);
        out.write(all);
        out.flush();
    }

    private static String line(InputStream in) throws IOException {
        StringBuilder b = new StringBuilder();
        for (int c; (c = in.read()) >= 0; ) {
            if (c == '\n') return b.toString();
            if (c != '\r') b.append((char) c);
            if (b.length() > 8192) throw new IOException("Zeile zu lang");
        }
        return null;
    }

    private static Map<String, String> query(String s) throws IOException {
        Map<String, String> m = new HashMap<>();
        for (String p : s.split("&")) {
            int e = p.indexOf('=');
            if (e > 0) m.put(p.substring(0, e), URLDecoder.decode(p.substring(e + 1), "UTF-8"));
        }
        return m;
    }
}
