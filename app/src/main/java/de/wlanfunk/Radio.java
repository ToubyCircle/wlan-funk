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
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;

/** Funk von App zu App: findet Geraete im lokalen Netz und uebertraegt Sprache in beide Richtungen per UDP. */
final class Radio {
    private static final int PORT = 47474, RATE = 16000, MAX_PEERS = 16;
    private static final long PEER_TIMEOUT = 5000, TALK_HOLD = 600;

    /** Stand eines anderen Geraets fuer die Anzeige. */
    static final class Contact {
        final String name;
        final boolean talking;
        Contact(String name, boolean talking) { this.name = name; this.talking = talking; }
    }

    private static final class Peer {
        final JitterBuffer jitter = new JitterBuffer();
        volatile InetAddress address;
        volatile String name = "Gerät";
        volatile int channel;
        volatile long seen, talked = -TALK_HOLD;
    }

    /** Eine lokale Schnittstelle: WLAN, Hotspot oder Wi-Fi Direct. */
    private static final class Subnet {
        final int address, mask;
        final InetAddress broadcast;
        final boolean wifi;
        Subnet(InterfaceAddress a, boolean wifi) {
            mask = a.getNetworkPrefixLength() == 0 ? 0 : -1 << (32 - a.getNetworkPrefixLength());
            address = number(a.getAddress()) & mask;
            broadcast = a.getBroadcast();
            this.wifi = wifi;
        }
        boolean contains(InetAddress a) { return a instanceof Inet4Address && (number(a) & mask) == address; }
        static int number(InetAddress a) { return ByteBuffer.wrap(a.getAddress()).getInt(); }
    }

    private final int id = new Random().nextInt();
    private final byte[] name;
    private final Map<Integer, Peer> peers = new ConcurrentHashMap<>();
    private final ConnectivityManager connectivity;
    private final AudioManager audio;
    private final WifiManager.MulticastLock multicastLock;
    private final WifiManager.WifiLock wifiLock;
    private final PowerManager.WakeLock wakeLock;
    private final List<Thread> threads = new ArrayList<>();

    private volatile boolean running, muted, micFailed;
    private volatile int channel;
    private volatile Network wifi;
    private volatile String wifiName = "";
    private volatile List<Subnet> subnets = Collections.emptyList();
    /** wifiSocket ist fest an das WLAN gebunden, localSocket erreicht Hotspot und Wi-Fi Direct. */
    private volatile DatagramSocket wifiSocket, localSocket;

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

    Radio(Context c, int channel) {
        this.channel = channel;
        String n = Settings.Global.getString(c.getContentResolver(), Settings.Global.DEVICE_NAME);
        name = (n == null || n.trim().isEmpty() ? Build.MODEL : n.trim()).getBytes(StandardCharsets.UTF_8);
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

    void setChannel(int c) {
        channel = c;
        for (Peer p : peers.values()) p.jitter.clear();
    }

    void setMuted(boolean m) { muted = m; }

    boolean isMuted() { return muted; }

    boolean micFailed() { return micFailed; }

    boolean hasNetwork() { return !subnets.isEmpty(); }

    /** Alle Geraete auf dem eigenen Kanal. */
    List<Contact> contacts() {
        List<Contact> out = new ArrayList<>();
        for (Peer p : peers.values()) if (active(p)) out.add(new Contact(p.name, now() - p.talked < TALK_HOLD));
        out.sort((a, b) -> a.name.compareTo(b.name));
        return out;
    }

    private boolean active(Peer p) { return p.channel == channel && now() - p.seen < PEER_TIMEOUT; }

    private static long now() { return SystemClock.elapsedRealtime(); }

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
                    Packet p = Packet.decode(buf, d.getLength());
                    if (p != null && p.sender != id) handle(p, d.getAddress());
                }
            } catch (IOException e) {
                pause(300); // Netzwechsel oder Port belegt: neu versuchen
            }
        }
    }

    private void handle(Packet p, InetAddress from) {
        if (p.type == Packet.BYE) {
            peers.remove(p.sender);
            return;
        }
        Peer peer = peers.get(p.sender);
        if (peer == null) {
            if (peers.size() >= MAX_PEERS) return;
            peers.put(p.sender, peer = new Peer());
        }
        peer.address = from;
        peer.channel = p.channel;
        peer.seen = now();
        if (p.type == Packet.BEACON) peer.name = p.text();
        if (p.type == Packet.AUDIO && p.channel == channel) {
            short[] s = p.samples();
            peer.jitter.offer(p.seq, s);
            if (loud(s)) peer.talked = now();
        }
    }

    private static boolean loud(short[] samples) {
        long sum = 0;
        for (short s : samples) sum += (long) s * s;
        return sum / samples.length > 500L * 500;
    }

    private void beaconLoop() {
        while (running) {
            scanInterfaces();
            announce(Packet.BEACON, name);
            peers.values().removeIf(p -> now() - p.seen > PEER_TIMEOUT);
            pause(1000);
        }
        announce(Packet.BYE, new byte[0]);
        closeSocket(wifiSocket);
        closeSocket(localSocket);
    }

    private void announce(int type, byte[] payload) {
        byte[] b = Packet.encode(type, channel, id, 0, payload);
        for (Subnet s : subnets) send(b, s.broadcast);
        for (Peer p : peers.values()) send(b, p.address); // falls das Netz Rundrufe verschluckt
    }

    private void scanInterfaces() {
        List<Subnet> found = new ArrayList<>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InterfaceAddress a : ni.getInterfaceAddresses())
                    if (a.getAddress() instanceof Inet4Address && a.getBroadcast() != null) {
                        Subnet s = new Subnet(a, ni.getName().equals(wifiName));
                        found.add(s.wifi ? 0 : found.size(), s);
                    }
            }
            subnets = found;
        } catch (IOException | RuntimeException ignored) {
            // Netz wechselt gerade; naechster Versuch in einer Sekunde
        }
    }

    private void send(byte[] data, InetAddress to) {
        if (to == null) return;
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
        } catch (IOException ignored) {
            // UDP: verlorene Pakete werden als kurze Stille wiedergegeben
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
        int seq = 0;
        while (running) {
            if (muted) {
                pause(50);
                continue;
            }
            try {
                seq = record(seq);
            } catch (RuntimeException e) {
                Log.w("wlanfunk", "Mikrofon", e);
                micFailed = true;
                pause(1000);
            }
        }
    }

    @SuppressLint("MissingPermission") // wird vor dem Start des Dienstes geprueft
    private int record(int seq) {
        int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioRecord rec = new AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, Packet.FRAME * 8));
        AcousticEchoCanceler echo = null;
        NoiseSuppressor noise = null;
        try {
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException("nicht bereit");
            if (AcousticEchoCanceler.isAvailable()) echo = AcousticEchoCanceler.create(rec.getAudioSessionId());
            if (echo != null) echo.setEnabled(true);
            if (NoiseSuppressor.isAvailable()) noise = NoiseSuppressor.create(rec.getAudioSessionId());
            if (noise != null) noise.setEnabled(true);
            rec.startRecording();
            short[] frame = new short[Packet.FRAME];
            while (running && !muted) {
                for (int got = 0; got < frame.length; ) {
                    int n = rec.read(frame, got, frame.length - got);
                    if (n <= 0) throw new IllegalStateException("Lesefehler " + n);
                    got += n;
                }
                micFailed = false;
                byte[] b = Packet.encode(Packet.AUDIO, channel, id, seq++, Packet.fromSamples(frame));
                for (Peer p : peers.values()) if (active(p)) send(b, p.address);
            }
            return seq;
        } finally {
            if (echo != null) echo.release();
            if (noise != null) noise.release();
            rec.release();
        }
    }

    private void playLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        int min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioTrack track = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(Math.max(min, Packet.FRAME * 4))
                .setTransferMode(AudioTrack.MODE_STREAM).build();
        int[] mix = new int[Packet.FRAME];
        short[] out = new short[Packet.FRAME];
        try {
            track.play();
            while (running) {
                java.util.Arrays.fill(mix, 0);
                for (Peer p : peers.values()) {
                    short[] f = active(p) ? p.jitter.poll() : null;
                    if (f != null) for (int i = 0; i < mix.length; i++) mix[i] += f[i];
                }
                for (int i = 0; i < mix.length; i++) out[i] = (short) Math.max(-32768, Math.min(32767, mix[i]));
                // write() blockiert und gibt so den 20-ms-Takt vor
                if (track.write(out, 0, out.length) < 0) pause(20);
            }
        } finally {
            track.release();
        }
    }
}
