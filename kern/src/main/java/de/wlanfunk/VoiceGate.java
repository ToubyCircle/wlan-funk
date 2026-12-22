package de.wlanfunk;

/** Erkennt, wann gesprochen wird. Nur dann wird gesendet; Umgebungsgeraeusche lernt sie als Grundpegel. */
final class VoiceGate {
    static final int LOW = 0, MEDIUM = 1, HIGH = 2;
    private static final double[] FACTOR = {4.0, 2.5, 1.8}, MINIMUM = {400, 180, 120};
    private static final int HOLD = 40; // 0,8 s nachlaufen lassen, damit Satzenden erhalten bleiben
    private double floor = 200;
    private int hold;
    private volatile int sensitivity = MEDIUM;

    void setSensitivity(int s) { sensitivity = Math.max(LOW, Math.min(HIGH, s)); }

    /**
     * receiving: Waehrend andere sprechen, kommt deren Stimme aus dem Lautsprecher zurueck ins Mikrofon.
     * Dann muss man deutlich lauter sprechen, um dazwischenzureden, sonst entsteht ein Echo.
     */
    boolean open(short[] frame, boolean receiving) {
        double sum = 0;
        for (short s : frame) sum += (double) s * s;
        double level = Math.sqrt(sum / frame.length);
        floor = level < floor ? floor * 0.9 + level * 0.1 : floor * 1.002; // steigt um etwa 10 % pro Sekunde
        int s = sensitivity;
        double threshold = Math.max(MINIMUM[s], floor * FACTOR[s]) * (receiving ? 3 : 1);
        if (level > threshold) hold = HOLD;
        else if (hold > 0) hold--;
        return hold > 0;
    }
}
