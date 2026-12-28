#!/usr/bin/env python3
"""Native signed .30 Android TV9 graceful close and lifecycle destruction proof."""
import os,pathlib,time,hashlib,subprocess,re,sys
sys.path.insert(0,str(pathlib.Path(__file__).resolve().parents[1]))
import tv_v73_live_probe as v
out=pathlib.Path("v78-transient-tv-proof")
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
def main():
 assert v.adb("shell","getprop","ro.build.version.sdk").strip()=="28"
 v.adb("install","-g",os.environ["APK_PATH"])
 old=v.adb("shell","settings","get","global","always_finish_activities").strip()
 failures=[]
 try:
  v.adb("shell","settings","put","global","always_finish_activities","1")
  time.sleep(1)
  for n,seq in enumerate((("KEYCODE_DPAD_CENTER","KEYCODE_HOME"),("KEYCODE_DPAD_CENTER","KEYCODE_HOME"),("KEYCODE_DPAD_CENTER","KEYCODE_BACK","KEYCODE_HOME"))):
   v.adb("shell","am","force-stop",v.PKG);v.start();v.waitnode("nexus-storage-received")
   reach("nexus-storage-received")
   v.adb("logcat","-c");v.adb("logcat","-b","events","-c")
   v.adb("shell","input","keyevent",*seq)
   time.sleep(2.0)
   log=v.adb("logcat","-d","-s","AndroidRuntime:E","*:S",check=False)
   events=v.adb("logcat","-b","events","-d",check=False)
   activity=v.adb("shell","dumpsys","activity","activities",check=False)
   (out/("trial-"+str(n)+"-runtime.txt")).write_text(log)
   (out/("trial-"+str(n)+"-events.txt")).write_text(events)
   (out/("trial-"+str(n)+"-activity.txt")).write_text(activity)
   destroyed=any(("am_destroy_activity" in line or "am_on_destroy_called" in line) and v.PKG in line for line in events.splitlines())
   fatal="Process: "+v.PKG in log and "FATAL EXCEPTION" in log
   say("trial="+str(n)+" simultaneous native "+str(seq)+" destroy_event="+str(destroyed)+" fatal="+str(fatal))
   if fatal:failures.append("native app crash trial "+str(n))
   if not destroyed:failures.append("actual Activity destruction not confirmed trial "+str(n))
  assert not failures,failures
  v.start();v.waitnode("nexus-storage-received");v.snapshot("final-relaunch")
  say("PASS native transient navigation + actual Activity destruction/relaunch")
 finally:
  if old in ("","null"):v.adb("shell","settings","delete","global","always_finish_activities")
  else:v.adb("shell","settings","put","global","always_finish_activities",old)
if __name__=="__main__":
 try:main()
 finally:
  v.snapshot("last");(out/"logcat.txt").write_text(v.adb("logcat","-d","-t","5000",check=False))
