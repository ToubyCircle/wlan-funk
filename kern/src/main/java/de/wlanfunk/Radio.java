package de.wlanfunk;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.NoiseSuppressor;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.PowerManager;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.SystemClock;
import android.provider.Settings;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/** Funk von App zu App: findet Geraete im lokalen Netz und uebertraegt Sprache in beide Richtungen per UDP. */
final class Radio {
    static final int PORT = 47474;
    private static final int RATE = 16000;

    /** Stand eines anderen Geraets fuer die Anzeige. */
    static final class Contact {
        final String name, version;
        /** Aeltere App als auf diesem Geraet? */
        final boolean outdated;
        final boolean talking, companion;
        /** "WLAN", "Wi-Fi Direct", "Bluetooth" oder leer, wenn es nur ueber Relais geht. */
        final String way;
        final int relays, channel;
        Contact(String name, boolean talking, int relays, String way, int channel, boolean companion, String version, boolean outdated) {
            this.version = version;
            this.outdated = outdated;
            this.companion = companion;
            this.name = name;
            this.channel = channel;
            this.talking = talking;
            this.relays = relays;
            this.way = way;
        }
    }

    private static final String[] WAYS = {"WLAN", "Wi-Fi Direct", "Bluetooth"};

    private final class UdpLink implements Mesh.Link {
        private final InetAddress to;
        UdpLink(InetAddress to) { this.to = to; }
        @Override public void send(byte[] data) { Radio.this.send(data, to); }
        @Override public int rank() {
            for (Subnet s : subnets) if (s.contains(to)) return s.direct ? Mesh.DIRECT : Mesh.WLAN;
            return Mesh.DIRECT; // Netz noch unbekannt: Nur ein sicher erkanntes WLAN darf Wi-Fi Direct ueberfluessig machen
        }
    }

    /** Eine lokale Schnittstelle: WLAN, Hotspot oder Wi-Fi Direct. */
    private static final class Subnet {
        final int address, mask, own, index;
        final String name, text;
        final InetAddress broadcast;
        final boolean wifi, direct;
        Subnet(InterfaceAddress a, String name, int index, boolean wifi) {
            this.index = index;
            mask = a.getNetworkPrefixLength() == 0 ? 0 : -1 << (32 - a.getNetworkPrefixLength());
            own = number(a.getAddress());
            address = own & mask;
            this.name = name;
            // Android gibt Wi-Fi Direct immer dieses Netz; die Schnittstelle heisst nicht auf jedem Handy p2p
            direct = !wifi && (name.startsWith("p2p") || address >>> 8 == 0xC0A831); // 192.168.49.x
            text = a.getAddress().getHostAddress() + "/" + a.getNetworkPrefixLength();
            broadcast = a.getBroadcast();
            this.wifi = wifi;
        }
        boolean contains(InetAddress a) { return a instanceof Inet4Address && (number(a) & mask) == address; }
        static int number(InetAddress a) { return ByteBuffer.wrap(a.getAddress()).getInt(); }
    }

    final Mesh mesh;
    private final Context context;
    private final Map<InetAddress, UdpLink> udpLinks = new ConcurrentHashMap<>();
    private final ConnectivityManager connectivity;
    private final AudioManager audio;
    private final WifiManager wifiManager;
    private final WifiManager.MulticastLock multicastLock;
    private final WifiManager.WifiLock wifiLock;
    private final PowerManager.WakeLock wakeLock;
    private final ExecutorService outbox = Executors.newSingleThreadExecutor(); // Senden ist im UI-Thread verboten
    private final List<Thread> threads = new ArrayList<>();

    private final boolean watch;
    private final int version;
    /** Neue App-Versionen von anderen Handys; auf der Uhr null, dort laesst sich nichts nachinstallieren. */
    volatile Update update;
    private final Turn turn;
    private volatile boolean running, muted, micFailed, sending, silent, paused;
    private final VoiceGate gate = new VoiceGate();
    /** Lautsprecher gegen Mikrofon, und die eigene Stimme gegen das, was von anderen zurueckkommt. */
    private final EchoGuard speaker = new EchoGuard(true), returning = new EchoGuard(false);
    private volatile boolean call, ptt, micLocked;
    private final TalkKey key = new TalkKey();
    /** Musik wird leiser, solange jemand zu hoeren ist, und danach wieder normal. Im Auto wie eine Navigationsansage. */
    private final AudioAttributes voice = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
    private final AudioFocusRequest focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(voice).build();
    private volatile NearbyLinks nearby;
    private volatile Direct direct;
    private volatile PairLinks pair;
    private volatile int author;
    private volatile Network wifi;
    private volatile String wifiName = "";
    private volatile List<Subnet> subnets = Collections.emptyList();
    /** wifiSocket ist fest an das WLAN gebunden, localSocket erreicht Hotspot und Wi-Fi Direct. */
    private volatile DatagramSocket wifiSocket, localSocket;
    private final AtomicInteger sent = new AtomicInteger(), wifiIn = new AtomicInteger(), localIn = new AtomicInteger();
    private volatile String lastError = "keiner", lastSender = "niemand";

    private final ConnectivityManager.NetworkCallback networkCallback = new ConnectivityManager.NetworkCallback() {
        @Override public void onLinkPropertiesChanged(Network n, LinkProperties p) {
            wifiName = p.getInterfaceName() == null ? "" : p.getInterfaceName();
            if (n.equals(wifi)) return;
            wifi = n;
            closeSocket(wifiSocket);
        }
        @Override public void onLost(Network n) {
            if (!n.equals(wifi)) return;
            wifi = null;
            wifiName = "";
            closeSocket(wifiSocket);
        }
    };

    /** Haelt auf der Uhr das WLAN an, solange das Handy nicht da ist. */
    private volatile ConnectivityManager.NetworkCallback wifiRequest;
    private static final int WEAK = -72, GOOD = -66; // dBm
    private long lonely, onlyBluetooth, weakSince;
    private int signal;

    Radio(Context c, int channel, int author) {
        context = c;
        this.author = author;
        watch = c.getPackageManager().hasSystemFeature(PackageManager.FEATURE_WATCH);
        turn = new Turn(watch);
        String n = Settings.Global.getString(c.getContentResolver(), Settings.Global.DEVICE_NAME);
        mesh = new Mesh(new Random().nextInt(), author, n == null || n.trim().isEmpty() ? Build.MODEL : n.trim(), channel,
                SystemClock::elapsedRealtime);
        version = BuildInfo.code(c);
        mesh.setVersion(version, BuildInfo.version(c), watch);
        connectivity = c.getSystemService(ConnectivityManager.class);
        audio = c.getSystemService(AudioManager.class);
        WifiManager wm = wifiManager = c.getApplicationContext().getSystemService(WifiManager.class);
        multicastLock = wm.createMulticastLock("wlanfunk");
        wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "wlanfunk:radio");
        wakeLock = c.getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "wlanfunk:radio");
    }

    void start() {
        running = true;
        lonely = SystemClock.elapsedRealtime();
        multicastLock.acquire();
        if (!watch) wifiLock.acquire();
        wakeLock.acquire();
        connectivity.registerNetworkCallback(new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), networkCallback);
        launch(() -> receiveLoop(true), "empfang-wlan");
        launch(() -> receiveLoop(false), "empfang-direkt");
        launch(this::beaconLoop, "suche");
        launch(this::guardLoop, "waechter");
        launch(this::playLoop, "wiedergabe");
        launch(this::micLoop, "mikrofon");
        if (!watch) update = new Update(context, this);
    }

    void stop() {
        closeLinks();
        if (update != null) update.close();
        outbox.shutdown();
        running = false;
        connectivity.unregisterNetworkCallback(networkCallback);
        for (Thread t : threads) t.interrupt();
        threads.clear();
        audio.abandonAudioFocusRequest(focus);
        multicastLock.release();
        if (!watch) wifiLock.release(); // auf der Uhr macht das die Suche beim Beenden
        wakeLock.release();
    }

    private void launch(Runnable r, String threadName) {
        Thread t = new Thread(r, threadName);
        threads.add(t);
        t.start();
    }

    void setChannel(int c) { mesh.setChannel(c); }

    /** Schreibt in den Chat; sent (oder null) erhaelt danach die Nachricht, nicht im UI-Thread. */
    void write(int channel, String text, Consumer<Chat.Message> sent) {
        String t = text.substring(0, Math.min(Chat.MAX_TEXT, text.length()));
        try {
            outbox.execute(() -> {
                Chat.Message m = mesh.write(channel, t, System.currentTimeMillis());
                if (sent != null) sent.accept(m);
            });
        } catch (RejectedExecutionException ignored) {
            // Funk wird gerade beendet
        }
    }

    /** Startet alle Wege ohne WLAN; nur im UI-Thread aufrufen. Auch nach neu erteilten Berechtigungen. */
    void openLinks() {
        closeLinks();
        pair = new PairLinks(context, this, watch);
        if (watch) return; // die Uhr erreicht andere ueber das Handy oder im WLAN
        nearby = new NearbyLinks(context, mesh, () -> {
            Direct d = direct;
            return d != null && d.joining();
        });
        if (Direct.supported(context)) direct = new Direct(context, mesh, this::allInSameWifi, this::isWifiOn);
    }

    private void closeLinks() {
        if (nearby != null) nearby.close();
        if (direct != null) direct.close();
        if (pair != null) pair.close();
        nearby = null;
        direct = null;
        pair = null;
    }

    // ---- Zweitgeraet: Handy und Uhr derselben Person ----

    /** Hat gerade das Zweitgeraet Mikrofon und Ton? Dann leitet dieses Geraet nur weiter. */
    boolean resting() { return !turn.mine() && mesh.paired(); }

    /** Holt Mikrofon und Ton auf dieses Geraet; nur im UI-Thread aufrufen. */
    void claim() {
        turn.claim();
        if (pair != null) pair.greet();
    }

    byte[] greeting() {
        return ByteBuffer.allocate(10).put((byte) 1).putInt(author).putInt(turn.number()).put((byte) (turn.mine() ? 1 : 0)).array();
    }

    /** Verarbeitet den Gruss des Zweitgeraets; true, wenn es gleich eine Antwort braucht. */
    boolean greeted(byte[] data) {
        if (data == null || data.length != 10 || data[0] != 1) return false;
        ByteBuffer b = ByteBuffer.wrap(data, 1, 9);
        int theirAuthor = b.getInt();
        if (watch && theirAuthor != author) { // Nachrichten beider Geraete gelten als die eigenen
            author = theirAuthor;
            mesh.setAuthor(theirAuthor);
            RadioService.setAuthor(context, theirAuthor);
        }
        return turn.hear(b.getInt(), b.get() != 0);
    }

    /** Wie die Uhr gerade verbunden ist. */
    String way() {
        PairLinks p = pair;
        if (mesh.paired()) return "über Handy";
        if (mesh.hasAnyFastLink()) return "im WLAN";
        return p != null && p.otherIsOff() ? "Funk am Handy ist aus" : !wifiManager.isWifiEnabled() ? "WLAN ist aus" : wifi != null ? "WLAN, sucht …" : "sucht …";
    }

    /** Nur Uhr: WLAN kostet viel Akku, deshalb erst nach 10 s ohne Handy einschalten. */
    private void manageWifi() {
        long now = SystemClock.elapsedRealtime();
        if (mesh.paired()) lonely = now;
        boolean want = now - lonely > 10_000;
        if (want && wifiRequest == null) {
            Log.i("wlanfunk", "WLAN angefordert, kein Handy da");
            wifiRequest = new ConnectivityManager.NetworkCallback();
            connectivity.requestNetwork(new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), wifiRequest);
            wifiLock.acquire();
        } else if (!want && wifiRequest != null) {
            releaseWifi();
        }
    }

    private void releaseWifi() {
        if (wifiRequest == null) return;
        connectivity.unregisterNetworkCallback(wifiRequest);
        wifiRequest = null;
        if (wifiLock.isHeld()) wifiLock.release();
    }

    /** Mikrofon kurz freigeben, etwa zum Diktieren einer Nachricht. */
    void setPaused(boolean p) { paused = p; }

    /** Mit Sprechtaste ist das Mikrofon ganz aus, solange sie nicht gedrueckt ist; sie ersetzt das Stummschalten. */
    private boolean micOff() { return micLocked || paused || resting() || (ptt ? !talking() : muted); }

    /** Aus dem Hintergrund gestartet, etwa im Auto, erlaubt Android nur das Hoeren, bis die App einmal offen war. */
    void setMicLocked(boolean l) { micLocked = l; }

    boolean isMicLocked() { return micLocked; }

    /** Sprechtaste statt Spracherkennung? */
    void setPtt(boolean p) {
        key.reset();
        ptt = p;
    }

    boolean isPtt() { return ptt; }

    /** Sprechtaste gedrueckt oder losgelassen. */
    void talk(boolean down) {
        if (down && ptt) key.hold();
        else key.release(SystemClock.elapsedRealtime());
    }

    /** Zum Antippen statt Halten, etwa im Auto: endet beim naechsten Mal, spaetestens nach einer Minute. */
    void latch(boolean on) {
        if (on && ptt) key.latch(SystemClock.elapsedRealtime());
        else talk(false);
    }

    /** Ist die Sprechtaste gedrueckt oder eingerastet? */
    boolean talking() { return key.down(SystemClock.elapsedRealtime()); }

    /** Was der Nutzer noch einschalten muss, sonst null. */
    String hint() {
        NearbyLinks n = nearby;
        if (n == null) return null;
        long now = SystemClock.elapsedRealtime();
        boolean shortRange = mesh.anySlow() && !mesh.hasAnyFastLink();
        if (!shortRange) onlyBluetooth = 0;
        else if (onlyBluetooth == 0) onlyBluetooth = now;
        if (shielded && !mesh.hasAnyFastLink() && (shortRange || mesh.all().isEmpty()))
            return "Auf diesem Handy läuft ein VPN. Es kann die Verbindung blockieren: Schalte es aus oder nimm WLAN-Funk davon aus.";
        if (direct == null) return n.hint();
        if (!isWifiOn()) return "Schalte WLAN ein, auch wenn kein Netz da ist. Sonst reicht der Funk nur etwa 10 m. Hier antippen.";
        String other = directProblem() ? direct.foreign() : null;
        if (other != null) return other + " belegt Wi-Fi Direct. Beende sie ganz und tippe dann hier, sonst reicht der Funk nur etwa 10 m.";
        if (directProblem()) return "Etwas blockiert die weite Verbindung (Wi-Fi Direct), etwa ein Hotspot oder Quick Share. Schalte beides aus und tippe dann hier. Fragt Android, ob es etwas ausschalten soll, wähle „Ausschalten“.";
        if (n.hint() != null || !shortRange || now - onlyBluetooth < 45_000) return n.hint();
        return "Nur über Bluetooth verbunden, das reicht etwa 10 m. Bleibt kurz nah beieinander, Wi-Fi Direct wird aufgebaut."
                + (now - onlyBluetooth > 120_000 ? " Dauert es länger, schaltet auf allen Handys Hotspot und Quick Share aus." : "");
    }

    /** Eingeschaltet genuegt, ein Netz braucht Wi-Fi Direct nicht. */
    boolean isWifiOn() { return wifiManager.isWifiEnabled(); }

    void setMuted(boolean m) { muted = m; }

    void setSensitivity(int s) { gate.setSensitivity(s); }

    /** Lautsprecher aus: nichts ist zu hoeren, angezeigt wird das Senden der anderen trotzdem. */
    void setSilent(boolean s) { silent = s; }

    boolean isSilent() { return silent; }

    /** Wird die eigene Stimme gerade gesendet? */
    boolean sending() { return sending && !micOff(); }

    boolean isMuted() { return muted && !ptt; }

    boolean micFailed() { return micFailed; }

    /** Alle Geraete auf dem eigenen Kanal. */
    List<Contact> contacts() {
        List<Contact> out = describe(mesh.onChannel());
        out.removeIf(c -> c.companion); // das eigene Zweitgeraet ist kein Gespraechspartner
        return out;
    }

    /** Alle verbundenen Geraete, nach Kanal und Name sortiert. */
    List<Contact> everyone() { return describe(mesh.all()); }

    private List<Contact> describe(List<Mesh.Node> nodes) {
        List<Contact> out = new ArrayList<>();
        for (Mesh.Node n : nodes) {
            int relays = mesh.relays(n), rank = mesh.rank(n);
            out.add(new Contact(n.name, mesh.talking(n), relays, rank < 0 ? "" : WAYS[rank], n.channel, n.companion,
                    n.versionName, n.version < version));
        }
        out.sort((a, b) -> a.channel != b.channel ? a.channel - b.channel : a.name.compareTo(b.name));
        return out;
    }

    // ---- Netzwerk ----

    private static void closeSocket(DatagramSocket s) { if (s != null) s.close(); }

    private void receiveLoop(boolean viaWifi) {
        byte[] buf = new byte[2048];
        while (running) {
            Network n = wifi;
            if (viaWifi && n == null) {
                pause(300);
                continue;
            }
            try (DatagramSocket s = new DatagramSocket(null)) {
                s.setReuseAddress(true);
                s.setBroadcast(true);
                s.bind(new InetSocketAddress(PORT));
                if (viaWifi) {
                    n.bindSocket(s); // auch ohne Internet im WLAN nicht auf mobile Daten ausweichen
                    wifiSocket = s;
                    if (n != wifi) continue;
                } else {
                    localSocket = s;
                }
                while (running) {
                    DatagramPacket d = new DatagramPacket(buf, buf.length);
                    s.receive(d);
                    if (mesh.receive(buf, 0, d.getLength(), udpLink(d.getAddress()))) {
                        (viaWifi ? wifiIn : localIn).incrementAndGet();
                        lastSender = d.getAddress().getHostAddress();
                    }
                }
            } catch (IOException e) {
                if (running && !"Socket closed".equals(e.getMessage())) lastError = "Empfang: " + e.getMessage();
                pause(String.valueOf(e.getMessage()).contains("closed") ? 30 : 300); // Netzwechsel oder Port belegt: neu versuchen
            }
        }
    }

    private UdpLink udpLink(InetAddress a) {
        if (udpLinks.size() > 2000) udpLinks.clear();
        return udpLinks.computeIfAbsent(a, UdpLink::new);
    }

    private List<Mesh.Link> announceLinks() {
        List<Mesh.Link> out = new ArrayList<>();
        for (Subnet s : subnets) out.add(udpLink(s.broadcast));
        NearbyLinks n = nearby;
        if (n != null) out.addAll(n.links());
        PairLinks p = pair;
        if (p != null) out.addAll(p.links());
        return out;
    }

    private void beaconLoop() {
        for (int round = 0; running; round++) {
            if (watch) manageWifi();
            scanInterfaces();
            if (!watch) watchSignal();
            if (round % 3 == 0) shielded = vpn();
            List<Mesh.Link> to = announceLinks();
            // Manche Router verschlucken Rundrufe: dann jede Adresse des Netzes einzeln ansprechen
            if (round % 10 == 3 && !mesh.hasAnyFastLink()) for (Subnet s : subnets) to.addAll(everyone(s));
            mesh.tick(to);
            pause(1000);
        }
        mesh.bye(announceLinks());
        releaseWifi();
        closeSocket(wifiSocket);
        closeSocket(localSocket);
    }

    private List<Mesh.Link> everyone(Subnet s) {
        List<Mesh.Link> out = new ArrayList<>();
        if (s.mask >>> 8 != 0xFFFFFF) return out; // nur Netze mit hoechstens 254 Geraeten
        try {
            for (int a = s.address + 1; a < (s.address | ~s.mask); a++)
                if (a != s.own) out.add(udpLink(InetAddress.getByAddress(ByteBuffer.allocate(4).putInt(a).array())));
        } catch (IOException ignored) {
            // vier Bytes sind immer eine gueltige Adresse
        }
        return out;
    }

    /** Text zur Fehlersuche, den der Nutzer weitergeben kann. */
    String diagnosis() {
        StringBuilder b = new StringBuilder();
        b.append("App ").append(BuildInfo.version(context)).append(", Android ").append(Build.VERSION.RELEASE)
                .append(", ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n');
        b.append("WLAN: ").append(!wifiManager.isWifiEnabled() ? "ausgeschaltet" : wifi == null ? "nicht verbunden" : wifiName)
                .append(wifiRequest != null ? ", angefordert" : "").append('\n');
        if (signal < 0) b.append("WLAN-Empfang ").append(signal).append(" dBm").append(weakSince != 0 ? ", schwach" : "").append('\n');
        if (shielded) b.append("VPN: an\n");
        for (Contact c : everyone()) b.append(c.name).append(": ").append(c.way.isEmpty() ? c.relays + " Relais" : c.way).append('\n');
        for (Subnet s : subnets) b.append("Netz ").append(s.name).append(": ").append(s.text).append('\n');
        b.append("Gesendet ").append(sent).append(", empfangen WLAN ").append(wifiIn).append(", direkt ").append(localIn)
                .append(renewed.get() > 0 ? ", " + renewed + "-mal hing das Senden" : "").append("\nLetzter Absender: ").append(lastSender).append("\nLetzter Fehler: ").append(lastError)
                .append("\nGeräte: ").append(mesh.onChannel().size()).append(" auf Kanal, ")
                .append(mesh.onOtherChannels()).append(" andere\n\n");
        PairLinks p = pair;
        if (p != null) b.append(p.diagnosis()).append('\n');
        if (watch) return b.toString();
        NearbyLinks n = nearby;
        String[] missing = Permissions.missing(context, Permissions.mesh());
        b.append("Wi-Fi Direct: ").append(direct == null ? "nicht unterstützt" : direct.diagnosis()).append('\n');
        b.append("Nearby: ").append(n == null ? "aus" : n.diagnosis());
        for (String m : missing) b.append("\nFehlt: ").append(m.substring(m.lastIndexOf('.') + 1));
        return b.toString();
    }

    private void scanInterfaces() {
        List<Subnet> found = new ArrayList<>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InterfaceAddress a : ni.getInterfaceAddresses())
                    if (a.getAddress() instanceof Inet4Address && a.getBroadcast() != null) {
                        Subnet s = new Subnet(a, ni.getName(), ni.getIndex(), ni.getName().equals(wifiName));
                        found.add(s.wifi ? 0 : found.size(), s);
                    }
            }
            subnets = found;
        } catch (IOException | RuntimeException ignored) {
            // Netz wechselt gerade; naechster Versuch in einer Sekunde
        }
    }

    private void send(byte[] data, InetAddress to) {
        boolean viaWifi = wifi != null;
        int index = 0;
        for (Subnet s : subnets)
            if (s.contains(to)) {
                viaWifi = s.wifi;
                if (s.direct || shielded) index = s.index; // sonst waehlt Android selbst richtig
                break;
            }
        DatagramSocket socket = viaWifi ? wifiSocket : localSocket;
        if (socket == null) return;
        try {
            DatagramPacket d = new DatagramPacket(data, data.length, to, PORT);
            if (viaWifi) synchronized (wifiSending) {
                transmit(wifiSending, socket, d);
            } else synchronized (steering) {
                steer(socket, index);
                transmit(steering, socket, d);
            }
            sent.incrementAndGet();
        } catch (IOException e) {
            // Kein erneuter Versuch: verlorene Pakete werden als kurze Stille wiedergegeben
            if (!socket.isClosed()) lastError = "Senden an " + to.getHostAddress() + ": " + e.getMessage();
        }
    }

    /** Seit wann ein Sendeversuch laeuft, 0 ohne. */
    private static final class Sending { volatile long since; }
    private final Sending wifiSending = new Sending(), steering = new Sending();
    private final AtomicInteger renewed = new AtomicInteger();

    private static void transmit(Sending on, DatagramSocket socket, DatagramPacket d) throws IOException {
        on.since = SystemClock.elapsedRealtime();
        try {
            socket.send(d);
        } finally {
            on.since = 0;
        }
    }

    /**
     * Manchmal gibt der WLAN-Treiber Pakete nie frei. Ist der Puffer des Sockets damit voll, haengt das Senden fuer immer, auch in einer
     * neuen Gruppe, und mit ihm der ganze Funk. Ein neuer Socket hat wieder Platz; der Empfang oeffnet ihn.
     */
    private void guardLoop() {
        while (running) {
            unblock(wifiSending, wifiSocket);
            unblock(steering, localSocket);
            pause(250);
        }
    }

    private void unblock(Sending on, DatagramSocket socket) {
        long since = on.since;
        if (since == 0 || SystemClock.elapsedRealtime() - since < 500) return;
        on.since = 0;
        Log.w("wlanfunk", "Senden haengt, neuer Socket");
        renewed.incrementAndGet();
        closeSocket(socket);
    }

    private DatagramSocket steered;
    private int steeredTo;

    /** Legt die Schnittstelle fest. Sonst schickt Android die Pakete bei laufendem VPN dorthin statt ins Wi-Fi Direct: Man hoert dann alle, wird aber nicht gehoert. */
    private void steer(DatagramSocket socket, int index) {
        if (socket == steered && index == steeredTo) return;
        steered = socket;
        steeredTo = index;
        try (ParcelFileDescriptor f = ParcelFileDescriptor.fromDatagramSocket(socket)) {
            Os.setsockoptInt(f.getFileDescriptor(), OsConstants.IPPROTO_IP, 50, Integer.reverseBytes(index)); // IP_UNICAST_IF, will die Nummer in Netzreihenfolge
        } catch (IOException | ErrnoException | RuntimeException e) {
            Log.w("wlanfunk", "Schnittstelle " + index + ": " + e);
        }
    }

    /** Laeuft hier ein VPN? Die meisten lassen Apps nichts empfangen, was nicht durch sie hindurch kam, auch nicht aus dem WLAN. */
    private volatile boolean shielded;
    @SuppressWarnings("deprecation") // einen Ersatz ohne staendiges Mithoeren gibt es nicht
    private boolean vpn() {
        for (Network n : connectivity.getAllNetworks()) {
            NetworkCapabilities c = connectivity.getNetworkCapabilities(n);
            if (c != null && c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return true;
        }
        return false;
    }

    /** Sind alle bekannten Geraete im selben WLAN oder Hotspot, bei gutem Empfang? Dann ist Wi-Fi Direct unnoetig. */
    private boolean allInSameWifi() {
        if (mesh.weakAround()) return false;
        boolean any = false;
        for (Mesh.Node n : mesh.all()) {
            if (n.companion) continue;
            if (!mesh.inWifi(n)) return false;
            any = true;
        }
        return any;
    }

    /** Beobachtet den WLAN-Empfang, damit der Ersatz schon steht, wenn man das Haus verlaesst. */
    private void watchSignal() {
        int rssi = wifi == null ? 0 : wifiManager.getConnectionInfo().getRssi();
        long now = SystemClock.elapsedRealtime();
        if (rssi < 0 && rssi > -127) {
            signal = signal == 0 ? rssi : (signal * 2 + rssi) / 3;
            if (signal < WEAK) weakSince = now;
        } else {
            signal = 0;
            weakSince = 0;
        }
        // Erst nach einer Weile gutem Empfang entwarnen, sonst wechselt es staendig hin und her
        if (signal > GOOD && now - weakSince > 20_000) weakSince = 0;
        mesh.setWeak(weakSince != 0);
    }

    /** Gehoert die Adresse zu einem Netz, in dem dieses Geraet selbst ist? */
    boolean isLocal(InetAddress a) {
        for (Subnet s : subnets) if (s.contains(a)) return true;
        return false;
    }

    /** Das App-Fenster ist nicht mehr oben. */
    void focusLost(long when) {
        Direct d = direct;
        if (d != null) d.focusLost(when);
    }

    /** Verhindert etwa Quick Share die weite Verbindung? Solange eine steht, ist es kein Problem. */
    boolean directProblem() {
        Direct d = direct;
        return d != null && d.problem() && !mesh.hasAnyFastLink();
    }

    /** Was die weite Verbindung blockiert und was dagegen hilft. */
    String blocker() {
        Direct d = direct;
        String other = d == null ? null : d.foreign();
        return other != null ? other + " belegt Wi-Fi Direct. Beende sie ganz"
                : "Etwas belegt das WLAN-Modul, etwa ein Hotspot oder Quick Share. Schalte beides aus";
    }

    void retryDirect() {
        Direct d = direct;
        if (d != null) d.retry();
    }

    /** Neuere Version auf irgendeinem Geraet, auch fuer die Uhr als Hinweis; sonst null. */
    String newerVersion() {
        Mesh.Node best = null;
        for (Mesh.Node n : mesh.all()) if (n.version > (best == null ? version : best.version)) best = n;
        return best == null ? null : best.versionName;
    }

    private static void pause(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
            // stop() weckt den Thread; die Schleife prueft running
        }
    }

    // ---- Ton ----

    private void micLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        while (running) {
            if (micOff()) {
                micFailed = false;
                sending = false;
                pause(ptt ? 10 : 50); // die Sprechtaste soll sofort wirken
                continue;
            }
            try {
                record();
            } catch (RuntimeException e) {
                Log.w("wlanfunk", "Mikrofon", e);
                micFailed = true;
                pause(1000);
            }
        }
    }

    @SuppressLint("MissingPermission") // wird vor dem Start des Dienstes geprueft
    private void record() {
        int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioRecord.Builder b = new AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
                .setBufferSizeInBytes(Math.max(min, Adpcm.FRAME * 8));
        // Sonst hoert der Sprachassistent, auch der von Android Auto, waehrend des Funks nur Stille
        if (Build.VERSION.SDK_INT >= 30) b.setPrivacySensitive(false);
        AudioRecord rec = b.build();
        AcousticEchoCanceler canceler = null;
        NoiseSuppressor noise = null;
        try {
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException("nicht bereit");
            if (AcousticEchoCanceler.isAvailable()) canceler = AcousticEchoCanceler.create(rec.getAudioSessionId());
            if (canceler != null) canceler.setEnabled(true);
            if (NoiseSuppressor.isAvailable()) noise = NoiseSuppressor.create(rec.getAudioSessionId());
            if (noise != null) noise.setEnabled(true);
            rec.startRecording();
            gate.reset();
            short[] frame = new short[Adpcm.FRAME];
            Adpcm coder = new Adpcm();
            // Die letzten 0,4 s vor dem Erkennen mitsenden, sonst fehlt der Anfang des ersten Wortes
            ArrayDeque<byte[]> before = new ArrayDeque<>();
            while (running && !micOff()) {
                for (int got = 0; got < frame.length; ) {
                    int n = rec.read(frame, got, frame.length - got);
                    if (n <= 0) throw new IllegalStateException("Lesefehler " + n);
                    got += n;
                }
                micFailed = false;
                long now = SystemClock.elapsedRealtime();
                byte[] encoded = coder.encode(frame);
                double level = EchoGuard.level(frame);
                boolean echo = speaker.isEcho(now, level);
                sending = ptt || (echo ? gate.echo() : gate.open(frame)); // wer die Taste drueckt, wird immer gesendet
                if (echo) before.clear();
                if (sending) returning.original(now, level);
                if (sending) {
                    while (!before.isEmpty()) mesh.sound(before.poll());
                    mesh.sound(encoded);
                } else if (!echo) {
                    before.add(encoded);
                    if (before.size() > 20) before.poll();
                }
            }
        } finally {
            sending = false;
            if (canceler != null) canceler.release();
            if (noise != null) noise.release();
            rec.release();
        }
    }

    private void playLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        while (running) {
            try {
                play();
            } catch (RuntimeException e) {
                Log.w("wlanfunk", "Wiedergabe", e); // etwa nach Neustart des Tondienstes: neu oeffnen
                lastError = "Wiedergabe: " + e.getMessage();
                pause(1000);
            }
        }
    }

    /** Spielt ab, was auf dem eigenen Kanal gesprochen wird; nur dann ist die Ausgabe offen. */
    private void play() {
        AudioTrack track = null;
        int[] mix = new int[Adpcm.FRAME];
        short[] out = new short[Adpcm.FRAME];
        long quiet = 0, checked = 0;
        boolean telephoning = false;
        try {
            while (running) {
                Arrays.fill(mix, 0);
                boolean any = false;
                for (Mesh.Node n : mesh.onChannel()) {
                    short[] f = n.jitter.poll(); // immer abholen, sonst stauen sich die Abschnitte
                    if (f == null || n.companion) continue;
                    any = true;
                    for (int i = 0; i < mix.length; i++) mix[i] += f[i];
                }
                for (int i = 0; i < mix.length; i++) out[i] = (short) Math.max(-32768, Math.min(32767, mix[i]));
                long now = SystemClock.elapsedRealtime();
                if (any && now - checked > 500) {
                    checked = now;
                    int mode = audio.getMode();
                    telephoning = mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION && !call;
                }
                if (any && (silent || telephoning || resting() || returning.isEcho(now, EchoGuard.level(out)))) {
                    any = false;
                    Arrays.fill(out, (short) 0);
                }
                speaker.original(now, EchoGuard.level(out));
                if (any) quiet = now;
                if (any && track == null) {
                    track = openOutput();
                } else if (!any && track != null && now - quiet > 1000) {
                    track.release();
                    track = null;
                    audio.abandonAudioFocusRequest(focus);
                }
                if (call && now - quiet > 5000) endCall(); // nicht in jeder Sprechpause umschalten
                if (track == null) {
                    pause(20); // gibt sonst write() den 20-ms-Takt vor
                    continue;
                }
                int n = track.write(out, 0, out.length);
                if (n < 0) throw new IllegalStateException("Schreibfehler " + n);
            }
        } finally {
            if (track != null) track.release();
            audio.abandonAudioFocusRequest(focus);
            endCall();
        }
    }

    private AudioTrack openOutput() {
        audio.requestAudioFocus(focus);
        if (!onSpeaker()) endCall();
        else if (!call && audio.getMode() == AudioManager.MODE_NORMAL) beginCall();
        AudioAttributes a = call ? new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build() : voice;
        int min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioTrack track = new AudioTrack.Builder().setAudioAttributes(a)
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(Math.max(min, Adpcm.FRAME * 4))
                .setTransferMode(AudioTrack.MODE_STREAM).build();
        track.play();
        return track;
    }

    /** Welche Lautstaerke die Tasten regeln: im Telefoniemodus gilt die Gespraechslautstaerke. */
    int volumeStream() { return call ? AudioManager.STREAM_VOICE_CALL : AudioManager.STREAM_MUSIC; }

    /** Im Telefoniemodus rechnet das Handy den eigenen Lautsprecher aus dem Mikrofon heraus. */
    private void beginCall() {
        call = true;
        audio.setMode(AudioManager.MODE_IN_COMMUNICATION);
        if (Build.VERSION.SDK_INT >= 31) {
            for (AudioDeviceInfo d : audio.getAvailableCommunicationDevices())
                if (d.getType() == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) audio.setCommunicationDevice(d);
        } else {
            audio.setSpeakerphoneOn(true);
        }
    }

    private void endCall() {
        if (!call) return;
        if (Build.VERSION.SDK_INT >= 31) audio.clearCommunicationDevice();
        else audio.setSpeakerphoneOn(false);
        audio.setMode(AudioManager.MODE_NORMAL);
        call = false;
    }

    /** Kommt der Ton aus dem eingebauten Lautsprecher? Kopfhoerer und Auto brauchen und vertragen den Telefoniemodus nicht. */
    private boolean onSpeaker() {
        for (AudioDeviceInfo d : audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS))
            switch (d.getType()) {
                case AudioDeviceInfo.TYPE_WIRED_HEADSET:
                case AudioDeviceInfo.TYPE_WIRED_HEADPHONES:
                case AudioDeviceInfo.TYPE_USB_HEADSET:
                case AudioDeviceInfo.TYPE_USB_DEVICE:
                case AudioDeviceInfo.TYPE_BLUETOOTH_A2DP:
                case AudioDeviceInfo.TYPE_BLUETOOTH_SCO:
                case AudioDeviceInfo.TYPE_BLE_HEADSET:
                case AudioDeviceInfo.TYPE_BLE_SPEAKER:
                case AudioDeviceInfo.TYPE_HEARING_AID:
                    return false;
                default:
            }
        return !ChatNotices.inCar(context);
    }
}
