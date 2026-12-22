package de.wlanfunk;

import android.app.Activity;
import android.app.RemoteInput;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.wear.input.RemoteInputIntentHelper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Die App auf der Uhr: eine scrollbare Seite, das Wichtigste oben. Auch mit Luenette oder Krone zu bedienen. */
public final class WatchActivity extends Activity {
    private static final int ASK = 1, INPUT = 2, COLUMNS = 3, MESSAGES = 10;
    private static final String TEXT = "text";
    private static final String[] LEVELS = {"niedrig", "mittel", "hoch"};

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ChannelTile[] tiles = new ChannelTile[Chat.CHANNELS];
    private LinearLayout page, controls;
    private TextView status, contacts, chat, details, outdated;
    private Button main, speaker, write, mode, level, diagnosis;
    private TalkTouch touch;
    private boolean diagnosing;
    private long diagnosed;

    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            Radio r = RadioService.radio;
            setVolumeControlStream(r == null ? AudioManager.STREAM_MUSIC : r.volumeStream());
            RadioService.unlockMic(WatchActivity.this);
            update();
            handler.postDelayed(this, 400);
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        DisplayMetrics d = getResources().getDisplayMetrics();
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        // Runde Displays: seitlich und oben so viel Rand, dass nichts abgeschnitten wird
        page.setPadding(d.widthPixels * 11 / 100, d.heightPixels * 12 / 100, d.widthPixels * 11 / 100, d.heightPixels * 30 / 100);

        status = text(13, Ui.MUTED);
        status.setMaxLines(2);
        status.setMinLines(2);
        main = button("", 60, v -> {
            Radio r = RadioService.radio;
            if (r == null) switchOn();
            else if (r.resting()) r.claim();
            else if (r.isPtt()) r.latch(!r.talking());
            else r.setMuted(!r.isMuted());
            update();
        });
        touch = new TalkTouch(main, this::update);
        controls = new LinearLayout(this);
        controls.setBaselineAligned(false);
        speaker = Ui.button(this, "", 20);
        speaker.setOnClickListener(v -> {
            RadioService.setSilent(this, !RadioService.silent(this));
            update();
        });
        Button off = Ui.button(this, "Aus", 16);
        off.setContentDescription("Funk ausschalten");
        off.setOnClickListener(v -> {
            RadioService.stop(this);
            handler.postDelayed(this::update, 300);
        });
        for (Button b : new Button[]{speaker, off}) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(this, 48), 1);
            lp.setMargins(b == off ? Ui.dp(this, 6) : 0, 0, 0, 0);
            controls.addView(b, lp);
        }
        int inset = d.widthPixels * 12 / 100; // liegt am unteren Rand, dort ist das runde Display schmaler
        controls.setPadding(inset, 0, inset, 0);
        page.addView(controls, below(6));
        write = button("Nachricht", 48, v -> askForText());
        mode = button("", 48, v -> {
            RadioService.setPtt(this, !RadioService.ptt(this));
            update();
        });
        mode.setTextSize(13);

        LinearLayout row = null;
        for (int i = 0; i < tiles.length; i++) {
            if (i % COLUMNS == 0) {
                row = new LinearLayout(this);
                row.setGravity(Gravity.CENTER);
                row.setWeightSum(COLUMNS);
                page.addView(row, below(i == 0 ? 10 : 0));
            }
            int channel = i + 1;
            tiles[i] = new ChannelTile(this, channel, true);
            tiles[i].setOnClickListener(v -> {
                RadioService.setChannel(this, channel);
                update();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(this, 52), 1);
            int gap = Ui.dp(this, 2);
            lp.setMargins(gap, gap, gap, gap);
            row.addView(tiles[i], lp);
        }
        contacts = text(14, Ui.TEXT);
        chat = text(14, Ui.TEXT);
        chat.setGravity(Gravity.START);
        level = button("", 48, v -> {
            RadioService.setSensitivity(this, (RadioService.sensitivity(this) + 1) % LEVELS.length);
            update();
        });
        outdated = text(13, Ui.AMBER);
        diagnosis = button("Diagnose", 48, v -> {
            diagnosing = !diagnosing;
            diagnosed = 0;
            update();
        });
        details = text(12, Ui.MUTED);
        details.setGravity(Gravity.START);

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(page);
        scroll.setFocusableInTouchMode(true); // nur mit Fokus kommen Luenette und Krone hier an
        setContentView(scroll);
        scroll.requestFocus();
        if (state == null) openChannel(getIntent());
    }

    private LinearLayout.LayoutParams below(int gap) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = Ui.dp(this, gap);
        return lp;
    }

    private TextView text(int size, int color) {
        TextView t = Ui.text(this, size, color);
        t.setGravity(Gravity.CENTER);
        page.addView(t, below(4));
        return t;
    }

    private Button button(String label, int height, View.OnClickListener action) {
        Button b = Ui.button(this, label, 16);
        b.setOnClickListener(action);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Ui.dp(this, height));
        lp.topMargin = Ui.dp(this, 6);
        page.addView(b, lp);
        return b;
    }

    private void update() {
        Radio r = RadioService.radio;
        boolean on = r != null;
        int channel = RadioService.channel(this);
        for (View v : new View[]{controls, write, contacts, chat, diagnosis}) Ui.show(v, on);
        Ui.show(details, on && diagnosing);
        if (!on) Ui.show(outdated, false);
        for (int i = 0; i < tiles.length; i++) {
            int c = i + 1;
            if (on) tiles[i].update(c == channel, r.mesh.busy(c), r.mesh.chat.count(c), r.mesh.chat.unread(c).size());
            else tiles[i].update(c == channel, false, 0, 0);
        }
        boolean byKey = RadioService.ptt(this);
        Ui.set(mode, byKey ? "Senden: Sprechtaste" : "Senden: automatisch");
        Ui.show(level, !byKey);
        Ui.set(level, "Empfindlichkeit: " + LEVELS[RadioService.sensitivity(this)]);
        level.setTextSize(13);
        if (!on) {
            Ui.set(status, "WLAN-Funk\nKanal " + channel);
            Ui.paint(main, Ui.AMBER, Ui.AMBER);
            main.setTextColor(Ui.DARK);
            Ui.set(main, "Einschalten");
            return;
        }
        List<Radio.Contact> here = r.contacts();
        String talking = "";
        for (Radio.Contact c : here) if (c.talking) talking = c.name + " spricht";
        Ui.set(status, "Kanal " + channel + " · " + r.way() + "\n" + (r.micFailed() ? "Mikrofon nicht verfügbar"
                : !talking.isEmpty() ? talking : here.isEmpty() ? "Sonst niemand hier" : here.size() + " hier"));
        status.setTextColor(talking.isEmpty() ? Ui.MUTED : 0xFF7FD6A8);

        boolean sending = r.sending(), resting = r.resting();
        if (resting) Ui.paint(main, Ui.PANEL, Ui.AMBER);
        else if (r.isMuted()) Ui.paint(main, Ui.RED, Ui.RED);
        else if (sending) Ui.paint(main, Ui.GREEN, Ui.GREEN);
        else Ui.paint(main, Ui.PANEL, Ui.GREEN);
        main.setTextColor(sending ? Ui.DARK : Ui.TEXT);
        Ui.set(main, resting ? "Ton ist am Handy" : r.isMuted() ? "Stumm" : sending ? "Du sendest" : byKey ? "Halten" : "Sprich los");
        main.setContentDescription(resting ? "Ton ist am Handy, antippen für die Uhr"
                : byKey ? (sending ? "Sprechtaste, du sendest" : "Sprechtaste, zum Sprechen halten")
                : r.isMuted() ? "Stumm, zum Einschalten antippen" : "Mikrofon ist an, zum Stummschalten antippen");
        boolean silent = r.isSilent();
        Ui.set(speaker, silent ? "🔇" : "🔊");
        Ui.paint(speaker, silent ? Ui.RED : Ui.PANEL, silent ? Ui.RED : Ui.PANEL);
        speaker.setContentDescription(silent ? "Lautsprecher ist stumm" : "Lautsprecher ist an");

        StringBuilder b = new StringBuilder();
        for (Radio.Contact c : r.everyone())
            b.append(b.length() == 0 ? "" : "\n").append(c.name).append(c.companion ? " (dein Handy)" : "").append(" – ")
                    .append(c.talking ? "spricht auf " : "Kanal ").append(c.channel);
        Ui.set(contacts, b.length() == 0 ? "Noch niemand gefunden" : b);
        List<Chat.Message> all = r.mesh.chat.messages(channel);
        b.setLength(0);
        for (int i = all.size() - 1; i >= Math.max(0, all.size() - MESSAGES); i--) // neueste zuerst
            b.append(b.length() == 0 ? "" : "\n\n").append(r.mesh.own(all.get(i)) ? "Ich" : all.get(i).name)
                    .append(": ").append(all.get(i).text);
        Ui.set(chat, b.length() == 0 ? "Keine Nachrichten auf Kanal " + channel : b);
        // Gelesen erst, wenn der Text wirklich zu sehen war
        if (r.mesh.chat.unread(channel).size() > 0 && chat.getGlobalVisibleRect(new android.graphics.Rect())) {
            r.mesh.chat.markRead(channel);
            ChatNotices.cancel(this, channel);
        }
        // Selten genug, um es in Ruhe lesen oder vorlesen lassen zu koennen
        long now = SystemClock.elapsedRealtime();
        String newer = r.newerVersion();
        Ui.show(outdated, newer != null);
        if (newer != null) Ui.set(outdated, "Uhren-App veraltet: Version " + newer + " gibt es als eigene Datei für die Uhr");
        if (diagnosing && now - diagnosed > 3000) {
            diagnosed = now;
            Ui.set(details, r.diagnosis());
        }
    }

    // ---- Einschalten ----

    private void switchOn() {
        List<String> wanted = new ArrayList<>(Permissions.microphone());
        wanted.addAll(Permissions.notices());
        String[] missing = Permissions.missing(this, wanted);
        if (missing.length == 0) RadioService.start(this);
        else requestPermissions(missing, ASK);
        handler.postDelayed(this::update, 300);
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code != ASK || results.length == 0) return;
        if (Permissions.missing(this, Permissions.microphone()).length == 0) RadioService.start(this);
        else Toast.makeText(this, "Ohne Mikrofon geht es nicht. Erlaube es in den Einstellungen der Uhr.", Toast.LENGTH_LONG).show();
    }

    // ---- Nachricht diktieren oder tippen ----

    private void askForText() {
        Radio r = RadioService.radio;
        if (r == null) return;
        Intent i = RemoteInputIntentHelper.createActionRemoteInputIntent();
        RemoteInputIntentHelper.putRemoteInputsExtra(i, Collections.singletonList(
                new RemoteInput.Builder(TEXT).setLabel("Nachricht an Kanal " + RadioService.channel(this)).build()));
        try {
            r.setPaused(true); // das Diktat soll nicht ueber Funk zu hoeren sein
            startActivityForResult(i, INPUT);
        } catch (ActivityNotFoundException e) {
            r.setPaused(false);
            Toast.makeText(this, "Keine Texteingabe gefunden", Toast.LENGTH_LONG).show();
        }
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        Radio r = RadioService.radio;
        if (code != INPUT || r == null) return;
        r.setPaused(false);
        Bundle b = data == null ? null : RemoteInput.getResultsFromIntent(data);
        CharSequence said = b == null ? null : b.getCharSequence(TEXT);
        if (said != null && said.toString().trim().length() > 0) r.write(RadioService.channel(this), said.toString().trim(), null);
    }

    /** Auch wenn das Diktat ohne Ergebnis endete, muss das Mikrofon danach wieder an sein. */
    @Override protected void onResume() {
        super.onResume();
        if (RadioService.radio != null) RadioService.radio.setPaused(false);
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        openChannel(intent);
    }

    private void openChannel(Intent intent) {
        int channel = intent.getIntExtra(RadioService.CHANNEL, 0);
        if (channel >= 1 && channel <= Chat.CHANNELS) RadioService.setChannel(this, channel);
    }

    @Override protected void onStart() {
        super.onStart();
        RadioService.visible = true;
        handler.post(refresh);
    }

    @Override protected void onStop() {
        touch.release();
        RadioService.visible = false;
        handler.removeCallbacksAndMessages(null);
        super.onStop();
    }
}
