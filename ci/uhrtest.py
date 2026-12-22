"""Prueft die Uhren-App auf einer virtuellen runden Uhr gegen ein simuliertes Handy im selben Netz."""
import math, re, socket, struct, sys, threading, time

from emu import Device

watch = Device('emulator-5554', 'wlan-funk-uhr.apk', '.WatchActivity')
failed = []

def check(ok, what):
    print(('OK   ' if ok else 'FEHLT ') + what, flush=True)
    if not ok: failed.append(what)

sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
sock.bind(('172.17.0.1', 47474))
alive = True

def send(kind, seq, payload, flags=0, channel=1):
    sock.sendto(struct.pack('>IBBBBIII', 0x57464B33, kind, flags, 6, channel, 4711, 4711, seq) + payload, ('127.0.0.1', 47475))

def beacon():
    seq = 0
    while alive:
        send(1, seq, bytes(33) + 'Testgerät'.encode()); seq += 1; time.sleep(1)

spoken = 0
def tone(seconds):
    global spoken
    for _ in range(int(seconds * 50)):
        spoken += 1
        send(2, spoken, b'\0\0\x30' + bytes([0x33, 0xBB] * 80), flags=1); time.sleep(0.02)

def scroll(down):
    a, b = ('300', '120') if down else ('120', '320')
    watch.shell('input', 'swipe', '192', a, '192', b, '400'); time.sleep(1.5)

def find(part, tries=8):
    """Scrollt nach unten, bis der Text ganz im gut bedienbaren Bereich liegt."""
    for _ in range(tries):
        for t, b in watch.screen():
            if part in t and b[1] > 60 and b[3] < 330: return b
        scroll(True)
    return None

def top():
    for _ in range(7): scroll(False)

def inside_circle(part):
    """Liegen alle Ecken der Taste im runden Display? Abgerundete Ecken erlauben etwas Ueberstand."""
    b = next((b for t, b in watch.screen() if part in t), None)
    if not b: return False, None
    r = size / 2
    return all(math.hypot(x - r, y - r) <= r + 12 for x in b[::2] for y in b[1::2]), b

watch.install()
size = int(re.search(r'(\d+)x', watch.shell('wm', 'size'))[1])
print('Display', size, watch.shell('wm', 'density').strip())
# Die Uhr ginge sonst nach Sekunden in den Ruhezustand und zeigte das Zifferblatt
for args in (('system', 'screen_off_timeout', '1800000'), ('global', 'ambient_enabled', '0'), ('secure', 'doze_always_on', '0')):
    watch.shell('settings', 'put', *args)
watch.shell('svc', 'power', 'stayon', 'true')

def network(when):
    """Netzzustand der Uhr; Wear OS schaltet WLAN von sich aus ab, wenn es niemand braucht."""
    addresses = re.findall(r'\d+: (\S+) +inet ([\d.]+)', watch.shell('ip', '-4', '-o', 'addr'))
    print('NETZ', when, addresses, '|', ' '.join(watch.shell('cmd', 'wifi', 'status').split())[:300], flush=True)
    return [a for a in addresses if a[0] != 'lo']

def front():
    """Holt die App nach vorn."""
    for _ in range(8):
        watch.shell('input', 'keyevent', 'KEYCODE_WAKEUP'); watch.start(); time.sleep(4)
        if 'Kanal' in watch.text(): return
    print('App kommt nicht nach vorn:', watch.shell('dumpsys', 'activity', 'activities')[:1500])

time.sleep(20)
for _ in range(3):
    if network('vor dem Start'): break
    # Die virtuelle Uhr startet manchmal ganz ohne Netz, schon bevor die App laeuft
    print('Uhr ohne Netz, Neustart')
    watch.adb('reboot'); time.sleep(20); watch.adb('wait-for-device', timeout=180)
    for _ in range(90):
        if watch.shell('getprop', 'sys.boot_completed').strip() == '1': break
        time.sleep(2)
    time.sleep(40); watch.shell('svc', 'power', 'stayon', 'true')
front()
watch.adb('emu', 'redir', 'add', 'udp:47475:47474')
try:
    check(watch.shows('Einschalten', 40), 'Uhren-App startet')
    ok, b = inside_circle('Einschalten'); check(ok, f'Einschalten passt ins runde Display {b}')
    watch.tap('Einschalten')
    check(watch.shows('Mikrofon ist an', 20), 'Funk laeuft auf der Uhr')
    network('nach dem Einschalten')
    for _ in range(12):
        if network('warten'): break
        time.sleep(5)
    check(bool(network('bereit')), 'Uhr hat ohne Handy ein Netz')
    threading.Thread(target=beacon, daemon=True).start()
    check(watch.shows('1 hier', 20) and 'im WLAN' in watch.text(), 'Findet das Handy ohne Vermittlung, eigenstaendig')
    for part in ('Mikrofon ist an', 'Lautsprecher ist', 'Funk ausschalten'):
        ok, b = inside_circle(part); check(ok, f'{part} passt ins runde Display {b}')
    print('UI', watch.text())
    t = threading.Thread(target=tone, args=(12,)); t.start()
    check(watch.shows('Testgerät spricht'), 'Empfangener Ton wird angezeigt')
    check('de.wlanfunk' in watch.shell('dumpsys', 'audio').split('Audio Focus stack entries')[1].split('\n\n')[0], 'Ton wird abgespielt')
    t.join(); time.sleep(2)
    watch.tap('Mikrofon ist an'); check(watch.shows('Stumm, zum'), 'Stummschalten')
    watch.tap('Stumm, zum'); check(watch.shows('Mikrofon ist an'), 'Wieder an')
    watch.tap('Lautsprecher ist an'); check(watch.shows('Lautsprecher ist stumm'), 'Lautsprecher stumm')
    watch.tap('Lautsprecher ist stumm')
    check(bool(find('Senden: automatisch')), 'Umschalter erreichbar'); watch.tap('Senden: automatisch'); check(watch.shows('Senden: Sprechtaste'), 'Umschalten auf Sprechtaste'); top()
    ok, b = inside_circle('Sprechtaste, zum Sprechen halten'); check(ok, f'Sprechtaste passt ins runde Display {b}')
    if b:
        x, y = str((b[0] + b[2]) // 2), str((b[1] + b[3]) // 2)
        t = threading.Thread(target=lambda: watch.shell('input', 'swipe', x, y, x, y, '15000')); t.start(); time.sleep(1)
        check(watch.shows('du sendest', 10), 'Gehalten: sendet'); t.join(); time.sleep(1)
    check(watch.shows('zum Sprechen halten'), 'Losgelassen: Senden endet')
    find('Senden: Sprechtaste'); watch.tap('Senden: Sprechtaste'); top(); check(watch.shows('Mikrofon ist an'), 'Zurueck auf Spracherkennung')
    name, text = 'Testgerät'.encode(), 'Grüße an die Uhr'.encode()
    send(4, 0, struct.pack('>qqBIB', 1, int(time.time() * 1000), 3, 99, len(name)) + name + text, flags=4)
    check(bool(find('Kanal 3, 1 Nachricht, 1 neu')), 'Kachel zeigt neue Nachricht')
    watch.tap('Kanal 3'); check(watch.shows('Kanal 3, gewählt'), 'Kanalwechsel')
    seen = False
    for _ in range(6):
        if 'Testgerät: Grüße an die Uhr' in watch.text(): seen = True; break
        scroll(True)
    check(seen, 'Nachricht lesbar')
    check(bool(find('Diagnose')), 'Diagnose erreichbar'); watch.tap('Diagnose'); scroll(True); scroll(True)
    print('UI', watch.text())
    top()
    watch.shell('input', 'keyevent', 'KEYCODE_SLEEP'); time.sleep(15)
    front()
    check(watch.shows('Kanal 3 ·'), 'Laeuft bei dunklem Display weiter')
    top(); watch.tap('Funk ausschalten'); check(watch.shows('Einschalten'), 'Ausschalten')
except Exception as e:
    check(False, f'{e!r} | {watch.text()}')
alive = False
check(watch.log(), 'Kein Absturz')
sys.exit(1 if failed else 0)
