package de.wlanfunk;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

public final class MainActivity extends Activity {
    private static final int CHANNELS = 16;
    private static final int TEXT = 0xFFF1F3F5, MUTED = 0xFFA4ADB6, AMBER = 0xFFF2A33A,
            RED = 0xFFE5484D, GREEN = 0xFF46B37B, PANEL = 0xFF29313A;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final GradientDrawable buttonShape = new GradientDrawable();
    private SharedPreferences prefs;
    private Radio radio;
    private TextView channelView, peersView, statusView, talkView;
    private int channel;
    private boolean pressed;

    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            update();
            handler.postDelayed(this, 150);
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getPreferences(MODE_PRIVATE);
        channel = prefs.getInt("channel", 1);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        buildUi();
        if (!micAllowed()) askForMic();
    }

    @Override protected void onStart() {
        super.onStart();
        radio = new Radio(this, channel);
        radio.start();
        handler.post(refresh);
    }

    @Override protected void onStop() {
        handler.removeCallbacks(refresh);
        pressed = false;
        radio.stop();
        radio = null;
        super.onStop();
    }

    private boolean micAllowed() {
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    private void askForMic() {
        requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 1);
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private TextView text(int size, int color) {
        TextView t = new TextView(this);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        return t;
    }

    private Button step(String label, String description, int delta) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(28);
        b.setTextColor(TEXT);
        b.setContentDescription(description);
        GradientDrawable d = new GradientDrawable();
        d.setColor(PANEL);
        d.setCornerRadius(dp(12));
        b.setBackground(d);
        b.setOnClickListener(v -> {
            channel = Math.floorMod(channel - 1 + delta, CHANNELS) + 1;
            prefs.edit().putInt("channel", channel).apply();
            if (radio != null) radio.setChannel(channel);
            update();
        });
        return b;
    }

    @SuppressLint("ClickableViewAccessibility")
    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setPadding(dp(24), dp(32), dp(24), dp(40));

        TextView label = text(16, MUTED);
        label.setText("Kanal");
        root.addView(label);

        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER);
        channelView = text(72, TEXT);
        channelView.setTypeface(Typeface.DEFAULT_BOLD);
        row.addView(step("−", "Kanal runter", -1), new LinearLayout.LayoutParams(dp(64), dp(64)));
        row.addView(channelView, new LinearLayout.LayoutParams(dp(140), -2));
        row.addView(step("+", "Kanal hoch", 1), new LinearLayout.LayoutParams(dp(64), dp(64)));
        root.addView(row);

        peersView = text(16, MUTED);
        peersView.setPadding(0, dp(16), 0, 0);
        root.addView(peersView);

        root.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1));

        statusView = text(20, TEXT);
        statusView.setPadding(0, 0, 0, dp(20));
        root.addView(statusView);

        talkView = text(22, 0xFF14181C);
        talkView.setTypeface(Typeface.DEFAULT_BOLD);
        buttonShape.setShape(GradientDrawable.OVAL);
        talkView.setBackground(buttonShape);
        talkView.setOnTouchListener((v, e) -> {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) press();
            else if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) release();
            return true;
        });
        root.addView(talkView, new LinearLayout.LayoutParams(dp(220), dp(220)));
        setContentView(root);
    }

    private void press() {
        if (!micAllowed()) {
            if (prefs.getBoolean("asked", false) && !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO))
                Toast.makeText(this, "Bitte das Mikrofon in den App-Einstellungen erlauben", Toast.LENGTH_LONG).show();
            askForMic();
            return;
        }
        if (radio == null || radio.speakerName() != null) return; // Kanal belegt
        pressed = true;
        talkView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        radio.startTalking();
        update();
    }

    private void release() {
        pressed = false;
        if (radio != null) radio.stopTalking();
        update();
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        prefs.edit().putBoolean("asked", true).apply();
    }

    private void update() {
        if (radio == null) return;
        channelView.setText(String.valueOf(channel));
        List<String> names = radio.peerNames();
        String speaker = radio.speakerName();
        peersView.setText(names.isEmpty()
                ? "Suche Geräte …\nBeide müssen im selben WLAN und auf demselben Kanal sein."
                : "Verbunden mit " + String.join(", ", names));
        int color;
        if (radio.micFailed()) {
            statusView.setText("Mikrofon nicht verfügbar");
            color = AMBER;
        } else if (pressed) {
            statusView.setText(names.isEmpty() ? "Niemand auf diesem Kanal" : "Du sprichst");
            color = RED;
        } else if (speaker != null) {
            statusView.setText(speaker + " spricht");
            color = GREEN;
        } else {
            statusView.setText(names.isEmpty() ? "" : "Bereit");
            color = AMBER;
        }
        talkView.setText(pressed ? "Loslassen\nzum Beenden" : speaker != null ? "Kanal\nbelegt" : "Halten\nzum Sprechen");
        buttonShape.setColor(color);
    }
}
