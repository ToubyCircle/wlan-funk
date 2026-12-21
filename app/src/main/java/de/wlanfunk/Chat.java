package de.wlanfunk;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;

/**
 * Nachrichten aller Kanaele. Jedes aktive Geraet haelt sie im Arbeitsspeicher; sie bleiben also erhalten,
 * solange irgendein Geraet laeuft. Alle behalten je Kanal dieselben neuesten, daher gleichen sich die Bestaende an.
 */
final class Chat {
    static final int CHANNELS = 8, KEEP = 100, MAX_TEXT = 300;
    private static final int MAX_BYTES = 1200;

    static final class Message implements Comparable<Message> {
        final long id, time;
        final int channel, author;
        final String name, text;
        private boolean unread = true;

        Message(long id, long time, int channel, int author, String name, String text) {
            this.id = id;
            this.time = time;
            this.channel = channel;
            this.author = author;
            this.name = name;
            this.text = text;
        }

        @Override public int compareTo(Message o) {
            return time != o.time ? Long.compare(time, o.time) : Long.compare(id, o.id);
        }

        @Override public boolean equals(Object o) { return o instanceof Message && ((Message) o).id == id; }

        @Override public int hashCode() { return Long.hashCode(id); }

        byte[] encode() {
            byte[] n = name.getBytes(StandardCharsets.UTF_8), t = text.getBytes(StandardCharsets.UTF_8);
            return ByteBuffer.allocate(22 + n.length + t.length).putLong(id).putLong(time).put((byte) channel)
                    .putInt(author).put((byte) n.length).put(n).put(t).array();
        }

        /** Liefert null bei ungueltigen Daten. */
        static Message decode(byte[] data) {
            if (data.length < 23 || data.length > 22 + 255 + MAX_BYTES) return null;
            ByteBuffer b = ByteBuffer.wrap(data);
            long id = b.getLong(), time = b.getLong();
            int channel = b.get(), author = b.getInt(), n = b.get() & 0xFF;
            if (channel < 1 || channel > CHANNELS || b.remaining() <= n) return null;
            return new Message(id, time, channel, author, new String(data, 22, n, StandardCharsets.UTF_8),
                    new String(data, 22 + n, data.length - 22 - n, StandardCharsets.UTF_8));
        }
    }

    private final List<TreeSet<Message>> channels = new ArrayList<>();
    private final Set<Long> known = new HashSet<>();
    private final Random random = new Random();
    private int version;

    Chat() { for (int i = 0; i < CHANNELS; i++) channels.add(new TreeSet<>()); }

    private TreeSet<Message> of(int channel) { return channels.get(channel - 1); }

    /** Aendert sich mit jeder neuen Nachricht. */
    synchronized int version() { return version; }

    /** Neue eigene Nachricht; steht auch bei falsch gehender Uhr hinter den vorhandenen. */
    synchronized Message write(int channel, int author, String name, String text, long clock) {
        TreeSet<Message> all = of(channel);
        long time = all.isEmpty() ? clock : Math.max(clock, all.last().time + 1);
        Message m = new Message(random.nextLong(), time, channel, author, name, text);
        m.unread = false;
        add(m);
        return m;
    }

    /** Liefert, ob die Nachricht neu war und behalten wurde. */
    synchronized boolean add(Message m) {
        if (!known.add(m.id)) return false;
        TreeSet<Message> all = of(m.channel);
        all.add(m);
        if (all.size() > KEEP) {
            Message oldest = all.pollFirst();
            known.remove(oldest.id);
            if (oldest == m) return false;
        }
        version++;
        return true;
    }

    synchronized List<Message> messages(int channel) { return new ArrayList<>(of(channel)); }

    synchronized int count(int channel) { return of(channel).size(); }

    synchronized List<Message> unread(int channel) {
        List<Message> out = new ArrayList<>();
        for (Message m : of(channel)) if (m.unread) out.add(m);
        return out;
    }

    synchronized void markRead(int channel) { for (Message m : of(channel)) m.unread = false; }

    // ---- Abgleich ----

    /** Pruefsumme eines Kanals; gleich, wenn zwei Geraete dieselben Nachrichten haben. */
    synchronized int digest(int channel) {
        long x = 0;
        for (Message m : of(channel)) x ^= m.id * 0x9E3779B97F4A7C15L;
        return (int) (x ^ x >>> 32);
    }

    /** Anfrage: Kanal und Kennungen aller vorhandenen Nachrichten. */
    synchronized byte[] inventory(int channel) {
        ByteBuffer b = ByteBuffer.allocate(1 + of(channel).size() * 8).put((byte) channel);
        for (Message m : of(channel)) b.putLong(m.id);
        return b.array();
    }

    /** Nachrichten, die dem Absender der Anfrage fehlen, neueste zuerst und hoechstens so viele Bytes. */
    synchronized List<byte[]> missing(byte[] inventory, int maxBytes) {
        List<byte[]> out = new ArrayList<>();
        if (inventory.length % 8 != 1 || inventory[0] < 1 || inventory[0] > CHANNELS) return out;
        ByteBuffer b = ByteBuffer.wrap(inventory, 1, inventory.length - 1);
        Set<Long> has = new HashSet<>();
        while (b.hasRemaining()) has.add(b.getLong());
        for (Message m : of(inventory[0]).descendingSet()) {
            if (has.contains(m.id)) continue;
            byte[] d = m.encode();
            maxBytes -= d.length;
            if (maxBytes < 0) break; // der Rest folgt auf die naechste Anfrage
            out.add(d);
        }
        return out;
    }
}
