package de.wlanfunk;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;

/** Gemeinsame Bausteine der Oberflaeche. */
final class Ui {
    static final int TEXT = 0xFFF1F3F5, MUTED = 0xFFA4ADB6, AMBER = 0xFFF2A33A, DARK = 0xFF14181C,
            PANEL = 0xFF29313A, GREEN = 0xFF46B37B, RED = 0xFFC93A40;

    private Ui() {}

    static int dp(Context c, int v) { return Math.round(v * c.getResources().getDisplayMetrics().density); }

    static TextView text(Context c, int size, int color) {
        TextView t = new TextView(c);
        t.setTextSize(size);
        t.setTextColor(color);
        return t;
    }

    static Button button(Context c, String label, int size) {
        Button b = new Button(c);
        b.setAllCaps(false);
        b.setText(label);
        b.setTextSize(size);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setPadding(dp(c, 8), 0, dp(c, 8), 0);
        b.setStateListAnimator(null);
        paint(b, PANEL, PANEL);
        b.setTextColor(TEXT);
        return b;
    }

    /** Abgerundete Flaeche mit Rand; tut nichts, wenn sie schon so aussieht. */
    static void paint(View v, int background, int border) {
        String look = background + "/" + border;
        if (look.equals(v.getTag())) return;
        v.setTag(look);
        GradientDrawable d = new GradientDrawable();
        d.setColor(background);
        d.setStroke(dp(v.getContext(), 3), border);
        d.setCornerRadius(dp(v.getContext(), 12));
        v.setBackground(d);
    }

    /** Setzt Text nur bei Aenderung, damit Vorleseprogramme nicht staendig unterbrochen werden. */
    static void set(TextView v, CharSequence text) {
        if (!text.toString().contentEquals(v.getText())) v.setText(text);
    }

    static void show(View v, boolean visible) { v.setVisibility(visible ? View.VISIBLE : View.GONE); }
}
