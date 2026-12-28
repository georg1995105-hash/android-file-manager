#!/usr/bin/env python3
"""Black-box acceptance on a disposable Android emulator. All captures come from the installed APK."""
import argparse, collections, hashlib, json, os, re, shlex, struct, tempfile, uuid, zlib, subprocess as sp, sys, time, urllib.request, xml.etree.ElementTree as ET
from pathlib import Path
P = argparse.ArgumentParser()
P.add_argument("role", choices=["phone", "tablet-landscape", "tablet-portrait", "tv"])
P.add_argument("out", type=Path)
P.add_argument("--seed-vc67", action="store_true")
a = P.parse_args()
out = a.out
out.mkdir(parents=True, exist_ok=True)
pkg = "io.personal.filemanager"
tv = a.role == "tv"
events = []
images = []
issues = []
def cmd(args, limit=30, check=True):
    return sp.run(args, stdout=sp.PIPE, stderr=sp.PIPE, check=check, timeout=limit).stdout
def shell(*args): return cmd(["adb","shell",*map(str,args)]).decode(errors="replace").strip()
def key(k): shell("input","keyevent",k)
def _non_tv_ui():
    for _ in range(3):
        try:
            shell("uiautomator","dump","/sdcard/window_nexus.xml")
            return ET.fromstring(cmd(["adb","exec-out","cat","/sdcard/window_nexus.xml"]))
        except (ET.ParseError, sp.SubprocessError): time.sleep(.35)
    raise AssertionError("Android did not return valid UI hierarchy")
_tv_api = None

def ui():
    if not tv:
        if not a.seed_vc67:
            return _non_tv_ui()
        # A stale shared XML dump can report the previous tab under a new modal.
        v=fresh_launch_ui()
        return fresh_launch_ui() if legacy_update_later(v) else v
    global _tv_api
    if _tv_api is None:
        _tv_api = shell("getprop", "ro.build.version.sdk")
    if _tv_api == "28":
        # Public, live interactive-window observation; no reuse of stock
        # active-window dump behind a modal or native input method.
        from tv_window_dump import read_windows
        return read_windows()
    # The Android9 CLI can report idle/root errors without a failing process
    # status. Never reuse yesterday's or the previous window's XML.
    last = None
    for _ in range(3):
        file = "/data/local/tmp/nexus-ui-" + uuid.uuid4().hex + ".xml"
        try:
            status = shell("uiautomator", "dump", file)
            if "error:" in status.lower():
                raise RuntimeError(status[:160])
            root = ET.fromstring(cmd(["adb", "exec-out", "cat", file]))
            if root.tag != "hierarchy" or root.find(".//node") is None:
                raise RuntimeError("Empty UI hierarchy")
            return root
        except (ET.ParseError, sp.SubprocessError, RuntimeError) as err:
            last = err
        finally:
            cmd(["adb", "shell", "rm", "-f", file], check=False)
        time.sleep(.25)
    raise AssertionError(f"Android did not return fresh UI hierarchy: {last}")

def bounds(n):
    v=[int(x) for x in re.findall(r"-?\d+",n.get("bounds",""))]
    return tuple(v) if len(v)==4 else (0,0,0,0)
def words(n): return [x for x in (n.get("text",""),n.get("content-desc","")) if x]
def match(v,x): return (v.casefold().strip().startswith(x[1:].casefold()) if x.startswith("~") else v.casefold().strip()==x.casefold())
def visible(n):
    x,y,r,b=bounds(n)
    return r>x and b>y
def matches(root,opts):
    if isinstance(opts,str):opts=(opts,)
    return [n for n in root.iter("node") if visible(n) and any((x.startswith("@") and n.get("resource-id","").split("/")[-1]==x[1:]) or (not x.startswith("@") and any(match(t,x) for t in words(n))) for x in opts)]
def wait(opts,attempts=4):
    for _ in range(attempts):
        v=ui();ans=matches(v,opts)
        if ans:return v,ans[0]
        time.sleep(.3)
    raise AssertionError(f"Not visible: {opts}")
def focus(root):
    return next((n for n in root.iter("node") if n.get("focused")=="true" and visible(n)),None)
def parent(root,n):
    return next((p for p in root.iter() if n in list(p)),None)
def unit(root,n,pred):
    x=n
    while x is not None:
        if pred(x):return x
        x=parent(root,x)
    return n
def target_for(root,n):
    return unit(root,n,lambda e:(e.get("clickable")=="true" or e.get("focusable")=="true") and visible(e))
def center(n):
    x,y,r,b=bounds(n);return ((x+r)//2,(y+b)//2)
def independent(n):
    return (n.get("clickable")=="true" or n.get("focusable")=="true" or
            n.get("checkable")=="true" or n.get("class")=="android.widget.EditText")
def hit(f,c):
    # A separately actionable nested icon is NOT equivalent to its containing
    # row: accepting ancestry here sent D-pad Center to the row instead of ⋮.
    if f is c or bounds(f)==bounds(c):return True
    if c in list(f.iter()):return not independent(c)
    if f in list(c.iter()):return not independent(f)
    return False
def within_card(f,c):
    # Used only as a return-to-entity assertion, never for activating an action.
    return f is c or bounds(f)==bounds(c) or f in list(c.iter()) or c in list(f.iter())
def fid(n):
    return (bounds(n), n.get("class"), tuple(words(n)))
def choose_direction(cx,cy,tx,ty):
    dx,dy=tx-cx,ty-cy
    a1="22" if dx>0 else "21"; b1="20" if dy>0 else "19"
    return ([a1,b1] if abs(dx)>=abs(dy) else [b1,a1])+[z for z in ("19","20","21","22") if z not in (a1,b1)]
def remote(opts,target_box=None):
    # Traverse the platform's *actual* focus graph. No touches or RequestFocus shortcuts.
    visited=set();graph=collections.defaultdict(dict);tried=collections.defaultdict(set)
    for step in range(75):
        v=ui();f=focus(v);ns=matches(v,opts)
        if not ns: raise AssertionError(f"TV target off viewport: {opts}")
        ds=[target_for(v,n) for n in ns];dest=next((x for x in ds if bounds(x)==target_box),ds[0])
        if f is None: key(20);continue
        if hit(f,dest):return f
        pos=fid(f);visited.add(pos);dirs=choose_direction(*center(f),*center(dest))
        k=next((k for k in dirs if k not in tried[pos]),None)
        if k is None:
            queue=collections.deque([(pos,[])]); seen={pos}; route=[]
            while queue:
                s,path=queue.popleft()
                if any(d not in tried[s] for d in ("19","20","21","22")):
                    route=path;break
                for d,z in graph[s].items():
                    if z not in seen:seen.add(z);queue.append((z,path+[d]))
            if not route:break
            for d in route:key(d)
            continue
        tried[pos].add(k);key(k)
        after=focus(ui())
        if after is not None:graph[pos][k]=fid(after)
    raise AssertionError(f"TV D-pad unreachable: {opts}")
def activate(opts):
    v=ui();found=matches(v,opts)
    if not found:
        for direction in ("down","up"):
            for _ in range(5):
                if tv:key(20 if direction=="down" else 19)
                else:
                    area=next((n for n in v.iter("node") if n.get("scrollable")=="true" and visible(n)),None)
                    if area is None:break
                    x1,y1,x2,y2=bounds(area); x=(x1+x2)//2; dy=y2-y1
                    h1,h2=int(y1+dy*.76),int(y1+dy*.32)
                    if direction=="up":h1,h2=h2,h1
                    shell("input","swipe",x,h1,x,h2,"260")
                v=ui();found=matches(v,opts)
                if found:break
            if found:break
    if not found: raise AssertionError(f"Unreachable by scrolling: {opts}")
    n=found[0]
    if tv:remote(opts);key(23)
    else:shell("input","tap",*center(target_for(v,n)))
    time.sleep(.25)
def validate_png(png):
    assert png[:8]==b"\x89PNG\r\n\x1a\n", "Non-PNG frame"
    cursor=8;ihdr=False
    while cursor+12<=len(png):
        size=int.from_bytes(png[cursor:cursor+4],"big")
        end=cursor+12+size
        assert end<=len(png), "Truncated PNG chunk"
        kind=png[cursor+4:cursor+8];payload=png[cursor+8:end-4]
        assert zlib.crc32(kind+payload)&0xffffffff==int.from_bytes(png[end-4:end],"big"),"PNG CRC mismatch"
        if not ihdr:
            assert kind==b"IHDR" and size==13,"Missing PNG IHDR"
            assert all(struct.unpack(">II",payload[:8])),"Invalid PNG dimensions"
            ihdr=True
        if kind==b"IEND":
            assert size==0 and end==len(png),"Incomplete PNG termination"
            return
        cursor=end
    raise AssertionError("Missing complete PNG IEND")

def capture_png():
    # Use the same reliable ADB Sync/file path as byte-transfer acceptance,
    # not command stdout. Retry only transient capture errors, never bypass
    # Android FLAG_SECURE on protected windows.
    last=None
    for _ in range(3):
        device="/sdcard/Download/.nexus-shot-"+uuid.uuid4().hex+".png"
        try:
            with tempfile.TemporaryDirectory(prefix="nexus-capture-") as tmp:
                path=Path(tmp)/"screenshot.png"
                shell("screencap","-p",device)
                sha=shell("sha256sum",device).split()[0].lower()
                cmd(["adb","pull",device,str(path)],limit=45)
                png=path.read_bytes()
                assert hashlib.sha256(png).hexdigest()==sha,"Device screenshot file SHA mismatch"
                validate_png(png)
                return png
        except (sp.SubprocessError,OSError,AssertionError,IndexError) as e:
            last=e
        finally:cmd(["adb","shell","rm","-f",device],check=False)
        time.sleep(.25)
    raise AssertionError(f"Unable to capture an original PNG after bounded retries: {last}")

def snap(name, observed=None, png=None):
    v=ui() if observed is None else observed
    if not any(n.get("package")==pkg for n in v.iter("node")):
        raise AssertionError("Expected app in foreground: "+name)
    if png is None:
        png=capture_png()
    else:
        validate_png(png)
    path=out/(name+".png");path.write_bytes(png)
    ET.ElementTree(v).write(out/(name+".xml"),encoding="utf-8",xml_declaration=True)
    images.append({"name":name,"file":path.name,"sha256":hashlib.sha256(png).hexdigest(),
                   "width":int.from_bytes(png[16:20],"big"),"height":int.from_bytes(png[20:24],"big")})
    return v

def secure_vault_entry():
    # VaultScreen intentionally sets WindowManager.FLAG_SECURE. Keep that
    # protection, do not enter any secret, screenshot protected contents or
    # substitute an invented screen. Prove the locked entry and Back by UI.
    v,_=wait("PIN · 4 цифры")
    assert matches(v,"Личный сейф")
    assert matches(v,("Продолжить","Открыть")),"Missing actual vault entry action"
    # Record only the non-secret, locked initial hierarchy; never a PIN/value.
    ET.ElementTree(v).write(out/"vault-locked-entry.xml",encoding="utf-8",xml_declaration=True)

class StartupProofRejected(AssertionError):
    """Terminal actual startup proof failure; dependent checks are not executable."""

def check(fn):
    try:fn();events.append({"check":fn.__name__,"status":"pass"})
    except Exception as exc:
        events.append({"check":fn.__name__,"status":"fail","error":str(exc)[:280]})
        fatal=isinstance(exc,StartupProofRejected)
        if not fatal or not getattr(exc,"evidence_captured",False):
            try:snap("failure-"+fn.__name__)
            except Exception:pass
            if fatal:exc.evidence_captured=True
        if fatal:raise
def fresh_launch_ui():
    # r2 proved that stock CLI reuse can return the previous active window.
    # Only startup needs this independent non-TV observation; existing TV9
    # interactive-window driver remains untouched.
    if tv:return ui()
    last=None
    for _ in range(2):
        path="/data/local/tmp/nexus-launch-"+uuid.uuid4().hex+".xml"
        try:
            status=shell("uiautomator","dump",path)
            if "error:" in status.lower():raise ValueError(status[-150:])
            root=ET.fromstring(cmd(["adb","exec-out","cat",path],limit=15))
            if root.tag!="hierarchy" or root.find(".//node") is None:raise ValueError("empty hierarchy")
            return root
        except (OSError,ValueError,ET.ParseError,sp.SubprocessError) as e:last=e
        finally:cmd(["adb","shell","rm","-f",path],check=False)
    raise AssertionError("fresh startup XML unavailable: "+str(last))

def pixel_launcher_anr(root,focus_text):
    # Both independent conditions must be true. Never dismiss the app's own ANR
    # or an unrelated Android alert, even if it has an identical button.
    exact_window=any("mCurrentFocus" in line and
        re.search(r"Application Not Responding: com[.]google[.]android[.]apps[.]nexuslauncher(?:[}]|[ ]|$)",line)
        for line in focus_text.splitlines())
    exact_title=any(n.get("package")=="android" and
        n.get("resource-id")=="android:id/alertTitle" and
        n.get("text")=="Pixel Launcher isn't responding" and visible(n)
        for n in root.iter("node"))
    return exact_window and exact_title

def launcher_recovery_evidence(label,root,focus_text,resumed_text):
    # These are genuine disposable-emulator captures, not candidate screenshot passes.
    (out/(label+".png")).write_bytes(capture_png())
    ET.ElementTree(root).write(out/(label+".xml"),encoding="utf-8",xml_declaration=True)
    (out/(label+"-window.txt")).write_text("\n".join(
        line for line in focus_text.splitlines() if "mCurrentFocus" in line or "mFocusedApp" in line))
    (out/(label+"-activity.txt")).write_text("\n".join(
        line for line in resumed_text.splitlines() if "ResumedActivity" in line))

def _startup_records(raw,kind):
    # Android versions split these fields across dumpsys subcommands. Parse
    # actual non-null field values, not an arbitrary mention of the package.
    field=r"mCurrentFocus" if kind=="focus" else r"(?:m?topresumedactivity|m?resumedactivity)"
    records=[]
    for line in raw.splitlines():
        m=re.search(r"(?:^|[\s,])"+field+r"\s*[:=]\s*(.+)",line,re.I)
        if not m:continue
        value=m.group(1).strip()
        if not value or re.match(r"^(?:null|none)(?:\s|$)",value,re.I):continue
        # A following mFocusedApp/other field must not turn a foreign focus
        # into our app. Window/ActivityRecord values are brace-delimited.
        if "{" in value and "}" in value:value=value[:value.index("}")+1]
        records.append(value)
    return records

def _startup_owner(records,kind):
    # Match the same precise MainActivity component as the successful tablet
    # startup preflight; a package mention or an unrelated app activity is not enough.
    pattern=r"(?<![\w.])"+re.escape(pkg)+r"/(?:[.]MainActivity|"+re.escape(pkg)+r"[.]MainActivity)(?=[\s}]|$)"
    return any("application not responding" not in value.lower() and
        re.search(pattern,value) for value in records)

def observe_startup_field(kind):
    # Keep authoritative fields strict; a missing field in an abbreviated
    # dump is not evidence that the actual active/resumed app is absent.
    # Digest-verified successful tablet startup preflight saved the actual
    # mCurrentFocus AND resumed ActivityRecord in dumpsys activity activities.
    # This is the primary authoritative source for both fields.
    commands=(("activity","activities"),("window","windows"),("window","displays"),("window",)) if kind=="focus" else (
        ("activity","activities"),("activity",))
    observations=[];raw="";records=[]
    for command in commands:
        try:raw=shell("dumpsys",*command)
        except (OSError,sp.SubprocessError) as err:
            observations.append({"command":"dumpsys "+" ".join(command),"error":str(err)[:160]})
            continue
        records=_startup_records(raw,kind)
        keywords=r"currentfocus|focusedapp" if kind=="focus" else r"resumedactivity|topresumed"
        observations.append({"command":"dumpsys "+" ".join(command),"records":records,
            "rawLines":[line.strip()[:500] for line in raw.splitlines() if re.search(keywords,line,re.I)][:24]})
        if records:break
    return raw,records,observations

def legacy_update_later(v):
    # Only the genuine update offer from the locked old app/known target on the disposable phone.
    if not a.seed_vc67:
        return False
    nodes=[n for n in v.iter("node") if visible(n)]
    if not nodes or any(n.get("package")!=pkg for n in nodes):
        return False
    labels=("Обновление «Передача»","Доступна новая версия: 0.13.28","Позже","Обновить")
    hitlist=[matches(v,label) for label in labels]
    if not all(len(group)==1 for group in hitlist):
        return False
    choice=unit(v,hitlist[2][0],lambda n: n.get("clickable")=="true" and n.get("enabled")=="true" and visible(n))
    if choice.get("clickable")!="true" or choice.get("package")!=pkg:
        raise AssertionError("Legacy update offer has no actionable Later control")
    # Identity of the other action must be distinct; never invoke update.
    other=unit(v,hitlist[3][0],lambda n:n.get("clickable")=="true" and visible(n))
    if not visible(choice) or bounds(choice)==bounds(other):
        raise AssertionError("Ambiguous legacy update buttons")
    idx=len(list(out.glob("vc67-ota-later-*.xml")))
    if idx>=8:
        raise AssertionError("Unexpected repeated old-app update offer")
    prefix=out/f"vc67-ota-later-{idx}"
    ET.ElementTree(v).write(prefix.with_suffix(".xml"),encoding="utf-8",xml_declaration=True)
    prefix.with_suffix(".png").write_bytes(capture_png())
    shell("input","tap",*center(choice))
    for _ in range(5):
        fresh=fresh_launch_ui()
        if not matches(fresh,labels[0]) and any(n.get("package")==pkg for n in fresh.iter("node")):
            return True
        time.sleep(.25)
    raise AssertionError("Old-app update prompt did not dismiss via real Later button")

def legacy_tab(v,name):
    nodes=[n for n in v.iter("node") if visible(n) and n.get("package")==pkg]
    if not nodes:return None
    h=max(bounds(n)[3] for n in nodes)
    labels=[n for n in nodes if name in words(n) and center(n)[1]>=h*.7]
    buttons=[]
    for n in labels:
        target=unit(v,n,lambda e:(e.get("clickable")=="true" or e.get("selected")=="true") and e.get("enabled")=="true" and visible(e))
        if (target.get("clickable")=="true" or target.get("selected")=="true") and all(bounds(q)!=bounds(target) for q in buttons):buttons.append(target)
    return buttons[0] if len(buttons)==1 else None

def legacy_vc67_root(root):
    # This pinned old APK genuinely has no hub resource tags. Its fresh
    # UIAutomator *active window* must be exclusively the old app and show
    # the exact old dashboard controls + four actual, non-overlapping bottom
    # navigation labels. Never treat a generic Settings title as a legacy root.
    nodes=[n for n in root.iter("node") if visible(n)]
    if not nodes or any(n.get("package")!=pkg for n in nodes):return None
    h=max(bounds(n)[3] for n in nodes);w=max(bounds(n)[2] for n in nodes)
    if w<=0 or h<=0:return None
    anchors={}
    for label in ("Внутренняя память","Отправить файл","Полученные файлы","Личное облако"):
        found=[n for n in nodes if label in words(n)]
        if len(found)!=1:return None
        anchors[label]=bounds(found[0])
    tabs=[]
    for label in ("Хранилище","Передача","Ссылки","Настройки"):
        found=[n for n in nodes if label in words(n) and center(n)[1]>=h*.70]
        if len(found)!=1:return None
        tabs.append(bounds(found[0]))
    if not all(0<=l<r<=w and 0<=t<b<=h for l,t,r,b in tabs):return None
    if not all(a[2]<=b[0]+1 for a,b in zip(tabs,tabs[1:])):return None
    if max(t for l,t,r,b in tabs)>=min(b for l,t,r,b in tabs):return None
    return {"anchors":anchors,"bottomTabs":tabs,"width":w,"height":h}

_launcher_recovered=False
def launch():
    global _launcher_recovered
    if tv:
        # Keep the existing API28 interactive-window driver and ordinary remote
        # permission interaction; never apply the Pixel Launcher workaround here.
        shell("am","force-stop",pkg);shell("am","start","-W","-n",pkg+"/.MainActivity")
        for _ in range(6):
            v=ui()
            ns=[n for n in matches(v,("Разрешить","Allow","Продолжить","Continue","Во время использования приложения","While using the app"))
                if any(x in n.get("package","").lower() for x in ("permissioncontroller","packageinstaller"))]
            if ns:key(23);continue
            if any(n.get("package")==pkg for n in v.iter("node")) and all(
                len(matches(v,"@hub-tab-"+tag))==1 for tag in ("STORAGE","TRANSFER","SETTINGS")):return
            time.sleep(.5)
        raise StartupProofRejected("Cannot reach real TV hub")
    shell("am","force-stop",pkg)
    last=None;start_report=""
    try:start_report=shell("am","start","-W","-n",pkg+"/.MainActivity")
    except sp.SubprocessError as e:last=e
    deadline=time.monotonic()+35
    recovery_in_launch=False
    expected=("STORAGE","TRANSFER","SETTINGS") if tv else ("STORAGE","TRANSFER","LINKS","SETTINGS")
    while time.monotonic()<deadline:
        try:
            v=fresh_launch_ui()
            if legacy_update_later(v):continue
            resumed_text,resumed_records,resumed_observations=observe_startup_field("resumed")
            focus_records=_startup_records(resumed_text,"focus")
            if focus_records:
                # The proven preflight obtains both fields from the same
                # activity snapshot. Reuse it instead of an unrelated window
                # subcommand which need not expose mCurrentFocus at all.
                focus_text=resumed_text
                source=next((item["command"] for item in reversed(resumed_observations)
                    if "records" in item),"dumpsys activity activities")
                focus_observations=[{"command":source,"records":focus_records,"reusedActivityObservation":True,
                    "rawLines":[line.strip()[:500] for line in resumed_text.splitlines()
                        if re.search(r"currentfocus|focusedapp",line,re.I)][:24]}]
            else:
                focus_text,focus_records,focus_observations=observe_startup_field("focus")
        except (AssertionError,OSError,ET.ParseError,sp.SubprocessError) as e:
            last=e;time.sleep(.35);continue
        if not tv and pixel_launcher_anr(v,focus_text):
            if _launcher_recovered:raise StartupProofRejected("Specific Pixel Launcher ANR returned after one bounded dismissal")
            launcher_recovery_evidence("pixel-launcher-anr-before",v,focus_text,resumed_text)
            # Re-observe the exact focused dialog before touching it.
            current=fresh_launch_ui()
            current_focus,_,_=observe_startup_field("focus")
            if not pixel_launcher_anr(current,current_focus):continue
            buttons=[n for n in current.iter("node") if n.get("package")=="android" and
                n.get("resource-id")=="android:id/aerr_close" and n.get("clickable")=="true" and visible(n)]
            if len(buttons)>1:raise StartupProofRejected("Ambiguous exact Launcher ANR close button")
            if buttons:
                shell("input","tap",*center(buttons[0]));method="exact close button"
            else:
                # r2's fallback is limited to this verified foreign launcher.
                shell("am","force-stop","com.google.android.apps.nexuslauncher");method="exact launcher force-stop"
            _launcher_recovered=True;recovery_in_launch=True
            issues.append("Disposable Pixel Launcher ANR recovered once via "+method+"; actual app startup proof separately required")
            time.sleep(.5)
            start_report=shell("am","start","-W","-n",pkg+"/.MainActivity")
            deadline=max(deadline,time.monotonic()+20)
            continue
        # Only known system runtime-permission controls; no arbitrary dialog closes.
        ns=[n for n in matches(v,("Разрешить","Allow","Продолжить","Continue",
            "Во время использования приложения","While using the app"))
            if any(x in n.get("package","").lower() for x in ("permissioncontroller","packageinstaller"))]
        if ns:
            if tv:key(23)
            else:shell("input","tap",*center(ns[0]))
            continue
        app_foreground=_startup_owner(focus_records,"focus")
        app_resumed=_startup_owner(resumed_records,"resumed")
        app_root=any(n.get("package")==pkg for n in v.iter("node"))
        legacy=legacy_vc67_root(v) if a.seed_vc67 else None
        root_controls=bool(legacy) if a.seed_vc67 else all(len(matches(v,"@hub-tab-"+tag))==1 for tag in expected)
        # Exact dumpsys fields remain mandatory for the current candidate.
        # For a pinned vc67 seed an absent textual field (not a contradictory
        # record) can be established by the exclusive fresh active old window
        # and a successful actual explicit MainActivity start. Subsequent
        # saved-link/settings/transfer actions and evidence remain mandatory.
        start_ok=bool(re.search(r"(?m)^Status:\s*ok\s*$",start_report)) and (
            pkg+"/.MainActivity" in start_report or pkg+"/"+pkg+".MainActivity" in start_report)
        legacy_active=bool(a.seed_vc67 and legacy and start_ok and
            (app_foreground or not focus_records) and (app_resumed or not resumed_records))
        observation={"legacySeed":a.seed_vc67,"appRoot":app_root,"rootControls":root_controls,
            "appForeground":app_foreground,"appResumed":app_resumed,"legacyActiveWindow":legacy_active,
            "actualStartOk":start_ok,"focus":focus_observations,"resumed":resumed_observations,"legacyAnchors":legacy}
        (out/"startup-focus-last.json").write_text(json.dumps(observation,ensure_ascii=False,indent=2))
        if app_root and root_controls and ((app_foreground and app_resumed) or legacy_active):
            if legacy_active and not (app_foreground and app_resumed):
                # Retain exact old active-window evidence; don't pretend an
                # unavailable textual field was observed. No current-APK bypass.
                prefix=out/"vc67-legacy-active-window"
                if not prefix.with_suffix(".xml").exists():
                    ET.ElementTree(v).write(prefix.with_suffix(".xml"),encoding="utf-8",xml_declaration=True)
                    prefix.with_suffix(".png").write_bytes(capture_png())
                    prefix.with_suffix(".json").write_text(json.dumps(observation,ensure_ascii=False,indent=2))
                note="Pinned vc67 active legacy window verified after actual MainActivity start; missing dumpsys field recorded"
                if note not in issues:issues.append(note)
            if recovery_in_launch:
                launcher_recovery_evidence("pixel-launcher-anr-after",v,focus_text,resumed_text)
            return
        last="appRoot=%s rootControls=%s focus=%s resumed=%s; exact startup-focus-last.json retained"%(app_root,root_controls,app_foreground,app_resumed)
        time.sleep(.5)
    raise StartupProofRejected("Cannot reach real focused/resumed hub: "+str(last))
def nav(name):
    tags={"Настройки":"SETTINGS","Передача":"TRANSFER","Ссылки":"LINKS","Хранилище":"STORAGE"}
    tag="@hub-tab-"+tags[name];v=ui()
    if matches(v,tag):return activate(tag)
    if not a.seed_vc67:raise AssertionError("Missing addressable root tab in tested release: "+tag)
    # Legacy phone (vc67) has an untagged touch bar; pick the clickable label at the bottom, not a homonymous heading.
    for attempt in range(3):
        v=ui()
        tab=legacy_tab(v,name)
        if tab is None:raise AssertionError("Missing or ambiguous genuine old root tab: "+name)
        if tab.get("selected")!="true":
            shell("input","tap",*center(tab))
        for _ in range(4):
            observed=ui()
            active=legacy_tab(observed,name)
            if active is not None and active.get("selected")=="true":
                return
            time.sleep(.2)
    raise AssertionError("Real legacy tab did not become selected: "+name)
def vc78():
    if a.seed_vc67:
        return False
    from candidate import checkout_identity
    return checkout_identity()==(78,"0.13.30")

def exact_home_action(v,tag,label):
    nodes=matches(v,"@"+tag);labels=matches(v,label)
    assert len(nodes)==1 and len(labels)==1,("missing or duplicate Home action",tag,label)
    target=target_for(v,nodes[0])
    assert target.get("clickable")=="true" and visible(target),("inert/clipped Home action",tag)
    assert bounds(target_for(v,labels[0]))==bounds(target),("Home label not on actual control",tag)
    return bounds(target)

def screen_density():
    raw=shell("wm","density")
    density=dict(re.findall(r"(Physical|Override) density:\s*(\d+)",raw))
    return int(density.get("Override",density.get("Physical")))

def home_view():
    launch();v=snap("01-storage")
    home_actions={tag:exact_home_action(v,tag,label) for tag,label in (
        ("nexus-storage-memory","Внутренняя память"),
        ("nexus-storage-receive","Принять файлы"),
        ("nexus-storage-send","Отправить файлы"),
        ("nexus-storage-received","Полученные файлы"),
        ("nexus-storage-cloud","Личное облако"))}
    assert not any("nexus-browser-volume" in n.get("resource-id","") or
        "nexus-browser-mounted-volume" in n.get("resource-id","") for n in v.iter("node")), "Mounted storage selector leaked into Home"
    counts=lambda t:len(matches(v,t))
    labels = ["Передача","Настройки"] if tv else ["Передача","Ссылки","Настройки"]
    assert all(counts(t)>0 for t in labels), "Incomplete root navigation"
    expected_tabs = ("STORAGE","TRANSFER","SETTINGS") if tv else ("STORAGE","TRANSFER","LINKS","SETTINGS")
    if tv:
        tv_visibility_controls(v, False, selected="STORAGE")
    # Verifies macro orientation/dimensions; independently review genuine raster captures.
    frame=images[-1];w,h=frame["width"],frame["height"]
    assert (w>h)==(a.role in ("tablet-landscape","tv")), (a.role,w,h)

    # Actual default root touch/focus targets (three TV, four touch devices).
    # This gate measures the owner's current geometry on the known emulator
    # profiles, independent of whether the section names have translations.
    controls = []
    for tag in expected_tabs:
        nodes = matches(v, "@hub-tab-" + tag)
        assert len(nodes) == 1, (a.role, "missing or duplicated root tab", tag)
        n = target_for(v, nodes[0])
        assert n.get("clickable") == "true" or n.get("focusable") == "true", (tag, "inert")
        controls.append(bounds(n))
    assert all(0 <= l < r <= w and 0 <= t < b <= h for l,t,r,b in controls), (a.role, controls)
    xs = sorted(controls)
    assert all(one[2] <= two[0]+2 for one,two in zip(xs,xs[1:])), (a.role,"overlapping tabs",controls)
    assert max(t for l,t,r,b in controls) < min(b for l,t,r,b in controls), (a.role,"not one row",controls)
    if a.role == "phone":
        assert min(t for l,t,r,b in controls) >= h*.70,(a.role,"bottom navigation missing",controls)
        nav_edge = "bottom"
    else:
        assert max(b for l,t,r,b in controls) <= h*.30,(a.role,"top navigation missing",controls)
        nav_edge = "top"
    (out/"root-nav-geometry.json").write_text(json.dumps({"role":a.role,"edge":nav_edge,"image":frame["file"],
        "width":w,"height":h,"tabs":dict(zip(expected_tabs,controls))},indent=2))

    if a.role in ("tablet-landscape","tv"):
        want=1.6 if a.role=="tablet-landscape" else 16/9
        assert abs(w/h-want)<.03, (w,h,want)

    for rect in home_actions.values():
        l,t,r,b=rect
        assert 0<=l<r<=w and 0<=t<b<=h,("Home hitbox clipped",rect)
        if a.role=="phone":assert b<=min(c[1] for c in controls),("Home action under bottom navigation",rect)
        else:assert t>=max(c[3] for c in controls),("Home action under top navigation",rect)
    def disjoint(one,two):
        return one[2]<=two[0]+1 or two[2]<=one[0]+1 or one[3]<=two[1]+1 or two[3]<=one[1]+1
    large_v78 = vc78() and a.role!="phone"
    if large_v78:
        home_actions["nexus-storage-recent"]=exact_home_action(v,"nexus-storage-recent","Недавние файлы")
    boxes=list(home_actions.values())
    assert all(disjoint(one,two) for i,one in enumerate(boxes) for two in boxes[i+1:]),"Home actions overlap"
    mem=home_actions["nexus-storage-memory"]
    receive=home_actions["nexus-storage-receive"];send=home_actions["nexus-storage-send"]
    density=screen_density()
    raw_scale=shell("settings","get","system","font_scale")
    scale=float(raw_scale) if raw_scale and raw_scale!="null" else 1.0
    width_dp=w*160/density
    # Width comes from the actual laid-out constraints, not just device role.
    # At the 640dp boundary (portrait/safe insets), either source branch may
    # be selected, but the observed geometry must fully satisfy that branch.
    right_lane=mem[2]<=min(receive[0],send[0])+2
    normal=scale<1.4
    if normal and width_dp>=648:assert right_lane,("wide Home must use right hero lane",width_dp,home_actions)
    if not normal or width_dp<632:assert not right_lane,("narrow/large text must not use wide lane",width_dp,scale)
    if right_lane:
        assert abs(receive[0]-send[0])<=2 and abs(receive[2]-send[2])<=2 and receive[3]<=send[1]+1
        if large_v78:
            last=home_actions["nexus-storage-recent"]; cloud=home_actions["nexus-storage-cloud"]; inbox=home_actions["nexus-storage-received"]
            assert abs(mem[1]-receive[1])<=2 and abs(max(mem[3],cloud[3],inbox[3])-last[3])<=3,("three-action lane not aligned to whole left block",home_actions)
            assert abs(receive[0]-last[0])<=2 and abs(receive[2]-last[2])<=2 and send[3]<last[1] and abs((last[3]-last[1])-(send[3]-send[1]))<=3,("three equal independent visible actions",home_actions)
        else:
            assert abs(mem[1]-receive[1])<=2 and abs(mem[3]-send[3])<=2,("pair lane not aligned to memory hero",home_actions)
        assert abs((receive[3]-receive[1])-(send[3]-send[1]))<=2,("right-lane actions unequal",home_actions)
        pair_layout="right-lane"
    else:
        assert mem[3]<=min(receive[1],send[1])+1,("pair not below memory",home_actions)
        horizontal=receive[2]<=send[0]+1 and abs(receive[1]-send[1])<=2
        if normal and width_dp>=343:assert horizontal,("normal phone pair must share one row",home_actions)
        if not normal or width_dp<327:assert not horizontal,("narrow/large text pair must stack",home_actions)
        if horizontal:
            assert abs(receive[3]-send[3])<=2 and abs((receive[2]-receive[0])-(send[2]-send[0]))<=2,("phone pair unequal",home_actions)
        else:assert receive[3]<=send[1]+1,("stacked pair order",home_actions)
        pair_layout="row" if horizontal else "stack"
    (out/"home-pair-geometry.json").write_text(json.dumps({"layout":pair_layout,"image":frame["file"],
        "widthDp":width_dp,"fontScale":scale,"actions":home_actions},indent=2))

def wait_destination(anchors,attempts=12,root_settings=False):
    for _ in range(attempts):
        v=ui()
        root_visible=any(matches(v,"@hub-tab-"+tag) for tag in ("STORAGE","TRANSFER","LINKS","SETTINGS"))
        correct_root=bool(matches(v,"@hub-tab-SETTINGS")) if root_settings else not root_visible
        if correct_root and all(matches(v,anchor) for anchor in anchors):return v
        time.sleep(.35)
    raise AssertionError("Actual destination not observed: "+repr(anchors))

def nested_storage():
    # Root memory opens LOCAL_FILES (Мои файлы), not the nested BrowserScreen.
    # Do not mistake yesterday's Home tile label or a recent-indexed date for
    # successful navigation. Never mount or synthesize a removable device here.
    destinations=(
        ("@nexus-storage-memory","local-files",("@home-content-list","Мои файлы","Внутренняя память")),
        ("@nexus-storage-cloud","personal-cloud",("Личное облако","Google Диск")),
        ("@nexus-storage-recent" if vc78() and a.role!="phone" else "Все недавние файлы","recent-files",("Недавние файлы","~14 дней •")),
    )
    for label,marker,anchors in destinations:
        launch();activate(label);v=wait_destination(anchors)
        snap("storage-"+marker,observed=v);key(4)
def trash_switch():
    v=ui()
    for _ in range(8):
        ls=matches(v,"Корзина в меню")
        if ls:break
        areas=[n for n in v.iter("node") if n.get("scrollable")=="true" and visible(n)]
        if not areas:break
        x1,y1,x2,y2=bounds(areas[-1]);x=(x1+x2)//2;dy=y2-y1
        shell("input","swipe",x,int(y1+dy*.78),x,int(y1+dy*.33),260);v=ui()
    assert ls,"Missing persistent trash menu switch"
    ls=ls[-1];items=[n for n in v.iter("node") if n.get("checkable")=="true" and visible(n)]
    _,label_y=center(ls)
    if not items:raise AssertionError("No accessible checkable toggle for trash menu")
    toggle=min(items,key=lambda n:abs(center(n)[1]-label_y))
    assert abs(center(toggle)[1]-label_y)<100,"No switch matches row"
    return toggle,toggle.get("checked")
def seed_vc67():
    launch();nav("Ссылки");create_link("https://example.invalid/vc67","NexusUpgrade67")
    launch();nav("Настройки")
    sw,prev=trash_switch();assert prev in ("true","false")
    shell("input","tap",*center(sw));time.sleep(.4)
    _,new=trash_switch();assert prev!=new
    Path(os.environ["RUNNER_TEMP"],"nexus-old-switch").write_text(new)
    snap("vc67-seeded-setting")
    launch();nav("Ссылки");wait("NexusUpgrade67");snap("vc67-seeded-link-persisted")
def verify_upgrade():
    if a.role!="phone":return
    launch();nav("Ссылки");wait("NexusUpgrade67")
    launch();nav("Настройки");select_category("Хранилище")
    _,new=trash_switch();assert new==Path(os.environ["RUNNER_TEMP"],"nexus-old-switch").read_text()
    actual=cmd(["adb","exec-out","cat","/sdcard/Download/nexus-vc67-fixture.txt"])
    assert actual==b"Nexus vc67 disposable, preserve these bytes.\n"
    snap("vc68-preserved-setting")
def category_control(root,label):
    candidates=[]
    for n in matches(root,label):
        p=target_for(root,n)
        w=p
        while w is not None:
            if "hub-tab-" in w.get("resource-id",""):break
            w=parent(root,w)
        if w is not None:continue
        if p.get("clickable")=="true" or p.get("focusable")=="true":candidates.append(p)
    unique={bounds(n):n for n in candidates}
    assert len(unique)==1, f"Expected one category control: {label}: {list(unique)}"
    control=next(iter(unique.values()))
    tag={"Приложение":"app","Хранилище":"storage","Безопасность":"security","Внешний вид":"appearance"}[label]
    tagged=matches(root,"@nexus_settings_"+tag)
    assert len(tagged)==1 and bounds(target_for(root,tagged[0]))==bounds(control),("Category label not bound to unique actual control",label)
    return control
def select_category(label):
    v=ui();n=category_control(v,label)
    if tv:
        if n.get("resource-id"):remote("@"+n.get("resource-id").split("/")[-1]);key(23)
        else:
            remote(label,target_box=bounds(n));key(23)
    else:shell("input","tap",*center(n))
    time.sleep(.25)
def assert_no_settings_cleanup(v):
    # The former contextual recommendation must not be composed in root
    # Settings before or after actual analysis. Preserve ordinary Analyzer access.
    assert not matches(v, ("@settings_storage_cleanup", "Одинаковые медиа",
                           "APK не менялись 30+ дн.", "Загрузки ≥100 МиБ",
                           "Проверить память")), "Removed cleanup recommendation is still visible in Settings"

def settings_view():
    launch();nav("Настройки")
    cats=("Приложение","Хранилище","Безопасность","Внешний вид")
    anchors=("Версия и обновления","Анализ памяти","Личный сейф","Главная и размер плиток")
    v=wait_destination((anchors[0],),root_settings=True);points=[]
    category_boxes=[]
    for label in cats:
        control=category_control(v,label)
        points.append(center(control));category_boxes.append(bounds(control))
    frame=capture_png();w=int.from_bytes(frame[16:20],"big");h=int.from_bytes(frame[20:24],"big")
    x=[t[0] for t in points];y=[t[1] for t in points]
    if a.role=="phone":
        assert x[1]>x[0] and x[3]>x[2] and max(abs(y[1]-y[0]),abs(y[3]-y[2]))<35 and y[2]>y[0],("phone 2x2",points)
        nav_nodes=matches(v,"@hub-tab-SETTINGS");assert len(nav_nodes)==1
        nav_box=bounds(target_for(v,nav_nodes[0]))
        detail=matches(v,anchors[0]);backup=matches(v,"Резервные копии")
        assert len(detail)==len(backup)==1
        detail_box=bounds(target_for(v,detail[0]));backup_box=bounds(target_for(v,backup[0]))
        cat_top=min(box[1] for box in category_boxes);cat_bottom=max(box[3] for box in category_boxes)
        density=screen_density()
        assert 0<=detail_box[1]<detail_box[3]<=backup_box[1]<backup_box[3]<=cat_top<=cat_bottom<=nav_box[1]<=h,("phone settings controls are not above bottom grid/nav",detail_box,backup_box,category_boxes,nav_box)
        assert (cat_top-backup_box[3])*160/density<=36,("short settings panel is not anchored to category grid",backup_box,cat_top)
        assert (nav_box[1]-cat_bottom)*160/density<=44,("category grid not anchored near bottom navigation",category_boxes,nav_box)
        # The selected root tab is the only Settings header on phones.
        assert all(bounds(target_for(v,n))==nav_box for n in matches(v,"Настройки")), "Duplicate phone Settings title"
        assert_no_settings_cleanup(v)
        (out/"settings-phone-geometry.json").write_text(json.dumps({"width":w,"height":h,"density":density,
            "categories":dict(zip(cats,category_boxes)),"detail":detail_box,"backup":backup_box,
            "nav":nav_box,"cleanup":None},indent=2))
    if a.role in ("tablet-landscape","tablet-portrait","tv"):
        detail=matches(v,anchors[0])[0]
        assert max(x)-min(x)<w*.1 and center(detail)[0]>max(x) and all(y[i]<y[i+1] for i in range(3)),("left rail/detail",points)
    for i,cat in enumerate(cats):
        if i:select_category(cat)
        v=wait_destination((anchors[i],),root_settings=True)
        assert all(not matches(v,other) for j,other in enumerate(anchors) if j!=i),"Another category's controls leaked"
        if a.role=="phone":
            assert_no_settings_cleanup(v)
            selected_anchor=matches(v,anchors[i]);assert len(selected_anchor)==1
            current_categories=[bounds(category_control(v,label)) for label in cats]
            detail_now=bounds(target_for(v,selected_anchor[0]))
            assert detail_now[3]<=min(box[1] for box in current_categories),("category details overlap bottom grid",cats[i])
        snap("settings-"+str(i+1),observed=v)
        if i==0:
            activate("Резервные копии")
            screen=wait_destination(("Резервные копии",))
            snap("settings-backup",observed=screen);key(4)
            wait_destination((anchors[i],),root_settings=True)
        if i==1:
            for label,id,destination in [("Анализ памяти","analysis",("Анализ памяти",("Память телефона","Память устройства"),"Обновить")),
                 ("Корзина","trash",("Корзина",))]:
                activate(label);screen=wait_destination(destination)
                snap("storage-"+id,observed=screen);key(4)
                returned=wait_destination((anchors[i],),root_settings=True)
                if a.role=="phone":assert_no_settings_cleanup(returned)
        if i==2:
            activate(anchors[i]);secure_vault_entry();key(4);wait_destination((anchors[i],),root_settings=True)
            issues.append("Vault locked entry and Back verified by UI; screenshot intentionally unavailable under app FLAG_SECURE, no device PIN entered")
            events.append({"check":"vault-secure-locked-entry","status":"pass","evidence":"vault-locked-entry.xml","visualProof":"FLAG_SECURE; no PNG"})
def back_to_links():
    key(4);wait("Ссылки")
def native_ime_state():
    """Conservative Android TV keyboard evidence. Residual service/surface flags alone are not proof."""
    service=shell("dumpsys","input_method")
    shown=bool(re.search(r"\b(?:mInputShown|mIsInputViewShown)\s*=\s*true\b",service))
    windows=shell("dumpsys","window","windows")
    active=bool(re.search(r"(?m)^\s*mCurrentFocus=.*(?:InputMethod|inputmethod\.(?:tv|latin)|com\.google\.android\.inputmethod\.tv)",windows,re.I))
    visible_window=False
    for block in re.split(r"(?m)^\s*Window #\d+",windows):
        if not re.search(r"(?:\bty=INPUT_METHOD\b|\btype=2011\b|Window\{[^\n]* InputMethod\})",block):continue
        if not re.search(r"\bmHasSurface=true\b",block):continue
        if not re.search(r"\bmViewVisibility=0x0\b",block):continue
        if re.search(r"\b(?:mDestroying=true|mPolicyVisibility=false)\b",block):continue
        if re.search(r"\b(?:isOnScreen|isVisible)(?:\(\))?=true\b",block):visible_window=True
    return {"shown":shown,"focused":active and shown,"confirmed":shown and (active or visible_window)}

def ime_visible():
    return native_ime_state()["confirmed"]

def dismiss_ime_if_visible():
    # Touch uses the previously proven one-Back sequence only. No TV stale surface test.
    if not tv:
        service=shell("dumpsys","input_method")
        if "mInputShown=true" in service or "mIsInputViewShown=true" in service:
            key(4)
            return True
        return False
    if not native_ime_state()["focused"]:return False
    key(4);time.sleep(.35)
    # Caller must prove its next actual UI; no inference from stale IME flags.
    return True

def wait_visible_after_ime(predicate, description):
    """Read the real target first; if obscured, one confirmed IME Back then verify target again."""
    back_sent=False
    for attempt in range(8):
        try:
            v=ui()
        except AssertionError:
            if not tv: raise
            if not back_sent and native_ime_state()["confirmed"]:
                key(4);back_sent=True
            time.sleep(.35);continue
        ready=predicate(v)
        if ready:
            # Even if service reports shown, a reachable app hierarchy wins.
            # Only an explicitly focused native keyboard can consume D-pad now.
            if tv and not back_sent and native_ime_state()["focused"]:
                key(4);back_sent=True;time.sleep(.35);continue
            return v,ready
        if tv and not back_sent and attempt>=1 and native_ime_state()["confirmed"]:
            key(4);back_sent=True;time.sleep(.35);continue
        time.sleep(.35)
    raise AssertionError(f"Actual UI unavailable: {description}; one confirmed IME dismissal={back_sent}")

def wait_link_editor(edit=False):
    title="Изменить ссылку" if edit else "Новая ссылка"
    def ready(v):
        fields=[n for n in v.iter("node") if n.get("class")=="android.widget.EditText" and visible(n)]
        return fields if matches(v,title) and len(fields)>=2 else None
    return wait_visible_after_ime(ready,title+" with editable fields")

def create_link_touch(url,title):
    # The vc67->vc68 touch path previously passed on exact signed Android17.
    # No TV window detection, no waiting for stale keyboard surfaces.
    activate("Добавить ссылку");wait("Адрес (URL)");snap("links-dialog-"+title)
    for idx,value in enumerate((url,title)):
        v=ui()
        fields=[n for n in v.iter("node") if n.get("class")=="android.widget.EditText" and visible(n)]
        assert len(fields)>=2,"No real link editor"
        shell("input","tap",*center(fields[idx]))
        shell("input","text",value);time.sleep(.35)
        dismiss_ime_if_visible()
    activate("Сохранить");v,link=wait(title);snap("links-saved-"+title)

def create_link(url,title):
    if not tv:return create_link_touch(url,title)
    root=ui()
    activate("@nexus_links_add" if matches(root,"@nexus_links_add") else "Добавить ссылку")
    v,fields=wait_link_editor()
    snap("links-dialog-"+title)
    for idx,value in enumerate((url,title)):
        v,fields=wait_link_editor()
        label=("Адрес (URL)","Название")[idx]
        tag=("@nexus_link_address","@nexus_link_title")[idx]
        target=tag if matches(v,tag) else label
        current=focus(v)
        if current is None or not hit(current,fields[idx]):
            remote(target,target_box=bounds(fields[idx]))
        if not native_ime_state()["focused"]:key(23)
        shell("input","text",value);time.sleep(.35)
        # Actual typed value and editor state are the postcondition, never stale flags.
        v,fields=wait_link_editor()
        assert value in fields[idx].get("text",""),"Typed value not present in the real link editor: "+("URL" if idx==0 else "Title")
    v,_=wait_link_editor()
    snap("links-edited-"+title)
    activate("@nexus_link_save" if matches(v,"@nexus_link_save") else "Сохранить")
    v,link=wait(title);snap("links-saved-"+title)

def tv_visibility_controls(v, enabled, selected=None):
    """Actual root dock, not labels elsewhere on Home or in Settings."""
    assert tv, "TV visibility is not a phone/tablet preference"
    all_tags = ("STORAGE", "TRANSFER", "LINKS", "SETTINGS")
    expected = all_tags if enabled else ("STORAGE", "TRANSFER", "SETTINGS")
    controls = {}
    selected_tags = []
    for tag in all_tags:
        raw = [n for n in v.iter("node") if n.get("resource-id", "").split("/")[-1] == "hub-tab-" + tag]
        if tag not in expected:
            assert not raw, ("hidden TV Links still exists in the actual dock", tag)
            continue
        nodes = matches(v, "@hub-tab-" + tag)
        assert len(raw) == len(nodes) == 1, ("missing, hidden or duplicate TV dock target", tag)
        n = target_for(v, nodes[0])
        is_selected = nodes[0].get("selected") == "true" or n.get("selected") == "true"
        assert n.get("enabled") == "true" and n.get("focusable") == "true", (tag, "inert TV dock target")
        # Android 9 accessibility suppresses the click action for an already-selected Role.Tab.
        # Every alternative tab still has to expose the click action; remote() proves actual focus.
        assert is_selected or n.get("clickable") == "true", (tag, "inactive TV dock target has no click action")
        controls[tag] = bounds(n)
        if is_selected:
            selected_tags.append(tag)
    assert len(selected_tags) == 1, ("TV dock must have exactly one selected tab", selected_tags)
    if selected is not None:
        assert selected_tags == [selected], ("unexpected selected TV tab", selected_tags, selected)
    ordered = list(controls.values())
    assert all(one[2] <= two[0]+2 for one, two in zip(ordered, ordered[1:])), ("TV dock visual order/overlap", controls)
    assert max(t for l,t,r,b in ordered) < min(b for l,t,r,b in ordered), ("TV dock must form one row", controls)
    return controls, selected_tags[0]

def tv_visibility_row(v):
    nodes = matches(v, "@tv_links_visibility")
    assert len(nodes) == 1, "Unique visible TV-only Appearance toggle required"
    n = target_for(v, nodes[0])
    assert n.get("focusable") == "true" and n.get("clickable") == "true", "TV toggle is not remote-actionable"
    state = next((e for e in (nodes[0], n) if e.get("checkable") == "true" and e.get("checked") in ("true", "false")), None)
    assert state is not None, "Actual tagged TV toggle must expose its checked state"
    return n, state.get("checked") == "true"

def wait_tv_visibility(enabled, appearance=False, selected=None):
    # Read independent fresh hierarchies twice; DataStore and dock recomposition
    # are asynchronous and an immediately restored activity is not a proof.
    last = None
    consecutive = 0
    for _ in range(12):
        v = ui()
        try:
            controls, active = tv_visibility_controls(v, enabled, selected)
            if appearance:
                _, checked = tv_visibility_row(v)
                assert checked == enabled, ("unexpected actual TV toggle state", checked, enabled)
            consecutive += 1
            if consecutive >= 2:
                return v
        except AssertionError as exc:
            last = exc
            consecutive = 0
        time.sleep(.30)
    raise AssertionError("TV Links visibility/dock did not converge: " + repr(last))

def tv_visibility_evidence(name, v, enabled, selected=None, appearance=False):
    controls, active = tv_visibility_controls(v, enabled, selected)
    result = {"phase": name, "tabs": controls, "selected": active, "expectedLinksVisible": enabled}
    if appearance:
        node, checked = tv_visibility_row(v)
        assert checked == enabled
        result["toggle"] = {"checked": checked, "bounds": bounds(node)}
    snap(name, observed=v)
    frame = images[-1]
    w,h = frame["width"],frame["height"]
    assert all(0 <= l < r <= w and 0 <= t < b <= h for l,t,r,b in controls.values())
    assert max(b for l,t,r,b in controls.values()) <= h*.30, "TV dock not at the top"
    result["screenshot"] = frame["file"]
    result["screenshotSHA256"] = frame["sha256"]
    path = out/"tv-links-visibility.json"
    previous = json.loads(path.read_text()) if path.exists() else []
    path.write_text(json.dumps(previous + [result], ensure_ascii=False, indent=2), encoding="utf-8")

def tv_open_links_visibility_appearance():
    launch()
    nav("Настройки")
    wait("Внешний вид", attempts=10)
    select_category("Внешний вид")
    # If view restoration scrolls the details, reveal the row using normal
    # directional keys only, never activate a hidden/mismatched control.
    for direction in (20, 19):
        for _ in range(6):
            v = ui()
            if matches(v, "@tv_links_visibility"):
                return
            key(direction)
    raise AssertionError("TV-only Appearance toggle is not reachable")

def tv_set_links_visibility(enabled, phase):
    assert tv
    tv_open_links_visibility_appearance()
    v = wait_tv_visibility(not enabled, appearance=True, selected="SETTINGS")
    control, checked = tv_visibility_row(v)
    assert checked != enabled
    remote("@tv_links_visibility", target_box=bounds(control))
    v = ui()
    target, actual = tv_visibility_row(v)
    assert actual == checked and focus(v) is not None and bounds(focus(v)) == bounds(target), (
        "D-pad did not focus the exact TV-only toggle before OK")
    tv_visibility_evidence(phase+"-before", v, not enabled, selected="SETTINGS", appearance=True)
    key(23)  # exactly one ordinary remote OK on the actual tagged toggle
    v = wait_tv_visibility(enabled, appearance=True, selected="SETTINGS")
    tv_visibility_evidence(phase+"-after", v, enabled, selected="SETTINGS", appearance=True)

def tv_verify_links_visibility_restart(enabled, phase):
    assert tv
    # Normal force-stop/relaunch preserves all app data. Verify root membership
    # before any changes, then checked value on the real Appearance control.
    launch()
    wait_tv_visibility(enabled)
    nav("Хранилище")
    v = wait_tv_visibility(enabled, selected="STORAGE")
    tv_visibility_evidence(phase+"-dock", v, enabled, selected="STORAGE")
    nav("Настройки")
    wait("Внешний вид", attempts=10)
    select_category("Внешний вид")
    for direction in (20, 19):
        for _ in range(6):
            v=ui()
            if matches(v,"@tv_links_visibility"):break
            key(direction)
        if matches(v,"@tv_links_visibility"):break
    v = wait_tv_visibility(enabled, appearance=True, selected="SETTINGS")
    tv_visibility_evidence(phase+"-checked", v, enabled, selected="SETTINGS", appearance=True)

def links_view():
    if tv:
        from tv_links_probe import run_tv_links
        return run_tv_links(globals())
    launch();nav("Ссылки");wait("Добавить ссылку")
    if a.role=="tablet-portrait":
        wait("NexusQA-tablet-landscape");snap("links-preserved-after-rotation")
    elif a.role=="phone":
        wait("NexusUpgrade67");snap("links-migrated-from-vc67")
    else:snap("links-empty")
    title="NexusQA-"+a.role
    create_link("https://example.invalid/nexus-qa",title)
    launch();nav("Ссылки");wait(title);snap("links-after-restart")
def read_device_binary(path,expected):
    """Check device bytes and use ADB's file transport (not remote command stdout)."""
    quoted=shlex.quote(path)
    reported_hash=shell("sha256sum",quoted).split()[0].lower()
    reported_size=int(shell("stat","-c","%s",quoted))
    with tempfile.TemporaryDirectory(prefix="nexus-received-") as tmp:
        target=Path(tmp)/"pulled.bin"
        cmd(["adb","pull",path,str(target)],limit=45)
        actual=target.read_bytes()
    expected_hash=hashlib.sha256(expected).hexdigest()
    pulled_hash=hashlib.sha256(actual).hexdigest()
    assert reported_size==len(expected) and reported_hash==expected_hash and actual==expected, (
        f"Device file byte mismatch: expected(size={len(expected)},sha256={expected_hash}); "
        f"device(size={reported_size},sha256={reported_hash}); "
        f"ADB pull(size={len(actual)},sha256={pulled_hash})"
    )
    return actual
def check_adb_binary_transport(payload):
    """Independent disposable fixture: distinguish ADB stdout corruption from file transfer."""
    device_path="/sdcard/Download/.nexus-binary-channel-"+a.role+".bin"
    with tempfile.TemporaryDirectory(prefix="nexus-adb-reference-") as tmp:
        src=Path(tmp)/"fixture.bin"
        src.write_bytes(payload)
        cmd(["adb","push",str(src),device_path])
        try:
            read_device_binary(device_path,payload)
            legacy=cmd(["adb","exec-out","cat",device_path],check=False)
            events.append({"check":"adb-binary-reference","status":"pass",
                "size":len(payload),"sha256":hashlib.sha256(payload).hexdigest(),
                "execOutByteMatch":legacy==payload,"execOutSize":len(legacy),
                "execOutSha256":hashlib.sha256(legacy).hexdigest()})
        finally:shell("rm","-f",device_path)
def transfer_view():
    if not a.seed_vc67:
        from transfer_probe import verify_transfer
        return verify_transfer(globals())
    launch();nav("Передача");v,_=wait(("Включить передачу","Остановить передачу") if a.seed_vc67 else "Приём файлов")
    snap("transfer-initial")
    if matches(v,"Включить передачу"):activate("Включить передачу")
    for i in range(12):
        v=ui()
        if matches(v,"QR подключения"):break
        time.sleep(.5)
    assert matches(v,"Остановить передачу" if a.seed_vc67 else "Приём включён") and matches(v,"QR подключения"),"No active receiver/QR"
    links=[z for n in v.iter("node") for z in words(n) if re.search(r'https?://',z)]
    urls=[z for l in links for z in re.findall(r'https?://[^\s;,]+',l)]
    assert urls, "Visible transfer URL absent"
    from urllib.parse import urlparse
    fixture_name="nexus-fixture-"+("phone-vc67-before" if a.seed_vc67 else a.role)+".bin"
    p=urlparse(urls[0]);assert p.hostname and p.port and p.scheme in ("http","https")
    v=snap("transfer-enabled")
    if a.role=="phone" and not a.seed_vc67:
        # Primary send action must be fully visible before scrolling, while
        # secondary receive settings remain reachable in separate cards.
        actions=matches(v,"Выбрать файлы")
        assert len(actions)==1,"Primary send action missing or duplicated in initial phone viewport"
        hitbox=target_for(v,actions[0]);l,t0,r,b0=bounds(hitbox)
        assert hitbox.get("clickable")=="true","Visible send label is not an actionable control"
        tabs=[m for tag in ("STORAGE","TRANSFER","LINKS","SETTINGS") for m in matches(v,"@hub-tab-"+tag)]
        assert len(tabs)==4,"Incomplete phone root navigation"
        bar_top=min(bounds(n)[1] for n in tabs)
        density=int(re.findall(r"(?m)^(?:Override|Physical) density:\s*(\d+)",shell("wm","density"))[-1])
        frame=images[-1]
        height_dp=(b0-t0)*160/density
        assert 0<=l<r<=frame["width"] and 0<=t0<b0<=bar_top<=frame["height"],"Send action clipped or overlaps bottom navigation"
        assert height_dp>=46.5,f"Primary send touch area too small or clipped: {height_dp:.1f} dp"
        events.append({"check":"phone-primary-send-visible","status":"pass","bounds":[l,t0,r,b0],"heightDp":height_dp,"navTop":bar_top})
    b=bounds(matches(v,"QR подключения")[0]);t=os.environ["RUNNER_TEMP"]
    qr=cmd(["java","-cp",t+os.pathsep+t+"/nexus-zxing.jar","ReadQr",str(out/"transfer-enabled.png"),*map(str,b)]).decode()
    assert qr.rstrip("/") in [u.rstrip("/") for u in urls], "Decoded QR does not match receiver's visible address"
    p=urlparse(qr)
    # The pinned app exposes a separate HTTP browser endpoint by design.
    # This is NOT a fallback to insecure TLS and must never disable certificate checks.
    assert p.scheme=="http", "QR no longer encodes the documented HTTP browser endpoint; review protocol and update only this disposable fixture"
    if p.scheme=="http":
        fwd=shell_forward(p.port)
        try:
            with urllib.request.urlopen(urllib.request.Request("http://127.0.0.1:"+fwd+"/",headers={"Host":p.netloc}),timeout=8) as r:
                body=r.read(32768)
                assert r.status==200 and "Выбрать файлы".encode() in body, "Live displayed browser port has no transfer UI"
            # Disposable AVD only. Normal browser pairing; approve once on the target UI.
            # No shell impersonation, server config edits, auth artifacts or bypass.
            base="http://127.0.0.1:"+fwd
            token=None
            def request(method,path,data=None,headers=None):
                hs={"Host":p.netloc}
                if isinstance(data,dict):data=json.dumps(data).encode();hs["Content-Type"]="application/json"
                if token:hs["Authorization"]="Bearer "+token
                hs.update(headers or {})
                req=urllib.request.Request(base+path,data=data,headers=hs,method=method)
                with urllib.request.urlopen(req,timeout=12) as res:return json.loads(res.read(80000))
            pair=request("POST","/pair",{"name":"Nexus QA disposable browser"})["id"]
            assert request("GET","/pair/"+pair).get("token") is None, "Browser authorized before user approval"
            wait("Разрешить");activate("Разрешить")
            token=request("GET","/pair/"+pair)["token"]
            assert token, "Receiver did not approve browser"
            batch=request("POST","/batch")["id"]
            payload=bytes(i%251 for i in range(32017))
            check_adb_binary_transport(payload)
            filename=fixture_name
            fid=request("POST","/offer",{"name":filename,"size":len(payload),"batch":batch})["id"]
            assert request("PUT","/upload/"+fid,payload,{"X-Offset":"0"})["offset"]==len(payload)
            request("POST","/upload/"+fid)
            assert request("GET","/upload/"+fid)["done"],"Uploaded fixture not committed by receiver"
            hits=cmd(["adb","shell","find","/sdcard/","-type","f","-name",filename],check=False).decode().splitlines()
            hits=[h.strip() for h in hits if h.strip().startswith("/sdcard/") and h.strip().endswith("/"+filename)]
            assert len(hits)==1, "Exactly one received fixture required: "+filename
            received_path=hits[0]
            actual=read_device_binary(received_path,payload)
            events.append({"check":"receiver-approved-exact-bytes","status":"pass","bytes":len(actual),"sha256":hashlib.sha256(actual).hexdigest()})
        finally:cmd(["adb","forward","--remove","tcp:"+fwd])

    # A real committed receipt must be present in actual transfer history.
    activate("~История (")
    v,_=wait("История передачи")
    for _ in range(4):
        if any(s.endswith("/"+fixture_name) for n in v.iter("node") for s in words(n)):break
        v=ui()
    assert any(s.endswith("/"+fixture_name) for n in v.iter("node") for s in words(n)), "Received fixture absent from transfer history"
    snap("transfer-history")
    key(4);v,n=wait("~История (")
    assert not matches(v,"История передачи"),"Back did not close transfer history"
    if tv:
        f=focus(v);assert f is not None and hit(f,target_for(v,n)),"Back lost focus of transfer history action"
    for title,suffix in [("Полученные файлы","received")]:
        activate(title);wait(fixture_name);snap("transfer-"+suffix);key(4)
    if tv:
        # Navigate to lower receive controls and back, actual remote-only.
        activate("Сменить папку");wait("Папка приёма");snap("transfer-folder-dialog")
        activate("Отмена")
        activate("Сведения о безопасности");wait("Скрыть сведения о безопасности");snap("transfer-security-details")
        activate("Скрыть сведения о безопасности")
        # Cross-pane D-pad: select the exact disposable file from local storage.
        activate("Выбрать файлы");wait("Файлы для отправки");snap("transfer-file-picker")
        activate("Встроенная память")
        relative=Path(received_path).relative_to("/sdcard")
        for part in relative.parts[:-1]:activate("Папка · "+part)
        activate(fixture_name);wait("✓ "+fixture_name);snap("transfer-file-selected")
        activate("Выбрать (1)");wait("Выбрано: 1");snap("transfer-ready-to-send")
        activate("Очистить")
        activate("Ввести адрес")
        wait_visible_after_ime(lambda v:matches(v,"Адрес с экрана другого устройства"),"manual peer address")
        snap("transfer-manual-address")
        activate("Скрыть ввод адреса")
    activate("Остановить передачу");wait("Включить передачу" if a.seed_vc67 else "Приём выключен");snap("transfer-disabled")
def shell_forward(port):
    b=cmd(["adb","forward","tcp:0","tcp:"+str(port)]).decode().strip()
    if not b.isdecimal():raise AssertionError("AVD port allocation failed")
    return b
def finish_manifest(diagnostic_only=False):
    manifest={"device":("phone-vc67-before" if a.seed_vc67 else a.role),"deviceType":"Android emulator","sourceSha":os.environ["NEXUS_SOURCE_SHA"],"apkSha256":os.environ["NEXUS_APK_SHA"],"api":shell("getprop","ro.build.version.sdk"),"model":shell("getprop","ro.product.model"),"density":shell("wm","density"),"size":shell("wm","size"),"checks":events,"screens":images,"limitations":issues}
    if diagnostic_only:manifest["diagnosticOnly"]=True
    (out/"manifest.json").write_text(json.dumps(manifest,ensure_ascii=False,indent=2))
    for e in events: print(e)
    for e in issues: print("LIMITATION:",e)
    return 1 if any(r["status"]!="pass" for r in events) else 0

def run_all():
    try:
        if a.seed_vc67:
            check(seed_vc67)
            check(transfer_view)
        elif vc78() and os.environ.get("NEXUS_V78_SCOPED_QA")=="1":
            if a.role=="phone":
                check(home_view);check(verify_upgrade)
            elif a.role=="tv":
                def extra_route_suite():
                    from extra_routes import run_extra_routes
                    run_extra_routes(globals())
                check(extra_route_suite)
            elif a.role.startswith("tablet"):
                check(transfer_view)
            else:raise AssertionError("Unregistered vc78 role")
        else:
            for fn in (home_view,nested_storage,settings_view,links_view,transfer_view):check(fn)
            if a.role=="phone":check(verify_upgrade)
            def extra_route_suite():
                from extra_routes import run_extra_routes
                run_extra_routes(globals())
            check(extra_route_suite)
    except StartupProofRejected as exc:
        # A terminal launch rejection already produced a failing check and
        # retained startup/foreground evidence. Remaining dependent scenarios
        # are NOT RUN, not synthetic pass records. Keep the failing manifest.
        issues.append("Startup proof rejected; remaining dependent scenarios not run: "+str(exc)[:240])
    return finish_manifest()

if __name__=="__main__":sys.exit(run_all())
