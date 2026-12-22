package de.wlanfunk;

import android.annotation.SuppressLint;
import android.content.Context;
import android.os.Build;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.DateFormat;
import java.util.Date;
import java.util.List;

/** Gruppenchat des gewaehlten Kanals mit Eingabezeile. */
@SuppressLint("ViewConstructor")
final class ChatView extends LinearLayout {
    private final ScrollView scroll;
    private final LinearLayout list;
    private final EditText input;
    private Radio shown;
    private int shownChannel, shownVersion;

    ChatView(Context c) {
        super(c);
        setOrientation(VERTICAL);
        list = new LinearLayout(c);
        list.setOrientation(VERTICAL);
        list.setGravity(Gravity.BOTTOM);
        scroll = new ScrollView(c);
        scroll.setFillViewport(true);
        scroll.addView(list);
        addView(scroll, new LayoutParams(-1, 0, 1));

        input = new EditText(c);
        input.setId(R.id.message);
        input.setTextSize(16);
        input.setTextColor(Ui.TEXT);
        input.setHintTextColor(Ui.MUTED);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES | InputType.TYPE_TEXT_FLAG_AUTO_CORRECT);
        input.setImeOptions(EditorInfo.IME_ACTION_SEND | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        // Lange Nachrichten umbrechen, die Eingabetaste sendet trotzdem
        input.setSingleLine(false);
        input.setHorizontallyScrolling(false);
        input.setMaxLines(4);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(Chat.MAX_TEXT)});
        input.setPadding(Ui.dp(c, 14), Ui.dp(c, 8), Ui.dp(c, 14), Ui.dp(c, 8));
        input.setMinHeight(Ui.dp(c, 48));
        Ui.paint(input, Ui.PANEL, Ui.PANEL);
        input.setOnEditorActionListener((v, action, event) -> {
            if (action == EditorInfo.IME_ACTION_SEND) send();
            return action == EditorInfo.IME_ACTION_SEND;
        });
        Button send = Ui.button(c, "Senden", 16);
        send.setOnClickListener(v -> send());

        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.BOTTOM);
        row.setBaselineAligned(false);
        row.addView(input, new LayoutParams(0, -2, 1));
        LayoutParams lp = new LayoutParams(-2, Ui.dp(c, 48));
        lp.leftMargin = Ui.dp(c, 8);
        row.addView(send, lp);
        LayoutParams rp = new LayoutParams(-1, -2);
        rp.topMargin = Ui.dp(c, 8);
        addView(row, rp);
    }

    private void send() {
        String text = input.getText().toString().trim();
        if (text.isEmpty() || RadioService.radio == null) return;
        RadioService.radio.write(shownChannel, text, null);
        input.setText("");
    }

    boolean keyboardOpen() {
        if (Build.VERSION.SDK_INT < 30) return input.hasFocus();
        WindowInsets w = getRootWindowInsets();
        return w != null && w.isVisible(WindowInsets.Type.ime());
    }

    void update(Radio r, int channel) {
        Chat chat = r.mesh.chat;
        int version = chat.version();
        if (r == shown && channel == shownChannel && version == shownVersion) return;
        // Wer weiter oben liest, wird durch neue Nachrichten nicht weggescrollt
        boolean toEnd = r != shown || channel != shownChannel || !scroll.canScrollVertically(1);
        shown = r;
        shownChannel = channel;
        shownVersion = version;
        List<Chat.Message> all = chat.messages(channel);
        chat.markRead(channel);
        ChatNotices.cancel(getContext(), channel);
        input.setHint("Nachricht an Kanal " + channel);
        list.removeAllViews();
        if (all.isEmpty()) {
            TextView empty = Ui.text(getContext(), 15, Ui.MUTED);
            empty.setGravity(Gravity.CENTER);
            empty.setText("Noch keine Nachrichten auf Kanal " + channel);
            list.addView(empty, new LayoutParams(-1, -1));
        }
        for (Chat.Message m : all) {
            boolean own = r.mesh.own(m);
            toEnd |= own && m == all.get(all.size() - 1);
            list.addView(bubble(m, own));
        }
        if (toEnd) scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }

    private View bubble(Chat.Message m, boolean own) {
        Context c = getContext();
        LinearLayout b = new LinearLayout(c);
        b.setOrientation(VERTICAL);
        b.setPadding(Ui.dp(c, 12), Ui.dp(c, 8), Ui.dp(c, 12), Ui.dp(c, 8));
        Ui.paint(b, own ? 0xFF3A3324 : Ui.PANEL, own ? 0xFF3A3324 : Ui.PANEL);
        Date d = new Date(m.time);
        boolean today = DateFormat.getDateInstance().format(d).equals(DateFormat.getDateInstance().format(new Date()));
        String time = (today ? DateFormat.getTimeInstance(DateFormat.SHORT)
                : DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)).format(d);
        TextView head = Ui.text(c, 12, Ui.MUTED);
        head.setText(own ? time : m.name + " · " + time);
        TextView text = Ui.text(c, 16, Ui.TEXT);
        text.setText(m.text);
        text.setMaxWidth(Ui.dp(c, 480)); // auf Tablets sonst schwer lesbar lang
        text.setTextIsSelectable(true);
        b.addView(head);
        b.addView(text);
        LayoutParams lp = new LayoutParams(-2, -2);
        lp.gravity = own ? Gravity.END : Gravity.START;
        lp.topMargin = Ui.dp(c, 6);
        lp.setMarginStart(own ? Ui.dp(c, 48) : 0);
        lp.setMarginEnd(own ? 0 : Ui.dp(c, 48));
        b.setLayoutParams(lp);
        return b;
    }
}
