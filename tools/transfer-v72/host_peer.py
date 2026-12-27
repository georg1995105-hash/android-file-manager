"""One real signed receiver, independent TLS sender on the hosted runner, via ADB forwarding.
Use the UI QR exactly once to pair. No network scans, owner files, OTA or real-device claims."""
import hashlib,json,os,pathlib,re,runpy,secrets,ssl,subprocess,sys,time
from importlib.util import spec_from_file_location,module_from_spec
from urllib.parse import urlparse
pkg="io.personal.filemanager"; out=pathlib.Path("signed-peer-evidence");out.mkdir(exist_ok=True)
def cmd(*args,timeout=35):return subprocess.check_output(list(args),text=True,timeout=timeout).strip()
def sh(*args):return cmd("adb","shell",*args)
def wifiaddr():
 r=subprocess.run(["adb","shell","ip","-4","addr","show","dev","wlan0"],capture_output=True,text=True,timeout=8)
 if r.returncode==0:return r.stdout
 if "does not exist" in (r.stdout+r.stderr).lower() or "cannot find device" in (r.stdout+r.stderr).lower():return ""
 raise RuntimeError("Unable to read disposable AVD Wi-Fi state")
def millis(t):return round((time.monotonic()-t)*1000)
def apk(root):
 f=list(pathlib.Path(root).rglob("*.apk"));assert len(f)==1,f;return f[0]
def digest(p):return hashlib.sha256(p.read_bytes()).hexdigest()
old,new=apk("qa/old"),apk("qa/new")
assert digest(old)=="3813797784d233677658f5505066863281b69e6bba7f1e0c6feeab3d16e28182"
assert digest(new)==os.environ["CANDIDATE_APK_SHA"]
assert "package:"+pkg not in sh("pm","list","packages").splitlines()
fixture=secrets.token_hex(32) # ephemeral, in runner memory, never logged
peername="QA hosted sender";endpoint_pin=None
spec=spec_from_file_location("probe","tools/nexus-qa/transfer_probe.py");p=module_from_spec(spec);spec.loader.exec_module(p)
evidence={}
for version,source,path in [(71,"28babb7b2459c969cf93e526ca1d61759c6d38c4",old),(72,os.environ["CANDIDATE_SHA"],new)]:
 cmd("adb","install","-g",*(["-r"] if version==72 else []),str(path))
 sh("appops","set","--uid",pkg,"MANAGE_EXTERNAL_STORAGE","allow")
 dest=out/str(version);dest.mkdir(exist_ok=True)
 os.environ["NEXUS_SOURCE_SHA"]=source;os.environ["NEXUS_APK_SHA"]=digest(path)
 script="tools/nexus-qa/visual.py";sys.argv=[script,"phone",str(dest)]
 ctx=runpy.run_path(script,run_name="trusted_receiver_foreground")
 _,v=p.receiver_ready(ctx);browser,port,pin,name=p.decode_receiver_qr(ctx,"fixture-native-qr",v)
 if endpoint_pin is None:endpoint_pin=pin
 assert pin==endpoint_pin
 ctx["activate"]("Готово")
 fwd=ctx["shell_forward"](port)
 try:
  peer=p.PinnedNative(browser.hostname,port,fwd,pin)
  pair=peer.request("POST","/pair",{"name":peername,"deviceKey":fixture,"automatic":version==72})["id"]
  if version==71:
   assert peer.request("GET","/pair/"+pair).get("token") is None
   view,_=ctx["wait"]("Разрешить",attempts=12)
   words=" ".join(z for n in view.iter("node") for z in ctx["words"](n))
   assert peername in words and pair[:6].upper() in words
   ctx["activate"]("Разрешить")
  result=p.approved_pair(peer,pair);assert result["trusted"] and result["token"]
  # Freeze the previously witnessed real receiver endpoint, kill the app, and leave the ADB
  # mapping unchanged. Do NOT re-read QR, start Receive, or feed a discovered port after restart.
  sh("am","force-stop",pkg)
  start=time.monotonic();sh("am","start","-n",pkg+"/.MainActivity")
  online=False
  while time.monotonic()-start<5:
   try:
    cert=ssl.get_server_certificate(("127.0.0.1",int(fwd)),timeout=.4)
    if hashlib.sha256(ssl.PEM_cert_to_DER_cert(cert)).hexdigest()==pin:
     online=True;break
   except (OSError,ValueError):pass
   time.sleep(.1)
  row={"apk_sha256":digest(path),"via":"separate hosted TLS sender; ADB forward to cached guest port, not a radio measurement","cached_pin_live":online,"observation_ms":millis(start)}
  if online:
   peer=p.PinnedNative(browser.hostname,port,fwd,pin)
   req=peer.request("POST","/pair",{"name":peername,"deviceKey":fixture,"automatic":True})
   res=p.approved_pair(peer,req["id"]);assert res["trusted"] and res["token"]
   peer.credential=res["token"];row["trusted_ms"]=millis(start)
   payload=bytes((17+i*13)%251 for i in range(65531))
   proof=p.upload_two_chunks(ctx,peer,"v%d-signed-reconnect.bin"%version,payload,native=True)
   row.update(first_file_verified_ms=millis(start),received_bytes=proof["bytes"],received_sha256=proof["sha256"])
  if version==72:
   assert online,"signed candidate did not recover its previously authenticated port within 5s"
   assert not ctx["matches"](ctx["ui"](),"Разрешить")
   wlan=wifiaddr()
   if re.search(r"\binet ",wlan):
    try:
     sh("svc","wifi","disable")
     for _ in range(45):
      if not re.search(r"\binet ",wifiaddr()):break
      time.sleep(.25)
     else:raise AssertionError("emulated Wi-Fi did not disconnect")
    finally:sh("svc","wifi","enable")
    for _ in range(100):
     if re.search(r"\binet ",wifiaddr()):break
     time.sleep(.3)
    else:raise AssertionError("emulated Wi-Fi did not recover")
    peer=p.PinnedNative(browser.hostname,port,fwd,pin)
    req=peer.request("POST","/pair",{"name":peername,"deviceKey":fixture,"automatic":True})
    res=p.approved_pair(peer,req["id"]);assert res["trusted"];peer.credential=res["token"]
    proof=p.upload_two_chunks(ctx,peer,"v72-after-wifi.bin",b"known sender after emulator Wi-Fi recovery",native=True)
    row["emulated_wifi_recovered"]=True;row["post_wifi_bytes"]=proof["bytes"]
   else:row["emulated_wifi_recovered"]="not measured: no associated AVD wlan0"
  evidence[str(version)]=row;(out/"result.json").write_text(json.dumps(evidence,indent=2));print(json.dumps(row),flush=True)
 finally:p.remove_forward(ctx,fwd)
