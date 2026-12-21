#!/bin/bash
# Installiert die APK im Emulator und prueft, ob der Webserver antwortet.
set -u
mkdir -p smoke
adb install wlan-funk.apk || exit 1
adb shell pm grant de.wlanfunk android.permission.POST_NOTIFICATIONS
adb logcat -c
adb shell am start -W -n de.wlanfunk/.MainActivity
sleep 8
adb forward tcp:18080 tcp:8080
adb forward tcp:18443 tcp:8443
ok=0
curl -fsS -m 10 http://localhost:18080/ | grep -q Mitsprechen && echo "HTTP ok" || ok=1
curl -fsSk -m 10 https://localhost:18443/ | grep -q Mitsprechen && echo "HTTPS ok" || ok=1
curl -fsSk -m 10 -X POST "https://localhost:18443/join?channel=3&name=Test" && echo " Beitritt ok" || ok=1
ip=$(adb shell ip -4 -o addr show | grep -v ' lo ' | grep -oE 'inet [0-9.]+' | head -1 | cut -d' ' -f2)
echo "WLAN-Adresse $ip"
adb shell "(printf 'GET / HTTP/1.1\r\nConnection: close\r\n\r\n'; sleep 2) | nc -w 5 $ip 8080" > smoke/landing.txt 2>&1
grep -q Zertifikat smoke/landing.txt && echo "Startseite ok" || { ok=1; head -c 300 smoke/landing.txt; }
adb shell uiautomator dump /sdcard/ui.xml && adb shell cat /sdcard/ui.xml | grep -oE '(text|content-desc|bounds)="[^"]+"' | sed 's/^/UI /'
sleep 2
adb exec-out screencap -p > smoke/app.png
adb shell input keyevent KEYCODE_HOME
sleep 20
curl -fsSk -m 10 https://localhost:18443/ | grep -q Mitsprechen && echo "Hintergrund ok" || ok=1
adb logcat -d > smoke/logcat.txt
grep -E "AndroidRuntime|wlanfunk" smoke/logcat.txt | tail -30
exit $ok
