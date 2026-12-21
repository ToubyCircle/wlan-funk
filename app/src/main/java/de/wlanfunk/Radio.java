package de.wlanfunk;

import android.annotation.SuppressLint;
import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Process;
import android.os.SystemClock;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;

/** Findet Gegenstellen im WLAN und uebertraegt Sprache per UDP. */
final class Radio {
    private static final int PORT = 47474, RATE = 16000;
    private static final long PEER_TIMEOUT = 5000, SPEAKER_TIMEOUT = 400;

    private static final class Peer {
        volatile InetAddress address;
        volatile String name = "Gerät";
        volatile int channel;
        volatile long seen;
    }

    private final int id = new Random().nextInt();
    private final byte[] name = Build.MODEL.getBytes(StandardCharsets.UTF_8);
    private final Map<Integer, Peer> peers = new ConcurrentHashMap<>();
    private final JitterBuffer jitter = new JitterBuffer();
    private final ConnectivityManager connectivity;
    private final WifiManager.MulticastLock multicastLock;
    private final WifiManager.WifiLock wifiLock;

    private volatile boolean running, talking, micFailed;
    private volatile int channel;
    private volatile DatagramSocket socket;
    private volatile Network wifi;
    private volatile int speaker;
    private volatile long speakerSeen;
    private int seq;
    private final List<Thread> threads = new ArrayList<>();
    private Thread micThread;

    private final ConnectivityManager.NetworkCallback networkCallback = new ConnectivityManager.NetworkCallback() {
        @Override public void onAvailable(Network n) {
            wifi = n;
            reopen();
        }
        @Override public void onLost(Network n) {
            if (n.equals(wifi)) {
                wifi = null;
                reopen();
            }
        }
    };

    Radio(Context c, int channel) {
        this.channel = channel;
        connectivity = c.getSystemService(ConnectivityManager.class);
        WifiManager wm = c.getApplicationContext().getSystemService(WifiManager.class);
        multicastLock = wm.createMulticastLock("wlanfunk");
        wifiLock = wm.createWifiLock(Build.VERSION.SDK_INT >= 29
                ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY : WifiManager.WIFI_MODE_FULL_HIGH_PERF, "wlanfunk");
        multicastLock.setReferenceCounted(false);
        wifiLock.setReferenceCounted(false);
    }

    void start() {
        running = true;
        multicastLock.acquire();
        wifiLock.acquire();
        connectivity.registerNetworkCallback(new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), networkCallback);
        launch(this::receiveLoop, "empfang");
        launch(this::beaconLoop, "suche");
        launch(this::playLoop, "wiedergabe");
    }

    void stop() {
        stopTalking();
        running = false;
        connectivity.unregisterNetworkCallback(networkCallback);
        for (Thread t : threads) t.interrupt();
        threads.clear();
        multicastLock.release();
        wifiLock.release();
    }

    private void launch(Runnable r, String threadName) {
        Thread t = new Thread(r, threadName);
        threads.add(t);
        t.start();
    }

    void setChannel(int c) {
        channel = c;
        speakerSeen = 0;
        jitter.clear();
    }

    /** Namen aller Geraete auf dem eigenen Kanal. */
    List<String> peerNames() {
        List<String> out = new ArrayList<>();
        for (Peer p : peers.values()) if (active(p)) out.add(p.name);
        Collections.sort(out);
        return out;
    }

    /** Name des Geraets, das gerade spricht, sonst null. */
    String speakerName() {
        if (now() - speakerSeen > SPEAKER_TIMEOUT) return null;
        Peer p = peers.get(speaker);
        return p == null ? null : p.name;
    }

    boolean micFailed() { return micFailed; }

    private boolean active(Peer p) {
        return p.channel == channel && now() - p.seen < PEER_TIMEOUT;
    }

    private static long now() { return SystemClock.elapsedRealtime(); }

    // ---- Netzwerk ----

    private void reopen() {
        DatagramSocket s = socket;
        if (s != null) s.close(); // receiveLoop oeffnet neu
    }

    private DatagramSocket open() throws IOException {
        DatagramSocket s = new DatagramSocket(null);
        try {
            s.setReuseAddress(true);
            s.setBroadcast(true);
            s.bind(new InetSocketAddress(PORT));
            // Auch ohne Internet im WLAN nicht auf mobile Daten ausweichen
            Network n = wifi;
            if (n != null) n.bindSocket(s);
            return s;
        } catch (IOException e) {
            s.close();
            throw e;
        }
    }

    private void receiveLoop() {
        byte[] buf = new byte[2048];
        while (running) {
            try (DatagramSocket s = open()) {
                socket = s;
                while (running) {
                    DatagramPacket d = new DatagramPacket(buf, buf.length);
                    s.receive(d);
                    Packet p = Packet.decode(buf, d.getLength());
                    if (p != null && p.sender != id) handle(p, d.getAddress());
                }
            } catch (IOException e) {
                pause(300);
            }
        }
    }

    private void handle(Packet p, InetAddress from) {
        if (p.type == Packet.BYE) {
            peers.remove(p.sender);
            return;
        }
        Peer peer = peers.computeIfAbsent(p.sender, k -> new Peer());
        peer.address = from;
        peer.channel = p.channel;
        peer.seen = now();
        if (p.type == Packet.BEACON) peer.name = p.text();
        if (p.channel != channel) return;
        boolean free = now() - speakerSeen > SPEAKER_TIMEOUT;
        if (p.type == Packet.AUDIO && !talking && (free || speaker == p.sender)) {
            if (speaker != p.sender) jitter.clear();
            speaker = p.sender;
            speakerSeen = now();
            jitter.offer(p.seq, p.samples());
        } else if (p.type == Packet.END && speaker == p.sender) {
            speakerSeen = 0;
        }
    }

    private void beaconLoop() {
        while (running) {
            byte[] b = Packet.encode(Packet.BEACON, channel, id, 0, name);
            broadcast(b);
            sendToPeers(b, false);
            peers.values().removeIf(p -> now() - p.seen > PEER_TIMEOUT);
            pause(1000);
        }
        byte[] bye = Packet.encode(Packet.BYE, channel, id, 0, new byte[0]);
        broadcast(bye);
        sendToPeers(bye, false);
        reopen();
    }

    private void broadcast(byte[] data) {
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InterfaceAddress a : ni.getInterfaceAddresses())
                    if (a.getBroadcast() != null) send(data, a.getBroadcast());
            }
        } catch (IOException | RuntimeException ignored) {
            // Netz wechselt gerade; naechster Versuch folgt
        }
    }

    private void sendToPeers(byte[] data, boolean sameChannel) {
        for (Peer p : peers.values())
            if (!sameChannel || active(p)) send(data, p.address);
    }

    private void send(byte[] data, InetAddress to) {
        DatagramSocket s = socket;
        if (s == null || to == null) return;
        try {
            s.send(new DatagramPacket(data, data.length, to, PORT));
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

    void startTalking() {
        if (talking || !running) return;
        talking = true;
        micFailed = false;
        jitter.clear();
        Thread previous = micThread;
        micThread = new Thread(() -> talkLoop(previous), "mikrofon");
        micThread.start();
    }

    void stopTalking() { talking = false; }

    @SuppressLint("MissingPermission") // MainActivity prueft die Berechtigung vorher
    private void talkLoop(Thread previous) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        AudioRecord rec = null;
        try {
            if (previous != null) previous.join();
            int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            rec = new AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(min, Packet.FRAME * 8));
            if (rec.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException("Mikrofon");
            rec.startRecording();
            short[] frame = new short[Packet.FRAME];
            while (talking && running) {
                int got = 0;
                while (got < frame.length) {
                    int n = rec.read(frame, got, frame.length - got);
                    if (n <= 0) throw new IllegalStateException("Mikrofon");
                    got += n;
                }
                sendToPeers(Packet.encode(Packet.AUDIO, channel, id, seq++, Packet.fromSamples(frame)), true);
            }
        } catch (InterruptedException | RuntimeException e) {
            micFailed = true;
            talking = false;
        } finally {
            if (rec != null) rec.release();
            sendToPeers(Packet.encode(Packet.END, channel, id, seq, new byte[0]), true);
        }
    }

    private void playLoop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO);
        int min = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
        AudioTrack track = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA) // Lautsprecher statt Hoermuschel
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(Math.max(min, Packet.FRAME * 4))
                .setTransferMode(AudioTrack.MODE_STREAM).build();
        short[] silence = new short[Packet.FRAME];
        try {
            track.play();
            while (running) {
                short[] f = talking ? null : jitter.poll();
                // write() blockiert und gibt so den 20-ms-Takt vor
                if (track.write(f == null ? silence : f, 0, Packet.FRAME) < 0) pause(20);
            }
        } finally {
            track.release();
        }
    }
}
