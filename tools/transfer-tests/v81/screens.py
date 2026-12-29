"""Production APK views via existing visible-state/D-pad helpers. Only disposable AVDs accepted."""
import base64,contextlib,hashlib,io,json,os,re,shlex,subprocess as sp,sys,time
from pathlib import Path
from urllib.parse import urlparse
from PIL import Image,ImageOps
from pyzbar.pyzbar import decode,ZBarSymbol
ROOT=Path(__file__).resolve().parents[3]
D=Path(os.environ['RUNNER_TEMP'])/'files81'; OUT=Path('files81-evidence');OUT.mkdir(exist_ok=True)
sys.path.insert(0,str(ROOT/'tools/nexus-qa'));argv=sys.argv[:];sys.argv=['visual','phone',str(D/'private-ui')];import visual as v
sys.argv=argv
PKG='io.personal.filemanager'; PHONE='emulator-5554'; TV='emulator-5556'; TAB='emulator-5558'
seen=[]
def report(key,**values):
 seen.append(dict(check=key,**values))
 with (OUT/'checks.jsonl').open('a') as f:f.write(json.dumps(seen[-1],ensure_ascii=False)+'\n')
 print(key,flush=True)
def device(serial):
 assert serial in (PHONE,TV,TAB);os.environ['ANDROID_SERIAL']=serial
 v.tv=serial==TV;v.a.role='tv' if v.tv else 'tablet-portrait' if serial==TAB else 'phone'
 assert '1' in (v.shell('getprop','ro.kernel.qemu'),v.shell('getprop','ro.boot.qemu')),'Tests require a disposable emulator'
 return serial
def call(*args,timeout=45):return sp.check_output(['adb','-s',os.environ['ANDROID_SERIAL'],*map(str,args)],timeout=timeout)
def state():
 s=v.shell('dumpsys','package',PKG);p=v.shell('pm','list','packages','-U',PKG)
 return dict(uid=re.search(r'uid:(\d+)',p)[1],first=re.search(r'firstInstallTime=([^\r\n]+)',s)[1].strip(),vc=int(re.search(r'versionCode=(\d+)',s)[1]))
def startup():
 v.shell('am','start','-W','-n',PKG+'/.MainActivity')
 # Never accept permission, storage, notifications, or pairing dialogs here.
 # Old OTA may offer an informational update since official .32; dismiss only "later".
 for _ in range(8):
  r=v.ui()
  if v.matches(r,'@hub-tab-TRANSFER'):return
  if v.matches(r,'Позже') and any('Обновлен' in t for n in r.iter('node') for t in v.words(n)):v.activate('Позже')
  else:time.sleep(.4)
 raise AssertionError('No ordinary transfer tab; unexpected initial dialog or inaccessible UI')
def enter():
 startup();v.nav('Передача')
def install_old(s):
 device(s);assert ('package:'+PKG) not in v.shell('pm','list','packages',PKG).splitlines(),'AVD is not pristine'
 assert 'Success' in call('install',str(D/'baseline.apk'),timeout=120).decode()
 assert 'Success' in call('install',str(D/'fixture.apk'),timeout=100).decode()
 q=state();assert q['vc']==80;(D/(s+'-state.json')).write_text(json.dumps(q))
 enter();r=v.ui();report('baseline-ui',device=s,**q,inlineQr=bool(v.matches(r,'QR подключения')),scan=bool(v.matches(r,'Сканировать QR')),recent=bool(v.matches(r,'Недавние файлы')))
def upgrade(s):
 device(s);old=json.loads((D/(s+'-state.json')).read_text())
 assert 'Success' in call('install','-r',str(D/'candidate.apk'),timeout=120).decode()
 q=state();assert q['vc']==81 and q['uid']==old['uid'] and q['first']==old['first']
 report('preserved-install',device=s,**q)
def seek(labels,n=5):
 for k in range(n+1):
  r=v.ui();m=v.matches(r,labels)
  if m:return r,m[0]
  if k==n:break
  if v.tv:v.key(20)
  else:
   box=next((v.bounds(x) for x in r.iter('node') if x.get('scrollable')=='true' and v.visible(x)),None)
   if not box:continue
   x,y,b,h=box;c=(x+b)//2;v.shell('input','swipe',c,int(y+.8*(h-y)),c,int(y+.35*(h-y)),260)
 raise AssertionError('Expected visible item: '+str(labels))
def home(s):
 device(s);enter()
 r=v.ui()
 if s==TV:
  assert sum(1 for n in r.iter('node') if 'Передача' in v.words(n))<=1,'Duplicate Transfer heading'
  r,n=v.wait('QR подключения',attempts=8);x,y,x2,y2=v.bounds(n);width=max(v.bounds(k)[2] for k in r.iter('node'))
  assert (x+x2)/2>width*.5 and x2-x>=130 and y2-y>=130,'TV QR not usable/on right'
 else:
  r,n=v.wait('Сканировать QR',attempts=8);assert not v.matches(r,'QR подключения'),'Mobile home shows its own QR'
 labels=['Сохранённые устройства','Устройства рядом','Недавние файлы']
 # Start at top for each section (the sections can be vertically separated on a phone).
 for label in labels:
  v.nav('Хранилище');v.nav('Передача');seek(label,10)
 report('main-layout',device=s,headings=labels,embeddedQr=s==TV,formFactor='TV' if s==TV else 'tablet AVD' if s==TAB else 'phone')
def fixture_start(names):
 assert all(re.fullmatch(r'fa81-[a-z0-9-]+\.bin',n) for n in names)
 v.shell('am','start','-W','-n','test.files81.sender/.Emit','--es','names',','.join(names))
 # System sharesheet must really be present; use only the real app's resolved label.
 labels=json.loads((D/'identity.json').read_text())['candidate']['chooserLabels']
 for _ in range(12):
  r=v.ui();targets=[n for n in v.matches(r,labels) if n.get('package') not in (PKG,'test.files81.sender')]
  if targets:
   n=targets[0];label=next(x for x in v.words(n) if x in labels)
   if v.tv:v.remote(label,v.bounds(v.target_for(r,n)));v.key(23)
   else:v.shell('input','tap',*v.center(n))
   break
  # Expand the real mobile chooser once, without injecting an explicit target.
  if not v.tv and _==2:
   _,_,w,h=v.bounds(next(r.iter('node')));v.shell('input','swipe',w//2,int(h*.82),w//2,int(h*.2),300)
  time.sleep(.3)
 else:raise AssertionError('Target not present in real Android sharesheet')
 for _ in range(10):
  r=v.ui()
  if any(n.get('package')==PKG for n in r.iter('node')):return
  if v.matches(r,('Just once','Только сейчас','Только в этот раз')):v.activate(('Just once','Только сейчас','Только в этот раз'))
  time.sleep(.2)
 raise AssertionError('Share did not open Files')
def saved_names(s,names):
 """Use only the signed app's ordinary journal/open flow and the fixture UID's read grant."""
 device(s);out=[]
 fixture_pkg='test.files81.sender'
 fixture_uid=re.search(r'uid:(\d+)',v.shell('pm','list','packages','-U',fixture_pkg))[1]
 assert fixture_uid!=state()['uid'],'Oracle must be a separate Android UID'
 for n in names:
  expected=('Files81|'+n+'\n').encode()*197
  digest=hashlib.sha256(expected).hexdigest()
  version=state()['vc']
  assert re.fullmatch(r'fa81-(old-tv|phone-one|phone-two|tv-back|restart-a|restart-b|with-vpn|vpn-back|reconnected)\.bin',n)
  # This is read verification after arrival, not a pairing/receive approval.
  # Only the transfer tab and already-received exact synthetic filename may be opened.
  enter()
  if version==80:
   assert s==TV and n=='fa81-old-tv.bin','Unexpected baseline verification'
   r=v.ui()
   if not v.matches(r,n):v.activate('Дополнительно')
   # Compact legacy TV can offer the inbox action rather than inline rows.
   r=v.ui()
   if not v.matches(r,n):
    choices=v.matches(r,'Полученные файлы')
    if any(v.target_for(r,k).get('clickable')=='true' for k in choices):
     v.activate('Полученные файлы')
  end=time.monotonic()+35
  while time.monotonic()<end:
   try:r,node=seek(n,4)
   except AssertionError:continue
   named=[k for k in v.matches(r,n) if k.get('package')==PKG]
   assert len(named)<=1,'Ambiguous received synthetic file in UI: '+n
   if named:
    target=v.target_for(r,named[0])
    tag=target.get('resource-id','')
    # vc81 has an explicit per-file received-row id. vc80 wide preview uses the same;
    # if legacy compact uses its ordinary inbox file list, the exact unique name suffices.
    if target.get('clickable')=='true' and (version==80 or ('transfer.received.' in tag and tag.endswith('/'+n))):break
   time.sleep(.4)
  else:raise AssertionError('No readable received fixture in signed app UI: '+n)
  # A fresh unique filename may only be opened once; old cached viewer logs are not valid proof.
  prior=call('logcat','-d','-s','Files81View:I','*:S').decode(errors='replace')
  marker=f'verified {n} bytes={len(expected)} sha256={digest} uid={fixture_uid}'
  assert marker not in prior,'Already observed stale viewer receipt: '+n
  if v.tv:
   v.remote(n,v.bounds(target));v.key(23)
  else:v.shell('input','tap',*v.center(target))
  end=time.monotonic()+15
  chooser_used=False
  while time.monotonic()<end:
   r=v.ui()
   actual=[k for k in r.iter('node') if k.get('package')==fixture_pkg]
   if actual:
    assert not v.matches(r,'Files81 fixture read failed'),'Read-granted content was rejected'
    if any('Files81 fixture verified' in t and n in t for k in actual for t in v.words(k)):
     break
   # Only choose the synthetic external viewer when Android presents a real resolver.
   labels=('Files81 fixture viewer',)
   matches=[k for k in v.matches(r,labels) if k.get('package') not in (PKG,fixture_pkg)]
   if matches and not chooser_used:
    v.activate(labels);chooser_used=True
   elif chooser_used and v.matches(r,('Just once','Только сейчас','Только в этот раз')):
    v.activate(('Just once','Только сейчас','Только в этот раз'))
   time.sleep(.4)
  else:raise AssertionError('Actual external fixture viewer did not open: '+n)
  observed=call('logcat','-d','-s','Files81View:I','*:S').decode(errors='replace')
  verify=[l for l in observed.splitlines() if marker in l]
  assert len(verify)==1,'Missing or ambiguous independent SHA/name/length/granted-UID read: '+n
  report('read-granted-received-file',device=s,vc=version,name=n,sha256=digest,bytes=len(expected),
    readerUid=fixture_uid,method='ACTION_VIEW ContentResolver, received root')
  out.append([n,len(expected),digest])
  v.key(4)
  # Legacy menu may still be open. It has no new confirmation, just return to real transfer screen.
  if version==80:
   r=v.ui()
   if not v.matches(r,'@hub-tab-TRANSFER'):v.key(4)
  enter()
 return out
def row_for(s):
 device(s)
 for _ in range(18):
  r=v.ui();rows=[n for n in r.iter('node') if n.get('resource-id','').split('/')[-1].startswith('transfer-device-') and v.visible(n)]
  online=[node for node in rows if v.matches(node,('В сети','Выбрано · В сети'))]
  # The host-only baseline sender has no advertised Android receiver endpoint.
  # Its stale trust must not be mistaken for an online destination or picked for sends.
  assert not any(any("Baseline history fixture" in word for child in node.iter("node") for word in v.words(child))
                 for node in online), "Baseline pseudo-sender falsely shown as verified online"
  assert len(online)<=1,'Ambiguous verified recipients in isolated fixture'
  if online:return r,online[0]
  if not rows and _ in (1,5,9):
   with contextlib.suppress(AssertionError):seek('Сохранённые устройства',3)
  time.sleep(.5)
 raise AssertionError('Saved peer was not shown as verified online')
def send(s,dst,names):
 device(s);fixture_start(names)
 seek('~Выберите получателя',4);r,row=row_for(s)
 tag='@'+row.get('resource-id').split('/')[-1]
 v.activate(tag)
 # Never act on the receiver to confirm, and never approve a runtime permission during a send.
 proof=saved_names(dst,names)
 device(s);uid=state()['uid'];raw=call('logcat','-d','-s','Files81Grant:I','*:S').decode(errors='replace')
 for n in names:assert ('open '+n+' uid='+uid) in raw,'Files did not open an actual read-granted URI: '+n
 report('android-sharesheet-bytes',source=s,destination=dst,action='SEND' if len(names)==1 else 'SEND_MULTIPLE',perFile=proof,callerUid=uid)
def history(s,direction,n):
 device(s);enter();r,node=seek(n,15)
 # Compose can merge child Text nodes; require direction and filename in the same card.
 x=node
 for _ in range(5):
  text=[t for k in x.iter('node') for t in v.words(k)]
  if any(direction in t for t in text) and sum(1 for k in x.iter('node') for t in v.words(k) if t.startswith('fa81-'))<=1:
   report('recent-file',device=s,direction=direction,name=n);return
  x=v.parent(r,x)
  if x is None:break
 raise AssertionError('Recent filename was not associated with its transfer direction')
def qr():
 r,n=v.wait('QR подключения',attempts=8);box=v.bounds(n)
 im=Image.open(io.BytesIO(call('exec-out','screencap','-p'))).convert('L').crop(box)
 decoded=decode(im,symbols=[ZBarSymbol.QRCODE]);assert len(decoded)==1,'Displayed production QR is not decodable'
 raw=decoded[0].data;u=urlparse(raw.decode());assert u.scheme=='http' and re.fullmatch(r'pfm2=\d+\.[0-9a-fA-F]{64}\.[A-Za-z0-9_-]+\.[0-9a-f]{64}',u.fragment)
 return im,raw,box,u.hostname
def set_frame():
 device(TV);enter()
 # Record a natural rotation first, for a full fresh lifetime on the camera input.
 first=qr()[1];deadline=time.monotonic()+150
 while time.monotonic()<deadline:
  im,raw,box,host=qr()
  if raw!=first:break
  time.sleep(.45)
 else:raise AssertionError('TV failed to rotate native QR within 150 seconds')
 wifi=v.shell('ip','-o','-4','addr','show','wlan0');assert (' '+host+'/') in wifi, 'Advertised address is not TV fixture Wi-Fi'
 canvas=Image.new('RGB',(960,720),'white');im=ImageOps.expand(im,border=12,fill=255).resize((540,540),Image.Resampling.NEAREST)
 canvas.paste(im,(210,90));canvas.save(D/'camera.png')
 (D/'tv-qr-rect.json').write_text(json.dumps(box))
 report('new-qr-decodes',native=True,distinct=True,address='TV wlan0')
def scan():
 device(PHONE);enter();v.activate('Сканировать QR')
 # Only the Android camera runtime prompt resulting from the user's scan action is expected.
 for _ in range(10):
  r=v.ui()
  actual=[n for n in r.iter('node') if n.get('package','').endswith('permissioncontroller')]
  if actual:
   ids={'permission_allow_foreground_only_button','permission_allow_one_time_button'}
   b=next((n for n in actual if n.get('resource-id','').split('/')[-1] in ids),None)
   assert b is not None and any(re.search('camera|камер|фото|pictures|video|видео',t,re.I) for n in actual for t in v.words(n)),'Unexpected permission at scan'
   v.shell('input','tap',*v.center(b));break
  if v.matches(r,'Разрешить камеру'):v.activate('Разрешить камеру')
  time.sleep(.2)
 row_for(PHONE);row_for(TV);report('single-native-camera-pair',camera='imagefile live TV pixels',confirmationsOnReceiver=0)
