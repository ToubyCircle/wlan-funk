package de.wlanfunk;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Nach einem Update ist der Funk aus, weil Android die App beendet; diese Benachrichtigung fuehrt zurueck. */
public final class UpdatedReceiver extends BroadcastReceiver {
    static final int ID = 2;

    @Override public void onReceive(Context c, Intent i) {
        if (!Intent.ACTION_MY_PACKAGE_REPLACED.equals(i.getAction())) return;
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("update", "Neue Version", NotificationManager.IMPORTANCE_HIGH));
        nm.notify(ID, new Notification.Builder(c, "update").setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("WLAN-Funk " + BuildInfo.version(c) + " ist installiert").setContentText("Antippen, um weiterzufunken")
                .setContentIntent(PendingIntent.getActivity(c, 0, RadioService.open(c), PendingIntent.FLAG_IMMUTABLE)).setAutoCancel(true).build());
    }
}
