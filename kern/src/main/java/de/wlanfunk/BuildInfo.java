package de.wlanfunk;

import android.content.Context;
import android.content.pm.PackageManager;

final class BuildInfo {
    private BuildInfo() {}

    static int code(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionCode; // stets klein genug fuer int
        } catch (PackageManager.NameNotFoundException e) {
            return 0;
        }
    }

    static String version(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "?";
        }
    }
}
