package de.wlanfunk;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Gemeinsame Bausteine der Oberflaeche. */
final class Ui {
    static final int TEXT = 0xFFF1F3F5, MUTED = 0xFFA4ADB6, AMBER = 0xFFF2A33A, DARK = 0xFF14181C,
            PANEL = 0xFF29313A, GREEN = 0xFF46B37B, RED = 0xFFC93A40;

    private Ui() {}

    static int dp(Context c, int v) { return Math.round(v * c.getResources().getDisplayMetrics().density); }

    static LinearLayout page(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setGravity(Gravity.CENTER_HORIZONTAL);
        l.setPadding(dp(c, 24), dp(c, 24), dp(c, 24), dp(c, 32));
        return l;
    }

    static TextView text(LinearLayout parent, int size, int color, int top) {
        TextView t = new TextView(parent.getContext());
        t.setTextSize(size);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(parent.getContext(), top), 0, 0);
        parent.addView(t, new LinearLayout.LayoutParams(-1, -2));
        return t;
    }

    static Button button(Context c, String label, int size) {
        Button b = new Button(c);
        b.setAllCaps(false);
        b.setText(label);
        b.setTextSize(size);
        b.setStateListAnimator(null);
        return b;
    }

    static Button wide(LinearLayout parent, String label, int height, int top) {
        Button b = button(parent.getContext(), label, 18);
        paint(b, PANEL, TEXT);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        b.setMinHeight(dp(parent.getContext(), height));
        lp.topMargin = dp(parent.getContext(), top);
        parent.addView(b, lp);
        return b;
    }

    static void paint(Button b, int background, int color) {
        if (Integer.valueOf(background).equals(b.getTag())) return;
        b.setTag(background);
        GradientDrawable d = new GradientDrawable();
        d.setColor(background);
        d.setCornerRadius(dp(b.getContext(), 12));
        b.setBackground(d);
        b.setTextColor(color);
    }

    /** Setzt Text nur bei Aenderung, damit Vorleseprogramme nicht staendig unterbrochen werden. */
    static void set(TextView v, CharSequence text) {
        if (!text.toString().contentEquals(v.getText())) v.setText(text);
    }
}
