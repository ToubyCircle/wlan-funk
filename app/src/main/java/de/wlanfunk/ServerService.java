package de.wlanfunk;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;

/** Haelt den Webserver am Laufen, auch wenn die App im Hintergrund ist. */
public final class ServerService extends Service {
    static volatile WebServer server;
    static volatile String error;

    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;

    static void start(Context c) { c.startForegroundService(new Intent(c, ServerService.class)); }

    static void stop(Context c) { c.stopService(new Intent(c, ServerService.class)); }

    @Override public void onCreate() {
        super.onCreate();
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("server", "Server", NotificationManager.IMPORTANCE_LOW));
        PendingIntent tap = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, "server")
                .setSmallIcon(R.drawable.ic_stat).setContentTitle("WLAN-Funk läuft")
                .setContentText("Antippen für Adresse und Stopp").setContentIntent(tap).setOngoing(true).build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
        else startForeground(1, n);

        wakeLock = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "wlanfunk:server");
        wakeLock.acquire();
        wifiLock = getApplicationContext().getSystemService(WifiManager.class)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "wlanfunk");
        wifiLock.acquire();
        try {
            server = new WebServer(new File(getFilesDir(), "server.p12"), asset("index.html"), asset("landing.html"));
            error = null;
        } catch (Exception e) {
            Log.e("wlanfunk", "Serverstart fehlgeschlagen", e);
            error = "Server konnte nicht starten: " + e.getMessage();
            stopSelf();
        }
    }

    private byte[] asset(String name) throws IOException {
        try (InputStream in = getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
            return out.toByteArray();
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) { return START_STICKY; }

    @Override public void onDestroy() {
        WebServer s = server;
        server = null;
        if (s != null) new Thread(s::stop).start(); // Netzwerk darf nicht in den UI-Thread
        wakeLock.release();
        wifiLock.release();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
