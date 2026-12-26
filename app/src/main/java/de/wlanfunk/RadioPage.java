package de.wlanfunk;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Build;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;

/** Die Oberflaeche: Kanalkacheln, Chat und Mikrofon. Auf breiten Displays steht die Bedienung links und der Chat rechts. */
final class RadioPage {
    private static final int COLUMNS = 4, WIDE = 600, VERY_WIDE = 900; // Breite in dp
    private final MainActivity activity;
    final LinearLayout view;
    private final LinearLayout top, controls;
    private final Button automatic, ptt;
    private final TalkTouch touch;
    private boolean wide;
    private final TextView status, contacts, hint, intro;
    private final ChannelTile[] tiles = new ChannelTile[Chat.CHANNELS];
    private final ChatView chat;
    private final Button main, speaker, off, allow, upgrade, more;

    RadioPage(MainActivity a) {
        activity = a;
        view = new LinearLayout(a);
        int side = Ui.dp(a, 16);
        view.setPadding(side, Ui.dp(a, 8), side, side);

        LinearLayout header = new LinearLayout(a);
        header.setGravity(Gravity.CENTER_VERTICAL);
        status = Ui.text(a, 18, Ui.TEXT);
        status.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(status, new LinearLayout.LayoutParams(0, -2, 1));
        status.setOnClickListener(v -> showEveryone());
        more = Ui.button(a, "⋮", 22);
        Ui.paint(more, Ui.DARK, Ui.DARK);
        more.setContentDescription("Mehr");
        more.setOnClickListener(v -> openMenu());
        header.addView(more, new LinearLayout.LayoutParams(Ui.dp(a, 48), Ui.dp(a, 48)));

        top = new LinearLayout(a);
        top.setOrientation(LinearLayout.VERTICAL);
        top.addView(header, new LinearLayout.LayoutParams(-1, Ui.dp(a, 48)));
        int gap = Ui.dp(a, 4);
        LinearLayout row = null;
        for (int i = 0; i < tiles.length; i++) {
            if (i % COLUMNS == 0) {
                row = new LinearLayout(a);
                row.setPadding(-gap, 0, -gap, 0);
                top.addView(row);
            }
            int channel = i + 1;
            tiles[i] = new ChannelTile(a, channel, false);
            tiles[i].setOnClickListener(v -> {
                RadioService.setChannel(activity, channel);
                update();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(a, 64), 1);
            lp.setMargins(gap, gap, gap, gap);
            row.addView(tiles[i], lp);
        }
        contacts = Ui.text(a, 15, Ui.MUTED);
        contacts.setPadding(0, gap, 0, 0);
        top.addView(contacts);
        hint = Ui.text(a, 15, Ui.AMBER);
        hint.setPadding(0, gap, 0, gap);
        hint.setOnClickListener(v -> {
            Radio r = RadioService.radio;
            if (r == null) return;
            if (!r.isWifiOn()) a.startActivity(new Intent(Build.VERSION.SDK_INT >= 29 ? Settings.Panel.ACTION_WIFI : Settings.ACTION_WIFI_SETTINGS));
            else r.retryDirect();
        });
        top.addView(hint);
        allow = Ui.button(a, "Funk ohne WLAN erlauben", 16);
        allow.setOnClickListener(v -> activity.askForMesh());
        top.addView(allow, new LinearLayout.LayoutParams(-1, Ui.dp(a, 48)));
        upgrade = Ui.button(a, "", 15);
        upgrade.setOnClickListener(v -> {
            activity.upgrade();
            update();
        });
        LinearLayout.LayoutParams up = new LinearLayout.LayoutParams(-1, -2);
        up.topMargin = gap;
        upgrade.setMinHeight(Ui.dp(a, 48));
        top.addView(upgrade, up);
        chat = new ChatView(a);
        intro = Ui.text(a, 17, Ui.MUTED);
        intro.setGravity(Gravity.CENTER);
        intro.setText("Findet andere Handys mit dieser App von selbst, mit oder ohne WLAN. Gesendet wird nur, wenn du sprichst oder die Sprechtaste hältst; Musik läuft nebenher weiter.");

        controls = new LinearLayout(a);
        controls.setOrientation(LinearLayout.VERTICAL);
        LinearLayout modes = new LinearLayout(a);
        modes.setBaselineAligned(false);
        automatic = Ui.button(a, "Automatisch", 15);
        automatic.setOnClickListener(v -> setPtt(false));
        modes.addView(automatic, new LinearLayout.LayoutParams(0, Ui.dp(a, 40), 1));
        ptt = Ui.button(a, "Sprechtaste", 15);
        ptt.setOnClickListener(v -> setPtt(true));
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(0, Ui.dp(a, 40), 1);
        mp.leftMargin = Ui.dp(a, 8);
        modes.addView(ptt, mp);
        LinearLayout.LayoutParams above = new LinearLayout.LayoutParams(-1, -2);
        above.bottomMargin = Ui.dp(a, 8);
        controls.addView(modes, above);
        LinearLayout buttons = new LinearLayout(a);
        controls.addView(buttons);
        buttons.setBaselineAligned(false); // sonst verschiebt das groessere Lautsprecher-Symbol die Tasten
        main = Ui.button(a, "", 18);
        main.setOnClickListener(v -> {
            Radio r = RadioService.radio;
            if (r == null) activity.startRadio();
            else if (r.resting()) r.claim();
            else if (r.isPtt()) r.latch(!r.talking());
            else r.setMuted(!r.isMuted());
            update();
        });
        touch = new TalkTouch(main, this::update);
        buttons.addView(main, new LinearLayout.LayoutParams(0, Ui.dp(a, 64), 1));
        speaker = Ui.button(a, "", 24);
        speaker.setOnClickListener(v -> {
            RadioService.setSilent(activity, !RadioService.silent(activity));
            update();
        });
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(Ui.dp(a, 72), Ui.dp(a, 64));
        sp.leftMargin = Ui.dp(a, 8);
        buttons.addView(speaker, sp);
        off = Ui.button(a, "Aus", 18);
        off.setContentDescription("Funk ausschalten");
        off.setOnClickListener(v -> {
            RadioService.stop(activity);
            activity.updateSoon();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dp(a, 72), Ui.dp(a, 64));
        lp.leftMargin = Ui.dp(a, 8);
        buttons.addView(off, lp);
        controls.setPadding(0, Ui.dp(a, 8), 0, 0);
        arrange();

        // Bei offener Tastatur bleibt sonst kein Platz fuer den Chat
        view.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            boolean tight = !wide && b - t < Ui.dp(a, 440) && chat.keyboardOpen();
            if (tight == (top.getVisibility() == View.GONE)) return;
            v.post(() -> {
                Ui.show(top, !tight);
                Ui.show(controls, !tight);
            });
        });
    }

    /** Ordnet alles passend zur Breite an; auch nach Drehen, Aufklappen oder im geteilten Bildschirm. */
    void arrange() {
        int width = activity.getResources().getConfiguration().screenWidthDp;
        wide = width >= WIDE;
        for (View v : new View[]{top, chat, intro, controls})
            if (v.getParent() != null) ((ViewGroup) v.getParent()).removeView(v);
        view.removeAllViews();
        Ui.show(top, true);
        Ui.show(controls, true);
        contacts.setMaxLines(wide ? Integer.MAX_VALUE : 3);
        if (!wide) {
            view.setOrientation(LinearLayout.VERTICAL);
            view.addView(top, new LinearLayout.LayoutParams(-1, -2));
            view.addView(chat, new LinearLayout.LayoutParams(-1, 0, 1));
            view.addView(intro, new LinearLayout.LayoutParams(-1, 0, 1));
            view.addView(controls, new LinearLayout.LayoutParams(-1, -2));
            return;
        }
        view.setOrientation(LinearLayout.HORIZONTAL);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(top, new FrameLayout.LayoutParams(-1, -2));
        LinearLayout left = new LinearLayout(activity);
        left.setOrientation(LinearLayout.VERTICAL);
        left.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        left.addView(controls, new LinearLayout.LayoutParams(-1, -2));
        // Gleich breite Haelften: Bei aufgeklappten Geraeten liegt der Falz so genau dazwischen
        boolean halves = width < VERY_WIDE;
        view.addView(left, halves ? new LinearLayout.LayoutParams(0, -1, 1) : new LinearLayout.LayoutParams(Ui.dp(activity, 400), -1));
        FrameLayout right = new FrameLayout(activity);
        // Masse ausdruecklich setzen: aus der schmalen Ansicht kaeme sonst die Hoehe 0 mit
        right.addView(chat, new FrameLayout.LayoutParams(-1, -1));
        right.addView(intro, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(0, -1, 1);
        rp.leftMargin = Ui.dp(activity, 32);
        view.addView(right, rp);
    }

    private void setPtt(boolean p) {
        RadioService.setPtt(activity, p);
        update();
    }

    /** App nicht mehr zu sehen: eine gehaltene Sprechtaste gilt als losgelassen. */
    void hidden() { touch.release(); }

    private void openMenu() {
        PopupMenu m = new PopupMenu(activity, more);
        if (RadioService.radio != null) m.getMenu().add("Alle Teilnehmer").setOnMenuItemClickListener(i -> {
            showEveryone();
            return true;
        });
        if (!RadioService.ptt(activity)) m.getMenu().add("Empfindlichkeit der Spracherkennung").setOnMenuItemClickListener(i -> {
            chooseSensitivity();
            return true;
        });
        m.getMenu().add("Version").setOnMenuItemClickListener(i -> {
            showVersions();
            return true;
        });
        if (RadioService.radio != null) m.getMenu().add("Diagnose").setOnMenuItemClickListener(i -> {
            showDiagnosis();
            return true;
        });
        m.show();
    }

    private AlertDialog everyone;
    private String everyoneShown;

    /** Liste aller verbundenen Geraete; aktualisiert sich, solange sie offen ist. */
    private void showEveryone() {
        if (RadioService.radio == null) return;
        everyoneShown = everyoneText();
        everyone = new AlertDialog.Builder(activity).setTitle("Alle Teilnehmer").setMessage(everyoneShown)
                .setPositiveButton("Schließen", null).create();
        everyone.setOnDismissListener(d -> everyone = null);
        everyone.show();
    }

    private String everyoneText() {
        Radio r = RadioService.radio;
        if (r == null) return "Funk ist aus.";
        List<Radio.Contact> list = r.everyone();
        if (list.isEmpty()) return "Noch keine anderen Handys gefunden.";
        StringBuilder b = new StringBuilder();
        int channel = RadioService.channel(activity);
        for (Radio.Contact c : list)
            b.append(b.length() == 0 ? "" : "\n").append(c.talking ? "🟢 " : "• ").append(c.name)
                    .append(c.companion ? " (deine Uhr)" : "").append(" – Kanal ").append(c.channel).append(c.channel == channel ? " (deiner)" : "")
                    .append(c.talking ? ", spricht" : "")
                    .append(c.bluetooth ? ", Bluetooth" : c.relays == 0 ? ", direkt" : ", über " + c.relays + " Relais");
        return b.toString();
    }

    /** Vergleicht die eigene Version mit der aller verbundenen Geraete. */
    private void showVersions() {
        StringBuilder b = new StringBuilder("Dieses Handy: ").append(BuildInfo.version(activity));
        Radio r = RadioService.radio;
        List<Radio.Contact> list = r == null ? java.util.Collections.emptyList() : r.everyone();
        boolean outdated = false;
        for (Radio.Contact c : list) {
            outdated |= c.outdated && !c.companion;
            b.append("\n").append(c.name).append(": ").append(c.version.isEmpty() ? "ältere Version" : c.version).append(c.outdated && !c.version.isEmpty() ? " (älter)" : "");
        }
        String newer = r == null ? null : r.newerVersion();
        b.append("\n\n").append(r == null ? "Schalte den Funk ein, um mit anderen Handys zu vergleichen."
                : list.isEmpty() ? "Kein anderes Handy verbunden." : newer != null ? "Version " + newer + " ist verfügbar."
                : outdated ? "Du hast die neueste Version. Ältere Handys können sie direkt von dir holen, die Taste dafür erscheint dort von selbst."
                : "Alle sind auf dem neuesten Stand.");
        new AlertDialog.Builder(activity).setTitle("Version").setMessage(b).setPositiveButton("Schließen", null).show();
    }

    /** Taste, sobald ein anderes Handy eine neuere Version hat. */
    private void updateUpgrade(Radio r) {
        Update u = r == null ? null : r.update;
        Mesh.Node from = u == null ? null : u.newest();
        Update.State state = u == null ? Update.State.NONE : u.state();
        boolean loading = state == Update.State.LOADING, ready = state == Update.State.READY;
        Ui.show(upgrade, from != null || loading || ready);
        if (from == null && !loading && !ready) return;
        boolean near = loading || ready || u.reachable(from);
        String text = loading ? "Version " + u.version() + " wird geladen: " + u.percent() + " %"
                : ready ? "Version " + u.version() + " installieren"
                : !near && r.directBlocked() ? "Version " + from.versionName + " gibt es bei " + from.name + ". Antippen, um Wi-Fi Direct noch einmal zu versuchen"
                : !near ? "Version " + from.versionName + " gibt es bei " + from.name + ". Geht nah zusammen, WLAN muss an sein."
                : "Version " + from.versionName + " von " + from.name + " holen";
        if (state == Update.State.FAILED && near) text = u.problem() + "\n" + text;
        Ui.set(upgrade, text);
        upgrade.setEnabled(!loading && (near || r.directBlocked()));
        Ui.paint(upgrade, Ui.PANEL, near ? Ui.AMBER : Ui.PANEL);
    }

    private void chooseSensitivity() {
        String[] names = {"Niedrig – nur deutliches Sprechen, für laute Umgebung", "Mittel", "Hoch – auch leises Sprechen"};
        new AlertDialog.Builder(activity).setTitle("Empfindlichkeit")
                .setSingleChoiceItems(names, RadioService.sensitivity(activity), (d, which) -> {
                    RadioService.setSensitivity(activity, which);
                    d.dismiss();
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
        if (everyone != null) {
            String now = everyoneText();
            if (!now.equals(everyoneShown)) everyone.setMessage(now);
            everyoneShown = now;
        }
        Radio r = RadioService.radio;
        boolean on = r != null;
        int channel = RadioService.channel(activity);
        Ui.show(chat, on);
        Ui.show(intro, !on);
        Ui.show(off, on);
        Ui.show(speaker, on);
        boolean silent = RadioService.silent(activity);
        Ui.set(speaker, silent ? "🔇" : "🔊");
        Ui.paint(speaker, silent ? Ui.RED : Ui.PANEL, silent ? Ui.RED : Ui.PANEL);
        speaker.setContentDescription(silent ? "Lautsprecher ist stumm, zum Einschalten antippen"
                : "Lautsprecher ist an, zum Stummschalten antippen");
        if (on) chat.update(r, channel);
        for (int i = 0; i < tiles.length; i++) {
            int c = i + 1;
            if (on) tiles[i].update(c == channel, r.mesh.busy(c), r.mesh.chat.count(c), r.mesh.chat.unread(c).size());
            else tiles[i].update(c == channel, false, 0, 0);
        }
        boolean byKey = RadioService.ptt(activity);
        Ui.paint(automatic, Ui.PANEL, byKey ? Ui.PANEL : Ui.AMBER);
        Ui.paint(ptt, Ui.PANEL, byKey ? Ui.AMBER : Ui.PANEL);
        automatic.setTextColor(byKey ? Ui.MUTED : Ui.TEXT);
        ptt.setTextColor(byKey ? Ui.TEXT : Ui.MUTED);
        automatic.setContentDescription("Automatisch senden, sobald du sprichst" + (byKey ? "" : ", gewählt"));
        ptt.setContentDescription("Nur mit Sprechtaste senden" + (byKey ? ", gewählt" : ""));
        boolean denied = on && Permissions.missing(activity, Permissions.mesh()).length > 0;
        Ui.show(allow, denied);
        String warning = !on ? null : r.micFailed() ? "Mikrofon nicht verfügbar. Nutzt es gerade eine andere App?"
                : denied ? "Ohne „Standort“ (genau) und „Geräte in der Nähe“ funkt die App nur im gemeinsamen WLAN." : r.hint();
        Ui.show(hint, warning != null);
        Ui.set(hint, warning == null ? "" : warning);
        updateUpgrade(r);

        if (!on) {
            Ui.set(status, "WLAN-Funk");
            Ui.show(contacts, false);
            Ui.paint(main, Ui.AMBER, Ui.AMBER);
            main.setTextColor(Ui.DARK);
            Ui.set(main, "Funk einschalten");
            main.setContentDescription(null);
            return;
        }
        boolean sending = r.sending();
        boolean resting = r.resting();
        if (resting) Ui.paint(main, Ui.PANEL, Ui.AMBER);
        else if (r.isMuted()) Ui.paint(main, Ui.RED, Ui.RED);
        else if (sending) Ui.paint(main, Ui.GREEN, Ui.GREEN);
        else Ui.paint(main, Ui.PANEL, Ui.GREEN);
        main.setTextColor(sending ? Ui.DARK : Ui.TEXT);
        Ui.set(main, resting ? "Ton läuft über die Uhr" : r.isMuted() ? "Du bist stumm" : sending ? "Du sendest" : byKey ? "Halten zum Sprechen" : "Sprich einfach los");
        main.setContentDescription(resting ? "Mikrofon und Ton laufen über die Uhr, antippen, um sie auf das Handy zu holen"
                : r.isMuted() ? "Du bist stumm, zum Einschalten antippen"
                : byKey ? (sending ? "Sprechtaste, du sendest" : "Sprechtaste, zum Sprechen halten")
                : "Mikrofon ist an und sendet, sobald du sprichst. Zum Stummschalten antippen");

        List<Radio.Contact> list = r.contacts();
        int others = r.mesh.onOtherChannels(), all = list.size() + others;
        Ui.set(status, (all == 0 ? "Suche andere Handys …" : (all == 1 ? "1 Handy verbunden" : all + " Handys verbunden") + " ›")
                + (silent ? " · Ton aus" : ""));
        if (wide) { // genug Platz fuer die ganze Liste
            Ui.set(contacts, all == 0 ? "" : everyoneText());
            Ui.show(contacts, all > 0);
            return;
        }
        StringBuilder b = new StringBuilder();
        for (Radio.Contact c : list)
            b.append(b.length() == 0 ? "Hier: " : ", ").append(c.name).append(c.talking ? " spricht" : "")
                    .append(c.bluetooth ? " (Bluetooth)" : c.relays == 0 ? "" : " (über " + c.relays + " Relais)");
        if (list.isEmpty() && others > 0) b.append("Auf diesem Kanal ist sonst niemand.");
        Ui.set(contacts, b);
        Ui.show(contacts, b.length() > 0);
    }
}
