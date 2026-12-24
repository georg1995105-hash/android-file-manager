#!/usr/bin/env python3
"""Black-box acceptance on a disposable Android emulator. All captures come from the installed APK."""
import argparse, collections, hashlib, json, os, re, subprocess as sp, sys, time, urllib.request, xml.etree.ElementTree as ET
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
def ui():
    for _ in range(3):
        try:
            shell("uiautomator","dump","/sdcard/window_nexus.xml")
            return ET.fromstring(cmd(["adb","exec-out","cat","/sdcard/window_nexus.xml"]))
        except (ET.ParseError, sp.SubprocessError): time.sleep(.35)
    raise AssertionError("Android did not return valid UI hierarchy")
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
def hit(f,c):
    return (f is c or bounds(f)==bounds(c) or c in list(f.iter()) or f in list(c.iter()))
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
def snap(name):
    v=ui()
    if not any(n.get("package")==pkg for n in v.iter("node")):
        raise AssertionError("Expected app in foreground: "+name)
    png=cmd(["adb","exec-out","screencap","-p"])
    if png[:8]!=b"\x89PNG\r\n\x1a\n":raise AssertionError("Non-PNG frame")
    path=out/(name+".png");path.write_bytes(png)
    ET.ElementTree(v).write(out/(name+".xml"),encoding="utf-8",xml_declaration=True)
    images.append({"name":name,"file":path.name,"sha256":hashlib.sha256(png).hexdigest(),
                   "width":int.from_bytes(png[16:20],"big"),"height":int.from_bytes(png[20:24],"big")})
    return v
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
    w=int.from_bytes(cmd(["adb","exec-out","screencap","-p"])[16:20],"big")
    x=[t[0] for t in points];y=[t[1] for t in points]
    if a.role=="phone":
        assert x[1]>x[0] and x[3]>x[2] and max(abs(y[1]-y[0]),abs(y[3]-y[2]))<35 and y[2]>y[0],("phone 2x2",points)
    if a.role in ("tablet-landscape","tv"):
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
            activate(anchors[i]);snap("vault-entry");key(4);wait(anchors[i])
def back_to_links():
    key(4);wait("Ссылки")
def create_link(url,title):
    activate("Добавить ссылку");wait("Адрес (URL)");snap("links-dialog-"+title)
    for idx,value in enumerate((url,title)):
        v=ui();fields=[n for n in v.iter("node") if n.get("class")=="android.widget.EditText" and visible(n)]
        assert len(fields)>=2,"No real link editor"
        if tv:
            label=("Адрес (URL)","Название")[idx]
            # Form focus/link creation use real D-pad; actual text input is the AVD hardware keyboard.
            current=focus(v)
            if current is None or not hit(current,fields[idx]):
                remote(label)
        else:shell("input","tap",*center(fields[idx]))
        shell("input","text",value);time.sleep(.35)
        if "mInputShown=true" in shell("dumpsys","input_method") or "mIsInputViewShown=true" in shell("dumpsys","input_method"):key(4)
    activate("Сохранить");v,link=wait(title);snap("links-saved-"+title)

def links_view():
    launch();nav("Ссылки");wait("Добавить ссылку")
    if a.role=="tablet-portrait":
        wait("NexusQA-tablet-landscape");snap("links-preserved-after-rotation")
    elif a.role=="phone":
        wait("NexusUpgrade67");snap("links-migrated-from-vc67")
    else:snap("links-empty")
    title="NexusQA-"+a.role
    create_link("https://example.invalid/nexus-qa",title)
    if tv:
        before=remote(title);key(23);time.sleep(1)
        fg=shell("dumpsys","activity","activities")
        external=next((l for l in fg.splitlines() if re.search(r'(?:mResumedActivity|topResumedActivity|ResumedActivity):?=',l)), "")
        # Do not mistake resolver or no browser for a successful external round trip.
        if pkg in external or not external or re.search(r'ResolverActivity|ChooserActivity',external):
            issues.append("TV external browser round-trip unverified (no confirmed launched browser); no replacement APK was installed")
        else:
            key(4);v,n=wait(title);f=focus(v)
            assert f is not None and hit(f,target_for(v,n)), "Back lost saved-link focus"
            snap("links-tv-back")
        activate("Действия");wait("Изменить");snap("links-menu");activate("Изменить");wait("Адрес (URL)");key(4);wait(title)
    launch();nav("Ссылки");wait(title);snap("links-after-restart")
def transfer_view():
    launch();nav("Передача");v,_=wait("Приём файлов")
    snap("transfer-initial")
    if matches(v,"Включить передачу"):activate("Включить передачу")
    for i in range(12):
        v=ui()
        if matches(v,"QR подключения"):break
        time.sleep(.5)
    assert matches(v,"Приём включён") and matches(v,"QR подключения"),"No active receiver/QR"
    links=[z for n in v.iter("node") for z in words(n) if re.search(r'https?://',z)]
    urls=[z for l in links for z in re.findall(r'https?://[^\s;,]+',l)]
    assert urls, "Visible transfer URL absent"
    from urllib.parse import urlparse
    p=urlparse(urls[0]);assert p.hostname and p.port and p.scheme in ("http","https")
    v=snap("transfer-enabled")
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
            filename="nexus-fixture-"+a.role+".bin"
            fid=request("POST","/offer",{"name":filename,"size":len(payload),"batch":batch})["id"]
            assert request("PUT","/upload/"+fid,payload,{"X-Offset":"0"})["offset"]==len(payload)
            request("POST","/upload/"+fid)
            assert request("GET","/upload/"+fid)["done"],"Uploaded fixture not committed by receiver"
            hits=cmd(["adb","shell","find","/sdcard/","-type","f","-name",filename],check=False).decode().splitlines()
            hits=[h.strip() for h in hits if h.strip().startswith("/sdcard/") and h.strip().endswith("/"+filename)]
            assert len(hits)==1, "Exactly one received fixture required: "+filename
            import shlex
            actual=cmd(["adb","exec-out","cat",shlex.quote(hits[0])])
            assert payload==actual, "Received bytes differ from sent disposable file"
            events.append({"check":"receiver-approved-exact-bytes","status":"pass","bytes":len(actual),"sha256":hashlib.sha256(actual).hexdigest()})
        finally:cmd(["adb","forward","--remove","tcp:"+fwd])

    for title,suffix in [("Полученные файлы","received")]:
        activate(title);wait("nexus-fixture-"+a.role+".bin");snap("transfer-"+suffix);key(4)
    wait("Остановить передачу");activate("Остановить передачу");wait("Приём выключен");snap("transfer-disabled")
def shell_forward(port):
    b=cmd(["adb","forward","tcp:0","tcp:"+str(port)]).decode().strip()
    if not b.isdecimal():raise AssertionError("AVD port allocation failed")
    return b
if a.seed_vc67:
    check(seed_vc67)
else:
    for fn in (home_view,nested_storage,settings_view,links_view,transfer_view):check(fn)
    if a.role=="phone":check(verify_upgrade)
manifest={"device":("phone-vc67-before" if a.seed_vc67 else a.role),"deviceType":"Android emulator","sourceSha":os.environ["NEXUS_SOURCE_SHA"],"apkSha256":os.environ["NEXUS_APK_SHA"],"api":shell("getprop","ro.build.version.sdk"),"model":shell("getprop","ro.product.model"),"density":shell("wm","density"),"size":shell("wm","size"),"checks":events,"screens":images,"limitations":issues}
(out/"manifest.json").write_text(json.dumps(manifest,ensure_ascii=False,indent=2))
for e in events: print(e)
for e in issues: print("LIMITATION:",e)
if any(r["status"]!="pass" for r in events):sys.exit(1)
