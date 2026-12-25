#!/usr/bin/env python3
"""AVD-only startup preflight. It is not a functional or release-acceptance substitute."""
import argparse,hashlib,json,re,subprocess as sp,sys,tempfile,time,uuid,xml.etree.ElementTree as ET
from pathlib import Path
P=argparse.ArgumentParser()
P.add_argument("phase",choices=["prepare","launch"])
P.add_argument("orientation",choices=["landscape","portrait"])
P.add_argument("out",type=Path)
a=P.parse_args()
a.out.mkdir(parents=True,exist_ok=True)
pkg="io.personal.filemanager"
root_tags={"hub-tab-STORAGE","hub-tab-TRANSFER","hub-tab-LINKS","hub-tab-SETTINGS"}
rotation="1" if a.orientation=="landscape" else "0"
expected_dimensions=(1600,1000) if a.orientation=="landscape" else (1000,1600)
journal=[]
recovery_used=False
last_xml=None
last_state={}
actual_start=None

def adb(*args,limit=20):
    try:
        p=sp.run(["adb",*map(str,args)],stdout=sp.PIPE,stderr=sp.PIPE,timeout=limit)
        return p.returncode,p.stdout,p.stderr
    except sp.TimeoutExpired as e:
        return 124,e.stdout or b"", (e.stderr or b"")+b"\nCommand timed out"
def shell(*args,limit=20):return adb("shell",*args,limit=limit)
def output(r):return r[1].decode(errors="replace").strip()
def brief(r,max_chars=2500):
    return {"rc":r[0],"stdout":output(r)[:max_chars],"stderr":r[2].decode(errors="replace")[:2000]}
def record(name,r):
    journal.append({"operation":name,**brief(r)})
    return r
def checked(name,*args):
    r=record(name,shell(*args))
    if r[0]:raise AssertionError(f"AVD operation failed: {name}, rc={r[0]}")
    return output(r)
def prop(n):return output(shell("getprop",n))
def small_filtered(args,regex,limit=50):
    r=shell(*args)
    ls=[l[:500] for l in output(r).splitlines() if re.search(regex,l,re.I)]
    return ls[:limit]
def state():
    boot=prop("sys.boot_completed")=="1"
    user=small_filtered(("dumpsys","user"),r"Started users state|UserInfo\{0:|State: RUNNING_")
    user_text="\n".join(user)
    unlocked=True if re.search(r"Started users state:\s*\[0=RUNNING_UNLOCKED(?:,|\])",user_text) else False if re.search(r"Started users state:\s*\[0=RUNNING_(?:LOCKED|UNLOCKING)(?:,|\])",user_text) else None
    if unlocked is None:
        # Some Android system images instead provide the direct shell query.
        q=output(shell("cmd","user","is-user-unlocked","0")).strip().lower()
        if q in ("true","false"):unlocked=q=="true"
    policy=small_filtered(("dumpsys","window","policy"),r"interactiveState|mScreenOnFully|isKeyguardShowing|mKeyguardShowing|KeyguardShowing|mAwake|mScreenOn")
    power=small_filtered(("dumpsys","power"),r"mWakefulness=|mInteractive=|Display Power: state=")
    activity=small_filtered(("dumpsys","activity","activities"),r"topResumedActivity=|mResumedActivity|ResumedActivity:|mCurrentFocus=|isKeyguardShowing|mKeyguardShowing|KeyguardShowing")
    combined="\n".join(policy+power+activity)
    # Current WindowPolicy delegate reported this exact field in the successful AVD.
    pi=re.search(r"interactiveState=INTERACTIVE_STATE_(AWAKE|ASLEEP|GOING_TO_SLEEP|WAKING)\b","\n".join(policy))
    if pi:interactive=True if pi[1]=="AWAKE" else False if pi[1] in ("ASLEEP","GOING_TO_SLEEP") else None
    else:
        awake=bool(re.search(r"(?m)^\s*(?:mInteractive=true|mWakefulness=Awake)\b","\n".join(power)))
        sleeping=bool(re.search(r"(?m)^\s*(?:mInteractive=false|mWakefulness=(?:Asleep|Dozing)|Display Power: state=OFF)\b","\n".join(power)))
        interactive=True if awake and not sleeping else False if sleeping else None
    kg=re.findall(r"\b(?:isKeyguardShowing|mKeyguardShowing|KeyguardShowing)\s*=\s*(true|false)\b",combined)
    locked=True if "true" in kg else False if "false" in kg else None
    settings=output(shell("settings","get","system","user_rotation"))
    return {"bootCompleted":boot,"userUnlocked":unlocked,"interactive":interactive,"keyguard":locked,
            "userRotation":settings,"userEvidence":user,"windowPolicyEvidence":policy,
            "powerEvidence":power,"activityEvidence":activity}
def capture(kind,keep=False):
    """Use ADB file transport on the disposable AVD only; no screenshot bypass."""
    ext="png" if kind=="foreground" else "xml"
    remote="/sdcard/Download/.nexus-startup-"+uuid.uuid4().hex+"."+ext
    args=("screencap","-p") if ext=="png" else ("uiautomator","dump")
    try:
        result=shell(*args,remote,limit=20)
        if result[0]:record(kind+"-capture-failed",result);return None
        with tempfile.TemporaryDirectory(prefix="nexus-startup-") as tmp:
            local=Path(tmp)/("capture."+ext)
            pull=adb("pull",remote,str(local),limit=20)
            if pull[0] or not local.is_file():record(kind+"-pull-failed",pull);return None
            data=local.read_bytes()
        if ext=="png":
            # Require actual Android PNG, not diagnostic stdout or synthesized screenshot.
            if data[:8]!=b"\x89PNG\r\n\x1a\n" or data[-12:-8]!=b"\0\0\0\0" or data[-8:-4]!=b"IEND":return None
        else:
            try:ET.fromstring(data)
            except ET.ParseError:return None
        if keep:
            dest=a.out/(kind+"."+ext)
            dest.write_bytes(data)
        return data
    finally:
        shell("rm","-f",remote)
def geometry():
    p=capture("foreground")
    if p is None:return None
    return (int.from_bytes(p[16:20],"big"),int.from_bytes(p[20:24],"big"))
def configuration():
    return {"size":output(shell("wm","size")),"density":output(shell("wm","density")),
            "rotation":output(shell("settings","get","system","user_rotation")),
            "autoRotation":output(shell("settings","get","system","accelerometer_rotation"))}
rotation_reapply_used=False
def configure():
    before=configuration()
    if "Override size: 1000x1600" not in before["size"]:checked("tablet-size","wm","size","1000x1600")
    if "Override density: 180" not in before["density"]:checked("tablet-density","wm","density","180")
    # Display reconfiguration can invalidate the earlier rotation snapshot.
    # Always explicitly lock auto-rotation off before setting user_rotation.
    checked("tablet-auto-rotation","settings","put","system","accelerometer_rotation","0")
    checked("tablet-user-rotation","settings","put","system","user_rotation",rotation)
def reapply_rotation(conf,dimensions=None):
    global rotation_reapply_used
    mismatched=(conf["rotation"]!=rotation or conf["autoRotation"]!="0" or
        (dimensions is not None and tuple(dimensions)!=expected_dimensions))
    if rotation_reapply_used or not mismatched:return False
    rotation_reapply_used=True
    journal.append({"operation":"single-observed-rotation-reapply","configuration":conf,"dimensions":dimensions})
    checked("reassert-auto-rotation","settings","put","system","accelerometer_rotation","0")
    checked("reassert-requested-rotation","settings","put","system","user_rotation",rotation)
    return True
def confirmed_problem(s,dimensions=None):
    if not s["bootCompleted"]:return False
    return s["interactive"] is False or s["keyguard"] is True or (dimensions is not None and tuple(dimensions)!=expected_dimensions)
def recover(s,dimensions=None):
    global recovery_used
    if recovery_used or not confirmed_problem(s,dimensions):return False
    wrong_dimensions=dimensions is not None and tuple(dimensions)!=expected_dimensions
    # The existing confirmed wrong-pixel-geometry recovery and a settings
    # mismatch share one bounded rotation reapply, not two recovery loops.
    if wrong_dimensions and rotation_reapply_used and s["interactive"] is not False and s["keyguard"] is not True:
        return False
    recovery_used=True
    journal.append({"operation":"single-confirmed-standard-recovery","state":{"interactive":s["interactive"],"keyguard":s["keyguard"],"dimensions":dimensions}})
    if s["interactive"] is False:checked("normal-wakeup","input","keyevent","KEYCODE_WAKEUP")
    if s["keyguard"] is True:record("normal-dismiss-keyguard",shell("wm","dismiss-keyguard"))
    if wrong_dimensions:
        reapply_rotation(configuration(),dimensions)
    return True
def configuration_applied(conf):
    return ("Override size: 1000x1600" in conf["size"] and
            "Override density: 180" in conf["density"] and
            conf["rotation"]==rotation and conf["autoRotation"]=="0")
def normal_state(s):
    return (s["bootCompleted"] and s["userUnlocked"] is True and
            s["interactive"] is True and s["keyguard"] is False)
def await_ready(timeout=45):
    global last_state
    deadline=time.monotonic()+timeout
    configured=False
    while time.monotonic()<deadline:
        s=state();last_state=s
        if normal_state(s) and not configured:
            configure();configured=True
            time.sleep(1);continue
        if normal_state(s) and configured:
            conf=configuration()
            s["configuration"]=conf
            if configuration_applied(conf):
                # Before the candidate launches, Android's foreground launcher can
                # lock its own portrait orientation despite the requested user
                # rotation. Validate configuration now; validate real app pixels
                # only after the actual MainActivity is focused and resumed.
                return s
            # A real post-write mismatch was observed. Reapply once, then
            # require a fresh actual size/density/auto/user-rotation read.
            if reapply_rotation(conf):
                time.sleep(1);continue
        recover(s,None)
        time.sleep(.8)
    raise AssertionError("AVD did not prove boot/user-unlocked/interactive/keyguard-free/requested wm size, density and rotation settings")
def root_tree(data):
    if not data:return {"tags":[],"packages":[],"labels":[]}
    root=ET.fromstring(data)
    nodes=list(root.iter("node"))
    def valid_bounds(n):
        b=[int(x) for x in re.findall(r"-?\d+",n.get("bounds",""))]
        return len(b)==4 and b[2]>b[0] and b[3]>b[1]
    tags={n.get("resource-id","").split("/")[-1] for n in nodes if n.get("package")==pkg and valid_bounds(n)}
    labels=[{k:n.get(k,"")[:250] for k in ("package","class","text","content-desc","resource-id","bounds","focused")}
            for n in nodes if n.get("text") or n.get("content-desc") or n.get("focused")=="true"]
    return {"tags":sorted(tags & root_tags),"packages":sorted({n.get("package","") for n in nodes}),"labels":labels[:70]}
def app_foreground(s):
    actual="\n".join(s["activityEvidence"])
    resumed=bool(re.search(r"(?m)^\s*(?:topResumedActivity|mResumedActivity|ResumedActivity)\s*[:=].*io\.personal\.filemanager/(?:\.MainActivity|io\.personal\.filemanager\.MainActivity)",actual))
    focus=bool(re.search(r"(?m)^\s*mCurrentFocus=Window\{[^\n]*io\.personal\.filemanager/(?:\.MainActivity|io\.personal\.filemanager\.MainActivity)",actual))
    return resumed and focus
def launch():
    global actual_start,last_xml,last_state
    def start():
        global actual_start
        actual_start=brief(record("normal-MainActivity-intent",shell("am","start","-W","-n",pkg+"/.MainActivity",limit=35)))
    start()
    deadline=time.monotonic()+45
    wrong_geometry_since=None
    while time.monotonic()<deadline:
        s=state();last_state=s
        xx=capture("hierarchy");last_xml=xx or last_xml
        tree=root_tree(xx)
        dims=None
        if normal_state(s) and app_foreground(s):
            dims=geometry()
            s["actualDimensions"]=dims
            conf=configuration()
            s["configuration"]=conf
            if reapply_rotation(conf):
                time.sleep(1);continue
            if actual_start["rc"]==0 and set(tree["tags"])==root_tags and configuration_applied(conf) and dims==expected_dimensions:
                # A screenshot while another package is focused serves no
                # purpose as proof. Verify foreground again after capture.
                end=state()
                if normal_state(end) and app_foreground(end):
                    (a.out/"hub.xml").write_bytes(xx)
                    return {"actualHubTags":tree["tags"],"foreground":True,"activityStart":actual_start,
                            "actualDimensions":dims,"configuration":conf}
            if dims is not None and dims!=expected_dimensions:
                if wrong_geometry_since is None:wrong_geometry_since=time.monotonic()
            else:wrong_geometry_since=None
        else:wrong_geometry_since=None
        # A foreign launcher's orientation cannot authorize recovery. Let a
        # newly resumed app finish rotation, then allow one normal reassertion
        # only if the app remains foreground with a wrong measured geometry.
        confirmed_dims=dims if wrong_geometry_since is not None and time.monotonic()-wrong_geometry_since>=3 else None
        if recover(s,confirmed_dims):start()
        time.sleep(.7)
    raise AssertionError("Normal MainActivity launch did not prove actual focused/resumed package, four visible hub tabs, requested wm configuration and expected screenshot dimensions")
def save_failure():
    # Environment already verified disposable qemu; overlay image is diagnostic,
    # never entered in normal app screenshot/manifest list. Respect FLAG_SECURE.
    capture("foreground",keep=True);xx=capture("hierarchy",keep=True)
    if xx is None and last_xml is not None:(a.out/"last-hierarchy.xml").write_bytes(last_xml)
    for name,args,regex in [
        ("focused-activity",("dumpsys","activity","activities"),r"topResumedActivity|mResumedActivity|ResumedActivity|mCurrentFocus|Keyguard|io\.personal\.filemanager|PermissionController|SetupWizard|nexuslauncher"),
        ("focused-window",("dumpsys","window","windows"),r"mCurrentFocus|mFocusedApp|Window\{.*(?:Keyguard|PermissionController|SetupWizard|nexuslauncher|io\.personal\.filemanager)"),
        ("permission-state",("dumpsys","package",pkg),r"versionCode|versionName|User 0:|granted=|MANAGE_EXTERNAL_STORAGE|enabled=|stopped=")]:
        (a.out/(name+".txt")).write_text("\n".join(small_filtered(args,regex,90)))
    record("appops-get",shell("appops","get","--uid",pkg,"MANAGE_EXTERNAL_STORAGE"))
    log=adb("logcat","-d","-t","3000","-v","threadtime",limit=20)
    lines=output(log).splitlines()
    hit=set()
    for i,line in enumerate(lines):
        if re.search(r"io\.personal\.filemanager|FATAL EXCEPTION|AndroidRuntime|ANR in|am_crash|am_anr|nexuslauncher|PermissionController|SetupWizard|Keyguard",line,re.I):
            hit.update(range(max(0,i-2),min(len(lines),i+7)))
    (a.out/"filtered-logcat.txt").write_text("\n".join(lines[i][:700] for i in sorted(hit)[-220:]))

# Do not read/capture anything on attached physical hardware.
assert prop("ro.kernel.qemu")=="1" or prop("ro.boot.qemu")=="1","AVD-only preflight requires emulator"
assert prop("ro.build.version.sdk")=="35","Expected designated API35 tablet AVD"
result={"phase":a.phase,"orientation":a.orientation,"proofOnly":True,"status":"fail"}
try:
    # Only the tested application, exactly as the regular cold launch.
    if a.phase=="launch":checked("cold-start-test-app","am","force-stop",pkg)
    ready=await_ready()
    result["ready"]=ready
    if a.phase=="launch":result.update(launch())
    result["status"]="pass"
except Exception as exc:
    result["error"]=str(exc)[:300]
    try:save_failure()
    except Exception as diagnostic_error:result["diagnosticError"]=str(diagnostic_error)[:200]
finally:
    result["recoveryUsed"]=recovery_used
    result["lastState"]=last_state
    result["operations"]=journal
    if actual_start:result["activityStart"]=actual_start
    (a.out/"result.json").write_text(json.dumps(result,ensure_ascii=False,indent=2))
    print("AVD startup preflight",a.phase,a.orientation,result["status"],result.get("error",""))
if result["status"]!="pass":sys.exit(1)
