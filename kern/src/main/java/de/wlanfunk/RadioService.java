package de.wlanfunk;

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

import de.wlanfunk.kern.R;

import java.util.Random;

/** Haelt Funk und Chat am Laufen, auch bei ausgeschaltetem Display. */
public final class RadioService extends Service {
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
        showNotice();
        Radio r = new Radio(this, channel(this), author());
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
    }

    private void announce(Radio r, int channel) {
        if (r != radio) return;
        // In der offenen App zeigen es die Kacheln; eine Einblendung wuerde sie verdecken. Im Auto wird trotzdem vorgelesen
        if (visible && !ChatNotices.inCar(this)) return;
        // Auf der Uhr erscheint schon die Benachrichtigung des Handys
        if (getPackageManager().hasSystemFeature(PackageManager.FEATURE_WATCH) && r.mesh.paired()) return;
        ChatNotices.show(this, r.mesh, channel, r.mesh.chat.unread(channel), false);
    }

    /** Dauerhafte Benachrichtigung, die Android fuer Hintergrunddienste verlangt. */
    private void showNotice() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("funk", "Laufender Funk", NotificationManager.IMPORTANCE_LOW));
        PendingIntent tap = PendingIntent.getActivity(this, 0, open(this), PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, "funk").setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("Funk ist an").setContentText("Antippen zum Stummschalten oder Ausschalten")
                .setContentIntent(tap).setOngoing(true).build();
        int type = Build.VERSION.SDK_INT < 29 ? 0 : ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE;
        if (Build.VERSION.SDK_INT >= 30) type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, type);
        else startForeground(1, n);
    }

    // Nach einem Abbruch nicht unbemerkt mit offenem Mikrofon neu starten
    @Override public int onStartCommand(Intent intent, int flags, int startId) { return START_NOT_STICKY; }

    @Override public void onDestroy() {
        Radio r = radio;
        radio = null;
        if (r != null) r.stop();
        ChatNotices.cancelAll(this);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
