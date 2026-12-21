package de.wlanfunk;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.os.Build;

/** Dauerhafte Benachrichtigung, die Android fuer Hintergrunddienste verlangt. */
final class Notices {
    private Notices() {}

    static void foreground(Service s, int id, String title, String text, int type) {
        s.getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel("server", "Laufender Funk", NotificationManager.IMPORTANCE_LOW));
        PendingIntent tap = PendingIntent.getActivity(s, 0, new Intent(s, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(s, "server").setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(title).setContentText(text).setContentIntent(tap).setOngoing(true).build();
        if (Build.VERSION.SDK_INT >= 29) s.startForeground(id, n, type);
        else s.startForeground(id, n);
    }
}
