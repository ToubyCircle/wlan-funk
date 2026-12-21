"""Prueft die APK im Emulator: Funk gegen ein simuliertes zweites Geraet, danach den Browser-Server."""
import html, math, os, re, socket, ssl, struct, subprocess, sys, threading, time, urllib.request

APP = 'de.wlanfunk'
failed = []

def adb(*a, **k):
    return subprocess.run(['adb', *a], capture_output=True, text=True, timeout=60, **k).stdout

def check(ok, what):
    print(('OK   ' if ok else 'FEHLT ') + what, flush=True)
    if not ok: failed.append(what)

def screen():
    for _ in range(6):
        if 'dumped' in adb('shell', 'uiautomator', 'dump', '/sdcard/ui.xml'):
            x = adb('shell', 'cat', '/sdcard/ui.xml')
            out = []
            for n in re.findall(r'<node [^>]*>', x):
                t = html.unescape(' / '.join(filter(None, (re.search(k + r'="([^"]*)"', n)[1] for k in (' text', 'content-desc')))))
                if t: out.append((t, [int(v) for v in re.findall(r'\d+', re.search(r'bounds="([^"]*)"', n)[1])]))
            return out
        time.sleep(1)
    return []

def show(title):
    print('--', title)
    for t, b in screen(): print('  UI', b, repr(t))

def wait(part, seconds=12):
    end = time.time() + seconds
    while time.time() < end:
        if any(part in t for t, _ in screen()): return True
    return False

def tap(part):
    for t, b in screen():
        if part in t:
            adb('shell', 'input', 'tap', str((b[0] + b[2]) // 2), str((b[1] + b[3]) // 2))
            time.sleep(1.5)
            return True
    check(False, 'Taste ' + part)

# ---- simuliertes Geraet ----
sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
sock.bind(('172.17.0.1', 47474))  # Docker-Adresse des Runners; Android verwirft Absender 127.0.0.1
alive, channel = True, 1

def packet(kind, seq, payload):
    return struct.pack('>IBBII', 0x57464B31, kind, channel, 4711, seq, ) + payload

def beacon():
    while alive:
        sock.sendto(packet(1, 0, 'Testgerät'.encode()), ('127.0.0.1', 47475))
        time.sleep(1)

def count(kind, seconds):
    """Pakete, die die App an das simulierte Geraet sendet, mitgelesen im Android-System."""
    time.sleep(0.5)
    x = adb('shell', f'timeout {seconds} tcpdump -nxi any udp and dst host 172.17.0.1 and dst port 47474 2>/dev/null')
    found = []
    for block in re.split(r'\n(?=\d\d:)', x):
        d = bytes.fromhex(''.join(re.findall(r'(?m)^\s+0x[0-9a-f]+:\s+(.*)$', block)).replace(' ', ''))[28:]
        if d[:4] == b'WFK1' and d[4] == kind: found.append((d[5], struct.unpack('>I', d[10:14])[0], d[14:]))
    return found

def tone(seconds):
    for i in range(int(seconds * 50)):
        s = [int(9000 * math.sin(2 * math.pi * 440 * (i * 320 + n) / 16000)) for n in range(320)]
        sock.sendto(packet(2, i, struct.pack('>320h', *s)), ('127.0.0.1', 47475))
        time.sleep(0.02)

os.makedirs('smoke', exist_ok=True)
print(adb('install', 'wlan-funk.apk'))
for p in ('RECORD_AUDIO', 'POST_NOTIFICATIONS', 'NEARBY_WIFI_DEVICES'): adb('shell', 'pm', 'grant', APP, 'android.permission.' + p)
adb('logcat', '-c')
adb('shell', 'am', 'start', '-W', '-n', APP + '/.MainActivity')
print(adb('root')); time.sleep(3); adb('wait-for-device')
print(adb('emu', 'redir', 'add', 'udp:47475:47474'))
try:
    check(wait('Funk einschalten', 30), 'App startet')
    show('Start')
    tap('Funk einschalten')
    check(wait('Mikrofon ist an'), 'Funk laeuft')
    threading.Thread(target=beacon, daemon=True).start()
    check(wait('Testgerät'), 'Geraet gefunden')
    show('Verbunden')
    adb('shell', 'screencap', '-p', '/sdcard/s.png'); adb('pull', '/sdcard/s.png', 'smoke/funk.png')
    for c in ('timeout 3 tcpdump -ni any udp and port 47474 2>&1 | head -25', 'timeout 3 tcpdump -c 2 -nxi any udp and dst port 47474 2>&1',
              'dumpsys media.audio_flinger | grep -iA12 "input thread"', 'logcat -d | grep -iE "AudioRecord|AudioFlinger|audio_hw|AudioPolicy" | tail -15'):
        print('LOG $', c + '\nLOG ' + '\nLOG '.join(adb('shell', c).splitlines()), flush=True)
    b = count(1, 3)
    check(len(b) >= 2, 'Eigene Kennung: ' + (b[0][2].decode() if b else '-'))
    a = count(2, 4)
    check(160 <= len(a) <= 260, f'Dauerhafte Tonuebertragung ({len(a) / 4:.0f} Pakete/s, soll 50)')
    check(all(len(p[2]) == 640 for p in a) and len({p[1] for p in a}) == len(a) > 0, 'Tonpakete vollstaendig, ohne Doppelte')
    t = threading.Thread(target=tone, args=(12,)); t.start()
    check(wait('Testgerät spricht'), 'Empfangener Ton wird erkannt'); t.join()
    print(''.join(l + '\n' for l in adb('shell', 'dumpsys', 'media.audio_flinger').splitlines() if 'nderrun' in l)[:400])
    tap('Mikrofon ist an'); check(wait('stumm') and not count(2, 2), 'Stumm sendet nichts')
    tap('Du bist stumm'); check(len(count(2, 2)) > 70, 'Wieder an')
    tap('Kanal hoch'); check(wait('Suche andere') and not count(2, 2), 'Anderer Kanal ist getrennt')
    tap('Kanal runter'); check(wait('Testgerät'), 'Zurueck auf Kanal 1')
    adb('shell', 'input', 'keyevent', 'KEYCODE_SLEEP'); time.sleep(20)
    n = len(count(2, 4)); check(n > 160, f'Display aus: Ton laeuft weiter ({n / 4:.0f} Pakete/s)')
    adb('shell', 'input', 'keyevent', 'KEYCODE_WAKEUP'); adb('shell', 'wm', 'dismiss-keyguard'); time.sleep(2)
    if any('Ohne WLAN' in t for t, _ in screen()):
        tap('Ohne WLAN verbinden'); show('Dialog'); tap('Verbindung öffnen'); time.sleep(6); show('Direkt (nur Hinweis, Emulator)')
        if any('Direktverbindung beenden' in t for t, _ in screen()): tap('Direktverbindung beenden')
    else: print('Emulator ohne Wi-Fi Direct')
    tap('Funk ausschalten'); check(wait('Funk einschalten') and not count(2, 2), 'Ausschalten')

    tap('Browser-Server'); show('Server aus'); tap('Server starten')
    check(wait('scannen'), 'Server laeuft'); show('Server an')
    adb('forward', 'tcp:18080', 'tcp:8080'); adb('forward', 'tcp:18443', 'tcp:8443')
    c = ssl._create_unverified_context()
    get = lambda u, **k: urllib.request.urlopen(u, timeout=10, **k).read().decode()
    check('Mitsprechen' in get('http://localhost:18080/'), 'HTTP')
    check('Mitsprechen' in get('https://localhost:18443/', context=c), 'HTTPS')
    check('token' in get('https://localhost:18443/join?channel=3&name=Test', context=c, data=b''), 'Beitritt')
    ip = [t for t, _ in screen() if t.startswith('http://')][0].split('/')[2].split(':')[0]
    page = adb('shell', "(printf 'GET / HTTP/1.1\\r\\nConnection: close\\r\\n\\r\\n'; sleep 2) | nc -w 5 " + ip + ' 8080')
    check('Zertifikat' in page, 'Hinweisseite')
    adb('shell', 'input', 'swipe', '160', '500', '160', '200'); time.sleep(1); tap('Server stoppen'); check(wait('Server starten'), 'Server stoppen')
except Exception as e:
    check(False, repr(e))
alive = False
log = adb('logcat', '-d'); open('smoke/logcat.txt', 'w').write(log)
crash = [l for l in log.splitlines() if 'AndroidRuntime' in l and ' E ' in l or ' wlanfunk' in l]
print('\n'.join('LOG ' + l for l in crash[-40:]))
check('FATAL EXCEPTION' not in log, 'Kein Absturz')
sys.exit(1 if failed else 0)
