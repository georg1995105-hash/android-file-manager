#!/usr/bin/env python3
"""Only two actual installed APKs, one in-place upgrade, one stored setting + link."""
import json, os, pathlib, re, runpy, sys, time
phase, root=sys.argv[1:]
out=pathlib.Path(root);meta=json.loads((out/"identity.json").read_text())
fixture=out/phase;fixture.mkdir(exist_ok=True)
identity=meta["old" if phase=="before" else "new"]
os.environ["NEXUS_SOURCE_SHA"]=identity["source"];os.environ["NEXUS_APK_SHA"]=identity["sha256"]
script=pathlib.Path("tools/nexus-qa/visual.py")
sys.argv=[str(script),"phone",str(fixture)]
v=runpy.run_path(str(script),run_name="transfer_v71_upgrade_fixture")
def call(name,*args):return v[name](*args)
def field(path,regex):
 m=re.search(regex,path.read_text(errors="replace"));assert m,(str(path),regex)
 return m.group(1).strip()
def pkg(side):
 return {"version":int(field(out/(side+"-package.txt"),r"versionCode=(\d+)")),
         "installed":field(out/(side+"-package.txt"),r"firstInstallTime=([^\r\n]+)"),
         "uid":field(out/(side+"-uid.txt"),r"uid:(\d+)")}
if phase=="before":
 assert pkg("old")["version"]==70
 call("launch");call("nav","Ссылки")
 call("create_link","https://example.invalid/transfer-v71","V71UpgradeFixture")
 call("launch");call("nav","Настройки");call("select_category","Хранилище")
 sw,prev=call("trash_switch");assert prev in ("true","false")
 call("shell","input","tap",*call("center",sw));time.sleep(.4)
 _,new=call("trash_switch");assert new!=prev and new in ("true","false")
 (out/"expected-setting.txt").write_text(new)
 call("snap","v70-seeded-setting")
 call("launch");call("nav","Ссылки");call("wait","V71UpgradeFixture");call("snap","v70-link-before")
else:
 assert phase=="after"
 old=pkg("old");new=pkg("new")
 assert new["version"]==71 and old["installed"]==new["installed"] and old["uid"]==new["uid"],(old,new)
 call("launch");call("nav","Ссылки");call("wait","V71UpgradeFixture");call("snap","v71-link-preserved")
 call("launch");call("nav","Настройки");call("select_category","Хранилище")
 _,actual=call("trash_switch");assert actual==(out/"expected-setting.txt").read_text()
 call("snap","v71-setting-preserved")
 call("launch");call("nav","Передача");call("wait","Отправить")
 call("activate","Отправить");call("wait","Галерея")
 body=call("ui")
 assert call("matches",body,"Галерея") and call("matches",body,"Файловый менеджер")
 call("snap","v71-source-choice")
 call("activate","Отмена")
 call("activate","@transfer.add.device")
 call("wait","QR получателя")
 # A rendered camera preview on the same portrait activity, not external landscape.
 call("wait","@transfer.qr.camera")
 call("snap","v71-compact-qr")
 call("activate","@transfer.qr.close")
 (out/"upgrade.json").write_text(json.dumps({"old":old,"new":new,"persisted_setting":actual,"persisted_link":"V71UpgradeFixture","identity":meta,"device":"Android 35 AVD"},indent=2))
