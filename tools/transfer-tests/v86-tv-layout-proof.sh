#!/usr/bin/env bash
set -euo pipefail
mkdir -p tv-layout-proof
apk=app/build/outputs/apk/debug/app-universal-debug.apk
testapk=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell pm list features | grep 'android.software.leanback'
adb shell wm size
adb shell wm density
adb install -r "$apk"
adb install -r "$testapk"
adb shell appops set --uid io.personal.filemanager MANAGE_EXTERNAL_STORAGE allow
video=$(base64 -w0 "$RUNNER_TEMP/history-green.mp4")
# Disposable synthetic landscape -> actual JPEG and actual H.264 frames on this hosted runner.
# No personal media, no downloaded samples, and no new dependency install.
command -v ffmpeg >/dev/null
python3 - "$RUNNER_TEMP/tv-mock.ppm" <<'PY'
import sys,math
w,h=320,180
def line(points,x):
    for (a,b),(c,d) in zip(points,points[1:]):
        if a<=x<=c:return b+(d-b)*(x-a)/(c-a)
    return points[-1][1]
far=[(0,.70),(.23,.27),(.40,.66),(.67,.39),(.88,.72),(1,.58)]
near=[(0,.92),(.21,.56),(.43,.80),(.66,.62),(.83,.88),(1,.60)]
front=[(0,.98),(.19,.81),(.44,.94),(.62,.85),(.82,.93),(1,.83)]
data=bytearray()
for y in range(h):
    for x in range(w):
        a,b=x/(w-1),y/(h-1)
        mix=min(1.,b/.8)
        col=tuple(round(c*(1-mix)+d*mix) for c,d in zip((54,112,151),(240,190,135)))
        if (x-258)**2+(y-38)**2<20**2:col=(255,220,151)
        if b>line(far,a):col=(65,99,119)
        if b>line(near,a):col=(37,77,83)
        if b>line(front,a):col=(21,54,55)
        data.extend(col)
with open(sys.argv[1],"wb") as f:f.write(("P6\n%d %d\n255\n"%(w,h)).encode()+data)
PY
ffmpeg -v error -y -i "$RUNNER_TEMP/tv-mock.ppm" -frames:v 1 -q:v 3 "$RUNNER_TEMP/tv-mock.jpg"
ffmpeg -v error -y -loop 1 -framerate 8 -i "$RUNNER_TEMP/tv-mock.ppm" -t 1.25 -vf format=yuv420p -c:v libx264 -threads 1 -crf 28 -preset veryfast -movflags +faststart "$RUNNER_TEMP/tv-mock.mp4"
test "$(stat -c%s "$RUNNER_TEMP/tv-mock.jpg")" -le 24576
test "$(stat -c%s "$RUNNER_TEMP/tv-mock.mp4")" -le 24576
mockphoto=$(base64 -w0 "$RUNNER_TEMP/tv-mock.jpg")
mockvideo=$(base64 -w0 "$RUNNER_TEMP/tv-mock.mp4")
set +e
adb shell am instrument -w -r -e class 'io.personal.filemanager.TransferHistoryV82UiTest#tvCompactReceivedLayoutsAndRemoteFocus' -e historyVideoBase64 "$video" -e mockPhotoBase64 "$mockphoto" -e mockVideoBase64 "$mockvideo" io.personal.filemanager.test/androidx.test.runner.AndroidJUnitRunner | tee tv-layout-proof/instrumentation.txt
result=${PIPESTATUS[0]}
set -e
# Capture happens INSIDE the resumed app test; do not capture after instrumentation closes the activity.
for name in Peredacha-TV-empty Peredacha-TV-cards Peredacha-TV-scrolled Peredacha-TV-list Peredacha-TV-selected Peredacha-TV-approved-filled Peredacha-TV-approved-list; do
  if adb shell run-as io.personal.filemanager test -f "cache/tv-layout-proof/$name.png"; then
    adb exec-out run-as io.personal.filemanager cat "cache/tv-layout-proof/$name.png" > "tv-layout-proof/$name.png"
    file "tv-layout-proof/$name.png"
    sha256sum "tv-layout-proof/$name.png"
  fi
done
adb logcat -d > tv-layout-proof/logcat.txt
test "$result" = 0
grep -q 'OK (1 test)' tv-layout-proof/instrumentation.txt
grep -Fq 'v86-TV-layout-QR-stable-five-compact-real-cards-list-DPAD-open-select-delete-PASS' tv-layout-proof/logcat.txt
grep -Fq 'v86-TV-approved-mock-proof-PASS QR-stable panels-filled-real-media-and-honest-saved-devices' tv-layout-proof/logcat.txt
! grep -Eq 'FAILURES!!!|INSTRUMENTATION_FAILED|Process crashed|INSTRUMENTATION_ABORTED' tv-layout-proof/instrumentation.txt
test -s tv-layout-proof/Peredacha-TV-empty.png
test -s tv-layout-proof/Peredacha-TV-cards.png
test -s tv-layout-proof/Peredacha-TV-scrolled.png
test -s tv-layout-proof/Peredacha-TV-list.png
test -s tv-layout-proof/Peredacha-TV-selected.png
test -s tv-layout-proof/Peredacha-TV-approved-filled.png
test -s tv-layout-proof/Peredacha-TV-approved-list.png
