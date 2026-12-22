"""Gemeinsame Helfer: steuert die App in einem Emulator ueber adb."""
import html, re, subprocess, time

APP = 'de.wlanfunk'

class Device:
    def __init__(self, serial, apk='wlan-funk.apk', activity='.MainActivity'):
        self.serial, self.apk, self.activity = serial, apk, activity

    def adb(self, *args, timeout=60):
        try:
            return subprocess.run(['adb', '-s', self.serial, *args], capture_output=True, text=True, errors='replace', timeout=timeout).stdout
        except subprocess.TimeoutExpired:
            return ''

    def shell(self, *args): return self.adb('shell', *args)

    def install(self):
        print(self.serial, self.adb('install', '-g', self.apk, timeout=180).strip())  # -g erteilt alle Berechtigungen
        self.shell('settings', 'put', 'global', 'hide_error_dialogs', '1')
        self.shell('cmd', 'location', 'set-location-enabled', 'true')
        self.shell('svc', 'bluetooth', 'enable')
        self.adb('logcat', '-c')

    def start(self): self.shell('am', 'start', '-W', '-n', APP + '/' + self.activity)

    def screen(self):
        """Sichtbare Texte mit ihrer Lage."""
        for _ in range(6):
            if 'dumped' in self.shell('uiautomator', 'dump', '/sdcard/ui.xml'):
                out = []
                for node in re.findall(r'<node [^>]*>', self.shell('cat', '/sdcard/ui.xml')):
                    texts = [re.search(key + r'="([^"]*)"', node)[1] for key in (' text', 'content-desc')]
                    label = html.unescape(' / '.join(t for t in texts if t))
                    if label: out.append((label, [int(v) for v in re.findall(r'\d+', re.search(r'bounds="([^"]*)"', node)[1])]))
                return out
            time.sleep(1)
        return []

    def photo(self, name):
        with open(f'bild-{name}.png', 'wb') as f:
            subprocess.run(['adb', '-s', self.serial, 'exec-out', 'screencap', '-p'], stdout=f, timeout=60)

    def text(self): return ' | '.join(t.replace('\n', ' ') for t, _ in self.screen())

    def shows(self, part, seconds=12):
        end = time.time() + seconds
        while time.time() < end:
            if part in self.text(): return True
        return False

    def tap(self, part):
        for label, (x1, y1, x2, y2) in self.screen():
            if part in label:
                self.shell('input', 'tap', str((x1 + x2) // 2), str((y1 + y2) // 2))
                time.sleep(1.5)
                return True
        print('nicht gefunden:', self.serial, part, '|', self.text())
        return False

    def write(self, message):
        """Schreibt in den Chat des gewaehlten Kanals."""
        self.tap('Nachricht an')
        self.shell('input', 'text', message)
        time.sleep(1)
        self.tap('Senden')
        if 'mInputShown=true' in self.shell('dumpsys', 'input_method'): self.shell('input', 'keyevent', 'KEYCODE_BACK')
        time.sleep(1)

    def diagnosis(self):
        self.tap('Mehr'); self.tap('Diagnose')
        text = next((t for t, _ in self.screen() if t.startswith('App ')), 'keine Diagnose')
        self.shell('input', 'keyevent', 'KEYCODE_BACK')
        time.sleep(1)
        print('DIAG', self.serial, '\n  DIAG ' + text.replace('\n', '\n  DIAG '), flush=True)
        return text

    def log(self):
        """Eigene Meldungen und Abstuerze der App."""
        lines = self.adb('logcat', '-d').splitlines()
        for l in [l for l in lines if ' wlanfunk' in l or ' E AndroidRuntime' in l][-60:]: print('LOG', self.serial, l[:220])
        return not any('Process: ' + APP in l for l in lines)
