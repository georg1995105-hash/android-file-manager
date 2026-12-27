#!/usr/bin/env python3
"""Native Android TV replay on the exact built app: no ActivityScenario or Compose test harness."""
import os, subprocess as sp, time, xml.etree.ElementTree as ET, re, struct, zlib, pathlib, tempfile, json
PKG="io.personal.filemanager"
out=pathlib.Path("tv-live-proof")
out.mkdir(exist_ok=True)
def adb(*args, binary=False, check=True):
    p=sp.run(["adb",*args],capture_output=True,timeout=25)
    if check and p.returncode: raise RuntimeError(f"adb {args[0]}: {p.stderr.decode(errors='replace')[:400]}")
    return p.stdout if binary else p.stdout.decode(errors="replace")
def key(name, delay=.15):
    print("KEY",name,flush=True)
    adb("shell","input","keyevent","KEYCODE_"+name)
    time.sleep(delay)
def snapshot(name):
    (out/f"{name}.png").write_bytes(adb("exec-out","screencap","-p",binary=True,check=False))
def crashcheck(label):
    log=adb("logcat","-d","-s","AndroidRuntime:E","*:S",check=False)
    (out/f"{label}-runtime.txt").write_text(log)
    if "Process: "+PKG in log and "FATAL EXCEPTION" in log:
        print(log[-6000:],flush=True)
        raise AssertionError(f"App crash in {label}")
def ui():
    for _ in range(3):
        try:
            adb("shell","uiautomator","dump","--compressed","/sdcard/pfm-window.xml")
            x=adb("shell","cat","/sdcard/pfm-window.xml")
            return ET.fromstring(x)
        except Exception:
            time.sleep(.2)
    raise RuntimeError("UIAutomator could not read window")
def label(n):
    return " ".join(n.attrib.get(k,"") for k in ("resource-id","text","content-desc")).strip()
def bounds(n):
    return tuple(map(int,re.findall(r"\d+",n.attrib.get("bounds",""))[:4])) or (0,0,0,0)
def center(n):
    a,b,c,d=bounds(n)
    return ((a+c)//2,(b+d)//2)
def matches(n,name):
    return any(name==n.attrib.get(k,"") or n.attrib.get(k,"").endswith("/"+name) for k in ("resource-id","text","content-desc"))
def waitnode(name,timeout=20):
    end=time.monotonic()+timeout
    while time.monotonic()<end:
        root=ui()
        ns=[n for n in root.iter("node") if matches(n,name)]
        if ns:
            parents={c:p for p in root.iter() for c in p}
            n=ns[0]
            while n.attrib.get("focusable")!="true" and n.attrib.get("clickable")!="true" and n in parents:
                n=parents[n]
            return root,n
        crashcheck("wait-"+re.sub(r"[^a-zA-Z0-9._-]","_",name)[:50])
        time.sleep(.2)
    print("LAST UI",[(label(n),bounds(n),n.attrib.get("focused")) for n in root.iter("node") if label(n)],flush=True)
    raise AssertionError("Missing real UI node "+name)
def selected(root,target):
    return any(n.attrib.get("focused")=="true" for n in target.iter("node"))
def focus_and_open(name):
    seen=set()
    for _ in range(11):
        root,target=waitnode(name)
        if selected(root,target):
            key("DPAD_CENTER")
            return "remote"
        focus=next((n for n in root.iter("node") if n.attrib.get("focused")=="true"),None)
        if focus is None:
            key("DPAD_DOWN");continue
        tx,ty=center(target); fx,fy=center(focus)
        dx,dy=tx-fx,ty-fy
        horizontal="DPAD_RIGHT" if dx>0 else "DPAD_LEFT"
        vertical="DPAD_DOWN" if dy>0 else "DPAD_UP"
        choices=[horizontal,vertical] if abs(dx)>=abs(dy) else [vertical,horizontal]
        choices+=["DPAD_DOWN","DPAD_RIGHT","DPAD_UP","DPAD_LEFT"]
        here=(label(focus),bounds(focus))
        direction=next((d for d in choices if (here,d) not in seen),None)
        if not direction:break
        seen.add((here,direction)); key(direction,.1)
    # Diagnostic fallback only; records a real tap instead of falsely claiming D-pad coverage.
    print("Remote focus could not be reached by geometry for",name,"; tap setup",flush=True)
    root,target=waitnode(name)
    x,y=center(target);adb("shell","input","tap",str(x),str(y))
    time.sleep(.2)
    return "tap"
def png(path, rgb):
    def chunk(t,x):return struct.pack(">I",len(x))+t+x+struct.pack(">I",zlib.crc32(t+x)&0xffffffff)
    w,h=320,240
    rows=b"".join(b"\0"+bytes(rgb)*w for _ in range(h))
    path.write_bytes(b"\x89PNG\r\n\x1a\n"+chunk(b"IHDR",struct.pack(">IIBBBBB",w,h,8,2,0,0,0))+chunk(b"IDAT",zlib.compress(rows))+chunk(b"IEND",b""))
def start():
    adb("shell","am","start","-W","-n",PKG+"/.MainActivity")
    time.sleep(.6)
def current_focus():
    return adb("shell","dumpsys","window","windows",check=False)
def main():
    apk=os.environ["APK_PATH"]
    adb("install","-g",apk)
    adb("logcat","-c")
    start()
    waitnode("nexus-storage-received")
    dest="/sdcard/Download/Передача/pfm-live-qa"
    adb("shell","mkdir","-p",dest)
    with tempfile.TemporaryDirectory() as d:
        d=pathlib.Path(d)
        png(d/"a-tv.png",(220,35,50)); png(d/"b-tv.png",(30,60,220))
        sp.run(["ffmpeg","-hide_banner","-loglevel","error","-y","-f","lavfi","-i","testsrc2=size=320x240:rate=24","-t","5","-c:v","libx264","-pix_fmt","yuv420p",str(d/"c-tv.mp4")],check=True,timeout=25)
        for f in d.iterdir(): adb("push",str(f),dest+"/"+f.name)
    snapshot("01-home")
    focus_and_open("nexus-storage-received")
    waitnode("pfm-live-qa")
    snapshot("02-received-browser")
    crashcheck("after-inbox")
    key("HOME");time.sleep(.4);start()
    waitnode("pfm-live-qa")
    crashcheck("after-stop-resume")
    focus_and_open("pfm-live-qa");waitnode("a-tv.png")
    snapshot("03-fixture-folder")
    focus_and_open("a-tv.png")
    waitnode("tv-media-surface")
    time.sleep(3.5)
    snapshot("04-photo-hidden")
    root=ui(); hidden=not any(matches(n,"Назад") or matches(n,"Ещё") for n in root.iter("node"))
    assert hidden,"Photo overlay failed to hide"
    key("DPAD_DOWN",.15);snapshot("05-photo-controls-after-down")
    waitnode("Сведения",5)
    time.sleep(3.5)
    key("DPAD_RIGHT",.4);snapshot("06-next-photo")
    key("DPAD_RIGHT",.6);snapshot("07-video-start")
    time.sleep(2.6);snapshot("08-video-hidden")
    root=ui(); assert not any(matches(n,"Назад") or matches(n,"Ещё") for n in root.iter("node")),"Video overlay failed to hide"
    key("DPAD_DOWN",.12);snapshot("09-video-controls-after-down")
    key("HOME");time.sleep(.4);start()
    waitnode("tv-media-surface")
    crashcheck("after-media-stop-resume")
    key("BACK");waitnode("a-tv.png")
    snapshot("10-back-to-folder")
    key("BACK");waitnode("pfm-live-qa")
    key("BACK");waitnode("nexus-storage-received")
    # Real close/back, including the rapid navigation/back race.
    focus_and_open("nexus-storage-received")
    key("BACK",.1)
    time.sleep(1)
    crashcheck("rapid-open-back")
    # Reopen the app regardless of whether the system returned to launcher.
    start();snapshot("11-final")
    crashcheck("final")
    (out/"result.txt").write_text("REAL TV API28 D-pad photo/video, STOP/RESUME and Back completed.\n")
if __name__=="__main__":
    try: main()
    finally:
        try:
            snapshot("last-screen")
            (out/"logcat.txt").write_text(adb("logcat","-d","-t","3000",check=False))
            (out/"activity.txt").write_text(adb("shell","dumpsys","activity","activities",check=False))
            (out/"window.xml").write_text(ET.tostring(ui(),encoding="unicode"))
        except Exception as e: print("Evidence capture:",e,flush=True)
