package de.wlanfunk;

import android.annotation.SuppressLint;
import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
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
import android.os.Process;
import android.os.SystemClock;
import android.provider.Settings;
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
    private static final int PORT = 47474, RATE = 16000;

    /** Stand eines anderen Geraets fuer die Anzeige. */
    static final class Contact {
        final String name;
        final boolean talking, bluetooth;
        final int relays;
        Contact(String name, boolean talking, int relays, boolean bluetooth) {
            this.name = name;
            this.talking = talking;
            this.relays = relays;
            this.bluetooth = bluetooth;
        }
    }

    private final class UdpLink implements Mesh.Link {
        private final InetAddress to;
        UdpLink(InetAddress to) { this.to = to; }
        @Override public void send(byte[] data) { Radio.this.send(data, to); }
        @Override public boolean slow() { return false; }
    }

    /** Eine lokale Schnittstelle: WLAN, Hotspot oder Wi-Fi Direct. */
    private static final class Subnet {
        final int address, mask, own;
        final String name, text;
        final InetAddress broadcast;
        final boolean wifi;
        Subnet(InterfaceAddress a, String name, boolean wifi) {
            mask = a.getNetworkPrefixLength() == 0 ? 0 : -1 << (32 - a.getNetworkPrefixLength());
            own = number(a.getAddress());
            address = own & mask;
            this.name = name;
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
    private final WifiManager.MulticastLock multicastLock;
    private final WifiManager.WifiLock wifiLock;
    private final PowerManager.WakeLock wakeLock;
    private final ExecutorService outbox = Executors.newSingleThreadExecutor(); // Senden ist im UI-Thread verboten
    private final List<Thread> threads = new ArrayList<>();

    private volatile boolean running, muted, micFailed;
    private volatile NearbyLinks nearby;
    private volatile Direct direct;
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

    private final AudioDeviceCallback deviceCallback = new AudioDeviceCallback() {
        @Override public void onAudioDevicesAdded(AudioDeviceInfo[] d) { chooseSpeaker(); }
        @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] d) { chooseSpeaker(); }
    };

    Radio(Context c, int channel, int author) {
        context = c;
        String n = Settings.Global.getString(c.getContentResolver(), Settings.Global.DEVICE_NAME);
        mesh = new Mesh(new Random().nextInt(), author, n == null || n.trim().isEmpty() ? Build.MODEL : n.trim(), channel,
                SystemClock::elapsedRealtime);
        connectivity = c.getSystemService(ConnectivityManager.class);
        audio = c.getSystemService(AudioManager.class);
        WifiManager wm = c.getApplicationContext().getSystemService(WifiManager.class);
        multicastLock = wm.createMulticastLock("wlanfunk");
        wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "wlanfunk:radio");
        wakeLock = c.getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "wlanfunk:radio");
    }

    void start() {
        running = true;
        multicastLock.acquire();
        wifiLock.acquire();
        wakeLock.acquire();
        audio.setMode(AudioManager.MODE_IN_COMMUNICATION); // aktiviert die Echounterdrueckung
        audio.registerAudioDeviceCallback(deviceCallback, null);
        chooseSpeaker();
        connectivity.registerNetworkCallback(new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), networkCallback);
        launch(() -> receiveLoop(true), "empfang-wlan");
        launch(() -> receiveLoop(false), "empfang-direkt");
        launch(this::beaconLoop, "suche");
        launch(this::playLoop, "wiedergabe");
        launch(this::micLoop, "mikrofon");
    }

    void stop() {
        closeLinks();
        outbox.shutdown();
        running = false;
        connectivity.unregisterNetworkCallback(networkCallback);
        audio.unregisterAudioDeviceCallback(deviceCallback);
        for (Thread t : threads) t.interrupt();
        threads.clear();
        if (Build.VERSION.SDK_INT >= 31) audio.clearCommunicationDevice();
        else audio.setSpeakerphoneOn(false);
        audio.setMode(AudioManager.MODE_NORMAL);
        multicastLock.release();
        wifiLock.release();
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
        nearby = new NearbyLinks(context, mesh);
        if (Direct.supported(context)) direct = new Direct(context, mesh);
    }

    private void closeLinks() {
        if (nearby != null) nearby.close();
        if (direct != null) direct.close();
        nearby = null;
        direct = null;
    }

    /** Was der Nutzer noch einschalten muss, sonst null. */
    String hint() { return nearby == null ? null : nearby.hint(); }

    void setMuted(boolean m) { muted = m; }

    boolean isMuted() { return muted; }

    boolean micFailed() { return micFailed; }

    /** Alle Geraete auf dem eigenen Kanal. */
    List<Contact> contacts() {
        List<Contact> out = new ArrayList<>();
        for (Mesh.Node n : mesh.onChannel()) {
            int relays = mesh.relays(n);
            out.add(new Contact(n.name, mesh.talking(n), relays, relays == 0 && !mesh.hasFastLink(n.id)));
        }
        out.sort((a, b) -> a.name.compareTo(b.name));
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
                pause(300); // Netzwechsel oder Port belegt: neu versuchen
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
        return out;
    }

    private void beaconLoop() {
        for (int round = 0; running; round++) {
            scanInterfaces();
            List<Mesh.Link> to = announceLinks();
            // Manche Router verschlucken Rundrufe: dann jede Adresse des Netzes einzeln ansprechen
            if (round % 10 == 3 && !mesh.hasAnyFastLink()) for (Subnet s : subnets) to.addAll(everyone(s));
            mesh.tick(to);
            pause(1000);
        }
        mesh.bye(announceLinks());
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
        b.append("WLAN: ").append(wifi == null ? "nicht verbunden" : wifiName).append('\n');
        for (Subnet s : subnets) b.append("Netz ").append(s.name).append(": ").append(s.text).append('\n');
        b.append("Gesendet ").append(sent).append(", empfangen WLAN ").append(wifiIn).append(", direkt ").append(localIn)
                .append("\nLetzter Absender: ").append(lastSender).append("\nLetzter Fehler: ").append(lastError)
                .append("\nGeräte: ").append(mesh.onChannel().size()).append(" auf Kanal, ")
                .append(mesh.onOtherChannels()).append(" andere\n\n");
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
                        Subnet s = new Subnet(a, ni.getName(), ni.getName().equals(wifiName));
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
        for (Subnet s : subnets)
            if (s.contains(to)) {
                viaWifi = s.wifi;
                break;
            }
        DatagramSocket socket = viaWifi ? wifiSocket : localSocket;
        if (socket == null) return;
        try {
            socket.send(new DatagramPacket(data, data.length, to, PORT));
            sent.incrementAndGet();
        } catch (IOException e) {
            // Kein erneuter Versuch: verlorene Pakete werden als kurze Stille wiedergegeben
            lastError = "Senden an " + to.getHostAddress() + ": " + e.getMessage();
        }
    }

    private static void pause(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
            // stop() weckt den Thread; die Schleife prueft running
        }
    }

    // ---- Ton ----

    /** Headset, wenn eines verbunden ist, sonst der laute Lautsprecher. */
    private void chooseSpeaker() {
        if (!running) return;
        if (Build.VERSION.SDK_INT >= 31) {
            AudioDeviceInfo best = null;
            for (AudioDeviceInfo d : audio.getAvailableCommunicationDevices()) {
                int t = d.getType();
                if (t == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER && best == null) best = d;
                if (t == AudioDeviceInfo.TYPE_WIRED_HEADSET || t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                        || t == AudioDeviceInfo.TYPE_USB_HEADSET || t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                        || t == AudioDeviceInfo.TYPE_BLE_HEADSET) best = d;
            }
            if (best != null) audio.setCommunicationDevice(best);
        } else {
            boolean headset = false;
            for (AudioDeviceInfo d : audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                int t = d.getType();
                headset |= t == AudioDeviceInfo.TYPE_WIRED_HEADSET || t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                        || t == AudioDeviceInfo.TYPE_USB_HEADSET;
            }
            audio.setSpeakerphoneOn(!headset);
        }
    }

    private void micLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        while (running) {
            if (muted) {
                micFailed = false;
                pause(50);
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
        AcousticEchoCanceler echo = null;
        NoiseSuppressor noise = null;
        try {
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException("nicht bereit");
            if (AcousticEchoCanceler.isAvailable()) echo = AcousticEchoCanceler.create(rec.getAudioSessionId());
            if (echo != null) echo.setEnabled(true);
            if (NoiseSuppressor.isAvailable()) noise = NoiseSuppressor.create(rec.getAudioSessionId());
            if (noise != null) noise.setEnabled(true);
            rec.startRecording();
            short[] frame = new short[Adpcm.FRAME];
            Adpcm coder = new Adpcm();
            VoiceGate gate = new VoiceGate();
            while (running && !muted) {
                for (int got = 0; got < frame.length; ) {
                    int n = rec.read(frame, got, frame.length - got);
                    if (n <= 0) throw new IllegalStateException("Lesefehler " + n);
                    got += n;
                }
                micFailed = false;
                mesh.sound(coder.encode(frame), gate.open(frame));
            }
        } finally {
            if (echo != null) echo.release();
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

    private void play() {
        int min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioTrack track = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(Math.max(min, Adpcm.FRAME * 4))
                .setTransferMode(AudioTrack.MODE_STREAM).build();
        int[] mix = new int[Adpcm.FRAME];
        short[] out = new short[Adpcm.FRAME];
        try {
            track.play();
            while (running) {
                Arrays.fill(mix, 0);
                for (Mesh.Node n : mesh.onChannel()) {
                    short[] f = n.jitter.poll();
                    if (f != null) for (int i = 0; i < mix.length; i++) mix[i] += f[i];
                }
                for (int i = 0; i < mix.length; i++) out[i] = (short) Math.max(-32768, Math.min(32767, mix[i]));
                // write() blockiert und gibt so den 20-ms-Takt vor
                int n = track.write(out, 0, out.length);
                if (n < 0) throw new IllegalStateException("Schreibfehler " + n);
            }
        } finally {
            track.release();
        }
    }
}
