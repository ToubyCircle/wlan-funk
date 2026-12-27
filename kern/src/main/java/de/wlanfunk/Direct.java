package de.wlanfunk;

import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.net.wifi.p2p.WifiP2pConfig;
import android.net.wifi.p2p.WifiP2pGroup;
import android.net.wifi.p2p.WifiP2pManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.util.ArrayDeque;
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
    private final BooleanSupplier lan, wifiOn;
    private final AskLimit limit = new AskLimit();
    private State state = State.IDLE;
    private boolean closed, openNext = random.nextBoolean(), wide, off;
    private int joins, openErrors, errors;
    private long until, lanSince, reached, apart;
    /** Gruppe einer anderen App, die Wi-Fi Direct gerade belegt. */
    private volatile String foreign;
    private final ArrayDeque<String> history = new ArrayDeque<>();
    private long entered;
    private int guests;
    private String last = "", group = "";

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { check(); }
    };

    static boolean supported(Context c) {
        return Build.VERSION.SDK_INT >= 29 && c.getPackageManager().hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT);
    }

    /** lan: Sind alle bekannten Geraete schon im selben WLAN oder Hotspot? wifiOn: Ist WLAN eingeschaltet? */
    Direct(Context c, Mesh mesh, BooleanSupplier lan, BooleanSupplier wifiOn) {
        this.lan = lan;
        this.wifiOn = wifiOn;
        context = c.getApplicationContext();
        this.mesh = mesh;
        manager = context.getSystemService(WifiP2pManager.class);
        channel = manager == null ? null : manager.initialize(context, Looper.getMainLooper(), null);
        if (channel == null) {
            last = "nicht verfügbar";
            return;
        }
        context.registerReceiver(receiver, new IntentFilter(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION));
        leave(); // Rest einer frueheren Sitzung
        rest(4000); // erst dem WLAN Gelegenheit geben
        handler.postDelayed(this::step, 1000);
    }

    private static long now() { return SystemClock.elapsedRealtime(); }

    private void enter(State s, long duration) {
        if (s != state) {
            Log.i("wlanfunk", "Direct " + state + " -> " + s);
            if (s == State.HOST || s == State.GUEST) note(s == State.HOST ? "geöffnet" : "beigetreten");
            else if (state == State.HOST || state == State.GUEST) note("beendet: " + why);
            why = "abgerissen";
        }
        if (s != state) entered = now();
        if (s == State.IDLE && (state == State.HOST || state == State.GUEST)) mesh.directEnded();
        state = s;
        mesh.hosting = s == State.HOST;
        until = now() + duration;
    }

    /** Warum die Gruppe gleich endet; ohne Angabe ist sie abgerissen. */
    private String why = "abgerissen";

    private void note(String text) {
        history.add(java.time.LocalTime.now().withNano(0) + " " + text);
        if (history.size() > 8) history.poll();
    }

    /** Beendet die eigene Gruppe. Gehoert sie einer anderen App, etwa WLAN-Games, bleibt sie stehen. */
    private void leave() {
        try {
            manager.requestGroupInfo(channel, g -> {
                if (g == null || ours(g)) manager.removeGroup(channel, null); // null auch bei ausgeschaltetem Standort
            });
        } catch (SecurityException e) {
            last = "Berechtigung fehlt";
        }
    }

    private static boolean ours(WifiP2pGroup g) { return g.getNetworkName() == null || g.getNetworkName().startsWith(GROUP); }

    private void rest(long duration) { enter(State.IDLE, duration); }

    private void step() {
        handler.postDelayed(this::step, 1000);
        try {
            // Ohne eingeschaltetes WLAN geht Wi-Fi Direct nicht; danach sofort von vorn
            if (!wifiOn.getAsBoolean()) {
                off = true;
                why = "WLAN aus";
                guests = errors = 0;
                foreign = null;
                mesh.ready = false;
                rest(2000);
                return;
            }
            if (off) {
                off = false;
                last = "";
                limit.reset();
            }
            mesh.ready = !limit.paused(now()) && foreign == null && openErrors < 4;
            if (mesh.hasAnyFastLink()) reached = now();
            if (state == State.HOST || state == State.GUEST) check();
            // Neben einem gemeinsamen WLAN ist Wi-Fi Direct unnoetig; wer nur per Bluetooth da ist, schaltet es wieder ein
            // Eine bestehende Gruppe erst schliessen, wenn das WLAN sich eine Weile bewaehrt hat
            if (!lan.getAsBoolean()) lanSince = 0;
            else if (lanSince == 0) lanSince = now();
            boolean formed = state == State.HOST || state == State.GUEST;
            if (!limit.open(now()) && lanSince != 0 && now() - lanSince >= (formed ? 15_000 : 0)) {
                why = "gemeinsames WLAN";
                if (state == State.JOINING) manager.cancelConnect(channel, null);
                else if (state != State.IDLE) leave();
                guests = errors = 0;
                last = "";
                rest(5000);
                return;
            }
            // Haben sich beide erst inzwischen ueber Bluetooth gefunden, stehen die Rollen fest: nicht auf das Ende des Versuchs warten
            Boolean first = limit.open(now()) ? null : mesh.opens();
            if (first != null && now() - entered > 3000 && (state == State.JOINING && first || state == State.HOST && guests == 0 && !first && !mesh.hasAnyFastLink())) {
                why = "Rollentausch";
                if (state == State.JOINING) manager.cancelConnect(channel, null);
                else leave();
                openNext = first;
                rest(700);
                return;
            }
            // Schliessen kann die Rueckfrage von Android wieder ausloesen, dann lieber alles lassen
            long silence = now() - Math.max(entered, reached);
            if (state == State.GUEST && reached < entered && silence > 15_000 && !limit.touchy()) {
                mesh.avoidOpener(); // die Gruppe steht, aber es kommt nichts an: jetzt oeffnet ein anderer
                end("nichts angekommen", true);
                return;
            }
            // Gaeste sind da, hoeren uns aber nicht: Platz machen, sobald sie sich fuer jemand anderen entschieden haben
            if (state == State.HOST && Boolean.FALSE.equals(first) && silence > 12_000 && !limit.touchy()) {
                end("ein anderer übernimmt", false);
                return;
            }
            // Zwei Gruppen nebeneinander hoeren sich nur ueber Bluetooth: Eine loest sich auf und tritt der anderen bei
            if (!formed || limit.touchy() || !mesh.shouldMove()) apart = 0;
            else if (apart == 0) apart = now();
            else if (now() - apart > 10_000) {
                end("wechselt zur anderen Gruppe", false);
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
                    joins++;
                    rest(1500);
                    break;
                case OPENING:
                    last = "Öffnen dauerte zu lange";
                    openErrors++;
                    leave();
                    rest(5000);
                    break;
                case HOST:
                    // Nach einer Rueckfrage offen lassen, Schliessen und Oeffnen wuerde sie wieder ausloesen
                    // Reisst die Verbindung am Rand der Reichweite ab, kann der Gast eine Minute lang zurueckkehren
                    if (guests > 0 || limit.touchy() || mesh.hasAnyFastLink()) until = now() + 60_000;
                    else {
                        if (mesh.anySlow()) wide = !wide; // der andere ist da, findet uns aber nicht
                        end("niemand gekommen", false);
                    }
                    break;
                case GUEST:
                    if (mesh.hasAnyFastLink()) until = now() + 15_000;
                    else end("keine Antwort", false); // Gruppe besteht noch, aber niemand antwortet; erst zurueck zum Gastgeber
                    break;
            }
        } catch (RuntimeException e) {
            last = e.getClass().getSimpleName();
            rest(15_000);
        }
    }

    private void end(String reason, boolean openAfter) {
        why = reason;
        leave();
        guests = 0;
        apart = 0;
        openNext = openAfter;
        rest(1500);
    }

    private void next() {
        // In einem gemeinsamen WLAN genuegt ein Gastgeber fuer alle, die ausserhalb sind
        // Wird das WLAN schwach, kommen alle dazu
        if (limit.paused(now()) || mesh.anyInWifi() && mesh.served() && !mesh.weakAround()) {
            rest(5000);
            return;
        }
        rest(3000);
        manager.requestGroupInfo(channel, g -> {
            if (closed || state != State.IDLE) return;
            foreign = g == null || ours(g) ? null : g.getNetworkName();
            if (g == null) {
                begin();
                return;
            }
            // Es kann nur eine Gruppe geben: eine andere App nicht verdraengen, einen eigenen Rest wegraeumen
            if (foreign != null) last = "belegt durch " + foreign;
            else manager.removeGroup(channel, null);
            rest(foreign != null ? 5000 : 1500);
        });
    }

    private void begin() {
        // Sind zwei schon per Bluetooth verbunden, steht die Rollenverteilung fest
        Boolean first = mesh.opens();
        boolean open = first != null ? first : openNext;
        WifiP2pConfig.Builder b = new WifiP2pConfig.Builder().setNetworkName(GROUP).setPassphrase(KEY);
        if (open) {
            // 2,4 GHz reicht deutlich weiter; nur wenn das Handy es nicht zulaesst, darf es selbst waehlen
            b.setGroupOperatingBand(wide ? WifiP2pConfig.GROUP_OWNER_BAND_AUTO : WifiP2pConfig.GROUP_OWNER_BAND_2GHZ);
            enter(State.OPENING, 10_000);
            limit.request(now());
            manager.createGroup(channel, b.build(), listen("Öffnen"));
        } else {
            // Meist nur 2,4 GHz absuchen, das geht viel schneller; jedes dritte Mal alles
            boolean all = joins % 3 == 2;
            b.setGroupOperatingBand(all ? WifiP2pConfig.GROUP_OWNER_BAND_AUTO : WifiP2pConfig.GROUP_OWNER_BAND_2GHZ);
            enter(State.JOINING, (all ? 16_000 : 11_000) + random.nextInt(5000));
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
                errors++;
                if (started == State.OPENING && ++openErrors % 2 == 0) wide = !wide;
                if (started == State.JOINING) joins++;
                Log.w("wlanfunk", "Direct " + last);
                openNext = !openNext;
                rest(3000 + random.nextInt(4000));
            }
        };
    }

    private void answered(Runnable note) {
        boolean before = limit.paused(now());
        note.run();
        if (limit.paused(now()) && !before) Log.i("wlanfunk", "Direct pausiert, WLAN-Modul belegt");
    }

    /** Etwas anderes als die App liegt jetzt oben, vielleicht eine Rueckfrage von Android. */
    void focusLost(long when) { answered(() -> limit.focusLost(when)); }

    /** Pausiert, weil Android sonst staendig nachfragt? */
    private boolean blocked() { return limit.paused(now()) && state == State.IDLE; }

    /** Verhindert etwas anderes den Aufbau, etwa Quick Share oder ein Hotspot? */
    boolean problem() { return blocked() || errors >= 4 || foreign != null; }

    /** Belegt eine andere App Wi-Fi Direct? Dann ihr Name. */
    String foreign() {
        String f = foreign;
        return f == null ? null : f.startsWith("DIRECT-WB") ? "WLAN-Games" : "Eine andere App";
    }

    /** Sucht gerade eine Gruppe; dabei stoert die Bluetooth-Suche. */
    boolean joining() { return state == State.JOINING; }

    /** Auf ausdruecklichen Wunsch noch einmal versuchen. */
    void retry() {
        if (!problem()) return;
        limit.reset();
        errors = openErrors = 0;
        if (foreign != null) manager.removeGroup(channel, null); // darauf hat der Hinweis aufmerksam gemacht
        foreign = null;
        if (state == State.IDLE) rest(1000);
    }

    private void check() {
        if (closed) return;
        manager.requestConnectionInfo(channel, info -> {
            if (closed) return;
            boolean formed = info != null && info.groupFormed;
            if (formed) errors = 0;
            if (formed && info.isGroupOwner) {
                // Waehrend des Schliessens treffen noch Meldungen ueber die alte Gruppe ein
                if (state != State.OPENING && state != State.HOST) return;
                // Wartet der andere schon per Bluetooth, laenger offen bleiben
                if (state != State.HOST) enter(State.HOST, mesh.anySlow() ? 60_000 : 20_000 + random.nextInt(25_000));
                openErrors = 0;
                last = "";
                look();
            } else if (formed) {
                if (state != State.JOINING && state != State.GUEST) return; // ebenso, oder die Gruppe einer anderen App
                if (state != State.GUEST) enter(State.GUEST, 30_000);
                joins = openErrors = 0;
                last = "";
                look();
            } else if (state == State.HOST || state == State.GUEST) {
                guests = 0;
                openNext = state == State.HOST; // Rollen behalten, so finden sich beide am schnellsten wieder
                rest(openNext ? 500 : 1500 + random.nextInt(1500));
            }
        });
    }

    /** Zaehlt die Gaeste und prueft, ob es unsere Gruppe ist: Auch andere Apps benutzen Wi-Fi Direct. */
    private void look() {
        try {
            manager.requestGroupInfo(channel, g -> {
                if (closed || g == null || state != State.HOST && state != State.GUEST) return;
                guests = state == State.GUEST ? 0 : g.getClientList().size();
                group = g.getNetworkName() + ", " + g.getFrequency() + " MHz";
                if (ours(g)) return;
                foreign = g.getNetworkName();
                why = "belegt durch " + foreign;
                rest(5000);
            });
        } catch (SecurityException e) {
            last = "Berechtigung fehlt";
        }
    }

    String diagnosis() {
        if (off) return "WLAN ist ausgeschaltet";
        if (blocked()) return "pausiert, das WLAN-Modul ist belegt, etwa durch Quick Share oder einen Hotspot. Neuer Versuch in " + limit.minutes(now()) + " min oder beim Antippen des Hinweises";
        String s = state == State.HOST ? "Gastgeber, " + guests + " Gäste" : state == State.GUEST ? "Gast"
                : state == State.JOINING ? "sucht" : state == State.OPENING ? "öffnet" : "wartet";
        if ((state == State.HOST || state == State.GUEST) && !group.isEmpty()) s += " in " + group;
        return (last.isEmpty() ? s : s + " (" + last + ")") + (history.isEmpty() ? "" : "\n" + String.join("\n", history));
    }

    void close() {
        closed = true;
        mesh.hosting = mesh.ready = false;
        handler.removeCallbacksAndMessages(null);
        if (channel == null) return;
        context.unregisterReceiver(receiver);
        try {
            manager.cancelConnect(channel, null);
        } catch (RuntimeException ignored) {
            // Berechtigung inzwischen entzogen
        }
        leave();
        // War gerade eine Gruppe im Entstehen, griff das ins Leere, und sie bliebe verwaist stehen
        handler.postDelayed(this::leave, 1500);
        handler.postDelayed(channel::close, 2500);
    }
}
