package de.wlanfunk;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import com.google.android.gms.wearable.MessageClient;
import com.google.android.gms.wearable.MessageEvent;
import com.google.android.gms.wearable.Node;
import com.google.android.gms.wearable.NodeClient;
import com.google.android.gms.wearable.Wearable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/**
 * Verbindung zwischen dem Handy und der damit gekoppelten Uhr. Fuer das Mesh ist sie ein Weg wie jeder andere,
 * dadurch erreicht die Uhr ueber das Handy alle Geraete. Die Uhr meldet sich zuerst, das Handy antwortet nur;
 * so kostet es keinen Akku, wenn die App auf der Uhr aus ist.
 */
final class PairLinks implements MessageClient.OnMessageReceivedListener {
    private static final String MESH = "/wlanfunk/mesh", HELLO = "/wlanfunk/hallo";
    private static final long SILENT = 8000;

    private final class Link extends BundledLink {
        final String node;
        volatile long heard = -SILENT;
        private volatile int underway;

        Link(String node) {
            super(radio.mesh);
            this.node = node;
        }

        @Override public boolean companion() { return true; }

        boolean alive() { return SystemClock.elapsedRealtime() - heard < SILENT; }

        void flush() { // nur im UI-Thread, wie auch die Rueckmeldungen
            if (underway >= 6) return;
            byte[] b = take();
            if (b == null) return;
            underway++;
            messages.sendMessage(node, MESH, b).addOnCompleteListener(t -> underway--);
        }
    }

    private final Radio radio;
    private final boolean watch;
    private final MessageClient messages;
    private final NodeClient nodes;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor(); // Weiterleiten sendet ins Netz
    private final Map<String, Link> links = new ConcurrentHashMap<>();
    private boolean closed;
    private String problem = "";

    PairLinks(Context c, Radio radio, boolean watch) {
        this.radio = radio;
        this.watch = watch;
        messages = Wearable.getMessageClient(c.getApplicationContext());
        nodes = Wearable.getNodeClient(c.getApplicationContext());
        messages.addListener(this).addOnFailureListener(this::report); // etwa Handy ohne Uhren-Unterstuetzung
        greetRegularly();
        flush();
    }

    List<Mesh.Link> links() {
        List<Mesh.Link> out = new ArrayList<>();
        for (Link l : links.values()) if (l.alive()) out.add(l);
        return out;
    }

    /** Ist das andere Geraet in der Naehe, der Funk dort aber aus? */
    boolean otherIsOff() { return !links.isEmpty() && links().isEmpty(); }

    String diagnosis() {
        return (watch ? "Handy: " : "Uhr: ") + (!links().isEmpty() ? "verbunden" : otherIsOff() ? "in der Nähe, Funk dort aus" : "nicht verbunden")
                + (problem.isEmpty() ? "" : " (" + problem + ")");
    }

    void close() {
        closed = true;
        handler.removeCallbacksAndMessages(null);
        messages.removeListener(this);
        links.clear();
        worker.shutdown();
    }

    private void report(Exception e) {
        problem = e.getClass().getSimpleName();
        Log.i("wlanfunk", "Uhr/Handy: " + e);
    }

    private void flush() {
        for (Link l : links.values()) l.flush();
        handler.postDelayed(this::flush, links.isEmpty() ? 500 : BundledLink.BUNDLE_MS);
    }

    private void greetRegularly() {
        handler.postDelayed(this::greetRegularly, 2000);
        if (watch) nodes.getConnectedNodes().addOnSuccessListener(this::found).addOnFailureListener(this::report);
        else links.values().removeIf(l -> !l.alive());
        greet();
    }

    private void found(List<Node> connected) {
        if (closed) return;
        Set<String> near = new HashSet<>();
        for (Node n : connected) if (n.isNearby()) near.add(n.getId());
        links.keySet().retainAll(near);
        for (String n : near) links.computeIfAbsent(n, Link::new);
    }

    /** Tauscht aus, wem der Ton gehoert. */
    void greet() {
        byte[] b = radio.greeting();
        for (Link l : links.values()) messages.sendMessage(l.node, HELLO, b);
    }

    @Override public void onMessageReceived(MessageEvent e) {
        if (closed || !e.getPath().equals(MESH) && !e.getPath().equals(HELLO)) return;
        Link l = links.computeIfAbsent(e.getSourceNodeId(), Link::new);
        l.heard = SystemClock.elapsedRealtime();
        byte[] data = e.getData();
        if (e.getPath().equals(HELLO)) {
            if (radio.greeted(data)) greet();
            return;
        }
        try {
            worker.execute(() -> l.receive(data));
        } catch (RejectedExecutionException ignored) {
            // wird gerade beendet
        }
    }
}
