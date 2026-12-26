package de.wlanfunk;

/**
 * Belegt gerade etwas anderes das WLAN-Modul (Hotspot, Quick Share ...), fragt Android beim Start von Wi-Fi Direct nach,
 * ob es abgeschaltet werden soll. Die App erfaehrt davon nichts; hier wird es an ihrem Verhalten erkannt: Ein Nein kommt
 * als verspaetetes "beschaeftigt", oder das App-Fenster verliert gleich nach der Anfrage den Fokus.
 * Dann ist erst einmal Pause, jedes Mal laenger. Nie fuer immer: ohne Wi-Fi Direct reicht der Funk nur wenige Meter.
 */
final class AskLimit {
    static final int DECLINED = 1200, WAITED = 2500, COVERED = 1500, FORGOTTEN = 300_000, PAUSE = 300_000, LONGEST = 1_800_000;
    private long asked, pausedUntil;
    private boolean waiting, covered, coveredBefore, touchy;
    private int pauses;

    /** Wi-Fi Direct wird angefordert. */
    void request(long now) {
        coveredBefore = covered;
        covered = false;
        asked = now;
        waiting = true;
    }

    void success(long now) {
        waiting = false;
        if (now - asked > WAITED) touchy = true;
    }

    /** blocked: Android meldet "beschaeftigt", so auch nach einem Nein. */
    void failure(long now, boolean blocked) {
        waiting = false;
        if (blocked && now - asked > DECLINED) pause(now);
    }

    /** Etwas hat sich vor die offene App geschoben; zaehlt nur bei zwei Anfragen in Folge. */
    void focusLost(long now) {
        if (asked == 0 || covered || now - asked > COVERED) return;
        covered = true;
        if (coveredBefore) pause(now);
    }

    private void pause(long now) {
        touchy = true;
        covered = coveredBefore = false;
        pausedUntil = now + Math.min(LONGEST, (long) PAUSE << Math.min(pauses++, 5));
    }

    /** Steht die Antwort noch aus? Solange nichts Neues anfordern. */
    boolean open(long now) {
        if (waiting && now - asked > FORGOTTEN) {
            waiting = false;
            pause(now);
        }
        return waiting;
    }

    boolean paused(long now) { return now < pausedUntil; }

    long minutes(long now) { return Math.max(1, (pausedUntil - now) / 60_000); }

    /** Hat Android schon einmal nachgefragt? Dann eine bestehende Gruppe nicht ohne Not schliessen. */
    boolean touchy() { return touchy; }

    void reset() {
        waiting = covered = coveredBefore = touchy = false;
        pauses = 0;
        asked = pausedUntil = 0;
    }
}
