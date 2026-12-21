package de.wlanfunk;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

import java.net.Inet4Address;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class MainActivity extends Activity {
    private static final int TEXT = 0xFFF1F3F5, MUTED = 0xFFA4ADB6, AMBER = 0xFFF2A33A, DARK = 0xFF14181C, PANEL = 0xFF29313A;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView status, address, members;
    private ImageView qr;
    private Button join, toggle;
    private String shown = "";

    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            update();
            handler.postDelayed(this, 1000);
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        buildUi();
        if (state == null && ServerService.server == null) ServerService.start(this);
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
    }

    @Override protected void onStart() {
        super.onStart();
        handler.post(refresh);
    }

    @Override protected void onStop() {
        handler.removeCallbacks(refresh);
        super.onStop();
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private TextView text(LinearLayout parent, int size, int color, int top) {
        TextView t = new TextView(this);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(top), 0, 0);
        parent.addView(t);
        return t;
    }

    private Button button(LinearLayout parent, int background, int color, int top) {
        Button b = new Button(this);
        b.setAllCaps(false);
        b.setTextSize(18);
        b.setTextColor(color);
        GradientDrawable d = new GradientDrawable();
        d.setColor(background);
        d.setCornerRadius(dp(12));
        b.setBackground(d);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(60));
        lp.topMargin = dp(top);
        parent.addView(b, lp);
        return b;
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setPadding(dp(24), dp(24), dp(24), dp(32));

        status = text(root, 18, MUTED, 0);
        qr = new ImageView(this);
        qr.setVisibility(View.GONE);
        qr.setContentDescription("QR-Code mit der Adresse");
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(240), dp(240));
        lp.topMargin = dp(20);
        root.addView(qr, lp);
        address = text(root, 22, TEXT, 16);
        address.setTypeface(Typeface.DEFAULT_BOLD);
        address.setTextIsSelectable(true);
        members = text(root, 16, MUTED, 16);

        join = button(root, AMBER, DARK, 28);
        join.setText("Auf diesem Handy mitsprechen");
        join.setOnClickListener(v -> {
            try {
                // localhost gilt im Browser als sicher, daher hier ohne Zertifikatswarnung
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("http://localhost:" + WebServer.HTTP + "/")));
            } catch (ActivityNotFoundException e) {
                Toast.makeText(this, "Kein Browser gefunden", Toast.LENGTH_LONG).show();
            }
        });
        toggle = button(root, PANEL, TEXT, 12);
        toggle.setOnClickListener(v -> {
            if (ServerService.server == null) ServerService.start(this);
            else ServerService.stop(this);
            handler.postDelayed(this::update, 300);
        });

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.addView(root);
        setContentView(scroll);
    }

    private void update() {
        WebServer s = ServerService.server;
        boolean on = s != null;
        toggle.setText(on ? "Server stoppen" : "Server starten");
        join.setVisibility(on ? View.VISIBLE : View.GONE);
        List<String> ips = on ? addresses() : Collections.emptyList();
        String url = ips.isEmpty() ? "" : "http://" + ips.get(0) + ":" + WebServer.HTTP;
        if (!on) status.setText(ServerService.error != null ? ServerService.error : "Server ist aus");
        else if (ips.isEmpty()) status.setText("Kein WLAN gefunden.\nVerbinde dich mit einem WLAN oder schalte den Hotspot ein.");
        else status.setText("Mit den anderen Geräten scannen\noder im Browser eingeben:");
        if (!url.equals(shown)) {
            shown = url;
            qr.setImageBitmap(url.isEmpty() ? null : code(url));
            qr.setVisibility(url.isEmpty() ? View.GONE : View.VISIBLE);
        }
        StringBuilder a = new StringBuilder(url);
        for (int i = 1; i < ips.size(); i++) a.append("\nhttp://").append(ips.get(i)).append(':').append(WebServer.HTTP);
        if (!a.toString().contentEquals(address.getText())) address.setText(a);
        List<String> who = on ? s.rooms.describeAll() : Collections.emptyList();
        members.setText(!on ? "" : who.isEmpty() ? "Noch niemand verbunden" : "Verbunden:\n" + String.join("\n", who));
    }

    /** IPv4-Adressen von WLAN und Hotspot, WLAN zuerst. */
    private static List<String> addresses() {
        List<String> out = new ArrayList<>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                String n = ni.getName();
                if (!ni.isUp() || ni.isLoopback() || n.contains("rmnet") || n.startsWith("tun")) continue;
                for (InterfaceAddress a : ni.getInterfaceAddresses())
                    if (a.getAddress() instanceof Inet4Address && a.getAddress().isSiteLocalAddress() && a.getBroadcast() != null)
                        out.add(n.startsWith("wlan") ? 0 : out.size(), a.getAddress().getHostAddress());
            }
        } catch (SocketException | RuntimeException ignored) {
            // Netz wechselt gerade; wird sekuendlich erneut geprueft
        }
        return out;
    }

    private static Bitmap code(String url) {
        try {
            int n = 600;
            BitMatrix m = new QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, n, n);
            int[] px = new int[n * n];
            for (int y = 0; y < n; y++) for (int x = 0; x < n; x++) px[y * n + x] = m.get(x, y) ? 0xFF000000 : 0xFFFFFFFF;
            return Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888);
        } catch (WriterException e) {
            return null;
        }
    }
}
