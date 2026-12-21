package de.wlanfunk;

import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/** Haelt den Funk am Laufen, auch bei ausgeschaltetem Display. */
public final class RadioService extends Service {
    static volatile Radio radio;
    static volatile Direct direct;

    static void start(Context c) { c.startForegroundService(new Intent(c, RadioService.class)); }

    static void stop(Context c) { c.stopService(new Intent(c, RadioService.class)); }

    static int channel(Context c) { return c.getSharedPreferences("funk", MODE_PRIVATE).getInt("channel", 1); }

    static void setChannel(Context c, int channel) {
        c.getSharedPreferences("funk", MODE_PRIVATE).edit().putInt("channel", channel).apply();
        if (radio != null) radio.setChannel(channel);
    }

    static boolean meshWanted(Context c) { return c.getSharedPreferences("funk", MODE_PRIVATE).getBoolean("mesh", true); }

    static void setMesh(Context c, boolean on) {
        c.getSharedPreferences("funk", MODE_PRIVATE).edit().putBoolean("mesh", on).apply();
        if (radio != null) radio.setNearby(on);
    }

    @Override public void onCreate() {
        super.onCreate();
        int type = Build.VERSION.SDK_INT < 29 ? 0 : ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE;
        if (Build.VERSION.SDK_INT >= 30) type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
        Notices.foreground(this, 2, "Funk ist an", "Antippen zum Stummschalten oder Ausschalten", type);
        Radio r = new Radio(this, channel(this));
        r.start();
        if (meshWanted(this) && Permissions.missing(this, Permissions.mesh()).length == 0) r.setNearby(true);
        radio = r;
    }

    // Nach einem Abbruch nicht unbemerkt mit offenem Mikrofon neu starten
    @Override public int onStartCommand(Intent intent, int flags, int startId) { return START_NOT_STICKY; }

    @Override public void onDestroy() {
        closeDirect();
        Radio r = radio;
        radio = null;
        if (r != null) r.stop();
        super.onDestroy();
    }

    static void openDirect(Context c, boolean host) {
        closeDirect();
        direct = new Direct(c.getApplicationContext(), host);
    }

    static void closeDirect() {
        Direct d = direct;
        direct = null;
        if (d != null) d.close();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
