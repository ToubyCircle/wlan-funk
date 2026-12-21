"""Laesst zwei Exemplare der App einander suchen: erst im gemeinsamen WLAN, dann ganz ohne WLAN."""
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
    a, b = anna.text(), ben.text()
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

boot_second()
for phone, name in ((anna, 'Anna'), (ben, 'Ben')):
    phone.install()
    phone.shell('settings', 'put', 'global', 'device_name', name)
for phone in (anna, ben):
    phone.start(); time.sleep(10); calm(); phone.tap('Funk einschalten')
print('ZWEI ---- gemeinsames WLAN ----')
shared = wait(200)
for phone in (anna, ben):
    phone.diagnosis()
    for line in phone.shell('cmd', 'wifi', 'list-networks').splitlines():
        if re.match(r'\d+ ', line): phone.shell('cmd', 'wifi', 'forget-network', line.split()[0])
print('ZWEI ---- ohne WLAN ----')
time.sleep(12)
alone = wait(240, ways=2)
for phone in (anna, ben): phone.diagnosis()
stable = all([phone.log() for phone in (anna, ben)])
print('ZWEI Ergebnis: WLAN', shared or 'KEINE VERBINDUNG', '| ohne WLAN', alone or 'KEINE VERBINDUNG', '| kein Absturz', stable)
ben.adb('emu', 'kill')
sys.exit(0 if shared and alone and stable else 1)
