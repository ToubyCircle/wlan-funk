package de.wlanfunk;

import androidx.annotation.NonNull;
import androidx.car.app.CarContext;
import androidx.car.app.Screen;
import androidx.car.app.constraints.ConstraintManager;
import androidx.car.app.model.Action;
import androidx.car.app.model.ItemList;
import androidx.car.app.model.ListTemplate;
import androidx.car.app.model.Row;
import androidx.car.app.model.Template;
import androidx.car.app.versioning.CarAppApiLevels;

/** Kanalwahl im Auto. Zeigt das Auto weniger als 8 Zeilen, dann die Kanaele um den gewaehlten herum. */
final class CarChannels extends Screen {
    CarChannels(CarContext c) { super(c); }

    private int limit() {
        CarContext c = getCarContext();
        try {
            if (c.getCarAppApiLevel() < CarAppApiLevels.LEVEL_2) return 6;
            return c.getCarService(ConstraintManager.class).getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST);
        } catch (IllegalStateException e) {
            return 6; // Verbindung zum Auto noch nicht vollstaendig; 6 Zeilen zeigt jedes Auto
        }
    }

    @NonNull @Override public Template onGetTemplate() {
        CarContext c = getCarContext();
        Radio r = RadioService.radio;
        int current = RadioService.channel(c), shown = Math.max(1, Math.min(Chat.CHANNELS, limit()));
        int first = Math.max(1, Math.min(current - shown / 2, Chat.CHANNELS - shown + 1));
        ItemList.Builder list = new ItemList.Builder();
        for (int channel = first; channel < first + shown; channel++) {
            int pick = channel;
            Row.Builder row = new Row.Builder().setTitle("Kanal " + channel + (channel == current ? " ✓" : ""))
                    .setOnClickListener(() -> {
                        RadioService.setChannel(c, pick);
                        getScreenManager().pop();
                    });
            String status = r == null ? "" : CarText.channel(r, channel);
            if (!status.isEmpty()) row.addText(status);
            list.addItem(row.build());
        }
        return new ListTemplate.Builder().setTitle("Kanal wählen").setHeaderAction(Action.BACK).setSingleList(list.build()).build();
    }
}
