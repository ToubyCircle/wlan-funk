# WLAN-Funk

Freihändiges Walkie-Talkie mit Chat für Android. Kein Server im Internet, kein Konto.

## Funk

1. App auf allen Handys öffnen und „Funk einschalten“ antippen.
2. Berechtigungen erlauben. Bluetooth, WLAN und Standort einschalten.
3. Handys auf demselben Kanal finden sich von selbst. Gesendet wird automatisch, sobald du sprichst (Empfindlichkeit im Menü ⋮). Die App achtet dabei nicht nur auf Lautstärke, sondern ob es nach Stimme klingt; Wind, Klappern oder Motor lösen kaum noch aus, Musik und andere Stimmen in der Nähe schon. Das läuft auch bei ausgeschaltetem Display.

Mit 🔊/🔇 schaltest du den Lautsprecher stumm; wer gerade sendet, zeigen Kacheln und Namen trotzdem grün an. Während eines Telefonats bleibt der Funk stumm. Musik läuft nebenher weiter. Spricht jemand, wird sie kurz leiser, wie bei einer Navigationsansage.

**Reichweite:** WLAN muss eingeschaltet sein, ein Netz ist nicht nötig. Nur dann verbinden sich die Handys über Wi-Fi Direct (2,4 GHz), das deutlich weiter reicht als Bluetooth (etwa 10 m). Vorrang hat gemeinsames WLAN, dann Wi-Fi Direct, dann Bluetooth; der benutzte Weg steht hinter dem Namen. Bluetooth springt erst ein, wenn die beiden anderen ganz weg sind. Steht WLAN oder Wi-Fi Direct 20 Sekunden stabil, trennt die App Bluetooth, denn beide funken auf 2,4 GHz. Warum Wi-Fi Direct zuletzt endete, steht unter ⋮ → Diagnose. Als Weg zählt nur, was in beide Richtungen ankommt. Kommen weitere Handys dazu, treten sie der bestehenden Gruppe bei.

**Störer:** WLAN-Games benutzt ebenfalls Wi-Fi Direct, gleichzeitig geht nur eine der beiden Apps. Viele VPN-Apps und Werbeblocker sperren den Empfang aus dem WLAN und über Wi-Fi Direct. Auf beides weist die App hin.

**Display aus:** Der Funk läuft weiter und verbindet sich nach einem Abriss auch dann neu. Dafür meldet sich der Dienst bei Android mit Standort an, sonst verweigert Android die Suche. Den Standort selbst fragt die App nicht ab. Wird das WLAN schwach, baut die App Wi-Fi Direct schon vorher auf. Am Rand der Reichweite sendet sie Sprache doppelt und über alle Wege zugleich. Blockiert etwas Wi-Fi Direct, etwa ein Hotspot oder Quick Share, erscheint eine Meldung. Bis Version 11 war es oft die App selbst: Die Bluetooth-Suche von Google benutzte nebenbei Wi-Fi Aware. Seit Version 12 sucht sie nur noch über Bluetooth.

**Automatisch oder Sprechtaste (PTT):** Umschalten über den unteren Tasten, auf der Uhr mit „Senden: …“, im Auto mit der Taste rechts neben dem Ton. Mit Sprechtaste ist das Mikrofon ganz aus, solange sie nicht gehalten wird. Im Auto wird sie angetippt statt gehalten und endet spätestens nach einer Minute. Jedes Gerät merkt sich seine Einstellung.

**Gleichzeitig sprechen:** Geht wie am Telefon. Solange jemand zu hören ist, nutzt die App am Lautsprecher die Echounterdrückung des Handys; Reste erkennt sie selbst (`EchoGuard.java`).

Die App nutzt alle Wege gleichzeitig und nimmt je Gerät den besten:

- **WLAN oder Hotspot**
- **Wi-Fi Direct** (ab Android 10): Jedes Handy sucht abwechselnd eine Gruppe und öffnet selbst eine, bis sich zwei treffen (`Direct.java`).
- **Bluetooth** über Google Nearby (`NearbyLinks.java`)

**Relais:** Jedes Handy leitet Sprache an Geräte weiter, die der Absender nicht selbst erreicht, auch wenn es auf einem anderen Kanal steht. Bis zu 5 Relais hintereinander.

Alle verbundenen Teilnehmer aller Kanäle zeigt ein Tipp auf „… Handys verbunden“ (oder Menü ⋮ → Alle Teilnehmer). Findet sich nichts, zeigt „Diagnose“ im Menü ⋮ den Zustand aller Wege.

Der Ton ist im WLAN nicht zusätzlich verschlüsselt, und jedes Relais kann mithören.

## Chat

Jeder der 8 Kanäle ist zugleich ein Gruppenchat. Jedes eingeschaltete Handy speichert die Nachrichten aller Kanäle (je Kanal die letzten 100) und gibt sie an neu hinzukommende weiter. Sie bleiben erhalten, solange mindestens ein Handy eingeschaltet ist; danach sind sie weg.

Die Kacheln zeigen je Kanal: gelber Rand = gewählt, grün und „sendet“ = es wird gesprochen, Punkt = enthält Nachrichten, gelb = ungelesen.

**Android Auto:** Der Funk erscheint als Medien-App (`CarMedia.java`), weil Android Auto eigene Ansichten nur bei Apps aus dem Play Store zeigt. Play/Pause schaltet das Senden, daneben liegen Kanal zurück/weiter, Ton und Automatisch/Sprechtaste; Reiter zeigen Funk, Kanäle und Chat. Von selbst schaltet sich beim Verbinden nichts ein. Wird der Funk erst im Auto eingeschaltet, erlaubt Android meist nur das Hören, bis die App am Handy einmal offen war.

**Benachrichtigungen:** Neue Nachrichten melden sich, wenn die App nicht offen ist, und lassen sich direkt beantworten. Android Auto liest sie vor und nimmt gesprochene Antworten an. Weil die App nicht aus dem Play Store kommt, müssen für beides in den Entwicklereinstellungen von Android Auto unbekannte Quellen erlaubt sein.

Auf Tablets, aufgeklappten Foldables und im Querformat steht die Bedienung links und der Chat rechts.

## Neue Versionen

Hat ein anderes Handy eine neuere App, erscheint die Taste „Version … holen“. Beim ersten Mal fragt die App auch von selbst. Sie lädt direkt von diesem Handy über die bestehende Verbindung, auch über Bluetooth, ohne Internet, und Android fragt vor der Installation nach. Angenommen wird nur eine neuere App mit demselben Schlüssel (`Update.java`, `Transfer.java`). Menü ⋮ → Version vergleicht alle Geräte. Danach App öffnen und Funk wieder einschalten.

Die Versionsprüfung gibt es seit 11.40; ältere Apps müssen einmal von Hand aktualisiert werden. Die Uhren-App meldet nur, dass sie veraltet ist.

## Uhr (Wear OS 3 oder neuer)

`wlan-funk-uhr.apk` macht die Uhr zu einem eigenen Teilnehmer mit Sprechen, Kanälen und Chat.

- **Mit Handy:** Die Uhr funkt über das gekoppelte Handy, auf dem der Funk eingeschaltet sein muss.
- **Ohne Handy:** Nach 10 Sekunden schaltet die Uhr ihr WLAN ein und funkt dort selbst.
- Mikrofon und Ton hat immer nur eines von beiden. Die Uhr übernimmt beim Einschalten; ein Tipp auf die große Taste holt den Ton zurück.

## Technik

- Module: `kern` (Funk, Chat, Mesh), `app` (Handy, Tablet, Auto), `wear` (Uhr). `app` und `wear` brauchen dieselbe Kennung und denselben Schlüssel.
- Funk: UDP-Port 47474 und Google Nearby (P2P_CLUSTER), 16 kHz ADPCM in 20-ms-Paketen, Fluten mit Duplikaterkennung (`Mesh.java`)
- Chat: Geräte vergleichen Prüfsummen je Kanal in ihrer Kennung und holen fehlende Nachrichten nach (`Chat.java`)
- WLANs mit Client-Isolation (oft Gäste-WLANs) blockieren den Weg über WLAN.
- Der Build startet nur von Hand (**Actions > APK bauen > Run workflow**). Er prüft den Code, baut die APK und testet sie in Emulatoren (`ci/`), auch mit zwei Geräten gegeneinander. Nur wenn alles besteht, erscheint sie unter **Releases**.
- Die Hauptversion steht in `gradle.properties` (`app.major`).
- Der Signaturschlüssel liegt nur im GitHub-Secret `SIGNATUR`, nicht im Repo. Ausgaben vor dem Schlüsselwechsel (Dezember 2026) müssen einmal deinstalliert werden.
