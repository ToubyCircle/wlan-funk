package de.wlanfunk;

import java.io.ByteArrayOutputStream;

/** Weg ueber Bluetooth: sammelt mehrere Pakete und verschickt sie gemeinsam, damit die Verbindung nachkommt. */
abstract class BundledLink implements Mesh.Link {
    static final long BUNDLE_MS = 60;
    private final Mesh mesh;
    private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();

    BundledLink(Mesh mesh) { this.mesh = mesh; }

    @Override public int rank() { return Mesh.BLUETOOTH; }

    @Override public synchronized void send(byte[] data) {
        if (buffer.size() > 8000) return; // Verbindung kommt nicht nach: lieber Luecken als wachsende Verzoegerung
        buffer.write(data.length >> 8);
        buffer.write(data.length);
        buffer.write(data, 0, data.length);
    }

    /** Alles Gesammelte, oder null. */
    synchronized byte[] take() {
        if (buffer.size() == 0) return null;
        byte[] b = buffer.toByteArray();
        buffer.reset();
        return b;
    }

    void receive(byte[] b) {
        for (int i = 0; i + 2 <= b.length; ) {
            int n = (b[i] & 0xFF) << 8 | b[i + 1] & 0xFF;
            if (i + 2 + n > b.length) return;
            mesh.receive(b, i + 2, n, this);
            i += 2 + n;
        }
    }
}
