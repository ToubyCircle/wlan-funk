package de.wlanfunk;

import android.annotation.SuppressLint;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;

import androidx.core.app.NotificationChannelCompat;
import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationCompat.Action;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.app.Person;
import androidx.core.app.RemoteInput;

import java.util.List;

/** Benachrichtigungen ueber neue Nachrichten, eine je Kanal. Android Auto liest sie vor und nimmt Antworten entgegen. */
final class ChatNotices {
    private static final String GROUP = "chat";
    private static final int FIRST_ID = 10, MAX_SHOWN = 10;

    private ChatNotices() {}

    /** Zeigt die Nachrichten eines Kanals; silent aktualisiert ohne Ton. */
    @SuppressLint("MissingPermission") // ohne Erlaubnis zeigt Android sie einfach nicht
    static void show(Context c, Mesh mesh, int channel, List<Chat.Message> messages, boolean silent) {
        if (messages.isEmpty()) return;
        NotificationManagerCompat nm = NotificationManagerCompat.from(c);
        nm.createNotificationChannel(new NotificationChannelCompat.Builder(GROUP, NotificationManagerCompat.IMPORTANCE_HIGH)
                .setName("Neue Nachrichten").build());
        NotificationCompat.MessagingStyle style = new NotificationCompat.MessagingStyle(new Person.Builder().setName("Ich").build())
                .setConversationTitle("Kanal " + channel).setGroupConversation(true);
        for (Chat.Message m : messages.subList(Math.max(0, messages.size() - MAX_SHOWN), messages.size()))
            style.addMessage(m.text, m.time, mesh.own(m) ? null
                    : new Person.Builder().setName(m.name).setKey(String.valueOf(m.author)).build());

        Action reply = new Action.Builder(R.drawable.ic_stat, "Antworten", service(c, ReplyService.REPLY, channel, PendingIntent.FLAG_MUTABLE))
                .setSemanticAction(Action.SEMANTIC_ACTION_REPLY).setShowsUserInterface(false)
                .addRemoteInput(new RemoteInput.Builder(ReplyService.TEXT).setLabel("Antwort an Kanal " + channel).build()).build();
        Action read = new Action.Builder(R.drawable.ic_stat, "Gelesen", service(c, ReplyService.READ, channel, PendingIntent.FLAG_IMMUTABLE))
                .setSemanticAction(Action.SEMANTIC_ACTION_MARK_AS_READ).setShowsUserInterface(false).build();
        PendingIntent open = PendingIntent.getActivity(c, channel, new Intent(c, MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(MainActivity.CHANNEL, channel),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        nm.notify(FIRST_ID + channel, new NotificationCompat.Builder(c, GROUP).setSmallIcon(R.drawable.ic_stat).setStyle(style)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE).setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(open).setAutoCancel(true).setSilent(silent).addAction(reply).addAction(read).build());
    }

    /** Ist das Handy gerade mit Android Auto verbunden? */
    static boolean inCar(Context c) {
        try (Cursor q = c.getContentResolver().query(Uri.parse("content://androidx.car.app.connection"),
                new String[]{"CarConnectionState"}, null, null, null)) {
            return q != null && q.moveToFirst() && q.getInt(0) != 0;
        } catch (RuntimeException e) {
            return false; // Android Auto ist nicht installiert
        }
    }

    private static PendingIntent service(Context c, String action, int channel, int mutability) {
        return PendingIntent.getService(c, channel, new Intent(c, ReplyService.class).setAction(action)
                .putExtra(MainActivity.CHANNEL, channel), PendingIntent.FLAG_UPDATE_CURRENT | mutability);
    }

    static void cancel(Context c, int channel) { NotificationManagerCompat.from(c).cancel(FIRST_ID + channel); }

    static void cancelAll(Context c) { for (int i = 1; i <= Chat.CHANNELS; i++) cancel(c, i); }
}
