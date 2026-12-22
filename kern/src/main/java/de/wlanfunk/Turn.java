package de.wlanfunk;

/**
 * Handy und Uhr gehoeren derselben Person: Nur eines von beiden hat Mikrofon und Ton, sonst entstuende ein Echo.
 * Wer zuletzt uebernommen hat, ist dran; die hoehere Nummer gilt. Eine frisch gestartete Uhr uebernimmt von selbst.
 */
final class Turn {
    private final boolean watch;
    private boolean mine = true, fresh;
    private int number;

    Turn(boolean watch) { this.watch = fresh = watch; }

    synchronized boolean mine() { return mine; }

    synchronized int number() { return number; }

    synchronized void claim() {
        number++;
        mine = true;
        fresh = false;
    }

    /** Stand des anderen Geraets; true, wenn es unseren neuen Stand gleich erfahren soll. */
    synchronized boolean hear(int theirNumber, boolean theirs) {
        if (fresh) {
            number = Math.max(number, theirNumber);
            claim();
            return true;
        }
        if (theirNumber > number) {
            number = theirNumber;
            mine = !theirs;
        } else if (theirNumber == number && theirs == mine) {
            mine = watch; // gleichzeitig uebernommen: die Uhr gewinnt
        }
        return false;
    }
}
