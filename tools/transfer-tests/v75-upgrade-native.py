#!/usr/bin/env python3
"""One API28 TV in-place signed upgrade; actual old QR trust + retained receipt.
All objects are disposable lab fixtures; only pinned localhost adb forwards.
"""
import os, subprocess as sp, tempfile, pathlib, ssl, http.client, hashlib, secrets, time, json, re, sys, runpy
from urllib.parse import urlparse
PKG="io.personal.filemanager"
out=pathlib.Path("upgrade-v75-proof");out.mkdir(exist_ok=True)
helper=runpy.run_path("tools/tv_v73_live_probe.py",run_name="upgrade_v75_helper")
def adb(*args, binary=False, check=True):
 return helper["adb"](*args,binary=binary,check=check)
def key(name):return helper["key"](name)
def open_ui(name):return helper["focus_and_open"](name)
def wait_ui(name):return helper["waitnode"](name)
def snap(name):
 data=adb("exec-out","screencap","-p",binary=True);(out/(name+".png")).write_bytes(data)
 return out/(name+".png")
def package():
 z=adb("shell","dumpsys","package",PKG)
 uid=adb("shell","pm","list","packages","-U",PKG)
 return {"version":int(re.search(r"versionCode=(\d+)",z).group(1)),
 "installed":re.search(r"firstInstallTime=([^\r\n]+)",z).group(1).strip(),
 "uid":re.search(r"uid:(\d+)",uid).group(1)}
def ports():
 # Android9 toybox netstat and ss vary by image. Only the disposable AVD.
 found=set()
 for args in [("netstat","-an"),("ss","-ltn")]:
  z=adb("shell",*args,check=False)
  for line in z.splitlines():
   if "LISTEN" not in line:continue
   for field in line.split():
    m=re.search(r":(\d+)$",field)
    if m:
     found.add(int(m.group(1)));break
 for path in ("/proc/net/tcp","/proc/net/tcp6"):
  for line in adb("shell","cat",path,check=False).splitlines()[1:]:
   fields=line.split()
   if len(fields)>3 and fields[3]=="0A":
    try: found.add(int(fields[1].split(":")[-1],16))
    except ValueError: pass
 return found
class Pinned:
 def __init__(self, port, pin, host):
  self.port=port;self.pin=pin.lower();self.token=None;self.host=host
  self.forward=adb("forward","tcp:0","tcp:"+str(port)).strip()
  assert self.forward.isdecimal()
 def close(self):adb("forward","--remove","tcp:"+self.forward,check=False)
 def socket(self, timeout=4):
  # QR certificate pin replaces public PKI for the local self-signed receiver.
  # Verify the exact pin BEFORE every API request (including deviceKey).
  ctx=ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT);ctx.check_hostname=False;ctx.verify_mode=ssl.CERT_NONE
  con=http.client.HTTPSConnection("127.0.0.1",int(self.forward),context=ctx,timeout=timeout)
  try:
   con.connect()
   assert hashlib.sha256(con.sock.getpeercert(binary_form=True)).hexdigest()==self.pin,"receiver certificate changed"
   return con
  except BaseException:con.close();raise
 def request(self, method, path, body=None, headers=None):
  hdr={"Host":self.host+":"+str(self.port)}
  if self.token:hdr["Authorization"]="Bearer "+self.token
  if isinstance(body,dict):body=json.dumps(body).encode();hdr["Content-Type"]="application/json"
  hdr.update(headers or {});c=self.socket()
  try:
   c.request(method,path,body=body,headers=hdr);r=c.getresponse();data=r.read(80000)
   assert 200<=r.status<300,(method,path,r.status)
   return json.loads(data)
  finally:c.close()
 def pair(self, secret, automatic=False):
  p=self.request("POST","/pair",{"name":"TV upgrade QA fixture","deviceKey":secret,"automatic":automatic})["id"]
  status=self.request("GET","/pair/"+p)
  if not automatic:
   assert not status.get("token"),"pair was granted before approval"
   wait_ui("Разрешить");snap("old-pair-approval")
   print("Old pairing approved via",open_ui("Разрешить"),flush=True)
   for _ in range(10):
    status=self.request("GET","/pair/"+p)
    if status.get("token"):break
    time.sleep(.2)
  assert status.get("trusted") and status.get("token"),"known identity not accepted"
  self.token=status["token"]
  assert self.request("GET","/space")["free"]>0
 def send(self,name,payload):
  digest=hashlib.sha256(payload).hexdigest()
  batch=self.request("POST","/batch")["id"]
  fid=self.request("POST","/offer",{"name":name,"size":len(payload),"batch":batch,"sha256":digest,"resume":True})["id"]
  assert self.request("PUT","/upload/"+fid,payload,{"X-Offset":"0","X-SHA256":digest})["offset"]==len(payload)
  self.request("POST","/upload/"+fid)
  assert self.request("GET","/upload/"+fid)["done"]
  return digest
def confirm_file(name,payload):
 p=[x.strip() for x in adb("shell","find","/sdcard/","-type","f","-name",name,check=False).splitlines() if x.strip().endswith("/"+name)]
 assert len(p)==1,("missing or duplicate fixture",name,p)
 data=adb("exec-out","cat",p[0],binary=True)
 assert data==payload
 return {"name":name,"bytes":len(data),"sha256":hashlib.sha256(data).hexdigest()}
def discover_pinned(pin,oldport,baseline,host):
 end=time.monotonic()+18
 while time.monotonic()<end:
  for port in sorted((ports()-baseline)|{oldport}):
   peer=Pinned(port,pin,host)
   try:
    con=peer.socket(timeout=.5);con.close()
    return peer
   except (AssertionError,OSError,ssl.SSLError,http.client.HTTPException):
    peer.close()
  time.sleep(.2)
 raise AssertionError("Previously paired receiver did not restore its pinned listener in foreground")
old=os.environ["OLD_APK"];new=os.environ["NEW_APK"]
assert adb("shell","getprop","ro.build.version.sdk").strip()=="28"
# No clear/uninstall/reset between old and new.
adb("install","-g",old)
before=package();assert before["version"]==71
adb("shell","am","start","-W","-n",PKG+"/.MainActivity")
wait_ui("hub-tab-TRANSFER")
print("Open old transfer",open_ui("hub-tab-TRANSFER"),flush=True)
print("Start old receive",open_ui("transfer.mode.receive"),flush=True)
wait_ui("QR подключения")
for i in range(10):
 try:
  im=snap("old-native-qr")
  qr=sp.check_output(["zbarimg","--quiet","--raw",str(im)],text=True,stderr=sp.DEVNULL,timeout=10).strip()
  target=urlparse(qr)
  m=re.fullmatch(r"pfm1=(\d+)\.([0-9A-Fa-f]{64})\.[A-Za-z0-9_-]+",target.fragment)
  if m:break
 except (sp.SubprocessError,ValueError):pass
 time.sleep(.2)
else:raise AssertionError("Old signed app did not show a decodable native+browser QR")
port=int(m.group(1));pin=m.group(2).lower();host=target.hostname
# The pin is learned only from the actual signed .23 QR. No user secret.
secret=secrets.token_hex(32)
payload1=b"old signed upgrade fixture\x00\x01"+bytes(range(251))*16
payload2=b"new signed upgrade fixture\x00\x02"+bytes(range(251))*19
names=("qa-v75-upgrade-old.bin","qa-v75-upgrade-new.bin")
peer=Pinned(port,pin,host)
try:peer.pair(secret);peer.send(names[0],payload1)
finally:peer.close()
old_file=confirm_file(names[0],payload1)
snap("old-exact-file")
adb("shell","am","force-stop",PKG)
baseline=ports()
# The direct package-manager upgrade with original signing identity.
adb("install","-r",new)
after=package()
assert after["version"]==75 and before["installed"]==after["installed"] and before["uid"]==after["uid"],(before,after)
first_file_after=confirm_file(names[0],payload1)
assert first_file_after==old_file
start=time.monotonic();adb("shell","am","start","-W","-n",PKG+"/.MainActivity")
# No QR/receive tap after upgrading: same previously approved device must
# automatically be able to pair again on the app's foreground listener.
peer=discover_pinned(pin,port,baseline,host)
try:
 peer.pair(secret,automatic=True)
 ready=time.monotonic()-start
 peer.send(names[1],payload2)
finally:peer.close()
new_file=confirm_file(names[1],payload2)
assert confirm_file(names[0],payload1)==old_file
snap("new-automatic-pinned-receiver")
helper["crashcheck"]("upgrade-v75")
result={"api":28,"before":before,"after":after,"old_data_preserved":old_file,"new_exact_receipt":new_file,"same_pin_after_upgrade":True,"remembered_pair_without_reapproval":True,"foreground_ready_seconds":round(ready,3),"physical_tv":False}
(out/"result.json").write_text(json.dumps(result,ensure_ascii=False,indent=2))
print("PASS",json.dumps(result,ensure_ascii=False),flush=True)
