package de.wlanfunk;

/**
 * Wechselsprechen: Es ist immer nur eine Richtung offen, sonst hoert man die eigenen Worte noch einmal.
 * Das Echo entsteht, wenn das Mikrofon des anderen Geraets dessen Lautsprecher mithoert,
 * oder wenn zwei Geraete im selben Raum dieselbe Stimme aufnehmen.
 */
final class Duplex {
    /** So lange nach dem letzten lauten Ton bleibt das Mikrofon zu: Ausgabepuffer plus Nachhall im Raum. */
    static final long TAIL = 600;
    /** So lange nach dem eigenen letzten lauten Ton wird nichts abgespielt. */
    static final long OWN = 400;
    private static final double LOUD = 250, DECAY = 0.98;
    private static final long NEVER = Long.MIN_VALUE / 2;

    private long heard = NEVER, spoke = NEVER;
    private double own, incoming;

    /** Ein Abschnitt der eigenen Stimme wurde gesendet. */
    synchronized void sent(long now, double level) {
        own = Math.max(level, own * DECAY);
        if (level > LOUD) spoke = now;
    }

    synchronized boolean maySend(long now) { return now - heard >= TAIL; }

    /** Darf dieser empfangene Abschnitt abgespielt werden? Reden zwei zugleich, setzt sich der Lautere durch. */
    synchronized boolean mayPlay(long now, double level) {
        incoming = Math.max(level, incoming * DECAY);
        boolean talking = now - spoke < OWN;
        if (level <= LOUD) return !talking;
        if (talking && own >= incoming) return false;
        spoke = NEVER;
        own = 0;
        heard = now;
        return true;
    }

    static double level(short[] frame) {
        double sum = 0;
        for (short s : frame) sum += (double) s * s;
        return Math.sqrt(sum / frame.length);
    }
}
