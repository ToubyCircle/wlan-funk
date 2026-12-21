"""Startet einen zweiten Emulator und laesst zwei Exemplare der App einander suchen."""
import html, os, re, subprocess, sys, time
APP = 'de.wlanfunk'
SDK = os.environ.get('ANDROID_HOME') or os.environ['ANDROID_SDK_ROOT']
A, B = 'emulator-5554', 'emulator-5556'

def adb(dev, *a, t=60):
    try: return subprocess.run(['adb', '-s', dev, *a], capture_output=True, text=True, timeout=t).stdout
    except subprocess.TimeoutExpired: return ''

def screen(dev):
    for _ in range(5):
        if 'dumped' in adb(dev, 'shell', 'uiautomator', 'dump', '/sdcard/ui.xml'):
            return [(html.unescape(re.search(r' text="([^"]*)"', n)[1]), [int(v) for v in re.findall(r'\d+', re.search(r'bounds="([^"]*)"', n)[1])])
                    for n in re.findall(r'<node [^>]*>', adb(dev, 'shell', 'cat', '/sdcard/ui.xml')) if ' text=""' not in n]
        time.sleep(1)
    return []

def tap(dev, part):
    for t, b in screen(dev):
        if part in t:
            adb(dev, 'shell', 'input', 'tap', str((b[0] + b[2]) // 2), str((b[1] + b[3]) // 2)); time.sleep(2); return True
    print('nicht gefunden:', dev, part, [t for t, _ in screen(dev)]); return False

subprocess.run(f'echo no | $(ls -d {SDK}/cmdline-tools/*/bin/avdmanager | head -1) create avd --force -n zwei --abi google_apis/x86_64 --package "system-images;android-34;google_apis;x86_64"', shell=True)
subprocess.Popen([SDK + '/emulator/emulator', '-port', '5556', '-avd', 'zwei', '-no-window', '-gpu', 'swiftshader_indirect', '-no-snapshot', '-noaudio', '-no-boot-anim', '-partition-size', '2048', '-memory', '2048'], stdout=open('emu2.log', 'w'), stderr=subprocess.STDOUT)
for _ in range(150):
    if adb(B, 'shell', 'getprop', 'sys.boot_completed').strip() == '1': break
    time.sleep(2)
else: sys.exit('zweiter Emulator startet nicht:\n' + open('emu2.log').read()[-3000:])

for d in (A, B): adb(d, 'shell', 'settings', 'put', 'global', 'hide_error_dialogs', '1')
time.sleep(60)
def calm(dev):
    if any("responding" in t for t, _ in screen(dev)): tap(dev, 'Wait'); time.sleep(5)
for d, n in ((A, 'Anna'), (B, 'Ben')):
    print(d, adb(d, 'install', 'wlan-funk.apk', t=180).strip())
    for p in ('RECORD_AUDIO', 'POST_NOTIFICATIONS', 'NEARBY_WIFI_DEVICES', 'BLUETOOTH_SCAN', 'BLUETOOTH_ADVERTISE', 'BLUETOOTH_CONNECT', 'ACCESS_COARSE_LOCATION', 'ACCESS_FINE_LOCATION'):
        adb(d, 'shell', 'pm', 'grant', APP, 'android.permission.' + p)
    adb(d, 'shell', 'settings', 'put', 'global', 'device_name', n)
    adb(d, 'shell', 'cmd', 'location', 'set-location-enabled', 'true'); adb(d, 'shell', 'svc', 'bluetooth', 'enable')
    adb(d, 'logcat', '-c')
for d in (A, B):
    adb(d, 'shell', 'am', 'start', '-W', '-n', APP + '/.MainActivity'); time.sleep(12); calm(d); tap(d, 'Funk einschalten')
ok = False
for i in range(20):
    time.sleep(10); calm(B)
    a, b = [' | '.join(t.replace('\n', ' ') for t, _ in screen(d)) for d in (A, B)]
    if 'Ben' in a and 'Anna' in b: ok = True; break
print('DUO', 'verbunden nach etwa', (i + 1) * 10, 's' if ok else 's NICHT')
print('DUO A:', a); print('DUO B:', b)
for d in (A, B):
    for _ in range(3): adb(d, 'shell', 'input', 'swipe', '160', '520', '160', '100')
    time.sleep(1); tap(d, 'Diagnose')
    for t, _ in screen(d): print('DUO', d, '\n  DIAG ' + t.replace('\n', '\n  DIAG '))
    log = adb(d, 'logcat', '-d')
    for l in [l for l in log.splitlines() if ' wlanfunk' in l or 'FATAL' in l or ('NearbyConnections' in l and re.search(r' [WE] ', l)) and 'NEARBY_WIFI' not in l][-40:]: print('DUO', l[:260])
def text(dev): return ' | '.join(t.replace('\n', ' ') for t, _ in screen(dev))
print('DUO ---- beide ohne WLAN ----')
for d in (A, B):
    adb(d, 'shell', 'input', 'keyevent', 'KEYCODE_BACK'); adb(d, 'logcat', '-c')
    for l in adb(d, 'shell', 'cmd', 'wifi', 'list-networks').splitlines():
        if re.match(r'\d+ ', l): print('DUO', d, l, adb(d, 'shell', 'cmd', 'wifi', 'forget-network', l.split()[0]).strip())
    for _ in range(3): adb(d, 'shell', 'input', 'swipe', '160', '150', '160', '520')
time.sleep(12)
start = time.time(); alone = False; paths = set()
while time.time() - start < 240:
    a, b = text(A), text(B); calm(B)
    if 'Ben' in a and 'Anna' in b:
        if not alone: print('DUO ohne WLAN verbunden nach', int(time.time() - start) + 12, 's'); print('DUO A:', a[:160]); print('DUO B:', b[:160])
        alone = True; paths.add('Bluetooth' if '(Bluetooth)' in a else 'Wi-Fi Direct')
        if len(paths) > 1: break
    time.sleep(6)
print('DUO ohne WLAN genutzte Wege:', sorted(paths) or 'KEINER')
for d in (A, B):
    for _ in range(3): adb(d, 'shell', 'input', 'swipe', '160', '520', '160', '100')
    time.sleep(1); tap(d, 'Diagnose')
    for t, _ in screen(d):
        if 'Android' in t: print('DUO', d, '\n  DIAG ' + t.replace('\n', '\n  DIAG '))
    for l in [l for l in adb(d, 'logcat', '-d').splitlines() if ' wlanfunk' in l][-40:]: print('DUO', l[:220])
adb(B, 'emu', 'kill')
sys.exit(0 if ok and alone else 1)
