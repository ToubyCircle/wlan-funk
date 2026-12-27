package de.wlanfunk;

import android.annotation.TargetApi;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.content.Intent;
import android.content.res.Configuration;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.View;
import android.view.inspector.WindowInspector;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** Zeigt die Oberflaeche und fragt die Berechtigungen ab. */
public final class MainActivity extends Activity {
    private static final int ASK_RADIO = 1, ASK_MESH = 2;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private RadioPage page;
    private Installer installer;
    private boolean installing, wanted;
    /** Schon gefragte Version; die Taste bleibt danach sichtbar. */
    private int offered;
    private AlertDialog offer;
    private boolean meshAllowed = true;

    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            Radio r = RadioService.radio;
            setVolumeControlStream(r == null ? AudioManager.STREAM_MUSIC : r.volumeStream());
            RadioService.unlockMic(MainActivity.this);
            page.update();
            installWhenReady();
            offerUpdate();
            handler.postDelayed(this, 250);
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        page = new RadioPage(this);
        installer = new Installer(this);
        getSystemService(NotificationManager.class).cancel(UpdatedReceiver.ID);
        setContentView(page.view);
        if (state == null) openChannel(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        openChannel(intent);
    }

    /** Beim Antippen einer Benachrichtigung zu ihrem Kanal wechseln. */
    private void openChannel(Intent intent) {
        int channel = intent.getIntExtra(RadioService.CHANNEL, 0);
        if (channel >= 1 && channel <= Chat.CHANNELS) RadioService.setChannel(this, channel);
    }

    @Override public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        page.arrange();
        page.update();
    }

    @Override public void onWindowFocusChanged(boolean focus) {
        super.onWindowFocusChanged(focus);
        // Nur ein fremdes Fenster zaehlt, kein eigener Dialog und nicht das Verlassen der App
        long when = SystemClock.elapsedRealtime();
        if (!focus && Build.VERSION.SDK_INT >= 29) handler.postDelayed(() -> {
            if (RadioService.radio != null && RadioService.visible && !ownFocus()) RadioService.radio.focusLost(when);
        }, 400);
    }

    @TargetApi(29)
    private static boolean ownFocus() {
        for (View v : WindowInspector.getGlobalWindowViews()) if (v.hasWindowFocus()) return true;
        return false;
    }

    /** Holt die neueste Version vom Handy, das sie hat, und installiert sie; auch nach einem Fehlversuch erneut. */
    void upgrade() {
        Radio r = RadioService.radio;
        if (r == null || r.update == null) return;
        Mesh.Node from = r.update.newest();
        if (r.update.file() == null && (from == null || !r.update.reachable(from))) return; // erst verbinden
        wanted = !installer.allowed();
        if (wanted) return; // geht nach der Rueckkehr aus den Einstellungen von selbst weiter
        installing = true;
        if (r.update.file() == null) r.update.fetch(from);
    }

    /** Fragt einmal je Version, ob sie geholt werden soll. */
    private void offerUpdate() {
        Radio r = RadioService.radio;
        Mesh.Node n = r == null || r.update == null ? null : r.update.newest();
        if (n == null || n.version <= offered || r.talking() || !r.update.reachable(n) || r.update.state() != Update.State.NONE) return;
        offered = n.version;
        if (offer != null) offer.dismiss();
        offer = new AlertDialog.Builder(this).setTitle("Neue Version " + n.versionName)
                .setMessage(n.name + " hat eine neuere Version. Jetzt von dort holen? Dieses Handy hat " + BuildInfo.version(this) + ".")
                .setPositiveButton("Jetzt holen", (d, w) -> upgrade()).setNegativeButton("Später", null).show();
    }

    private void installWhenReady() {
        Radio r = RadioService.radio;
        if (!installing || r == null || r.update == null || r.update.state() == Update.State.LOADING) return;
        installing = false;
        File apk = r.update.file();
        if (apk != null) installer.install(apk);
    }

    @Override protected void onDestroy() {
        if (offer != null) offer.dismiss();
        installer.close();
        super.onDestroy();
    }

    void updateSoon() { handler.postDelayed(page::update, 300); }

    @Override protected void onStart() {
        super.onStart();
        RadioService.visible = true;
        handler.post(refresh);
        if (wanted && getPackageManager().canRequestPackageInstalls()) upgrade();
        wanted = false;
        // In den Einstellungen nachtraeglich erlaubt
        boolean allowed = has(Permissions.mesh());
        if (allowed && !meshAllowed && RadioService.radio != null) RadioService.radio.openLinks();
        meshAllowed = allowed;
    }

    @Override protected void onStop() {
        handler.removeCallbacksAndMessages(null);
        page.hidden();
        RadioService.visible = false;
        super.onStop();
    }

    // ---- Berechtigungen ----

    private boolean has(List<String> wanted) { return Permissions.missing(this, wanted).length == 0; }

    void startRadio() {
        List<String> wanted = new ArrayList<>(Permissions.microphone());
        wanted.addAll(Permissions.notices());
        wanted.addAll(Permissions.mesh());
        if (has(wanted)) RadioService.start(this);
        else requestPermissions(Permissions.missing(this, wanted), ASK_RADIO); // gestartet wird danach auch ohne Mesh
        updateSoon();
    }

    /** Fuer Funk ohne WLAN; nach endgueltiger Ablehnung fragt Android nicht mehr, dann in die Einstellungen. */
    void askForMesh() { requestPermissions(Permissions.missing(this, Permissions.mesh()), ASK_MESH); }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (results.length == 0) return; // Abfrage abgebrochen
        if (code == ASK_RADIO) {
            if (has(Permissions.microphone())) RadioService.start(this);
            else toast("Ohne Mikrofon geht es nicht. Erlaube es unter Einstellungen > Apps > WLAN-Funk.");
        } else if (code == ASK_MESH) {
            if (RadioService.radio != null) RadioService.radio.openLinks();
            for (String p : Permissions.missing(this, Permissions.mesh()))
                if (!shouldShowRequestPermissionRationale(p)) {
                    toast("Bitte „Standort“ (genau) und „Geräte in der Nähe“ erlauben");
                    startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", getPackageName(), null)));
                    break;
                }
        }
        meshAllowed = has(Permissions.mesh());
        updateSoon();
    }

    private void toast(String text) { Toast.makeText(this, text, Toast.LENGTH_LONG).show(); }
}
