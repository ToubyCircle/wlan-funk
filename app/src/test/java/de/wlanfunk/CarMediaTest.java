package de.wlanfunk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.support.v4.media.MediaBrowserCompat.MediaItem;
import android.support.v4.media.session.PlaybackStateCompat;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowSystemClock;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** Prueft die Bedienung fuer Android Auto ohne Auto. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class CarMediaTest {
    private CarMedia car;

    @Before public void connect() { car = Robolectric.buildService(CarMedia.class).create().get(); }

    @After public void off() { RadioService.radio = null; }

    private Radio on() { return RadioService.radio = new Radio(car, 1, 42); }

    private List<String> list(String parent) {
        List<String> out = new ArrayList<>();
        for (MediaItem i : car.items(parent))
            out.add(i.getDescription().getTitle() + (i.getDescription().getSubtitle() == null ? "" : " | " + i.getDescription().getSubtitle()));
        return out;
    }

    private List<String> buttons() {
        List<String> out = new ArrayList<>();
        for (PlaybackStateCompat.CustomAction a : car.state().getCustomActions()) out.add(a.getName().toString());
        return out;
    }

    @Test public void tabsAreFolders() {
        for (MediaItem i : car.items(CarMedia.ROOT)) assertTrue(i.isBrowsable());
        assertEquals(3, car.items(CarMedia.ROOT).size()); // Android Auto zeigt hoechstens vier
    }

    @Test public void radioOffIsNeverSwitchedOnByPlay() {
        ShadowSystemClock.advanceBy(Duration.ofMinutes(1));
        car.callback.onPlay();
        assertNull(RadioService.radio);
        assertEquals(List.of("Funk einschalten"), buttons());
        assertEquals(List.of("Funk einschalten"), list(CarMedia.RADIO));
        assertEquals(PlaybackStateCompat.STATE_STOPPED, car.state().getState());
    }

    @Test public void playAndPauseSwitchSending() {
        Radio r = on();
        r.setMuted(true);
        car.callback.onPlay(); // gleich nach dem Verbinden: das war Android Auto, nicht der Fahrer
        assertTrue(r.isMuted());
        ShadowSystemClock.advanceBy(Duration.ofMillis(CarMedia.AUTOPLAY + 1));
        car.callback.onPlay();
        assertFalse(r.isMuted());
        assertEquals(PlaybackStateCompat.STATE_PLAYING, car.state().getState());
        car.callback.onPause();
        assertTrue(r.isMuted());
        assertEquals(PlaybackStateCompat.STATE_PAUSED, car.state().getState());
        car.callback.onPlayFromMediaId(CarMedia.SEND, null);
        assertFalse(r.isMuted());
        car.callback.onStop();
        assertFalse(r.isMuted());
    }

    @Test public void talkKey() {
        Radio r = on();
        car.callback.onCustomAction(CarMedia.MODE, null);
        assertTrue(r.isPtt());
        assertEquals(PlaybackStateCompat.STATE_PAUSED, car.state().getState());
        ShadowSystemClock.advanceBy(Duration.ofMillis(CarMedia.AUTOPLAY + 1));
        car.callback.onPlay();
        assertTrue(r.talking());
        assertEquals(PlaybackStateCompat.STATE_PLAYING, car.state().getState());
        car.callback.onCustomAction(CarMedia.MODE, null);
        assertFalse(r.isPtt());
    }

    @Test public void channelsWrapAround() {
        on();
        car.callback.onCustomAction(CarMedia.DOWN, null);
        assertEquals(8, RadioService.channel(car));
        car.callback.onCustomAction(CarMedia.UP, null);
        assertEquals(1, RadioService.channel(car));
        car.callback.onPlayFromMediaId(CarMedia.CHANNEL + 5, null);
        assertEquals("Kanal 5 ✓", list(CarMedia.CHANNELS).get(4));
        assertEquals(8, list(CarMedia.CHANNELS).size());
    }

    @Test public void newestMessagesFirst() {
        Radio r = on();
        assertEquals("Kanal 1 | Noch keine Nachrichten", list(CarMedia.MESSAGES).get(0));
        for (int i = 1; i <= 7; i++) r.mesh.write(1, "Nachricht " + i, 1000 + i);
        assertEquals("Ich | Nachricht 7", list(CarMedia.MESSAGES).get(0));
        assertEquals(5, list(CarMedia.MESSAGES).size());
        car.callback.onPlayFromMediaId("nachricht-6", null); // antippen tut nichts
        assertEquals(1, RadioService.channel(car));
    }

    @Test public void onlyListeningUntilTheAppWasOpen() {
        Radio r = on();
        r.setMicLocked(true);
        assertEquals("Senden | Nur Hören", list(CarMedia.RADIO).get(0));
        assertEquals(PlaybackStateCompat.STATE_PAUSED, car.state().getState());
        car.callback.onCustomAction(CarMedia.LISTEN, null);
        assertTrue(r.isSilent());
        assertEquals("Hören | Aus", list(CarMedia.RADIO).get(1));
    }

    @Test public void strangersAreRefused() { assertNull(car.onGetRoot("com.fremd.app", 99999, null)); }
}
