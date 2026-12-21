# WLAN-Funk

Freihändiges Walkie-Talkie für Android. Kein Server im Internet, kein Konto.

## Funk (App zu App, als Mesh)

1. App auf allen Handys öffnen und „Funk einschalten“ antippen.
2. Handys auf demselben Kanal verbinden sich automatisch, im selben WLAN oder Hotspot und ohne WLAN per Bluetooth (Google Nearby).
3. Das Mikrofon bleibt an und lässt sich stummschalten. Der Funk läuft auch bei ausgeschaltetem Display weiter.

**Relais:** Jedes Handy leitet Sprache an Geräte weiter, die der Absender nicht selbst erreicht, auch wenn es auf einem anderen Kanal steht. Bis zu 5 Relais hintereinander.

**Wi-Fi Direct (ab Android 10):** Mehr Reichweite ohne Router. Ein Handy öffnet die Verbindung, die anderen treten bei.

Der Ton ist im lokalen Netz nicht zusätzlich verschlüsselt, und jedes Relais kann mithören.

## Browser-Server

Für Geräte ohne App: Das Handy stellt eine Webseite bereit, über die Browser miteinander sprechen (WebRTC, verschlüsselt). Zertifikatswarnung bestätigen und Mikrofon erlauben. Browser und der Reiter „Funk“ hören sich gegenseitig nicht.

## Technik

- Funk: UDP-Port 47474 und Google Nearby (P2P_CLUSTER), 16 kHz ADPCM in 20-ms-Paketen, Fluten mit Duplikaterkennung (`Mesh.java`)
- Server: Port 8080 (Hinweisseite) und 8443 (HTTPS mit selbst signiertem Zertifikat)
- WLANs mit Client-Isolation (oft Gäste-WLANs) blockieren beide Wege.
- Jeder Push auf `main` baut die APK, testet sie im Emulator (`.github/smoke.py`) und legt sie unter **Releases** ab.
- `app/debug.keystore` ist ein reiner Test-Schlüssel.
