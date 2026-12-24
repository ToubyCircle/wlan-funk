package de.wlanfunk;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.support.v4.media.MediaBrowserCompat.MediaItem;
import android.support.v4.media.MediaDescriptionCompat;
import android.support.v4.media.MediaMetadataCompat;
import android.support.v4.media.session.MediaSessionCompat;
import android.support.v4.media.session.PlaybackStateCompat;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.media.MediaBrowserServiceCompat;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Bedienung in Android Auto. Eigene Ansichten laesst Android Auto nur bei Apps aus dem Play Store zu, Medien-Apps dagegen
 * auch aus unbekannten Quellen. Deshalb tritt der Funk hier als Mediaplayer auf: Play/Pause schaltet das Senden,
 * weitere Tasten Kanal, Ton und Sprechtaste; Reiter zeigen Funk, Kanaele und Nachrichten.
 */
public final class CarMedia extends MediaBrowserServiceCompat {
    static final String ROOT = "wurzel", RADIO = "funk", CHANNELS = "kanaele", MESSAGES = "nachrichten";
    static final String POWER = "ein", OFF = "aus", SEND = "senden", LISTEN = "hoeren", MODE = "modus", DOWN = "zurueck", UP = "weiter", CHANNEL = "kanal-";
    private static final String ANDROID_AUTO = "com.google.android.projection.gearhead";
    /** So lange nach dem Verbinden zaehlt Play nicht: Android Auto startet die letzte Medien-App gern von selbst. */
    static final int AUTOPLAY = 5000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private MediaSessionCompat session;
    private String shown = "", listed = "";
    private long connected;

    private final Runnable watch = new Runnable() {
        @Override public void run() {
            update();
            handler.postDelayed(this, 500);
        }
    };

    final MediaSessionCompat.Callback callback = new MediaSessionCompat.Callback() {
        @Override public void onPlay() {
            if (SystemClock.elapsedRealtime() - connected > AUTOPLAY) send(true);
            refresh();
        }

        @Override public void onPause() {
            send(false);
            refresh();
        }

        @Override public void onStop() { refresh(); } // der Funk laeuft weiter, auch wenn eine andere App spielt

        @Override public void onPlayFromSearch(String query, Bundle extras) { refresh(); }

        @Override public void onPlayFromMediaId(String id, Bundle extras) {
            press(id);
            refresh();
        }

        @Override public void onCustomAction(String action, Bundle extras) {
            press(action);
            refresh();
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        connected = SystemClock.elapsedRealtime();
        session = new MediaSessionCompat(this, "WLAN-Funk");
        session.setCallback(callback, handler);
        session.setActive(true);
        setSessionToken(session.getSessionToken());
        handler.post(watch);
    }

    @Override public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        session.release();
        super.onDestroy();
    }

    /** Nur Android Auto (und die App selbst) darf den Funk bedienen. */
    @Nullable @Override public BrowserRoot onGetRoot(@NonNull String client, int uid, @Nullable Bundle hints) {
        String[] real = getPackageManager().getPackagesForUid(uid);
        if (real == null || !Arrays.asList(real).contains(client) || !client.equals(ANDROID_AUTO) && !client.equals(getPackageName())) {
            Log.i("wlanfunk", "Medienzugriff abgelehnt: " + client);
            return null;
        }
        connected = SystemClock.elapsedRealtime();
        return new BrowserRoot(ROOT, null);
    }

    @Override public void onLoadChildren(@NonNull String parent, @NonNull Result<List<MediaItem>> result) { result.sendResult(items(parent)); }

    // ---- Inhalt ----

    List<MediaItem> items(String parent) {
        List<MediaItem> out = new ArrayList<>();
        Radio r = RadioService.radio;
        int current = RadioService.channel(this);
        switch (parent) {
            case ROOT:
                out.add(item(RADIO, "Funk", "", R.drawable.ic_car_mic, true));
                out.add(item(CHANNELS, "Kanäle", "", R.drawable.ic_car_up, true));
                out.add(item(MESSAGES, "Chat", "", R.drawable.ic_car_chat, true));
                break;
            case RADIO:
                if (r == null) {
                    out.add(item(POWER, "Funk einschalten", "", R.drawable.ic_car_power, false));
                    break;
                }
                out.add(item(SEND, "Senden", CarText.sending(r), R.drawable.ic_car_mic, false));
                out.add(item(LISTEN, "Hören", r.isSilent() ? "Aus" : "An", r.isSilent() ? R.drawable.ic_car_silent : R.drawable.ic_car_sound, false));
                out.add(item(MODE, r.isPtt() ? "Sprechtaste" : "Automatisch",
                        r.isPtt() ? "Umschalten auf automatisch" : "Umschalten auf Sprechtaste", modeIcon(), false));
                out.add(item(OFF, "Funk ausschalten", "", R.drawable.ic_car_power, false));
                break;
            case CHANNELS:
                for (int i = 1; i <= Chat.CHANNELS; i++)
                    out.add(item(CHANNEL + i, "Kanal " + i + (i == current ? " ✓" : ""), CarText.channel(r, i), 0, false));
                break;
            case MESSAGES:
                List<Chat.Message> all = r == null ? new ArrayList<>() : r.mesh.chat.messages(current);
                for (int i = all.size() - 1; i >= Math.max(0, all.size() - 5); i--) // neueste zuerst
                    out.add(item("nachricht-" + i, r.mesh.own(all.get(i)) ? "Ich" : all.get(i).name, all.get(i).text, 0, false));
                if (out.isEmpty()) out.add(item("leer", "Kanal " + current, "Noch keine Nachrichten", 0, false));
                break;
            default:
        }
        return out;
    }

    private MediaItem item(String id, String title, String text, int icon, boolean folder) {
        MediaDescriptionCompat.Builder d = new MediaDescriptionCompat.Builder().setMediaId(id).setTitle(title);
        if (!text.isEmpty()) d.setSubtitle(text);
        if (icon != 0) d.setIconUri(Uri.parse("android.resource://" + getPackageName() + "/" + icon));
        return new MediaItem(d.build(), folder ? MediaItem.FLAG_BROWSABLE : MediaItem.FLAG_PLAYABLE);
    }

    private int modeIcon() { return RadioService.ptt(this) ? R.drawable.ic_car_touch : R.drawable.ic_car_auto; }

    /** Sendet dieses Geraet, sobald gesprochen wird, oder bei Sprechtaste gerade jetzt? */
    private static boolean open(Radio r) {
        return r != null && !r.isMicLocked() && !r.resting() && (r.isPtt() ? r.talking() : !r.isMuted());
    }

    PlaybackStateCompat state() {
        Radio r = RadioService.radio;
        PlaybackStateCompat.Builder b = new PlaybackStateCompat.Builder()
                .setActions(PlaybackStateCompat.ACTION_PLAY | PlaybackStateCompat.ACTION_PAUSE | PlaybackStateCompat.ACTION_PLAY_PAUSE
                        | PlaybackStateCompat.ACTION_STOP | PlaybackStateCompat.ACTION_PLAY_FROM_MEDIA_ID | PlaybackStateCompat.ACTION_PLAY_FROM_SEARCH)
                .setState(r == null ? PlaybackStateCompat.STATE_STOPPED : open(r) ? PlaybackStateCompat.STATE_PLAYING : PlaybackStateCompat.STATE_PAUSED,
                        PlaybackStateCompat.PLAYBACK_POSITION_UNKNOWN, 0);
        if (r == null) return b.addCustomAction(POWER, "Funk einschalten", R.drawable.ic_car_power).build();
        // Die ersten beiden liegen neben Play/Pause
        return b.addCustomAction(DOWN, "Kanal zurück", R.drawable.ic_car_down)
                .addCustomAction(UP, "Kanal weiter", R.drawable.ic_car_up)
                .addCustomAction(LISTEN, r.isSilent() ? "Ton einschalten" : "Ton ausschalten", r.isSilent() ? R.drawable.ic_car_silent : R.drawable.ic_car_sound)
                .addCustomAction(MODE, r.isPtt() ? "Automatisch senden" : "Sprechtaste verwenden", modeIcon()).build();
    }

    private MediaMetadataCompat metadata() {
        Radio r = RadioService.radio;
        int channel = RadioService.channel(this);
        return new MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_MEDIA_ID, "funk")
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, "Kanal " + channel + " · " + CarText.sending(r))
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, CarText.contacts(r))
                .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, "WLAN-Funk")
                .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, -1)
                .putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, picture(channel,
                        r != null && r.sending() ? Ui.GREEN : CarText.receiving(r) ? Ui.AMBER : Ui.PANEL)).build();
    }

    /** Kanalnummer; gruen, wenn du sendest, gelb, wenn jemand spricht. */
    private static Bitmap picture(int channel, int color) {
        Bitmap b = Bitmap.createBitmap(320, 320, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(color);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(Color.WHITE);
        p.setTextAlign(Paint.Align.CENTER);
        p.setTypeface(Typeface.DEFAULT_BOLD);
        p.setTextSize(220);
        c.drawText(String.valueOf(channel), 160, 238, p);
        return b;
    }

    // ---- Bedienung ----

    private void send(boolean on) {
        Radio r = RadioService.radio;
        if (r == null) return; // Einschalten nur ueber die eigene Taste, nie von selbst
        if (on) r.claim();
        if (r.isPtt()) r.latch(on);
        else r.setMuted(!on);
    }

    private void press(String id) {
        Context c = this;
        Radio r = RadioService.radio;
        int channel = RadioService.channel(c);
        if (id.equals(POWER)) {
            try {
                if (r == null && Permissions.missing(c, Permissions.microphone()).length == 0) RadioService.start(c);
            } catch (RuntimeException e) { // Android kann den Start aus dem Hintergrund verbieten
                Log.w("wlanfunk", "Start aus dem Auto", e);
            }
            handler.postDelayed(this::refresh, 1000);
        } else if (id.equals(OFF)) RadioService.stop(c);
        else if (id.equals(SEND)) send(!open(r));
        else if (id.equals(LISTEN)) RadioService.setSilent(c, !RadioService.silent(c));
        else if (id.equals(MODE)) RadioService.setPtt(c, !RadioService.ptt(c));
        else if (id.equals(DOWN)) RadioService.setChannel(c, channel == 1 ? Chat.CHANNELS : channel - 1);
        else if (id.equals(UP)) RadioService.setChannel(c, channel == Chat.CHANNELS ? 1 : channel + 1);
        else if (id.startsWith(CHANNEL)) RadioService.setChannel(c, Integer.parseInt(id.substring(CHANNEL.length())));
    }

    private void refresh() {
        shown = "";
        update();
    }

    private void update() {
        String now = CarText.state(this);
        if (!now.equals(shown)) {
            shown = now;
            session.setMetadata(metadata());
            session.setPlaybackState(state());
        }
        Radio r = RadioService.radio;
        StringBuilder lists = new StringBuilder(now);
        for (int i = 1; i <= Chat.CHANNELS; i++) lists.append('|').append(CarText.channel(r, i));
        if (lists.toString().equals(listed)) return;
        listed = lists.toString();
        for (String parent : new String[]{RADIO, CHANNELS, MESSAGES}) notifyChildrenChanged(parent);
    }
}
