#!/usr/bin/env python3
from screens import *
from rotation import sample,verify
def old(s):
 install_old(s)
 if s==PHONE:
  fixture_start(['fa81-baseline.bin']);r=v.ui();found=bool(v.matches(r,'~Выберите получателя'))
  report('baseline-ordinary-share',device=s,chooserReachedProduction=True,recipientHeadingVisible=found)
  if found:v.activate('Отмена')
  v.shell('am','force-stop',PKG)
def seed_old_tv():
 # Only this old-version seed uses ADB forwarding. It is not LAN, camera or phone evidence.
 import secrets
 from transfer_probe import PinnedNative
 device(TV);_,raw,_,host=qr();port,pin,_,code=urlparse(raw.decode()).fragment[5:].split('.')
 fwd=call('forward','tcp:0','tcp:'+port).decode().strip()
 try:
  peer=PinnedNative(host,int(port),fwd,pin.lower());p=peer.request('POST','/pair',{'name':'Baseline history fixture','deviceKey':secrets.token_hex(32),'pairingCode':code})['id']
  result=peer.request('GET','/pair/'+p);assert result['trusted'];peer.credential=result['token']
  n='fa81-old-tv.bin';payload=('Files81|'+n+'\n').encode()*197;sha=hashlib.sha256(payload).hexdigest()
  fid=peer.request('POST','/offer',{'name':n,'size':len(payload),'sha256':sha})['id'];route='/upload/'+fid
  peer.request('PUT',route,payload,{'X-Offset':'0','X-SHA256':sha});peer.request('POST',route);ack=peer.request('GET',route);assert ack['done'] and ack['sha256']==sha and ack['size']==len(payload)
 finally:call('forward','--remove','tcp:'+fwd)
 # Now independently read the actual file through the signed .32 UI/URI grant,
 # not the sender's ACK, a shell-private path, or a later candidate installation.
 assert state()['vc']==80
 proof=saved_names(TV,[n]);report('baseline-file-on-signed-32',fixtureOnly='local ADB forwarded pinned receiver, not Wi-Fi',proof=proof,
   measuredVc=80,oracle='actual old signed UI, received ACTION_VIEW read grant')
def no_vpn(s):
 device(s);nets=v.shell('ip','-o','-4','addr');assert not re.search(r'\btun\d+\s+inet',nets),'Baseline already has a VPN'
def wifi(s):
 device(s);raw=v.shell('ip','-o','-4','addr','show','wlan0');return re.search(r' inet (\d+\.\d+\.\d+\.\d+)/',raw)[1]
def vpn():
 device(PHONE);v.shell('am','start','-W','-n','test.files81.sender/.VpnSetup')
 for _ in range(10):
  if '192.0.2.2/32' in v.shell('ip','-o','-4','addr'):break # previous fixture consent is still valid
  r=v.ui()
  if any(n.get('package') in ('com.android.vpndialogs','com.google.android.vpndialogs') for n in r.iter('node')) and v.matches(r,('OK','ОК')):
   v.activate(('OK','ОК'));break
  time.sleep(.25)
 for _ in range(10):
  links=v.shell('ip','-o','-4','addr')
  if re.search(r'\btun\d+\s+inet 192\.0\.2\.2/32',links):break
  time.sleep(.4)
 else:raise AssertionError('No live Android VpnService tunnel')
 conn=v.shell('dumpsys','connectivity');assert 'VPN' in conn and '192.0.2.2' in conn
 report('vpn-fixture',transport='Android VpnService',route='TEST-NET-1 /32 only; LAN permitted',notEvidence='commercial VPN, full tunnel, lockdown, policy bypass')
def nearby(name,mode):
 device(PHONE);v.shell('am','force-stop',PKG);enter();seek('Устройства рядом',9)
 end=time.monotonic()+35
 while time.monotonic()<end:
  r=v.ui();matches=v.matches(r,name)
  if any(v.target_for(r,n).get('clickable')=='true' for n in matches):
   assert not any(n.get('resource-id','').split('/')[-1].startswith('transfer-device-') for n in r.iter('node')),'Not a fresh discovery fixture'
   report('unpaired-nearby-visible',vpn=mode,matchedCurrentTV=True);return
  time.sleep(.4)
 raise AssertionError('Fresh unpaired TV not discovered on shared virtual Wi-Fi: '+mode)
def discovery():
 device(TV);enter();q=qr()[1].decode();encoded=urlparse(q).fragment.split('.')[2]
 name=base64.urlsafe_b64decode(encoded+'='*(-len(encoded)%4)).decode().removeprefix('Мои файлы ')
 assert name
 failures=[]
 try:
  try:
   no_vpn(PHONE);nearby(name,'off')
  except Exception as e:
   failures.append('off')
   report('unpaired-nearby-failure',vpn='off',errorClass=type(e).__name__)
  try:
   vpn();nearby(name,'LAN-visible Android VPN')
  except Exception as e:
   failures.append('on')
   report('unpaired-nearby-failure',vpn='LAN-visible Android VPN',errorClass=type(e).__name__)
 finally:
  device(PHONE);v.shell('am','force-stop','test.files81.sender')
  for _ in range(10):
   if '192.0.2.2/32' not in v.shell('ip','-o','-4','addr'):break
   time.sleep(.25)
  no_vpn(PHONE)
 assert not failures,'One or more independent native Nearby legs failed'
def offline():
 device(TV);v.shell('am','force-stop',PKG)
 device(PHONE);enter();end=time.monotonic()+70
 while time.monotonic()<end:
  r=v.ui();rows=[n for n in r.iter('node') if n.get('resource-id','').split('/')[-1].startswith('transfer-device-')]
  if len(rows)==1 and v.matches(rows[0],('Нет ответа','Статус неизвестен','Выбрано · Нет ответа','Выбрано · Статус неизвестен')):break
  time.sleep(.6)
 else:raise AssertionError('Previously trusted stopped receiver kept stale online state')
 report('offline-visible',device=PHONE,receiverAppForceStopped=True)
def main():
 phase=sys.argv[1]
 if phase=='old-phone':old(PHONE)
 elif phase=='tv':old(TV);seed_old_tv();upgrade(TV);home(TV);history(TV,'Получено','fa81-old-tv.bin')
 elif phase=='phone-upgrade':upgrade(PHONE);home(PHONE)
 elif phase=='nearby':discovery()
 elif phase=='rotation':sample()
 elif phase=='frames':verify()
 elif phase=='tablet':old(TAB);upgrade(TAB);home(TAB)
 elif phase=='pair':
  assert wifi(PHONE)!=wifi(TV),'AVDs lack distinct Wi-Fi addresses'
  for s in (PHONE,TV):no_vpn(s)
  assert len(call('forward','--list').strip())==0,'Unexpected ADB forwarding present'
  for s in (PHONE,TV):device(s);assert not call('reverse','--list').strip(),'Unexpected reverse ports'
  # No injection of QR intents, keys or files into the app; only the real camera permission can be approved.
  scan()
  n='fa81-phone-one.bin';send(PHONE,TV,[n]);history(PHONE,'Отправлено',n);history(TV,'Получено',n)
  n='fa81-tv-back.bin';send(TV,PHONE,[n]);history(TV,'Отправлено',n);history(PHONE,'Получено',n)
  for s in (PHONE,TV):device(s);v.shell('am','force-stop',PKG)
  for s in (TV,PHONE):device(s);enter()
  row_for(PHONE);row_for(TV)
  names=['fa81-restart-a.bin','fa81-restart-b.bin'];send(PHONE,TV,names)
  report('restarted-bidirectional-trust',scope='both apps restarted; subsequent phone-to-TV SEND_MULTIPLE')
  vpn()
  # Queue offers only after chooser selection; no second QR, permission, or pairing interaction.
  device(PHONE);enter();row_for(PHONE)
  send(PHONE,TV,['fa81-with-vpn.bin'])
  send(TV,PHONE,['fa81-vpn-back.bin'])
  offline()
  device(TV);enter()
  device(PHONE);enter();row_for(PHONE)
  send(PHONE,TV,['fa81-reconnected.bin'])
  report('online-after-reconnect',authenticated=True,repeatScan=False)
 else:raise AssertionError('Unknown phase')
if __name__=='__main__':main()
