#!/usr/bin/env python3
"""Diagnostic-only, real installed signed candidate on disposable landscape Android tablet."""
import hashlib, importlib, json, os, re, shlex, struct, tempfile, time, urllib.parse, urllib.request, uuid, xml.etree.ElementTree as ET, zlib
from pathlib import Path
import subprocess as sp
import sys
out=Path(sys.argv[1])
sys.path.insert(0,str(Path(__file__).resolve().parents[1]/"nexus-qa"))
sys.argv=[sys.argv[0],"tablet-landscape",str(out)]
import visual as v
out.mkdir(parents=True,exist_ok=True)
events=v.events
receipt={"diagnosticOnly":True,"geometry":"1280x800/200dpi approximates owner tablet","physicalOwnerDevice":False}
def verify_qemu():
 s=v.shell
 assert v.cmd(["adb","get-serialno"]).decode().strip().startswith("emulator-")
 assert s("getprop","ro.build.version.sdk")=="35"
 assert "1" in (s("getprop","ro.kernel.qemu"),s("getprop","ro.boot.qemu"))
verify_qemu()
# Replace only this isolated diagnostic's capture wrapper; normal acceptance untouched.
def fresh_ui():
 last=None
 for _ in range(3):
  p="/data/local/tmp/nexus-tablet-smoke-"+uuid.uuid4().hex+".xml"
  try:
   status=v.shell("uiautomator","dump",p)
   if "error:" in status.lower():raise ValueError(status[-150:])
   root=ET.fromstring(v.cmd(["adb","exec-out","cat",p],limit=20))
   if root.tag!="hierarchy" or root.find(".//node") is None:raise ValueError("empty live hierarchy")
   return root
  except (OSError,ValueError,ET.ParseError,sp.SubprocessError) as e:
   last=e
  finally:
   v.cmd(["adb","shell","rm","-f",p],check=False)
  time.sleep(.2)
 raise AssertionError("fresh tablet window unavailable: "+str(last))
v._non_tv_ui=fresh_ui

def sha(buf):return hashlib.sha256(buf).hexdigest()
def png_fixture():
 w,h=96,68
 def chunk(name,data):return struct.pack(">I",len(data))+name+data+struct.pack(">I",zlib.crc32(name+data)&0xffffffff)
 rows=b"".join(b"\0"+b"".join(bytes((40+x,80+y,103+((x+3*y)%80))) for x in range(w)) for y in range(h))
 return b"\x89PNG\r\n\x1a\n"+chunk(b"IHDR",struct.pack(">IIBBBBB",w,h,8,2,0,0,0))+chunk(b"IDAT",zlib.compress(rows))+chunk(b"IEND",b"")
prefix="NexusTabletSmoke-"
media=[(prefix+"Very-Long-Holiday-Photograph-For-Real-Recent-Card.png",png_fixture(),"DCIM"),(prefix+"Short-Real-Video.mp4",(Path(__file__).resolve().parents[1]/"nexus-qa/fixtures/silent-h264.mp4").read_bytes(),"Movies")]
zero=(prefix+"Very-Long-Report-With-Zero-Bytes.txt",b"","Download")
seeded=media+[zero]
links=[prefix+"A-Very-Long-Legal-Link-Name",prefix+"SecondLink"]
sd_uuids=[]
def mounted_sd():
 return sorted(set(re.findall(r"(?m)^\s*public:[0-9,]+ mounted ([A-Za-z0-9-]+)\s*$",v.shell("sm","list-volumes","public"))))
def actual_sd():
 # Standard Android StorageManager/Vold virtual removable disk only. Never partition a disk that existed.
 before=mounted_sd()
 if before:sd_uuids.extend(before)
 old=set(re.findall(r"(?m)^disk:[0-9,]+",v.shell("sm","list-disks")))
 try:
  if sd_uuids:raise RuntimeError("already mounted public volume; no partition")
  v.shell("sm","set-virtual-disk","true")
  now=set()
  for _ in range(8):
   now=set(re.findall(r"(?m)^disk:[0-9,]+",v.shell("sm","list-disks")))-old
   if now:break
   time.sleep(.5)
  if len(now)!=1:
   raise RuntimeError("no one uniquely created virtual removable disk")
  disk=next(iter(now))
  assert not before and disk not in old
  v.shell("sm","partition",disk,"public")
  for _ in range(12):
   vols=mounted_sd()
   if vols:sd_uuids.extend(vols);break
   time.sleep(.5)
 except (sp.SubprocessError,RuntimeError) as e:
  receipt["sdSetupNote"]=str(e)[-180:]
 if not sd_uuids:
  v.issues.append("Emulator did not provide a real mounted removable SD volume; SD visibility NOT tested.")
 else:
  for u in sd_uuids:
   assert re.fullmatch(r"[A-Za-z0-9-]+",u)
   v.shell("ls","-d","/storage/"+u)
 receipt["actualMountedRemovableVolumes"]=sd_uuids
 (out/"volumes.txt").write_text(v.shell("sm","list-volumes","all")+"\n",encoding="utf-8")

def scanner_rows():
 s=v.shell("content","query","--uri","content://media/external/file","--projection","_id:_display_name:mime_type:_size")
 return [line for line in s.splitlines() if prefix in line]
def fixture():
 actual_sd()
 proof=[]
 with tempfile.TemporaryDirectory(prefix="nexus-tablet-media-") as tmp:
  for name,payload,group in seeded:
   path="/storage/emulated/0/"+group+"/NexusTabletSmoke/"+name
   v.shell("mkdir","-p",str(Path(path).parent))
   local=Path(tmp)/name;local.write_bytes(payload)
   v.cmd(["adb","push",str(local),path],limit=15)
   actual=v.cmd(["adb","exec-out","cat",path],limit=15)
   assert actual==payload,(name,"actual file bytes differ")
   proof.append({"name":name,"size":len(actual),"sha256":sha(actual),"path":path})
   v.shell("am","broadcast","-a","android.intent.action.MEDIA_SCANNER_SCAN_FILE","-d","file://"+path)
  # Wait for the real Android index, not a synthetic row or app state injection.
  for _ in range(14):
   rows=scanner_rows()
   if all(any(name in row for row in rows) for name,_,_ in seeded):break
   time.sleep(.4)
  for name,_,_ in media:assert any(name in r and ("image/" in r or "video/" in r) for r in rows),"real media not registered: "+name
  for x in proof:x["indexRows"]=[s for s in rows if x["name"] in s]
  receipt["fixtures"]=proof
  (out/"fixture-proof.json").write_text(json.dumps(proof,indent=2))
  if not any(zero[0] in r for r in rows):v.issues.append("Zero-byte document exists with verified bytes, but Android MediaStore did not index it; no claim of its presence in dashboard.")
 v.launch();v.nav("Ссылки")
 for title in links:v.create_link_touch("https://example.invalid/"+title.lower(),title)
 v.nav("Хранилище")
def match_one(root,opts,action=False):
 nodes=v.matches(root,opts)
 assert len(nodes)>=1,("missing visible live node",opts)
 n=nodes[0]; box=v.bounds(v.target_for(root,n) if action else n)
 if action:assert v.target_for(root,n).get("clickable")=="true",("not an actionable control",opts)
 l,t,r,b=box; assert (0<=l<r<=1280 and 0<=t<b<=800),("clipping",opts,box)
 if action:assert b-t>=40*200/160,("clipped or too small control",opts,box)
 return list(box)
def initial_tabs(root):
 tabs={tag:match_one(root,"@hub-tab-"+tag,True) for tag in ("STORAGE","TRANSFER","LINKS","SETTINGS")}
 assert max(b for l,t,r,b in tabs.values())<800*.30 and min(b for l,t,r,b in tabs.values())>max(t for l,t,r,b in tabs.values()),tabs
 items=list(tabs.values())
 assert all(a[2]<=b[0]+2 for a,b in zip(items,items[1:])),tabs
 return tabs
def check_frame(name,root):
 v.snap(name,observed=root)
 w,h=v.images[-1]["width"],v.images[-1]["height"]
 assert (w,h)==(1280,800),("unexpected actual PNG dimensions",w,h)
def storage():
 # Wait for actual asynchronous MediaStore, link repo, storage stats and previews;
 # no scroll or synthetic app-populated data is allowed before this capture.
 needed=("Внутренняя память","Сохранённые ссылки","Недавние файлы","Все недавние файлы")
 root=None
 for _ in range(5):
  root=v.ui()
  if all(v.matches(root,n) for n in needed) and all(v.matches(root,n) for n in links):break
  time.sleep(.5)
 check_frame("filled-dashboard-1280x800",root)
 result={"tabs":initial_tabs(root)}
 for name in ("@nexus-storage-memory","@nexus-storage-send","@nexus-storage-received","@nexus-storage-cloud"):
  result[name]=match_one(root,name,True)
 for name in ("~Заполнено:","Внутренняя память","Недавние файлы","Сохранённые ссылки","Все недавние файлы",*links):
  result[name]=match_one(root,name,name=="Все недавние файлы")
 shown={name:match_one(root,name) for name,_,_ in media}
 result["actualRecentFixtures"]=shown
 zero_index=next(x for x in receipt["fixtures"] if x["name"]==zero[0])["indexRows"]
 if zero_index:result[zero[0]]=match_one(root,zero[0])
 if sd_uuids:
  # Description may be supplied by system volume label; the existing real card
  # additionally shows the external/read-only role. Do not invent a neutral SD card.
  result["actualSdCard"]=match_one(root,("Внешний накопитель","Только чтение","SD-карта","Карта памяти","SD card"),True)
 (out/"dashboard-geometry.json").write_text(json.dumps(result,ensure_ascii=False,indent=2))
def transfer():
 v.nav("Передача")
 root,_=v.wait(("Включить передачу","Остановить передачу"))
 if v.matches(root,"Включить передачу"):v.activate("Включить передачу")
 root,_=v.wait("QR подключения",attempts=8)
 # A single untouched viewport must contain all requested genuine controls.
 check_frame("receiving-qr-send-security-1280x800",root)
 result={"tabs":initial_tabs(root)}
 for n in ("Приём файлов","Приём включён","QR подключения","Остановить передачу","Выбрать файлы","Полученные файлы","Сведения о безопасности","Забыть устройства"):
  result[n]=match_one(root,n,n in ("Остановить передачу","Выбрать файлы","Полученные файлы","Сведения о безопасности","Забыть устройства"))
 urls=[url for n in root.iter("node") for t in v.words(n) for url in re.findall(r"https?://[^\s;,]+",t)]
 qrbox=tuple(result["QR подключения"])
 rt=os.environ["RUNNER_TEMP"]
 qr=v.cmd(["java","-cp",rt+os.pathsep+rt+"/nexus-zxing.jar","ReadQr",str(out/"receiving-qr-send-security-1280x800.png"),*map(str,qrbox)],limit=12).decode().strip()
 assert qr.rstrip("/") in [x.rstrip("/") for x in urls],("QR differs from live visible address",qr)
 u=urllib.parse.urlparse(qr);assert u.scheme=="http" and u.hostname and u.port
 result["qrVisibleAddress"]=qr
 fwd=v.shell_forward(u.port)
 try:
  req=urllib.request.Request("http://127.0.0.1:"+fwd+"/",headers={"Host":u.netloc})
  with urllib.request.urlopen(req,timeout=8) as resp:
   assert resp.status==200 and "Выбрать файлы".encode() in resp.read(32768)
 finally:v.cmd(["adb","forward","--remove","tcp:"+fwd])
 result["liveLocalBrowser"]=True
 (out/"transfer-geometry.json").write_text(json.dumps(result,ensure_ascii=False,indent=2))
 # Prove forget action is the actual confirmation route, without revoking even
 # the isolated app's trusted identities; cancel through standard Back.
 v.activate("Забыть устройства");r,_=v.wait("Забыть все устройства?");check_frame("forget-confirm-cancel",r)
 v.activate("Отмена");v.wait("Забыть устройства")
 v.activate("Остановить передачу");v.wait("Приём выключен")
def main():
 for fn in (fixture,storage,transfer):
  v.check(fn)
 receipt.update(sourceSha=os.environ["NEXUS_SOURCE_SHA"],apkSha256=os.environ["NEXUS_APK_SHA"],harnessSha=os.environ["NEXUS_DIAGNOSTIC_HARNESS_SHA"],api=v.shell("getprop","ro.build.version.sdk"),screen=v.shell("wm","size"),density=v.shell("wm","density"))
 (out/"diagnostic-run.json").write_text(json.dumps(receipt,indent=2))
 return v.finish_manifest(diagnostic_only=True)
if __name__=="__main__":raise SystemExit(main())
