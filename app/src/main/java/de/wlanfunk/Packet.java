package de.wlanfunk;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/** Ein UDP-Paket: Kennung, Typ, Kanal, Absender, Laufnummer, Nutzdaten. */
final class Packet {
    static final int BEACON = 1, AUDIO = 2, END = 3, BYE = 4;
    static final int FRAME = 320; // 20 ms bei 16 kHz
    private static final int MAGIC = 0x57464B31, HEADER = 14; // "WFK1"

    int type, channel, sender, seq;
    byte[] payload = new byte[0];

    static byte[] encode(int type, int channel, int sender, int seq, byte[] payload) {
        return ByteBuffer.allocate(HEADER + payload.length).putInt(MAGIC)
                .put((byte) type).put((byte) channel).putInt(sender).putInt(seq).put(payload).array();
    }

    /** Liefert null, wenn das Paket nicht von dieser App stammt oder beschaedigt ist. */
    static Packet decode(byte[] data, int length) {
        if (length < HEADER) return null;
        ByteBuffer b = ByteBuffer.wrap(data, 0, length);
        if (b.getInt() != MAGIC) return null;
        Packet p = new Packet();
        p.type = b.get();
        p.channel = b.get();
        p.sender = b.getInt();
        p.seq = b.getInt();
        p.payload = new byte[b.remaining()];
        b.get(p.payload);
        if (p.type == AUDIO && p.payload.length != FRAME * 2) return null;
        return p;
    }

    static byte[] fromSamples(short[] s) {
        ByteBuffer b = ByteBuffer.allocate(s.length * 2);
        for (short v : s) b.putShort(v);
        return b.array();
    }

    short[] samples() {
        short[] s = new short[payload.length / 2];
        ByteBuffer.wrap(payload).asShortBuffer().get(s);
        return s;
    }

    String text() {
        String t = new String(payload, StandardCharsets.UTF_8);
        return t.length() > 40 ? t.substring(0, 40) : t;
    }
}
