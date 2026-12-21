package de.wlanfunk;

import android.app.Activity;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/** Rahmen mit den zwei Reitern; fragt auch die Berechtigungen ab. */
public final class MainActivity extends Activity {
    private static final int ASK_RADIO = 1, ASK_NEARBY = 2, ASK_NOTICE = 3;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private RadioPage radioPage;
    private ServerPage serverPage;
    private Button radioTab, serverTab;
    private Runnable afterwards;
    private List<String> needed;
    private boolean serverShown;

    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            update();
            handler.postDelayed(this, 250);
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setVolumeControlStream(AudioManager.STREAM_VOICE_CALL);
        radioPage = new RadioPage(this);
        serverPage = new ServerPage(this);

        LinearLayout tabs = new LinearLayout(this);
        tabs.setPadding(Ui.dp(this, 16), Ui.dp(this, 12), Ui.dp(this, 16), 0);
        radioTab = tab(tabs, "Funk", false);
        serverTab = tab(tabs, "Browser-Server", true);

        FrameLayout pages = new FrameLayout(this);
        pages.addView(radioPage.view);
        pages.addView(serverPage.view);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.addView(pages);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.addView(tabs);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
        show(state != null ? state.getBoolean("server") : RadioService.radio == null && ServerService.server != null);
    }

    private Button tab(LinearLayout parent, String label, boolean server) {
        Button b = Ui.button(this, label, 16);
        b.setOnClickListener(v -> show(server));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(this, 48), 1);
        lp.setMargins(Ui.dp(this, 4), 0, Ui.dp(this, 4), 0);
        parent.addView(b, lp);
        return b;
    }

    private void show(boolean server) {
        serverShown = server;
        radioPage.view.setVisibility(server ? View.GONE : View.VISIBLE);
        serverPage.view.setVisibility(server ? View.VISIBLE : View.GONE);
        Ui.paint(radioTab, server ? Ui.DARK : Ui.PANEL, server ? Ui.MUTED : Ui.TEXT);
        Ui.paint(serverTab, server ? Ui.PANEL : Ui.DARK, server ? Ui.TEXT : Ui.MUTED);
        radioTab.setSelected(!server);
        serverTab.setSelected(server);
        update();
    }

    private void update() {
        if (serverShown) serverPage.update();
        else radioPage.update();
    }

    void updateSoon() { handler.postDelayed(this::update, 300); }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putBoolean("server", serverShown);
    }

    @Override protected void onStart() {
        super.onStart();
        handler.post(refresh);
    }

    @Override protected void onStop() {
        handler.removeCallbacksAndMessages(null);
        super.onStop();
    }

    // ---- Berechtigungen ----

    private boolean has(List<String> wanted) { return Permissions.missing(this, wanted).length == 0; }

    void startRadio() {
        List<String> wanted = new ArrayList<>(Permissions.microphone());
        wanted.addAll(Permissions.notices());
        if (RadioService.meshWanted(this)) wanted.addAll(Permissions.mesh());
        if (has(wanted)) RadioService.start(this);
        else requestPermissions(Permissions.missing(this, wanted), ASK_RADIO); // gestartet wird danach auch ohne Mesh
        updateSoon();
    }

    void startServer() {
        ServerService.start(this);
        if (!has(Permissions.notices())) requestPermissions(Permissions.missing(this, Permissions.notices()), ASK_NOTICE);
        updateSoon();
    }

    /** Fuehrt then aus, sobald die Berechtigungen vorliegen. */
    void with(List<String> wanted, Runnable then) {
        if (has(wanted)) {
            then.run();
            return;
        }
        needed = wanted;
        afterwards = then;
        requestPermissions(Permissions.missing(this, wanted), ASK_NEARBY);
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (results.length == 0) return; // Abfrage abgebrochen
        if (code == ASK_RADIO) {
            if (has(Permissions.microphone())) RadioService.start(this);
            else toast("Ohne Mikrofon geht es nicht. Erlaube es unter Einstellungen > Apps > WLAN-Funk.");
        } else if (code == ASK_NEARBY && afterwards != null) {
            if (has(needed)) afterwards.run();
            else toast(Build.VERSION.SDK_INT >= 31 ? "Bitte „Geräte in der Nähe“ für WLAN-Funk erlauben"
                    + (Build.VERSION.SDK_INT < 33 ? ", dazu den genauen Standort." : ".")
                    : "Android verlangt dafür den genauen Standort.");
            afterwards = null;
        }
        updateSoon();
    }

    private void toast(String text) { Toast.makeText(this, text, Toast.LENGTH_LONG).show(); }
}
