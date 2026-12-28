#!/usr/bin/env python3
"""Native signed .30 Android TV9 graceful close and lifecycle destruction proof."""
import os,pathlib,time,hashlib,subprocess,re,sys
sys.path.insert(0,str(pathlib.Path(__file__).resolve().parents[1]))
import tv_v73_live_probe as v
out=pathlib.Path("v78-lifecycle-tv-proof")
out.mkdir(exist_ok=True)
v.out=out
proof=out/"checks.txt"
def say(s):
 print(s,flush=True)
 with proof.open("a") as f:f.write(s+"\n")
def focused(root):
 return next((n for n in root.iter("node") if n.get("focused")=="true"),None)
def target(root,name):
 parents={c:p for p in root.iter() for c in p}
 for n in root.iter("node"):
  if v.matches(n,name):
   while n.get("focusable")!="true" and n.get("clickable")!="true" and n in parents:n=parents[n]
   return n
 return None
def reach(name, attempts=26):
 seen=set(); old=None; missing=0
 for _ in range(attempts):
  root=v.ui(); dst=target(root,name); src=focused(root)
  if dst is not None and v.selected(root,dst):
   say("FOCUS "+name);return
  if src is None: v.key("DPAD_DOWN");continue
  here=(v.label(src),v.bounds(src))
  if dst is None:
   # Lazy offscreen rows reveal themselves through actual scrolling.
   choices=["DPAD_DOWN","DPAD_RIGHT","DPAD_UP","DPAD_LEFT"];missing+=1
  else:
   x,y=v.center(dst);a,b=v.center(src);dx=x-a;dy=y-b
   horizontal="DPAD_RIGHT" if dx>0 else "DPAD_LEFT"
   vertical="DPAD_DOWN" if dy>0 else "DPAD_UP"
   choices=[horizontal,vertical] if abs(dx)>=abs(dy) else [vertical,horizontal]
   choices+=["DPAD_DOWN","DPAD_RIGHT","DPAD_UP","DPAD_LEFT"]
  way=next((k for k in choices if (here,k) not in seen),None)
  if way is None: break
  seen.add((here,way));say("NAV "+name+" from "+str(here)+" "+way);v.key(way,.1)
 v.snapshot("focus-failure");(out/"focus-failure.xml").write_text(v.ET.tostring(root,encoding="unicode"))
 raise AssertionError("Physical D-pad cannot reach "+name+", current "+str(here))
def open_(name):
 reach(name);v.key("DPAD_CENTER",.2);return "remote"
v.focus_and_open=open_ # strict replacement, never the older diagnostic tap fallback
def open_browser():
 v.start();v.waitnode("nexus-storage-received")
 open_("nexus-storage-received");open_("qa78-lifecycle")
 v.waitnode("fixture.txt");v.snapshot("browser-before-destroy")
def assert_no_app_crash(phase):
 log=v.adb("logcat","-d","-s","AndroidRuntime:E","*:S",check=False)
 (out/(phase+"-runtime.txt")).write_text(log)
 activity=v.adb("shell","dumpsys","activity","activities",check=False)
 (out/(phase+"-activity.txt")).write_text(activity)
 assert not ("Process: "+v.PKG in log and "FATAL EXCEPTION" in log),phase+" real app fatal exception"
 say("PASS no app fatal on "+phase)
def main():
 assert v.adb("shell","getprop","ro.build.version.sdk").strip()=="28"
 v.adb("install","-g",os.environ["APK_PATH"])
 d="/sdcard/Download/Передача/qa78-lifecycle"
 v.adb("shell","mkdir","-p",d)
 v.adb("shell","sh","-c","'printf fixture > "+chr(34)+d+"/fixture.txt"+chr(34)+"'")
 old=v.adb("shell","settings","get","global","always_finish_activities").strip()
 try:
  v.adb("logcat","-c");open_browser()
  # A sequence of complete native keyevents, as a fast physical remote can emit.
  v.adb("shell","input","keyevent","KEYCODE_BACK","KEYCODE_BACK","KEYCODE_BACK","KEYCODE_BACK")
  time.sleep(1.0);assert_no_app_crash("rapid-back-close")
  v.adb("shell","am","force-stop",v.PKG)
  v.adb("logcat","-c");open_browser()
  # This is the Android developer setting on the disposable TV emulator only:
  # HOME must trigger genuine Activity.onDestroy while the browser is on top.
  v.adb("shell","settings","put","global","always_finish_activities","1")
  v.key("HOME",1.3)
  assert_no_app_crash("home-real-destroy")
  v.start();time.sleep(.6)
  root=v.ui();assert any(v.PKG==n.get("package") for n in root.iter("node")),"Activity did not relaunch"
  v.snapshot("relaunch")
  say("PASS real browser background destruction and native relaunch")
 finally:
  if old in ("","null"):v.adb("shell","settings","delete","global","always_finish_activities")
  else:v.adb("shell","settings","put","global","always_finish_activities",old)
if __name__=="__main__":
 try:main()
 finally:
  v.snapshot("last");(out/"logcat.txt").write_text(v.adb("logcat","-d","-t","5000",check=False))
