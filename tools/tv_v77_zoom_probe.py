#!/usr/bin/env python3
"""Short hosted Android TV 28 replay of physical D-pad double OK / pan / fit.
Run with the built APK installed (or set APK_PATH); uses existing v73 native helpers
and test fixture format, ffmpeg already present for TV media fixture checks.
No Compose-generated clicks, no simulated state, no user files.
"""
import os
import pathlib
import struct
import subprocess
import tempfile
import time
import xml.etree.ElementTree as ET
import zlib
import tv_v73_live_probe as v

v.out = pathlib.Path("tv-zoom-proof")
v.out.mkdir(exist_ok=True)

def pattern(path):
    # Same 320x240 PNG fixture format as the existing TV replay; quadrants make
    # native panning visible in real screen pixels, rather than a static label.
    def chunk(t,x):
        return struct.pack(">I",len(x))+t+x+struct.pack(">I",zlib.crc32(t+x)&0xffffffff)
    w,h=320,240
    colors=((220,35,50),(20,180,60),(230,170,20),(180,25,180))
    rows=b"".join(b"\0"+b"".join(bytes(colors[(y>=h//2)*2+(x>=w//2)]) for x in range(w)) for y in range(h))
    path.write_bytes(b"\x89PNG\r\n\x1a\n"+chunk(b"IHDR",struct.pack(">IIBBBBB",w,h,8,2,0,0,0))+chunk(b"IDAT",zlib.compress(rows))+chunk(b"IEND",b""))

def frame(name):
    png=v.adb("exec-out","screencap","-p",binary=True)
    (v.out/(name+".png")).write_bytes(png)
    w,h=struct.unpack(">II",png[16:24])
    raw=subprocess.run(["ffmpeg","-v","error","-f","image2pipe","-i","pipe:0",
        "-f","rawvideo","-pix_fmt","rgb24","pipe:1"],input=png,stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,check=True,timeout=12).stdout
    assert len(raw)==w*h*3,(name,w,h,len(raw))
    return w,h,raw

def pixel(f,x,y):
    w,h,raw=f
    i=(int(y*(h-1))*w+int(x*(w-1)))*3
    return tuple(raw[i:i+3])

def dark(c): return max(c)<35
def blue(c): return c[2]>120 and c[2]>c[0]+70 and c[2]>c[1]+70

def changed(a,b):
    # Ignore top and bottom toolbars; compare actual image interior.
    pts=[(x/20,y/20) for x in range(2,19) for y in range(4,17)]
    return sum(max(abs(p-q) for p,q in zip(pixel(a,x,y),pixel(b,x,y)))>45
               for x,y in pts)/len(pts)

def native_open(name):
    assert v.focus_and_open(name)=="remote", "Fixture entry did not accept D-pad: "+name

def double_ok():
    # A single Android shell dispatch sends two complete KEY_DOWN/UP sequences
    # consecutively, within the app's 350ms double-press window.
    v.adb("shell","input","keyevent","KEYCODE_DPAD_CENTER","KEYCODE_DPAD_CENTER")
    time.sleep(.45)

def main():
    assert v.adb("shell","getprop","ro.build.version.sdk").strip()=="28"
    if os.environ.get("APK_PATH"): v.adb("install","-r","-g",os.environ["APK_PATH"])
    v.adb("logcat","-c")
    v.start()
    v.waitnode("nexus-storage-received")
    dest="/sdcard/Download/Передача/pfm-v77-zoom-qa"
    v.adb("shell","mkdir","-p",dest)
    with tempfile.TemporaryDirectory() as d:
        d=pathlib.Path(d)
        pattern(d/"a-tv.png"); v.png(d/"b-tv.png",(30,60,220))
        for f in d.iterdir():v.adb("push",str(f),dest+"/"+f.name)
    native_open("nexus-storage-received")
    native_open("pfm-v77-zoom-qa")
    native_open("a-tv.png")
    v.waitnode("tv-media-surface")
    time.sleep(3.4)
    first=frame("01-photo-fit")
    assert first[0]/first[1]>1.45 and dark(pixel(first,.05,.5)), "Expected 4:3 photo fit in wide TV viewport"
    assert not blue(pixel(first,.45,.45)) and not dark(pixel(first,.45,.45)), "First fixture not decoded"
    double_ok()
    zoom=frame("02-photo-zoom")
    assert not dark(pixel(zoom,.05,.5)) and changed(first,zoom)>.04, "Double OK did not enlarge photo"
    v.key("DPAD_RIGHT",.35)
    pan=frame("03-photo-pan-horizontal")
    assert changed(zoom,pan)>.025, "Right arrow did not pan actual zoomed photo"
    assert not blue(pixel(pan,.45,.45)), "Right arrow incorrectly switched files while zoomed"
    v.key("DPAD_DOWN",.35)
    pan2=frame("04-photo-pan-vertical")
    assert changed(pan,pan2)>.025, "Down arrow did not pan actual zoomed photo"
    double_ok()
    fit=frame("05-photo-fit-again")
    assert dark(pixel(fit,.05,.5)) and changed(first,fit)<.04, "Second double OK did not restore original fit"
    v.key("DPAD_RIGHT",.8)
    nxt=frame("06-next-photo")
    assert blue(pixel(nxt,.45,.45)), "At fit, Right did not open the next photo"
    v.key("DPAD_LEFT",.8)
    previous=frame("07-previous-photo")
    assert not dark(pixel(previous,.45,.45)) and not blue(pixel(previous,.45,.45)), "At fit, Left did not restore previous photo"
    time.sleep(3.4)
    v.key("DPAD_DOWN",.15)
    v.waitnode("Сведения",5)
    v.snapshot("08-controls-after-fit")
    v.key("BACK")
    root,_=v.waitnode("a-tv.png")
    assert not any(v.matches(n,"tv-media-surface") for n in root.iter("node")), "Back left the viewer open"
    v.crashcheck("tv-photo-zoom")
    (v.out/"result.txt").write_text("PASS: real API28 double OK zoom, native horizontal/vertical pan, fit restore, next/previous, controls and Back; screenshot pixel checks.\n")
    print((v.out/"result.txt").read_text(),flush=True)

if __name__=="__main__":
    try: main()
    finally:
        try:
            v.snapshot("last-screen")
            (v.out/"logcat.txt").write_text(v.adb("logcat","-d","-t","2000",check=False))
            (v.out/"window.xml").write_text(ET.tostring(v.ui(),encoding="unicode"))
        except Exception as e: print("Evidence capture:",e,flush=True)
