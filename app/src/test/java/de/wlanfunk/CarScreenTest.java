package de.wlanfunk;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.car.app.model.ListTemplate;
import androidx.car.app.model.Row;
import androidx.car.app.model.SectionedItemList;
import androidx.car.app.testing.TestCarContext;
import androidx.test.core.app.ApplicationProvider;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.List;

/** Prueft die Ansicht fuer Android Auto ohne Auto: Inhalt und gleichbleibende Zeilenzahl. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class CarScreenTest {
    private final TestCarContext car = TestCarContext.createCarContext(ApplicationProvider.getApplicationContext());

    @After public void off() { RadioService.radio = null; }

    private List<String> rows() {
        ListTemplate t = (ListTemplate) new CarScreen(car).onGetTemplate();
        List<String> out = new ArrayList<>();
        for (SectionedItemList s : t.getSectionedLists()) {
            out.add("# " + s.getHeader());
            for (Object o : s.getItemList().getItems()) {
                Row r = (Row) o;
                out.add(r.getTitle() + (r.getTexts().isEmpty() ? "" : " | " + r.getTexts().get(0))
                        + (r.getToggle() == null ? "" : r.getToggle().isChecked() ? " [an]" : " [aus]"));
            }
        }
        return out;
    }

    @Test public void radioOff() {
        List<String> rows = rows();
        assertEquals("Funk ist aus | Antippen zum Einschalten", rows.get(1));
        assertEquals(2 + 2 + CarScreen.MESSAGES, rows.size()); // eingeschaltet kommt "Hören" dazu
    }

    @Test public void showsToggleChannelAndNewestMessages() {
        Radio r = new Radio(car, 1, 42);
        RadioService.radio = r;
        RadioService.setChannel(car, 3);
        int before = rows().size();
        for (int i = 1; i <= 6; i++) r.mesh.write(3, "Nachricht " + i, 1000 + i);
        List<String> rows = rows();
        assertEquals(before, rows.size());
        assertEquals("Senden | An – sendet, sobald du sprichst [an]", rows.get(1));
        assertEquals("Hören | An [an]", rows.get(2));
        assertEquals("Kanal 3 | Sonst niemand hier", rows.get(3));
        assertEquals("Ich | Nachricht 6", rows.get(5));
        assertEquals("Ich | Nachricht 4", rows.get(7));
        r.setMuted(true);
        RadioService.setSilent(car, true);
        assertTrue(rows().get(1).endsWith("[aus]"));
        assertEquals(before, rows().size());
        assertTrue(rows().get(2).startsWith("Hören | Aus") && rows().get(2).endsWith("[aus]"));
        RadioService.setSilent(car, false);
        assertFalse(CarText.state(car).isEmpty());
    }

    @Test public void talkKeyIsTappedInTheCar() {
        Radio r = new Radio(car, 1, 42);
        RadioService.radio = r;
        int before = rows().size();
        r.latch(true);
        assertFalse(r.talking()); // bei Spracherkennung ohne Wirkung
        RadioService.setPtt(car, true);
        r.setMuted(true); // zaehlt mit Sprechtaste nicht
        assertEquals("Senden | Sprechtaste – einschalten zum Sprechen [aus]", rows().get(1));
        r.latch(true);
        assertTrue(rows().get(1).endsWith("[an]"));
        assertEquals(before, rows().size());
        RadioService.setPtt(car, false);
        assertFalse(r.talking());
        assertTrue(r.isMuted());
    }

    @Test public void onlyListeningUntilTheAppWasOpen() {
        Radio r = new Radio(car, 1, 42);
        RadioService.radio = r;
        r.setMicLocked(true);
        assertTrue(rows().get(1).startsWith("Senden | Nur Hören") && rows().get(1).endsWith("[aus]"));
        r.setMicLocked(false);
        assertTrue(rows().get(1).endsWith("[an]"));
    }

    @Test public void channelListFitsAndMarksCurrent() {
        RadioService.setChannel(car, 8);
        ListTemplate t = (ListTemplate) new CarChannels(car).onGetTemplate();
        List<String> titles = new ArrayList<>();
        for (Object o : t.getSingleList().getItems()) titles.add(String.valueOf(((Row) o).getTitle()));
        assertTrue(titles.toString(), titles.contains("Kanal 8 ✓"));
        assertTrue(titles.size() <= 8);
    }
}
