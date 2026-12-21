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
    private final TextView channelView, status, contacts, meshStatus, directStatus;
    private final Button main, off, mesh, direct, diagnosis;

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
        mesh = Ui.wide(view, "", 56, 12);
        mesh.setOnClickListener(v -> {
            if (RadioService.radio != null && RadioService.radio.nearbyStatus() != null) RadioService.setMesh(activity, false);
            else activity.with(Permissions.mesh(), () -> RadioService.setMesh(activity, true));
            update();
        });
        meshStatus = Ui.text(view, 15, Ui.MUTED, 10);
        direct = Ui.wide(view, "", 56, 12);
        direct.setOnClickListener(v -> {
            if (RadioService.direct != null) RadioService.closeDirect();
            else activity.with(Permissions.direct(), this::askRole);
            update();
        });
        directStatus = Ui.text(view, 15, Ui.MUTED, 10);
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

    private void askRole() {
        new AlertDialog.Builder(activity).setTitle("Mehr Reichweite mit Wi-Fi Direct")
                .setItems(new String[]{"Verbindung öffnen (nur auf einem Handy)", "Beitreten (auf allen anderen)"},
                        (d, which) -> {
                            if (RadioService.radio != null) RadioService.openDirect(activity, which == 0);
                            update();
                        })
                .setNegativeButton("Abbrechen", null).show();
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
        Direct d = RadioService.direct;
        boolean on = r != null;
        Ui.set(channelView, String.valueOf(RadioService.channel(activity)));
        diagnosis.setVisibility(on ? View.VISIBLE : View.GONE);
        off.setVisibility(on ? View.VISIBLE : View.GONE);
        direct.setVisibility(on && Direct.supported(activity) ? View.VISIBLE : View.GONE);
        String near = on ? r.nearbyStatus() : null;
        mesh.setVisibility(on ? View.VISIBLE : View.GONE);
        Ui.set(mesh, near == null ? "Mesh ohne WLAN einschalten" : "Mesh ohne WLAN ausschalten");
        Ui.set(meshStatus, near == null ? "" : near);
        Ui.set(direct, d == null ? "Wi-Fi Direct (mehr Reichweite)" : "Wi-Fi Direct beenden");
        Ui.set(directStatus, d == null ? "" : d.status());

        if (!on) {
            Ui.paint(main, Ui.AMBER, Ui.DARK);
            Ui.set(main, "Funk einschalten");
            Ui.set(contacts, "");
            Ui.set(status, "Verbindet sich automatisch mit anderen Handys, die diese App geöffnet haben. Jedes Handy leitet Durchsagen an weiter entfernte weiter.");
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
                    .append(c.relays == 0 ? "" : c.relays == 1 ? " (über 1 Relais)" : " (über " + c.relays + " Relais)");
            b.setSpan(new ForegroundColorSpan(c.talking ? 0xFF7FD6A8 : Ui.TEXT), start, b.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        Ui.set(contacts, b);
        int others = r.mesh.onOtherChannels();
        String relays = others == 0 ? "" : "\n" + others + (others == 1 ? " Gerät" : " Geräte") + " auf anderen Kanälen, leiten nur weiter";
        Ui.set(status, r.micFailed() ? "Mikrofon nicht verfügbar. Nutzt es gerade eine andere App?"
                : !list.isEmpty() ? (list.size() == 1 ? "Verbunden" : list.size() + " Geräte verbunden") + relays
                : r.hasNetwork() || near != null ? "Suche andere Handys auf diesem Kanal …" + relays
                : "Kein WLAN. Verbinde dich mit einem WLAN oder Hotspot, oder schalte das Mesh ohne WLAN ein.");
    }
}
