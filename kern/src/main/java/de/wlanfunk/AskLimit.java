package de.wlanfunk;

/**
 * Belegt gerade etwas anderes das WLAN-Modul (Hotspot, Quick Share ...), fragt Android bei jedem Start von Wi-Fi Direct
 * nach, ob es abgeschaltet werden soll. Die App erfaehrt davon nichts; hier wird es an ihrem Verhalten erkannt:
 * Die Antwort laesst auf sich warten, oder das App-Fenster verliert gleich nach der Anfrage den Fokus.
 * Nach einem Nein oder der zweiten Rueckfrage ist Schluss, damit sie nicht staendig wiederkehrt.
 */
final class AskLimit {
    static final int DECLINED = 700, WAITED = 2500, COVERED = 1500, FORGOTTEN = 300_000;
    private long asked;
    private boolean waiting, covered, coveredBefore, reached;
    private int late, busy;

    /** Wi-Fi Direct wird angefordert. */
    void request(long now) {
        coveredBefore = covered;
        covered = false;
        asked = now;
        waiting = true;
    }

    void success(long now) {
        waiting = false;
        busy = 0;
        if (now - asked > WAITED && ++late >= 2) reached = true;
    }

    /** blocked: Android meldet "beschaeftigt", so auch nach einem Nein. */
    void failure(long now, boolean blocked) {
        waiting = false;
        busy = blocked ? busy + 1 : 0;
        if (blocked && now - asked > DECLINED || busy >= 5) reached = true;
    }

    /** Etwas hat sich vor die offene App geschoben; zaehlt nur bei zwei Anfragen in Folge. */
    void focusLost(long now) {
        if (asked == 0 || now - asked > COVERED) return;
        covered = true;
        if (coveredBefore) reached = true;
    }

    /** Steht die Antwort noch aus? Solange nichts Neues anfordern. */
    boolean open(long now) {
        if (waiting && now - asked > FORGOTTEN) {
            waiting = false;
            reached = true;
        }
        return waiting;
    }

    boolean reached() { return reached; }

    void reset() {
        waiting = covered = coveredBefore = reached = false;
        late = busy = 0;
        asked = 0;
    }
}
