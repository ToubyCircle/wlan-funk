package de.wlanfunk;

/** Zustand der Sprechtaste: gehalten, eingerastet oder losgelassen. Zeiten in Millisekunden. */
final class TalkKey {
    static final int TAIL = 300; // laeuft kurz nach, sonst fehlt das Ende des letzten Wortes
    static final int LATCHED = 60_000; // eingerastet hoechstens so lange, damit das Mikrofon nicht unbemerkt offen bleibt
    private long until = Long.MIN_VALUE;

    synchronized void hold() { until = Long.MAX_VALUE; }

    synchronized void latch(long now) { until = now + LATCHED; }

    synchronized void release(long now) { until = Math.min(until, now + TAIL); }

    synchronized void reset() { until = Long.MIN_VALUE; }

    synchronized boolean down(long now) { return now < until; }
}
