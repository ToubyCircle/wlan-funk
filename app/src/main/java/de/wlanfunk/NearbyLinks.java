package de.wlanfunk;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import com.google.android.gms.common.api.ApiException;
import com.google.android.gms.nearby.Nearby;
import com.google.android.gms.nearby.connection.AdvertisingOptions;
import com.google.android.gms.nearby.connection.ConnectionInfo;
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback;
import com.google.android.gms.nearby.connection.ConnectionResolution;
import com.google.android.gms.nearby.connection.ConnectionsClient;
import com.google.android.gms.nearby.connection.ConnectionsStatusCodes;
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo;
import com.google.android.gms.nearby.connection.DiscoveryOptions;
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback;
import com.google.android.gms.nearby.connection.Payload;
import com.google.android.gms.nearby.connection.PayloadCallback;
import com.google.android.gms.nearby.connection.PayloadTransferUpdate;
import com.google.android.gms.nearby.connection.Strategy;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/**
 * Direkte Verbindungen ohne WLAN ueber Google Nearby (meist Bluetooth), verschluesselt.
 * Ein Handy haelt nur wenige davon gleichzeitig; weiter entfernte Geraete erreicht das Mesh ueber Relais.
 */
final class NearbyLinks {
    private static final String SERVICE = "de.wlanfunk.mesh";
    private static final int WANTED = 3, LIMIT = 4;
    private static final long BUNDLE_MS = 60;

    private final class Link implements Mesh.Link {
        final String endpoint;
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        private final Set<Long> underway = new HashSet<>();

        Link(String endpoint) { this.endpoint = endpoint; }

        @Override public boolean slow() { return true; }

        @Override public synchronized void send(byte[] data) {
            if (buffer.size() > 8000) return; // Verbindung kommt nicht nach: lieber Luecken als wachsende Verzoegerung
            buffer.write(data.length >> 8);
            buffer.write(data.length);
            buffer.write(data, 0, data.length);
        }

        synchronized void flush() {
            if (buffer.size() == 0 || underway.size() >= 6) return;
            Payload p = Payload.fromBytes(buffer.toByteArray());
            buffer.reset();
            underway.add(p.getId());
            client.sendPayload(endpoint, p).addOnFailureListener(e -> done(p.getId()));
        }

        synchronized void done(long payload) { underway.remove(payload); }

        void receive(byte[] b) {
            for (int i = 0; i + 2 <= b.length; ) {
                int n = (b[i] & 0xFF) << 8 | b[i + 1] & 0xFF;
                if (i + 2 + n > b.length) return;
                mesh.receive(b, i + 2, n, this);
                i += 2 + n;
            }
        }
    }

    private static final class Found {
        final int node;
        final long since = SystemClock.elapsedRealtime();
        long retryAt;
        Found(int node) { this.node = node; }
    }

    private final Mesh mesh;
    private final ConnectionsClient client;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor(); // Weiterleiten sendet ins Netz
    private final Map<String, Link> links = new ConcurrentHashMap<>();
    private final Map<String, Found> found = new HashMap<>();
    private final Map<String, Integer> pending = new HashMap<>(), connected = new HashMap<>();
    private boolean advertising, discovering, closed;
    private volatile String problem;

    NearbyLinks(Context c, Mesh mesh) {
        this.mesh = mesh;
        client = Nearby.getConnectionsClient(c.getApplicationContext());
        maintain();
        flush();
    }

    List<Link> links() { return new ArrayList<>(links.values()); }

    String status() {
        if (problem != null) return problem;
        int n = links.size();
        return n == 0 ? "Mesh ohne WLAN: sucht Handys in der Nähe …"
                : "Mesh ohne WLAN: direkt mit " + n + (n == 1 ? " Handy" : " Handys") + " verbunden";
    }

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
        handler.postDelayed(this::flush, BUNDLE_MS);
    }

    /** Startet Suche und Sichtbarkeit und verbindet sich mit gefundenen Geraeten; wiederholt sich selbst. */
    private void maintain() {
        handler.postDelayed(this::maintain, 5000);
        String me = Integer.toHexString(mesh.id);
        try {
            if (!advertising) {
                advertising = true;
                client.startAdvertising(me, SERVICE, lifecycle,
                                new AdvertisingOptions.Builder().setStrategy(Strategy.P2P_CLUSTER).build())
                        .addOnSuccessListener(v -> problem = null)
                        .addOnFailureListener(e -> {
                            advertising = false;
                            report(e);
                        });
            }
            if (!discovering) {
                discovering = true;
                client.startDiscovery(SERVICE, discovery,
                                new DiscoveryOptions.Builder().setStrategy(Strategy.P2P_CLUSTER).build())
                        .addOnFailureListener(e -> {
                            discovering = false;
                            report(e);
                        });
            }
        } catch (RuntimeException e) {
            report(e);
        }
        long now = SystemClock.elapsedRealtime();
        for (Map.Entry<String, Found> f : found.entrySet()) {
            Found d = f.getValue();
            if (connected.size() + pending.size() >= WANTED) break;
            if (now < d.retryAt || connected.containsValue(d.node) || pending.containsValue(d.node)
                    || mesh.hasFastLink(d.node)) continue;
            // Nur eine Seite fragt an, sonst kollidieren die Anfragen; die andere hilft nach 20 s aus
            if (mesh.id > d.node && now - d.since < 20_000) continue;
            d.retryAt = now + 8000 + (mesh.id & 0xFFF);
            pending.put(f.getKey(), d.node);
            client.requestConnection(me, f.getKey(), lifecycle).addOnFailureListener(e -> pending.remove(f.getKey()));
        }
    }

    private void report(Exception e) {
        if (closed) return;
        Log.w("wlanfunk", "Nearby", e);
        int code = e instanceof ApiException ? ((ApiException) e).getStatusCode() : 0;
        if (code == ConnectionsStatusCodes.STATUS_ALREADY_ADVERTISING || code == ConnectionsStatusCodes.STATUS_ALREADY_DISCOVERING) return;
        problem = "Mesh ohne WLAN startet nicht. Sind Bluetooth und Standort an und die Google-Play-Dienste aktuell?";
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
            if (node != null && node != mesh.id) found.put(endpoint, new Found(node));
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
            pending.put(endpoint, node);
            client.acceptConnection(endpoint, payloads).addOnFailureListener(e -> pending.remove(endpoint));
        }
        @Override public void onConnectionResult(String endpoint, ConnectionResolution result) {
            Integer node = pending.remove(endpoint);
            if (closed || node == null || !result.getStatus().isSuccess()) return;
            connected.put(endpoint, node);
            links.put(endpoint, new Link(endpoint));
        }
        @Override public void onDisconnected(String endpoint) {
            connected.remove(endpoint);
            links.remove(endpoint);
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
