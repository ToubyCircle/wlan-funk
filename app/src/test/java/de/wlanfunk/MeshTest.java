package de.wlanfunk;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;

/** Simuliert mehrere Geraete, die sich nur teilweise gegenseitig erreichen. */
public class MeshTest {
    private final List<Mesh> net = new ArrayList<>();
    private final Set<String> reach = new HashSet<>(), bluetooth = new HashSet<>();
    private final Map<String, Mesh.Link> links = new HashMap<>();
    private final Deque<Runnable> air = new ArrayDeque<>();
    private final Random random = new Random(1);
    private long now;
    private int sent;
    private double loss;

    private static String pair(int a, int b) { return Math.min(a, b) + "-" + Math.max(a, b); }

    private Mesh.Link link(int from, int to) {
        return links.computeIfAbsent(from + ">" + to, k -> new Mesh.Link() {
            @Override public boolean slow() { return bluetooth.contains(pair(from, to)); }
            @Override public void send(byte[] d) {
                if (!reach.contains(pair(from, to)) || random.nextDouble() < loss) return;
                sent++;
                air.add(() -> net.get(to).receive(d, 0, d.length, link(to, from)));
            }
        });
    }

    private void deliver() { while (!air.isEmpty()) air.poll().run(); }

    private List<Mesh.Link> around(int i) {
        List<Mesh.Link> out = new ArrayList<>();
        for (int j = 0; j < net.size(); j++) if (i != j) out.add(link(i, j));
        return out;
    }

    private void seconds(int n) {
        for (int t = 0; t < n; t++, now += 1000)
            for (int i = 0; i < net.size(); i++) {
                net.get(i).tick(around(i));
                deliver();
            }
    }

    private void build(int devices, String... pairs) {
        for (int i = 0; i < devices; i++) net.add(new Mesh(100 + i, "N" + i, 1, () -> now));
        for (String p : pairs) reach.add(p);
        seconds(4);
    }

    /** Name und Zahl der Relais aus Sicht eines Geraets. */
    private Map<String, Integer> seen(int by) {
        Map<String, Integer> m = new TreeMap<>();
        for (Mesh.Node n : net.get(by).onChannel()) m.put(n.name, net.get(by).relays(n));
        return m;
    }

    /** Geraet 0 spricht; liefert, wie viele Abschnitte jedes Geraet abspielt. */
    private int[] talk(int frames, boolean voice) {
        int[] heard = new int[net.size()];
        Adpcm coder = new Adpcm();
        sent = 0;
        for (int t = 0; t < frames; t++, now += 20) {
            net.get(0).sound(coder.encode(new short[Adpcm.FRAME]), voice);
            deliver();
            if (t % 50 == 49) {
                now -= 1000;
                seconds(1);
            }
            for (int i = 0; i < heard.length; i++)
                for (Mesh.Node n : net.get(i).onChannel()) if (n.jitter.poll() != null) heard[i]++;
        }
        return heard;
    }

    @Test public void chainRelays() {
        build(4, "0-1", "1-2", "2-3");
        assertEquals("{N1=0, N2=1, N3=2}", seen(0).toString());
        assertTrue(talk(200, true)[3] > 190);
    }

    @Test public void silenceStaysLocal() {
        build(3, "0-1", "1-2");
        int[] h = talk(100, false);
        assertTrue(h[1] > 90);
        assertEquals(0, h[2]);
    }

    @Test public void relayOnOtherChannelForwardsWithoutHearing() {
        build(3, "0-1", "1-2");
        net.get(1).setChannel(7);
        seconds(2);
        int[] h = talk(200, true);
        assertEquals(0, h[1]);
        assertTrue(h[2] > 190);
    }

    @Test public void noForwardingWhenAllHearEachOther() {
        build(5, "0-1", "0-2", "0-3", "0-4", "1-2", "1-3", "1-4", "2-3", "2-4", "3-4");
        talk(100, true);
        assertEquals(100 * 4 + 2 * 5 * 4, sent); // Ton plus Kennungen
    }

    @Test public void ringDoesNotLoop() {
        build(6, "0-1", "1-2", "2-3", "3-4", "4-5", "0-5");
        assertTrue(talk(200, true)[3] <= 200);
        assertTrue("Pakete: " + sent, sent < 200 * 9);
    }

    @Test public void secondPathTakesOver() {
        build(4, "0-1", "0-2", "1-3", "2-3");
        assertTrue(talk(200, true)[3] > 190);
        reach.remove("1-3");
        assertTrue(talk(300, true)[3] > 285);
    }

    @Test public void relaysReplaceLostDirectLink() {
        build(4, "0-1", "0-2", "1-3", "2-3", "0-3");
        reach.remove("0-3");
        assertTrue(talk(800, true)[3] > 480); // Umschalten dauert bis zu 4 s
    }

    @Test public void wifiAndBluetoothMix() {
        bluetooth.add("1-2");
        build(3, "0-1", "1-2");
        assertTrue(talk(300, true)[2] > 280);
    }

    @Test public void rangeEndsAfterFiveRelays() {
        build(8, "0-1", "1-2", "2-3", "3-4", "4-5", "5-6", "6-7");
        assertEquals("{N1=0, N2=1, N3=2, N4=3, N5=4, N6=5}", seen(0).toString());
    }

    @Test public void toleratesLoss() {
        build(4, "0-1", "1-2", "2-3");
        loss = 0.05;
        assertTrue(talk(500, true)[3] > 400);
    }

    @Test public void departedDeviceDoesNotReappear() {
        build(3, "0-1", "1-2", "0-2");
        Packet late = new Packet();
        late.type = Packet.AUDIO;
        late.ttl = 5;
        late.channel = 1;
        late.origin = 100;
        late.via = 101;
        late.seq = 9;
        late.payload = new byte[Adpcm.SIZE];
        net.get(0).bye(around(0));
        deliver();
        byte[] d = late.encode();
        net.get(2).receive(d, 0, d.length, link(2, 1));
        assertEquals("{N1=0}", seen(2).toString());
    }

    @Test public void vanishedDeviceTimesOut() {
        build(2, "0-1");
        reach.clear();
        seconds(8);
        assertTrue(seen(0).isEmpty());
    }

    @Test public void survivesGarbage() {
        build(2, "0-1");
        for (int i = 0; i < 20_000; i++) {
            byte[] b = new byte[random.nextInt(300)];
            random.nextBytes(b);
            if (b.length > 8) {
                System.arraycopy(new Packet().encode(), 0, b, 0, 4);
                b[4] = (byte) (1 + random.nextInt(3));
                b[6] = 3;
            }
            net.get(0).receive(b, 0, b.length, link(0, 1));
            air.clear();
        }
    }

    @Test public void packetRoundTrip() {
        Packet p = new Packet();
        p.type = Packet.BEACON;
        p.ttl = 6;
        p.channel = 16;
        p.origin = -77;
        p.via = 5;
        p.seq = 1 << 30;
        p.payload = new byte[]{1, 2, 3};
        byte[] d = p.encode();
        Packet q = Packet.decode(d, 0, d.length);
        assertEquals(p.origin, q.origin);
        assertEquals(p.seq, q.seq);
        assertEquals(p.channel, q.channel);
        assertArrayEquals(p.payload, q.payload);
    }
}
