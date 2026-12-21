package de.wlanfunk;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.net.Uri;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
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

/** Reiter "Browser-Server": Webseite fuer Geraete ohne App. */
final class ServerPage {
    private final MainActivity activity;
    final LinearLayout view;
    private final TextView status, address, members;
    private final ImageView qr;
    private final Button join, toggle;
    private String shown = "";

    ServerPage(MainActivity a) {
        activity = a;
        view = Ui.page(a);
        status = Ui.text(view, 18, Ui.MUTED, 0);
        qr = new ImageView(activity);
        qr.setVisibility(View.GONE);
        qr.setContentDescription("QR-Code mit der Adresse");
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dp(activity, 240), Ui.dp(activity, 240));
        lp.topMargin = Ui.dp(activity, 20);
        view.addView(qr, lp);
        address = Ui.text(view, 22, Ui.TEXT, 16);
        address.setTypeface(Typeface.DEFAULT_BOLD);
        address.setTextIsSelectable(true);
        members = Ui.text(view, 16, Ui.MUTED, 16);

        join = Ui.wide(view, "Auf diesem Handy mitsprechen", 60, 28);
        Ui.paint(join, Ui.AMBER, Ui.DARK);
        join.setOnClickListener(v -> {
            try {
                // localhost gilt im Browser als sicher, daher hier ohne Zertifikatswarnung
                activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("http://localhost:" + WebServer.HTTP + "/")));
            } catch (ActivityNotFoundException e) {
                Toast.makeText(activity, "Kein Browser gefunden", Toast.LENGTH_LONG).show();
            }
        });
        toggle = Ui.wide(view, "", 60, 12);
        toggle.setOnClickListener(v -> {
            if (ServerService.server == null) activity.startServer();
            else ServerService.stop(activity);
            activity.updateSoon();
        });
    }

    void update() {
        WebServer s = ServerService.server;
        boolean on = s != null;
        Ui.set(toggle, on ? "Server stoppen" : "Server starten");
        join.setVisibility(on ? View.VISIBLE : View.GONE);
        List<String> ips = on ? addresses() : Collections.emptyList();
        String url = ips.isEmpty() ? "" : "http://" + ips.get(0) + ":" + WebServer.HTTP;
        if (!on) Ui.set(status, ServerService.error != null ? ServerService.error : "Für Geräte ohne diese App: Sie öffnen eine Webseite von deinem Handy und sprechen dort mit.\n\nBrowser und der Reiter „Funk“ hören sich gegenseitig nicht.");
        else if (ips.isEmpty()) Ui.set(status, "Kein WLAN gefunden.\nVerbinde dich mit einem WLAN oder schalte den Hotspot ein.");
        else Ui.set(status, "Mit den anderen Geräten scannen\noder im Browser eingeben:");
        if (!url.equals(shown)) {
            shown = url;
            qr.setImageBitmap(url.isEmpty() ? null : code(url));
            qr.setVisibility(url.isEmpty() ? View.GONE : View.VISIBLE);
        }
        StringBuilder a = new StringBuilder(url);
        for (int i = 1; i < ips.size(); i++) a.append("\nhttp://").append(ips.get(i)).append(':').append(WebServer.HTTP);
        Ui.set(address, a);
        List<String> who = on ? s.rooms.describeAll() : Collections.emptyList();
        Ui.set(members, !on ? "" : who.isEmpty() ? "Noch niemand verbunden" : "Verbunden:\n" + String.join("\n", who));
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
