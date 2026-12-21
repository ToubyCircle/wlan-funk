package de.wlanfunk;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Verwaltet Teilnehmer und reicht den Verbindungsaufbau zwischen den Browsern weiter. */
final class Rooms {
    static final int MAX_MEMBERS = 12;
    private static final long HOLD = 10_000, GONE = 6_000;

    private static final class Member {
        int id, channel, polls;
        String name;
        long idleSince = System.nanoTime();
        final List<String> inbox = new ArrayList<>();
    }

    private final Map<String, Member> members = new LinkedHashMap<>();
    private int lastId;

    /** Liefert null, wenn alle Plaetze belegt sind. */
    synchronized String join(int channel, String name) {
        expire();
        if (members.size() >= MAX_MEMBERS) return null;
        Member m = new Member();
        m.id = ++lastId;
        m.channel = channel;
        name = name.trim();
        m.name = name.isEmpty() ? "Gerät " + m.id : name.substring(0, Math.min(24, name.length()));
        StringBuilder peers = new StringBuilder();
        for (Member o : members.values()) {
            if (o.channel != channel) continue;
            if (peers.length() > 0) peers.append(',');
            peers.append(describe(o));
            o.inbox.add("{\"type\":\"joined\",\"peer\":" + describe(m) + "}");
        }
        String token = UUID.randomUUID().toString();
        members.put(token, m);
        notifyAll();
        return "{\"id\":" + m.id + ",\"token\":\"" + token + "\",\"peers\":[" + peers + "]}";
    }

    /** Wartet auf Nachrichten; null bei unbekanntem Teilnehmer. */
    synchronized String poll(String token) throws InterruptedException {
        expire();
        Member m = members.get(token);
        if (m == null) return null;
        m.polls++;
        try {
            long end = System.nanoTime() + HOLD * 1_000_000;
            while (m.inbox.isEmpty() && members.get(token) == m) {
                long left = (end - System.nanoTime()) / 1_000_000;
                if (left <= 0) break;
                wait(Math.min(left, 2000));
                expire();
            }
        } finally {
            m.polls--;
            m.idleSince = System.nanoTime();
        }
        String out = "[" + String.join(",", m.inbox) + "]";
        m.inbox.clear();
        return out;
    }

    synchronized boolean send(String token, int to, String data) {
        Member from = members.get(token);
        if (from == null) return false;
        for (Member m : members.values())
            if (m.id == to && m.channel == from.channel && m.inbox.size() < 500)
                m.inbox.add("{\"type\":\"signal\",\"from\":" + from.id + ",\"data\":" + quote(data) + "}");
        notifyAll();
        return true;
    }

    synchronized void leave(String token) {
        Member m = members.remove(token);
        if (m != null) farewell(m);
    }

    synchronized List<String> describeAll() {
        expire();
        List<String> out = new ArrayList<>();
        for (Member m : members.values()) out.add(m.name + " (Kanal " + m.channel + ")");
        return out;
    }

    private void expire() {
        long now = System.nanoTime();
        List<Member> gone = new ArrayList<>();
        for (Iterator<Member> it = members.values().iterator(); it.hasNext(); ) {
            Member m = it.next();
            if (m.polls == 0 && now - m.idleSince > GONE * 1_000_000) {
                it.remove();
                gone.add(m);
            }
        }
        for (Member m : gone) farewell(m);
    }

    private void farewell(Member gone) {
        for (Member m : members.values())
            if (m.channel == gone.channel) m.inbox.add("{\"type\":\"left\",\"id\":" + gone.id + "}");
        notifyAll();
    }

    private static String describe(Member m) {
        return "{\"id\":" + m.id + ",\"name\":" + quote(m.name) + "}";
    }

    static String quote(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
            else b.append(c);
        }
        return b.append('"').toString();
    }
}
