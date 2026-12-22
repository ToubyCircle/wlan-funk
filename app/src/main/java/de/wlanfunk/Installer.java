package de.wlanfunk;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;
import android.widget.Toast;

import androidx.core.content.ContextCompat;
import androidx.core.content.IntentCompat;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** Uebergibt eine geladene neue Version an Android. Der Nutzer bestaetigt dort selbst. */
final class Installer {
    private static final String RESULT = "de.wlanfunk.INSTALL";
    private final Activity activity;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            int status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Intent ask = IntentCompat.getParcelableExtra(i, Intent.EXTRA_INTENT, Intent.class);
                if (ask != null) activity.startActivity(ask);
            } else if (status != PackageInstaller.STATUS_SUCCESS && status != PackageInstaller.STATUS_FAILURE_ABORTED) {
                Log.w("wlanfunk", "Installation " + status + " " + i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE));
                toast(status == PackageInstaller.STATUS_FAILURE_STORAGE ? "Zu wenig Speicherplatz"
                        : status == PackageInstaller.STATUS_FAILURE_BLOCKED ? "Android oder Play Protect hat die Installation blockiert"
                        : "Installation fehlgeschlagen (" + status + ")");
            }
        }
    };

    Installer(Activity a) {
        activity = a;
        ContextCompat.registerReceiver(a, receiver, new IntentFilter(RESULT), ContextCompat.RECEIVER_NOT_EXPORTED);
    }

    void close() { activity.unregisterReceiver(receiver); }

    /** Darf diese App installieren? Sonst oeffnet sich die passende Einstellung. */
    boolean allowed() {
        if (activity.getPackageManager().canRequestPackageInstalls()) return true;
        toast("Bitte „Aus dieser Quelle zulassen“ einschalten und dann zurückgehen");
        activity.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", activity.getPackageName(), null)));
        return false;
    }

    void install(File apk) {
        PackageInstaller installer = activity.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams p = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        p.setAppPackageName(activity.getPackageName());
        p.setSize(apk.length());
        int id = -1;
        try {
            for (PackageInstaller.SessionInfo old : installer.getMySessions()) installer.abandonSession(old.getSessionId());
            id = installer.createSession(p);
            try (PackageInstaller.Session s = installer.openSession(id)) {
                try (InputStream in = new FileInputStream(apk); OutputStream out = s.openWrite("app", 0, apk.length())) {
                    byte[] b = new byte[65_536];
                    for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
                    s.fsync(out);
                }
                int mutable = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0; // Android traegt das Ergebnis ein
                s.commit(PendingIntent.getBroadcast(activity, id, new Intent(RESULT).setPackage(activity.getPackageName()),
                        PendingIntent.FLAG_UPDATE_CURRENT | mutable).getIntentSender());
            }
        } catch (IOException | RuntimeException e) {
            Log.w("wlanfunk", "Installation", e);
            if (id != -1) try {
                installer.abandonSession(id);
            } catch (RuntimeException ignored) {
                // schon beendet
            }
            toast("Installation fehlgeschlagen");
        }
    }

    private void toast(String text) { Toast.makeText(activity, text, Toast.LENGTH_LONG).show(); }
}
