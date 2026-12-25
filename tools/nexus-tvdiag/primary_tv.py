#!/usr/bin/env python3
"""Only live primary Android TV 9 scenes. No app data changes or touch shortcuts."""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess as sp
import sys
import time
from urllib.parse import urlparse
import urllib.request
import xml.etree.ElementTree as ET

from extra_probe import load_visual, prop

TAB_ORDER = ("STORAGE", "TRANSFER", "LINKS", "SETTINGS")
APP_PACKAGE = "io.personal.filemanager"
FRAME = (1920, 1080)
REQUIRED = ("primary_storage", "primary_transfer", "primary_settings", "primary_links")
NAMES = {"STORAGE": "primary-storage", "TRANSFER": "primary-transfer",
         "SETTINGS": "primary-settings", "LINKS": "primary-links"}

class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args, **kwargs):
        return None

def main(out, phase):
    serial = sp.run(["adb", "get-serialno"], capture_output=True, check=True, timeout=5).stdout.decode().strip()
    assert serial.startswith("emulator-") and prop("getprop", "ro.build.version.sdk") == "28"
    assert "1" in (prop("getprop", "ro.kernel.qemu"), prop("getprop", "ro.boot.qemu"))
    assert "feature:android.software.leanback" in sp.check_output(
        ["adb", "shell", "pm", "list", "features"], timeout=8).decode().splitlines()
    out.mkdir(parents=True, exist_ok=True)
    m = load_visual(out)
    proof = {}
    if phase == "links":
        try:
            old = json.loads((out / "manifest.json").read_text())
            assert old["sourceSha"] == os.environ["NEXUS_SOURCE_SHA"]
            assert old["apkSha256"] == os.environ["NEXUS_APK_SHA"]
            assert old["harnessSha"] == os.environ["NEXUS_DIAGNOSTIC_HARNESS_SHA"]
            assert old["diagnosticOnly"] is True
            m.events.extend(old["checks"])
            m.images.extend(old["screens"])
            m.issues.extend(old["limitations"])
            proof.update(old["primaryProof"])
        except (AssertionError, KeyError, ValueError, OSError) as exc:
            m.events.append({"check":"primary_first_phase_manifest","status":"fail","error":str(exc)})

    def tabs(root):
        assert any(n.get("package")==APP_PACKAGE for n in root.iter("node")), "Wrong foreground app"
        result = {}
        for tag in TAB_ORDER:
            controls = m.matches(root, "@hub-tab-" + tag)
            assert len(controls)==1, ("missing or duplicate actual top navigation",tag,len(controls))
            n = controls[0]; box = m.bounds(n)
            assert n.get("clickable")=="true" and n.get("focusable")=="true", ("not a D-pad tab",tag)
            l,t,r,b = box
            assert 0<=l<r<=FRAME[0] and 0<=t<b<FRAME[1]//4, ("top nav clipped or misplaced",tag,box)
            result[tag] = n
        boxes = [m.bounds(result[tag]) for tag in TAB_ORDER]
        cx = [m.center(result[t])[0] for t in TAB_ORDER]
        cy = [m.center(result[t])[1] for t in TAB_ORDER]
        assert max(cy)-min(cy)<=18, ("top nav not one row",boxes)
        assert all(boxes[i][2]<=boxes[i+1][0] and cx[i]<cx[i+1] for i in range(3)), ("top navigation overlap/order",boxes)
        selected = [k for k,n in result.items() if n.get("selected")=="true"]
        assert len(selected)==1, ("active tab not unique",selected)
        return result, selected[0]

    def enter(tag, anchor):
        root = m.ui()
        if not m.matches(root,"@hub-tab-STORAGE"): m.launch()
        m.remote("@hub-tab-"+tag)
        before = m.ui(); targets, selected = tabs(before)
        f = m.focus(before)
        assert f is not None and m.hit(f, targets[tag]), ("D-pad did not focus actual tab",tag)
        ET.ElementTree(before).write(out/(NAMES[tag]+"-tab-focused.xml"), encoding="utf-8", xml_declaration=True)
        proof[tag] = {"focusedTab":tag,"focusBounds":m.bounds(f),"beforeSelection":selected}
        if tag=="TRANSFER":
            # Actual focus ring on an inactive tab, before activation.
            m.snap("primary-focus-before-transfer",observed=before)
            proof[tag]["focusPngSha256"]=m.images[-1]["sha256"]
        m.key(23)
        for _ in range(8):
            v = m.ui()
            if m.matches(v,anchor):
                n,active = tabs(v)
                if active==tag:return v
            time.sleep(.25)
        raise AssertionError("D-pad activation did not open selected section: "+tag)

    def scene(tag, v, **details):
        controls, selected = tabs(v)
        assert selected==tag
        m.snap(NAMES[tag], observed=v)
        row = m.images[-1]
        assert (row["width"],row["height"])==FRAME, "Expected real 1920x1080 PNG"
        f = m.focus(v)
        proof[tag].update({
            "selectedTab":selected,"tabBounds":{k:m.bounds(n) for k,n in controls.items()},
            "activeFocusBounds":m.bounds(f) if f is not None else None,
            "focusHierarchy":NAMES[tag]+"-tab-focused.xml",
            "screenSha256":row["sha256"], **details})
        return row

    def primary_storage():
        m.launch()
        v=enter("STORAGE", "Внутренняя память")
        v,_=m.wait(("~Заполнено:", "Объём недоступен"),attempts=8)
        for label in ("Внутренняя память","Отправить файлы","Полученные файлы","Личное облако","Недавние файлы"):
            assert m.matches(v,label), ("Missing dashboard action/metric",label)
        scene("STORAGE",v)

    def qr_tools():
        temp = Path(os.environ["RUNNER_TEMP"])
        jar = temp/"nexus-zxing.jar"
        cls = temp/"ReadQr.class"
        if not (jar.is_file() and cls.is_file()):
            # Same declared QR dependency/version and existing reader as official QA.
            # Nothing is installed on CONTROL/the Android device; no APK rebuilding.
            assert "com.google.zxing:core:3.5.3" in Path("app/build.gradle.kts").read_text()
            base="https://repo.maven.apache.org/maven2/com/google/zxing/core/3.5.3/core-3.5.3.jar"
            download=["curl","--proto","=https","-fsSL","--retry","2","--max-time","30"]
            sp.run(download+[base,"-o",str(jar)],check=True,timeout=60)
            digest=sp.check_output(download+[base+".sha1"],timeout=60).decode().split()[0].lower()
            assert re.fullmatch(r"[a-f0-9]{40}",digest) and hashlib.sha1(jar.read_bytes()).hexdigest()==digest
            sp.run(["javac","-cp",str(jar),"-d",str(temp),"tools/nexus-qa/ReadQr.java"],check=True,timeout=30)
        return str(temp)+os.pathsep+str(jar)

    def primary_transfer():
        v=enter("TRANSFER","Приём файлов")
        started = bool(m.matches(v,"Включить передачу"))
        if started:m.activate("Включить передачу")
        try:
            v,_=m.wait("QR подключения",attempts=12)
            assert m.matches(v,"Приём включён")
            assert m.matches(v,"Выбрать файлы"),"Main sending action not visible"
            qr_node=m.matches(v,"QR подключения")[0]
            box=m.bounds(qr_node)
            assert 0<=box[0]<box[2]<=FRAME[0] and 0<=box[1]<box[3]<=FRAME[1]
            urls=[u for n in v.iter("node") for t in m.words(n) for u in re.findall(r"https?://[^\s;,]+",t)]
            assert urls,"No live address rendered"
            row=scene("TRANSFER",v,qrBounds=box)
            actual=sp.check_output(["java","-cp",qr_tools(),"ReadQr",str(out/row["file"]),*map(str,box)],
                timeout=20).decode().strip()
            assert actual.rstrip("/") in [u.rstrip("/") for u in urls], "Real screenshot QR disagrees with visible address"
            p=urlparse(actual);assert p.scheme=="http" and p.hostname and p.port
            fwd=m.shell_forward(p.port)
            try:
                # Read only normal unauthenticated receiver web page on this disposable AVD.
                # No pairing, upload, other network host or authentication shortcut.
                opener=urllib.request.build_opener(NoRedirect())
                with opener.open(urllib.request.Request("http://127.0.0.1:"+fwd+"/",headers={"Host":p.netloc}),
                                 timeout=8) as r:
                    body=r.read(32768)
                    assert r.status==200 and "Выбрать файлы".encode() in body,"QR endpoint not serving real transfer page"
                    proof["TRANSFER"].update(qrDecodedFromPng=actual,visibleUrlMatch=True,liveHttpStatus=r.status)
            finally: m.cmd(["adb","forward","--remove","tcp:"+fwd])
        finally:
            if started:
                v=m.ui()
                if m.matches(v,"Остановить передачу"):
                    m.activate("Остановить передачу")
                    m.wait("Приём выключен",attempts=6)
                else:
                    assert m.matches(v,"Приём выключен"),"Unable to return receiver to original stopped state"

    def primary_settings():
        enter("SETTINGS", "Версия и обновления")
        cats=("Приложение","Хранилище","Безопасность","Внешний вид")
        anchors=("Версия и обновления","Анализ памяти","Личный сейф","Главная и размер плиток")
        def settings_layout(index):
            root,_=m.wait(anchors[index],attempts=6)
            points=[m.center(m.category_control(root,label)) for label in cats]
            node=m.matches(root,anchors[index])[0]
            assert max(x for x,y in points)-min(x for x,y in points)<FRAME[0]*.1
            assert all(points[i][1]<points[i+1][1] for i in range(3)), ("left categories not vertically ordered",points)
            assert m.center(node)[0]>max(x for x,y in points),"Selected settings detail not on the right"
            assert all(not m.matches(root,x) for i,x in enumerate(anchors) if i!=index), "Unselected categories leaked content"
            return root, points, m.bounds(node)
        initial, left_before, detail_before = settings_layout(0)
        m.select_category("Безопасность")
        selected, left, detail = settings_layout(2)
        scene("SETTINGS",selected,settingsCategories=cats,initialCategory=cats[0],initialDetailBounds=detail_before,
              selectedCategory=cats[2],leftCategoryCenters=left,selectedDetailBounds=detail)
        # Return from the harmless selected category; never open a secure or destructive action.
        m.select_category("Приложение")
        settings_layout(0)

    def primary_links():
        # Existing links probe has already created and saved its own real test link.
        # Reuse the result; don't add or edit a second one or supply any synthetic row.
        m.launch()
        v=enter("LINKS","Поиск ссылок")
        v,_=m.wait("Действия",attempts=8)
        assert m.matches(v,"@nexus_links_add")
        saved=[]
        for menu in m.matches(v,"Действия"):
            n=menu
            while n is not None:
                urls=[t for x in n.iter("node") for t in m.words(x) if re.match(r"https?://",t)]
                if n.get("clickable")=="true" and urls:
                    saved.extend(urls); break
                n=m.parent(v,n)
        assert saved, "No actual saved link card after existing links probe"
        scene("LINKS",v,savedCardCount=len(saved))
        # Do not activate any link, browser, overflow, or export here.

    if phase=="main":
        for f in (primary_storage,primary_transfer,primary_settings):m.check(f)
    elif phase=="links":m.check(primary_links)
    else:raise SystemExit("Expected main or links phase")

    rc=m.finish_manifest(diagnostic_only=True)
    manifest=json.loads((out/"manifest.json").read_text())
    manifest["harnessSha"]=os.environ["NEXUS_DIAGNOSTIC_HARNESS_SHA"]
    manifest["primaryProof"]=proof
    (out/"manifest.json").write_text(json.dumps(manifest,ensure_ascii=False,indent=2)+"\n")
    return rc

if __name__=="__main__":
    if len(sys.argv)!=3:raise SystemExit("usage: primary_tv.py OUT (main|links)")
    sys.exit(main(Path(sys.argv[1]),sys.argv[2]))
