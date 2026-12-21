package de.wlanfunk;

import java.nio.ByteBuffer;

/** Ein Funkpaket. origin hat es erzeugt, via hat es zuletzt weitergereicht. */
final class Packet {
    static final int BEACON = 1, AUDIO = 2, BYE = 3;
    static final int VOICE = 1, SLOW = 2; // Merkmale: enthaelt Sprache / lief ueber Bluetooth
    static final int MAX_TTL = 6, HEADER = 20;
    private static final int MAGIC = 0x57464B32; // "WFK2"

    int type, flags, ttl, channel, origin, via, seq;
    byte[] payload = new byte[0];

    byte[] encode() {
        return ByteBuffer.allocate(HEADER + payload.length).putInt(MAGIC).put((byte) type).put((byte) flags)
                .put((byte) ttl).put((byte) channel).putInt(origin).putInt(via).putInt(seq).put(payload).array();
    }

    /** Gueltiges Paket eines anderen Geraets? Fuer die Diagnose. */
    static boolean isForeign(byte[] data, int length, int me) {
        Packet p = decode(data, 0, length);
        return p != null && p.via != me;
    }

    /** Liefert null, wenn das Paket nicht von dieser App stammt oder beschaedigt ist. */
    static Packet decode(byte[] data, int offset, int length) {
        if (length < HEADER) return null;
        ByteBuffer b = ByteBuffer.wrap(data, offset, length);
        if (b.getInt() != MAGIC) return null;
        Packet p = new Packet();
        p.type = b.get();
        p.flags = b.get();
        p.ttl = b.get();
        p.channel = b.get();
        p.origin = b.getInt();
        p.via = b.getInt();
        p.seq = b.getInt();
        p.payload = new byte[b.remaining()];
        b.get(p.payload);
        if (p.ttl < 1 || p.ttl > MAX_TTL) return null;
        if (p.type == AUDIO && p.payload.length != Adpcm.SIZE) return null;
        return p;
    }
}
