#!/usr/bin/env python3
"""Visual-only TV9 smoke: four actual inactive tab activations. No product test fixtures."""
import hashlib
import json
import os
from pathlib import Path
import subprocess as sp
import sys
import time
import xml.etree.ElementTree as ET
from extra_probe import load_visual, prop

TAB_ORDER=("STORAGE","TRANSFER","LINKS","SETTINGS")
APP_PACKAGE="io.personal.filemanager"
SCREEN_NAMES={"STORAGE":"01-storage","TRANSFER":"02-transfer",
              "SETTINGS":"03-settings","LINKS":"04-links"}
LANDMARKS={"STORAGE":("Внутренняя память",),
           "TRANSFER":("Приём файлов",),
           "SETTINGS":("Версия и обновления","Анализ памяти","Личный сейф","Главная и размер плиток"),
           "LINKS":("Ссылок пока нет","Поиск ссылок")}

def tab_state(m, root):
    assert any(n.get("package")==APP_PACKAGE for n in root.iter("node")), "Wrong foreground app"
    controls={}
    for tag in TAB_ORDER:
        ns=m.matches(root,"@hub-tab-"+tag)
        assert len(ns)==1, ("missing or duplicate actual top tab",tag,len(ns))
        n=ns[0]
        assert n.get("focusable")=="true" and n.get("enabled")=="true", ("tab not enabled/focusable",tag)
        controls[tag]=n
    active=[k for k,n in controls.items() if n.get("selected")=="true"]
    assert len(active)==1, ("expected exactly one selected tab",active)
    # Compose exposes the tab's OnClick accessibility action only on an
    # unselected Role.Tab. Its selected tab remains focusable but is not
    # clickable in the API28 accessibility tree. Validate the actual action
    # of each INACTIVE tab, not a fictional click action on the selected one.
    for tag,n in controls.items():
        if tag!=active[0]:
            target=m.target_for(root,n)
            assert target.get("clickable")=="true" and target.get("focusable")=="true" and target.get("enabled")=="true"
            assert m.bounds(target)==m.bounds(n), ("unexpected nonlocal action target",tag)
    return controls,active[0]

def main(out):
    serial=sp.check_output(["adb","get-serialno"],timeout=5).decode().strip()
    assert serial.startswith("emulator-") and prop("getprop","ro.build.version.sdk")=="28"
    assert "1" in (prop("getprop","ro.kernel.qemu"),prop("getprop","ro.boot.qemu"))
    assert "feature:android.software.leanback" in sp.check_output(
        ["adb","shell","pm","list","features"],timeout=8).decode().splitlines()
    out.mkdir(parents=True,exist_ok=True)
    m=load_visual(out); proof={}
    m.launch()
    _,initial=tab_state(m,m.ui())
    order=["TRANSFER","STORAGE","SETTINGS","LINKS"]
    # On a newly installed AVD the initial tab is normally STORAGE. Arrange
    # the sequence so every tested action starts inactive (incl. STORAGE).
    if order[0]==initial:order=order[1:]+order[:1]

    def visit(tag):
        tab="@hub-tab-"+tag
        _,active=tab_state(m,m.ui())
        assert active!=tag, ("must prove transition from another tab",tag)
        m.remote(tab)                   # actual platform D-pad graph traversal
        before=m.ui();controls,previous=tab_state(m,before)
        target=m.target_for(before,controls[tag]);focused=m.focus(before)
        assert previous!=tag and target.get("clickable")=="true"
        assert focused is not None and m.hit(focused,target) and m.bounds(focused)==m.bounds(target), (
            "D-pad focus not actually on expected inactive tab",tag)
        base=SCREEN_NAMES[tag]
        focus_xml=out/(base+"-focused.xml")
        ET.ElementTree(before).write(focus_xml,encoding="utf-8",xml_declaration=True)
        m.key(23)                       # ordinary remote OK, never touch/injection of app state
        root=None; landmarks=[]
        for _ in range(10):
            actual=m.ui();controls_after,selected=tab_state(m,actual)
            if selected==tag:
                landmarks=[t for t in LANDMARKS[tag] if m.matches(actual,t)]
                if landmarks:root=actual;break
            time.sleep(.25)
        assert root is not None,("selected tab or distinctive content not visible following real OK",tag)
        m.snap(base,observed=root)
        png=m.images[-1]
        assert (png["width"],png["height"])==(1920,1080),"not a real full TV frame"
        proof[tag]={"previousTab":previous,"inactiveClickable":True,
            "actualFocusBounds":m.bounds(focused),"targetBounds":m.bounds(target),
            "focusHierarchy":focus_xml.name,"focusHierarchySha256":hashlib.sha256(focus_xml.read_bytes()).hexdigest(),
            "selectedTabAfterOK":selected,"visibleLandmarks":landmarks,
            "tabBounds":{k:m.bounds(n) for k,n in controls_after.items()},
            "pngSha256":png["sha256"]}

    for tag in order:
        def check_one(t=tag):visit(t)
        check_one.__name__="visual_"+tag.lower()
        m.check(check_one)
    rc=m.finish_manifest(diagnostic_only=True)
    data=json.loads((out/"manifest.json").read_text())
    data.update(visualSmokeOnly=True,harnessSha=os.environ["NEXUS_DIAGNOSTIC_HARNESS_SHA"],
                buildRun=os.environ["NEXUS_BUILD_RUN"],artifactId=os.environ["NEXUS_ARTIFACT_ID"],
                initialTab=initial,order=order,focusProof=proof)
    (out/"manifest.json").write_text(json.dumps(data,ensure_ascii=False,indent=2)+"\n")
    return rc or int(set(proof)!=set(TAB_ORDER))

if __name__=="__main__":
    if len(sys.argv)!=2:raise SystemExit("usage: visual_smoke.py OUT")
    sys.exit(main(Path(sys.argv[1])))
