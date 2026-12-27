package de.wlanfunk;

import java.util.TreeMap;

/**
 * Gleicht schwankende Laufzeiten aus und sortiert Pakete. Reisst der Ton mitten im Sprechen ab, legt er beim naechsten
 * Mal mehr Vorrat an und baut ihn bei guter Verbindung wieder ab. Einzelne fehlende Abschnitte werden ueberbrueckt.
 */
final class JitterBuffer {
    private static final int MOST = 8, CALM = 500, BRIDGE = 3, QUIET = 250;
    private int start = 3, max = 26, starved = 5, extra;
    private final TreeMap<Integer, short[]> frames = new TreeMap<>();
    private boolean buffering = true;
    private int next, misses, calm, bridged;
    private short[] last;

    /** Bluetooth liefert in Schueben und braucht mehr Vorrat als WLAN. */
    synchronized void setSlow(boolean slow) {
        start = slow ? 10 : 3;
        max = slow ? 40 : 26; // der Wortanfang kommt als Paket von bis zu 20 Abschnitten
        starved = slow ? 20 : 5;
    }

    synchronized void clear() {
        frames.clear();
        buffering = true;
        misses = 0;
        last = null;
    }

    synchronized void offer(int seq, short[] frame) {
        if (buffering) {
            // Reste einer frueheren Durchsage verwerfen
            if (!frames.isEmpty() && Math.abs((long) seq - frames.firstKey()) > 20) frames.clear();
        } else if (seq < next) {
            return; // zu spaet
        }
        frames.put(seq, frame);
        if (frames.size() > max + 2 * extra) {
            while (frames.size() > start + extra) frames.pollFirstEntry();
            next = frames.firstKey();
        }
    }

    /** Naechster Abschnitt oder null fuer Stille. */
    synchronized short[] poll() {
        if (buffering) {
            if (frames.size() < start + extra) return null;
            buffering = false;
            misses = 0;
            next = frames.firstKey();
        }
        if (frames.isEmpty()) {
            if (++misses >= starved + extra) {
                buffering = true;
                last = null;
            }
            return null;
        }
        if (misses > 0) { // mitten im Sprechen leergelaufen
            extra = Math.min(MOST, extra + 2);
            calm = 0;
        } else if (++calm >= CALM) {
            extra = Math.max(0, extra - 1);
            calm = 0;
        }
        misses = 0;
        // Rueckstand in Sprechpausen aufholen, damit das Gespraech nicht dauerhaft verzoegert bleibt
        while (frames.size() > start + extra + 3 && frames.containsKey(next) && EchoGuard.level(frames.get(next)) < QUIET) frames.remove(next++);
        short[] f = frames.remove(next++);
        if (f != null) {
            bridged = 0;
            return last = f;
        }
        if (last == null || ++bridged > BRIDGE) return null;
        short[] quieter = new short[last.length]; // verloren: letzten Abschnitt leiser wiederholen
        for (int i = 0; i < quieter.length; i++) quieter[i] = (short) (last[i] * 0.6);
        return last = quieter;
    }
}
