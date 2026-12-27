"""Zwei Exemplare der App: finden sich im WLAN, dann ohne WLAN, und gleichen dabei den Chat ab."""
import os, re, subprocess, sys, time

from emu import Device

SDK = os.environ.get('ANDROID_HOME') or os.environ['ANDROID_SDK_ROOT']
IMAGE = 'system-images;android-34;google_apis;x86_64'
anna, ben = Device('emulator-5554'), Device('emulator-5556', 'wlan-funk-naechste.apk')  # Ben hat die neuere Version

def boot_second():
    subprocess.run(f'echo no | $(ls -d {SDK}/cmdline-tools/*/bin/avdmanager | head -1) create avd --force -n zwei --package "{IMAGE}"', shell=True)
    log = open('emu2.log', 'w')
    subprocess.Popen([SDK + '/emulator/emulator', '-port', '5556', '-avd', 'zwei', '-no-window', '-gpu', 'swiftshader_indirect',
                      '-no-snapshot', '-noaudio', '-no-boot-anim', '-partition-size', '2048', '-memory', '2048'], stdout=log, stderr=log)
    for _ in range(150):
        if ben.shell('getprop', 'sys.boot_completed').strip() == '1': break
        time.sleep(2)
    else:
        sys.exit('zweiter Emulator startet nicht:\n' + open('emu2.log').read()[-3000:])
    time.sleep(60)  # nach dem Start noch stark ausgelastet

def calm():
    """Der ausgelastete Emulator meldet manchmal, dass das System nicht reagiert."""
    for d in (anna, ben):
        if 'responding' in d.text(): d.tap('Wait')

def connected():
    calm()
    here = lambda d: next((t for t, _ in d.screen() if t.startswith('Hier:')), '')
    a, b = here(anna), here(ben)
    if 'Ben' not in a or 'Anna' not in b: return None
    return next((w for w in ('Wi-Fi Direct', 'Bluetooth', 'WLAN') if f'({w})' in a), None)

def version(d):
    m = re.search(r'versionCode=(\d+)', d.shell('dumpsys', 'package', 'de.wlanfunk'))
    return int(m[1]) if m else 0

def upgrade():
    """Anna holt sich die neuere Version direkt von Ben und installiert sie."""
    old, new = version(anna), version(ben)
    print('VERSION', old, new)
    check(new > old and anna.shows('von Ben holen', 40), 'Taste bleibt nach Spaeter sichtbar')
    check('von Anna holen' not in ben.text(), 'Aeltere Version wird nicht angeboten')
    anna.shell('appops', 'set', 'de.wlanfunk', 'REQUEST_INSTALL_PACKAGES', 'allow')
    anna.tap('von Ben holen')
    asked = False
    for _ in range(20):
        labels = [t for t, _ in anna.screen()]
        button = next((t for t in labels if t in ('Update', 'Install', 'Aktualisieren')), None)
        if button:
            print('UI Installation:', ' | '.join(labels)); asked = True
            anna.tap(button); break
        time.sleep(2)
    check(asked, 'Android fragt nach der Installation')
    if not asked: print('UI', anna.text())
    for _ in range(30):
        if version(anna) == new: break
        time.sleep(2)
    check(version(anna) == new, f'Neue Version ist installiert ({version(anna)})')
    time.sleep(5)
    check('ist installiert' in anna.shell('dumpsys', 'notification', '--noredact'), 'Benachrichtigung fuehrt zurueck in die App')
    anna.start(); time.sleep(8); calm()
    if 'Funk einschalten' in anna.text(): anna.tap('Funk einschalten')
    check(wait(200) and anna.shows('Alte-Nachricht', 30), 'Nach dem Update wieder verbunden, Chat ist wieder da')
    check('holen' not in anna.text(), 'Kein Update mehr angeboten')

def steady(what):
    """Bleibt Wi-Fi Direct zwei Minuten ohne Wechsel und ohne Neuaufbau?"""
    end = time.time() + 150
    while connected() != 'Wi-Fi Direct' and time.time() < end: time.sleep(3)
    for d in (anna, ben): d.adb('logcat', '-c')
    ways, end = [], time.time() + 120
    while time.time() < end: ways.append(connected()); time.sleep(5)
    rebuilt = [l for d in (anna, ben) for l in d.adb('logcat', '-d', '-s', 'wlanfunk').splitlines() if 'Direct ' in l and '->' in l]
    print('WEGE', ways, 'NEUAUFBAU', rebuilt)
    check(ways and set(ways) == {'Wi-Fi Direct'} and not rebuilt, what)

def asleep():
    """Findet sich nach einem Abriss alles wieder, waehrend beide Displays aus sind?"""
    for d in (anna, ben): d.shell('input', 'keyevent', 'KEYCODE_SLEEP')
    time.sleep(10)
    for d in (anna, ben): d.adb('logcat', '-c')
    for _ in range(8):
        wifi(False); time.sleep(1)
    wifi(True)
    def state(d):
        lines = [l for l in d.adb('logcat', '-d', '-s', 'wlanfunk').splitlines() if 'Direct ' in l and '->' in l]
        return lines[-1].split('-> ')[1].strip() if lines else ''
    start, both, held = time.time(), [], 0
    while time.time() - start < 180 and held < 5:
        both = sorted(state(d) for d in (anna, ben))
        held = held + 1 if both == ['GUEST', 'HOST'] else 0
        time.sleep(3)
    print('DISPLAY AUS', both, 'nach', int(time.time() - start), 's')
    for d in (anna, ben): d.shell('input', 'keyevent', 'KEYCODE_WAKEUP'); d.shell('wm', 'dismiss-keyguard')
    check(held == 5, 'Wi-Fi Direct findet sich auch bei ausgeschalteten Displays wieder')
    time.sleep(3)
    check(connected() == 'Wi-Fi Direct' or wait(60) == ['Wi-Fi Direct'], 'Danach verbunden')

def wait(seconds, ways=1):
    """Wartet, bis die genannte Zahl verschiedener Wege genutzt wurde."""
    start, seen = time.time(), []
    while time.time() - start < seconds:
        way = connected()
        if way and way not in seen:
            seen.append(way)
            print('ZWEI verbunden ueber', way, 'nach', int(time.time() - start), 's', flush=True)
            if len(seen) == ways: break
        time.sleep(4)
    return seen

failed = []

def check(ok, what):
    print(('OK   ' if ok else 'FEHLT ') + what, flush=True)
    if not ok: failed.append(what)

boot_second()
for phone, name in ((anna, 'Anna'), (ben, 'Ben')):
    phone.install()
    phone.shell('settings', 'put', 'global', 'device_name', name)
anna.start(); time.sleep(10); calm(); anna.tap('Funk einschalten')
anna.write('Alte-Nachricht')
ben.start(); time.sleep(10); calm(); ben.tap('Funk einschalten')

check(anna.shows('JETZT HOLEN', 200), 'Neuere Version wird von selbst angeboten'); anna.tap('SPÄTER')
check(wait(200) == ['WLAN'], 'Gemeinsames WLAN: verbunden')
check(ben.shows('Alte-Nachricht', 20), 'Neues Geraet erhaelt alte Nachrichten')
upgrade()
for phone in (anna, ben):
    phone.diagnosis()
    for line in phone.shell('cmd', 'wifi', 'list-networks').splitlines():
        if re.match(r'\d+ ', line): phone.shell('cmd', 'wifi', 'forget-network', line.split()[0])
def wifi(on):
    for phone in (anna, ben): phone.shell('cmd', 'wifi', 'set-wifi-enabled', 'enabled' if on else 'disabled')

# Auf virtuellen Handys geht das WLAN nach Sekunden von selbst wieder an, deshalb immer wieder ausschalten;
# lange genug, dass Wi-Fi Direct frueher ganz aufgegeben haette
for phone in (anna, ben): phone.shell('settings', 'put', 'global', 'wifi_wakeup_enabled', '0')
hinted = False
end = time.time() + 60
while time.time() < end:
    wifi(False)
    hinted = hinted or 'Schalte WLAN ein' in anna.text() or 'Schalte WLAN ein' in ben.text()
    time.sleep(1)
check(hinted, 'Hinweis bei ausgeschaltetem WLAN')
print('WIFI', '\n'.join(l for l in anna.shell('dumpsys', 'wifi').splitlines() if 'setWifiEnabled' in l or 'WifiToggle' in l)[-1500:])
wifi(True)
time.sleep(12)
check('Wi-Fi Direct' in wait(240, ways=2), 'Ohne WLAN: verbunden ueber Wi-Fi Direct')
steady('Wi-Fi Direct bleibt stehen')
asleep()
ben.write('Ohne-Netz')
check(anna.shows('Ohne-Netz', 30), 'Nachricht ohne WLAN')
anna.tap('Funk ausschalten'); time.sleep(3); anna.tap('Funk einschalten')
check(anna.shows('Alte-Nachricht', 150) and anna.shows('Ohne-Netz', 20), 'Wieder eingeschaltetes Geraet holt den Verlauf zurueck')
print('UI Anna:', anna.text()); print('UI Ben:', ben.text())
for phone in (anna, ben): phone.diagnosis()
check(all([phone.log() for phone in (anna, ben)]), 'Kein Absturz')
ben.adb('emu', 'kill')
sys.exit(1 if failed else 0)
