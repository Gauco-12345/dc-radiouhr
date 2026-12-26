#!/bin/bash
# Starttest im Emulator: Seiten durchwischen, drehen, Fotos machen
mkdir -p shots
adb install -r app/build/outputs/apk/debug/app-debug.apk
for p in ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION READ_CALENDAR; do adb shell pm grant de.datacreate.radiouhr android.permission.$p || true; done
adb logcat -c
adb shell am start -W -n de.datacreate.radiouhr/.MainActivity --ez diag true | grep -i time | sed 's/^/::notice::Start /'
sleep 20
S=$(adb shell wm size | grep -o '[0-9]*x[0-9]*' | tail -1); W=${S%x*}; H=${S#*x}
echo "::notice::Bildschirm $W x $H"
shot() { sleep 2; adb exec-out screencap -p > shots/$1.png || true; }
left() { adb shell input swipe $((W*85/100)) $((H*45/100)) $((W*15/100)) $((H*45/100)) 250; }
right() { adb shell input swipe $((W*15/100)) $((H*45/100)) $((W*85/100)) $((H*45/100)) 250; }
shot 01
left; shot 02
left; shot 03
left; shot 04
left; shot 05
left; shot 06
right; shot 07
adb shell input swipe $((W*15/100)) $((H*82/100)) $((W*15/100)) $((H*82/100)) 1200; shot 08
adb shell input keyevent 4; sleep 1
# Radio-Seite direkt öffnen und die Suche zeigen
adb shell am force-stop de.datacreate.radiouhr
adb shell am start -n de.datacreate.radiouhr/.MainActivity --es page radio
sleep 10; shot 14
adb shell input tap $((W*88/100)) $((H*6/100)); shot 15
adb shell input keyevent 4; sleep 1
adb shell input keyevent 4; sleep 1
# Querformat: Gerät wirklich drehen (die App folgt dem Lagesensor)
adb shell settings put system accelerometer_rotation 1
adb emu rotate
sleep 6
n=20
for pg in uhr radio podcast medien wetter; do
  adb shell am force-stop de.datacreate.radiouhr
  adb shell am start -n de.datacreate.radiouhr/.MainActivity --es page $pg
  sleep 9; shot $n; n=$((n+1))
done
adb shell am force-stop de.datacreate.radiouhr
adb shell am start -n de.datacreate.radiouhr/.MainActivity --es page radio
sleep 9
adb shell input tap $((H*94/100)) $((W*8/100)); shot 25
adb shell input keyevent 4; sleep 1
adb shell am start -n de.datacreate.radiouhr/.SettingsActivity || true
shot 26
adb emu rotate; adb emu rotate; adb emu rotate
adb logcat -d -b crash > crash.txt || true
adb logcat -d -s AndroidRuntime:E Radiouhr:E > rt.txt || true
cat crash.txt rt.txt | grep -v "^-----" | head -60 | sed 's/^/::warning::/' || true
adb logcat -d -s RadiouhrPerf:I | grep RadiouhrPerf | head -80 | sed 's/^/::notice::/' || true
adb logcat -d | grep -A12 "StrictMode policy violation" | grep -E "violation|at de.datacreate" | head -80 | sed 's/^/::notice::SM /' || true
echo "::notice::Starttest fertig"
