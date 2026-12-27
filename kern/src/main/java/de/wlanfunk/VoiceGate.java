package de.wlanfunk;

import java.util.Arrays;

/**
 * Erkennt, wann gesprochen wird; nur dann wird gesendet. Lautstaerke allein genuegt nicht: Eine Stimme schwingt in den
 * Vokalen regelmaessig (Grundton 70 bis 400 Hz), und Tonhoehe und Lautstaerke aendern sich dabei staendig.
 * Wind, Rascheln und Klappern schwingen nicht regelmaessig, Motor und Brummen aendern sich kaum.
 */
final class VoiceGate {
    static final int LOW = 0, MEDIUM = 1, HIGH = 2;
    /** Je Empfindlichkeit: Abstand zum Grundpegel, Mindestpegel, Regelmaessigkeit und noetige Stimmabschnitte. */
    private static final double[] FACTOR = {4.0, 2.8, 2.0}, MINIMUM = {500, 220, 130}, REGULAR = {0.76, 0.72, 0.68};
    private static final int[] NEEDED = {7, 5, 4};
    private static final int HOLD = 40; // 0,8 s nachlaufen lassen, damit Satzenden erhalten bleiben
    private static final int RECENT = 16, FLOOR = 200, RATE = 8000, KEEP = 400, WINDOW = 240, SHORTEST = 20, LONGEST = 114;

    private final double[] sound = new double[KEEP]; // die letzten 50 ms, gefiltert, halbe Abtastrate
    private final double[] levels = new double[FLOOR], pitches = new double[RECENT], loud = new double[RECENT];
    private double highIn, highOut, low1, low2, smooth = 200;
    private int time, hold;
    private volatile int sensitivity = MEDIUM;

    VoiceGate() { Arrays.fill(levels, 200); }

    void setSensitivity(int s) { sensitivity = Math.max(LOW, Math.min(HIGH, s)); }

    /** Beim Oeffnen des Mikrofons: der Nachlauf von frueher gilt nicht mehr. */
    void reset() {
        hold = 0;
        Arrays.fill(pitches, 0);
    }

    /** Abschnitt ist nur Echo: nichts daraus lernen, eine begonnene Durchsage laeuft schnell aus. */
    boolean echo() {
        hold = Math.max(0, hold - 4);
        return hold > 0;
    }

    /** Naechster Abschnitt vom Mikrofon; true, wenn er gesendet werden soll. */
    boolean open(short[] frame) {
        double level = filter(frame);
        return decide(level, pitch());
    }

    /** level: Lautstaerke ohne tiefes Rumpeln, pitch: Grundton in Hz oder 0, wenn es nicht nach Stimme klingt. */
    boolean decide(double level, double pitch) {
        int s = sensitivity;
        smooth += (level - smooth) * 0.4;
        double floor = Double.MAX_VALUE;
        for (double l : levels) floor = Math.min(floor, l); // leisester Moment der letzten 4 s
        levels[time % FLOOR] = smooth;
        boolean strong = level > Math.max(MINIMUM[s], floor * FACTOR[s]);
        int i = time++ % RECENT;
        pitches[i] = strong ? pitch : 0;
        loud[i] = level;
        int voiced = 0, latest = 0;
        for (int k = 0; k < RECENT; k++) if (pitches[k] > 0) voiced++;
        for (int k = 0; k < 5; k++) if (pitches[Math.floorMod(i - k, RECENT)] > 0) latest++;
        if (hold > 0 ? latest >= 2 : voiced >= NEEDED[s] && lively()) hold = HOLD;
        else if (hold > 0) hold--;
        return hold > 0;
    }

    /** Aendern sich Tonhoehe oder Lautstaerke wie beim Sprechen? Ein Dauerton oder Motor tut das nicht. */
    private boolean lively() {
        double lowest = 1000, highest = 0, quiet = Double.MAX_VALUE, loudest = 0;
        for (int k = 0; k < RECENT; k++) {
            if (pitches[k] == 0) continue;
            lowest = Math.min(lowest, pitches[k]);
            highest = Math.max(highest, pitches[k]);
            quiet = Math.min(quiet, loud[k]);
            loudest = Math.max(loudest, loud[k]);
        }
        return highest > lowest * 1.03 && loudest > quiet * 1.3;
    }

    /** Entfernt Rumpeln unter 150 Hz fuer den Pegel und Zischen ueber 1 kHz fuer die Grundtonsuche. */
    private double filter(short[] frame) {
        System.arraycopy(sound, frame.length / 2, sound, 0, KEEP - frame.length / 2);
        int at = KEEP - frame.length / 2;
        double sum = 0;
        for (int i = 0; i < frame.length; i++) {
            highOut = 0.943 * (highOut + frame[i] - highIn);
            highIn = frame[i];
            sum += highOut * highOut;
            low1 += 0.33 * (highOut - low1);
            low2 += 0.33 * (low1 - low2);
            if ((i & 1) == 1) sound[at++] = low2;
        }
        return Math.sqrt(sum / frame.length);
    }

    /** Sucht die Verschiebung, bei der sich der Schall am genauesten wiederholt. */
    private double pitch() {
        double best = 0, energy = 0;
        int lag = 0;
        int from = KEEP - WINDOW;
        for (int i = from; i < KEEP; i++) energy += sound[i] * sound[i];
        if (energy < WINDOW) return 0;
        boolean dipped = false;
        for (int l = 4; l <= LONGEST; l++) {
            double cross = 0, other = 1;
            for (int i = from; i < KEEP; i++) {
                cross += sound[i] * sound[i - l];
                other += sound[i - l] * sound[i - l];
            }
            double same = cross / Math.sqrt(energy * other);
            dipped |= same < 0.5; // vorher aehnelt sich jeder Schall noch selbst
            if (dipped && same > best + 0.02) { // kurze Verschiebungen bevorzugen, nicht das Doppelte des Grundtons
                best = same;
                lag = l;
            }
        }
        // Wiederholt es sich schon frueher, ist es ein hoher Ton: Geschirr, Piepen, Klingeln
        return best > REGULAR[sensitivity] && lag >= SHORTEST && lag < LONGEST ? (double) RATE / lag : 0;
    }
}
