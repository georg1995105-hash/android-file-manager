#!/usr/bin/env python3
"""Only unresolved signed QR camera smoke; no duplicate upgrade/transfer checks."""
import json,os,pathlib,re,runpy,sys,time,subprocess as S
out=pathlib.Path("transfer-v71-qr-evidence");out.mkdir(exist_ok=True)
os.environ["NEXUS_SOURCE_SHA"]="28babb7b2459c969cf93e526ca1d61759c6d38c4"
os.environ["NEXUS_APK_SHA"]="3813797784d233677658f5505066863281b69e6bba7f1e0c6feeab3d16e28182"
apk=pathlib.Path(os.environ["RUNNER_TEMP"])/"v71-qr-exact.apk"
def shell(*args):return S.check_output(["adb","shell",*args],timeout=25).decode(errors="replace").strip()
assert shell("getprop","ro.build.version.sdk")=="35"
shell("wm","size","1080x2340");shell("wm","density","420")
shell("settings","put","system","accelerometer_rotation","0")
shell("settings","put","system","user_rotation","0")
assert "io.personal.filemanager" not in shell("pm","list","packages","io.personal.filemanager")
S.run(["adb","install","-g",str(apk)],check=True,timeout=60)
shell("appops","set","--uid","io.personal.filemanager","MANAGE_EXTERNAL_STORAGE","allow")
d=shell("dumpsys","package","io.personal.filemanager")
(out/"package.txt").write_text(d);assert re.search(r"versionCode=71\b",d)
script=pathlib.Path("tools/nexus-qa/visual.py")
sys.argv=[str(script),"phone",str(out)]
v=runpy.run_path(str(script),run_name="transfer_v71_signed_qr")
def call(n,*args):return v[n](*args)
def capture(label):
 call("snap",label)
 data=shell("dumpsys","media.camera")
 (out/(label+"-camera.txt")).write_text(data)
 return data
def client_active(data):
 # Service active-client section, not old connection history.
 m=re.search(r"Active Camera Clients\s*:\s*\[(.*?)\]",data,re.I|re.S)
 if m:return "io.personal.filemanager" in m.group(1)
 for line in data.splitlines():
  if "Client:" in line and "io.personal.filemanager" in line:return True
 return False
def orientation():
 x=shell("dumpsys","input")
 vals=re.findall(r"SurfaceOrientation\s*:\s*(\d+)",x)
 return vals or [shell("settings","get","system","user_rotation")]
call("launch");call("nav","Передача")
before=orientation()
call("activate","@transfer.add.device");call("wait","QR получателя")
capture("signed-qr-initial")
try:
 call("wait","Наведите камеру на QR-код получателя.")
 time.sleep(2)
 root=call("ui")
 assert not call("matches",root,"Камера недоступна. Закройте сканер и попробуйте снова.")
 assert not call("matches",root,"Для сканирования QR-кода необходим доступ к камере.")
 data=capture("signed-qr-camera-ready")
 # Actual CameraService active client and current orientation; the
 # accessibility testTag inside Android Dialog is not required.
 assert client_active(data),"No active CameraService client for the exact signed package"
 assert before==orientation() and all(x=="0" for x in before),("orientation changed",before,orientation())
 title=call("matches",root,"QR получателя")[0]
 close=call("matches",root,"Закрыть")[0]
 tb,cb=call("bounds",title),call("bounds",close)
 assert tb[0]>0 and cb[2]<1080 and 0<cb[3]-tb[1]<2340*.85,(tb,cb)
 call("activate","Закрыть")
 time.sleep(1.5)
 assert not call("matches",call("ui"),"QR получателя")
 after=capture("signed-qr-closed")
 assert not client_active(after),"Camera not released on close"
 (out/"result.json").write_text(json.dumps({"apk":os.environ["NEXUS_APK_SHA"],"version":71,"device":"Android 35 AVD","orientation":before,"title":tb,"close":cb,"camera_active":True,"camera_released":True},indent=2))
 print("V71_SIGNED_QR_CAMERA_PASS compact portrait actual active/released camera; exact delivered APK")
except Exception:
 capture("signed-qr-failure")
 raise
