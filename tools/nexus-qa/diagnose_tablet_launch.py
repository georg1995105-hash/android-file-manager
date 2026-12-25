#!/usr/bin/env python3
"""Read-only startup comparison of two exact signed APKs on one disposable AVD.
No user accounts, no production data, no bypass of native overlays or gate.
"""
import hashlib,json,os,re,subprocess as sp,sys,tempfile,time,uuid,xml.etree.ElementTree as ET
from pathlib import Path
out=Path("nexus-tablet-start-diagnostic");out.mkdir(exist_ok=True)
pkg="io.personal.filemanager"
root_tags={"hub-tab-STORAGE","hub-tab-TRANSFER","hub-tab-LINKS","hub-tab-SETTINGS"}
results=[]

def adb(*args,limit=35):
    try:
        r=sp.run(["adb",*map(str,args)],stdout=sp.PIPE,stderr=sp.PIPE,timeout=limit)
        return r.returncode,r.stdout,r.stderr
    except sp.TimeoutExpired as e:
        return 124,e.stdout or b"", (e.stderr or b"")+b"\nADB command timed out"
def shell(*args,limit=35):
    return adb("shell",*args,limit=limit)
def text(r):
    rc,s,e=r
    return {"rc":rc,"stdout":s.decode(errors="replace")[:32768],"stderr":e.decode(errors="replace")[:4096]}
def record(dst,name,r):
    (dst/(name+".json")).write_text(json.dumps(text(r),ensure_ascii=False,indent=2))
    return r
def prop(n):return shell("getprop",n)[1].decode().strip()
assert prop("ro.kernel.qemu")=="1" or prop("ro.boot.qemu")=="1","Refusing external overlay diagnostics on a non-emulator"
assert prop("ro.build.version.sdk")=="35","Expected only the disposable API35 tablet"

def stash_device_file(dst,kind,command):
    ext="xml" if kind=="hierarchy" else "png"
    remote="/sdcard/Download/.nexus-diag-"+uuid.uuid4().hex+"."+ext
    try:
        cap=record(dst,kind+"-command",shell(*command,remote,limit=25))
        if cap[0]!=0:return None
        target=dst/(kind+"."+ext)
        pull=record(dst,kind+"-pull",adb("pull",remote,str(target),limit=35))
        if pull[0]!=0 or not target.is_file():return None
        data=target.read_bytes()
        if ext=="png" and (data[:8]!=b"\x89PNG\r\n\x1a\n" or data[-12:-8]!=b"\0\0\0\0" or data[-8:-4]!=b"IEND"):
            target.unlink(missing_ok=True)
            return None
        if ext=="xml":
            try:ET.fromstring(data)
            except ET.ParseError:return None
        return target
    finally:
        shell("rm","-f",remote)
def focused_snapshot(dst):
    activity=shell("dumpsys","activity","activities")
    window=shell("dumpsys","window","windows")
    policy=shell("dumpsys","window","policy")
    user=shell("dumpsys","user")
    packages=shell("dumpsys","package",pkg)
    def filtered(name,r,regex,limit=60):
        rc,data,err=r
        lines=[l[:480] for l in data.decode(errors="replace").splitlines() if re.search(regex,l,re.I)]
        (dst/(name+".txt")).write_text("\n".join(lines[:limit])+"\n")
        return lines
    ar=filtered("activity",activity,r"mResumedActivity|topResumedActivity|ResumedActivity|mFocusedApp|io\.personal\.filemanager|PermissionController|SetupWizard|Keyguard")
    wr=filtered("windows",window,r"mCurrentFocus|mFocusedApp|mObscuringWindow|mTopFullscreenOpaqueWindowState|Window\{.*(?:Keyguard|PermissionController|SetupWizard|nexuslauncher|io\.personal\.filemanager)")
    kr=filtered("keyguard",policy,r"keyguard|screenOn|awake|interactive|lockscreen|occluded")
    ur=filtered("user",user,r"UserInfo|RUNNING_UNLOCKED|RUNNING_LOCKED|state=|unlocked")
    pr=filtered("package",packages,r"versionCode|versionName|User 0:|granted=|MANAGE_EXTERNAL_STORAGE|enabled=|stopped=")
    record(dst,"appops",shell("appops","get","--uid",pkg,"MANAGE_EXTERNAL_STORAGE"))
    for name,args in [("boot",("getprop","sys.boot_completed")),("size",("wm","size")),("density",("wm","density")),
        ("rotation",("settings","get","system","user_rotation")),("pid",("pidof",pkg))]:
        record(dst,name,shell(*args))
    return {"activity":ar,"window":wr,"keyguard":kr,"user":ur}
def hub_tree(path):
    if path is None:return {"packages":[],"tags":[],"focused":[],"labels":[]}
    root=ET.parse(path).getroot()
    nodes=list(root.iter("node"))
    tags={n.get("resource-id","").split("/")[-1] for n in nodes if n.get("package")==pkg}
    focused=[{k:n.get(k,"") for k in ("package","class","text","content-desc","resource-id","bounds")} for n in nodes if n.get("focused")=="true"]
    labels=[{k:n.get(k,"")[:250] for k in ("package","class","text","content-desc","bounds")} for n in nodes if n.get("text") or n.get("content-desc")]
    return {"packages":sorted({n.get("package","") for n in nodes}),"tags":sorted(tags & root_tags),"focused":focused[:12],"labels":labels[:60]}
def app_log(dst):
    r=adb("logcat","-d","-t","5000","-v","threadtime",limit=35)
    lines=r[1].decode(errors="replace").splitlines()
    hit=set()
    for i,l in enumerate(lines):
        if re.search(r"io\.personal\.filemanager|FATAL EXCEPTION|AndroidRuntime|ANR in|am_crash|am_anr|nexuslauncher|PermissionController|SetupWizard|Keyguard|Application Not Responding|Force finishing activity",l,re.I):
            hit.update(range(max(0,i-2),min(len(lines),i+9)))
    (dst/"focused-logcat.txt").write_text("\n".join(lines[i][:700] for i in sorted(hit)[-450:]))
def prepare_orientation(dst,orientation):
    for name,args in [("wm-size",("wm","size","1000x1600")),("wm-density",("wm","density","180")),("rotation-auto",("settings","put","system","accelerometer_rotation","0")),("rotation",("settings","put","system","user_rotation","1" if orientation=="landscape" else "0"))]:
        if record(dst,"provision-"+name,shell(*args))[0]!=0:raise RuntimeError("AVD provisioning failed: "+name)
    time.sleep(1)
def launch_once(version,orientation):
    dst=out/(version+"-"+orientation);dst.mkdir(exist_ok=True)
    prepare_orientation(dst,orientation)
    # This is the exact normal entry point used by visual.py, once instead
    # of 16 cascading route retries. Do not dismiss an unknown overlay.
    record(dst,"force-stop",shell("am","force-stop",pkg))
    start=record(dst,"activity-start",shell("am","start","-W","-n",pkg+"/.MainActivity",limit=45))
    full=[]
    for i in range(6):
        sub=dst/("poll-"+str(i+1));sub.mkdir()
        state=focused_snapshot(sub)
        xml=stash_device_file(sub,"hierarchy",("uiautomator","dump"))
        tree=hub_tree(xml);tree["poll"]=i+1
        (sub/"summary.json").write_text(json.dumps(tree,ensure_ascii=False,indent=2))
        full.append(tree)
        if set(tree["tags"])==root_tags:break
        time.sleep(.5)
    png=stash_device_file(dst,"foreground",("screencap","-p"))
    # Explicitly label overlays as diagnostics, never design-acceptance screenshots.
    last=full[-1] if full else {}
    state=focused_snapshot(dst);app_log(dst)
    resumed=any(pkg+"/.MainActivity" in x or pkg+"/io.personal.filemanager.MainActivity" in x for x in state["activity"] if "resumed" in x.lower() or "focused" in x.lower())
    ready=start[0]==0 and set(last.get("tags",[]))==root_tags and resumed
    result={"version":version,"orientation":orientation,"status":"pass" if ready else "fail","activityStart":text(start),
            "hubTags":last.get("tags",[]),"foregroundPackages":last.get("packages",[]),"resumedApp":resumed,
            "foregroundEvidence":("foreground.png" if png else None),"proofDirectory":dst.name}
    results.append(result);print(json.dumps(result,ensure_ascii=False))
    return ready
def install(version,apk,sha):
    dst=out/(version+"-install");dst.mkdir()
    assert hashlib.sha256(Path(apk).read_bytes()).hexdigest()==sha
    argv=["install","-g","-r",apk] if version=="ed5-prior" else ["install","-r",apk]
    r=record(dst,"adb-install",adb(*argv,limit=75));print(version,"install",text(r))
    if r[0]!=0 or b"Success" not in r[1]:
        results.append({"version":version,"status":"fail","error":"adb install failed","proofDirectory":dst.name});return False
    r=record(dst,"permission",shell("appops","set","--uid",pkg,"MANAGE_EXTERNAL_STORAGE","allow"))
    if r[0]!=0:
        results.append({"version":version,"status":"fail","error":"normal AVD appop provisioning failed","proofDirectory":dst.name});return False
    record(dst,"wake",shell("input","keyevent","KEYCODE_WAKEUP"))
    record(dst,"normal-unlock",shell("wm","dismiss-keyguard"))
    return True
try:
    for label,apk,sha in (("ed5-prior",os.environ["NEXUS_DIAG_OLD_APK"],os.environ["NEXUS_DIAG_OLD_SHA"]),
                          ("6e80-current",os.environ["NEXUS_DIAG_NEW_APK"],os.environ["NEXUS_DIAG_NEW_SHA"])):
        if not install(label,apk,sha):continue
        if launch_once(label,"landscape"):launch_once(label,"portrait")
        # Even if baseline fails, compare candidate on this same AVD. No
        # reinstall/force-stop loops and no clearing settings or changing app.
finally:
    manifest={"diagnosticOnly":True,"notReleaseGate":True,"harnessSha":os.environ["GITHUB_SHA"],
              "oldSourceSha":os.environ["NEXUS_DIAG_OLD_SOURCE"],"oldApkSha256":os.environ["NEXUS_DIAG_OLD_SHA"],
              "newSourceSha":os.environ["NEXUS_DIAG_NEW_SOURCE"],"newApkSha256":os.environ["NEXUS_DIAG_NEW_SHA"],
              "api":35,"model":prop("ro.product.model"),"results":results}
    (out/"manifest.json").write_text(json.dumps(manifest,ensure_ascii=False,indent=2))
if len(results)!=4 or any(x["status"]!="pass" for x in results):sys.exit(1)
