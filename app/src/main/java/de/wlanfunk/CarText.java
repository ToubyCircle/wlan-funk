package de.wlanfunk;

import android.content.Context;

import java.util.List;

/** Texte fuer das Autodisplay; kurz, damit sie beim Fahren lesbar bleiben. */
final class CarText {
    private CarText() {}

    static String sending(Radio r) {
        if (r == null) return "Funk ist aus";
        if (r.resting()) return "Ton läuft über die Uhr";
        if (r.isMicLocked()) return "Nur Hören";
        if (r.isPtt()) return r.talking() ? "Du sendest" : "Play zum Sprechen";
        return r.isMuted() ? "Stumm" : r.sending() ? "Du sendest" : "Sprich einfach los";
    }

    static String contacts(Radio r) {
        if (r == null) return "Einschalten antippen";
        if (r.isMicLocked()) return "Zum Senden App am Handy öffnen, wenn du stehst";
        List<Radio.Contact> list = r.contacts();
        StringBuilder b = new StringBuilder(r.isSilent() ? "Ton aus · " : "");
        for (int i = 0; i < list.size(); i++) b.append(i == 0 ? "" : ", ").append(list.get(i).name).append(list.get(i).talking ? " spricht" : "");
        return list.isEmpty() ? b + "Sonst niemand hier" : b.toString();
    }

    static String channel(Radio r, int channel) {
        if (r == null) return "";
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

    /** Alles, was Wiedergabeansicht und Tasten zeigen; aendert es sich, wird neu gezeichnet. */
    static String state(Context c) {
        Radio r = RadioService.radio;
        return RadioService.channel(c) + "|" + sending(r) + "|" + contacts(r) + "|" + RadioService.ptt(c) + "|" + RadioService.silent(c)
                + "|" + (r != null && r.isMuted()) + "|" + receiving(r);
    }

    static boolean receiving(Radio r) {
        if (r != null) for (Radio.Contact c : r.contacts()) if (c.talking) return true;
        return false;
    }
}
