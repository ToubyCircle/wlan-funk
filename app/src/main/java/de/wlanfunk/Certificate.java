package de.wlanfunk;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

/** Selbst signiertes Zertifikat: Browser geben das Mikrofon nur ueber HTTPS frei. */
final class Certificate {
    private static final char[] PASSWORD = "wlanfunk".toCharArray(); // Datei liegt im privaten App-Speicher
    private static final long DAY = 86_400_000L;

    private Certificate() {}

    static SSLContext context(File file) throws GeneralSecurityException, IOException {
        KeyStore ks = load(file);
        if (ks == null) ks = create(file);
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, PASSWORD);
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), null, null);
        return ctx;
    }

    private static KeyStore load(File file) {
        if (!file.exists()) return null;
        try (InputStream in = new FileInputStream(file)) {
            KeyStore ks = KeyStore.getInstance("PKCS12");
            ks.load(in, PASSWORD);
            ((X509Certificate) ks.getCertificate("server")).checkValidity(new Date(System.currentTimeMillis() + DAY));
            return ks;
        } catch (GeneralSecurityException | IOException | RuntimeException e) {
            return null; // beschaedigt oder abgelaufen: neu erzeugen
        }
    }

    private static KeyStore create(File file) throws GeneralSecurityException, IOException {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("EC");
        gen.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair keys = gen.generateKeyPair();
        KeyStore ks = KeyStore.getInstance("PKCS12");
        ks.load(null, PASSWORD);
        ks.setKeyEntry("server", keys.getPrivate(), PASSWORD, new java.security.cert.Certificate[]{sign(keys)});
        try (OutputStream out = new FileOutputStream(file)) {
            ks.store(out, PASSWORD);
        }
        return ks;
    }

    private static X509Certificate sign(KeyPair keys) throws GeneralSecurityException {
        long now = System.currentTimeMillis();
        byte[] algorithm = der(0x30, der(0x06, bytes(0x2A, 0x86, 0x48, 0xCE, 0x3D, 0x04, 0x03, 0x02))); // ecdsa-with-SHA256
        byte[] name = der(0x30, der(0x31, der(0x30, der(0x06, bytes(0x55, 0x04, 0x03)), der(0x0C, ascii("WLAN-Funk")))));
        byte[] san = der(0x30, der(0x06, bytes(0x55, 0x1D, 0x11)),
                der(0x04, der(0x30, der(0x82, ascii("wlan-funk.local")))));
        byte[] tbs = der(0x30,
                der(0xA0, der(0x02, bytes(2))),
                der(0x02, new BigInteger(120, new SecureRandom()).add(BigInteger.ONE).toByteArray()),
                algorithm, name,
                der(0x30, der(0x17, time(now - DAY)), der(0x17, time(now + 800 * DAY))),
                name, keys.getPublic().getEncoded(),
                der(0xA3, der(0x30, san)));
        Signature s = Signature.getInstance("SHA256withECDSA");
        s.initSign(keys.getPrivate());
        s.update(tbs);
        byte[] cert = der(0x30, tbs, algorithm, der(0x03, bytes(0), s.sign()));
        return (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(cert));
    }

    private static byte[] time(long t) {
        SimpleDateFormat f = new SimpleDateFormat("yyMMddHHmmss'Z'", Locale.ROOT);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return ascii(f.format(new Date(t)));
    }

    private static byte[] ascii(String s) { return s.getBytes(StandardCharsets.US_ASCII); }

    private static byte[] bytes(int... v) {
        byte[] b = new byte[v.length];
        for (int i = 0; i < v.length; i++) b[i] = (byte) v[i];
        return b;
    }

    private static byte[] der(int tag, byte[]... parts) {
        ByteArrayOutputStream body = new ByteArrayOutputStream(), out = new ByteArrayOutputStream();
        for (byte[] p : parts) body.write(p, 0, p.length);
        int n = body.size();
        out.write(tag);
        if (n >= 256) {
            out.write(0x82);
            out.write(n >> 8);
        } else if (n >= 128) {
            out.write(0x81);
        }
        out.write(n);
        out.write(body.toByteArray(), 0, n);
        return out.toByteArray();
    }
}
