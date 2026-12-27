#!/usr/bin/env python3
"""Focused signed v76 acceptance; actual screens, actual native remote keys.
Reuses existing exact-candidate gate and disposable emulator evidence format.
No physical-device claims, no user data, no production network/files.
"""
import os,sys,pathlib,subprocess as sp,runpy,re,time,json,hashlib,ssl,http.client,secrets,struct,zlib
from urllib.parse import urlparse
role,folder=sys.argv[1:]
out=pathlib.Path(folder);out.mkdir(parents=True,exist_ok=True)
PKG="io.personal.filemanager"
root=pathlib.Path("tools/nexus-qa")
sys.path.insert(0,str(root))
sys.argv=[str(root/"visual.py"),role,str(out)]
v=runpy.run_path(str(root/"visual.py"),run_name="v76_signed_accept")
def ui():return v["ui"]()
def wait(opts,n=12):return v["wait"](opts,attempts=n)
def activate(opts):return v["activate"](opts)
def nav(name):return v["nav"](name)
def key(k):return v["key"](k)
def match(r,opts):return v["matches"](r,opts)
def bounds(n):return v["bounds"](n)
def target(r,n):return v["target_for"](r,n)
def snap(name,r=None):return v["snap"](name,observed=r)
def check(name,detail=None):
 print("PASS",name,detail or "",flush=True)
 x={"check":name,"status":"pass"}
 if detail is not None:x["detail"]=detail
 v["events"].append(x)
def adb(*args, binary=False, check=True, timeout=35):
 p=sp.run(["adb",*map(str,args)],capture_output=True,timeout=timeout)
 if check and p.returncode:raise RuntimeError("adb "+str(args[0])+": "+p.stderr.decode(errors="replace")[:300])
 return p.stdout if binary else p.stdout.decode(errors="replace")
def package():
 z=adb("shell","dumpsys","package",PKG)
 uid=adb("shell","pm","list","packages","-U",PKG)
 return {"version":int(re.search(r"versionCode=(\d+)",z).group(1)),
 "installed":re.search(r"firstInstallTime=([^\r\n]+)",z).group(1).strip(),
 "uid":re.search(r"uid:(\d+)",uid).group(1)}
def png_bytes(rgb):
 def chunk(t,x):return struct.pack(">I",len(x))+t+x+struct.pack(">I",zlib.crc32(t+x)&0xffffffff)
 w,h=180,140;rows=b"".join(b"\0"+bytes(rgb)*w for _ in range(h))
 return b"\x89PNG\r\n\x1a\n"+chunk(b"IHDR",struct.pack(">IIBBBBB",w,h,8,2,0,0,0))+chunk(b"IDAT",zlib.compress(rows))+chunk(b"IEND",b"")
FIXTURES={"qa76-1.txt":b"stable disposable 1\n","qa76-2.png":png_bytes((38,126,150)),
 "qa76-3.txt":b"known peer disposable 3\n","qa76-4.png":png_bytes((150,90,54)),
 "qa76-delete.txt":b"only this disposable file may be deleted\n"}
def ports():
 found=set()
 for args in [("netstat","-an"),("ss","-ltn")]:
  for line in adb("shell",*args,check=False).splitlines():
   if "LISTEN" not in line:continue
   for field in line.split():
    m=re.search(r":(\d+)$",field)
    if m:found.add(int(m.group(1)));break
 for path in ("/proc/net/tcp","/proc/net/tcp6"):
  for line in adb("shell","cat",path,check=False).splitlines()[1:]:
   fields=line.split()
   if len(fields)>3 and fields[3]=="0A":
    try:found.add(int(fields[1].split(":")[-1],16))
    except ValueError:pass
 return found
class Pinned:
 def __init__(self, port,pin,host):
  self.port=port;self.pin=pin.lower();self.host=host;self.token=None
  self.forward=adb("forward","tcp:0","tcp:"+str(port)).strip();assert self.forward.isdecimal()
 def close(self):adb("forward","--remove","tcp:"+self.forward,check=False)
 def socket(self,timeout=4):
  # QR certificate pin replaces public PKI for the local self-signed receiver.
  # Authenticate the exact pin BEFORE every API request (including deviceKey).
  ctx=ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT);ctx.check_hostname=False;ctx.verify_mode=ssl.CERT_NONE
  con=http.client.HTTPSConnection("127.0.0.1",int(self.forward),context=ctx,timeout=timeout)
  try:
   con.connect()
   assert hashlib.sha256(con.sock.getpeercert(binary_form=True)).hexdigest()==self.pin,"receiver certificate changed"
   return con
  except BaseException:con.close();raise
 def request(self,method,path,body=None,headers=None):
  hdr={"Host":self.host+":"+str(self.port)}
  if self.token:hdr["Authorization"]="Bearer "+self.token
  if isinstance(body,dict):body=json.dumps(body).encode();hdr["Content-Type"]="application/json"
  hdr.update(headers or {});c=self.socket()
  try:
   c.request(method,path,body=body,headers=hdr);r=c.getresponse();data=r.read(80000)
   assert 200<=r.status<300,(method,path,r.status)
   return json.loads(data)
  finally:c.close()
 def pair(self,secret,approve=None):
  ident=self.request("POST","/pair",{"name":"TV QA fixture","deviceKey":secret,"automatic":approve is None})["id"]
  status=self.request("GET","/pair/"+ident)
  if approve is not None:
   assert not status.get("token"),"pair was granted before approval"
   approve()
   for _ in range(12):
    status=self.request("GET","/pair/"+ident)
    if status.get("token"):break
    time.sleep(.25)
  assert status.get("trusted") and status.get("token"),"remembered identity not accepted"
  self.token=status["token"];assert self.request("GET","/space")["free"]>0
 def send(self,name,payload):
  digest=hashlib.sha256(payload).hexdigest();batch=self.request("POST","/batch")["id"]
  fid=self.request("POST","/offer",{"name":name,"size":len(payload),"batch":batch,"sha256":digest,"resume":True})["id"]
  assert self.request("PUT","/upload/"+fid,payload,{"X-Offset":"0","X-SHA256":digest})["offset"]==len(payload)
  self.request("POST","/upload/"+fid);assert self.request("GET","/upload/"+fid)["done"]
def confirm_file(name,payload):
 paths=[x.strip() for x in adb("shell","find","/sdcard/","-type","f","-name",name,check=False).splitlines() if x.strip().endswith("/"+name)]
 assert len(paths)==1,("missing or duplicate fixture",name,paths)
 data=adb("exec-out","cat",paths[0],binary=True)
 assert data==payload
 return {"path":paths[0],"bytes":len(data),"sha256":hashlib.sha256(data).hexdigest()}
def discover(pin,oldport,baseline,host):
 end=time.monotonic()+18
 while time.monotonic()<end:
  for port in sorted((ports()-baseline)|{oldport}):
   c=Pinned(port,pin,host)
   try:q=c.socket(timeout=.5);q.close();return c
   except (AssertionError,OSError,ssl.SSLError,http.client.HTTPException):c.close()
  time.sleep(.25)
 raise AssertionError("Previously paired receiver never restored foreground pinned listener")
def parse_qr(image,rect):
 tmp=os.environ["RUNNER_TEMP"]
 raw=sp.check_output(["java","-cp",tmp+os.pathsep+tmp+"/nexus-zxing.jar","ReadQr",str(image),*map(str,rect)],text=True,timeout=12).strip()
 u=urlparse(raw);m=re.fullmatch(r"pfm1=(\d+)\.([0-9A-Fa-f]{64})\.[A-Za-z0-9_-]+",u.fragment)
 assert m,"native+browser QR missing identity"
 return int(m.group(1)),m.group(2).lower(),u.hostname
def bootstrap_tablet():
 # Tablet landscape only: four small actual files through one genuine QR
 # pairing seed the received overview; portrait reuses actual data.
 if role!="tablet-landscape":return
 nav("Передача");activate("@transfer.mode.receive")
 for q in range(8):
  try:
   r,n=wait("QR подключения",4);snap("tablet-actual-qr",r)
   port,pin,host=parse_qr(out/"tablet-actual-qr.png",bounds(n));break
  except Exception:
   if q==7:raise
   time.sleep(.3)
 c=Pinned(port,pin,host)
 try:
  def approve():wait("Разрешить");activate("Разрешить")
  c.pair(secrets.token_hex(32),approve)
  for n,b in FIXTURES.items():c.send(n,b);confirm_file(n,b)
 finally:c.close()
 activate("Готово")
 check("tablet-five-actual-receipts")
def tv_upgrade():
 # Actual old stable and previously delivered manual APK. No uninstall or
 # data clearing. The candidate then receives from the SAME authorized key.
 old=os.environ["NEXUS_V76_STABLE_APK"];manual=os.environ["NEXUS_V76_MANUAL_APK"];new=os.environ["RUNNER_TEMP"]+"/nexus-signed.apk"
 u=out/"upgrade";u.mkdir(exist_ok=True)
 native=runpy.run_path("tools/tv_v73_live_probe.py",run_name="v76_stable_native")
 def old_snap(name):
  im=u/(name+".png");im.write_bytes(adb("exec-out","screencap","-p",binary=True));return im
 adb("install","-g",old);p0=package();assert p0["version"]==69
 adb("shell","am","start","-W","-n",PKG+"/.MainActivity")
 print("Stable baseline transfer input",native["focus_and_open"]("hub-tab-TRANSFER"),flush=True)
 print("Stable baseline receive input",native["focus_and_open"]("transfer.mode.receive"),flush=True)
 native["waitnode"]("QR подключения",timeout=25)
 for q in range(10):
  try:
   r=native["ui"]()
   n=next(n for n in r.iter("node") if native["matches"](n,"QR подключения"))
   port,pin,host=parse_qr(old_snap("stable-vc69-native-qr"),native["bounds"](n));break
  except Exception:
   if q==9:raise
   time.sleep(.35)
 secret=secrets.token_hex(32)
 c=Pinned(port,pin,host)
 try:
  def approve():
   native["waitnode"]("Разрешить");old_snap("stable-vc69-approval")
   print("Stable baseline approval input",native["focus_and_open"]("Разрешить"),flush=True)
  c.pair(secret,approve)
  for n in ("qa76-1.txt","qa76-2.png"):c.send(n,FIXTURES[n]);confirm_file(n,FIXTURES[n])
 finally:c.close()
 states=[p0];proof=[];received=["qa76-1.txt","qa76-2.png"]
 for apk,code,send in [(manual,75,["qa76-3.txt"]),(new,76,["qa76-4.png","qa76-delete.txt"])]:
  adb("shell","am","force-stop",PKG);baseline=ports()
  adb("install","-r",apk);state=package()
  assert state["version"]==code and state["uid"]==p0["uid"] and state["installed"]==p0["installed"]
  states.append(state)
  for n in received:confirm_file(n,FIXTURES[n])
  start=time.monotonic();adb("shell","am","start","-W","-n",PKG+"/.MainActivity")
  c=discover(pin,port,baseline,host)
  try:
   c.pair(secret);ready=time.monotonic()-start;port=c.port
   for n in send:c.send(n,FIXTURES[n]);received.append(n)
  finally:c.close()
  results={n:confirm_file(n,FIXTURES[n]) for n in received}
  proof.append({"version":code,"foregroundReadySeconds":round(ready,3),"samePin":True,"rememberedWithoutReapproval":True,"exactFiles":results})
  old_snap("upgrade-vc"+str(code))
 result={"api":28,"packages":states,"proof":proof,"physicalTV":False}
 (u/"identity.json").write_text(json.dumps(result,ensure_ascii=False,indent=2))
 check("actual-signed-stable-v69-to-manual-v75-to-v76-preserves-trust-data",result)
def tag_box(r,tag):
 nodes=match(r,"@"+tag);assert len(nodes)==1,(tag,len(nodes))
 return bounds(target(r,nodes[0]))
def wh(b):return b[2]-b[0],b[3]-b[1]
def equal_size(boxes,tol=4):
 w,h=wh(boxes[0])
 assert w>0 and h>0
 assert all(abs(wh(b)[0]-w)<=tol and abs(wh(b)[1]-h)<=tol for b in boxes),boxes
def storage_geometry():
 nav("Хранилище")
 r=ui()
 if role!="phone":
  tags=["nexus-storage-receive","nexus-storage-send","nexus-storage-recent"]
  bs=[tag_box(r,t) for t in tags];equal_size(bs)
  assert all(abs(b[0]-bs[0][0])<5 and abs(b[2]-bs[0][2])<5 for b in bs)
  assert bs[0][3]<bs[1][1] and bs[1][3]<bs[2][1],bs
  memory=tag_box(r,"nexus-storage-memory");received=tag_box(r,"nexus-storage-received");cloud=tag_box(r,"nexus-storage-cloud")
  assert memory[2]<bs[0][0] and received[2]<=bs[0][0] and cloud[2]<=bs[0][0],(memory,received,cloud,bs)
  snap("storage-three-equal-actions",r);check("wide-storage-three-actions",{"actions":bs,"memory":memory,"received":received,"cloud":cloud})
 else:
  assert match(r,"@nexus-storage-memory")
  snap("phone-storage-unchanged",r);check("phone-storage")
def transfer_geometry():
 nav("Передача")
 r,_=wait("@transfer.mode.send")
 if role=="phone":
  assert match(r,"@transfer.mode.receive") and not match(r,"@transfer.wide.drive")
  snap("phone-transfer-unchanged",r)
  activate("@transfer.mode.send");wait("Галерея");snap("phone-source")
  activate("Отмена")
  activate("@transfer.mode.receive");wait("QR подключения");snap("phone-receive")
  activate("Готово")
  check("phone-actual-send-picker-and-receive-unchanged")
  return
 tags=["transfer.mode.receive","transfer.mode.send","transfer.wide.drive","transfer.add.device"]
 boxes=[tag_box(r,t) for t in tags];equal_size(boxes)
 a,b,c,d=boxes
 assert abs(a[1]-b[1])<=4 and abs(c[1]-d[1])<=4 and a[3]<c[1] and b[3]<d[1],boxes
 assert abs(a[0]-c[0])<=4 and abs(b[0]-d[0])<=4 and a[2]<b[0] and c[2]<d[0],boxes
 snap("transfer-2x2",r);check("wide-transfer-2x2-actions",boxes)
 if role=="tv":
  assert match(r,"@transfer.tv.header")
  wait("Приём доступен")
  v["remote"]("@transfer.more");snap("tv-more-closed-focus");check("tv-more-real-focused")
  key(23);r,_=wait("Дополнительно")
  txt=[s for n in r.iter("node") for s in v["words"](n)]
  assert not any("Адрес для приложения" in s or "Адрес для браузера" in s or s=="Копировать" or re.search(r"https?://\d+\.",s) for s in txt),txt
  assert match(r,"Подключиться по адресу") and match(r,"Папка приёма")
  assert match(r,"Забыть устройства"),txt
  snap("tv-additional-no-raw-addresses",r)
  activate("Закрыть")
  check("tv-additional-no-address-list")
 # The previous real fixture generated actual receives, not fake history.
 # Before opening the single full-folder action, observe the three previews.
 r=ui()
 if role=="tv":r=scroll_find("@transfer.received.all")
 else:
  for _ in range(6):
   ids={n.get("resource-id","") for n in r.iter("node") if "transfer.received." in n.get("resource-id","") and not n.get("resource-id","").endswith("transfer.received.all")}
   if len(ids)==3 and match(r,"@transfer.received.all"):break
   area=next((n for n in r.iter("node") if n.get("scrollable")=="true" and v["visible"](n)),None)
   if area is None:break
   x,y,x2,y2=bounds(area);cx=(x+x2)//2
   adb("shell","input","swipe",cx,int(y+(y2-y)*.77),cx,int(y+(y2-y)*.37),260);r=ui()
 ids={n.get("resource-id","") for n in r.iter("node") if "transfer.received." in n.get("resource-id","") and not n.get("resource-id","").endswith("transfer.received.all")}
 assert len(ids)==3,("three actual incoming previews",ids)
 snap("three-compact-received",r);check("three-real-received-previews")
 activate("@transfer.received.all")
 r,_=wait("Полученные файлы")
 assert not match(r,"@hub-tab-TRANSFER"),"received opened a modal rather than full-screen destination"
 assert not match(r,"Закрыть"),"received still has old intermediate dialog"
 snap("received-direct-full",r);check("received-all-direct-fullscreen")
 if role!="tv":key(4);return
 # actual selection test below begins in the full Received destination.
def scroll_find(opts,max_steps=24):
 r=ui()
 if match(r,opts):return r
 for k in (20,19):
  for _ in range(max_steps):
   key(k);r=ui()
   if match(r,opts):return r
 raise AssertionError("Remote cannot reach actual file control: "+str(opts))
def focus_file(name,grid=False):
 opts=(name,"@local-file-row-"+name) if grid else "@local-file-row-"+name
 r=scroll_find(opts);v["remote"](opts);r=ui()
 f=v["focus"](r);assert f is not None
 return opts
def select_long(name,grid=False):
 focus_file(name,grid);adb("shell","input","keyevent","--longpress","KEYCODE_DPAD_CENTER")
 r,_=wait("Выбрано: 1");return r
def short_toggle(name,grid=False,expected=2):
 focus_file(name,grid);key(23);wait("Выбрано: "+str(expected))
def mode_list(name):
 r=ui()
 if not match(r,"Вид: список"):
  activate("Вид: сетка");wait("Список");activate("Список");wait("Вид: список")
 scroll_find("@local-file-row-"+name)
def mode_grid(name):
 r=ui()
 if not match(r,"Вид: сетка"):
  activate("Вид: список");wait("Сетка");activate("Сетка");wait("Вид: сетка")
 r=scroll_find(name);assert not match(r,"@local-file-row-"+name),"grid not selected"
def verify_tv_selection():
 # Received file list: long does not open; short toggles another selection.
 mode_list("qa76-1.txt")
 r=select_long("qa76-1.txt");assert match(r,"Полученные файлы");snap("tv-received-list-long",r)
 short_toggle("qa76-3.txt");snap("tv-received-list-multiselect")
 key(4);r,_=wait("Полученные файлы");assert not match(r,"Выбрано: 2")
 # A short OK on actual photo opens viewer (no selection bar or route).
 focus_file("qa76-2.png");key(23);time.sleep(.6)
 r=ui();assert not match(r,"@local-file-row-qa76-2.png") and not match(r,"Выбрано: 1"),"short OK did not open photo"
 snap("tv-received-short-photo")
 key(4);wait("Полученные файлы")
 mode_grid("qa76-1.txt")
 r=select_long("qa76-1.txt",True);assert match(r,"Полученные файлы");snap("tv-received-grid-long",r)
 short_toggle("qa76-3.txt",True);key(4);wait("Полученные файлы")
 # Existing delete action/confirmation on a disposable file only.
 mode_list("qa76-delete.txt");select_long("qa76-delete.txt")
 activate("Удалить")
 # A selection delete must still ask through the existing confirmation.
 r,_=wait("Удалить файл?")
 assert match(r,"~«qa76-delete.txt»"),"the confirmation must name only our synthetic file"
 original=confirm_file("qa76-delete.txt",FIXTURES["qa76-delete.txt"])["path"]
 snap("tv-delete-disposable-confirmation",r)
 # Keep recovery via trash where the existing policy offers it.
 activate("В корзину" if match(r,"В корзину") else "Удалить навсегда")
 deadline=time.monotonic()+8
 while time.monotonic()<deadline:
  if not adb("shell","ls","-l",original,check=False).strip():break
  time.sleep(.25)
 else:raise AssertionError("Disposable file was not removed from receiving folder")
 check("tv-received-list-and-grid-long-ok-short-and-confirmed-delete")
 r=ui()
 if match(r,"Выбрано: 1"):key(4)
 key(4);wait("@hub-tab-TRANSFER");nav("Хранилище");activate("@nexus-storage-recent")
 wait("Недавние файлы");mode_list("qa76-2.png");select_long("qa76-2.png");snap("tv-recent-long-ok")
 key(4);r,_=wait("Недавние файлы");assert not match(r,"Выбрано: 1");check("tv-recent-selection-back")
 key(4);wait("@hub-tab-STORAGE");nav("Хранилище")
 fixture=out/"qa76-storage.txt";fixture.write_bytes(b"disposable only\n")
 adb("push",fixture,"/sdcard/qa76-storage.txt")
 activate("@nexus-storage-memory");wait("Мои файлы")
 activate("Внутренняя память")
 mode_list("qa76-storage.txt");select_long("qa76-storage.txt");snap("tv-storage-folder-long-ok")
 key(4);r=ui();assert not match(r,"Выбрано: 1");check("tv-storage-folder-selection-back")
def main():
 if role=="tv":tv_upgrade()
 else:assert package()["version"]==76
 v["launch"]()
 storage_geometry()
 bootstrap_tablet()
 transfer_geometry()
 if role=="tv":verify_tv_selection()
 log=adb("logcat","-d","-s","AndroidRuntime:E","*:S",check=False)
 (out/"runtime.txt").write_text(log)
 assert not ("FATAL EXCEPTION" in log and "Process: "+PKG in log),"app runtime crash"
 check("no-app-runtime-crash")
try:main()
except Exception as e:
 print("FAIL",type(e).__name__,str(e),flush=True)
 v["events"].append({"check":"v76-focused","status":"fail","detail":str(e)})
 try:snap("failure-last-actual-screen")
 except Exception:pass
 v["finish_manifest"](diagnostic_only=True);raise
sys.exit(v["finish_manifest"]())
