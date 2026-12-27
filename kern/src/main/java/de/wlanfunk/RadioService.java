package de.wlanfunk;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import de.wlanfunk.kern.R;

import java.util.Random;

/** Haelt Funk und Chat am Laufen, auch bei ausgeschaltetem Display. */
public final class RadioService extends Service {
    private static final int PROBLEM = 3, NEWER = 4;
    static final String CHANNEL = "channel";
    static volatile Radio radio;
    /** Ist die App gerade offen? */
    static volatile boolean visible;

    static void start(Context c) { c.startForegroundService(new Intent(c, RadioService.class)); }

    static void stop(Context c) { c.stopService(new Intent(c, RadioService.class)); }

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("funk", MODE_PRIVATE); }

    static int channel(Context c) { return Math.min(Chat.CHANNELS, prefs(c).getInt("channel", 1)); }

    static void setChannel(Context c, int channel) {
        prefs(c).edit().putInt("channel", channel).apply();
        if (radio != null) radio.setChannel(channel);
    }

    static int sensitivity(Context c) { return prefs(c).getInt("vox", VoiceGate.MEDIUM); }

    static void setSensitivity(Context c, int s) {
        prefs(c).edit().putInt("vox", s).apply();
        if (radio != null) radio.setSensitivity(s);
    }

    /** Sprechtaste statt Spracherkennung; jedes Geraet merkt sich seine eigene Einstellung. */
    static boolean ptt(Context c) { return prefs(c).getBoolean("ptt", false); }

    static void setPtt(Context c, boolean p) {
        prefs(c).edit().putBoolean("ptt", p).apply();
        if (radio != null) radio.setPtt(p);
    }

    static boolean silent(Context c) { return prefs(c).getBoolean("silent", false); }

    static void setSilent(Context c, boolean s) {
        prefs(c).edit().putBoolean("silent", s).apply();
        if (radio != null) radio.setSilent(s);
    }

    /** Dauerhafte Kennung, damit eigene Nachrichten auch nach einem Neustart als eigene gelten. */
    private int author() {
        SharedPreferences p = prefs(this);
        if (!p.contains("author")) p.edit().putInt("author", new Random().nextInt()).apply();
        return p.getInt("author", 0);
    }

    /** Die Uhr uebernimmt die Kennung des Handys. */
    static void setAuthor(Context c, int author) { prefs(c).edit().putInt("author", author).apply(); }

    /** Oeffnet die App, auf dem Handy wie auf der Uhr. */
    static Intent open(Context c) {
        Intent i = c.getPackageManager().getLaunchIntentForPackage(c.getPackageName());
        return (i == null ? new Intent() : i).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
    }

    @Override public void onCreate() {
        super.onCreate();
        boolean mic = showNotice();
        Radio r = new Radio(this, channel(this), author());
        r.setMicLocked(!mic);
        r.setSensitivity(sensitivity(this));
        r.setSilent(silent(this));
        r.setPtt(ptt(this));
        long started = System.currentTimeMillis();
        // Der nachgeholte Verlauf von frueher meldet sich nicht, wohl aber seither Verpasstes
        r.mesh.arrival = (m, live) -> {
            if (live || m.time > started) new Handler(Looper.getMainLooper()).post(() -> announce(r, m.channel));
        };
        r.start();
        r.openLinks();
        radio = r;
        handler.postDelayed(this::watchProblems, 5000);
    }

    private final Handler handler = new Handler(Looper.getMainLooper());
    private long warned;

    /** Blockiert etwa Quick Share die weite Verbindung, erscheint auch ohne offene App eine Meldung. */
    private void watchProblems() {
        handler.postDelayed(this::watchProblems, 5000);
        Radio r = radio;
        if (r == null) return;
        NotificationManager nm = getSystemService(NotificationManager.class);
        tellNewer(r, nm);
        long now = SystemClock.elapsedRealtime();
        if (!r.directProblem() || visible) nm.cancel(PROBLEM);
        else if (warned == 0 || now - warned > 900_000) {
            warned = now;
            nm.createNotificationChannel(new NotificationChannel("problem", "Verbindungsprobleme", NotificationManager.IMPORTANCE_HIGH));
            String text = r.blocker() + ", sonst reicht der Funk nur etwa 10 m.";
            nm.notify(PROBLEM, new Notification.Builder(this, "problem").setSmallIcon(R.drawable.ic_stat)
                    .setContentTitle("Weite Verbindung blockiert").setContentText(text).setStyle(new Notification.BigTextStyle().bigText(text))
                    .setContentIntent(PendingIntent.getActivity(this, 0, open(this), PendingIntent.FLAG_IMMUTABLE)).setAutoCancel(true).build());
        }
    }

    /** Hat ein anderes Handy eine neuere Version, einmal darauf hinweisen; in der offenen App fragt sie selbst. */
    private void tellNewer(Radio r, NotificationManager nm) {
        Mesh.Node n = r.update == null ? null : r.update.newest();
        if (visible || n == null) nm.cancel(NEWER);
        else if (prefs(this).getInt("told", 0) < n.version) {
            prefs(this).edit().putInt("told", n.version).apply();
            nm.createNotificationChannel(new NotificationChannel("update", "Neue Version", NotificationManager.IMPORTANCE_HIGH));
            nm.notify(NEWER, new Notification.Builder(this, "update").setSmallIcon(R.drawable.ic_stat)
                    .setContentTitle("Neue Version " + n.versionName).setContentText(n.name + " hat sie schon. Antippen, um sie zu holen")
                    .setContentIntent(PendingIntent.getActivity(this, 0, open(this), PendingIntent.FLAG_IMMUTABLE)).setAutoCancel(true).build());
        }
    }

    private void announce(Radio r, int channel) {
        if (r != radio) return;
        // In der offenen App zeigen es die Kacheln; eine Einblendung wuerde sie verdecken. Im Auto wird trotzdem vorgelesen
        if (visible && !ChatNotices.inCar(this)) return;
        // Auf der Uhr erscheint schon die Benachrichtigung des Handys
        if (getPackageManager().hasSystemFeature(PackageManager.FEATURE_WATCH) && r.mesh.paired()) return;
        ChatNotices.show(this, r.mesh, channel, r.mesh.chat.unread(channel), false);
    }

    /** Dauerhafte Benachrichtigung, die Android fuer Hintergrunddienste verlangt; liefert, ob das Mikrofon erlaubt ist. */
    private boolean showNotice() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("funk", "Laufender Funk", NotificationManager.IMPORTANCE_LOW));
        PendingIntent tap = PendingIntent.getActivity(this, 0, open(this), PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, "funk").setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("Funk ist an").setContentText("Antippen zum Stummschalten oder Ausschalten")
                .setContentIntent(tap).setOngoing(true).build();
        if (Build.VERSION.SDK_INT < 29) {
            startForeground(1, n);
            return true;
        }
        int type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE;
        // Sonst findet sich bei ausgeschaltetem Display niemand wieder
        int place = mayLocate(this) ? ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION : 0;
        located = place != 0 && visible;
        if (Build.VERSION.SDK_INT == 29) {
            startForeground(1, n, type | place);
            return true;
        }
        // Android 11 bis 13 liefern aus dem Hintergrund nur Stille, ab 14 kommt ein Fehler
        if (Build.VERSION.SDK_INT >= 34 || visible) {
            try {
                startForeground(1, n, type | place | ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
                return true;
            } catch (SecurityException e) {
                Log.i("wlanfunk", "Start ohne Mikrofon: " + e.getMessage());
            }
        }
        startForeground(1, n, type);
        return false;
    }

    /** Laeuft der Dienst schon mit Standort? Das geht nur, wenn die App beim Anmelden offen und die Berechtigung erteilt ist. */
    private static volatile boolean located;

    private static boolean mayLocate(Context c) { return c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED; }

    private static boolean incomplete(Context c) { return radio != null && (radio.isMicLocked() || Build.VERSION.SDK_INT >= 29 && !located && mayLocate(c)); }

    /** Holt Mikrofon und Standort nach, sobald die App offen ist; tut sonst nichts. */
    static void complete(Context c) { if (incomplete(c)) start(c); }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (incomplete(this)) radio.setMicLocked(!showNotice());
        return START_NOT_STICKY; // nach einem Abbruch nicht unbemerkt mit offenem Mikrofon neu starten
    }

    @Override public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        getSystemService(NotificationManager.class).cancel(PROBLEM);
        getSystemService(NotificationManager.class).cancel(NEWER);
        Radio r = radio;
        radio = null;
        if (r != null) r.stop();
        ChatNotices.cancelAll(this);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
