package de.wlanfunk;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;

/** Reiter "Funk": Sprechen von App zu App. */
final class RadioPage {
    private static final int CHANNELS = 16;
    private final MainActivity activity;
    final LinearLayout view;
    private final TextView channelView, status, contacts, hint;
    private final Button main, off, allow, diagnosis;

    RadioPage(MainActivity a) {
        activity = a;
        view = Ui.page(a);
        Ui.text(view, 16, Ui.MUTED, 0).setText("Kanal");
        LinearLayout row = new LinearLayout(a);
        row.setGravity(Gravity.CENTER);
        channelView = new TextView(a);
        channelView.setTextSize(64);
        channelView.setTextColor(Ui.TEXT);
        channelView.setTypeface(Typeface.DEFAULT_BOLD);
        channelView.setGravity(Gravity.CENTER);
        int side = Ui.dp(a, 64);
        row.addView(step("−", "Kanal runter", -1), new LinearLayout.LayoutParams(side, side));
        row.addView(channelView, new LinearLayout.LayoutParams(Ui.dp(a, 120), -2));
        row.addView(step("+", "Kanal hoch", 1), new LinearLayout.LayoutParams(side, side));
        view.addView(row);

        contacts = Ui.text(view, 20, Ui.TEXT, 20);
        contacts.setLineSpacing(0, 1.3f);
        status = Ui.text(view, 16, Ui.MUTED, 8);
        hint = Ui.text(view, 16, Ui.AMBER, 12);
        view.addView(new View(a), new LinearLayout.LayoutParams(1, 0, 1));

        main = Ui.wide(view, "", 96, 24);
        main.setTextSize(20);
        main.setOnClickListener(v -> {
            Radio r = RadioService.radio;
            if (r == null) activity.startRadio();
            else r.setMuted(!r.isMuted());
            update();
        });
        off = Ui.wide(view, "Funk ausschalten", 56, 12);
        off.setOnClickListener(v -> {
            RadioService.stop(activity);
            activity.updateSoon();
        });
        allow = Ui.wide(view, "Funk ohne WLAN erlauben", 56, 12);
        allow.setOnClickListener(v -> activity.askForMesh());
        diagnosis = Ui.wide(view, "Diagnose", 56, 12);
        diagnosis.setOnClickListener(v -> showDiagnosis());
    }

    private Button step(String label, String description, int delta) {
        Button b = Ui.button(activity, label, 28);
        Ui.paint(b, Ui.PANEL, Ui.TEXT);
        b.setContentDescription(description);
        b.setOnClickListener(v -> {
            RadioService.setChannel(activity, Math.floorMod(RadioService.channel(activity) - 1 + delta, CHANNELS) + 1);
            update();
        });
        return b;
    }

    private void showDiagnosis() {
        if (RadioService.radio == null) return;
        String text = RadioService.radio.diagnosis();
        new AlertDialog.Builder(activity).setTitle("Diagnose").setMessage(text)
                .setPositiveButton("Kopieren", (d, w) -> activity.getSystemService(ClipboardManager.class)
                        .setPrimaryClip(ClipData.newPlainText("Diagnose", text)))
                .setNegativeButton("Schließen", null).show();
    }

    void update() {
        Radio r = RadioService.radio;
        boolean on = r != null;
        Ui.set(channelView, String.valueOf(RadioService.channel(activity)));
        diagnosis.setVisibility(on ? View.VISIBLE : View.GONE);
        off.setVisibility(on ? View.VISIBLE : View.GONE);
        boolean denied = on && Permissions.missing(activity, Permissions.mesh()).length > 0;
        allow.setVisibility(denied ? View.VISIBLE : View.GONE);
        Ui.set(hint, !on ? "" : denied ? "Ohne „Standort“ (genau) und „Geräte in der Nähe“ funkt die App nur im gemeinsamen WLAN."
                : r.hint() == null ? "" : r.hint());

        if (!on) {
            Ui.paint(main, Ui.AMBER, Ui.DARK);
            Ui.set(main, "Funk einschalten");
            Ui.set(contacts, "");
            Ui.set(status, "Findet andere Handys mit dieser App von selbst, mit oder ohne WLAN. Jedes Handy leitet Durchsagen an weiter entfernte weiter.");
            return;
        }
        Ui.paint(main, r.isMuted() ? Ui.RED : Ui.GREEN, r.isMuted() ? Ui.TEXT : Ui.DARK);
        Ui.set(main, r.isMuted() ? "Du bist stumm\nAntippen zum Einschalten" : "Mikrofon ist an\nAntippen zum Stummschalten");

        List<Radio.Contact> list = r.contacts();
        SpannableStringBuilder b = new SpannableStringBuilder();
        for (Radio.Contact c : list) {
            if (b.length() > 0) b.append('\n');
            int start = b.length();
            b.append(c.name).append(c.talking ? " spricht" : "")
                    .append(c.bluetooth ? " (Bluetooth)" : c.relays == 0 ? "" : c.relays == 1 ? " (über 1 Relais)" : " (über " + c.relays + " Relais)");
            b.setSpan(new ForegroundColorSpan(c.talking ? 0xFF7FD6A8 : Ui.TEXT), start, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        Ui.set(contacts, b);
        int others = r.mesh.onOtherChannels();
        String relays = others == 0 ? "" : "\n" + others + (others == 1 ? " Gerät" : " Geräte") + " auf anderen Kanälen, leiten nur weiter";
        Ui.set(status, r.micFailed() ? "Mikrofon nicht verfügbar. Nutzt es gerade eine andere App?"
                : !list.isEmpty() ? (list.size() == 1 ? "Verbunden" : list.size() + " Geräte verbunden") + relays
                : "Suche andere Handys auf diesem Kanal … Ohne WLAN kann das bis zu einer Minute dauern." + relays);
    }
}
