package de.wlanfunk;

import java.util.TreeMap;

/** Gleicht schwankende Laufzeiten aus und sortiert Pakete. */
final class JitterBuffer {
    private int start = 3, max = 12, starved = 5;
    private final TreeMap<Integer, short[]> frames = new TreeMap<>();
    private boolean buffering = true;
    private int next, misses;

    /** Bluetooth liefert in Schueben und braucht mehr Vorrat als WLAN. */
    synchronized void setSlow(boolean slow) {
        start = slow ? 10 : 3;
        max = slow ? 40 : 12;
        starved = slow ? 20 : 5;
    }

    synchronized void clear() {
        frames.clear();
        buffering = true;
        misses = 0;
    }

    synchronized void offer(int seq, short[] frame) {
        if (buffering) {
            // Reste einer frueheren Durchsage verwerfen
            if (!frames.isEmpty() && Math.abs((long) seq - frames.firstKey()) > 20) frames.clear();
        } else if (seq < next) {
            return; // zu spaet
        }
        frames.put(seq, frame);
        if (frames.size() > max) {
            while (frames.size() > start) frames.pollFirstEntry();
            next = frames.firstKey();
        }
    }

    /** Naechster Abschnitt oder null fuer Stille. */
    synchronized short[] poll() {
        if (buffering) {
            if (frames.size() < start) return null;
            buffering = false;
            misses = 0;
            next = frames.firstKey();
        }
        if (frames.isEmpty()) {
            if (++misses >= starved) buffering = true;
            return null;
        }
        misses = 0;
        return frames.remove(next++);
    }
}
