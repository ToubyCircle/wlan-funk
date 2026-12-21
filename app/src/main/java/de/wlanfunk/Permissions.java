package de.wlanfunk;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Welche Berechtigungen die jeweilige Android-Version verlangt. */
final class Permissions {
    private Permissions() {}

    /** Mesh ohne WLAN (Nearby). */
    static List<String> mesh() {
        List<String> p = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 31) {
            p.add(Manifest.permission.BLUETOOTH_SCAN);
            p.add(Manifest.permission.BLUETOOTH_ADVERTISE);
            p.add(Manifest.permission.BLUETOOTH_CONNECT);
        }
        p.addAll(direct());
        return p;
    }

    /** Wi-Fi Direct. */
    static List<String> direct() {
        List<String> p = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 33) {
            p.add(Manifest.permission.NEARBY_WIFI_DEVICES);
        } else {
            p.add(Manifest.permission.ACCESS_FINE_LOCATION);
            p.add(Manifest.permission.ACCESS_COARSE_LOCATION);
        }
        return p;
    }

    static List<String> microphone() { return Collections.singletonList(Manifest.permission.RECORD_AUDIO); }

    static List<String> notices() {
        return Build.VERSION.SDK_INT >= 33 ? Collections.singletonList(Manifest.permission.POST_NOTIFICATIONS)
                : Collections.emptyList();
    }

    static String[] missing(Context c, List<String> wanted) {
        List<String> out = new ArrayList<>();
        for (String p : wanted) if (c.checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) out.add(p);
        return out.toArray(new String[0]);
    }
}
