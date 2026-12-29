#!/usr/bin/env python3
"""Signed candidate only, two ordinary Android 35 phones. Not a TV or release proof."""
import base64,hashlib,io,json,os,re,subprocess as sp,sys,time
from pathlib import Path
from urllib.parse import urlparse
from PIL import Image,ImageOps
from pyzbar.pyzbar import decode,ZBarSymbol
import screens as sc
v=sc.v
P1,P2="emulator-5554","emulator-5556"
D=sc.D; PKG=sc.PKG; FIX="test.files81.sender"
CANDIDATE_SHA="1c7b4f60dccb1b013f2f1857ee33e9fd3e9efb881965192269497112e229017f"
PIN_FILE=D/"phone-seed.json"
QR_INDEX=D/"phone-qr-index.json"
ROTATION=D/"private-rotation.mp4"
ORIGINAL_REPORT=sc.report
ORIGINAL_ROW=sc.row_for

def report(check,**data):
 ORIGINAL_REPORT(check,phoneOnly=True,formFactorScope="two ordinary Android API35 phone AVDs (not TV)",**data)

def device(s):
 assert s in (P1,P2)
 os.environ["ANDROID_SERIAL"]=s
 # Only change the QA helper's input mode. The production Android UI stays untouched.
 v.tv=False;v.a.role="phone";v._tv_api=None
 assert "1" in (v.shell("getprop","ro.kernel.qemu"),v.shell("getprop","ro.boot.qemu"))
 assert v.shell("getprop","ro.build.version.sdk")=="35"
 assert "android.software.leanback" not in v.shell("pm","list","features")
 return s

sc.device=device;sc.report=report
def peer(s):return P2 if s==P1 else P1
def role(s):return "phone1" if s==P1 else "phone2"
def state(s):
 device(s);return sc.state()
def wifi(s):
 device(s);r=v.shell("ip","-o","-4","addr","show","wlan0")
 addresses=re.findall(r" inet (\d+\.\d+\.\d+\.\d+)/",r);assert len(addresses)==1
 return addresses[0]
def no_forward():
 for s in (P1,P2):
  device(s);assert not sc.call("reverse","--list").strip(),"Unexpected reverse route"
 assert not sc.call("forward","--list").strip(),"Unexpected ADB forwarding"
def clean_vpn(s):
 device(s)
 assert not re.search(r"\btun\d+\s+inet",v.shell("ip","-o","-4","addr")),"Unexpected active VPN"

def read_seed():
 return json.loads(PIN_FILE.read_text())
def check_state():
 seed=read_seed()
 for s in (P1,P2):
  now=state(s);old=seed[s]["install"]
  assert now["vc"]==81 and now["uid"]==old["uid"] and now["first"]==old["first"],"Candidate installation lost"
def paired_row(s):
 r,row=ORIGINAL_ROW(s)
 expected=read_seed()[peer(s)]["pin"]
 tag=row.get("resource-id","").split("/")[-1]
 assert tag.startswith("transfer-device-")
 pin=tag[len("transfer-device-"):].replace(":","").lower()
 assert pin==expected,"Verified online row is not the QR peer's actual certificate identity"
 return r,row
sc.row_for=paired_row

def install(s):
 device(s)
 # pm path returns exit 1 for an absent package. Prove PM is healthy using android,
 # then use its success-on-empty exact package listing; offline or failing PM still fails.
 assert v.shell("pm","path","android").startswith("package:"),"Android package manager unavailable"
 packages=v.shell("pm","list","packages","--user","0",PKG).splitlines()
 assert all(x.strip()!="package:"+PKG for x in packages),"Phone AVD not pristine for product lane"
 assert "Success" in sc.call("install",str(D/"candidate.apk"),timeout=120).decode()
 assert "Success" in sc.call("install",str(D/"fixture.apk"),timeout=100).decode()
 q=sc.state();assert q["vc"]==81
 sc.enter();report("phone-candidate-installed",device=s,role=role(s),**q)
 return q
def own_qr(s):
 device(s);sc.enter()
 assert not v.matches(v.ui(),"QR подключения"),"Phone primary page embeds own QR"
 v.activate("Дополнительно");v.activate("Мой QR-код")
 q=sc.qr()
 assert q[3]==wifi(s),"Phone QR advertises non-WLAN address"
 return q
def qr_data(q):
 u=urlparse(q[1].decode());port,pin,encoded,code=u.fragment[5:].split(".")
 name=base64.urlsafe_b64decode(encoded+"="*(-len(encoded)%4)).decode()
 assert name and re.fullmatch(r"[a-fA-F0-9]{64}",pin)
 return name,pin.lower()
def close_own(s):
 device(s)
 r=v.ui()
 if v.matches(r,"QR подключения"):v.key(4)
 r=v.ui()
 if not v.matches(r,"@hub-tab-TRANSFER"):v.key(4)
 sc.enter()

def vpn_on():
 device(P1);v.shell("am","start","-W","-n",FIX+"/.VpnSetup")
 for _ in range(12):
  if "192.0.2.2/32" in v.shell("ip","-o","-4","addr"):break
  r=v.ui()
  if any(k.get("package") in ("com.android.vpndialogs","com.google.android.vpndialogs") for k in r.iter("node")) and v.matches(r,("OK","ОК")):
   v.activate(("OK","ОК"));break
  time.sleep(.25)
 for _ in range(14):
  if re.search(r"\btun\d+\s+inet 192\.0\.2\.2/32",v.shell("ip","-o","-4","addr")):break
  time.sleep(.35)
 else:raise AssertionError("No actual Android fixture VPN")
 conn=v.shell("dumpsys","connectivity");assert "VPN" in conn and "192.0.2.2" in conn
 clean_vpn(P2)
 report("phone-vpn-fixture",device=P1,transport="Android VpnService",route="TEST-NET-1 /32 only; LAN allowed",
        excludes="commercial/full tunnel/lockdown/VPN bypass")
def vpn_off():
 device(P1);v.shell("am","force-stop",FIX)
 for _ in range(20):
  if "192.0.2.2/32" not in v.shell("ip","-o","-4","addr"):break
  time.sleep(.25)
 for s in (P1,P2):clean_vpn(s)
 report("phone-vpn-stopped",device=P1)

def nearby_labels(s):
 model=read_seed()[peer(s)]["model"]
 root=v.ui()
 # NSD may append its registered conflict ordinal when two stock AVD model names
 # are identical. Its appearance and disappearance are proved causally below.
 pattern=re.compile(re.escape(model)+r"(?: \(\d+\))?")
 labels=[]
 for n in root.iter("node"):
  if n.get("package")!=PKG or not v.visible(n):continue
  if n.get("resource-id","").split("/")[-1].startswith("transfer-device-"):
   raise AssertionError("Unexpected pre-scan saved trusted identity")
  if any(pattern.fullmatch(t) for t in v.words(n)) and v.target_for(root,n).get("clickable")=="true":
   labels.append(v.bounds(v.target_for(root,n)))
 return set(labels)
def await_nearby(s,present):
 device(s);sc.enter();sc.seek("Устройства рядом",9)
 end=time.monotonic()+42
 while time.monotonic()<end:
  labels=nearby_labels(s)
  if present and len(labels)==1:return
  root=v.ui()
  if not present and not labels and any(k.get("package")==PKG for k in v.matches(root,"Новых устройств рядом не найдено")):return
  # Read the actual section below the fold instead of calling absence on a clipped row.
  area=next((v.bounds(k) for k in root.iter("node") if k.get("scrollable")=="true" and v.visible(k)),None)
  if area:
   x,y,x2,y2=area;cx=(x+x2)//2
   v.shell("input","swipe",cx,int(y+.72*(y2-y)),cx,int(y+.48*(y2-y)),230)
  time.sleep(.6)
 raise AssertionError("Peer Nearby visibility missing or ambiguous: "+role(s))
def discovery_leg(s,mode):
 # Do not infer identity merely from the shared model label: peer lifecycle must
 # causally explain the actual clickable product Nearby row.
 d=peer(s);device(d);sc.enter()
 try:
  await_nearby(s,True)
  device(d);v.shell("am","force-stop",PKG)
  await_nearby(s,False)
 finally:
  device(d);sc.enter()
 await_nearby(s,True)
 report("phone-nearby-causal",observer=s,peer=d,vpn=mode,appeared=True,disappearedWhilePeerStopped=True,
        appearedAfterPeerRestart=True)
def discovery():
 fails=[]
 for mode in ("off","LAN-visible Android VPN"):
  try:
   if mode=="off":
    for s in (P1,P2):clean_vpn(s)
   else:vpn_on()
   for s in (P1,P2):
    try:discovery_leg(s,mode)
    except Exception as e:
     fails.append((role(s),mode));report("phone-nearby-failure",observer=s,peer=peer(s),vpn=mode,errorClass=type(e).__name__)
  except Exception as e:
   fails.append(("VPN",mode));report("phone-vpn-discovery-failure",vpn=mode,errorClass=type(e).__name__)
  finally:
   if mode!="off":vpn_off()
 return fails

def native_digest(raw):return hashlib.sha256(raw).hexdigest()
def capture_camera():
 # Open the genuine secondary QR dialog on phone2 and maintain it through the
 # phone1 camera reboot. Record one naturally rotated real QR without code injection.
 im,initial,rect,host=own_qr(P2)
 assert qr_data((im,initial,rect,host))[1]==read_seed()[P2]["pin"]
 remote="/sdcard/fa81-phone-rotation.mp4"
 proc=sp.Popen(["adb","-s",P2,"shell","screenrecord","--bit-rate","10000000","--time-limit","160",remote],
                 stdout=sp.DEVNULL,stderr=sp.DEVNULL)
 try:
  time.sleep(2);deadline=time.monotonic()+150
  while time.monotonic()<deadline:
   im,raw,box,host=sc.qr()
   if raw!=initial:break
   time.sleep(.45)
  else:raise AssertionError("Phone2 own QR did not naturally rotate")
  assert box==rect and host==wifi(P2) and qr_data((im,raw,box,host))[1]==read_seed()[P2]["pin"]
  time.sleep(.6)
 finally:
  sp.run(["adb","-s",P2,"shell","pkill","-INT","screenrecord"],capture_output=True,timeout=10)
  proc.wait(timeout=20)
 device(P2);sc.call("pull",remote,ROTATION);v.shell("rm","-f",remote)
 assert ROTATION.stat().st_size>10000
 canvas=Image.new("RGB",(960,720),"white")
 image=ImageOps.expand(im,border=12,fill=255).resize((540,540),Image.Resampling.NEAREST);canvas.paste(image,(210,90))
 pending=D/"phone-camera.tmp.png";canvas.save(pending);pending.replace(D/"camera.png")
 meta=dict(rect=rect,old=native_digest(initial),fresh=native_digest(raw),capturedAt=time.time(),
           cameraSha256=hashlib.sha256((D/"camera.png").read_bytes()).hexdigest(),receiverPin=read_seed()[P2]["pin"])
 pending=D/"phone-qr-index.tmp";pending.write_text(json.dumps(meta));pending.replace(QR_INDEX)
 report("phone-secondary-qr-camera-ready",device=P2,secondaryDialog=True,realCapturedPixels=True,native=True,rotated=True)

def pre_camera():
 assert not PIN_FILE.exists() and not QR_INDEX.exists() and not (D/"camera.png").exists()
 ident=json.loads((D/"identity.json").read_text())["candidate"]
 assert ident["sha256"]==CANDIDATE_SHA and hashlib.sha256((D/"candidate.apk").read_bytes()).hexdigest()==CANDIDATE_SHA
 assert wifi(P1)!=wifi(P2);no_forward()
 seed={}
 for s in (P1,P2):
  q=install(s);qr=own_qr(s);name,pin=qr_data(q)
  actual=v.shell("getprop","ro.product.model")
  assert name==actual
  seed[s]=dict(install=q,model=actual,pin=pin);close_own(s)
 assert seed[P1]["pin"]!=seed[P2]["pin"],"Two distinct native identities required"
 PIN_FILE.write_text(json.dumps(seed))
 failures=discovery()
 try:capture_camera()
 except Exception as e:
  report("phone-qr-camera-preparation-failed",device=P2,errorClass=type(e).__name__);raise
 if failures:raise AssertionError("Phone-only Nearby legs failed; camera artifact may still permit independent pair/frames")

def scan_once():
 index=json.loads(QR_INDEX.read_text())
 assert hashlib.sha256((D/"camera.png").read_bytes()).hexdigest()==index["cameraSha256"]
 # No expired static image, accidental new QR, direct URL injection or manual receiver approval.
 device(P2);current=sc.qr()
 assert native_digest(current[1])==index["fresh"],"Actual displayed phone2 QR changed before camera scan"
 assert current[3]==wifi(P2)
 assert time.time()-index["capturedAt"]<120,"QR image must still be fresh"
 device(P1);sc.enter();v.activate("Сканировать QR")
 for _ in range(12):
  r=v.ui();actual=[k for k in r.iter("node") if k.get("package","").endswith("permissioncontroller")]
  if actual:
   ids={"permission_allow_foreground_only_button","permission_allow_one_time_button"}
   b=next((k for k in actual if k.get("resource-id","").split("/")[-1] in ids),None)
   assert b is not None and any(re.search("camera|камер|фото|pictures|video|видео",t,re.I) for k in actual for t in v.words(k))
   v.shell("input","tap",*v.center(b));break
  if v.matches(r,"Разрешить камеру"):v.activate("Разрешить камеру")
  time.sleep(.25)
 paired_row(P1)
 device(P2);r=v.ui()
 assert not v.matches(r,("Разрешить","Подтвердить подключение","Принять")),"Unexpected receiver trust approval"
 if v.matches(r,"QR подключения"):close_own(P2)
 paired_row(P2)
 report("phone-single-native-camera-pair",source=P1,destination=P2,camera="imagefile from actual phone2 QR pixels",
        reciprocalPinnedRows=True,confirmationsOnReceiver=0)

def restart_apps():
 for s in (P1,P2):
  device(s);v.shell("am","force-stop",PKG)
 for s in (P2,P1):
  device(s);sc.enter()
 check_state()
 for s in (P1,P2):paired_row(s)
 report("phone-mutual-trust-retained-after-both-restarts",repeatScan=False)
def offline_rejoin():
 device(P2);v.shell("am","force-stop",PKG)
 device(P1);sc.enter();sc.seek("Сохранённые устройства",9)
 deadline=time.monotonic()+75
 while time.monotonic()<deadline:
  r=v.ui();rows=[n for n in r.iter("node") if n.get("resource-id","").split("/")[-1].startswith("transfer-device-")]
  if len(rows)==1 and v.matches(rows[0],("Нет ответа","Статус неизвестен","Выбрано · Нет ответа","Выбрано · Статус неизвестен")):break
  time.sleep(.6)
 else:raise AssertionError("Stopped phone2 retained stale online status")
 report("phone-offline-observed",observer=P1,stoppedPeer=P2)
 device(P2);sc.enter()
 for s in (P1,P2):paired_row(s)
 sc.send(P1,P2,["fa81-reconnected.bin"])
 report("phone-online-after-reconnect",authenticated=True,repeatScan=False)
def pair():
 check_state();assert wifi(P1)!=wifi(P2);no_forward()
 for s in (P1,P2):clean_vpn(s)
 scan_once()
 for s,d,n in ((P1,P2,"fa81-phone-one.bin"),(P2,P1,"fa81-phone-two.bin")):
  sc.send(s,d,[n]);sc.history(s,"Отправлено",n);sc.history(d,"Получено",n)
 restart_apps();sc.send(P1,P2,["fa81-restart-a.bin","fa81-restart-b.bin"])
 try:
  vpn_on()
  for s in (P1,P2):
   device(s);sc.enter();paired_row(s)
  sc.send(P1,P2,["fa81-with-vpn.bin"]);sc.send(P2,P1,["fa81-vpn-back.bin"])
  report("phone-vpn-bidirectional-granted-bytes",vpnDevice=P1,confirmedBoth=True)
 finally:vpn_off()
 offline_rejoin();check_state();no_forward()
 report("phone-pair-scenario-complete",scope="two actual ordinary phone AVDs only; TV and physical devices not exercised")

def frames():
 index=json.loads(QR_INDEX.read_text());x,y,r,b=index["rect"];w,h=r-x,b-y
 command=["ffmpeg","-nostdin","-v","error","-i",str(ROTATION),"-vf",f"format=gray,crop={w}:{h}:{x}:{y}",
          "-vsync","0","-pix_fmt","gray","-f","rawvideo","-"]
 seen=set();count=bad=transitions=0;last_image=last_value=previous=None
 with sp.Popen(command,stdout=sp.PIPE) as p:
  while True:
   data=p.stdout.read(w*h)
   if not data:break
   assert len(data)==w*h
   digest=hashlib.sha256(data).digest()
   if digest!=last_image:
    vals=decode(Image.frombytes("L",(w,h),data),symbols=[ZBarSymbol.QRCODE]);last_image=digest
    qr_raw=vals[0].data if len(vals)==1 else b""
    last_value=native_digest(qr_raw) if re.fullmatch(rb"http://[^/]+/?#pfm2=\d+\.[0-9a-fA-F]{64}\.[A-Za-z0-9_-]+\.[0-9a-f]{64}",qr_raw) else None
   count+=1
   if last_value is None:bad+=1
   else:
    seen.add(last_value)
    if previous is not None and previous!=last_value:transitions+=1
    previous=last_value
  assert p.wait(timeout=10)==0
 report("phone-qr-frame-observation",device=P2,capturedFrames=count,failedToDecode=bad,distinct=len(seen),observedTransitions=transitions)
 assert count>=2 and bad==0 and index["old"] in seen and index["fresh"] in seen and transitions>=1,"Incomplete actual phone QR rotation"
 ROTATION.unlink()

if __name__=="__main__":
 assert os.environ.get("GITHUB_ACTIONS")=="true" and os.environ.get("RUNNER_ENVIRONMENT")=="github-hosted"
 phase=sys.argv[1]
 assert phase in ("pre-camera","pair","frames")
 try:{"pre-camera":pre_camera,"pair":pair,"frames":frames}[phase]()
 except Exception as e:
  report("phone-product-phase-failed",phase=phase,errorClass=type(e).__name__);raise
