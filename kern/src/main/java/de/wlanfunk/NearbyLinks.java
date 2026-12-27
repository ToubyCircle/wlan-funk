package de.wlanfunk;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.location.LocationManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import com.google.android.gms.common.api.ApiException;
import com.google.android.gms.nearby.Nearby;
import com.google.android.gms.nearby.connection.AdvertisingOptions;
import com.google.android.gms.nearby.connection.ConnectionInfo;
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback;
import com.google.android.gms.nearby.connection.ConnectionOptions;
import com.google.android.gms.nearby.connection.ConnectionResolution;
import com.google.android.gms.nearby.connection.ConnectionType;
import com.google.android.gms.nearby.connection.ConnectionsClient;
import com.google.android.gms.nearby.connection.ConnectionsStatusCodes;
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo;
import com.google.android.gms.nearby.connection.DiscoveryOptions;
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback;
import com.google.android.gms.nearby.connection.Payload;
import com.google.android.gms.nearby.connection.PayloadCallback;
import com.google.android.gms.nearby.connection.PayloadTransferUpdate;
import com.google.android.gms.nearby.connection.Strategy;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.BooleanSupplier;

/**
 * Direkte Verbindungen ohne WLAN ueber Google Nearby, verschluesselt und nur ueber Bluetooth (setLowPower): Sonst sucht Nearby auf
 * neueren Handys auch ueber Wi-Fi Aware. Das vertraegt sich nicht mit unserem Wi-Fi Direct, und das System fragt, was von beiden es
 * ausschalten soll („Freigabe ausschalten?“, „Wi-Fi Direct ausschalten?“).
 * Ein Handy haelt nur wenige davon gleichzeitig; weiter entfernte Geraete erreicht das Mesh ueber Relais.
 */
@SuppressLint("MissingPermission") // fehlt eine, meldet Google einen Fehler, den die Diagnose zeigt
final class NearbyLinks {
    private static final String SERVICE = "de.wlanfunk.mesh";
    private static final int WANTED = 3, LIMIT = 4;

    private final class Link extends BundledLink {
        final String endpoint;
        private final Map<Long, Long> underway = new HashMap<>();

        Link(String endpoint) {
            super(mesh);
            this.endpoint = endpoint;
        }

        synchronized void flush() {
            // Bleibt eine Rueckmeldung aus, darf das den Weg nicht fuer immer sperren
            long now = SystemClock.elapsedRealtime();
            underway.values().removeIf(since -> now - since > 3000);
            if (underway.size() >= 6) return;
            byte[] b = take();
            if (b == null) return;
            Payload p = Payload.fromBytes(b);
            underway.put(p.getId(), now);
            client.sendPayload(endpoint, p).addOnFailureListener(e -> done(p.getId()));
        }

        synchronized void done(long payload) { underway.remove(payload); }
    }

    private static final class Found {
        final int node;
        final long since = SystemClock.elapsedRealtime();
        long retryAt;
        Found(int node) { this.node = node; }
    }

    private static final class Attempt {
        final int node;
        final long since = SystemClock.elapsedRealtime();
        Attempt(int node) { this.node = node; }
    }

    private final Context context;
    private final Mesh mesh;
    private final ConnectionsClient client;
    private final BooleanSupplier quiet;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor(); // Weiterleiten sendet ins Netz
    private final Map<String, Link> links = new ConcurrentHashMap<>();
    private final Map<String, Found> found = new HashMap<>();
    private final Map<String, Attempt> pending = new HashMap<>();
    private final Map<String, Integer> connected = new HashMap<>();
    /** Seit wann ein per Bluetooth verbundenes Geraet auch stabil ueber WLAN oder Wi-Fi Direct zu erreichen ist. */
    private final Map<String, Long> spare = new HashMap<>();
    private final List<String> history = new ArrayList<>();
    private boolean advertising, discovering, closed;
    private String hint;
    private long retryAt;

    /** quiet: Wi-Fi Direct sucht gerade; beide teilen sich Antenne und Frequenz. */
    NearbyLinks(Context c, Mesh mesh, BooleanSupplier quiet) {
        this.mesh = mesh;
        this.quiet = quiet;
        context = c.getApplicationContext();
        client = Nearby.getConnectionsClient(context);
        maintain();
        flush();
    }

    List<Link> links() { return new ArrayList<>(links.values()); }

    String hint() { return hint; }

    void close() {
        closed = true;
        handler.removeCallbacksAndMessages(null);
        links.clear();
        client.stopAdvertising();
        client.stopDiscovery();
        client.stopAllEndpoints();
        worker.shutdown();
    }

    private void flush() {
        for (Link l : links.values()) l.flush();
        handler.postDelayed(this::flush, BundledLink.BUNDLE_MS);
    }

    /** Haelt Sichtbarkeit und Suche am Laufen und verbindet sich mit gefundenen Geraeten; wiederholt sich selbst. */
    private void maintain() {
        handler.postDelayed(this::maintain, 3000);
        long now = SystemClock.elapsedRealtime();
        pending.values().removeIf(p -> now - p.since > 25_000); // haengende Versuche nicht ewig mitzaehlen
        hint = !bluetoothOn() ? "Schalte Bluetooth ein, damit sich die Handys auch ohne WLAN finden."
                : !locationOn() ? "Schalte den Standort ein. Android braucht ihn für die Suche ohne WLAN." : null;
        try {
            if (!advertising && now >= retryAt) advertise();
            // Waehrend eines Verbindungsaufbaus pausiert die Suche, sonst scheitert er oft
            // Steht die weiter reichende Verbindung, nur noch kurz suchen: Die Bluetooth-Suche stoert sie auf 2,4 GHz
            boolean fast = mesh.hasAnyFastLink(), alone = connected.isEmpty() && !fast;
            boolean search = pending.isEmpty() && connected.size() < WANTED
                    && (alone || !quiet.getAsBoolean() && now / 1000 % 60 < (fast ? 8 : 20));
            if (search && !discovering && now >= retryAt) discover();
            else if (!search && discovering) stopDiscovery();
            connectNext(now);
            release(now);
        } catch (RuntimeException e) {
            report("Start", e);
        }
    }

    private void advertise() {
        advertising = true;
        client.startAdvertising(Integer.toHexString(mesh.id), SERVICE, lifecycle,
                        new AdvertisingOptions.Builder().setStrategy(Strategy.P2P_CLUSTER)
                                .setConnectionType(ConnectionType.NON_DISRUPTIVE).setLowPower(true).build()) // das WLAN gehoert Wi-Fi Direct
                .addOnSuccessListener(v -> note("sichtbar"))
                .addOnFailureListener(e -> {
                    advertising = code(e) == ConnectionsStatusCodes.STATUS_ALREADY_ADVERTISING;
                    if (advertising) return;
                    retryAt = SystemClock.elapsedRealtime() + 10_000;
                    report("Sichtbarkeit", e);
                });
    }

    private void discover() {
        discovering = true;
        found.clear();
        client.startDiscovery(SERVICE, discovery,
                        new DiscoveryOptions.Builder().setStrategy(Strategy.P2P_CLUSTER).setLowPower(true).build())
                .addOnSuccessListener(v -> note("sucht"))
                .addOnFailureListener(e -> {
                    discovering = code(e) == ConnectionsStatusCodes.STATUS_ALREADY_DISCOVERING;
                    if (discovering) return;
                    retryAt = SystemClock.elapsedRealtime() + 10_000;
                    report("Suche", e);
                });
    }

    private void stopDiscovery() {
        client.stopDiscovery();
        discovering = false;
    }

    private void connectNext(long now) {
        if (!pending.isEmpty() || connected.size() >= WANTED) return;
        for (Map.Entry<String, Found> f : found.entrySet()) {
            Found d = f.getValue();
            String endpoint = f.getKey();
            if (now < d.retryAt || connected.containsValue(d.node) || mesh.hasFastLink(d.node)) continue;
            // Nur eine Seite fragt an, sonst kollidieren die Anfragen; die andere hilft nach 15 s aus
            if (mesh.id > d.node && now - d.since < 15_000) continue;
            d.retryAt = now + 6000 + (mesh.id & 0xFFF);
            pending.put(endpoint, new Attempt(d.node));
            stopDiscovery();
            note("verbinde mit " + Integer.toHexString(d.node));
            client.requestConnection(Integer.toHexString(mesh.id), endpoint, lifecycle,
                    new ConnectionOptions.Builder().setConnectionType(ConnectionType.NON_DISRUPTIVE).setLowPower(true).build()).addOnFailureListener(e -> {
                pending.remove(endpoint);
                report("Anfrage", e);
            });
            return;
        }
    }

    /**
     * Steht die weiter reichende Verbindung eine Weile, wird Bluetooth getrennt: Beide funken auf 2,4 GHz, und es stoert sie.
     * Reisst sie ab, findet die Suche den anderen wieder.
     */
    private void release(long now) {
        for (Map.Entry<String, Integer> c : new ArrayList<>(connected.entrySet())) {
            String endpoint = c.getKey();
            if (!mesh.hasSteadyFastLink(c.getValue())) {
                spare.remove(endpoint);
                continue;
            }
            Long since = spare.putIfAbsent(endpoint, now);
            if (since == null || now - since < 20_000) continue;
            spare.remove(endpoint);
            connected.remove(endpoint);
            links.remove(endpoint);
            client.disconnectFromEndpoint(endpoint);
            note("getrennt, WLAN steht");
        }
    }

    private boolean bluetoothOn() {
        BluetoothManager m = context.getSystemService(BluetoothManager.class);
        return m != null && m.getAdapter() != null && m.getAdapter().isEnabled();
    }

    private boolean locationOn() {
        return Build.VERSION.SDK_INT < 28 || context.getSystemService(LocationManager.class).isLocationEnabled();
    }

    private static int code(Exception e) { return e instanceof ApiException ? ((ApiException) e).getStatusCode() : 0; }

    private void report(String what, Exception e) {
        Log.w("wlanfunk", "Nearby " + what + ": " + e);
        String text = code(e) == 0 ? e.getClass().getSimpleName()
                : code(e) + " " + ConnectionsStatusCodes.getStatusCodeString(code(e));
        note(what + " fehlgeschlagen: " + text);
    }

    private void note(String text) {
        history.add(new SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(new Date()) + " " + text);
        if (history.size() > 12) history.remove(0);
        Log.i("wlanfunk", "Nearby " + text);
    }

    String diagnosis() {
        return "Bluetooth " + (bluetoothOn() ? "an" : "AUS") + ", Standort " + (locationOn() ? "an" : "aus")
                + ", gefunden " + found.size() + ", verbunden " + connected.size() + "\n" + String.join("\n", history);
    }

    private static Integer parse(String name) {
        try {
            return Integer.parseUnsignedInt(name, 16);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private final EndpointDiscoveryCallback discovery = new EndpointDiscoveryCallback() {
        @Override public void onEndpointFound(String endpoint, DiscoveredEndpointInfo info) {
            Integer node = parse(info.getEndpointName());
            if (node == null || node == mesh.id) return;
            found.put(endpoint, new Found(node));
            note("gefunden " + info.getEndpointName());
        }
        @Override public void onEndpointLost(String endpoint) { found.remove(endpoint); }
    };

    private final ConnectionLifecycleCallback lifecycle = new ConnectionLifecycleCallback() {
        @Override public void onConnectionInitiated(String endpoint, ConnectionInfo info) {
            Integer node = parse(info.getEndpointName());
            if (closed || node == null || connected.containsValue(node) || connected.size() >= LIMIT) {
                pending.remove(endpoint);
                client.rejectConnection(endpoint);
                return;
            }
            pending.put(endpoint, new Attempt(node));
            client.acceptConnection(endpoint, payloads).addOnFailureListener(e -> {
                pending.remove(endpoint);
                report("Annahme", e);
            });
        }
        @Override public void onConnectionResult(String endpoint, ConnectionResolution result) {
            Attempt a = pending.remove(endpoint);
            int code = result.getStatus().getStatusCode();
            note(result.getStatus().isSuccess() ? "verbunden" : "Verbindung abgelehnt: " + code + " " + ConnectionsStatusCodes.getStatusCodeString(code));
            if (closed || !result.getStatus().isSuccess()) return;
            if (a == null) {
                client.disconnectFromEndpoint(endpoint); // zu spaet, der Versuch war schon aufgegeben
                return;
            }
            connected.put(endpoint, a.node);
            links.put(endpoint, new Link(endpoint));
        }
        @Override public void onDisconnected(String endpoint) {
            spare.remove(endpoint);
            connected.remove(endpoint);
            links.remove(endpoint);
            note("getrennt");
        }
    };

    private final PayloadCallback payloads = new PayloadCallback() {
        @Override public void onPayloadReceived(String endpoint, Payload payload) {
            Link l = links.get(endpoint);
            byte[] b = payload.asBytes();
            if (l == null || b == null) return;
            try {
                worker.execute(() -> l.receive(b));
            } catch (RejectedExecutionException ignored) {
                // wird gerade beendet
            }
        }
        @Override public void onPayloadTransferUpdate(String endpoint, PayloadTransferUpdate update) {
            Link l = links.get(endpoint);
            if (l != null && update.getStatus() != PayloadTransferUpdate.Status.IN_PROGRESS) l.done(update.getPayloadId());
        }
    };
}
