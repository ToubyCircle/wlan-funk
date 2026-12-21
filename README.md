# WLAN-Funk

Freihändiges Walkie-Talkie im WLAN. Ein Android-Handy stellt mit dieser App den Server bereit, alle anderen Geräte machen im Browser mit und installieren nichts.

1. App öffnen. Der Server startet automatisch und zeigt Adresse und QR-Code.
2. Auf den anderen Geräten den Code scannen und den Hinweisen folgen (Zertifikatswarnung bestätigen, Mikrofon erlauben).
3. Kanal wählen und „Mitsprechen“ antippen. Danach ist das Mikrofon dauerhaft an und lässt sich stummschalten.
4. Auf dem Server-Handy selbst: „Auf diesem Handy mitsprechen“.

Jeder Push auf `main` baut und testet eine neue APK; sie liegt unter **Releases**.

- Bis zu 12 Geräte, kein Internet nötig. Ohne Router genügt der Hotspot eines Handys.
- Die Seite muss auf den Geräten offen bleiben.
- Wer im selben WLAN ist und die Adresse kennt, kann beitreten; er erscheint dann in der Liste.
- WLANs mit Client-Isolation (oft Gäste-WLANs) blockieren die Verbindung.

Technik: Webserver auf Port 8080 (Startseite) und 8443 (HTTPS mit selbst signiertem Zertifikat). Der Ton läuft per WebRTC verschlüsselt direkt zwischen den Browsern. `app/debug.keystore` ist ein reiner Test-Schlüssel.
