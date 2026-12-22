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
        for (int t = 0; t < 100; t++) assertFalse(g.open(Duplex.level(tone(t, 100))));
        assertTrue(g.open(Duplex.level(tone(0, 5000))));
        for (int t = 0; t < 30; t++) assertTrue(g.open(Duplex.level(new short[Adpcm.FRAME]))); // Nachlauf
        for (int t = 0; t < 20; t++) g.open(Duplex.level(new short[Adpcm.FRAME]));
        assertFalse(g.open(Duplex.level(new short[Adpcm.FRAME])));
    }

    @Test public void gateLearnsSteadyNoise() {
        VoiceGate g = new VoiceGate();
        int open = 0;
        for (int t = 0; t < 1000; t++) if (g.open(Duplex.level(tone(t, 1500)))) open++; // etwa Fahrgeraeusch
        assertTrue("offen " + open, open < 250); // nach rund 4 s gelernt
        assertTrue(g.open(Duplex.level(tone(0, 9000))));
    }

    @Test public void sensitivity() {
        VoiceGate low = new VoiceGate(), high = new VoiceGate();
        low.setSensitivity(VoiceGate.LOW);
        high.setSensitivity(VoiceGate.HIGH);
        for (int t = 0; t < 50; t++) {
            low.open(0);
            high.open(0);
        }
        assertFalse(low.open(150));
        assertTrue(high.open(150));
    }

    /** Ein Geraet mit Spracherkennung und Wechselsprechen, wie in Radio verdrahtet. */
    private static final class Phone {
        final VoiceGate gate = new VoiceGate();
        final Duplex duplex = new Duplex();
        boolean sending;
        double plays;
        double speak(long now, double mic) {
            sending = false;
            if (!duplex.maySend(now)) {
                gate.close();
                return -1;
            }
            sending = gate.open(mic);
            if (!sending) return -1;
            duplex.sent(now, mic);
            return mic;
        }
        void hear(long now, double level) { plays = level >= 0 && duplex.mayPlay(now, level) ? level : 0; }
    }

    /**
     * A spricht 3 s, B hoert zu. Der Lautsprecher von B landet mit 0,2 s Verzoegerung in dessen Mikrofon,
     * direct ist der Anteil der Stimme, der B im selben Raum unmittelbar erreicht. Liefert, wie lange A sich selbst hoert.
     */
    private static int echoMillis(double speaker, double direct) {
        int delay = 10; // je 20 ms fuer Uebertragung und fuer die Ausgabe
        double[] ab = new double[400], ba = new double[400], out = new double[400];
        Phone a = new Phone(), b = new Phone();
        int echo = 0;
        for (int t = 0; t < 400; t++) {
            long now = 100_000 + t * 20L;
            double voice = t >= 50 && t < 200 && t % 40 < 32 ? 4000 : 20; // Woerter mit kurzen Pausen
            ab[t] = a.speak(now, voice);
            ba[t] = b.speak(now, voice * direct + (t >= delay ? out[t - delay] * speaker : 0));
            a.hear(now, t >= delay ? ba[t - delay] : -1);
            b.hear(now, t >= delay ? ab[t - delay] : -1);
            out[t] = b.plays;
            if (a.plays > 250) echo += 20;
        }
        return echo;
    }

    @Test public void noEchoFromOtherSpeaker() {
        assertEquals(0, echoMillis(0.3, 0));
        assertEquals(0, echoMillis(1.0, 0)); // sehr lauter Lautsprecher
    }

    @Test public void noEchoWithBothPhonesInOneRoom() {
        assertEquals(0, echoMillis(0.5, 0.3));
    }

    @Test public void answerIsPossibleSoonAfterwards() {
        Phone b = new Phone();
        for (int t = 0; t < 50; t++) b.speak(t * 20L, 20);
        b.hear(1000, 4000);
        assertTrue(b.speak(1020, 4000) < 0);
        for (long now = 1040; now < 1000 + Duplex.TAIL; now += 20) b.hear(now, 20); // Nachlauf ohne Sprache sperrt nicht laenger
        assertTrue(b.speak(1000 + Duplex.TAIL, 4000) > 0);
    }

    @Test public void louderOneWinsWhenBothTalk() {
        Phone a = new Phone(), b = new Phone();
        long now = 0;
        for (; now < 1000; now += 20) {
            a.speak(now, 20);
            b.speak(now, 20);
        }
        double x = -1, y = -1;
        for (; now < 2000; now += 20) {
            a.hear(now, y);
            b.hear(now, x);
            x = a.speak(now, 5000);
            y = b.speak(now, 2000);
        }
        assertTrue(a.sending && !b.sending);
        assertTrue(b.plays > 0 && a.plays == 0);
    }
}
