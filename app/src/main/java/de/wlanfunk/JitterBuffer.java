package de.wlanfunk;

import java.util.TreeMap;

/** Gleicht schwankende WLAN-Laufzeiten aus und sortiert Pakete. */
final class JitterBuffer {
    private static final int START = 3, MAX = 12, STARVED = 5;
    private final TreeMap<Integer, short[]> frames = new TreeMap<>();
    private boolean buffering = true;
    private int next, misses;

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
        if (frames.size() > MAX) {
            while (frames.size() > START) frames.pollFirstEntry();
            next = frames.firstKey();
        }
    }

    /** Naechster Abschnitt oder null fuer Stille. */
    synchronized short[] poll() {
        if (buffering) {
            if (frames.size() < START) return null;
            buffering = false;
            misses = 0;
            next = frames.firstKey();
        }
        if (frames.isEmpty()) {
            if (++misses >= STARVED) buffering = true;
            return null;
        }
        misses = 0;
        return frames.remove(next++);
    }
}
