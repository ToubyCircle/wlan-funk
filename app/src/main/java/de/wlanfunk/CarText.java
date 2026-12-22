package de.wlanfunk;

import android.content.Context;

import java.util.List;

/** Texte fuer das Autodisplay; kurz, damit sie beim Fahren lesbar bleiben. */
final class CarText {
    private CarText() {}

    static String sending(Radio r) {
        if (r.resting()) return "Ton läuft über die Uhr";
        if (r.isMicLocked()) return "Nur Hören – App am Handy kurz öffnen, wenn du stehst";
        if (r.isPtt()) return r.talking() ? "Du sendest, höchstens 1 Minute" : "Sprechtaste – einschalten zum Sprechen";
        return r.isMuted() ? "Aus – du bist stumm" : r.sending() ? "Du sendest" : "An – sendet, sobald du sprichst";
    }

    static String contacts(Radio r) {
        List<Radio.Contact> list = r.contacts();
        StringBuilder b = new StringBuilder();
        for (Radio.Contact c : list) b.append(b.length() == 0 ? "" : ", ").append(c.name).append(c.talking ? " spricht" : "");
        return list.isEmpty() ? "Sonst niemand hier" : b.toString();
    }

    static String channel(Radio r, int channel) {
        int messages = r.mesh.chat.count(channel), unread = r.mesh.chat.unread(channel).size();
        StringBuilder names = new StringBuilder();
        for (Radio.Contact c : r.everyone())
            if (c.channel == channel) names.append(names.length() == 0 ? "" : ", ").append(c.name);
        String s = r.mesh.busy(channel) ? "sendet" : "";
        if (names.length() > 0) s += (s.isEmpty() ? "" : " · ") + names;
        if (unread > 0) s += (s.isEmpty() ? "" : " · ") + unread + " neu";
        else if (messages > 0) s += (s.isEmpty() ? "" : " · ") + messages + (messages == 1 ? " Nachricht" : " Nachrichten");
        return s;
    }

    /** Alles, was die Hauptansicht zeigt; aendert es sich, wird neu gezeichnet. */
    static String state(Context c) {
        Radio r = RadioService.radio;
        if (r == null) return "aus " + RadioService.channel(c);
        int channel = RadioService.channel(c);
        return channel + "|" + sending(r) + "|" + r.isPtt() + "|" + r.isSilent() + "|" + contacts(r) + "|" + r.mesh.chat.count(channel) + "|" + r.mesh.chat.version();
    }
}
