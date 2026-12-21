"""Zwei Exemplare der App: finden sich im WLAN, dann ohne WLAN, und gleichen dabei den Chat ab."""
import os, re, subprocess, sys, time

from emu import Device

SDK = os.environ.get('ANDROID_HOME') or os.environ['ANDROID_SDK_ROOT']
IMAGE = 'system-images;android-34;google_apis;x86_64'
anna, ben = Device('emulator-5554'), Device('emulator-5556')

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
    return 'Bluetooth' if '(Bluetooth)' in a else 'WLAN'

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

check(wait(200), 'Gemeinsames WLAN: verbunden')
check(ben.shows('Alte-Nachricht', 20), 'Neues Geraet erhaelt alte Nachrichten')
for phone in (anna, ben):
    phone.diagnosis()
    for line in phone.shell('cmd', 'wifi', 'list-networks').splitlines():
        if re.match(r'\d+ ', line): phone.shell('cmd', 'wifi', 'forget-network', line.split()[0])
time.sleep(12)
check(wait(240, ways=2), 'Ohne WLAN: verbunden')
ben.write('Ohne-Netz')
check(anna.shows('Ohne-Netz', 30), 'Nachricht ohne WLAN')
anna.tap('Funk ausschalten'); time.sleep(3); anna.tap('Funk einschalten')
check(anna.shows('Alte-Nachricht', 150) and anna.shows('Ohne-Netz', 20), 'Wieder eingeschaltetes Geraet holt den Verlauf zurueck')
print('UI Anna:', anna.text()); print('UI Ben:', ben.text())
for phone in (anna, ben): phone.diagnosis()
check(all([phone.log() for phone in (anna, ben)]), 'Kein Absturz')
ben.adb('emu', 'kill')
sys.exit(1 if failed else 0)
