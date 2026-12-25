#!/usr/bin/env python3
"""Only TV9 Links visibility preference and real remote navigation on signed APK."""
import hashlib
import json
import os
from pathlib import Path
import subprocess as sp
import sys
import time
import xml.etree.ElementTree as ET
from extra_probe import load_visual, prop

THREE=("STORAGE","TRANSFER","SETTINGS")
FOUR=("STORAGE","TRANSFER","LINKS","SETTINGS")
TOGGLE_LABEL="Показывать ссылки на Android TV"
TOGGLE_TAG="@tv_links_visibility"
CATEGORY_TAG="@nexus_settings_appearance"
APP_PACKAGE="io.personal.filemanager"

def tabs(m, root, expected):
    assert any(n.get("package")==APP_PACKAGE for n in root.iter("node")), "Wrong foreground app"
    controls={}
    for tag in FOUR:
        ns=m.matches(root,"@hub-tab-"+tag)
        assert len(ns)==int(tag in expected),("wrong visible root tab",tag,len(ns),expected)
        if ns:
            n=ns[0]; assert n.get("focusable")=="true" and n.get("enabled")=="true",(tag,"not focusable/enabled")
            controls[tag]=n
    active=[k for k,n in controls.items() if n.get("selected")=="true"]
    assert len(active)==1,("wrong active tab",active)
    for tag,n in controls.items():
        # Selected Role.Tab is intentionally not clickable in the Android
        # accessibility tree. Require actual Click on every inactive tab.
        if tag!=active[0]:
            target=m.target_for(root,n)
            assert target.get("clickable")=="true" and target.get("focusable")=="true"
            assert m.bounds(target)==m.bounds(n),(tag,"unexpected target")
    boxes=[m.bounds(controls[k]) for k in expected]
    assert all(0<=l<r<=1920 and 0<=t<b<270 for l,t,r,b in boxes)
    assert max(m.center(controls[k])[1] for k in expected)-min(m.center(controls[k])[1] for k in expected)<=18
    assert all(boxes[i][2]<=boxes[i+1][0] for i in range(len(boxes)-1)),("tab overlap/order",boxes)
    return controls,active[0]

def check_toggle(m,root):
    tagged=m.matches(root,TOGGLE_TAG)
    assert len(tagged)==1,"Actual TV visibility preference is missing or duplicated"
    n=tagged[0]
    target=m.target_for(root,n)
    assert target.get("clickable")=="true" and target.get("focusable")=="true" and target.get("enabled")=="true"
    assert m.bounds(target)==m.bounds(n)
    assert any(TOGGLE_LABEL in t for e in target.iter("node") for t in m.words(e)), "Unexpected setting at the tagged action"
    checks=[e for e in target.iter("node") if e.get("checkable")=="true"]
    values={e.get("checked") for e in checks}
    assert len(values)==1 and next(iter(values)) in ("true","false"),"No real checked Switch semantics"
    return target, next(iter(values))=="true"

def main(out):
    serial=sp.check_output(["adb","get-serialno"],timeout=5).decode().strip()
    assert serial.startswith("emulator-") and prop("getprop","ro.build.version.sdk")=="28"
    assert "1" in (prop("getprop","ro.kernel.qemu"),prop("getprop","ro.boot.qemu"))
    assert "feature:android.software.leanback" in sp.check_output(
        ["adb","shell","pm","list","features"],timeout=8).decode().splitlines()
    out.mkdir(parents=True,exist_ok=True)
    m=load_visual(out)
    proof={"navActions":[],"categoryActions":[],"toggleActions":[],"frames":{}}

    def wait_state(predicate, what):
        reason="not yet visible"
        for _ in range(10):
            try:
                root=m.ui()
                value=predicate(root)
                if value:return root,value
            except AssertionError as exc:reason=str(exc)
            time.sleep(.25)
        raise AssertionError(what+": "+reason)

    def fresh_focus(opts, target_box, name):
        m.remote(opts,target_box=target_box)
        root=m.ui()
        n=m.focus(root)
        assert n is not None and m.bounds(n)==target_box,("D-pad did not focus exact control",opts)
        path=out/(name+".xml")
        ET.ElementTree(root).write(path,encoding="utf-8",xml_declaration=True)
        return root,n,{"focusHierarchy":path.name,"focusHierarchySha256":hashlib.sha256(path.read_bytes()).hexdigest(),
                       "actualFocusBounds":m.bounds(n)}

    def picture(name,root,expected):
        ct,active=tabs(m,root,expected)
        m.snap(name,observed=root)
        row=m.images[-1]
        assert (row["width"],row["height"])==(1920,1080)
        proof["frames"][name]={"tabs":list(expected),"tabBounds":{k:m.bounds(v) for k,v in ct.items()},
                               "selected":active,"pngSha256":row["sha256"]}

    def visit(tab,expected,name):
        root=m.ui();controls,previous=tabs(m,root,expected)
        assert previous!=tab,("expected inactive remote target",tab)
        target=m.target_for(root,controls[tab]);box=m.bounds(target)
        before,focus,action=fresh_focus("@hub-tab-"+tab,box,name+"-focused")
        controls0,active0=tabs(m,before,expected)
        assert active0==previous and m.hit(focus,m.target_for(before,controls0[tab]))
        assert controls0[tab].get("clickable")=="true"
        m.key(23)
        def selected(root):
            _,active=tabs(m,root,expected)
            if active!=tab:return False
            if tab=="SETTINGS": return bool(m.matches(root,("Внешний вид","Версия и обновления")))
            if tab=="LINKS": return bool(m.matches(root,("Ссылок пока нет","Поиск ссылок")))
            return False
        root,_=wait_state(selected,"actual remote activation "+tab)
        proof["navActions"].append({**action,"before":previous,"inactiveClickable":True,
                                    "target":tab,"selectedAfter":tab})
        return root

    def appearance(expected, phase):
        root=m.ui();_,active=tabs(m,root,expected);assert active=="SETTINGS"
        n=m.category_control(root,"Внешний вид")
        assert n.get("resource-id","").split("/")[-1]==CATEGORY_TAG[1:]
        if n.get("selected")=="true":
            proof["categoryActions"].append({"phase":phase,"alreadySelected":True})
        else:
            assert n.get("clickable")=="true"
            before,f,act=fresh_focus(CATEGORY_TAG,m.bounds(n),phase+"-appearance-focused")
            target=m.category_control(before,"Внешний вид")
            assert m.hit(f,target) and target.get("selected")!="true"
            m.key(23)
            proof["categoryActions"].append({**act,"phase":phase,"alreadySelected":False})
        def selected(root):
            n=m.category_control(root,"Внешний вид")
            return n.get("selected")=="true" and bool(m.matches(root,TOGGLE_TAG))
        root,_=wait_state(selected, "Appearance visible with actual TV setting")
        return root

    def toggle(before_expected,after_expected,enable,phase):
        root=m.ui()
        controls,active=tabs(m,root,before_expected);assert active=="SETTINGS"
        target,checked=check_toggle(m,root);assert checked is not enable
        before,f,act=fresh_focus(TOGGLE_TAG,m.bounds(target),phase+"-switch-focused")
        actual,checked0=check_toggle(m,before)
        assert m.hit(f,actual) and checked0==checked
        if enable:picture("02-setting-off-three-tabs",before,before_expected)
        m.key(23)
        def changed(root):
            _,selected=tabs(m,root,after_expected)
            if selected!="SETTINGS":return False
            _,state=check_toggle(m,root)
            return state is enable
        after,_=wait_state(changed, "actual toggle state and tab model did not change")
        proof["toggleActions"].append({**act,"beforeChecked":checked,"afterChecked":enable,
                                       "tabsBefore":list(before_expected),"tabsAfter":list(after_expected),
                                       "selectedAfter":"SETTINGS"})
        picture("03-setting-on-four-tabs" if enable else "05-setting-off-again-three-tabs",after,after_expected)

    def tv_links_visibility():
        m.launch()
        root=m.ui();_,initial=tabs(m,root,THREE)
        assert initial=="STORAGE" and m.matches(root,"Внутренняя память"),"fresh default storage screen missing"
        picture("01-default-three-tabs",root,THREE)
        visit("SETTINGS",THREE,"first-settings")
        appearance(THREE,"first")
        toggle(THREE,FOUR,True,"enable")
        root=visit("LINKS",FOUR,"links")
        picture("04-links-visible-after-enable",root,FOUR)
        visit("SETTINGS",FOUR,"second-settings")
        appearance(FOUR,"second")
        toggle(FOUR,THREE,False,"disable")
        assert len(proof["toggleActions"])==2 and len(proof["navActions"])==3
        assert set(proof["frames"])=={"01-default-three-tabs","02-setting-off-three-tabs","03-setting-on-four-tabs",
                                      "04-links-visible-after-enable","05-setting-off-again-three-tabs"}

    m.check(tv_links_visibility)
    rc=m.finish_manifest(diagnostic_only=True)
    data=json.loads((out/"manifest.json").read_text())
    data.update(tvLinksVisibilitySmokeOnly=True,harnessSha=os.environ["NEXUS_DIAGNOSTIC_HARNESS_SHA"],
                buildRun=os.environ["NEXUS_BUILD_RUN"],artifactId=os.environ["NEXUS_ARTIFACT_ID"],
                toggleLabel=TOGGLE_LABEL,toggleTag=TOGGLE_TAG,focusAndVisibilityProof=proof)
    (out/"manifest.json").write_text(json.dumps(data,ensure_ascii=False,indent=2)+"\n")
    return rc

if __name__=="__main__":
    if len(sys.argv)!=2:raise SystemExit("usage: tv_tabs_toggle_smoke.py OUT")
    sys.exit(main(Path(sys.argv[1])))
