package de.wlanfunk;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.FeatureInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.SystemClock;
import android.util.Log;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/**
 * Neue App-Versionen von Handy zu Handy, ohne Internet: Jedes Handy gibt seine eigene APK ueber WLAN oder Wi-Fi Direct
 * weiter. Geladen wird nur auf Wunsch, angenommen nur eine neuere App mit demselben Schluessel; installiert wird von Android.
 */
final class Update {
    private static final int HELLO = 0x57465531; // "WFU1"
    private static final int MIN = 50_000, MAX = 60_000_000, SILENCE = 10_000;

    enum State { NONE, LOADING, READY, FAILED }

    private final Context context;
    private final Radio radio;
    final int code;
    private final ExecutorService workers = Executors.newFixedThreadPool(4);
    private final Set<Socket> open = new HashSet<>();
    private ServerSocket server;
    private boolean closed;
    private volatile State state = State.NONE;
    private volatile int percent;
    private volatile String version = "", problem = "";
    private volatile File file;

    Update(Context c, Radio radio) {
        context = c;
        this.radio = radio;
        code = BuildInfo.code(c);
        File[] old = c.getCacheDir().listFiles((d, name) -> name.startsWith("update"));
        if (old != null) for (File f : old) if (!f.delete()) Log.i("wlanfunk", "Rest bleibt: " + f);
        run(this::serve);
    }

    State state() { return state; }

    int percent() { return percent; }

    /** Version, die gerade geladen wird oder bereitliegt. */
    String version() { return version; }

    String problem() { return problem; }

    /** Die geladene und gepruefte APK, sonst null. */
    File file() { return state == State.READY ? file : null; }

    /** Handy mit der neuesten Version, wenn sie neuer als die eigene ist; moeglichst eines, das direkt erreichbar ist. */
    Mesh.Node newest() {
        Mesh.Node best = null;
        for (Mesh.Node n : radio.mesh.all()) {
            if (n.watch || n.version <= code) continue;
            if (best == null || n.version > best.version || n.version == best.version && !reachable(best) && reachable(n)) best = n;
        }
        return best;
    }

    boolean reachable(Mesh.Node n) { return radio.mesh.fastLink(n) != null; }

    // ---- Weitergeben ----

    private void serve() {
        try {
            ServerSocket s = new ServerSocket();
            synchronized (this) {
                if (closed) {
                    s.close();
                    return;
                }
                server = s;
            }
            s.setReuseAddress(true);
            s.bind(new InetSocketAddress(Radio.PORT));
            while (true) {
                Socket guest = s.accept();
                if (!radio.isLocal(guest.getInetAddress()) || !remember(guest)) guest.close(); // nur im selben Netz
                else run(() -> give(guest));
            }
        } catch (IOException e) {
            if (!closed) Log.w("wlanfunk", "Weitergabe", e);
        }
    }

    private void give(Socket guest) {
        File own = new File(context.getApplicationInfo().sourceDir);
        try (InputStream apk = new FileInputStream(own)) {
            guest.setSoTimeout(SILENCE);
            if (new DataInputStream(guest.getInputStream()).readInt() != HELLO) return;
            DataOutputStream out = new DataOutputStream(guest.getOutputStream());
            out.writeInt(HELLO);
            out.writeInt((int) own.length());
            copy(apk, out, own.length(), false);
            out.flush();
            guest.shutdownOutput();
            Log.i("wlanfunk", "App weitergegeben an " + guest.getInetAddress().getHostAddress());
        } catch (IOException e) {
            Log.i("wlanfunk", "Weitergabe abgebrochen: " + e);
        } finally {
            forget(guest);
        }
    }

    // ---- Holen ----

    /** Laedt die App von diesem Handy; nur im UI-Thread aufrufen. */
    void fetch(Mesh.Node from) {
        if (state == State.LOADING) return;
        state = State.LOADING;
        percent = 0;
        version = from.versionName;
        run(() -> load(from));
    }

    private void load(Mesh.Node from) {
        File f = new File(context.getCacheDir(), "update-" + SystemClock.elapsedRealtime() + ".apk");
        Socket s = null;
        try {
            s = radio.dial(from);
            if (!remember(s)) return;
            s.setSoTimeout(SILENCE);
            new DataOutputStream(s.getOutputStream()).writeInt(HELLO);
            DataInputStream in = new DataInputStream(s.getInputStream());
            int hello = in.readInt(), size = in.readInt();
            if (hello != HELLO || size < MIN || size > MAX) throw new IOException("unerwartete Antwort");
            try (OutputStream out = new FileOutputStream(f)) {
                copy(in, out, size, true);
            }
            check(f);
            file = f;
            state = State.READY;
        } catch (IOException | RuntimeException e) {
            Log.w("wlanfunk", "Update", e);
            if (!f.delete()) Log.i("wlanfunk", "nichts zu loeschen");
            problem = e instanceof Rejected ? e.getMessage() : "Übertragung abgebrochen. Bleibt nah beieinander und versuch es noch einmal.";
            state = State.FAILED;
        } finally {
            if (s != null) forget(s);
        }
    }

    private void copy(InputStream in, OutputStream out, long size, boolean count) throws IOException {
        byte[] b = new byte[16_384];
        for (long done = 0; done < size; ) {
            int n = in.read(b, 0, (int) Math.min(b.length, size - done));
            if (n < 0) throw new IOException("zu frueh zu Ende");
            out.write(b, 0, n);
            done += n;
            if (count) percent = (int) (done * 100 / size);
        }
    }

    private static final class Rejected extends IOException {
        Rejected(String why) { super(why); }
    }

    /** Nur eine neuere Handy-App vom selben Hersteller kommt durch. Android prueft den Schluessel beim Installieren erneut. */
    @SuppressLint("PackageManagerGetSignatures") // alle Schluessel muessen uebereinstimmen, damit ist die alte Luecke geschlossen
    private void check(File f) throws IOException {
        PackageManager pm = context.getPackageManager();
        PackageInfo theirs = pm.getPackageArchiveInfo(f.getPath(), PackageManager.GET_SIGNATURES | PackageManager.GET_CONFIGURATIONS), own;
        try {
            own = pm.getPackageInfo(context.getPackageName(), PackageManager.GET_SIGNATURES);
        } catch (PackageManager.NameNotFoundException e) {
            throw new IOException(e);
        }
        if (theirs == null || !context.getPackageName().equals(theirs.packageName)) throw new Rejected("Die Datei ist beschädigt.");
        if (theirs.signatures == null || theirs.signatures.length == 0 || own.signatures == null
                || !new HashSet<>(Arrays.asList(theirs.signatures)).equals(new HashSet<>(Arrays.asList(own.signatures))))
            throw new Rejected("Die App ist nicht mit demselben Schlüssel unterschrieben und wurde verworfen.");
        if (theirs.versionCode <= code) throw new Rejected("Die angebotene App ist nicht neuer.");
        if (theirs.reqFeatures != null) for (FeatureInfo i : theirs.reqFeatures)
            if (PackageManager.FEATURE_WATCH.equals(i.name)) throw new Rejected("Das ist die App für die Uhr.");
    }

    // ---- Beenden ----

    private void run(Runnable r) {
        try {
            workers.execute(r);
        } catch (RejectedExecutionException ignored) {
            // wird gerade beendet
        }
    }

    private synchronized boolean remember(Socket s) { return !closed && open.add(s); }

    private synchronized void forget(Socket s) {
        open.remove(s);
        close(s);
    }

    private static void close(java.io.Closeable c) {
        try {
            if (c != null) c.close();
        } catch (IOException ignored) {
            // schon geschlossen
        }
    }

    synchronized void close() {
        closed = true;
        close(server);
        for (Socket s : open) close(s);
        workers.shutdown();
    }
}
