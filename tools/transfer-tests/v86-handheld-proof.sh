#!/usr/bin/env bash
set -euo pipefail
app=io.personal.filemanager
mkdir -p handheld-proof
adb install -r app/build/outputs/apk/debug/app-universal-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
# Only a disposable QA installation containing synthetic files and unrelated saved pins.
adb shell appops set --uid "$app" MANAGE_EXTERNAL_STORAGE allow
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

if [[ "$TRANSFER_LAYOUT" == tablet ]]; then
  forms=(tablet-landscape tablet-portrait); adb shell wm size 1600x2560; adb shell wm density 240
else forms=(phone); fi
for form in "${forms[@]}"; do
  if [[ "$form" == tablet-landscape ]]; then rot=1; else rot=0; fi
  adb shell wm user-rotation lock "$rot"
  adb shell am force-stop "$app"
  adb shell am instrument -w -r -e class io.personal.filemanager.TransferHistoryV82UiTest#approvedReferenceHandheldForeground -e form "$form" -e mockPhotoBase64 "$mockphoto" -e mockVideoBase64 "$mockvideo" io.personal.filemanager.test/androidx.test.runner.AndroidJUnitRunner | tee "handheld-proof/$form.log"
  if [[ "$form" == phone ]];then views=(approved-filled);else views=(approved-list approved-grid);fi
  for v in "${views[@]}"; do
    f="$form-$v.png"
    if adb shell run-as "$app" test -s "cache/v86-handheld-proof/$f"; then adb exec-out run-as "$app" cat "cache/v86-handheld-proof/$f" > "handheld-proof/$f";fi
  done
  grep -Fq 'OK (1 test)' "handheld-proof/$form.log"
  for v in "${views[@]}";do test -s "handheld-proof/$form-$v.png";done
done
sha256sum handheld-proof/*.png > handheld-proof/sha256sums.txt
