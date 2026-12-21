# WLAN-Funk

Walkie-Talkie für Android: Zwei oder mehr Geräte im selben WLAN sprechen per Tastendruck miteinander.
Es braucht keinen Server und kein Internet. Ohne Router genügt der Hotspot eines der Handys.

1. App auf beiden Geräten öffnen und das Mikrofon erlauben.
2. Denselben Kanal (1–16) wählen und warten, bis „Verbunden mit …“ erscheint.
3. Taste halten, sprechen, loslassen.

Jeder Push auf `main` baut eine neue APK; sie liegt unter **Releases**.

- Die App funkt nur, solange sie geöffnet ist.
- Die Sprache wird unverschlüsselt übertragen. Wer im selben WLAN ist, kann mithören.
- Gäste-WLANs mit Client-Isolation blockieren die Verbindung.

Technik: UDP-Port 47474, 16 kHz Mono-PCM in 20-ms-Paketen. `app/debug.keystore` ist ein reiner Test-Schlüssel.
