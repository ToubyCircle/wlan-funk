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
import android.os.SystemClock;
import android.util.Log;

import java.util.Random;
import java.util.function.BooleanSupplier;

/**
 * Wi-Fi Direct ohne Zutun des Nutzers. Ein Handy kann dabei nur Gastgeber oder Gast sein, nicht beides.
 * Deshalb wechselt jedes ab: erst einer vorhandenen Gruppe beitreten, sonst selbst eine oeffnen.
 * Bleibt sie leer, schliesst es sie nach zufaelliger Zeit und sucht erneut, bis sich zwei treffen.
 */
@TargetApi(29)
@SuppressLint("MissingPermission") // fehlt sie, melden die Aufrufe einen Fehler
final class Direct {
    private static final String GROUP = "DIRECT-WF-Funk", KEY = "wlanfunk-direkt";

    enum State { IDLE, JOINING, OPENING, HOST, GUEST }

    private final Context context;
    private final Mesh mesh;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Random random = new Random();
    private final WifiP2pManager manager;
    private final WifiP2pManager.Channel channel;
    private final BooleanSupplier lan;
    private final AskLimit limit = new AskLimit();
    private State state = State.IDLE;
    private boolean closed, openNext = random.nextBoolean();
    private long until;
    private int guests;
    private String last = "";

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { check(); }
    };

    static boolean supported(Context c) {
        return Build.VERSION.SDK_INT >= 29 && c.getPackageManager().hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT);
    }

    /** lan: Sind alle bekannten Geraete schon im selben WLAN oder Hotspot? */
    Direct(Context c, Mesh mesh, BooleanSupplier lan) {
        this.lan = lan;
        context = c.getApplicationContext();
        this.mesh = mesh;
        manager = context.getSystemService(WifiP2pManager.class);
        channel = manager == null ? null : manager.initialize(context, Looper.getMainLooper(), null);
        if (channel == null) {
            last = "nicht verfügbar";
            return;
        }
        context.registerReceiver(receiver, new IntentFilter(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION));
        manager.removeGroup(channel, null); // Rest einer frueheren Sitzung
        rest(4000); // erst dem WLAN Gelegenheit geben
        handler.postDelayed(this::step, 1000);
    }

    private static long now() { return SystemClock.elapsedRealtime(); }

    private void enter(State s, long duration) {
        if (s != state) Log.i("wlanfunk", "Direct " + state + " -> " + s);
        state = s;
        until = now() + duration;
    }

    private void rest(long duration) { enter(State.IDLE, duration); }

    private void step() {
        handler.postDelayed(this::step, 1000);
        try {
            if (state == State.HOST || state == State.GUEST) check();
            // Neben einem gemeinsamen WLAN ist Wi-Fi Direct unnoetig; wer nur per Bluetooth da ist, schaltet es wieder ein
            if (!limit.open(now()) && lan.getAsBoolean()) {
                if (state == State.JOINING) manager.cancelConnect(channel, null);
                else if (state != State.IDLE) manager.removeGroup(channel, null);
                guests = 0;
                last = "";
                rest(5000);
                return;
            }
            if (now() < until || limit.open(now())) return; // auf eine Rueckfrage von Android warten
            switch (state) {
                case IDLE:
                    next();
                    break;
                case JOINING:
                    manager.cancelConnect(channel, null);
                    openNext = true;
                    rest(1500);
                    break;
                case OPENING:
                    last = "Öffnen dauerte zu lange";
                    manager.removeGroup(channel, null);
                    rest(5000);
                    break;
                case HOST:
                    // Nach einer Rueckfrage offen lassen, Schliessen und Oeffnen wuerde sie wieder ausloesen
                    if (guests > 0 || limit.reached() || mesh.hasAnyFastLink()) until = now() + 15_000; // wird gebraucht
                    else {
                        manager.removeGroup(channel, null);
                        openNext = false;
                        rest(1500);
                    }
                    break;
                case GUEST:
                    if (mesh.hasAnyFastLink()) until = now() + 15_000;
                    else { // Gruppe besteht noch, aber niemand antwortet
                        manager.removeGroup(channel, null);
                        openNext = random.nextBoolean();
                        rest(1500);
                    }
                    break;
            }
        } catch (RuntimeException e) {
            last = e.getClass().getSimpleName();
            rest(15_000);
        }
    }

    private void next() {
        if (limit.reached()) {
            rest(5000);
            return;
        }
        boolean onWifi = mesh.hasAnyFastLink();
        // In einem gemeinsamen WLAN genuegt ein Gastgeber fuer alle, die ausserhalb sind
        if (onWifi && !mesh.isFirstOfFastGroup()) {
            rest(5000);
            return;
        }
        // Sind zwei schon per Bluetooth verbunden, steht die Rollenverteilung fest
        Boolean first = onWifi ? Boolean.TRUE : mesh.isFirstOfSlowGroup();
        boolean open = first != null ? first : openNext;
        WifiP2pConfig.Builder b = new WifiP2pConfig.Builder().setNetworkName(GROUP).setPassphrase(KEY);
        if (open) {
            b.setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_2GHZ); // groessere Reichweite
            enter(State.OPENING, 10_000);
            limit.request(now());
            manager.createGroup(channel, b.build(), listen("Öffnen"));
        } else {
            enter(State.JOINING, 14_000 + random.nextInt(6000));
            limit.request(now());
            manager.connect(channel, b.build(), listen("Beitreten"));
        }
    }

    private WifiP2pManager.ActionListener listen(String what) {
        State started = state;
        return new WifiP2pManager.ActionListener() {
            @Override public void onSuccess() { answered(() -> limit.success(now())); } // das Ergebnis meldet der Receiver
            @Override public void onFailure(int reason) {
                answered(() -> limit.failure(now(), reason == WifiP2pManager.BUSY));
                if (closed || state != started) return;
                last = what + ": Fehler " + reason;
                Log.w("wlanfunk", "Direct " + last);
                openNext = !openNext;
                rest(3000 + random.nextInt(4000));
            }
        };
    }

    private void answered(Runnable note) {
        boolean before = limit.reached();
        note.run();
        if (limit.reached() && !before) Log.i("wlanfunk", "Direct pausiert, WLAN-Modul belegt");
    }

    /** Etwas anderes als die App liegt jetzt oben, vielleicht eine Rueckfrage von Android. */
    void focusLost() { answered(() -> limit.focusLost(now())); }

    /** Pausiert, weil Android sonst staendig nachfragt? */
    boolean blocked() { return limit.reached() && state == State.IDLE; }

    /** Auf ausdruecklichen Wunsch noch einmal versuchen. */
    void retry() {
        if (!blocked()) return;
        limit.reset();
        rest(0);
    }

    private void check() {
        if (closed) return;
        manager.requestConnectionInfo(channel, info -> {
            if (closed) return;
            boolean formed = info != null && info.groupFormed;
            if (formed && info.isGroupOwner) {
                // Waehrend des Schliessens treffen noch Meldungen ueber die alte Gruppe ein
                if (state != State.OPENING && state != State.HOST) return;
                if (state != State.HOST) enter(State.HOST, 20_000 + random.nextInt(25_000));
                last = "";
                countGuests();
            } else if (formed) {
                if (state != State.GUEST) enter(State.GUEST, 30_000);
                last = "";
            } else if (state == State.HOST || state == State.GUEST) {
                guests = 0;
                openNext = random.nextBoolean();
                rest(1000 + random.nextInt(3000));
            }
        });
    }

    private void countGuests() {
        try {
            manager.requestGroupInfo(channel, g -> guests = g == null ? 0 : g.getClientList().size());
        } catch (SecurityException e) {
            last = "Berechtigung fehlt";
        }
    }

    String diagnosis() {
        if (blocked()) return "pausiert, das WLAN-Modul ist anderweitig belegt. Neuer Versuch: Funk aus- und einschalten";
        String s = state == State.HOST ? "Gastgeber, " + guests + " Gäste" : state == State.GUEST ? "Gast"
                : state == State.JOINING ? "sucht" : state == State.OPENING ? "öffnet" : "wartet";
        return last.isEmpty() ? s : s + " (" + last + ")";
    }

    void close() {
        closed = true;
        handler.removeCallbacksAndMessages(null);
        if (channel == null) return;
        context.unregisterReceiver(receiver);
        try {
            manager.cancelConnect(channel, null);
            manager.removeGroup(channel, null);
        } catch (RuntimeException ignored) {
            // Berechtigung inzwischen entzogen
        }
        handler.postDelayed(channel::close, 2000);
    }
}
