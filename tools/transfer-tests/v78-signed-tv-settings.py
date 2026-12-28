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
failures=[]
def capture(name):
 root=v.ui()
 (out/(name+".xml")).write_text(v.ET.tostring(root,encoding="unicode"))
 v.snapshot(name)
 return root
def destination(title,absent=None):
 end=time.monotonic()+15
 while time.monotonic()<end:
  root=v.ui()
  if target(root,title) is not None and (absent is None or target(root,absent) is None):
   return root
  v.crashcheck("destination")
  time.sleep(.25)
 raise AssertionError("Destination not established: "+title)
def storage():
 back_to("hub-tab-STORAGE")
 open_("hub-tab-STORAGE")
 v.waitnode("nexus-storage-memory")
def local_home():
 if target(v.ui(),"home-content-list") is None:
  storage();open_("nexus-storage-memory")
 destination("Мои файлы","nexus-storage-memory")
 v.waitnode("home-content-list")
def settings(category):
 back_to("hub-tab-SETTINGS")
 open_("hub-tab-SETTINGS")
 v.waitnode("nexus_settings_app")
 open_("nexus_settings_"+category)
def restore_root():
 v.adb("shell","am","force-stop",v.PKG);v.start()
 v.waitnode("hub-tab-STORAGE")
def stage(name,fn):
 try:
  fn();v.crashcheck(name);say("PASS "+name)
 except Exception as e:
  failures.append((name,str(e)))
  say("FAIL "+name+": "+str(e))
  try:capture("failure-"+name)
  except Exception as diagnostic:say("diagnostic "+str(diagnostic))
  restore_root()
def local_file():
 local_home()
 open_("local-shortcut-FILES")
 destination("Память","home-content-list")
 # Use a real disposable file in Downloads. No user file or system settings touched.
 open_("Download")
 destination("Download","home-content-list")
 v.waitnode("pfm-v78-settings-tv.txt")
 capture("local-storage-file")
 v.key("BACK",.25);destination("Память")
 v.key("BACK",.25);local_home()
def local_section(tag,title):
 local_home()
 open_("local-tile-"+tag);destination(title,"home-content-list")
 if tag=="DOWNLOADS":v.waitnode("pfm-v78-settings-tv.txt")
 capture("local-section-"+tag)
 v.key("BACK",.25)
 destination("Мои файлы")
 v.waitnode("home-content-list")
def update_screen():
 settings("app");open_("Версия и обновления")
 destination("Обновления","nexus_settings_app")
 end=time.monotonic()+30
 while time.monotonic()<end:
  root=v.ui();btn=target(root,"Проверить обновления")
  if btn is not None and btn.get("enabled")=="true":break
  time.sleep(.5)
 else:raise AssertionError("Read-only update check never enabled")
 reach("Проверить обновления");v.key("DPAD_CENTER",.3)
 end=time.monotonic()+30
 while time.monotonic()<end:
  root=v.ui();btn=target(root,"Проверить обновления")
  if btn is not None and btn.get("enabled")=="true":break
  time.sleep(.5)
 else:raise AssertionError("Read-only update check did not finish")
 capture("ota-ui")
 say("OTA UI result labels: "+str([v.label(n) for n in root.iter("node") if v.label(n)])[:2000])
 v.key("BACK",.25);v.waitnode("nexus_settings_app")
def setting_route(category,name,title,artifact):
 settings(category);open_(name);destination(title,"nexus_settings_app")
 capture(artifact);v.key("BACK",.25);v.waitnode("nexus_settings_"+category)
def themes():
 settings("appearance");v.waitnode("Цветовая тема")
 for label in ("Nexus Fluid","Obsidian · графит","Deep Ocean · тёмный петроль"):
  open_("Цветовая тема");open_(label)
  v.waitnode("nexus_settings_appearance",12);v.waitnode(label,12)
  assert target(v.ui(),"Закрыть") is None,"Theme chooser remained visible"
  capture("theme-"+str(("Nexus Fluid","Obsidian · графит","Deep Ocean · тёмный петроль").index(label)))
  say("PASS actual selected theme "+label)
 open_("hub-tab-TRANSFER");v.waitnode("transfer.mode.send");v.waitnode("transfer.mode.receive")
 capture("transfer-after-theme")
 restore_root()
 settings("appearance");v.waitnode("Deep Ocean · тёмный петроль",12)
 capture("theme-persisted")
def links():
 settings("appearance")
 originally_visible=target(v.ui(),"hub-tab-LINKS") is not None
 if not originally_visible:
  open_("tv_links_visibility");v.waitnode("hub-tab-LINKS",12)
 open_("hub-tab-LINKS");destination("Ссылки","nexus_settings_app");capture("links-entry")
 if not originally_visible:
  settings("appearance");open_("tv_links_visibility")
  assert target(v.ui(),"hub-tab-LINKS") is None,"Links navigation not restored"
def cloud():
 storage();open_("nexus-storage-cloud");destination("Личное облако","nexus-storage-memory")
 v.waitnode("Google Диск");capture("cloud-no-auth")
 # Entry only; never submit credentials or authorize external accounts.
 v.key("BACK",.25);v.waitnode("nexus-storage-memory")
if __name__=="__main__":
 try:
  assert v.adb("shell","getprop","ro.build.version.sdk").strip()=="28"
  v.adb("install","-g",os.environ["APK_PATH"])
  v.adb("shell","mkdir","-p","/sdcard/Download")
  v.adb("shell","sh","-c","'printf qa-settings-disposable > /sdcard/Download/pfm-v78-settings-tv.txt'")
  v.adb("logcat","-c");v.start()
  v.waitnode("nexus-storage-received")
  stage("storage-local-physical-file-and-back",local_file)
  for tag,title in (("DOWNLOADS","Загрузки"),("RECENT","Недавние файлы"),("PHOTOS","Фото"),("VIDEOS","Видео"),("AUDIO","Аудио"),("DOCUMENTS","Документы"),("ARCHIVES","Архивы"),("APPS","Приложения"),("FAVORITES","Избранное"),("NOTES","Заметки")):
   stage("local-"+tag,lambda tag=tag,title=title:local_section(tag,title))
  stage("ota-read-only-ui",update_screen)
  for category,name,title,artifact in (
   ("app","Резервные копии","Резервные копии","backup-entry"),
   ("storage","История передач","История передач","history-entry"),
   ("storage","Анализ памяти","Анализ памяти","analyzer-entry"),
   ("storage","Корзина","Корзина","bin-entry"),
   ("security","Личный сейф","Личный сейф","vault-entry"),
   ("appearance","Главная и размер плиток","Иконки разделов","tiles-entry"),
   ("appearance","Навигация и разделы","Настроить панель","tabs-entry")):
   stage(artifact,lambda c=category,n=name,t=title,a=artifact:setting_route(c,n,t,a))
  stage("theme-apply-and-persist",themes)
  stage("links-entry-and-back",links)
  stage("cloud-entry-no-external-auth",cloud)
  v.crashcheck("full")
  assert not failures,failures
  say("PASS signed TV9 storage/settings/local routes")
 finally:
  v.snapshot("final");(out/"logcat.txt").write_text(v.adb("logcat","-d","-t","5000",check=False))
  (out/"window.xml").write_text(v.ET.tostring(v.ui(),encoding="unicode"))
