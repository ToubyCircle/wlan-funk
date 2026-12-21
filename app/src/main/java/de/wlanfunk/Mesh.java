package de.wlanfunk;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Mesh: Jedes Geraet ist zugleich Relais. Pakete werden an direkte Nachbarn weitergereicht,
 * die der vorige Absender nicht selbst erreicht; doppelt eintreffende werden verworfen.
 * Weitergeleitet wird unabhaengig vom eigenen Kanal.
 */
final class Mesh {
    /** Weg zu einem direkten Nachbarn oder ein Rundruf. */
    interface Link {
        void send(byte[] data);
        boolean slow();
    }

    private static final int MAX_NODES = 32;
    private static final long NODE_TIMEOUT = 6000, LINK_TIMEOUT = 4000, TALK_HOLD = 600;

    static final class Node {
        final int id;
        final JitterBuffer jitter = new JitterBuffer();
        private final Window beacons = new Window(), sounds = new Window();
        volatile String name = "Gerät";
        volatile int channel;
        private volatile int relays;
        private volatile Set<Integer> neighbours = Collections.emptySet();
        private volatile Link fast, slow;
        private volatile long seen, fastSeen, slowSeen, talked = Long.MIN_VALUE / 2;
        Node(int id) { this.id = id; }
    }

    /** Merkt sich die letzten 64 Laufnummern, um Doppelte zu erkennen. */
    private static final class Window {
        private int max;
        private long bits;
        boolean accept(int seq) {
            int ahead = seq - max;
            if (bits == 0 || ahead >= 64) bits = 1;
            else if (ahead > 0) bits = bits << ahead | 1;
            else if (ahead > -64 && (bits >>> -ahead & 1) == 0) {
                bits |= 1L << -ahead;
                return true;
            } else return false;
            max = seq;
            return true;
        }
    }

    final int id;
    private final byte[] name;
    private final LongSupplier clock;
    private final Map<Integer, Node> nodes = new ConcurrentHashMap<>();
    /** Abgemeldete Geraete: verspaetete Pakete duerfen sie nicht wieder auftauchen lassen. Kennungen gelten nur einmal. */
    private final Set<Integer> departed = new HashSet<>();
    private volatile int channel;
    private int beaconSeq, soundSeq;

    Mesh(int id, String name, int channel, LongSupplier clock) {
        this.id = id;
        this.name = name.substring(0, Math.min(40, name.length())).getBytes(StandardCharsets.UTF_8);
        this.channel = channel;
        this.clock = clock;
    }

    void setChannel(int c) {
        channel = c;
        for (Node n : nodes.values()) n.jitter.clear();
    }

    /** Alle Geraete auf dem eigenen Kanal, auch ueber Relais erreichbare. */
    List<Node> onChannel() {
        List<Node> out = new ArrayList<>();
        for (Node n : nodes.values()) if (n.channel == channel) out.add(n);
        return out;
    }

    int onOtherChannels() { return nodes.size() - onChannel().size(); }

    boolean talking(Node n) { return clock.getAsLong() - n.talked < TALK_HOLD; }

    /** Zahl der Geraete dazwischen, 0 bei direkter Verbindung. */
    int relays(Node n) { return link(n) != null ? 0 : n.relays; }

    /** Ist das Geraet schon direkt ueber WLAN erreichbar? */
    boolean hasFastLink(int nodeId) {
        Node n = nodes.get(nodeId);
        Link l = n == null ? null : link(n);
        return l != null && !l.slow();
    }

    boolean hasAnyFastLink() {
        for (Node n : nodes.values()) if (hasFastLink(n.id)) return true;
        return false;
    }

    /** Hat dieses Geraet unter allen direkt ueber WLAN verbundenen die kleinste Kennung? */
    boolean isFirstOfFastGroup() {
        for (Node n : nodes.values()) if (hasFastLink(n.id) && n.id < id) return false;
        return true;
    }

    /** Dasselbe fuer Bluetooth-Nachbarn; null, wenn es keine gibt. */
    Boolean isFirstOfSlowGroup() {
        Boolean first = null;
        for (Node n : nodes.values()) {
            Link l = link(n);
            if (l != null && l.slow()) first = !Boolean.FALSE.equals(first) && id < n.id;
        }
        return first;
    }

    private Link link(Node n) {
        long now = clock.getAsLong();
        if (n.fast != null && now - n.fastSeen < LINK_TIMEOUT) return n.fast;
        return n.slow != null && now - n.slowSeen < LINK_TIMEOUT ? n.slow : null;
    }

    // ---- Senden ----

    /** Einmal pro Sekunde: eigene Kennung ueber alle Wege verbreiten. */
    synchronized void tick(Collection<? extends Link> announce) {
        long now = clock.getAsLong();
        nodes.values().removeIf(n -> now - n.seen > NODE_TIMEOUT);
        List<Integer> ids = new ArrayList<>();
        for (Node n : nodes.values()) if (link(n) != null) ids.add(n.id);
        ByteBuffer b = ByteBuffer.allocate(1 + ids.size() * 4 + name.length).put((byte) ids.size());
        for (int i : ids) b.putInt(i);
        emit(Packet.BEACON, b.put(name).array(), announce);
    }

    synchronized void bye(Collection<? extends Link> announce) {
        emit(Packet.BYE, new byte[0], announce);
    }

    /** Stille geht nur an direkte WLAN-Nachbarn, Sprache an alle. */
    synchronized void sound(byte[] payload, boolean voice) {
        Packet p = own(Packet.AUDIO, voice ? Packet.VOICE : 0, soundSeq++, payload);
        for (Node n : nodes.values()) {
            Link l = link(n);
            if (l != null && (voice || !l.slow() && n.channel == channel)) pass(p, l);
        }
    }

    private Packet own(int type, int flags, int seq, byte[] payload) {
        Packet p = new Packet();
        p.type = type;
        p.flags = flags;
        p.ttl = Packet.MAX_TTL;
        p.channel = channel;
        p.origin = p.via = id;
        p.seq = seq;
        p.payload = payload;
        return p;
    }

    private void emit(int type, byte[] payload, Collection<? extends Link> announce) {
        Packet p = own(type, 0, beaconSeq++, payload);
        for (Link l : announce) pass(p, l);
        for (Node n : nodes.values()) {
            Link l = link(n);
            if (l != null && !announce.contains(l)) pass(p, l); // falls das Netz Rundrufe verschluckt
        }
    }

    private static void pass(Packet p, Link l) {
        int before = p.flags;
        if (l.slow()) p.flags |= Packet.SLOW;
        l.send(p.encode());
        p.flags = before;
    }

    // ---- Empfangen und Weiterleiten ----

    /** Liefert, ob das Paket von einem anderen Geraet mit dieser App stammt. */
    synchronized boolean receive(byte[] data, int offset, int length, Link from) {
        Packet p = Packet.decode(data, offset, length);
        if (p == null || p.via == id) return false;
        if (!departed.contains(p.via)) process(p, from);
        return true;
    }

    private void process(Packet p, Link from) {
        long now = clock.getAsLong();
        Node via = node(p.via);
        if (via == null) return;
        if (from.slow()) {
            via.slow = from;
            via.slowSeen = now;
        } else {
            via.fast = from;
            via.fastSeen = now;
        }
        via.seen = now;
        if (p.origin == id || departed.contains(p.origin)) return;
        Node origin = node(p.origin);
        if (origin == null || !(p.type == Packet.AUDIO ? origin.sounds : origin.beacons).accept(p.seq)) return;
        origin.seen = now;
        origin.channel = p.channel;
        origin.relays = Packet.MAX_TTL - p.ttl;
        if (p.type == Packet.BEACON) readBeacon(origin, p.payload);
        if (p.type == Packet.AUDIO && p.channel == channel) {
            origin.jitter.setSlow((p.flags & Packet.SLOW) != 0);
            origin.jitter.offer(p.seq, Adpcm.decode(p.payload));
            if ((p.flags & Packet.VOICE) != 0) origin.talked = now;
        }
        boolean worth = p.type != Packet.AUDIO || (p.flags & Packet.VOICE) != 0;
        if (p.ttl > 1 && worth) forward(p, via);
        if (p.type == Packet.BYE) {
            nodes.remove(p.origin);
            if (departed.size() > 500) departed.clear();
            departed.add(p.origin);
        }
    }

    private void forward(Packet p, Node via) {
        p.ttl--;
        p.via = id;
        for (Node n : nodes.values()) {
            if (n == via || n.id == p.origin) continue;
            if (via.neighbours.contains(n.id) && n.neighbours.contains(via.id)) continue; // hat es schon
            Link l = link(n);
            if (l != null) pass(p, l);
        }
    }

    private Node node(int nodeId) {
        Node n = nodes.get(nodeId);
        if (n == null && nodes.size() < MAX_NODES) {
            nodes.put(nodeId, n = new Node(nodeId));
            n.seen = clock.getAsLong();
        }
        return n;
    }

    private static void readBeacon(Node n, byte[] payload) {
        if (payload.length == 0 || payload[0] < 0 || payload.length < 1 + payload[0] * 4) return;
        ByteBuffer b = ByteBuffer.wrap(payload);
        Set<Integer> ids = new HashSet<>();
        for (int i = b.get(); i > 0; i--) ids.add(b.getInt());
        n.neighbours = ids;
        String s = new String(payload, b.position(), Math.min(160, b.remaining()), StandardCharsets.UTF_8);
        if (!s.isEmpty()) n.name = s;
    }
}
