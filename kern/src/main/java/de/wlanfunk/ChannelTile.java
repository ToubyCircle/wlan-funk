package de.wlanfunk;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Typeface;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Kachel eines Kanals: gelber Rand = gewaehlt, gruen = es wird gesendet, Punkt = enthaelt Nachrichten. */
@SuppressLint("ViewConstructor")
final class ChannelTile extends LinearLayout {
    private final int channel;
    private final TextView number, label;

    private final boolean small;

    /** small: fuer die Uhr, mit kurzen Texten. */
    ChannelTile(Context c, int channel, boolean small) {
        super(c);
        this.small = small;
        this.channel = channel;
        setOrientation(VERTICAL);
        setGravity(Gravity.CENTER);
        setClickable(true);
        setFocusable(true);
        number = Ui.text(c, 22, Ui.TEXT);
        number.setTypeface(Typeface.DEFAULT_BOLD);
        label = Ui.text(c, 12, Ui.MUTED);
        label.setSingleLine();
        for (TextView t : new TextView[]{number, label}) {
            t.setGravity(Gravity.CENTER);
            t.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(t);
        }
    }

    void update(boolean selected, boolean busy, int messages, int unread) {
        Ui.paint(this, busy ? Ui.GREEN : Ui.PANEL, selected ? Ui.AMBER : busy ? Ui.GREEN : Ui.PANEL);
        Ui.set(number, channel + (messages > 0 ? " •" : ""));
        number.setTextColor(busy ? Ui.DARK : unread > 0 ? Ui.AMBER : Ui.TEXT);
        Ui.set(label, busy ? "sendet" : unread > 0 ? unread + " neu" : messages > 0 && !small ? messages + " Nachr." : "");
        Ui.show(label, label.length() > 0); // ohne Text steht die Zahl genau in der Mitte
        label.setTextColor(busy ? Ui.DARK : unread > 0 ? Ui.AMBER : Ui.MUTED);
        String d = "Kanal " + channel + (selected ? ", gewählt" : "") + (busy ? ", es wird gesendet" : "")
                + (messages > 0 ? ", " + messages + (messages == 1 ? " Nachricht" : " Nachrichten") : "") + (unread > 0 ? ", " + unread + " neu" : "");
        if (!d.contentEquals(String.valueOf(getContentDescription()))) setContentDescription(d);
        setSelected(selected);
    }
}
