package de.wlanfunk;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.function.LongSupplier;

/**
 * Uebertraegt die App in kleinen Stuecken ueber jeden Weg, auch Bluetooth, und fordert Verlorenes nach.
 * REQUEST und DATA duerfen sich nie aendern, sonst koennen sich aeltere Versionen nicht mehr aktualisieren.
 */
final class Transfer {
    /** Ab dieser Version koennen Handys die App so weitergeben. */
    static final int SINCE = 54;
    static final int CHUNK = 1000, FAST = 24, SLOW = 6, MIN = 50_000, MAX = 60_000_000;
    private static final long PATIENCE = 60_000;
    private final Mesh mesh; // zugleich die Sperre fuer alles hier
    private final LongSupplier clock;
    private byte[] own;
    private int ownCode;

    // Laufender Empfang
    private Mesh.Node source;
    private byte[] buffer;
    private boolean[] got;
    private int code, have, first, requested;
    private long asked, progressed;

    Transfer(Mesh mesh, LongSupplier clock) {
        this.mesh = mesh;
        this.clock = clock;
        mesh.transfer = this;
    }

    /** Die eigene App, zum Weitergeben. */
    void offer(byte[] apk, int version) {
        synchronized (mesh) {
            own = apk;
            ownCode = version;
        }
    }

    void fetch(Mesh.Node from) {
        synchronized (mesh) {
            source = from;
            code = from.version;
            buffer = null;
            got = null;
            have = first = requested = 0;
            progressed = clock.getAsLong();
        }
    }

    int percent() {
        synchronized (mesh) {
            return got == null ? 0 : (int) (have * 100L / got.length);
        }
    }

    /** Oft aufrufen. Liefert die App, sobald sie vollstaendig ist, sonst null; Fehler, wenn lange nichts mehr kommt. */
    byte[] step() throws java.io.IOException {
        synchronized (mesh) {
            if (got != null && have == got.length) {
                byte[] done = buffer;
                stop();
                return done;
            }
            long now = clock.getAsLong();
            if (now - progressed > PATIENCE) {
                stop();
                throw new java.io.IOException("zu lange nichts empfangen");
            }
            if (requested <= 0 || now - asked > (mesh.rank(source) == Mesh.BLUETOOTH ? 2500 : 400)) request();
            return null;
        }
    }

    void stop() {
        synchronized (mesh) {
            source = null;
            buffer = null;
            got = null;
        }
    }

    /**
     * Wer die Datei gerade liefern kann: War das Geraet laenger weg oder hat es die App neu gestartet, fuehrt das Mesh es als neues,
     * und auch jedes andere Handy mit derselben Version hilft weiter.
     */
    private Mesh.Node provider() {
        List<Mesh.Node> all = mesh.all();
        if (all.contains(source) && mesh.rank(source) >= 0) return source;
        Mesh.Node best = null;
        for (Mesh.Node n : all)
            if (!n.watch && n.version == code && mesh.rank(n) >= 0 && (best == null || mesh.rank(n) < mesh.rank(best))) best = n;
        return best == null ? source : best;
    }

    private void request() {
        asked = clock.getAsLong();
        source = provider();
        int rank = mesh.rank(source), most = rank == Mesh.BLUETOOTH ? SLOW : FAST, count = 0;
        if (rank < 0) return; // gerade nicht erreichbar, spaeter weiter
        if (got == null) count = 1; // das erste Stueck verraet die Groesse
        else {
            while (first < got.length && got[first]) first++;
            while (first + count < got.length && count < most && !got[first + count]) count++;
        }
        requested = count;
        mesh.send(source, Packet.REQUEST, ByteBuffer.allocate(12).putInt(code).putInt(first).putInt(count).array());
    }

    /** Vom Mesh aufgerufen, das dabei gesperrt ist. */
    void receive(Packet p, Mesh.Node from) {
        ByteBuffer b = ByteBuffer.wrap(p.payload);
        if (p.type == Packet.REQUEST) {
            if (b.remaining() == 12) serve(b.getInt(), b.getInt(), b.getInt(), from);
        } else if (source != null && from.id == source.id && b.remaining() > 12) store(b);
    }

    private void serve(int wanted, int from, int count, Mesh.Node to) {
        if (own == null || wanted != ownCode || from < 0) return;
        for (int i = from; i < from + (long) Math.min(count, FAST) && (long) i * CHUNK < own.length; i++) {
            int at = i * CHUNK, n = Math.min(CHUNK, own.length - at);
            mesh.send(to, Packet.DATA, ByteBuffer.allocate(12 + n).putInt(ownCode).putInt(own.length).putInt(i).put(own, at, n).array());
        }
    }

    private void store(ByteBuffer b) {
        int theirs = b.getInt(), size = b.getInt(), i = b.getInt();
        if (theirs != code || size < MIN || size > MAX) return;
        if (got == null) {
            buffer = new byte[size];
            got = new boolean[(size + CHUNK - 1) / CHUNK];
        }
        if (size != buffer.length || i < 0 || i >= got.length || got[i]) return;
        int at = i * CHUNK, n = Math.min(CHUNK, size - at);
        if (b.remaining() != n) return;
        b.get(buffer, at, n);
        got[i] = true;
        have++;
        progressed = asked = clock.getAsLong();
        if (--requested <= 0 && have < got.length) request();
    }
}
