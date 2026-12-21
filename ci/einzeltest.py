"""Prueft die App in einem Emulator: Funk gegen ein simuliertes zweites Geraet, danach den Browser-Server."""
import re, socket, ssl, struct, sys, threading, time, urllib.request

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
alive, channel, far = True, 1, False

def packet(kind, seq, payload, flags=0, origin=4711, ttl=6):
    return struct.pack('>IBBBBIII', 0x57464B32, kind, flags, ttl, channel, origin, 4711, seq) + payload

def beacon():
    seq = 0
    while alive:
        sock.sendto(packet(1, seq, b'\0' + 'Testgerät'.encode()), ('127.0.0.1', 47475))
        if far: sock.sendto(packet(1, seq, b'\0' + b'Ferngeraet', origin=4712, ttl=5), ('127.0.0.1', 47475))
        seq += 1
        time.sleep(1)

def count(kind, seconds):
    """Pakete, die die App an das simulierte Geraet sendet, mitgelesen im Android-System."""
    time.sleep(0.5)
    x = phone.shell(f'timeout {seconds} tcpdump -nxi any udp and src port 47474 and not dst net 10.0.2.0/24 and not dst host 10.255.255.255 2>/dev/null')
    found = []
    for block in re.split(r'\n(?=\d\d:)', x):
        d = bytes.fromhex(''.join(re.findall(r'(?m)^\s+0x[0-9a-f]+:\s+(.*)$', block)).replace(' ', ''))[28:]
        if d[:4] != b'WFK2' or d[4] != kind: continue
        h, m, sec = re.match(r'(\d+):(\d+):([\d.]+)', block.strip()).groups()
        found.append((int(h) * 3600 + int(m) * 60 + float(sec), struct.unpack('>I', d[16:20])[0], d[20:]))
    return found

def rate(packets):
    """Pakete pro Sekunde nach Zeitstempel, unabhaengig von der Startzeit des Mitlesers."""
    return (len(packets) - 1) / (packets[-1][0] - packets[0][0]) if len(packets) > 10 else 0

def tone(seconds):
    for i in range(int(seconds * 50)):
        sock.sendto(packet(2, i, b'\0\0\x30' + bytes([0x33, 0xBB] * 80), flags=1), ('127.0.0.1', 47475))
        time.sleep(0.02)

def radio():
    global channel, far
    check(phone.shows('Funk einschalten', 30), 'App startet')
    tap('Funk einschalten')
    check(phone.shows('Mikrofon ist an'), 'Funk laeuft')
    threading.Thread(target=beacon, daemon=True).start()
    check(phone.shows('Testgerät'), 'Geraet gefunden')
    b = count(1, 7)
    check(len(b) >= 2 and len(b[0][2]) > 1, 'Eigene Kennung')
    a = count(2, 4)
    check(40 <= rate(a) <= 60, f'Dauerhafte Tonuebertragung ({rate(a):.0f} Pakete/s, soll 50)')
    numbers = [p[1] for p in a]
    check(bool(a) and len(set(numbers)) == len(a) == max(numbers) - min(numbers) + 1, 'Tonpakete ohne Luecken und Doppelte')
    t = threading.Thread(target=tone, args=(12,)); t.start()
    check(phone.shows('Testgerät spricht'), 'Empfangener Ton wird erkannt'); t.join()
    tap('Mikrofon ist an'); check(phone.shows('stumm') and not count(2, 3), 'Stumm sendet nichts')
    tap('Du bist stumm'); check(rate(count(2, 4)) > 40, 'Wieder an')
    tap('Kanal hoch'); check(phone.shows('Suche andere') and not count(2, 3), 'Anderer Kanal ist getrennt')
    tap('Kanal runter'); check(phone.shows('Testgerät'), 'Zurueck auf Kanal 1')
    far = True; check(phone.shows('Ferngeraet (über 1 Relais)'), 'Entferntes Geraet ueber Relais sichtbar'); far = False
    phone.shell('input', 'keyevent', 'KEYCODE_SLEEP'); time.sleep(20)
    n = rate(count(2, 4)); check(n > 40, f'Display aus: Ton laeuft weiter ({n:.0f} Pakete/s)')
    phone.shell('input', 'keyevent', 'KEYCODE_WAKEUP'); phone.shell('wm', 'dismiss-keyguard'); time.sleep(2)
    d = phone.diagnosis()
    check('Fehlt:' not in d and 'sichtbar' in d, 'Nearby laeuft, alle Berechtigungen da')
    tap('Funk ausschalten'); check(phone.shows('Funk einschalten') and not count(2, 3), 'Ausschalten')
    tap('Funk einschalten'); check(phone.shows('Testgerät', 20), 'Erneut einschalten')
    tap('Funk ausschalten')

def server():
    tap('Browser-Server'); tap('Server starten')
    check(phone.shows('scannen'), 'Server laeuft')
    phone.adb('forward', 'tcp:18080', 'tcp:8080'); phone.adb('forward', 'tcp:18443', 'tcp:8443')
    c = ssl._create_unverified_context()
    get = lambda u, **k: urllib.request.urlopen(u, timeout=10, **k).read().decode()
    check('Mitsprechen' in get('http://localhost:18080/'), 'HTTP')
    check('Mitsprechen' in get('https://localhost:18443/', context=c), 'HTTPS')
    check('token' in get('https://localhost:18443/join?channel=3&name=Test', context=c, data=b''), 'Beitritt')
    ip = re.search(r'http://([\d.]+):', phone.text())[1]
    page = phone.shell("(printf 'GET / HTTP/1.1\\r\\nConnection: close\\r\\n\\r\\n'; sleep 2) | nc -w 5 " + ip + ' 8080')
    check('Zertifikat' in page, 'Hinweisseite')
    phone.scroll(True); tap('Server stoppen'); tap('Server starten')
    check(phone.shows('scannen') and 'Mitsprechen' in get('https://localhost:18443/', context=c), 'Server-Neustart')
    phone.scroll(True); tap('Server stoppen'); check(phone.shows('Server starten'), 'Server stoppen')

phone.install()
phone.start()
phone.adb('root'); time.sleep(3); phone.adb('wait-for-device')  # tcpdump braucht root
phone.adb('emu', 'redir', 'add', 'udp:47475:47474')
for part in (radio, server):
    try:
        part()
    except Exception as e:
        check(False, f'{part.__name__}: {e!r} | {phone.text()}')
alive = False
check(phone.log(), 'Kein Absturz')
sys.exit(1 if failed else 0)
