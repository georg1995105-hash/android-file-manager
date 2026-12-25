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
    if not tv: return _non_tv_ui()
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

def check(fn):
    try:fn();events.append({"check":fn.__name__,"status":"pass"})
    except Exception as exc:
        events.append({"check":fn.__name__,"status":"fail","error":str(exc)[:280]})
        try:snap("failure-"+fn.__name__)
        except Exception:pass
def launch():
    shell("am","force-stop",pkg);shell("am","start","-W","-n",pkg+"/.MainActivity")
    for i in range(6):
        v=ui()
        ns=matches(v,("Разрешить","Продолжить","Во время использования приложения"))
        if ns and not any(n.get("package")==pkg for n in ns):
            if tv:key(23)
            else:shell("input","tap",*center(ns[0]))
            continue
        if matches(v,("Память","Хранилище","Настройки")):return
        time.sleep(.5)
    raise AssertionError("Cannot reach real hub")
def nav(name):
    tags={"Настройки":"SETTINGS","Передача":"TRANSFER","Ссылки":"LINKS","Хранилище":"STORAGE"}
    tag="@hub-tab-"+tags[name];v=ui()
    if matches(v,tag):return activate(tag)
    if not a.seed_vc67:raise AssertionError("Missing addressable root tab in tested release: "+tag)
    # Legacy phone (vc67) has an untagged touch bar; pick the clickable label at the bottom, not a homonymous heading.
    nodes=matches(v,name);assert nodes
    n=max(nodes,key=lambda n:center(n)[1]);shell("input","tap",*center(n));time.sleep(.4)
def home_view():
    launch();v=snap("01-storage")
    assert matches(v,("Отправить файлы","Отправка файлов")), "No primary send action on home"
    assert matches(v,"Полученные файлы"),"No entry to real received files"
    assert matches(v,"Личное облако"),"Missing personal cloud entry"
    counts=lambda t:len(matches(v,t))
    assert all(counts(t)>0 for t in ["Передача","Ссылки","Настройки"]), "Incomplete root navigation"
    # Verifies macro orientation/dimensions; independently review genuine raster captures.
    frame=images[-1];w,h=frame["width"],frame["height"]
    assert (w>h)==(a.role in ("tablet-landscape","tv")), (a.role,w,h)

    # Actual four touch/focus targets, not a decoratively positioned title.
    # This gate measures the owner's current geometry on the known emulator
    # profiles, independent of whether the section names have translations.
    controls = []
    for tag in ("STORAGE", "TRANSFER", "LINKS", "SETTINGS"):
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
        "width":w,"height":h,"tabs":dict(zip(("STORAGE","TRANSFER","LINKS","SETTINGS"),controls))},indent=2))

    if a.role in ("tablet-landscape","tv"):
        want=1.6 if a.role=="tablet-landscape" else 16/9
        assert abs(w/h-want)<.03, (w,h,want)
def nested_storage():
    for label,marker in (("Внутренняя память","local-files"),("Личное облако","personal-cloud"),("Все недавние файлы","recent-files")):
        launch();activate(label);snap("storage-"+marker);key(4)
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
    return next(iter(unique.values()))
def select_category(label):
    v=ui();n=category_control(v,label)
    if tv:
        if n.get("resource-id"):remote("@"+n.get("resource-id").split("/")[-1]);key(23)
        else:
            remote(label,target_box=bounds(n));key(23)
    else:shell("input","tap",*center(n))
    time.sleep(.25)
def settings_view():
    launch();nav("Настройки")
    cats=("Приложение","Хранилище","Безопасность","Внешний вид")
    anchors=("Версия и обновления","Анализ памяти","Личный сейф","Главная и размер плиток")
    v,_=wait(anchors[0]);points=[]
    for label in cats:
        points.append(center(category_control(v,label)))
    w=int.from_bytes(capture_png()[16:20],"big")
    x=[t[0] for t in points];y=[t[1] for t in points]
    if a.role=="phone":
        assert x[1]>x[0] and x[3]>x[2] and max(abs(y[1]-y[0]),abs(y[3]-y[2]))<35 and y[2]>y[0],("phone 2x2",points)
    if a.role in ("tablet-landscape","tablet-portrait","tv"):
        detail=matches(v,anchors[0])[0]
        assert max(x)-min(x)<w*.1 and center(detail)[0]>max(x) and all(y[i]<y[i+1] for i in range(3)),("left rail/detail",points)
    for i,cat in enumerate(cats):
        if i:select_category(cat)
        v,_=wait(anchors[i])
        assert all(not matches(v,other) for j,other in enumerate(anchors) if j!=i),"Another category's controls leaked"
        snap("settings-"+str(i+1))
        if i==0:
            activate("Резервные копии");snap("settings-backup");key(4);wait(anchors[i])
        if i==1:
            for label,id in [("Анализ памяти","analysis"),("Корзина","trash")]:
                activate(label);snap("storage-"+id);key(4);wait(anchors[i])
        if i==2:
            activate(anchors[i]);secure_vault_entry();key(4);wait(anchors[i])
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
    if a.seed_vc67:
        check(seed_vc67)
        check(transfer_view)
    else:
        for fn in (home_view,nested_storage,settings_view,links_view,transfer_view):check(fn)
        if a.role=="phone":check(verify_upgrade)
        def extra_route_suite():
            from extra_routes import run_extra_routes
            run_extra_routes(globals())
        check(extra_route_suite)
    return finish_manifest()

if __name__=="__main__":sys.exit(run_all())
