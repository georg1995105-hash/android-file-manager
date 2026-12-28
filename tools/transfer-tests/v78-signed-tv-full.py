#!/usr/bin/env python3
"""Actual signed .30 TV9 omitted scenarios, D-pad only, disposable files."""
import os,pathlib,time,hashlib,subprocess,re,sys
sys.path.insert(0,str(pathlib.Path(__file__).resolve().parents[1]))
import tv_v73_live_probe as v
out=pathlib.Path("v78-full-tv-proof")
out.mkdir(exist_ok=True)
v.out=out
proof=out/"checks.txt"
def say(s):
 print(s,flush=True)
 with proof.open("a") as f:f.write(s+"\n")
def focused(root):
 return next((n for n in root.iter("node") if n.get("focused")=="true"),None)
def target(root,name):
 parents={c:p for p in root.iter() for c in p}
 for n in root.iter("node"):
  if v.matches(n,name):
   while n.get("focusable")!="true" and n.get("clickable")!="true" and n in parents:n=parents[n]
   return n
 return None
def reach(name, attempts=26):
 seen=set(); old=None; missing=0
 for _ in range(attempts):
  root=v.ui(); dst=target(root,name); src=focused(root)
  if dst is not None and v.selected(root,dst):
   say("FOCUS "+name);return
  if src is None: v.key("DPAD_DOWN");continue
  here=(v.label(src),v.bounds(src))
  if dst is None:
   # Lazy offscreen rows reveal themselves through actual scrolling.
   choices=["DPAD_DOWN","DPAD_RIGHT","DPAD_UP","DPAD_LEFT"];missing+=1
  else:
   x,y=v.center(dst);a,b=v.center(src);dx=x-a;dy=y-b
   horizontal="DPAD_RIGHT" if dx>0 else "DPAD_LEFT"
   vertical="DPAD_DOWN" if dy>0 else "DPAD_UP"
   choices=[horizontal,vertical] if abs(dx)>=abs(dy) else [vertical,horizontal]
   choices+=["DPAD_DOWN","DPAD_RIGHT","DPAD_UP","DPAD_LEFT"]
  way=next((k for k in choices if (here,k) not in seen),None)
  if way is None: break
  seen.add((here,way));say("NAV "+name+" from "+str(here)+" "+way);v.key(way,.1)
 v.snapshot("focus-failure");(out/"focus-failure.xml").write_text(v.ET.tostring(root,encoding="unicode"))
 raise AssertionError("Physical D-pad cannot reach "+name+", current "+str(here))
def open_(name):
 reach(name);v.key("DPAD_CENTER",.2);return "remote"
v.focus_and_open=open_ # strict replacement, never the older diagnostic tap fallback
def back_to(name):
 for _ in range(6):
  if target(v.ui(),name) is not None:return
  v.key("BACK",.25)
 raise AssertionError("Back route failed "+name)
def mode(choice):
 root=v.ui()
 want="Вид: "+choice.lower()
 if target(root,want) is not None:return
 for old in ("Вид: список","Вид: сетка"):
  if target(root,old) is not None:
   open_(old);break
 else:raise AssertionError("No current file-view control")
 open_(choice)
 v.waitnode(want)
def long_ok(name):
 reach(name);v.adb("shell","input","keyevent","--longpress","KEYCODE_DPAD_CENTER")
 v.waitnode("Выбрано: 1",5)
 say("HELD selected "+name)
def assert_file(path,present):
 response=v.adb("shell","sh","-c","'if [ -f "+chr(34)+path+chr(34)+" ]; then echo EXISTS; else echo MISSING; fi'").strip()
 assert response==("EXISTS" if present else "MISSING"),(path,response,present)
def test_selection():
 back_to("nexus-storage-received")
 fixture="/sdcard/Download/Передача/qa78-full-selection"
 v.adb("shell","mkdir","-p",fixture)
 for n in ["A-delete.txt","B-delete.txt","C-keep.txt","D-grid.txt","E-grid.txt","F-grid.txt","G-grid.txt","H-grid.txt","I-grid.txt","J-grid.txt"]:
  v.adb("shell","sh","-c","'printf fixture > "+chr(34)+fixture+"/"+n+chr(34)+"'")
 open_("nexus-storage-received");open_("qa78-full-selection")
 mode("Список")
 long_ok("local-file-row-A-delete.txt")
 reach("Отменить выбор");v.key("DPAD_CENTER");v.waitnode("A-delete.txt")
 assert target(v.ui(),"Выбрано: 1") is None
 long_ok("local-file-row-A-delete.txt")
 open_("local-file-row-B-delete.txt")
 v.waitnode("Выбрано: 2",5)
 open_("Удалить")
 v.waitnode("Отмена",5)
 open_("Отмена")
 assert_file(fixture+"/A-delete.txt",True);assert_file(fixture+"/B-delete.txt",True)
 v.waitnode("Выбрано: 2",5)
 open_("Удалить");open_("Удалить навсегда")
 deadline=time.monotonic()+10
 while time.monotonic()<deadline:
  if target(v.ui(),"A-delete.txt") is None:break
  time.sleep(.25)
 assert_file(fixture+"/A-delete.txt",False);assert_file(fixture+"/B-delete.txt",False)
 assert_file(fixture+"/C-keep.txt",True)
 say("PASS list actual held OK, multiselect, X, cancel delete and exact disposable deletion, keep retained")
 mode("Сетка")
 for name in ("C-keep.txt","F-grid.txt","J-grid.txt"):
  long_ok(name);reach("Отменить выбор");v.key("DPAD_CENTER");v.waitnode(name,5)
  assert_file(fixture+"/"+name,True)
 long_ok("F-grid.txt");open_("Удалить");open_("Отмена");v.waitnode("Выбрано: 1")
 v.key("BACK");assert_file(fixture+"/F-grid.txt",True)
 say("PASS grid actual held selection from different columns, toolbar X/delete/cancel/Back and originals retained")
 v.snapshot("selection-grid")
 back_to("nexus-storage-received")
 open_("nexus-storage-recent")
 v.waitnode("Недавние файлы");v.snapshot("recent-screen")
 say("PASS actual Recent route and Back")
 back_to("nexus-storage-received")
 open_("nexus-storage-memory");v.waitnode("Файлы устройства")
 open_("Загрузки");v.snapshot("downloads")
 back_to("nexus-storage-received")
 say("PASS actual storage memory and downloads route")
def test_settings():
 back_to("hub-tab-SETTINGS");open_("hub-tab-SETTINGS")
 v.waitnode("Версия и обновления")
 open_("Версия и обновления");v.waitnode("Проверить обновления");reach("Проверить обновления")
 v.snapshot("ota-ui")
 # No install or publish. Stable feed check is read-only.
 v.key("DPAD_CENTER",.3);v.key("BACK",.3);back_to("Версия и обновления")
 say("PASS update screen reachable, read-only check, no OTA install")
 open_("nexus_settings_storage")
 for name in ("История передач","Анализ памяти","Корзина"):
  open_(name);v.snapshot("settings-"+str(["История передач","Анализ памяти","Корзина"].index(name)))
  v.key("BACK",.2);back_to("nexus_settings_storage")
 say("PASS settings storage, history, analyzer, bin and Back")
 open_("nexus_settings_security");open_("Личный сейф");v.snapshot("vault-setup-no-login")
 v.key("BACK",.2);back_to("nexus_settings_security")
 say("PASS vault entry (no credentials or setup)")
 open_("nexus_settings_appearance");v.waitnode("Цветовая тема")
 for label in ("Nexus Fluid","Obsidian · графит","Deep Ocean · тёмный петроль"):
  open_("Цветовая тема");open_(label);v.waitnode("nexus_settings_appearance",8);v.waitnode(label,8);v.snapshot("theme-"+str(("Nexus Fluid","Obsidian · графит","Deep Ocean · тёмный петроль").index(label)))
  say("PASS applied theme "+label)
 open_("hub-tab-TRANSFER");v.waitnode("transfer.mode.send");v.waitnode("transfer.mode.receive")
 v.snapshot("transfer-after-theme")
 v.adb("shell","am","force-stop",v.PKG);v.start()
 back_to("hub-tab-SETTINGS");open_("hub-tab-SETTINGS");open_("nexus_settings_appearance")
 v.waitnode("Deep Ocean · тёмный петроль",8)
 say("PASS selected theme survives process restart and transfer buttons remain accessible")
 root=v.ui()
 if target(root,"hub-tab-LINKS") is not None:
  open_("hub-tab-LINKS");v.snapshot("links")
  say("PASS Links tab")
 else:
  open_("tv_links_visibility");v.waitnode("hub-tab-LINKS",8);open_("hub-tab-LINKS");v.snapshot("links-enabled");say("PASS optional TV Links route and toggle")
  open_("hub-tab-SETTINGS");open_("nexus_settings_appearance");open_("tv_links_visibility")
  assert target(v.ui(),"hub-tab-LINKS") is None
 open_("hub-tab-STORAGE");v.waitnode("nexus-storage-received")
 if target(v.ui(),"nexus-storage-cloud") is not None:
  open_("nexus-storage-cloud");v.snapshot("drive-no-auth");v.key("BACK")
 say("PASS cloud screen route checked without external Google login")
if __name__=="__main__":
 try:
  assert v.adb("shell","getprop","ro.build.version.sdk").strip()=="28"
  # Existing v73 actual video, auto-hide, lifecycle and Back scenario, now strict D-pad only.
  v.main()
  say("PASS actual photo/video overlays, controls and HOME/resume/back")
  test_selection();test_settings();v.crashcheck("full")
  say("PASS signed TV9 operational sections")
 finally:
  v.snapshot("final");(out/"logcat.txt").write_text(v.adb("logcat","-d","-t","5000",check=False))
  (out/"window.xml").write_text(v.ET.tostring(v.ui(),encoding="unicode"))
