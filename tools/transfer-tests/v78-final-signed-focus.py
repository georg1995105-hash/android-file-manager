#!/usr/bin/env python3
"""Final signed exact product after original identity overlay: targeted selection and normal viewer entry."""
import os,pathlib,time,hashlib,subprocess,re,sys
sys.path.insert(0,str(pathlib.Path(__file__).resolve().parents[1]))
import tv_v73_live_probe as v
out=pathlib.Path("tv-zoom-proof")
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
def focused_is(name):
 root=v.ui();n=target(root,name)
 assert n is not None and v.selected(root,n),"Expected focused "+name
def main():
 d="/sdcard/Download/Передача/qa78-signed-upgrade"
 v.adb("shell","mkdir","-p",d)
 import tempfile
 with tempfile.TemporaryDirectory() as tmp:
  img=pathlib.Path(tmp)/"qa78-final.png";v.png(img,(70,140,110))
  v.adb("push",str(img),d+"/"+img.name)
 v.adb("logcat","-c");v.start()
 v.waitnode("nexus-storage-received")
 open_("nexus-storage-received");open_("qa78-signed-upgrade")
 row="local-file-row-fixture.txt"
 reach(row)
 v.adb("shell","input","keyevent","--longpress","KEYCODE_DPAD_CENTER")
 v.waitnode("Выбрано: 1",5)
 v.key("DPAD_LEFT");focused_is("Отменить выбор")
 v.key("DPAD_UP");focused_is(row)
 v.key("DPAD_RIGHT");focused_is("Удалить")
 v.key("DPAD_UP");focused_is(row)
 v.key("DPAD_LEFT");focused_is("Отменить выбор");v.key("DPAD_CENTER")
 focused_is(row)
 assert target(v.ui(),"Выбрано: 1") is None
 # Normal short OK must remain available after the selection controller returns.
 open_("local-file-row-qa78-final.png")
 v.waitnode("tv-media-surface",8);v.snapshot("signed-normal-viewer")
 v.key("BACK");v.waitnode("qa78-final.png",8)
 v.crashcheck("signed-focus")
 result="PASS signed actual TV9 direct selection X/delete, exact return and normal photo open/back"
 (out/"result.txt").write_text(result+"\n");say(result)
if __name__=="__main__":
 try:main()
 finally:
  v.snapshot("signed-focus-last")
  (out/"signed-focus-logcat.txt").write_text(v.adb("logcat","-d","-t","3000",check=False))
