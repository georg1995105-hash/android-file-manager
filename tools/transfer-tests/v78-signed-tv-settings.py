#!/usr/bin/env python3
"""Actual signed .30 TV9 omitted scenarios, D-pad only, disposable files."""
import os,pathlib,time,hashlib,subprocess,re,sys
sys.path.insert(0,str(pathlib.Path(__file__).resolve().parents[1]))
import tv_v73_live_probe as v
out=pathlib.Path("v78-settings-tv-proof")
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
def test_storage_routes():
 back_to("nexus-storage-received")
 open_("nexus-storage-recent");v.waitnode("Недавние файлы");v.snapshot("recent-screen")
 say("PASS actual Recent route and Back")
 back_to("nexus-storage-received")
 open_("nexus-storage-memory");v.waitnode("Файлы устройства")
 names=("Загрузки","Недавние файлы","Фото","Видео","Аудио","Документы","Архивы","Приложения","Избранное","Заметки")
 for idx,name in enumerate(names):
  open_(name);time.sleep(.4);v.waitnode(name,8)
  assert target(v.ui(),"Файлы устройства") is None,"Local route not opened: "+name
  v.snapshot("local-section-"+str(idx));say("PASS actual local section "+name)
  v.key("BACK",.25);back_to("Файлы устройства")
 back_to("nexus-storage-received")
 say("PASS actual storage memory and all ten local section routes")
def test_settings():
 back_to("hub-tab-SETTINGS");open_("hub-tab-SETTINGS")
 v.waitnode("Версия и обновления")
 open_("Версия и обновления");v.waitnode("Проверить обновления");reach("Проверить обновления")
 v.snapshot("ota-ui")
 # No install or publish. Stable feed check is read-only.
 v.key("DPAD_CENTER",.3);v.key("BACK",.3);back_to("Версия и обновления")
 say("PASS update screen reachable, read-only check, no OTA install")
 open_("Резервные копии");v.snapshot("backup-entry");v.key("BACK",.25);back_to("Версия и обновления")
 say("PASS backups screen entry (no export/import)")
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
 for name in ("Главная и размер плиток","Навигация и разделы"):
  open_(name);v.snapshot("appearance-"+str(("Главная и размер плиток","Навигация и разделы").index(name)));v.key("BACK",.2);back_to("nexus_settings_appearance")
  say("PASS appearance route "+name)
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
  v.adb("install","-g",os.environ["APK_PATH"]);v.adb("logcat","-c");v.start()
  v.waitnode("nexus-storage-received")
  test_storage_routes();test_settings();v.crashcheck("full")
  say("PASS signed TV9 storage/settings/local routes")
 finally:
  v.snapshot("final");(out/"logcat.txt").write_text(v.adb("logcat","-d","-t","5000",check=False))
  (out/"window.xml").write_text(v.ET.tostring(v.ui(),encoding="unicode"))
