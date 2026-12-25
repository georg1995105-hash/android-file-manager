#!/usr/bin/env python3
"""Diagnostic-only identical touch checks on one disposable API35 phone before/after install -r."""
import hashlib,json,math,os,re,struct,subprocess as sp,sys,tempfile,time,uuid,xml.etree.ElementTree as ET,zlib
from pathlib import Path
out=Path(sys.argv[1]);phase=sys.argv[2];plan=sys.argv[3]
assert phase in ("old","new","fixtures")
sys.path.insert(0,str(Path(__file__).resolve().parents[1]/"nexus-qa"))
sys.argv=[sys.argv[0],"phone",str(out)]
import visual as v
out.mkdir(parents=True,exist_ok=True)
events=v.events
W,H=1080,2400
density=420
prefix="NexusRecentSmoke-"
names={"doc":prefix+"Report-long-name.txt","apk":prefix+"Original-signed.apk","photo":prefix+"Landscape-photograph.png","video":prefix+"Short-video.mp4"}
order=("doc","apk","photo","video")
seedfile=out.parent/"fixture-proof.json"
def sha(b):return hashlib.sha256(b).hexdigest()
def effective_setting(raw, stem, pattern):
 # wm omits "Override" when requested density/size equals the physical panel.
 values = re.findall(r"(?m)^(Physical|Override) "+stem+r":\s*("+pattern+r")\s*$", raw)
 return dict(values).get("Override", dict(values).get("Physical"))

def guard():
 assert v.cmd(["adb","get-serialno"]).decode().strip().startswith("emulator-")
 assert v.shell("getprop","ro.build.version.sdk")=="35"
 assert "1" in (v.shell("getprop","ro.kernel.qemu"),v.shell("getprop","ro.boot.qemu"))
 # Permit Android's equivalent exact effective geometry, not only one spelling.
 state={}
 for _ in range(10):
  dr=v.shell("wm","density");sr=v.shell("wm","size")
  state={"phase":phase,"densityRaw":dr,"sizeRaw":sr,
         "effectiveDensity":effective_setting(dr,"density",r"[0-9]+"),
         "effectiveSize":effective_setting(sr,"size",r"[0-9]+x[0-9]+")}
  (out/"device-geometry.json").write_text(json.dumps(state,indent=2))
  if state["effectiveDensity"]==str(density) and state["effectiveSize"]==f"{W}x{H}":break
  time.sleep(.25)
 assert state["effectiveDensity"]==str(density) and state["effectiveSize"]==f"{W}x{H}", ("actual device geometry differs",state)
guard()
def fresh_ui():
 last=None
 for _ in range(3):
  p="/data/local/tmp/nexus-phone-ab-"+uuid.uuid4().hex+".xml"
  try:
   status=v.shell("uiautomator","dump",p)
   if "error:" in status.lower():raise ValueError(status[-150:])
   r=ET.fromstring(v.cmd(["adb","exec-out","cat",p],limit=20))
   if r.tag!="hierarchy" or r.find(".//node") is None:raise ValueError("empty hierarchy")
   return r
  except (OSError,ValueError,ET.ParseError,sp.SubprocessError) as e:
   last=e
  finally:v.cmd(["adb","shell","rm","-f",p],check=False)
  time.sleep(.15)
 raise AssertionError("fresh phone XML unavailable: "+str(last))
v._non_tv_ui=fresh_ui
def photo():
 w,h=96,68
 def chunk(n,d):return struct.pack(">I",len(d))+n+d+struct.pack(">I",zlib.crc32(n+d)&0xffffffff)
 rows=b"".join(b"\0"+b"".join(bytes((40+x,80+y,103+((x+3*y)%80))) for x in range(w)) for y in range(h))
 return b"\x89PNG\r\n\x1a\n"+chunk(b"IHDR",struct.pack(">IIBBBBB",w,h,8,2,0,0,0))+chunk(b"IDAT",zlib.compress(rows))+chunk(b"IEND",b"")
def scanner():
 raw=v.shell("content","query","--uri","content://media/external/file","--projection","_id:_display_name:mime_type:_size")
 return [r for r in raw.splitlines() if prefix in r]
def fixtures():
 apk=Path(os.environ["RUNNER_TEMP"])/"nexus-old.apk"
 payloads={"apk":apk.read_bytes(),"doc":b"Nexus test report.\n"*39,"photo":photo(),"video":(Path(__file__).resolve().parents[1]/"nexus-qa/fixtures/silent-h264.mp4").read_bytes()}
 roots={"apk":"Download","doc":"Download","photo":"DCIM","video":"Movies"}
 proof={}
 with tempfile.TemporaryDirectory(prefix="phone-ab-media-") as tmp:
  for k in order:
   n=names[k];buf=payloads[k];p="/storage/emulated/0/"+roots[k]+"/NexusRecentSmoke/"+n
   f=Path(tmp)/n;f.write_bytes(buf)
   v.shell("mkdir","-p",str(Path(p).parent));v.cmd(["adb","push",str(f),p],limit=20)
   actual=v.cmd(["adb","exec-out","cat",p],limit=20);assert actual==buf
   proof[k]={"name":n,"path":p,"size":len(buf),"sha256":sha(buf)}
   v.shell("am","broadcast","-a","android.intent.action.MEDIA_SCANNER_SCAN_FILE","-d","file://"+p)
 for _ in range(16):
  rows=scanner()
  if all(any(names[k] in s for s in rows) for k in order):break
  time.sleep(.4)
 for k in order:
  proof[k]["indexRows"]=[r for r in rows if names[k] in r]
  assert proof[k]["indexRows"],("environment: real MediaStore row missing",names[k])
 assert proof["apk"]["sha256"]==os.environ["OLD_APK_SHA"]
 seedfile.write_text(json.dumps(proof,indent=2));print("Actual seeded files + real index",[(k,p["size"],p["sha256"]) for k,p in proof.items()])
def verify_fixtures():
 proof=json.loads(seedfile.read_text());rows=scanner()
 for k in order:
  buf=v.cmd(["adb","exec-out","cat",proof[k]["path"]],limit=20)
  assert len(buf)==proof[k]["size"] and sha(buf)==proof[k]["sha256"],("fixture changed",k)
  assert any(names[k] in s for s in rows),("fixture index missing",k)
 return proof
def size_caption(n):
 units=("КБ","МБ","ГБ","ТБ","ПБ")
 if n<1000:return str(n)+" Б"
 val=n/1000.;i=0
 while val>=999.95 and i<len(units)-1:val/=1000;i+=1
 if val>=99.95:t=str(math.floor(val+.5))
 else:
  j=math.floor(val*10+.5);t=str(j//10) if j%10==0 else f"{j//10},{j%10}"
 return t+" "+units[i]
def snap(name,r=None):
 root=v.snap(name,observed=r)
 assert (v.images[-1]["width"],v.images[-1]["height"])==(W,H)
 return root
def root_selected(r=None):
 r=v.ui() if r is None else r
 values=[]
 for k in ("STORAGE","TRANSFER","LINKS","SETTINGS"):
  ns=v.matches(r,"@hub-tab-"+k)
  if not ns:continue
  assert len(ns)==1
  n=ns[0];assert n.get("focusable")=="true" or n.get("clickable")=="true",("inert tab",k)
  if n.get("selected")=="true":values.append(k)
 assert len(values)<=1
 return values[0] if values else None
def wait_tab(want,attempts=4):
 got=None
 for _ in range(attempts):
  r=v.ui();got=root_selected(r)
  if got==want:return r
  time.sleep(.2)
 raise AssertionError(f"selected root tab {got}, expected {want}")
def open_recent():
 v.launch()
 v.activate("Все недавние файлы");v.wait("~Недавние")
 r=v.ui();assert root_selected(r) is None
 # The actual Recent list may also contain emulator/system media. Use the genuine
 # filename filter so Select All's scope is exactly our same four real files.
 v.activate("Поиск")
 for _ in range(5):
  r=v.ui();ed=[n for n in r.iter("node") if n.get("class")=="android.widget.EditText" and v.visible(n)]
  if ed:break
  time.sleep(.2)
 assert ed,"Recent name filter editor not visible"
 v.shell("input","tap",*v.center(ed[0]));v.shell("input","text",prefix);time.sleep(.3)
 v.dismiss_ime_if_visible();time.sleep(.2)
 r=v.ui();assert any(prefix in t for n in r.iter("node") for t in v.words(n)),"filter lost during IME close"
 return r
def mode(which):
 r=v.ui();v.activate(("Вид: сетка","Вид: список"));time.sleep(.15)
 if which=="grid":v.activate("3");v.wait("Вид: сетка")
 else:v.activate(("Список","✓ Список"));v.wait("Вид: список")
def cell(root,k,proof,grid=True):
 # Both names and real byte-size captions are deterministic. Older media grid
 # intentionally hides filenames; resolve those cells by their unique size caption.
 ns=v.matches(root,names[k])
 if not ns and grid:ns=v.matches(root,size_caption(proof[k]["size"]))
 assert len(ns)==1,("missing/ambiguous real item",k,[v.words(n) for n in ns])
 n=v.target_for(root,ns[0]);assert n.get("clickable")=="true",("not actionable",k)
 l,t,r,b=v.bounds(n);assert 0<=l<r<=W and 0<=t<b<=H
 return n
def selection(root,expected,proof,grid=True):
 got=[]
 counts=[n for n in root.iter("node") if any(re.fullmatch(r"Выбрано: \d+",s) for s in v.words(n))]
 assert len(counts)==1,("no single selection toolbar",expected)
 count=int(next(s.split(": ")[1] for s in v.words(counts[0]) if s.startswith("Выбрано: ")))
 assert count==len(expected),(expected,count)
 for k in order:
  item=cell(root,k,proof,grid)
  selected=any(s=="Выбрано" for n in item.iter("node") for s in v.words(n))
  if selected:got.append(k)
  assert selected == (k in expected),("wrong cell check state",k,expected,selected)
 assert set(got)==set(expected),(got,expected)
 return root
def grid_proof(root,expected,proof):
 rows={}
 for k in order:
  n=cell(root,k,proof);bb=v.bounds(n)
  size=v.matches(root,size_caption(proof[k]["size"]))
  assert len(size)==1
  sz=v.bounds(size[0]);rows[k]={"selected":k in expected,"card":bb,"size":sz,"bottomGapPx":bb[3]-sz[3],"displayName":names[k]}
 assert all(r["bottomGapPx"]>=0 for r in rows.values()),"size extends beyond card"
 (out/"grid-selected-three-geometry.json").write_text(json.dumps(rows,ensure_ascii=False,indent=2))
def tap_cell(k,proof,long=False,grid=True):
 r=v.ui(); n=cell(r,k,proof,grid);x,y=v.center(n)
 if long:v.shell("input","swipe",x,y,x,y,"700")
 else:v.shell("input","tap",x,y)
 time.sleep(.25)
 return v.ui()
def wait_selection(expected,proof,grid=True,attempts=3):
 last=None
 for _ in range(attempts):
  r=v.ui()
  try:return selection(r,expected,proof,grid)
  except AssertionError as e:last=e;time.sleep(.25)
 raise AssertionError(str(last))
def selected_test():
 proof=verify_fixtures()
 open_recent()
 mode("list");r=v.ui()
 for k in order:cell(r,k,proof,False)
 snap("real-recent-list-initial",r)
 # Same expected path order and byte identities in both APKs.
 mode("grid");r=v.ui()
 for k in order:cell(r,k,proof)
 snap("real-recent-grid-initial",r)
 tap_cell("doc",proof,long=True);r=wait_selection({"doc"},proof);snap("grid-longpress-one",r)
 tap_cell("apk",proof);r=wait_selection({"doc","apk"},proof);snap("grid-tap-two",r)
 tap_cell("doc",proof);r=wait_selection({"apk"},proof);snap("grid-untap-first",r)
 tap_cell("photo",proof);r=wait_selection({"apk","photo"},proof)
 tap_cell("doc",proof);r=wait_selection({"apk","photo","doc"},proof)
 snap("grid-selected-three",r);grid_proof(r,{"apk","photo","doc"},proof)
 v.activate(("Выбрать все","Выделить всё","Выделить все"));r=wait_selection(set(order),proof);snap("grid-select-all-four",r)
 # Real recomposition (same scene, alternate list presentation).
 mode("list");r=wait_selection(set(order),proof,False);snap("list-selected-all",r)
 # Real MediaScanner refresh on existing unchanged bytes, not a row/state injection.
 v.shell("am","broadcast","-a","android.intent.action.MEDIA_SCANNER_SCAN_FILE","-d","file://"+proof["photo"]["path"])
 time.sleep(.6);r=wait_selection(set(order),proof,False);snap("list-after-file-index-refresh",r)
 v.key(3);time.sleep(.4);v.shell("am","start","-W","-n",v.pkg+"/.MainActivity")
 r=wait_selection(set(order),proof,False);snap("list-after-focus-return",r)
 v.activate("Отменить выбор");r=v.ui();assert not any("Выбрано: " in s for n in r.iter("node") for s in v.words(n))
 verify_fixtures()
def goto(name):
 v.launch();v.nav(name)
 tab={"Настройки":"SETTINGS","Передача":"TRANSFER","Ссылки":"LINKS","Хранилище":"STORAGE"}[name]
 return wait_tab(tab)
def blank_y(root):
 # Real empty area on Settings, far from navigation and screen edges. No tap on external content.
 boxes=[v.bounds(n) for n in root.iter("node") if n.get("clickable")=="true" and v.visible(n)]
 for y in (int(H*.64),int(H*.70),int(H*.76),int(H*.80)):
  if all(not (t<=y<=b and l<=W*.86 and r>=W*.14) for l,t,r,b in boxes):return y
 raise AssertionError("no verified empty touch strip")
def dp(x):return int(x*density/160+.5)
def swipe(x,y,x1,y1,ms=260):
 assert all(0<=a<b for a,b in ((x,W),(x1,W),(y,H),(y1,H)))
 v.shell("input","swipe",x,y,x1,y1,str(ms));time.sleep(.45)
def short_swipe():
 r=goto("Настройки");y=blank_y(r);x=W//2
 swipe(x,y,x+dp(48),y,240)
 snap("right-short-48dp-expected-links",wait_tab("LINKS"))
def slow_and_reverse():
 r=goto("Настройки");y=blank_y(r);x=W//2
 swipe(x,y,x+dp(70),y,700)
 snap("right-slow-70dp-expected-links",wait_tab("LINKS"))
 # No saved links were seeded here; ordinary reverse starts from genuine empty room.
 r=v.ui();y=blank_y(r)
 swipe(int(W*.75),y,int(W*.26),y,230)
 snap("left-reverse-expected-settings",wait_tab("SETTINGS"))
def clickable_swipe():
 r=goto("Хранилище");nodes=v.matches(r,"@nexus-storage-memory");assert len(nodes)==1
 n=v.target_for(r,nodes[0]);assert n.get("clickable")=="true"
 x,y=v.center(n);l,t,r0,b=v.bounds(n)
 start=max(x,min(r0-dp(12),int(W*.78)));end=max(dp(30),start-dp(150))
 assert start>end+dp(60) and l<=start<r0
 swipe(start,y,end,y,260)
 snap("left-from-active-storage-card-expected-transfer",wait_tab("TRANSFER"))
def guard_gestures():
 r=goto("Настройки");y=blank_y(r);x=W//2
 v.shell("input","tap",x,y);time.sleep(.2);wait_tab("SETTINGS")
 swipe(x,y,x,y-dp(92),260);snap("vertical-not-root-nav",wait_tab("SETTINGS"))
 # Edge swipe is reserved for Android Back: staying here or returning to Home is valid,
 # but incorrectly switching to the adjacent Links tab is not.
 r=goto("Настройки");y=blank_y(r);swipe(3,y,dp(95),y,220);r=v.ui()
 assert root_selected(r) in ("SETTINGS","STORAGE",None),("edge swipe selected unexpected root",root_selected(r))
 snap("edge-system-reserved",r)
def nested_guard():
 open_recent();r=v.ui()
 assert root_selected(r) is None
 # From a verified blank lower region, swipe horizontally in the nested Recent view.
 y=blank_y(r);swipe(int(W*.78),y,int(W*.24),y,260)
 r=v.ui();assert root_selected(r) is None and v.matches(r,"~Недавние"),"nested Recent escaped to root swipe"
 snap("nested-recent-swipe-stays-in-recent",r)

volume_file="NexusAbVolumeProof.txt"
volume_payload=b"Disposable real removable-volume read proof.\n"
volume_link="NexusAbSavedLink-Persisted"
volume_path=out.parent/"volume-proof.json"
def mounted_volumes():
 lines=v.shell("sm","list-volumes","public").splitlines()
 return sorted(set(m.group(1) for l in lines for m in [re.match(r"^public:[0-9,]+ mounted ([A-Za-z0-9-]+)\s*$",l)] if m))
def seed_volume_and_link():
 # Existing real Android volume or exactly one new shell/StorageManager virtual disk.
 # Never partition a disk which existed before this test.
 vv=mounted_volumes();note=None
 if not vv:
  old=set(re.findall(r"(?m)^disk:[0-9,]+",v.shell("sm","list-disks")))
  try:
   v.shell("sm","set-virtual-disk","true")
   new=set()
   for _ in range(8):
    new=set(re.findall(r"(?m)^disk:[0-9,]+",v.shell("sm","list-disks")))-old
    if new:break
    time.sleep(.5)
   assert len(new)==1,"no new unique virtual disk"
   disk=next(iter(new));assert disk not in old
   v.shell("sm","partition",disk,"public")
   for _ in range(12):
    vv=mounted_volumes()
    if vv:break
    time.sleep(.5)
  except (sp.SubprocessError,AssertionError) as e:note=str(e)[-180:]
 proof={"supported":bool(vv),"mounted":bool(vv),"volumes":vv,"note":note}
 if vv:
  u=vv[0];assert re.fullmatch(r"[A-Za-z0-9-]+",u)
  path="/storage/"+u+"/"+volume_file
  # The fixture occupies the actual mounted filesystem and is never an invented UI label.
  try:
   with tempfile.TemporaryDirectory(prefix="phone-ab-sd-file-") as tmp:
    f=Path(tmp)/volume_file;f.write_bytes(volume_payload)
    v.cmd(["adb","push",str(f),path],limit=20)
   actual=v.cmd(["adb","exec-out","cat",path],limit=20);assert actual==volume_payload
   proof.update(path=path,uuid=u,sha256=sha(actual),size=len(actual))
  except (sp.SubprocessError,AssertionError) as e:
   proof.update(supported=False,note="Actual mounted volume but test marker could not be written/read: "+str(e)[-140:])
 (out.parent/"volume-proof.json").write_text(json.dumps(proof,indent=2))
 v.launch();v.nav("Ссылки")
 v.create_link_touch("https://example.invalid/nexus-ab-persisted",volume_link)
 v.wait(volume_link)
 v.nav("Хранилище")
def volume_bytes():
 p=json.loads(volume_path.read_text())
 if p["supported"]:
  assert p["uuid"] in mounted_volumes(),"actual mounted volume disappeared"
  b=v.cmd(["adb","exec-out","cat",p["path"]],limit=20)
  assert len(b)==p["size"] and sha(b)==p["sha256"]
 return p
def dashboard_labels():
 # Review actual first and bottom screenshots, plus every traversed viewport.
 v.launch();r=wait_tab("STORAGE")
 hit={"savedLinks":False,"savedLinkItem":False,"sdCard":False};rows=[]
 seen=None;bottom=False
 for i in range(6):
  r=v.ui();assert root_selected(r)=="STORAGE"
  labels=[s for n in r.iter("node") for s in v.words(n)]
  now={"savedLinks":bool(v.matches(r,"Сохранённые ссылки")),"savedLinkItem":bool(v.matches(r,volume_link)),
       "sdCard":bool(v.matches(r,("Внешний накопитель","Только чтение","Virtual SD card","Карта памяти","SD-карта")))}
  for key,val in now.items():hit[key]|=val
  rows.append(now)
  if i==0:snap("volume-dashboard-first",r)
  if (now["savedLinks"] or now["sdCard"]) and not (any(e.get("name")=="volume-dashboard-existing-groups" for e in v.images)):snap("volume-dashboard-existing-groups",r)
  sig=[(s,v.bounds(n)) for n in r.iter("node") for s in v.words(n)]
  if sig==seen:bottom=True;break
  seen=sig
  area=next((n for n in r.iter("node") if n.get("scrollable")=="true" and v.visible(n)),None)
  if area is None:bottom=True;break
  l,t,r0,b=v.bounds(area)
  assert b>t+dp(80)
  x=(l+r0)//2;y=int(t+(b-t)*.78);y1=int(t+(b-t)*.23)
  swipe(x,y,x,y1,280)
 assert bottom,"dashboard end not reached with actual vertical scrolling; cannot prove absence"
 snap("volume-dashboard-end",r)
 (out/"volume-dashboard-presence.json").write_text(json.dumps({"seen":hit,"testedViewports":rows,"endReached":bottom},indent=2))
 return hit
def volume_route():
 p=volume_bytes()
 hit=dashboard_labels()
 if phase=="old":
  assert hit["savedLinks"] and hit["savedLinkItem"],("old dashboard did not show real saved-link group",hit)
  if p["mounted"]:assert hit["sdCard"],("old dashboard did not show existing real SD",hit)
  else:v.issues.append("Disposable emulator had no real mounted SD; old/new volume scenario NOT tested.")
  return
 assert not any(hit.values()),("removed home groups are still visible",hit)
 # Removing the home preview must not delete the user's actual saved link.
 v.nav("Ссылки");r,_=v.wait(volume_link);snap("saved-link-preserved-in-links",r)
 v.nav("Хранилище")
 if not p["supported"]:
  v.issues.append("Disposable emulator could not create/mount real virtual SD; actual volume navigation NOT tested.")
  return
 v.activate("@nexus-storage-memory");v.wait("@nexus-browser-volumes",attempts=8)
 v.activate("@nexus-browser-volumes");r,_=v.wait("Накопители")
 snap("volume-real-selector",r)
 path="/storage/"+p["uuid"]
 # Real selector explicitly contains the mounted absolute path. Its unique
 # actionable row is matched by tag, not a guessed visual position.
 targets=[n for n in r.iter("node") if n.get("resource-id","").split("/")[-1].startswith("nexus-browser-mounted-volume-") and any(path in s for q in n.iter("node") for s in v.words(q))]
 assert len(targets)==1,("missing exact mounted path in chooser",path)
 tag="@"+targets[0].get("resource-id","").split("/")[-1]
 v.activate(tag)
 r,_=v.wait(volume_file,attempts=8);snap("volume-real-file-in-browser",r)
 # The UI opened our real removable filesystem (not the same filename on primary).
 assert not root_selected(r), "volume browser unexpectedly navigated to root tabs"
 assert any(("/storage/"+p["uuid"]) in s for n in r.iter("node") for s in v.words(n)), "Browser doesn't show exact mounted root path"
 volume_bytes()
 v.key(4);r,_=v.wait("@nexus-browser-volumes",attempts=8);snap("volume-return",r)
 assert not v.matches(r,volume_file),"Back did not leave SD root"
 volume_bytes()

def main():
 if phase=="fixtures":fixtures();seed_volume_and_link();return 0
 proof=verify_fixtures()
 for fn in (selected_test,short_swipe,slow_and_reverse,clickable_swipe,guard_gestures,nested_guard,volume_route):v.check(fn)
 # An old failure is a result, not a reason to clear/reinstall. Driver preserves
 # the same fixture bytes and the same installation, and installs the new APK -r.
 verify_fixtures();vp=volume_bytes()
 (out/"diagnostic-phase.json").write_text(json.dumps({"phase":phase,"diagnosticOnly":True,"source":os.environ["NEXUS_SOURCE_SHA"],"apk":os.environ["NEXUS_APK_SHA"],"sameFixtureSHA":{k:x["sha256"] for k,x in proof.items()},"actualVolume":vp},indent=2))
 return v.finish_manifest(diagnostic_only=True)
if __name__=="__main__":raise SystemExit(main())
