package de.wlanfunk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class AudioTest {
    private static short[] tone(int frame, double level) {
        short[] f = new short[Adpcm.FRAME];
        for (int i = 0; i < f.length; i++) {
            double x = (frame * Adpcm.FRAME + i) / 16000.0 * 2 * Math.PI;
            f[i] = (short) (level * (0.6 * Math.sin(300 * x) + 0.3 * Math.sin(1300 * x) + 0.1 * Math.sin(2900 * x)));
        }
        return f;
    }

    private static short[] marked(int v) {
        short[] f = new short[Adpcm.FRAME];
        f[0] = (short) v;
        return f;
    }

    @Test public void codingKeepsSpeechClear() {
        Adpcm coder = new Adpcm();
        double signal = 0, noise = 0;
        for (int t = 0; t < 100; t++) {
            short[] in = tone(t, 10_000), out = Adpcm.decode(coder.encode(in));
            for (int i = 0; i < in.length; i++) {
                signal += (double) in[i] * in[i];
                noise += Math.pow(in[i] - out[i], 2);
            }
        }
        assertTrue(10 * Math.log10(signal / noise) > 25);
    }

    @Test public void bufferSortsAndSkipsLosses() {
        JitterBuffer b = new JitterBuffer();
        b.offer(1, marked(1));
        assertNull(b.poll());
        b.offer(3, marked(3));
        b.offer(2, marked(2));
        for (int i = 1; i <= 3; i++) assertEquals(i, b.poll()[0]);
        b.offer(5, marked(5));
        assertNull(b.poll());
        assertEquals(5, b.poll()[0]);
        b.offer(4, marked(4));
        assertNull(b.poll()); // zu spaet
    }

    @Test public void bufferLimitsDelay() {
        JitterBuffer b = new JitterBuffer();
        for (int i = 0; i < 100; i++) b.offer(i, marked(i));
        int n = 0;
        while (b.poll() != null) n++;
        assertTrue(n <= 12);
    }

    @Test public void gateOpensForSpeechOnly() {
        VoiceGate g = new VoiceGate();
        for (int t = 0; t < 100; t++) assertFalse(g.open(tone(t, 100)));
        assertTrue(g.open(tone(0, 5000)));
        for (int t = 0; t < 30; t++) assertTrue(g.open(new short[Adpcm.FRAME])); // Nachlauf
        for (int t = 0; t < 20; t++) g.open(new short[Adpcm.FRAME]);
        assertFalse(g.open(new short[Adpcm.FRAME]));
    }
}
