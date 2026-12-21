# WLAN-Funk

Freihändiges Walkie-Talkie für Android. Kein Server im Internet, kein Konto.

## Funk (App zu App)

1. App auf allen Handys öffnen und „Funk einschalten“ antippen.
2. Handys im selben WLAN oder Hotspot und auf demselben Kanal verbinden sich automatisch.
3. Das Mikrofon bleibt an und lässt sich stummschalten. Der Funk läuft auch bei ausgeschaltetem Display weiter.

**Ohne WLAN (Wi-Fi Direct, ab Android 10):** „Ohne WLAN verbinden“ antippen. Ein Handy öffnet die Verbindung, die anderen treten bei.

Der Ton dieses Reiters ist innerhalb des lokalen Netzes nicht zusätzlich verschlüsselt. Wer im selben WLAN ist, kann mithören.

## Browser-Server

Für Geräte ohne App: Das Handy stellt eine Webseite bereit, über die Browser miteinander sprechen (WebRTC, verschlüsselt). Zertifikatswarnung bestätigen und Mikrofon erlauben. Browser und der Reiter „Funk“ hören sich gegenseitig nicht.

## Technik

- Funk: UDP-Port 47474, 16 kHz Mono-PCM in 20-ms-Paketen
- Server: Port 8080 (Hinweisseite) und 8443 (HTTPS mit selbst signiertem Zertifikat)
- WLANs mit Client-Isolation (oft Gäste-WLANs) blockieren beide Wege.
- Jeder Push auf `main` baut die APK, testet sie im Emulator (`.github/smoke.py`) und legt sie unter **Releases** ab.
- `app/debug.keystore` ist ein reiner Test-Schlüssel.
