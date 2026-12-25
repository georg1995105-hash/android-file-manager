#!/usr/bin/env python3
"""One new signed API35 phone, three-button geometry, three addressed real UI checks."""
import hashlib,json,os,random,re,struct,subprocess as sp,sys,tempfile,time,uuid,xml.etree.ElementTree as ET,zlib
from pathlib import Path
out=Path(sys.argv[1]);out.mkdir(parents=True,exist_ok=True)
sys.path.insert(0,str(Path(__file__).resolve().parents[1]/"nexus-qa"))
sys.argv=[sys.argv[0],"phone",str(out)]
import visual as v
W,H=1080,2400;density=420
name="NexusFinalSmokePhoto.png";path="/storage/emulated/0/DCIM/NexusFinalSmoke/"+name
def raw_snapshot(label):
 errors=[]
 try:
  png=v.capture_png();(out/(label+".png")).write_bytes(png)
 except Exception as e:errors.append(str(e))
 try:
  root=v.ui();ET.ElementTree(root).write(out/(label+".xml"),encoding="utf-8",xml_declaration=True)
 except Exception as e:errors.append(str(e))
 for fn,args in (("window",("dumpsys","window","windows")),("activity",("dumpsys","activity","activities"))):
  try:
   lines=v.shell(*args).splitlines()
   (out/(label+"-"+fn+".txt")).write_text("\n".join(x for x in lines if re.search(r"mCurrentFocus|mFocusedApp|topResumedActivity|mResumedActivity|io\.personal\.filemanager|PermissionController|SetupWizard|Keyguard",x,re.I))[-8000:])
  except Exception as e:errors.append(str(e))
 if errors:(out/(label+"-capture-errors.json")).write_text(json.dumps(errors))
def fresh_ui():
 last=None
 for _ in range(2):
  p="/data/local/tmp/nexus-final-"+uuid.uuid4().hex+".xml"
  try:
   status=v.shell("uiautomator","dump",p)
   if "error:" in status.lower():raise ValueError(status[-150:])
   r=ET.fromstring(v.cmd(["adb","exec-out","cat",p],limit=15))
   if r.tag!="hierarchy" or r.find(".//node") is None:raise ValueError("empty hierarchy")
   return r
  except (OSError,ValueError,ET.ParseError,sp.SubprocessError) as e:last=e
  finally:v.cmd(["adb","shell","rm","-f",p],check=False)
 raise AssertionError("fresh phone XML unavailable: "+str(last))
v._non_tv_ui=fresh_ui
def effective(raw,stem,pat):
 d=dict(re.findall(r"(?m)^(Physical|Override) "+stem+r":\s*("+pat+r")\s*$",raw))
 return d.get("Override",d.get("Physical"))
def exact_frame():
 dr=v.shell("wm","density");sr=v.shell("wm","size")
 assert effective(dr,"density",r"[0-9]+")==str(density) and effective(sr,"size",r"[0-9]+x[0-9]+")==f"{W}x{H}",(dr,sr)
def tabs(root):return {k:v.matches(root,"@hub-tab-"+k) for k in ("STORAGE","TRANSFER","LINKS","SETTINGS")}
def launcher_anr(root,focus_text):
 exact_focus=any("mCurrentFocus" in line and "Application Not Responding: com.google.android.apps.nexuslauncher" in line for line in focus_text.splitlines())
 exact_alert=any(n.get("package")=="android" and n.get("resource-id")=="android:id/alertTitle" and n.get("text")=="Pixel Launcher isn't responding" for n in root.iter("node"))
 return exact_focus or exact_alert

def wait_launch():
 # Exact foreground activity and actual live tab controls, not localized headings.
 v.shell("am","start","-W","-n",v.pkg+"/.MainActivity")
 deadline=time.monotonic()+35;root=None;last=None;launcher_closed=False
 while time.monotonic()<deadline:
  try:
   root=v.ui();t=tabs(root)
   focus=v.shell("dumpsys","window","windows")
   resumed=v.shell("dumpsys","activity","activities")
   foreground=focus+"\n"+resumed
   fg=any(v.pkg in x for x in foreground.splitlines() if "mCurrentFocus" in x)
   active=any(v.pkg in x for x in resumed.splitlines() if "ResumedActivity" in x)
   if fg and active and all(len(x)==1 for x in t.values()):return root
   if launcher_anr(root,foreground):
    assert not launcher_closed, "Specific Pixel Launcher ANR returned after one bounded dismissal"
    # This branch runs ONLY on the previously proven disposable API35 emulator.
    # Do not suppress app ANRs or close any other app/dialog.
    raw_snapshot("pixel-launcher-anr-before")
    buttons=[n for n in root.iter("node") if n.get("package")=="android" and n.get("resource-id")=="android:id/aerr_close" and n.get("clickable")=="true" and v.visible(n)]
    if len(buttons)==1:
     v.shell("input","tap",*v.center(buttons[0]))
    else:
     # Only the exact foreign Launcher is allowed after the verified ANR.
     v.shell("am","force-stop","com.google.android.apps.nexuslauncher")
    launcher_closed=True
    time.sleep(.5);raw_snapshot("pixel-launcher-anr-after")
    v.shell("am","start","-W","-n",v.pkg+"/.MainActivity")
    deadline=max(deadline,time.monotonic()+20)
    continue
   # Only accept a known Android runtime permission prompt on this fresh emulator.
   if any("permissioncontroller" in n.get("package","").lower() for n in root.iter("node")):
    ns=[n for n in v.matches(root,("Разрешить","Allow","Во время использования приложения","While using the app")) if "permissioncontroller" in n.get("package","").lower()]
    if ns:v.shell("input","tap",*v.center(ns[0]))
  except (AssertionError,sp.SubprocessError) as e:
   last=str(e)
   if launcher_closed and "Pixel Launcher ANR returned" in last:raise
  time.sleep(.5)
 raise AssertionError("MainActivity root tags not reached: "+str(last))
def startup():
 exact_frame()
 try:
  root=wait_launch();v.snap("startup-hub",observed=root)
 finally:raw_snapshot("startup-proof")
def parse_visible_bottom_nav(lines):
 candidates=[]
 for s in lines:
  if not re.search(r"navigationBars",s,re.I) or not re.search(r"(?:mVisible|visible)\s*=\s*true",s,re.I):continue
  m=re.search(r"(?:mFrame|frame)\s*=\s*\[\s*(\d+)\s*,\s*(\d+)\s*\]\s*\[\s*(\d+)\s*,\s*(\d+)\s*\]",s,re.I)
  if m:
   l,t,r,b=map(int,m.groups())
   if l==0 and r==W and b==H and 48<=b-t<=250:candidates.append((l,t,r,b))
 return min(candidates,key=lambda x:x[1]) if candidates else None

def nav_insets(label):
 # Secure navigation_mode may lag the actual system overlay/InsetsState.
 # Require enabled three-button overlay and real visible nav source geometry.
 for _ in range(6):
  mode=v.shell("settings","get","secure","navigation_mode")
  overlay=v.shell("cmd","overlay","list","--user","0")
  displays=v.shell("dumpsys","window","displays")
  windows=v.shell("dumpsys","window","windows")
  lines=[s.strip() for s in (displays+"\n"+windows).splitlines() if re.search(r"navigationBars|NavigationBar|mInsetsState",s,re.I)]
  active=any("[x]" in s and "navbar.threebutton" in s for s in overlay.splitlines())
  frame=parse_visible_bottom_nav(lines)
  # If settings telemetry is stale, a real 36dp+ bottom bar with the active
  # three-button overlay is required; retain the actual screenshot for visual
  # verification of Back/Home/Recents, not a synthetic nav geometry assumption.
  proven=active and frame is not None and (mode=="0" or frame[3]-frame[1]>=int(36*density/160+.5))
  (out/("navigation-insets-"+label+".json")).write_text(json.dumps({"mode":mode,"overlay":[s for s in overlay.splitlines() if "navbar" in s],"frames":lines[:120],"actualBottomFrame":frame,"proven":proven},indent=2))
  if proven:
   raw_snapshot("real-three-button-"+label)
   return frame
  time.sleep(.5)
 raw_snapshot("navigation-insets-unproven-"+label)
 raise AssertionError("real three-button system navigation/inset not proven")
def fixture():
 rng=random.Random(741);w,h=896,1024
 def chunk(n,d):return struct.pack(">I",len(d))+n+d+struct.pack(">I",zlib.crc32(n+d)&0xffffffff)
 rows=b"".join(b"\0"+rng.randbytes(w*3) for y in range(h))
 payload=b"\x89PNG\r\n\x1a\n"+chunk(b"IHDR",struct.pack(">IIBBBBB",w,h,8,2,0,0,0))+chunk(b"IDAT",zlib.compress(rows))+chunk(b"IEND",b"")
 with tempfile.TemporaryDirectory(prefix="phone-final-png-") as tmp:
  p=Path(tmp)/name;p.write_bytes(payload)
  v.shell("mkdir","-p",str(Path(path).parent));v.cmd(["adb","push",str(p),path],limit=20)
 b=v.cmd(["adb","exec-out","cat",path],limit=20);assert b==payload
 v.shell("am","broadcast","-a","android.intent.action.MEDIA_SCANNER_SCAN_FILE","-d","file://"+path)
 (out/"fixture.json").write_text(json.dumps({"path":path,"bytes":len(b),"sha256":hashlib.sha256(b).hexdigest()}))
def verify_fixture():
 m=json.loads((out/"fixture.json").read_text())
 b=v.cmd(["adb","exec-out","cat",path],limit=20)
 assert len(b)==m["bytes"] and hashlib.sha256(b).hexdigest()==m["sha256"]
def capture(n,r=None):
 v.snap(n,observed=r)
 assert (v.images[-1]["width"],v.images[-1]["height"])==(W,H)
def one(r,x,action=False):
 nodes=v.matches(r,x);assert len(nodes)==1,(x,"missing/duplicate",len(nodes))
 n=v.target_for(r,nodes[0]) if action else nodes[0]
 if action:assert n.get("clickable")=="true" or n.get("checkable")=="true",(x,"not actionable")
 return n
def settings_root():
 r=v.ui();t=tabs(r)
 if not all(t.values()):r=wait_launch();t=tabs(r)
 if t["SETTINGS"][0].get("selected")!="true":v.nav("Настройки")
 return v.wait("@nexus_settings_app")[0]
def settings():
 r=settings_root();capture("settings-categories-bottom",r)
 names=("app","storage","security","appearance");b={n:v.bounds(one(r,"@nexus_settings_"+n)) for n in names}
 nav=min(v.bounds(n)[1] for ns in tabs(r).values() for n in ns)
 det=max(v.bounds(one(r,l))[3] for l in ("Версия и обновления","Резервные копии"))
 a,c,d,e=[b[x] for x in names]
 assert max(a[1],c[1])<min(a[3],c[3]) and max(d[1],e[1])<min(d[3],e[3]) and max(a[3],c[3])<=min(d[1],e[1])+2,(b,"not two rows")
 assert a[2]<=c[0]+2 and d[2]<=e[0]+2,(b,"not two columns")
 assert det<=min(x[1] for x in b.values()) and max(x[3] for x in b.values())<=nav and max(x[3] for x in b.values())>=H*.68,(b,det,nav,"categories not bottom below detail")
 (out/"settings-geometry.json").write_text(json.dumps({"categories":b,"detailBottom":det,"hubNavTop":nav}))
 v.activate("@nexus_settings_appearance");r,_=v.wait("~Deep Ocean");capture("fresh-default-deep-ocean",r)
 # The visible current theme subtitle is direct state, not inferred from background pixels.
 assert v.matches(r,"Цветовая тема"),"actual theme setting missing"
def analyzer():
 settings_root()
 v.activate("@nexus_settings_storage");v.activate("Анализ памяти")
 v.wait("Анализ памяти");deadline=time.monotonic()+20
 while time.monotonic()<deadline:
  r=v.ui()
  if v.matches(r,"Крупные") or v.matches(r,"~Крупные файлы"):break
  time.sleep(.45)
 # Real scan is automatic; ordinary touch to the actual tab, scrolling only if needed.
 v.activate("Крупные");r,_=v.wait(name,attempts=8)
 row=v.target_for(r,one(r,name))
 checks=[n for n in row.iter("node") if n.get("checkable")=="true" and v.visible(n)]
 assert len(checks)==1,"actual analyzer file checkbox missing/ambiguous"
 v.shell("input","tap",*v.center(checks[0]));r,_=v.wait("1 выбрано")
 capture("analyzer-one-selected-threebutton",r)
 nb=nav_insets("analyzer")
 boxes={}
 for label in ("Снять","Удалить"):
  control=one(r,label,True);bb=v.bounds(control);boxes[label]=bb
  assert 0<=bb[0]<bb[2]<=W and 0<=bb[1]<bb[3]<=nb[1] and bb[3]-bb[1]>=dp(40),(label,bb,nb,"overlaps/clips system nav")
 counter=v.bounds(one(r,"1 выбрано"));assert counter[3]<=nb[1]
 (out/"analyzer-geometry.json").write_text(json.dumps({"actualSystemNav":nb,"actions":boxes,"selectedCounter":counter},ensure_ascii=False))
 # No delete/modify operation. Ordinary clear selection.
 v.activate("Снять");v.wait(name)
def dp(x):return int(x*density/160+.5)
def media():
 # Reuse the same genuine file in Analyzer's real open route; no extra fixtures,
 # no MediaStore mock, no test-only deep link into the app.
 r=v.ui();assert v.matches(r,"Анализ памяти"),"Analyzer prior route unavailable"
 v.activate(name)
 # Existing tv-media-surface belongs only to the TV focus layer. On phone prove
 # the actual viewer route via the visible filename and real viewer-specific controls.
 deadline=time.monotonic()+10
 while time.monotonic()<deadline:
  r=v.ui()
  ready=(v.matches(r,name) and not v.matches(r,"Анализ памяти")
         and v.matches(r,"Назад") and v.matches(r,("Сведения","Поделиться","Полный экран","В корзину","Ещё")))
  if ready:break
  time.sleep(.25)
 assert ready,"actual phone image viewer not proved"
 capture("actual-image-viewer-before-drag",r)
 # The portrait fixture is shown by the full-screen media pager at x=center.
 # Drag inside the image (not the toolbar, navigation edge or status bar).
 x=W//2;y=int(H*.31);y1=int(H*.75)
 v.shell("input","swipe",x,y,x,y1,"320");r,_=v.wait("Анализ памяти",attempts=6)
 assert v.matches(r,"Крупные файлы") or v.matches(r,name),"previous analyzer route not restored"
 capture("image-drag-returned-to-analyzer",r);verify_fixture()
def main():
 try:
  fixture();startup();nav_insets("startup")
 except Exception as e:
  raw_snapshot("precondition-failure");(out/"setup-failure.json").write_text(json.dumps({"error":str(e)}))
  return 1
 for fn in (settings,analyzer,media):v.check(fn)
 verify_fixture()
 return v.finish_manifest(diagnostic_only=True)
if __name__=="__main__":raise SystemExit(main())
