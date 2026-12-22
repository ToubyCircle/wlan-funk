package de.wlanfunk;

import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.car.app.CarContext;
import androidx.car.app.CarToast;
import androidx.car.app.Screen;
import androidx.car.app.model.Action;
import androidx.car.app.model.ActionStrip;
import androidx.car.app.model.ItemList;
import androidx.car.app.model.ListTemplate;
import androidx.car.app.model.Row;
import androidx.car.app.model.SectionedItemList;
import androidx.car.app.model.Template;
import androidx.car.app.model.Toggle;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;

import java.util.List;

/**
 * Hauptansicht im Auto: Senden ein/aus, Kanal und die neuesten Nachrichten.
 * Die Zahl der Zeilen bleibt immer gleich, sonst zaehlt Android Auto jede Aktualisierung als neuen Schritt.
 */
final class CarScreen extends Screen {
    static final int MESSAGES = 3;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private String shown = "";

    private final Runnable watch = new Runnable() {
        @Override public void run() {
            String now = CarText.state(getCarContext());
            if (!now.equals(shown)) invalidate(); // Android Auto bremst zu haeufige Aktualisierungen selbst
            handler.postDelayed(this, 1000);
        }
    };

    CarScreen(CarContext c) {
        super(c);
        getLifecycle().addObserver(new DefaultLifecycleObserver() {
            @Override public void onStart(@NonNull LifecycleOwner owner) { handler.post(watch); }
            @Override public void onStop(@NonNull LifecycleOwner owner) { handler.removeCallbacks(watch); }
        });
    }

    @NonNull @Override public Template onGetTemplate() {
        CarContext c = getCarContext();
        shown = CarText.state(c);
        Radio r = RadioService.radio;
        int channel = RadioService.channel(c);

        ItemList.Builder radio = new ItemList.Builder();
        if (r == null) {
            radio.addItem(new Row.Builder().setTitle("Funk ist aus").addText("Antippen zum Einschalten")
                    .setOnClickListener(this::switchOn).build());
        } else {
            radio.addItem(new Row.Builder().setTitle("Senden").addText(CarText.sending(r))
                    .setToggle(new Toggle.Builder(on -> {
                        Radio now = RadioService.radio;
                        if (now != null) {
                            if (on) now.claim();
                            if (now.isPtt()) now.latch(on);
                            else now.setMuted(!on);
                        }
                        invalidate();
                    }).setChecked(!r.isMicLocked() && !r.resting() && (r.isPtt() ? r.talking() : !r.isMuted())).build()).build());
            radio.addItem(new Row.Builder().setTitle("Hören")
                    .addText(r.isSilent() ? "Aus – angezeigt wird trotzdem, wer sendet" : "An")
                    .setToggle(new Toggle.Builder(on -> {
                        RadioService.setSilent(c, !on);
                        invalidate();
                    }).setChecked(!r.isSilent()).build()).build());
        }
        Row.Builder ch = new Row.Builder().setTitle("Kanal " + channel).setBrowsable(true)
                .setOnClickListener(() -> getScreenManager().push(new CarChannels(c)));
        String who = r == null ? "" : CarText.contacts(r);
        if (!who.isEmpty()) ch.addText(who);
        radio.addItem(ch.build());

        ItemList.Builder chat = new ItemList.Builder();
        List<Chat.Message> all = r == null ? java.util.Collections.emptyList() : r.mesh.chat.messages(channel);
        for (int i = 0; i < MESSAGES; i++) {
            int at = all.size() - 1 - i; // neueste zuerst
            if (at >= 0) {
                Chat.Message m = all.get(at);
                chat.addItem(new Row.Builder().setTitle(r.mesh.own(m) ? "Ich" : m.name).addText(m.text).build());
            } else {
                chat.addItem(new Row.Builder().setTitle(i == 0 ? "Noch keine Nachrichten" : "–").build());
            }
        }
        boolean ptt = RadioService.ptt(c);
        return new ListTemplate.Builder().setTitle("WLAN-Funk").setHeaderAction(Action.APP_ICON)
                .setActionStrip(new ActionStrip.Builder().addAction(new Action.Builder()
                        .setTitle(ptt ? "Sprechtaste" : "Automatisch").setOnClickListener(() -> {
                            RadioService.setPtt(c, !ptt);
                            invalidate();
                        }).build()).build())
                .addSectionedList(SectionedItemList.create(radio.build(), "Funk"))
                .addSectionedList(SectionedItemList.create(chat.build(), "Nachrichten"))
                .build();
    }

    private void switchOn() {
        CarContext c = getCarContext();
        if (Permissions.missing(c, Permissions.microphone()).length > 0) {
            CarToast.makeText(c, "Bitte zuerst am Handy einschalten, wenn du stehst", CarToast.LENGTH_LONG).show();
            return;
        }
        try {
            RadioService.start(c);
        } catch (RuntimeException e) { // Android kann den Start aus dem Hintergrund verbieten
            CarToast.makeText(c, "Bitte am Handy einschalten, wenn du stehst", CarToast.LENGTH_LONG).show();
        }
        handler.postDelayed(this::invalidate, 1000);
    }
}
