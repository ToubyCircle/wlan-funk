# WLAN-Funk

Freihändiges Walkie-Talkie für Android. Kein Server im Internet, kein Konto.

## Funk (App zu App, als Mesh)

1. App auf allen Handys öffnen und „Funk einschalten“ antippen.
2. Berechtigungen erlauben. Bluetooth, WLAN und Standort einschalten.
3. Handys auf demselben Kanal finden sich von selbst. Das Mikrofon bleibt an, auch bei ausgeschaltetem Display.

Die App nutzt alle Wege gleichzeitig und nimmt je Gerät den besten:

- **WLAN oder Hotspot**
- **Wi-Fi Direct** (ab Android 10): Jedes Handy sucht abwechselnd eine Gruppe und öffnet selbst eine, bis sich zwei treffen (`Direct.java`).
- **Bluetooth** über Google Nearby (`NearbyLinks.java`)

**Relais:** Jedes Handy leitet Sprache an Geräte weiter, die der Absender nicht selbst erreicht, auch wenn es auf einem anderen Kanal steht. Bis zu 5 Relais hintereinander.

Findet sich nichts, zeigt „Diagnose“ den Zustand aller Wege.

Der Ton ist im WLAN nicht zusätzlich verschlüsselt, und jedes Relais kann mithören.

## Browser-Server

Für Geräte ohne App: Das Handy stellt eine Webseite bereit, über die Browser miteinander sprechen (WebRTC, verschlüsselt). Zertifikatswarnung bestätigen und Mikrofon erlauben. Browser und der Reiter „Funk“ hören sich gegenseitig nicht.

## Technik

- Funk: UDP-Port 47474 und Google Nearby (P2P_CLUSTER), 16 kHz ADPCM in 20-ms-Paketen, Fluten mit Duplikaterkennung (`Mesh.java`)
- Server: Port 8080 (Hinweisseite) und 8443 (HTTPS mit selbst signiertem Zertifikat)
- WLANs mit Client-Isolation (oft Gäste-WLANs) blockieren beide Wege.
- Jeder Push auf `main` prüft den Code, baut die APK und testet sie in Emulatoren (`ci/`), auch mit zwei Geräten gegeneinander. Nur wenn alles besteht, erscheint sie unter **Releases**.
- Die Hauptversion steht in `gradle.properties` (`app.major`).
- `app/debug.keystore` ist ein reiner Test-Schlüssel.
