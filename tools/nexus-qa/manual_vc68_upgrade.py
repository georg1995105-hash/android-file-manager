#!/usr/bin/env python3
"""Additive small retained-state scenario on the already-disposable official phone."""
import hashlib,json,os,re,subprocess as sp,sys,time,uuid,xml.etree.ElementTree as ET
from pathlib import Path
out=Path(sys.argv[1]);phase=sys.argv[2];assert phase in ("before","after")
sys.argv=[sys.argv[0],"phone",str(out)]
import visual as v
out.mkdir(parents=True,exist_ok=True)
link="NexusManual68Upgrade";url="https://example.invalid/manual68-upgrade"
fixture="/sdcard/Download/nexus-manual-vc68-fixture.txt"
payload=b"Nexus manual vc68 retained-data fixture.\n"
state=Path(os.environ["RUNNER_TEMP"])/"nexus-manual-vc68-state.json"
assert v.cmd(["adb","get-serialno"]).decode().strip().startswith("emulator-")
assert "1" in (v.shell("getprop","ro.kernel.qemu"),v.shell("getprop","ro.boot.qemu"))
def fresh_ui():
 last=None
 for _ in range(2):
  p="/data/local/tmp/nexus-manual-upgrade-"+uuid.uuid4().hex+".xml"
  try:
   status=v.shell("uiautomator","dump",p)
   if "error:" in status.lower():raise ValueError(status[-150:])
   root=ET.fromstring(v.cmd(["adb","exec-out","cat",p],limit=15))
   if root.tag!="hierarchy" or root.find(".//node") is None:raise ValueError("empty hierarchy")
   return root
  except (OSError,ValueError,ET.ParseError,sp.SubprocessError) as e:last=e
  finally:v.cmd(["adb","shell","rm","-f",p],check=False)
 raise AssertionError("fresh Android XML unavailable: "+str(last))
v._non_tv_ui=fresh_ui
def proof_snapshot(name,r=None):
 try:(out/(name+".png")).write_bytes(v.capture_png())
 except Exception as e:(out/(name+"-png-error.txt")).write_text(str(e))
 try:
  root=v.ui() if r is None else r
  ET.ElementTree(root).write(out/(name+".xml"),encoding="utf-8",xml_declaration=True)
 except Exception as e:(out/(name+"-xml-error.txt")).write_text(str(e))
def launch():
 # Same narrow proven Pixel Launcher ANR recovery on the disposable phone only.
 v.shell("am","force-stop",v.pkg);v.shell("am","start","-W","-n",v.pkg+"/.MainActivity")
 deadline=time.monotonic()+35;closed=False
 while time.monotonic()<deadline:
  r=v.ui()
  focus=v.shell("dumpsys","window","windows")+"\n"+v.shell("dumpsys","activity","activities")
  focused=any(v.pkg in x for x in focus.splitlines() if "mCurrentFocus" in x)
  if focused and all(len(v.matches(r,"@hub-tab-"+tag))==1 for tag in ("STORAGE","TRANSFER","LINKS","SETTINGS")):return
  exact=any("mCurrentFocus" in x and "Application Not Responding: com.google.android.apps.nexuslauncher" in x for x in focus.splitlines()) or any(n.get("package")=="android" and n.get("resource-id")=="android:id/alertTitle" and n.get("text")=="Pixel Launcher isn't responding" for n in r.iter("node"))
  if exact:
   assert not closed,"foreign launcher ANR repeated"
   proof_snapshot("foreign-launcher-anr-before",r)
   buttons=[n for n in r.iter("node") if n.get("package")=="android" and n.get("resource-id")=="android:id/aerr_close" and n.get("clickable")=="true" and v.visible(n)]
   if len(buttons)==1:v.shell("input","tap",*v.center(buttons[0]))
   else:v.shell("am","force-stop","com.google.android.apps.nexuslauncher")
   closed=True;time.sleep(.4);proof_snapshot("foreign-launcher-anr-after")
   v.shell("am","start","-W","-n",v.pkg+"/.MainActivity");deadline=max(deadline,time.monotonic()+20)
   continue
  if any("permissioncontroller" in n.get("package","").lower() for n in r.iter("node")):
   ns=[n for n in v.matches(r,("Разрешить","Allow","Во время использования приложения","While using the app")) if "permissioncontroller" in n.get("package","").lower()]
   if ns:v.shell("input","tap",*v.center(ns[0]))
  time.sleep(.4)
 proof_snapshot("startup-failure")
 raise AssertionError("Actual manual-upgrade phone hub not reached")
v.launch=launch
def bytes_ok():
 b=v.cmd(["adb","exec-out","cat",fixture],limit=15)
 assert b==payload
 return hashlib.sha256(b).hexdigest()
def settings_switch():
 v.nav("Настройки");v.activate("@nexus_settings_storage")
 return v.trash_switch()
def seed():
 launch();v.nav("Ссылки")
 assert not v.matches(v.ui(),link),"manual baseline has unexpected preexisting test data"
 v.create_link_touch(url,link)
 v.nav("Настройки");v.activate("@nexus_settings_storage")
 sw,old=v.trash_switch();assert old in ("true","false")
 v.shell("input","tap",*v.center(sw));time.sleep(.4)
 _,new=v.trash_switch();assert new!=old
 v.snap("manual68-setting-seeded")
 launch();v.nav("Ссылки");v.wait(link)
 v.snap("manual68-link-persisted-after-restart")
 v.nav("Настройки");v.activate("@nexus_settings_storage");_,persisted=v.trash_switch();assert persisted==new
 b=bytes_ok()
 state.write_text(json.dumps({"link":link,"url":url,"switch":new,"sha256":b}))
 v.snap("manual68-setting-persisted-after-restart")
def verify():
 e=json.loads(state.read_text())
 assert e["link"]==link and e["url"]==url
 launch();v.nav("Ссылки");v.wait(link);v.snap("final69-manual68-link-retained")
 _,new=settings_switch();assert new==e["switch"],("manual68 setting not retained",new,e["switch"])
 assert bytes_ok()==e["sha256"]
 v.snap("final69-manual68-setting-retained")
 (out/"manual68-retention.json").write_text(json.dumps(e))
def main():
 v.check(seed if phase=="before" else verify)
 return v.finish_manifest()
if __name__=="__main__":raise SystemExit(main())
