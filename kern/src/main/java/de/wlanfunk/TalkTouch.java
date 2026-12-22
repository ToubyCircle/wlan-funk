package de.wlanfunk;

import android.annotation.SuppressLint;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;

/** Macht aus der Haupttaste eine Sprechtaste: senden, solange der Finger darauf liegt. Bei Spracherkennung bleibt sie normal. */
final class TalkTouch implements View.OnTouchListener {
    private final View button;
    private final Runnable update;
    private boolean holding;

    TalkTouch(View button, Runnable update) {
        this.button = button;
        this.update = update;
        button.setOnTouchListener(this);
    }

    @SuppressLint("ClickableViewAccessibility") // Vorleseprogramme loesen den normalen Klick aus, der die Taste einrastet
    @Override public boolean onTouch(View v, MotionEvent e) {
        int action = e.getActionMasked();
        boolean mine = holding;
        if (action == MotionEvent.ACTION_DOWN) {
            Radio r = RadioService.radio;
            if (r == null || !r.isPtt() || r.resting()) return false;
            holding = mine = true;
            v.getParent().requestDisallowInterceptTouchEvent(true); // sonst wird beim Sprechen gescrollt
            r.talk(true);
            update.run();
            waitUntilOpen();
        } else if (holding && (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)) {
            release();
            update.run();
        }
        return mine;
    }

    /** Vibriert, sobald das Mikrofon wirklich offen ist; vorher ginge der Wortanfang verloren. */
    private void waitUntilOpen() {
        Radio r = RadioService.radio;
        if (!holding || r == null) return;
        if (!r.sending()) {
            button.postDelayed(this::waitUntilOpen, 20);
            return;
        }
        button.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        update.run();
    }

    /** Auch aufrufen, wenn die App in den Hintergrund geht. */
    void release() {
        if (!holding) return;
        holding = false;
        Radio r = RadioService.radio;
        if (r != null) r.talk(false);
    }
}
