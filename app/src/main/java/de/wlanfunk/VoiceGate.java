package de.wlanfunk;

/** Unterscheidet Sprache von Umgebungsgeraeuschen, damit Relais keine Stille weiterleiten. */
final class VoiceGate {
    private static final int HOLD = 40; // 0,8 s nachlaufen lassen, damit Satzenden erhalten bleiben
    private double floor = 200;
    private int hold;

    boolean open(short[] frame) {
        double sum = 0;
        for (short s : frame) sum += (double) s * s;
        double level = Math.sqrt(sum / frame.length);
        floor = level < floor ? floor * 0.9 + level * 0.1 : floor * 1.0005;
        if (level > Math.max(180, floor * 2.5)) hold = HOLD;
        else if (hold > 0) hold--;
        return hold > 0;
    }
}
