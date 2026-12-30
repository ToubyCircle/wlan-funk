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
    private final Set<String> pairs = new HashSet<>();
    private final Deque<Runnable> air = new ArrayDeque<>();
    private final Random random = new Random(1);
    private long now;
    private int sent;
    private double loss;

    private static String pair(int a, int b) { return Math.min(a, b) + "-" + Math.max(a, b); }

    private Mesh.Link link(int from, int to) {
        return links.computeIfAbsent(from + ">" + to, k -> new Mesh.Link() {
            @Override public int rank() { return bluetooth.contains(pair(from, to)) ? Mesh.BLUETOOTH : Mesh.WLAN; }
            @Override public boolean companion() { return pairs.contains(pair(from, to)); }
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
        for (int i = 0; i < devices; i++) net.add(new Mesh(100 + i, i, "N" + i, 1, () -> now));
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
    private int[] talk(int frames) {
        int[] heard = new int[net.size()];
        Adpcm coder = new Adpcm();
        sent = 0;
        for (int t = 0; t < frames; t++, now += 20) {
            if (t % 50 == 0) {
                seconds(1);
                now -= 1000;
            }
            net.get(0).sound(coder.encode(new short[Adpcm.FRAME]));
            deliver();
            for (int i = 0; i < heard.length; i++)
                for (Mesh.Node n : net.get(i).onChannel()) if (n.jitter.poll() != null) heard[i]++;
        }
        return heard;
    }

    @Test public void chainRelays() {
        build(4, "0-1", "1-2", "2-3");
        assertEquals("{N1=0, N2=1, N3=2}", seen(0).toString());
        assertTrue(talk(200)[3] > 190);
    }

    @Test public void relayOnOtherChannelForwardsWithoutHearing() {
        build(3, "0-1", "1-2");
        net.get(1).setChannel(7);
        seconds(2);
        int[] h = talk(200);
        assertEquals(0, h[1]);
        assertTrue(h[2] > 190);
    }

    @Test public void noForwardingWhenAllHearEachOther() {
        build(5, "0-1", "0-2", "0-3", "0-4", "1-2", "1-3", "1-4", "2-3", "2-4", "3-4");
        talk(100);
        assertEquals(100 * 4 + 2 * 2 * 5 * 4, sent); // Ton plus Kennungen
    }

    @Test public void ringDoesNotLoop() {
        build(6, "0-1", "1-2", "2-3", "3-4", "4-5", "0-5");
        assertTrue(talk(200)[3] <= 200);
        assertTrue("Pakete: " + sent, sent < 200 * 9);
    }

    @Test public void secondPathTakesOver() {
        build(4, "0-1", "0-2", "1-3", "2-3");
        assertTrue(talk(200)[3] > 190);
        reach.remove("1-3");
        assertTrue(talk(300)[3] > 285);
    }

    @Test public void relaysReplaceLostDirectLink() {
        build(4, "0-1", "0-2", "1-3", "2-3", "0-3");
        reach.remove("0-3");
        assertTrue(talk(800)[3] > 480); // Umschalten dauert bis zu 4 s
    }

    @Test public void wifiAndBluetoothMix() {
        bluetooth.add("1-2");
        build(3, "0-1", "1-2");
        assertTrue(talk(300)[2] > 280);
    }

    /** Zwei Geraete mit allen drei Wegen zugleich; quality ist je Weg die Wahrscheinlichkeit, dass ein Paket ankommt. */
    private final double[] quality = {1, 1, 1};
    private final int[] used = new int[3];

    private Mesh.Link way(int from, int to, int rank) {
        return links.computeIfAbsent(from + ">" + to + "/" + rank, k -> new Mesh.Link() {
            @Override public int rank() { return rank; }
            @Override public void send(byte[] d) {
                if (from == 0 && d[4] == Packet.AUDIO) used[rank]++;
                if (random.nextDouble() < quality[rank]) air.add(() -> net.get(to).receive(d, 0, d.length, way(to, from, rank)));
            }
        });
    }

    private void beacons() {
        for (int i = 0; i < 2; i++) net.get(i).tick(java.util.Arrays.asList(way(i, 1 - i, 0), way(i, 1 - i, 1), way(i, 1 - i, 2)));
        deliver();
    }

    /** Anteil der Sprache, die ankommt. */
    private double threeWays(int seconds) {
        java.util.Arrays.fill(used, 0);
        int heard = 0;
        Adpcm coder = new Adpcm();
        short[] loud = new short[Adpcm.FRAME];
        java.util.Arrays.fill(loud, (short) 5000);
        for (int t = 0; t < seconds * 50; t++, now += 20) {
            if (t % 50 == 0) beacons();
            net.get(0).sound(coder.encode(loud));
            deliver();
            for (Mesh.Node n : net.get(1).onChannel()) if (n.jitter.poll() != null) heard++;
        }
        return heard / (seconds * 50.0);
    }

    private void two() {
        for (int i = 0; i < 2; i++) net.add(new Mesh(100 + i, i, "N" + i, 1, () -> now));
        for (int t = 0; t < 3; t++, now += 1000) beacons();
    }

    @Test public void wifiThenDirectThenBluetooth() {
        two();
        threeWays(5);
        assertArrayEquals(new int[]{250, 0, 0}, used);
        quality[0] = 0;
        threeWays(8); // umschalten
        threeWays(12);
        assertArrayEquals(new int[]{0, 600, 0}, used);
        quality[1] = 0;
        threeWays(20);
        threeWays(10);
        assertArrayEquals(new int[]{0, 0, 500}, used);
        quality[0] = 1; // wieder zu Hause
        threeWays(15);
        threeWays(5);
        assertArrayEquals(new int[]{250, 0, 0}, used);
    }

    @Test public void lossyDirectStaysAheadOfPerfectBluetooth() {
        two();
        quality[0] = 0;
        quality[1] = 0.8;
        threeWays(10);
        int direct = 0;
        for (int i = 0; i < 120; i++) {
            double heard = threeWays(1);
            if (net.get(0).rank(net.get(0).all().get(0)) == Mesh.DIRECT) direct++;
            if (i > 0) assertTrue("angekommen " + heard, heard > 0.9); // Bluetooth fuellt die Luecken
        }
        assertTrue("Wi-Fi Direct " + direct, direct >= 117);
    }

    @Test public void shakyWaysHelpEachOther() {
        two();
        quality[0] = 0.5;
        quality[1] = 0.6;
        quality[2] = 0;
        threeWays(20);
        double heard = threeWays(60);
        assertTrue("angekommen " + heard, heard > 0.9);
    }

    @Test public void oneShakyWayAlone() {
        two();
        quality[0] = quality[2] = 0;
        quality[1] = 0.7;
        threeWays(20);
        double heard = threeWays(60);
        assertTrue("angekommen " + heard, heard > 0.88);
    }

    /** Mehrere Handys mit allen drei Wegen; cut sperrt einzelne: "0>1/1" heisst, 1 hoert 0 nicht ueber Wi-Fi Direct. */
    private final Set<String> cut = new HashSet<>();

    private Mesh.Link part(int from, int to, int rank) {
        return links.computeIfAbsent(from + ">" + to + "/" + rank, k -> new Mesh.Link() {
            @Override public int rank() { return rank; }
            @Override public void send(byte[] d) { if (!cut.contains(k)) air.add(() -> net.get(to).receive(d, 0, d.length, part(to, from, rank))); }
        });
    }

    private void cut(int a, int b, int rank) {
        cut.add(a + ">" + b + "/" + rank);
        cut.add(b + ">" + a + "/" + rank);
    }

    private void crowd(int devices, int seconds) {
        for (int i = net.size(); i < devices; i++) {
            net.add(new Mesh(100 + i, i, "N" + i, 1, () -> now));
            net.get(i).ready = true;
        }
        for (int t = 0; t < seconds; t++, now += 1000)
            for (int i = 0; i < devices; i++) {
                List<Mesh.Link> to = new ArrayList<>();
                for (int j = 0; j < devices; j++) for (int r = 0; r < 3; r++) if (i != j) to.add(part(i, j, r));
                net.get(i).tick(to);
                deliver();
            }
    }

    private void offWifi(int devices) { for (int i = 0; i < devices; i++) for (int j = 0; j < i; j++) cut(i, j, Mesh.WLAN); }

    @Test public void oneWayLinkIsNotTrusted() {
        offWifi(2);
        cut.add("0>1/1"); // 1 hoert ueber Wi-Fi Direct nichts von 0, umgekehrt schon
        crowd(2, 5);
        Mesh a = net.get(0), b = net.get(1);
        assertTrue(!a.hasAnyFastLink() && !b.hasAnyFastLink());
        assertEquals(Mesh.BLUETOOTH, a.rank(a.all().get(0)));
        assertEquals(Boolean.TRUE, a.opens());
        assertEquals(Boolean.FALSE, b.opens());
        a.hosting = true;
        crowd(2, 2);
        b.avoidOpener(); // beigetreten, aber nichts gehoert: jetzt oeffnet der andere
        crowd(2, 2);
        assertEquals(Boolean.FALSE, a.opens());
        assertEquals(Boolean.TRUE, b.opens());
        a.hosting = false;
        b.hosting = true;
        cut.remove("0>1/1");
        crowd(2, 5);
        assertEquals(Mesh.DIRECT, a.rank(a.all().get(0)));
        assertTrue(a.hasAnyFastLink() && b.hasAnyFastLink());
    }

    @Test public void newcomerJoinsTheLivingGroup() {
        offWifi(4);
        for (int i = 1; i < 4; i++) cut(0, i, Mesh.DIRECT);
        net.clear();
        crowd(4, 1);
        net.get(2).hosting = true;
        net.get(0).hosting = true; // hat die kleinste Kennung und schon selbst eine geoeffnet, aber niemand ist darin
        crowd(4, 5);
        assertEquals(Boolean.FALSE, net.get(0).opens());
        assertEquals(Boolean.TRUE, net.get(2).opens());
        for (Mesh m : net) assertTrue(!m.shouldMove());
    }

    @Test public void phoneThatCannotOpenIsSkipped() {
        offWifi(2);
        cut(0, 1, Mesh.DIRECT);
        crowd(2, 1);
        net.get(0).ready = false;
        crowd(2, 4);
        assertEquals(Boolean.FALSE, net.get(0).opens());
        assertEquals(Boolean.TRUE, net.get(1).opens());
    }

    @Test public void twoGroupsMerge() {
        offWifi(4);
        for (int i = 0; i < 2; i++) for (int j = 2; j < 4; j++) cut(i, j, Mesh.DIRECT);
        crowd(4, 1);
        net.get(1).hosting = net.get(3).hosting = true;
        crowd(4, 5);
        assertTrue(!net.get(0).shouldMove() && !net.get(1).shouldMove());
        assertTrue(net.get(2).shouldMove() && net.get(3).shouldMove());
        net.get(3).hosting = false;
        cut(2, 3, Mesh.DIRECT);
        crowd(4, 6);
        assertEquals(Boolean.FALSE, net.get(2).opens());
        assertEquals(Boolean.FALSE, net.get(3).opens());
        assertEquals(Boolean.TRUE, net.get(1).opens());
    }

    @Test public void endedDirectSwitchesAtOnce() {
        offWifi(2);
        crowd(2, 5);
        Mesh a = net.get(0);
        assertEquals(Mesh.DIRECT, a.rank(a.all().get(0)));
        a.directEnded();
        assertEquals(Mesh.BLUETOOTH, a.rank(a.all().get(0)));
    }

    /** Holt eine App und liefert die noetigen Sekunden, -1 bei Abbruch. */
    private double transfer(double wifi, double direct, double bluetooth) throws Exception {
        two();
        quality[0] = wifi;
        quality[1] = direct;
        quality[2] = bluetooth;
        byte[] apk = new byte[421_337];
        random.nextBytes(apk);
        new Transfer(net.get(0), () -> now).offer(apk, 60);
        net.get(0).setVersion(60, "12.60", false);
        Transfer t = new Transfer(net.get(1), () -> now);
        for (int i = 0; i < 8; i++, now += 1000) beacons();
        Mesh.Node from = net.get(1).all().get(0);
        assertEquals(60, from.version);
        t.fetch(from);
        long start = now;
        for (int i = 0; i < 40_000; i++, now += 50) {
            if (i % 20 == 0) beacons();
            byte[] done;
            try {
                done = t.step();
            } catch (java.io.IOException e) {
                return -1;
            }
            // Pakete eines Umlaufs, hoechstens so viele, wie Bluetooth schafft
            for (int n = air.size(); n > 0; n--) air.poll().run();
            if (done != null) {
                assertArrayEquals(apk, done);
                return (now - start) / 1000.0;
            }
        }
        return -1;
    }

    @Test public void updateOverWifi() throws Exception { assertTrue(transfer(1, 0, 0) > 0); }

    @Test public void updateOverBluetoothOnly() throws Exception {
        double seconds = transfer(0, 0, 1);
        assertTrue("Sekunden: " + seconds, seconds > 0 && seconds < 60);
    }

    @Test public void updateSurvivesLosses() throws Exception {
        double seconds = transfer(0, 0.7, 0);
        assertTrue("Sekunden: " + seconds, seconds > 0 && seconds < 120);
    }

    /** Mitten im Laden ist das andere Handy acht Sekunden weg und kommt zurueck, mit derselben oder nach einem Neustart mit neuer Kennung. */
    @Test public void updateGoesOnAfterAGapOrARestart() throws Exception {
        for (boolean restart : new boolean[] {false, true}) {
            net.clear();
            air.clear();
            two();
            quality[0] = quality[1] = quality[2] = 0.7;
            byte[] apk = new byte[421_337];
            random.nextBytes(apk);
            new Transfer(net.get(0), () -> now).offer(apk, 60);
            net.get(0).setVersion(60, "12.60", false);
            Transfer t = new Transfer(net.get(1), () -> now);
            for (int i = 0; i < 12; i++, now += 1000) beacons();
            t.fetch(net.get(1).all().get(0));
            byte[] done = null;
            int gone = -1;
            for (int i = 0; i < 1600 && done == null; i++, now += 50) {
                if (gone < 0 && t.percent() >= 20) {
                    gone = i;
                    quality[0] = quality[1] = quality[2] = 0;
                }
                if (gone >= 0 && i == gone + 160) {
                    quality[0] = quality[1] = quality[2] = 0.7;
                    if (restart) {
                        net.set(0, new Mesh(777, 0, "N0", 1, () -> now));
                        net.get(0).setVersion(60, "12.60", false);
                        new Transfer(net.get(0), () -> now).offer(apk, 60);
                    }
                }
                if (i % 20 == 0) beacons();
                done = t.step();
                for (int n = air.size(); n > 0; n--) air.poll().run();
            }
            assertArrayEquals(apk, done);
            assertTrue(gone >= 0);
        }
    }

    @Test public void updateGivesUpWithoutConnection() throws Exception {
        two();
        Transfer t = new Transfer(net.get(1), () -> now);
        t.fetch(net.get(1).all().get(0));
        boolean failed = false;
        try {
            for (int i = 0; i < 2000; i++, now += 50) assertTrue(t.step() == null);
        } catch (java.io.IOException e) {
            failed = true;
        }
        assertTrue(failed);
    }

    @Test public void weakWifiIsAnnounced() {
        two();
        assertTrue(!net.get(1).weakAround());
        net.get(0).setWeak(true);
        beacons();
        assertTrue(net.get(1).weakAround());
        net.get(0).setWeak(false);
        beacons();
        assertTrue(!net.get(1).weakAround());
    }

    @Test public void versionReachesEveryoneAndIgnoresNonsense() {
        build(3, "0-1", "1-2");
        net.get(0).setVersion(38, "11.38", false);
        net.get(1).setVersion(39, "<b>", false);
        seconds(8);
        Mesh.Node first = null, second = null;
        for (Mesh.Node n : net.get(2).all()) {
            if (n.id == net.get(0).id) first = n;
            if (n.id == net.get(1).id) second = n;
        }
        assertEquals(38, first.version); // ueber ein Relais
        assertEquals("11.38", first.versionName);
        assertEquals(0, second.version);
    }

    @Test public void rangeEndsAfterFiveRelays() {
        build(8, "0-1", "1-2", "2-3", "3-4", "4-5", "5-6", "6-7");
        assertEquals("{N1=0, N2=1, N3=2, N4=3, N5=4, N6=5}", seen(0).toString());
    }

    @Test public void toleratesLoss() {
        build(4, "0-1", "1-2", "2-3");
        loss = 0.05;
        assertTrue(talk(500)[3] > 400);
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
            byte[] b = new byte[random.nextInt(400)];
            random.nextBytes(b);
            if (b.length > 8) {
                System.arraycopy(new Packet().encode(), 0, b, 0, 4);
                b[4] = (byte) (1 + random.nextInt(5));
                b[6] = 3;
                b[7] = (byte) (1 + random.nextInt(8));
            }
            net.get(0).receive(b, 0, b.length, link(0, 1));
            air.clear();
        }
    }

    @Test public void packetRoundTrip() {
        Packet p = new Packet();
        p.type = Packet.BEACON;
        p.ttl = 6;
        p.channel = 8;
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

    // ---- Chat ----

    private String chat(int device, int channel) {
        StringBuilder b = new StringBuilder();
        for (Chat.Message m : net.get(device).chat.messages(channel)) b.append(m.text).append(' ');
        return b.toString().trim();
    }

    private final Map<Integer, Integer> channels = new HashMap<>();

    private void write(int device, String text) {
        net.get(device).write(channels.getOrDefault(device, 1), text, now);
        deliver();
    }

    @Test public void messagesReachWholeChainAtOnce() {
        build(8, "0-1", "1-2", "2-3", "3-4", "4-5", "5-6", "6-7");
        write(0, "Hallo");
        for (int i = 0; i < 8; i++) assertEquals("Hallo", chat(i, 1)); // weiter als die Sprache
        assertEquals(1, net.get(7).chat.unread(1).size());
        assertEquals(0, net.get(0).chat.unread(1).size());
    }

    @Test public void newDeviceGetsHistoryFromSurvivor() {
        build(3, "0-1");
        write(0, "eins");
        write(1, "zwei");
        channels.put(1, 5);
        write(1, "fuenf");
        reach.clear(); // Geraet 0 geht, 1 bleibt, 2 kommt neu dazu
        reach.add("1-2");
        seconds(4);
        assertEquals("eins zwei", chat(2, 1));
        assertEquals("fuenf", chat(2, 5));
    }

    @Test public void arrivalsAreReportedOnce() {
        build(4, "0-1", "0-2", "1-2");
        List<String> log = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            int device = i;
            net.get(i).arrival = (m, live) -> log.add(device + m.text + (live ? "neu" : "alt"));
        }
        write(0, "A");
        java.util.Collections.sort(log);
        assertEquals("[1Aneu, 2Aneu]", log.toString());
        reach.add("2-3");
        seconds(4);
        assertEquals("[1Aneu, 2Aneu, 3Aalt]", log.toString());
    }

    @Test public void separatedGroupsMerge() {
        build(4, "0-1", "2-3");
        write(0, "A");
        now += 10;
        write(3, "B");
        reach.add("1-2");
        seconds(6);
        for (int i = 0; i < 4; i++) assertEquals("A B", chat(i, 1));
    }

    @Test public void lostMessagesAreRepaired() {
        build(3, "0-1", "1-2");
        loss = 0.4;
        for (int i = 0; i < 20; i++, now += 5) write(i % 3, "m" + i);
        seconds(60);
        assertEquals(20, net.get(0).chat.count(1));
        assertEquals(chat(0, 1), chat(1, 1));
        assertEquals(chat(0, 1), chat(2, 1));
    }

    @Test public void onlyNewestAreKeptAndExchangeStops() {
        build(2);
        for (int i = 0; i < 130; i++, now += 5) write(i % 2, "m" + i);
        for (int i = 0; i < 100; i++, now += 5) write(1, "n" + i);
        reach.add("0-1");
        seconds(30);
        assertEquals(Chat.KEEP, net.get(0).chat.count(1));
        assertEquals(chat(0, 1), chat(1, 1));
        sent = 0;
        seconds(5);
        assertEquals(20, sent); // nur noch Kennungen und Wege
    }

    @Test public void historyIsNotSentByEveryone() {
        build(6, "0-1", "0-2", "0-3", "0-4", "1-2", "1-3", "1-4", "2-3", "2-4", "3-4");
        for (int i = 0; i < 30; i++, now += 5) write(0, "m" + i);
        for (int i = 0; i < 5; i++) reach.add(i + "-5");
        sent = 0;
        seconds(5);
        assertEquals(30, net.get(5).chat.count(1));
        assertTrue("Pakete: " + sent, sent < 2 * 5 * 30 + 30 * 3 + 60);
    }

    @Test public void busyChannelIsVisibleElsewhere() {
        build(3, "0-1", "1-2");
        net.get(2).setChannel(4);
        seconds(2);
        talk(10);
        assertTrue(net.get(2).busy(1));
        assertTrue(net.get(0).busy(1));
        assertTrue(!net.get(2).busy(4));
        now += 1000;
        assertTrue(!net.get(2).busy(1));
    }

    @Test public void messageRoundTripAndLimits() {
        StringBuilder t = new StringBuilder();
        for (int i = 0; i < Chat.MAX_TEXT / 2; i++) t.append("\uD83D\uDE00");
        Chat.Message m = new Chat().write(8, 7, "Jörg", t.toString(), 5), n = Chat.Message.decode(m.encode());
        assertEquals(m.text, n.text);
        assertEquals("Jörg", n.name);
        assertEquals(7, n.author);
        assertEquals(m, n);
    }

    // ---- Uhr und Handy: 0 = anderes Handy, 1 = eigenes Handy, 2 = eigene Uhr ----

    private void buildWatch(String... reachable) {
        bluetooth.add("1-2");
        pairs.add("1-2");
        build(3, reachable);
    }

    @Test public void watchHearsOthersThroughPhone() {
        buildWatch("0-1", "1-2");
        assertTrue(talk(300)[2] > 280);
        assertTrue(net.get(2).paired());
        assertTrue(!net.get(0).paired());
    }

    @Test public void watchContinuesWithoutPhone() {
        buildWatch("0-1", "1-2", "0-2");
        reach.remove("0-1");
        reach.remove("1-2");
        seconds(8);
        assertTrue(!net.get(2).paired());
        assertTrue(talk(200)[2] > 190);
    }

    @Test public void companionDoesNotSteerWifiDirect() {
        buildWatch("1-2");
        assertEquals(null, net.get(1).opens());
        assertTrue(!net.get(1).hasAnyFastLink());
        assertEquals(0, net.get(1).onOtherChannels());
        net.get(2).sound(new byte[Adpcm.SIZE]);
        deliver();
        assertTrue(net.get(1).busy(1));
    }

    @Test public void onlyOneOfWatchAndPhoneHasSound() {
        Turn phone = new Turn(false), watch = new Turn(true);
        assertTrue(watch.hear(phone.number(), phone.mine())); // frische Uhr uebernimmt
        phone.hear(watch.number(), watch.mine());
        assertTrue(watch.mine() && !phone.mine());
        phone.claim();
        watch.hear(phone.number(), phone.mine());
        assertTrue(phone.mine() && !watch.mine());
        for (int i = 0; i < 5; i++) { // regelmaessige Gruesse aendern nichts
            phone.hear(watch.number(), watch.mine());
            watch.hear(phone.number(), phone.mine());
        }
        assertTrue(phone.mine() && !watch.mine());
        phone.claim(); // beide zugleich
        watch.claim();
        int n = phone.number();
        boolean m = phone.mine();
        phone.hear(watch.number(), watch.mine());
        watch.hear(n, m);
        assertTrue(watch.mine() && !phone.mine());
        Turn restarted = new Turn(false); // Handy-App neu gestartet
        restarted.hear(watch.number(), watch.mine());
        assertTrue(!restarted.mine());
    }
}
