package de.wlanfunk;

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
        Notices.foreground(this, 1, "Browser-Server läuft", "Antippen für Adresse und Stopp",
                Build.VERSION.SDK_INT >= 29 ? ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE : 0);

        wakeLock = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "wlanfunk:server");
        wakeLock.acquire();
        wifiLock = getApplicationContext().getSystemService(WifiManager.class)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "wlanfunk:server");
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

    // Aus dem Hintergrund duerfte Android ihn nicht neu starten, das endete in einem Absturz
    @Override public int onStartCommand(Intent intent, int flags, int startId) { return START_NOT_STICKY; }

    @Override public void onDestroy() {
        WebServer s = server;
        server = null;
        if (s != null) s.stop();
        wakeLock.release();
        wifiLock.release();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
