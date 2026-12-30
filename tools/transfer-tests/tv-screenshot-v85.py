import hashlib, json, os, re, struct, subprocess as s, time, xml.etree.ElementTree as ET
from pathlib import Path
out=Path('tv-proof');out.mkdir(exist_ok=True)
P='io.personal.filemanager'
def adb(*a, txt=True, chk=True):return s.run(['adb',*a],stdout=s.PIPE,stderr=s.PIPE,check=chk,text=txt,timeout=30).stdout
assert 'android.software.leanback' in adb('shell','pm','list','features')
adb('shell','input','keyevent','224');adb('shell','wm','dismiss-keyguard',chk=False)
adb('install','-r',str(Path(os.environ['RUNNER_TEMP'])/'candidate.apk'));print(adb('shell','appops','set','--uid',P,'MANAGE_EXTERNAL_STORAGE','allow'))
print(adb('shell','am','start','-W','-n',P+'/.MainActivity'));time.sleep(2)
def tree():
 adb('shell','uiautomator','dump','/sdcard/transfer-tv-current.xml',chk=False)
 raw=adb('shell','cat','/sdcard/transfer-tv-current.xml',chk=False)
 try:return ET.fromstring(raw),raw
 except ET.ParseError:return ET.Element('empty'),''
def tap(n):
 q=list(map(int,re.findall(r'\d+',n.get('bounds',''))))
 if len(q)==4 and q[2]>q[0] and q[3]>q[1]:
  adb('shell','input','tap',str((q[0]+q[2])//2),str((q[1]+q[3])//2));time.sleep(0.7);return True
 return False
def label(n):return (n.get('text','')+' '+n.get('content-desc','')).strip()
for step in range(34):
 n,raw=tree(); ns=list(n.iter('node'))
 own=[v for v in ns if v.get('package')==P]; labels=[label(v) for v in own if label(v)]; tags=[v.get('resource-id','') for v in own]
 qr=[v for v in own if 'QR подключения' in label(v)]
 devices=any('Устройства рядом' in x or x=='Устройства' for x in labels)
 isTv='transfer.tv.header' in tags or any('transfer.tv' in t for t in tags) or (devices and bool(qr))
 print('capture-state',step,'ownerNodes',len(own),'qr',len(qr),'devices',devices,'tv',isTv,'labels',str(labels)[:400],flush=True)
 if qr and devices and isTv:
  time.sleep(0.6)
  # 'dumpsys window windows' on TV 30 omits DisplayContent.mCurrentFocus.
  # Observe the actual Activity record AND QR app hierarchy instead of that truncated dump.
  window=adb('shell','dumpsys','window',chk=False)
  acts=adb('shell','dumpsys','activity','activities',chk=False)
  lines=[line.strip() for line in (window+'\n'+acts).splitlines() if any(k in line for k in ('mCurrentFocus=','mFocusedApp=','mResumedActivity','topResumedActivity','ResumedActivity:'))]
  owned=[line for line in lines if P+'/' in line]
  print('FOREGROUND',owned[:8],flush=True)
  assert owned,'No resumed activity record for target package on TV: '+str(lines)[:1000]
  b=adb('exec-out','screencap','-p',txt=False);assert b.startswith(b'\x89PNG\r\n\x1a\n') and struct.unpack('>II',b[16:24])==(1920,1080)
  nextroot,raw2=tree()
  assert any(z.get('package')==P and 'QR подключения' in label(z) for z in nextroot.iter('node'))
  print('CONFIRMED',hashlib.sha256(b).hexdigest(),len(b),labels,'QR_BOUNDS',qr[0].get('bounds'))
  (out/'Peredacha-0.13.37-TV.png').write_bytes(b)
  (out/'verified.txt').write_text('0.13.37/85 TV 1920x1080\n'+str(labels)+'\nPNG SHA256 '+hashlib.sha256(b).hexdigest()+'\nQR '+qr[0].get('bounds'))
  break
 done=False
 for v in ns:
  if label(v) in ['Позже','Не сейчас','Пропустить','Продолжить','Разрешить','Allow','While using the app'] or ('permission_allow' in v.get('resource-id','') and 'permissioncontroller' in v.get('package','')):
   if tap(v):done=True;break
 if done:continue
 if not devices:
  targets=[v for v in own if v.get('resource-id','').endswith('hub-tab-TRANSFER') or label(v)=='Передача']
  if targets and tap(targets[0]):continue
 if devices and not qr:
  for v in own:
   if label(v) in ['Включить передачу','Включить приём','Начать приём']:
    if tap(v):break
 time.sleep(1)
else:raise RuntimeError('No verified foreground Transfer TV screen with QR and devices; not returning a launcher')
