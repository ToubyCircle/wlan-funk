package de.wlanfunk;

import android.app.Service;
import android.content.Intent;
import android.os.Bundle;
import android.os.IBinder;

import androidx.core.app.RemoteInput;

import java.util.List;

/** Nimmt "Antworten" und "Gelesen" aus Benachrichtigungen und von Android Auto entgegen. */
public final class ReplyService extends Service {
    static final String REPLY = "de.wlanfunk.REPLY", READ = "de.wlanfunk.READ", TEXT = "text";

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null) handle(intent, intent.getIntExtra(RadioService.CHANNEL, 0));
        stopSelf(startId);
        return START_NOT_STICKY;
    }

    private void handle(Intent intent, int channel) {
        if (channel < 1 || channel > Chat.CHANNELS) return;
        Radio r = RadioService.radio;
        if (r == null) { // Funk wurde inzwischen beendet, damit ist auch der Chat weg
            ChatNotices.cancel(this, channel);
            return;
        }
        List<Chat.Message> shown = r.mesh.chat.unread(channel);
        r.mesh.chat.markRead(channel);
        Bundle input = REPLY.equals(intent.getAction()) ? RemoteInput.getResultsFromIntent(intent) : null;
        CharSequence said = input == null ? null : input.getCharSequence(TEXT);
        String text = said == null ? "" : said.toString().trim();
        if (text.isEmpty()) {
            ChatNotices.cancel(this, channel);
            return;
        }
        r.write(channel, text, m -> {
            shown.add(m);
            ChatNotices.show(getApplicationContext(), r.mesh, channel, shown, true); // zeigt, dass gesendet wurde
        });
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
