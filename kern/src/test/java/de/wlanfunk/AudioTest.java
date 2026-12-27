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
        assertEquals(1, b.poll()[0]); // 4 fehlt: Abschnitt 3 leiser wiederholt
        assertEquals(5, b.poll()[0]);
        b.offer(4, marked(4));
        assertNull(b.poll()); // zu spaet
    }

    @Test public void bufferGrowsWhenSoundBreaksUpAndShrinksAgain() {
        JitterBuffer b = new JitterBuffer();
        int seq = 0;
        for (int i = 0; i < 3; i++) b.offer(seq++, marked(1));
        for (int i = 0; i < 3; i++) b.poll();
        assertNull(b.poll()); // Aussetzer mitten im Sprechen
        b.offer(seq++, marked(1));
        assertEquals(1, b.poll()[0]);
        for (int i = 0; i < 10; i++) b.poll(); // Ende der Durchsage
        for (int i = 0; i < 4; i++) b.offer(seq++, marked(1));
        assertNull(b.poll()); // legt jetzt fuenf statt drei zurueck
        b.offer(seq++, marked(1));
        assertEquals(1, b.poll()[0]);
        for (int i = 0; i < 1100; i++) {
            b.offer(seq++, marked(1));
            b.poll();
        }
        while (b.poll() != null) { }
        for (int i = 0; i < 10; i++) b.poll();
        for (int i = 0; i < 3; i++) b.offer(seq++, marked(1));
        assertEquals(1, b.poll()[0]); // nach ruhiger Zeit genuegen wieder drei
    }

    @Test public void bufferLimitsDelay() {
        JitterBuffer b = new JitterBuffer();
        for (int i = 0; i < 100; i++) b.offer(i, marked(i));
        int n = 0;
        while (b.poll() != null) n++;
        assertTrue(n <= 26);
    }

    // ---- Spracherkennung ----

    /** Kuenstliche Stimme: Grundton mit Obertoenen, dessen Hoehe und Lautstaerke sich mit den Silben aendern. */
    private static short[] voice(double seconds, double loud) {
        short[] v = new short[(int) (seconds * 16000)];
        double phase = 0;
        for (int i = 0; i < v.length; i++) {
            double t = i / 16000.0, syllable = Math.max(0, Math.sin(2 * Math.PI * 3 * t));
            phase += 2 * Math.PI * (130 + 25 * Math.sin(2 * Math.PI * 1.3 * t)) / 16000;
            double x = 0;
            for (int k = 1; k <= 12; k++) x += Math.sin(k * phase) / (1 + Math.abs(k - 4) * 0.5);
            v[i] = (short) (loud * syllable * x * 0.5);
        }
        return v;
    }

    /** Anteil der Zeit, in der gesendet wuerde, nach einer Sekunde Stille. */
    private static double sent(int sensitivity, short[] sound) {
        VoiceGate g = new VoiceGate();
        g.setSensitivity(sensitivity);
        for (int i = 0; i < 50; i++) assertFalse(g.open(new short[Adpcm.FRAME]));
        int open = 0, frames = sound.length / Adpcm.FRAME;
        for (int i = 0; i < frames; i++)
            if (g.open(java.util.Arrays.copyOfRange(sound, i * Adpcm.FRAME, (i + 1) * Adpcm.FRAME))) open++;
        return open / (double) frames;
    }

    private interface Wave { double at(int i); }

    private static short[] wave(Wave w) {
        short[] s = new short[20 * 16000];
        for (int i = 0; i < s.length; i++) s[i] = (short) Math.max(-32768, Math.min(32767, w.at(i)));
        return s;
    }

    @Test public void gateOpensForVoiceAtEverySensitivity() {
        for (int s = VoiceGate.LOW; s <= VoiceGate.HIGH; s++) {
            double share = sent(s, voice(10, 3000));
            assertTrue(s + ": " + share, share > 0.95); // den Anfang liefert der Vorlauf nach
        }
        assertTrue(sent(VoiceGate.HIGH, voice(10, 500)) > 0.9);
        assertEquals(0, sent(VoiceGate.LOW, voice(10, 300)), 0); // zu leise fuer "niedrig"
    }

    @Test public void gateStaysClosedForLoudNoise() {
        java.util.Random r = new java.util.Random(5);
        double[] low = new double[1];
        short[][] noises = {
                wave(i -> 3000 * r.nextGaussian()), // Rauschen
                wave(i -> (1 + Math.sin(i / 9000.0)) * 9 * (low[0] += 400 * r.nextGaussian() / 2 - low[0] * 0.05)), // Wind in Boeen
                wave(i -> 9000 * r.nextGaussian() * Math.exp(-(i % 9000) / 300.0)), // Klappern, Schritte
                wave(i -> 4000 * Math.sin(2 * Math.PI * 100 * i / 16000) + 2000 * Math.sin(2 * Math.PI * 200 * i / 16000)), // Brummen
                wave(i -> i % 16000 < 8000 ? 5000 * Math.sin(2 * Math.PI * 1000 * i / 16000) : 0), // Piepen
        };
        for (int n = 0; n < noises.length; n++)
            for (int s = VoiceGate.LOW; s <= VoiceGate.HIGH; s++) {
                double share = sent(s, noises[n]);
                assertTrue("Geraeusch " + n + ", Stufe " + s + ": " + share, share < 0.05);
            }
    }

    @Test public void gateClosesAfterSentenceAndRecoversFromMuting() {
        VoiceGate g = new VoiceGate();
        short[] v = voice(2, 3000);
        boolean open = false;
        for (int i = 0; i < 95; i++) open = g.open(java.util.Arrays.copyOfRange(v, i * Adpcm.FRAME, (i + 1) * Adpcm.FRAME));
        assertTrue(open);
        for (int i = 0; i < 25; i++) assertTrue(g.open(new short[Adpcm.FRAME])); // Nachlauf fuer das Satzende
        for (int i = 0; i < 25; i++) g.open(new short[Adpcm.FRAME]);
        assertFalse(g.open(new short[Adpcm.FRAME]));
    }

    @Test public void bufferCatchesUpInPauses() {
        JitterBuffer b = new JitterBuffer();
        int seq = 0, waiting = 20;
        for (int i = 0; i < 20; i++) b.offer(seq++, tone(i, 5000)); // Vorlauf auf einen Schlag
        for (int i = 0; i < 30; i++) {
            b.offer(seq++, tone(i, 5000));
            assertTrue(EchoGuard.level(b.poll()) > 1000); // nichts vom Wortanfang verloren
        }
        for (int i = 0; i < 20; i++) {
            b.offer(seq++, tone(i, 100));
            b.poll();
        }
        while (b.poll() != null) waiting--;
        assertTrue("Rueckstand " + (20 - waiting), 20 - waiting <= 7);
    }

    @Test public void directPausesOnlyForAWhile() {
        AskLimit a = new AskLimit();
        for (int i = 0; i < 60; i++) { // schnelles "beschaeftigt", etwa bei ausgeschaltetem WLAN, sperrt nie
            long t = 1000 + i * 5000L;
            a.request(t);
            a.failure(t + 50, true);
            assertFalse(a.paused(t + 60));
        }
        long t = 2_000_000;
        for (long pause : new long[]{300_000, 600_000, 1_200_000, 1_800_000, 1_800_000}) {
            a.request(t);
            assertTrue(a.open(t + 5000)); // Rueckfrage steht offen: nichts Neues anfordern
            a.failure(t += 5000, true); // "Abbrechen"
            assertTrue(a.paused(t + pause - 1));
            assertFalse(a.paused(t += pause));
        }
        a.reset();
        a.request(t);
        a.success(t + 6000); // "Ausschalten"
        assertFalse(a.paused(t + 6000));
        assertTrue(a.touchy());
        a.request(t);
        assertFalse(a.open(t + AskLimit.FORGOTTEN + 1));
        assertTrue(a.paused(t + AskLimit.FORGOTTEN + 1));
    }

    @Test public void coveredWindowCountsOnlyTwiceInARow() {
        AskLimit a = new AskLimit();
        a.focusLost(5);
        for (int i = 1; i < 9; i++) {
            a.request(i * 20_000);
            if (i % 2 == 0) a.focusLost(i * 20_000 + 500);
            a.success(i * 20_000 + 100);
        }
        assertFalse(a.paused(161_000));
        a.request(200_000);
        a.focusLost(200_300);
        assertTrue(a.paused(200_301));
    }

    @Test public void talkKey() {
        TalkKey k = new TalkKey();
        assertFalse(k.down(0));
        k.release(0); // Loslassen ohne Druecken darf das Mikrofon nicht oeffnen
        assertFalse(k.down(0));
        k.hold();
        assertTrue(k.down(10_000_000));
        k.release(1000);
        assertTrue(k.down(1000 + TalkKey.TAIL - 1));
        assertFalse(k.down(1000 + TalkKey.TAIL));
        k.latch(5000);
        assertTrue(k.down(5000 + TalkKey.LATCHED - 1));
        assertFalse(k.down(5000 + TalkKey.LATCHED));
        k.hold();
        k.reset();
        assertFalse(k.down(0));
    }

    // ---- Echo: zwei Handys, deren Lautsprecher in das eigene Mikrofon zurueckstrahlen ----

    /** Ein Geraet mit Spracherkennung und Echoerkennung, wie in Radio verdrahtet. */
    private static final class Phone {
        final VoiceGate gate = new VoiceGate();
        final EchoGuard speaker = new EchoGuard(true), returning = new EchoGuard(false);
        double speak(long now, double mic) {
            boolean sending = speaker.isEcho(now, mic) ? gate.echo() : gate.decide(mic, mic > 100 ? 120 + now / 20 % 7 * 4 : 0);
            if (sending) returning.original(now, mic);
            return sending ? mic : 0;
        }
        double hear(long now, double level) {
            double plays = level > 0 && !returning.isEcho(now, level) ? level : 0;
            speaker.original(now, plays);
            return plays;
        }
    }

    /** Lautstaerkeverlauf wie beim Sprechen: Silben, Woerter und Atempausen, zufaellig. */
    private static double[] speech(int seed, int frames, int from, int to) {
        java.util.Random r = new java.util.Random(seed);
        double[] v = new double[frames];
        java.util.Arrays.fill(v, 20);
        for (int t = from; t < to; ) {
            int syllable = 5 + r.nextInt(10);
            double loud = 1500 + r.nextInt(4500);
            for (int i = 0; i < syllable && t < to; i++, t++) v[t] = 20 + loud * Math.sin(Math.PI * (i + 1) / (syllable + 1));
            t += r.nextInt(5) == 0 ? 15 + r.nextInt(25) : r.nextInt(4);
        }
        return v;
    }

    private static final class Talk {
        int echoA, heardFromB, heardFromA, spokenB, spokenA;
        @Override public String toString() {
            return "Echo " + echoA + ", A versteht B " + heardFromB + "/" + spokenB + ", B versteht A " + heardFromA + "/" + spokenA;
        }
    }

    /**
     * echo: Anteil des Lautsprechers, der trotz Echounterdrueckung im Mikrofon landet.
     * room: Anteil der Stimme von A, der B unmittelbar erreicht, wenn beide im selben Raum sind.
     */
    private static Talk talk(double[] a, double[] b, double echo, double room, int measureFrom) {
        int net = 9, air = 7, len = a.length; // je 20 ms
        double[] ab = new double[len], ba = new double[len], fromB = new double[len], outA = new double[len], outB = new double[len];
        Phone pa = new Phone(), pb = new Phone();
        java.util.Random wobble = new java.util.Random(7); // echte Echos schwanken in der Staerke
        Talk r = new Talk();
        for (int t = 0; t < len; t++) {
            long now = 100_000 + t * 20L;
            double micA = a[t] + (t >= air ? outA[t - air] * echo * Math.exp(0.3 * wobble.nextGaussian()) : 0);
            double micB = b[t] + a[t] * room + (t >= air ? outB[t - air] * echo * Math.exp(0.3 * wobble.nextGaussian()) : 0);
            ab[t] = pa.speak(now, micA);
            ba[t] = pb.speak(now, micB);
            outA[t] = pa.hear(now, t >= net ? ba[t - net] : 0);
            outB[t] = pb.hear(now, t >= net ? ab[t - net] : 0);
            if (t < measureFrom) continue;
            boolean realB = false;
            for (int d = -3; d <= 3; d++) realB |= t - net + d >= 0 && t - net + d < len && b[t - net + d] > 250;
            if (outA[t] > 250 && !realB) r.echoA++;
            if (b[t - net] > 600) {
                r.spokenB++;
                if (outA[t] > 0) r.heardFromB++;
            }
            if (a[t - net] > 600) {
                r.spokenA++;
                if (outB[t] > 0) r.heardFromA++;
            }
        }
        return r;
    }

    @Test public void noEchoWhenOnlyOneTalks() {
        for (int seed = 0; seed < 20; seed++)
            for (double echo : new double[]{0.03, 0.3, 0.8}) {
                Talk r = talk(speech(seed, 1500, 50, 1400), speech(0, 1500, 0, 0), echo, 0, 50);
                assertTrue(echo + ": " + r, r.echoA <= 10); // hoechstens 0,2 s in 27 s
                assertTrue(echo + ": " + r, r.heardFromA > r.spokenA * 0.95);
            }
    }

    @Test public void bothCanTalkAtTheSameTime() {
        for (int seed = 0; seed < 20; seed++)
            for (double echo : new double[]{0, 0.03, 0.1}) { // Kopfhoerer, gute und maessige Echounterdrueckung
                Talk r = talk(speech(seed, 2000, 50, 1900), speech(seed + 100, 2000, 300, 1900), echo, 0, 400);
                assertTrue(echo + ": " + r, r.heardFromB > r.spokenB * 0.9);
                assertTrue(echo + ": " + r, r.heardFromA > r.spokenA * 0.9);
            }
    }

    @Test public void sameRoomIsSilencedAfterLearning() {
        int echo = 0;
        for (int seed = 0; seed < 20; seed++)
            echo += talk(speech(seed, 1500, 50, 1400), speech(0, 1500, 0, 0), 0.05, 0.3, 200).echoA;
        assertTrue("Echo " + echo, echo < 20 * 65); // im Mittel unter 5 % der Zeit
    }
}
