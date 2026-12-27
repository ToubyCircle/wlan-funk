"""Prueft die App in einem Emulator: erst Funk gegen ein simuliertes zweites Geraet, danach den Chat."""
import re, socket, struct, sys, threading, time

from emu import Device

phone = Device('emulator-5554')
failed = []

def check(ok, what):
    print(('OK   ' if ok else 'FEHLT ') + what, flush=True)
    if not ok: failed.append(what)

def tap(part):
    if not phone.tap(part): check(False, 'Taste ' + part)

# ---- simuliertes Geraet ----
sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
sock.bind(('172.17.0.1', 47474))  # Docker-Adresse des Runners; Android verwirft Absender 127.0.0.1
alive, far = True, False

NOTHING = bytes(33)  # Kennung ohne Nachbarn und ohne Nachrichten

def packet(kind, seq, payload, flags=0, origin=4711, ttl=6, channel=1):
    return struct.pack('>IBBBBIII', 0x57464B33, kind, flags, ttl, channel, origin, 4711, seq) + payload

def beacon():
    seq = 0
    while alive:
        sock.sendto(packet(1, seq, NOTHING + 'Testgerät'.encode()), ('127.0.0.1', 47475))
        if far: sock.sendto(packet(1, seq, NOTHING + b'Ferngeraet', origin=4712, ttl=5), ('127.0.0.1', 47475))
        seq += 1
        time.sleep(1)

def count(kind, seconds):
    """Pakete, die die App an das simulierte Geraet sendet, mitgelesen im Android-System."""
    time.sleep(0.5)
    x = phone.shell(f'timeout {seconds} tcpdump -nxi any udp and src port 47474 and not dst net 10.0.2.0/24 and not dst host 10.255.255.255 2>/dev/null')
    found = []
    for block in re.split(r'\n(?=\d\d:)', x):
        d = bytes.fromhex(''.join(re.findall(r'(?m)^\s+0x[0-9a-f]+:\s+(.*)$', block)).replace(' ', ''))[28:]
        if d[:4] != b'WFK3' or d[4] != kind: continue
        h, m, sec = re.match(r'(\d+):(\d+):([\d.]+)', block.strip()).groups()
        found.append((int(h) * 3600 + int(m) * 60 + float(sec), struct.unpack('>I', d[16:20])[0], d[20:]))
    return found

def rate(packets):
    """Pakete pro Sekunde nach Zeitstempel, unabhaengig von der Startzeit des Mitlesers."""
    return (len(packets) - 1) / (packets[-1][0] - packets[0][0]) if len(packets) > 10 else 0

spoken = 0  # Laufnummern steigen wie bei einem echten Geraet immer weiter

def tone(seconds):
    global spoken
    for _ in range(int(seconds * 50)):
        spoken += 1
        sock.sendto(packet(2, spoken, b'\0\0\x30' + bytes([0x33, 0xBB] * 80), flags=1), ('127.0.0.1', 47475))
        time.sleep(0.02)

def focus(): return 'de.wlanfunk' in phone.shell('dumpsys', 'audio').split('Audio Focus stack entries')[1].split('\n\n')[0]

def call(): return 'MODE_IN_COMMUNICATION' in phone.shell('dumpsys', 'audio', '|', 'grep', '-iE', "'mMode|^ *Mode *[:=]|mode owner|Audio mode'")

def telephone():
    """Waehrend eines Telefonats darf der Funk nicht hineinreden."""
    phone.adb('emu', 'gsm', 'call', '5551234'); time.sleep(6)
    phone.shell('input', 'keyevent', 'KEYCODE_CALL'); time.sleep(4)
    check('MODE_IN_CALL' in phone.shell('dumpsys', 'audio'), 'Telefonat laeuft')
    t = threading.Thread(target=tone, args=(6,)); t.start(); time.sleep(3)
    check(not focus(), 'Im Telefonat ist der Funk nicht zu hoeren'); t.join()
    phone.adb('emu', 'gsm', 'cancel', '5551234'); time.sleep(4)
    phone.shell('input', 'keyevent', 'KEYCODE_HOME'); time.sleep(1); phone.start()
    t = threading.Thread(target=tone, args=(8,)); t.start(); time.sleep(3)
    check(focus(), 'Nach dem Telefonat ist er wieder zu hoeren'); t.join()

def talk_key():
    tap('Nur mit Sprechtaste'); check(phone.shows('Halten zum Sprechen'), 'Umschalten auf Sprechtaste')
    recording = lambda: bool(re.search(r'(?m)^.*(session|riid).*de\.wlanfunk', phone.shell('dumpsys', 'audio').split('RecordActivityMonitor')[-1].split('Events')[0]))
    check(not count(2, 3), 'Ohne Druecken wird nichts gesendet')
    check(not recording(), 'Ohne Druecken ist das Mikrofon aus')
    x1, y1, x2, y2 = next(b for t, b in phone.screen() if 'Halten zum' in t)
    x, y = str((x1 + x2) // 2), str((y1 + y2) // 2)
    t = threading.Thread(target=lambda: phone.shell('input', 'swipe', x, y, x, y, '9000')); t.start()
    time.sleep(1); n = rate(count(2, 4)); check(n > 40, f'Gehalten: sendet auch bei Stille ({n:.0f} Pakete/s)')
    check(recording(), 'Gehalten ist es an'); t.join(); time.sleep(1)
    check(not count(2, 3) and phone.shows('Halten zum Sprechen'), 'Losgelassen: Senden endet')
    tap('Automatisch senden'); check(phone.shows('Sprich einfach los'), 'Zurueck auf Spracherkennung')

def radio():
    global far
    check(phone.shows('Funk einschalten', 30), 'App startet')
    tap('Funk einschalten')
    check(phone.shows('Sprich einfach los'), 'Funk laeuft')
    threading.Thread(target=beacon, daemon=True).start()
    check(phone.shows('Testgerät'), 'Geraet gefunden')
    b = count(1, 7)
    check(len(b) >= 2 and len(b[0][2]) > 33, 'Eigene Kennung')
    check(not count(2, 4), 'Bei Stille wird nichts gesendet')
    check(not call() and not focus(), 'Ohne Sprache kein Ton-Vorrang, Musik laeuft normal')
    t = threading.Thread(target=tone, args=(12,)); t.start()
    check(phone.shows('Testgerät spricht'), 'Empfangener Ton wird erkannt')
    check(focus(), 'Beim Empfang wird Musik leiser (Vorrang angefordert)')
    check(call(), 'Beim Empfang Telefoniemodus mit Echounterdrueckung'); t.join()
    time.sleep(3); check(not focus(), 'Danach Vorrang wieder abgegeben')
    time.sleep(5); check(not call(), 'Danach wieder normaler Modus, Musik ungestoert')
    tap('Lautsprecher ist an'); check(phone.shows('Ton aus'), 'Lautsprecher stumm')
    t = threading.Thread(target=tone, args=(8,)); t.start()
    check(phone.shows('Testgerät spricht'), 'Stumm: Sprechen wird trotzdem angezeigt')
    check(not focus(), 'Stumm: nichts zu hoeren, Musik bleibt laut'); t.join()
    tap('Lautsprecher ist stumm'); check(not phone.shows('Ton aus', 3), 'Lautsprecher wieder an')
    tap('Sprich einfach los'); check(phone.shows('Du bist stumm'), 'Stummschalten')
    tap('Du bist stumm'); check(phone.shows('Sprich einfach los'), 'Wieder an')
    talk_key()
    car()
    telephone()
    t = threading.Thread(target=tone, args=(15,)); t.start()
    tap('Kanal 2'); check(phone.shows('Auf diesem Kanal ist sonst niemand') and not count(2, 3), 'Anderer Kanal ist getrennt')
    check(phone.shows('Kanal 1, es wird gesendet', 8), 'Kachel zeigt Sprache auf anderem Kanal')
    check(not focus(), 'Sprache auf anderem Kanal ist nicht zu hoeren'); t.join()
    tap('Kanal 1'); check(phone.shows('Hier: Testgerät'), 'Zurueck auf Kanal 1')
    far = True; check(phone.shows('Ferngeraet (über 1 Relais)'), 'Entferntes Geraet ueber Relais sichtbar')
    tap('Handys verbunden'); check(phone.shows('Testgerät – Kanal 1 (deiner), direkt') and phone.shows('Ferngeraet – Kanal 1 (deiner), über 1 Relais'), 'Liste aller Teilnehmer')
    phone.shell('input', 'keyevent', 'KEYCODE_BACK'); time.sleep(1); far = False
    phone.shell('input', 'keyevent', 'KEYCODE_SLEEP'); time.sleep(70)  # lange genug fuer eine Bluetooth-Suche
    n = len(count(1, 4)); check(n >= 3, f'Display aus: Funk laeuft weiter ({n} Kennungen in 4 s)')
    phone.shell('input', 'keyevent', 'KEYCODE_WAKEUP'); phone.shell('wm', 'dismiss-keyguard'); time.sleep(2)
    d = phone.diagnosis()
    check('Fehlt:' not in d and 'sichtbar' in d, 'Nearby laeuft, alle Berechtigungen da')
    check('MISSING_PERMISSION' not in d, 'Bluetooth-Suche auch bei ausgeschaltetem Display')
    tap('Funk ausschalten'); check(phone.shows('Funk einschalten') and not count(2, 3), 'Ausschalten')

def message(number, channel, name, text, flags=4):
    name = name.encode()
    data = struct.pack('>qqBIB', number, int(time.time() * 1000), channel, 99, len(name)) + name + text.encode()
    sock.sendto(packet(4, 0, data, flags=flags), ('127.0.0.1', 47475))

def notices():
    """Benachrichtigung mit Antwort, so wie sie auch Android Auto nutzt."""
    # Nummern der sichtbaren Chat-Benachrichtigungen: 10 + Kanal; Androids eigener Sammeleintrag zaehlt nicht
    posted = lambda: [int(i) for i in re.findall(r'\|de\.wlanfunk\|(\d+)\|', phone.shell('cmd', 'notification', 'list')) if 11 <= int(i) <= 18]
    check(not posted(), 'Bei offener App keine Einblendung')
    phone.shell('input', 'keyevent', 'KEYCODE_HOME'); time.sleep(2)
    message(3, 5, 'Testgerät', 'Wo seid ihr?'); time.sleep(4)
    dump = phone.shell('dumpsys', 'notification', '--noredact')
    check(posted() == [15] and all(t in dump for t in ('MessagingStyle', 'Antworten', 'Gelesen')), f'Benachrichtigung mit Antworten und Gelesen {posted()}')
    phone.shell('cmd', 'statusbar', 'expand-notifications'); time.sleep(3)
    print('UI', phone.text())
    if not phone.tap('Antworten'): check(False, 'Antwort-Taste in der Benachrichtigung')
    threading.Timer(3, lambda: (phone.shell('input', 'text', 'Bin-gleich-da'), phone.shell('input', 'keyevent', 'KEYCODE_ENTER'))).start()
    sent = [p[2][22:].decode(errors='replace') for p in count(4, 12)]
    print('UI', phone.text())
    check(any('Bin-gleich-da' in m for m in sent), f'Antwort wird gesendet {sent}')
    message(4, 6, 'Testgerät', 'Test sechs'); time.sleep(3)
    check(16 in posted(), 'Zweiter Kanal meldet sich getrennt')
    phone.shell('am', 'startservice', '-n', 'de.wlanfunk/.ReplyService', '-a', 'de.wlanfunk.READ', '--ei', 'channel', '6'); time.sleep(3)
    check(16 not in posted(), 'Gelesen entfernt die Benachrichtigung')
    phone.shell('cmd', 'statusbar', 'collapse'); time.sleep(1)
    phone.start(); time.sleep(3)
    check(phone.shows('Kanal 5, 2 Nachrichten |') and phone.shows('Kanal 6, 1 Nachricht |'), 'Beantwortet und gelesen, auch in der App')
    tap('Kanal 5'); check(phone.shows('Bin-gleich-da'), 'Antwort steht im Chat'); time.sleep(1)
    check(not posted(), f'Oeffnen des Kanals entfernt die Benachrichtigung {posted()}')

def layouts():
    """Verschiedene Displays, mit Bildschirmfotos zum Ansehen."""
    where = lambda part: next((b for t, b in phone.screen() if part in t), None)
    def row_ok(name, density):
        """Die drei Tasten unten: gleich hoch, auf einer Linie, nicht abgeschnitten."""
        row = [where(t) for t in ('Mikrofon ist an', 'Lautsprecher ist', 'Funk ausschalten')]
        full = 64 * density / 160
        check(all(row) and len({(b[1], b[3]) for b in row}) == 1 and abs(row[0][3] - row[0][1] - full) <= 2, f'Tasten {name} vollstaendig {row}')
    for name, size, density, wide in (('handy', '1080x2340', 420, False), ('foldable', '1812x2176', 380, True),
                                      ('handy-quer', '2340x1080', 420, True), ('tablet', '2560x1600', 280, True)):
        phone.shell('wm', 'size', size); phone.shell('wm', 'density', str(density)); time.sleep(6)
        tile, field, button = where('Kanal 4'), where('Nachricht an'), where('Mikrofon ist an')
        fits = bool(tile and field and button) and (field[0] >= tile[2] if wide else field[1] >= tile[3])
        check(fits, f'Layout {name}: Kacheln {tile}, Eingabe {field}, Taste {button}')
        phone.photo(name)
        row_ok(name, density)
    # Auf- und Zuklappen bei gleicher Pixeldichte: die App laeuft weiter und muss sich selbst neu anordnen
    phone.shell('wm', 'density', '420')
    for step, size, wide in (('zu', '1080x2340', False), ('aufgeklappt', '2212x1670', True), ('zugeklappt', '1080x2340', False), ('wieder auf', '2212x1670', True)):
        phone.shell('wm', 'size', size); time.sleep(5)
        tile, field, empty = where('Kanal 4'), where('Nachricht an'), where('Hallo-Mesh')
        check(bool(tile and field and empty) and (field[0] >= tile[2] if wide else field[1] >= tile[3]), f'Klappen {step}: Eingabe {field}, Nachricht {empty}')
        row_ok(step, 420)
    phone.shell('wm', 'size', 'reset'); phone.shell('wm', 'density', 'reset'); time.sleep(5)
    check(phone.shows('Hier: Testgerät'), 'Zurueck auf kleines Display')

def chat():
    tap('Funk einschalten'); check(phone.shows('Hier: Testgerät', 20), 'Erneut einschalten')
    check(phone.shows('Noch keine Nachrichten auf Kanal 1'), 'Leerer Chat')
    message(1, 3, 'Testgerät', 'Grüße aus Kanal 3'); message(1, 3, 'Testgerät', 'Grüße aus Kanal 3'); message(2, 3, 'Testgerät', 'Nachtrag', flags=0)
    check(phone.shows('Kanal 3, 2 Nachrichten, 2 neu'), 'Kachel zeigt neue Nachrichten, Doppelte zaehlen nicht')
    tap('Kanal 3'); check(phone.shows('Grüße aus Kanal 3') and phone.shows('Nachtrag'), 'Nachrichten werden angezeigt')
    print('UI', phone.text())
    tap('Kanal 1'); check(phone.shows('Kanal 3, 2 Nachrichten |'), 'Gelesen, Nachrichten bleiben sichtbar markiert')
    phone.write('Hallo-Mesh'); check(phone.shows('Hallo-Mesh') and phone.shows('Kanal 1, gewählt, 1 Nachricht'), 'Eigene Nachricht')
    # Ein neues Geraet ohne Nachrichten fragt nach Kanal 1 und 3
    threading.Timer(2, lambda: [sock.sendto(packet(5, 0, bytes([c])), ('127.0.0.1', 47475)) for c in (1, 3)]).start()
    sent = [p[2][22:].decode(errors='replace') for p in count(4, 6)]
    check(any('Hallo-Mesh' in m for m in sent) and any('Nachtrag' in m for m in sent), f'Verlauf wird weitergegeben {sent}')
    layouts()
    notices()
    tap('Funk ausschalten'); check(phone.shows('Funk einschalten') and 'Kanal 1, 1' not in phone.text(), 'Ausgeschaltet ohne Nachrichten')

def car():
    """Bedienung fuer Android Auto: Dienst wirklich starten und die Tasten ansehen, die das Auto bekaeme."""
    phone.shell('am', 'startservice', '-n', 'de.wlanfunk/.CarMedia'); time.sleep(4)
    dump = phone.shell('dumpsys', 'media_session'); mine = dump[dump.find('de.wlanfunk'):][:2500]
    print('AUTO', mine)
    check('Kanal weiter' in mine and 'Sprechtaste verwenden' in mine and 'Sprich einfach los' in mine, 'Medienansicht fuer das Auto hat Tasten und Status')
    phone.shell('am', 'stopservice', '-n', 'de.wlanfunk/.CarMedia'); time.sleep(2)
    check('Sprich einfach los' in phone.text(), 'Funk laeuft nach dem Auto weiter')

def background():
    """Start ohne offene App, wie vom Autodisplay aus."""
    phone.shell('input', 'keyevent', 'KEYCODE_HOME'); time.sleep(1)
    phone.shell('am', 'force-stop', 'de.wlanfunk'); time.sleep(2)
    print('START', phone.shell('am', 'start-foreground-service', '-n', 'de.wlanfunk/.RadioService').strip())
    time.sleep(8); check('isForeground=true' in phone.shell('dumpsys', 'activity', 'services', 'de.wlanfunk/.RadioService'), 'Funk startet ohne offene App')
    phone.start(); check(phone.shows('Sprich einfach los') and phone.shows('1 Handy verbunden'), 'Danach geoeffnete App hat Mikrofon und Funk')
    tap('Funk ausschalten')

phone.install()
phone.start()
phone.adb('root'); time.sleep(3); phone.adb('wait-for-device')  # tcpdump braucht root
phone.adb('emu', 'redir', 'add', 'udp:47475:47474')
for part in (radio, chat, background):
    try:
        part()
    except Exception as e:
        check(False, f'{part.__name__}: {e!r} | {phone.text()}')
alive = False
check(phone.log(), 'Kein Absturz')
sys.exit(1 if failed else 0)
