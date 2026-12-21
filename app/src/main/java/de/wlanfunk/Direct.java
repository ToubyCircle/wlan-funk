package de.wlanfunk;

import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.net.wifi.p2p.WifiP2pConfig;
import android.net.wifi.p2p.WifiP2pManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

/**
 * Wi-Fi Direct: verbindet Handys ohne Router. Ein Geraet oeffnet eine Gruppe mit festem Namen,
 * die anderen treten ohne weitere Rueckfrage bei. Danach laeuft der Funk wie in einem WLAN.
 */
@TargetApi(29)
@SuppressLint("MissingPermission") // MainActivity fragt die Berechtigung vorher ab
final class Direct {
    private static final String GROUP = "DIRECT-WF-Funk", KEY = "wlanfunk-direkt";

    private final Context context;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final WifiP2pManager manager;
    private final WifiP2pManager.Channel channel;
    private boolean host, connected, closed;
    private String status = "";

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            manager.requestConnectionInfo(channel, info -> {
                if (closed) return;
                if (info != null && info.groupFormed) {
                    connected = true;
                    handler.removeCallbacksAndMessages(null);
                    status = host ? "Direktverbindung offen. Andere Handys können beitreten." : "Direkt verbunden, ohne WLAN.";
                } else if (connected) {
                    connected = false;
                    status = "Direktverbindung getrennt.";
                }
            });
        }
    };

    static boolean supported(Context c) {
        return Build.VERSION.SDK_INT >= 29 && c.getPackageManager().hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT);
    }

    Direct(Context c, boolean host) {
        context = c;
        this.host = host;
        manager = c.getSystemService(WifiP2pManager.class);
        channel = manager == null ? null : manager.initialize(c, Looper.getMainLooper(), null);
        if (channel == null) {
            status = "Wi-Fi Direct ist nicht verfügbar.";
            return;
        }
        c.registerReceiver(receiver, new IntentFilter(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION));
        status = host ? "Direktverbindung wird geöffnet …" : "Suche Direktverbindung …";
        // Reste einer frueheren Gruppe entfernen; schlaegt fehl, wenn es keine gibt
        manager.removeGroup(channel, then(this::begin));
    }

    private void begin() {
        if (closed) return;
        try {
            WifiP2pConfig.Builder b = new WifiP2pConfig.Builder().setNetworkName(GROUP).setPassphrase(KEY);
            WifiP2pManager.ActionListener result = new WifiP2pManager.ActionListener() {
                @Override public void onSuccess() { /* Ergebnis kommt ueber den Receiver */ }
                @Override public void onFailure(int reason) { fail(reason); }
            };
            if (host) {
                b.setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_2GHZ); // groessere Reichweite
                manager.createGroup(channel, b.build(), result);
            } else {
                manager.connect(channel, b.build(), result);
                handler.postDelayed(() -> {
                    if (connected || closed) return;
                    manager.cancelConnect(channel, null);
                    status = "Keine Direktverbindung gefunden. Auf dem anderen Handy muss sie geöffnet sein.";
                }, 40_000);
            }
        } catch (RuntimeException e) {
            status = "Direktverbindung fehlgeschlagen: " + e.getMessage();
        }
    }

    private void fail(int reason) {
        handler.removeCallbacksAndMessages(null);
        status = reason == WifiP2pManager.P2P_UNSUPPORTED ? "Dieses Handy kann kein Wi-Fi Direct."
                : "Direktverbindung fehlgeschlagen. Ist WLAN eingeschaltet"
                + (Build.VERSION.SDK_INT < 33 ? " und der Standort aktiv?" : "?");
    }

    private static WifiP2pManager.ActionListener then(Runnable r) {
        return new WifiP2pManager.ActionListener() {
            @Override public void onSuccess() { r.run(); }
            @Override public void onFailure(int reason) { r.run(); }
        };
    }

    String status() { return status; }

    void close() {
        closed = true;
        handler.removeCallbacksAndMessages(null);
        if (channel == null) return;
        context.unregisterReceiver(receiver);
        manager.cancelConnect(channel, then(() -> manager.removeGroup(channel, then(channel::close))));
    }
}
