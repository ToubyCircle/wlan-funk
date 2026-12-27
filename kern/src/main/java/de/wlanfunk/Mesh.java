package de.wlanfunk;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.BiConsumer;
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
        /** WLAN, DIRECT oder BLUETOOTH; der kleinste stabile gewinnt. */
        int rank();
        default boolean slow() { return rank() == BLUETOOTH; }
        /** Fuehrt zum Zweitgeraet derselben Person (Uhr oder Handy)? */
        default boolean companion() { return false; }
    }

    static final int WLAN = 0, DIRECT = 1, BLUETOOTH = 2, RANKS = 3;
    /** Jede Sekunde kommt ueber jeden Weg eine Kennung. FRESH verzeiht eine verlorene, GAP bemerkt sie. */
    private static final long FRESH = 2500, GAP = 1700, SHAKY = 10_000;
    private static final int MAX_NODES = 32, CHAT_BYTES = 6000;
    private static final long NODE_TIMEOUT = 6000, LINK_TIMEOUT = 4000, TALK_HOLD = 600, NEVER = Long.MIN_VALUE / 2;

    static final class Node {
        final int id;
        final JitterBuffer jitter = new JitterBuffer();
        private final Window beacons = new Window(), sounds = new Window();
        volatile String name = "Gerät";
        volatile int channel;
        volatile boolean companion;
        /** App-Version; 0, solange unbekannt oder aelter als die Versionspruefung. */
        volatile int version;
        volatile String versionName = "";
        volatile boolean watch;
        private volatile int relays;
        private volatile Set<Integer> neighbours = Collections.emptySet();
        /** Meldet dieses Geraet schwachen WLAN-Empfang? */
        volatile boolean weak;
        private final AtomicReferenceArray<Link> links = new AtomicReferenceArray<>(RANKS);
        private final AtomicLongArray heard = new AtomicLongArray(RANKS), shakyUntil = new AtomicLongArray(RANKS);
        private volatile long seen, talked = NEVER;
        private final long[] asked = new long[Chat.CHANNELS];
        Node(int id) {
            this.id = id;
            Arrays.fill(asked, NEVER);
            for (int r = 0; r < RANKS; r++) shakyUntil.set(r, NEVER);
        }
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
    final Chat chat = new Chat();
    /** Meldet fremde Nachrichten; true, wenn gerade geschrieben, false beim Nachholen des Verlaufs. */
    volatile BiConsumer<Chat.Message, Boolean> arrival;
    volatile Transfer transfer;
    private volatile int author;
    private final String name;
    private final LongSupplier clock;
    private final Map<Integer, Node> nodes = new ConcurrentHashMap<>();
    /** Abgemeldete Geraete: verspaetete Pakete duerfen sie nicht wieder auftauchen lassen. Kennungen gelten nur einmal. */
    private final Set<Integer> departed = new HashSet<>();
    private final AtomicLongArray talkedOn = new AtomicLongArray(Chat.CHANNELS);
    private final long[] askedAny = new long[Chat.CHANNELS];
    private volatile int channel;
    private int beaconSeq, soundSeq, ticks;
    private volatile byte[] version;
    private volatile boolean weak;
    private Packet last, beforeLast;

    /** id gilt fuer diese Sitzung, author kennzeichnet dauerhaft die eigenen Nachrichten. */
    Mesh(int id, int author, String name, int channel, LongSupplier clock) {
        this.id = id;
        this.author = author;
        this.name = name.substring(0, Math.min(40, name.length()));
        for (int i = 0; i < Chat.CHANNELS; i++) {
            talkedOn.set(i, NEVER);
            askedAny[i] = NEVER;
        }
        this.channel = channel;
        this.clock = clock;
    }

    void setChannel(int c) {
        channel = c;
        for (Node n : nodes.values()) n.jitter.clear();
    }

    /** Alle bekannten Geraete auf allen Kanaelen. */
    List<Node> all() { return new ArrayList<>(nodes.values()); }

    /** Alle Geraete auf dem eigenen Kanal, auch ueber Relais erreichbare. */
    List<Node> onChannel() {
        List<Node> out = new ArrayList<>();
        for (Node n : nodes.values()) if (n.channel == channel) out.add(n);
        return out;
    }

    /** Wird auf diesem Kanal gerade gesprochen, auch von diesem Geraet? */
    boolean busy(int c) { return clock.getAsLong() - talkedOn.get(c - 1) < TALK_HOLD; }

    /** Eigene App-Version, die alle paar Sekunden mitgeteilt wird. Uhr und Handy haben verschiedene Apps. */
    void setVersion(int code, String versionName, boolean watch) {
        byte[] n = versionName.getBytes(StandardCharsets.UTF_8);
        version = ByteBuffer.allocate(5 + n.length).putInt(code).put((byte) (watch ? 1 : 0)).put(n).array();
    }

    void setAuthor(int a) { author = a; }

    boolean own(Chat.Message m) { return m.author == author; }

    int onOtherChannels() {
        int count = 0;
        for (Node n : nodes.values()) if (n.channel != channel && !n.companion) count++;
        return count;
    }

    /** Ist das eigene Zweitgeraet (Uhr oder Handy) gerade direkt verbunden? */
    boolean paired() {
        for (Node n : nodes.values()) if (n.companion && link(n) != null) return true;
        return false;
    }

    boolean talking(Node n) { return clock.getAsLong() - n.talked < TALK_HOLD; }

    /** Zahl der Geraete dazwischen, 0 bei direkter Verbindung. */
    int relays(Node n) { return link(n) != null ? 0 : n.relays; }

    /** Direkter Weg ueber WLAN oder Wi-Fi Direct, oder null. */
    Link fastLink(Node n) {
        Link l = live(n, WLAN);
        return l != null ? l : live(n, DIRECT);
    }

    /** Welcher Weg gerade benutzt wird, -1 ohne direkten. */
    int rank(Node n) {
        Link l = link(n);
        return l == null ? -1 : l.rank();
    }

    /** Schwacher WLAN-Empfang: Die anderen sollen Wi-Fi Direct schon aufbauen, bevor das WLAN abreisst. */
    void setWeak(boolean w) { weak = w; }

    boolean weakAround() {
        if (weak) return true;
        for (Node n : nodes.values()) if (n.weak && !n.companion && fastLink(n) != null) return true;
        return false;
    }

    /** Ist das Geraet ueber dasselbe WLAN oder denselben Hotspot erreichbar? */
    boolean inWifi(Node n) { return live(n, WLAN) != null; }

    /** Ist das Geraet schon direkt ueber WLAN erreichbar? */
    boolean hasFastLink(int nodeId) {
        Node n = nodes.get(nodeId);
        return n != null && fastLink(n) != null;
    }

    /** Ebenso, und ohne Aussetzer? */
    boolean hasSteadyFastLink(int nodeId) {
        Node n = nodes.get(nodeId);
        Link l = n == null ? null : fastLink(n);
        return l != null && !shaky(n, l);
    }

    boolean hasAnyFastLink() {
        for (Node n : nodes.values()) if (!n.companion && hasFastLink(n.id)) return true;
        return false;
    }

    /** Hat dieses Geraet unter allen direkt ueber WLAN verbundenen die kleinste Kennung? */
    boolean isFirstOfFastGroup() {
        for (Node n : nodes.values()) if (!n.companion && hasFastLink(n.id) && n.id < id) return false;
        return true;
    }

    /** Dasselbe fuer Bluetooth-Nachbarn; null, wenn es keine gibt. */
    Boolean isFirstOfSlowGroup() {
        Boolean first = null;
        for (Node n : nodes.values()) {
            if (live(n, BLUETOOTH) != null && fastLink(n) == null && !n.companion) first = !Boolean.FALSE.equals(first) && id < n.id;
        }
        return first;
    }

    private Link link(Node n) {
        long now = clock.getAsLong();
        // Bluetooth erst, wenn beide anderen ganz weg sind: Es reicht nicht so weit. Bei Aussetzern hilft es nur mit, siehe speak
        for (int r = 0; r < BLUETOOTH; r++) if (now - n.heard.get(r) < FRESH && now >= n.shakyUntil.get(r) && live(n, r) != null) return live(n, r);
        for (int r = 0; r < BLUETOOTH; r++) if (now - n.heard.get(r) < FRESH && live(n, r) != null) return live(n, r);
        for (int r = 0; r < RANKS; r++) if (live(n, r) != null) return live(n, r);
        return null;
    }

    private Link live(Node n, int rank) {
        Link l = n.links.get(rank);
        return l != null && clock.getAsLong() - n.heard.get(rank) < LINK_TIMEOUT ? l : null;
    }

    private static void hear(Node n, Link from, long now) {
        int r = from.rank();
        if (n.links.get(r) != null && now - n.heard.get(r) > GAP) n.shakyUntil.set(r, now + SHAKY); // da ging etwas verloren
        n.links.set(r, from);
        n.heard.set(r, now);
    }

    /** Gehen auf dem benutzten Weg gerade Pakete verloren? */
    private boolean shaky(Node n, Link used) {
        long now = clock.getAsLong();
        return now - n.heard.get(used.rank()) > GAP || now < n.shakyUntil.get(used.rank());
    }

    /**
     * Sprache senden. Am Rand der Reichweite ueber alle Wege zugleich, und den vorletzten Abschnitt noch einmal:
     * Einzelne Aussetzer sind dann nicht zu hoeren. Doppelte verwirft der Empfaenger.
     */
    private void speak(Packet p, Packet again, Node n) {
        Link l = link(n);
        if (l == null) return;
        pass(p, l);
        if (n.companion || !shaky(n, l)) return;
        for (int r = 0; r < RANKS; r++) {
            Link other = live(n, r);
            if (other != null && other != l) pass(p, other);
        }
        if (again != null) pass(again, l);
    }

    // ---- Senden ----

    /** Einmal pro Sekunde: eigene Kennung ueber alle Wege verbreiten. */
    synchronized void tick(Collection<? extends Link> announce) {
        long now = clock.getAsLong();
        nodes.values().removeIf(n -> now - n.seen > NODE_TIMEOUT);
        List<Integer> ids = new ArrayList<>();
        for (Node n : nodes.values()) if (link(n) != null) ids.add(n.id);
        byte[] n = name.getBytes(StandardCharsets.UTF_8);
        ByteBuffer b = ByteBuffer.allocate(1 + ids.size() * 4 + Chat.CHANNELS * 4 + n.length).put((byte) ids.size());
        for (int i : ids) b.putInt(i);
        for (int c = 1; c <= Chat.CHANNELS; c++) b.putInt(chat.digest(c));
        emit(Packet.BEACON, b.put(n).array(), announce);
        if (version != null && ticks++ % 4 == 0) emit(Packet.VERSION, version, announce);
    }

    synchronized void bye(Collection<? extends Link> announce) {
        emit(Packet.BYE, new byte[0], announce);
    }

    /** Sendet einen Abschnitt Sprache; nur waehrend gesprochen wird. */
    synchronized void sound(byte[] payload) {
        talkedOn.set(channel - 1, clock.getAsLong());
        Packet p = own(Packet.AUDIO, Packet.VOICE, soundSeq++, payload);
        for (Node n : nodes.values()) speak(p, beforeLast, n);
        beforeLast = last;
        last = p;
    }

    /** Schreibt in den Chat eines Kanals. */
    synchronized Chat.Message write(int toChannel, String text, long wallClock) {
        Chat.Message m = chat.write(toChannel, author, name, text, wallClock);
        spread(m, null);
        return m;
    }

    /** Neue Nachricht an alle direkten Nachbarn, die sie nicht schon vom vorigen Absender haben. */
    private void spread(Chat.Message m, Node via) {
        Packet p = own(Packet.CHAT, Packet.LIVE, 0, m.encode());
        for (Node n : nodes.values()) if (via == null || !covered(n, via)) reply(p, n);
    }

    /** Schickt etwas nur an diesen direkten Nachbarn. */
    synchronized void send(Node n, int type, byte[] payload) { reply(own(type, 0, 0, payload), n); }

    private void reply(Packet p, Node n) {
        Link l = link(n);
        if (l != null) pass(p, l);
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
        Packet p = own(type, type == Packet.BEACON && weak ? Packet.WEAK : 0, beaconSeq++, payload);
        for (Link l : announce) pass(p, l);
        for (Node n : nodes.values()) {
            for (int r = 0; r < RANKS; r++) { // jeden Weg frisch halten, auch wenn das Netz Rundrufe verschluckt
                Link l = live(n, r);
                if (l != null && !announce.contains(l)) pass(p, l);
            }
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
        hear(via, from, now);
        via.seen = now;
        if (from.companion()) via.companion = true;
        // Chat geht von Nachbar zu Nachbar; Doppelte erkennt der Nachrichtenspeicher
        if (p.type == Packet.CHAT) {
            Chat.Message m = Chat.Message.decode(p.payload);
            if (m == null || !chat.add(m)) return;
            boolean live = (p.flags & Packet.LIVE) != 0;
            if (live) spread(m, via);
            if (arrival != null && !own(m)) arrival.accept(m, live);
            return;
        }
        if (p.type == Packet.WANT) {
            for (byte[] m : chat.missing(p.payload, CHAT_BYTES)) reply(own(Packet.CHAT, 0, 0, m), via);
            return;
        }
        if (p.type == Packet.REQUEST || p.type == Packet.DATA) {
            if (transfer != null) transfer.receive(p, via);
            return;
        }
        if (p.origin == id || departed.contains(p.origin)) return;
        Node origin = node(p.origin);
        if (origin == null || !(p.type == Packet.AUDIO ? origin.sounds : origin.beacons).accept(p.seq)) return;
        origin.seen = now;
        origin.channel = p.channel;
        origin.relays = Packet.MAX_TTL - p.ttl;
        if (p.type == Packet.BEACON) {
            origin.weak = (p.flags & Packet.WEAK) != 0;
            readBeacon(origin, p.payload, origin == via);
        }
        if (p.type == Packet.VERSION) readVersion(origin, p.payload);
        if (p.type == Packet.AUDIO && (p.flags & Packet.VOICE) != 0) {
            origin.talked = now;
            talkedOn.set(p.channel - 1, now);
        }
        if (p.type == Packet.AUDIO && p.channel == channel) {
            origin.jitter.setSlow((p.flags & Packet.SLOW) != 0);
            origin.jitter.offer(p.seq, Adpcm.decode(p.payload));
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
            if (n.id == p.origin || covered(n, via)) continue;
            if (p.type == Packet.AUDIO) speak(p, null, n);
            else reply(p, n);
        }
    }

    /** Hat n ein Paket von via schon selbst bekommen? */
    private static boolean covered(Node n, Node via) {
        return n == via || via.neighbours.contains(n.id) && n.neighbours.contains(via.id);
    }

    private Node node(int nodeId) {
        Node n = nodes.get(nodeId);
        if (n == null && nodes.size() < MAX_NODES) {
            nodes.put(nodeId, n = new Node(nodeId));
            n.seen = clock.getAsLong();
        }
        return n;
    }

    private void readBeacon(Node n, byte[] payload, boolean direct) {
        if (payload.length == 0 || payload[0] < 0 || payload.length < 1 + (payload[0] + Chat.CHANNELS) * 4) return;
        ByteBuffer b = ByteBuffer.wrap(payload);
        Set<Integer> ids = new HashSet<>();
        for (int i = b.get(); i > 0; i--) ids.add(b.getInt());
        n.neighbours = ids;
        for (int c = 1; c <= Chat.CHANNELS; c++) {
            int digest = b.getInt();
            if (direct && digest != chat.digest(c)) ask(n, c);
        }
        String s = new String(payload, b.position(), Math.min(160, b.remaining()), StandardCharsets.UTF_8);
        if (!s.isEmpty()) n.name = s;
    }

    private static void readVersion(Node n, byte[] payload) {
        if (payload.length < 6 || payload.length > 25) return;
        ByteBuffer b = ByteBuffer.wrap(payload);
        int code = b.getInt();
        boolean watch = b.get() == 1;
        String s = new String(payload, 5, payload.length - 5, StandardCharsets.UTF_8);
        if (code < 1 || !s.matches("[0-9.]+")) return;
        n.versionName = s;
        n.watch = watch;
        n.version = code;
    }

    /** Der Nachbar hat andere Nachrichten: fehlende anfordern, aber nicht bei allen Nachbarn zugleich. */
    private void ask(Node n, int c) {
        long now = clock.getAsLong();
        if (now - askedAny[c - 1] < 300 || now - n.asked[c - 1] < 1500) return;
        askedAny[c - 1] = n.asked[c - 1] = now;
        reply(own(Packet.WANT, 0, 0, chat.inventory(c)), n);
    }
}
