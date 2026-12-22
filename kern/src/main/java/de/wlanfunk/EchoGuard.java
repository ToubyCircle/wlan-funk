package de.wlanfunk;

/**
 * Erkennt, ob ein Ton nur das Echo eines anderen ist, damit beide Seiten wie am Telefon gleichzeitig sprechen koennen.
 * Vergleicht dazu den Lautstaerkeverlauf: Ein Echo folgt dem Original mit festem Abstand und fester Staerke.
 * Ist der Ton deutlich lauter, als das Echo sein duerfte, spricht wirklich jemand.
 *
 * Wird zweimal benutzt: am Mikrofon gegen den eigenen Lautsprecher und beim Empfang gegen die eigene gesendete Stimme.
 */
final class EchoGuard {
    private static final int FRAME_MS = 20, LAGS = 50, RING = 128; // Echo bis zu 1 s spaeter
    private static final double LOUD = 15.8, MARGIN = 1.5, FORGET = 0.985; // Pegel als Wurzel, 15.8 entspricht 250
    private final double[] original = new double[RING];
    private final long[] when = new long[RING];
    private final double[] n = new double[LAGS], x = new double[LAGS], y = new double[LAGS],
            xx = new double[LAGS], xy = new double[LAGS], yy = new double[LAGS];
    private final boolean careful;
    private int seen;
    private double smooth;

    /** careful: im Zweifel, also bevor etwas gelernt wurde, als Echo behandeln. */
    EchoGuard(boolean careful) { this.careful = careful; }

    /** Der Ton, dessen Echo zu erwarten ist. */
    synchronized void original(long now, double level) {
        long slot = now / FRAME_MS;
        int i = (int) (slot % RING);
        double v = Math.sqrt(level);
        original[i] = when[i] == slot ? Math.max(original[i], v) : v;
        when[i] = slot;
    }

    private double at(long slot) {
        int i = (int) Math.floorMod(slot, RING);
        return when[i] == slot ? original[i] : 0;
    }

    private double around(long slot) { return (at(slot - 1) + at(slot) + at(slot + 1)) / 3; }

    /** Ist dieser Abschnitt nur ein Echo? Lernt dabei weiter. */
    synchronized boolean isEcho(long now, double level) {
        long slot = now / FRAME_MS;
        double v = Math.sqrt(level), loudest = 0;
        smooth += (v - smooth) * 0.5;
        for (int l = 0; l < LAGS; l++) loudest = Math.max(loudest, at(slot - l));
        if (loudest < LOUD) return false; // kein Original, also auch kein Echo

        int best = -1;
        double match = 0;
        for (int l = 0; l < LAGS; l++) {
            double c = correlation(l);
            if (c > match) {
                match = c;
                best = l;
            }
        }
        double expected;
        if (seen < 40) expected = careful ? loudest : 0;
        else if (match < 0.75) expected = 0; // kein Zusammenhang: Kopfhoerer oder gute Echounterdrueckung
        else {
            double near = 0;
            for (int d = -3; d <= 4; d++) near = Math.max(near, at(slot - best + d));
            expected = Math.max(0, mean(y, best) + slope(best) * (near - mean(x, best)));
        }
        boolean echo = v <= expected * MARGIN;
        // Echtes Dazwischenreden soll das Gelernte nicht verfaelschen
        learn(slot, echo || expected == 0 ? 1 : 0.15);
        return echo;
    }

    private void learn(long slot, double weight) {
        seen++;
        double keep = 1 - (1 - FORGET) * weight;
        for (int l = 0; l < LAGS; l++) {
            double o = around(slot - l);
            n[l] = n[l] * keep + weight;
            x[l] = x[l] * keep + weight * o;
            y[l] = y[l] * keep + weight * smooth;
            xx[l] = xx[l] * keep + weight * o * o;
            xy[l] = xy[l] * keep + weight * o * smooth;
            yy[l] = yy[l] * keep + weight * smooth * smooth;
        }
    }

    private double mean(double[] sum, int l) { return n[l] == 0 ? 0 : sum[l] / n[l]; }

    private double slope(int l) {
        double var = mean(xx, l) - mean(x, l) * mean(x, l);
        return var < 1e-6 ? 0 : (mean(xy, l) - mean(x, l) * mean(y, l)) / var;
    }

    private double correlation(int l) {
        double vx = mean(xx, l) - mean(x, l) * mean(x, l), vy = mean(yy, l) - mean(y, l) * mean(y, l);
        return vx < 1 || vy < 1 ? 0 : (mean(xy, l) - mean(x, l) * mean(y, l)) / Math.sqrt(vx * vy);
    }

    static double level(short[] frame) {
        double sum = 0;
        for (short s : frame) sum += (double) s * s;
        return Math.sqrt(sum / frame.length);
    }
}
