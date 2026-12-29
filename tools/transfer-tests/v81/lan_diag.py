"""Signed .32/.33 off-VPN diagnostic on only the official two disposable AVDs.
Never persist/emit QR contents, application keys, app dumps, or general network traffic."""
import base64, json, os, re, secrets, shlex, subprocess as sp, sys, time
from concurrent.futures import ThreadPoolExecutor
from ipaddress import IPv4Address, IPv4Interface
from pathlib import Path
import screens as sc
from urllib.parse import urlparse

PKG=sc.PKG; D=sc.D; OUT=sc.OUT; PHONE=sc.PHONE; TV=sc.TV
roles={'phone':PHONE,'tv':TV}
fixture='test.files81.lan'
report={'scope':{'signedExistingApks':True,'freshNoPairing':True,'offVpnOnly':True,
 'noPhysicalHardwareClaim':True,'noVpnLockdownExercise':True,'noMulticastLock':True,
 'noAdbForwarding':True,'emulator':os.environ.get('FILES81_EMULATOR_VERSION','unknown')},
 'phases':{}}

def save():
    (OUT/'lan-diag.json').write_text(json.dumps(report,indent=2,ensure_ascii=False),encoding='utf-8')

def call(s,*a,timeout=45):
    assert s in roles.values()
    return sp.check_output(['adb','-s',s,*map(str,a)],timeout=timeout,stderr=sp.STDOUT).decode(errors='replace').strip()

def shell(s,*a,timeout=30):return call(s,'shell',shlex.join(list(map(str,a))),timeout=timeout)

def soft(fn):
    try:return fn()
    except Exception as e:return {'errorClass':type(e).__name__}

def local_meta(s):
    # Only ordinary shell system metadata from the isolated guest.
    sc.device(s)
    model=shell(s,'getprop','ro.product.model')
    assert model and len(model)<120 and '\n' not in model
    api=int(shell(s,'getprop','ro.build.version.sdk'))
    addresses=[]
    for match in re.finditer(r'\b((?:wlan|eth)\d+)\s+inet\s+(\d+\.\d+\.\d+\.\d+/\d+)',shell(s,'ip','-o','-4','addr')):
        iface,raw=match.groups()
        ip=IPv4Interface(raw)
        if not ip.ip.is_private or ip.ip.is_loopback or ip.ip.is_link_local:continue
        addresses.append({'interface':iface,'cidr':str(ip),'ip':str(ip.ip)})
    assert addresses
    # Prefer the same guest Wi-Fi IP used by the canonical existing acceptance.
    chosen=next((x for x in addresses if x['interface']=='wlan0'), addresses[0])
    lockdown=shell(s,'settings','get','secure','always_on_vpn_lockdown')
    if lockdown not in ('0','1','null',''):raise AssertionError
    return {'model':model,'api':api,'addresses':addresses,'fixtureIp':chosen['ip'],
            'lockdown':lockdown=='1','lockdownSettingKnown':lockdown in ('0','1')}

def install(s,phase,old=None):
    sc.device(s)
    if phase=='0.13.32':
        for name in (PKG,fixture):
            assert ('package:'+name) not in shell(s,'pm','list','packages',name).splitlines()
        assert 'Success' in call(s,'install',D/'baseline.apk',timeout=120)
        assert 'Success' in call(s,'install',D/'lan-fixture.apk',timeout=100)
        q=sc.state();assert q['vc']==80
    else:
        assert old and old.get('vc')==80
        assert 'Success' in call(s,'install','-r',D/'candidate.apk',timeout=120)
        q=sc.state();assert q['vc']==81 and q['uid']==old['uid'] and q['first']==old['first']
    return q

def open_page(s):
    sc.device(s)
    sc.v.shell('am','force-stop',PKG)
    sc.enter()
    return {'enteredTransfer':True}

def endpoint(s,phase,meta,ephemeral_pins):
    if not meta.get('fixtureIp'):return {'status':'no-local-address'}
    sc.device(s)
    opened=False
    try:
        # For the candidate phone own QR is optional, separate and closed before Nearby.
        if s==PHONE and phase=='0.13.33':
            sc.v.activate('Дополнительно')
            opened=True
            sc.v.activate('Мой QR-код')
        _,raw,_,host=sc.qr()
        u=urlparse(raw.decode())
        # Discard everything except validated disposable physical IP and published HTTPS port.
        physical={x['ip'] for x in meta['addresses']}
        if host not in physical: return {'status':'not-physical-fixture-host'}
        fields=u.fragment[5:].split('.')
        port=int(fields[0]); pin=fields[1]
        if not 1<=port<=65535 or not re.fullmatch(r'[0-9a-fA-F]{64}',pin):
            return {'status':'invalid-fixture-endpoint'}
        ephemeral_pins[s]=pin   # private memory only, never included in the report
        return {'status':'physical-qr-endpoint','host':host,'port':port}
    except Exception as e:return {'status':'qr-not-observed','errorClass':type(e).__name__}
    finally:
        if opened:
            # Close only the separate QR dialog; never act on an approval.
            try:sc.v.key(4)
            except Exception:pass

def nearby(s,phase,peer_name):
    sc.device(s)
    v=sc.v
    def snapshot():
        root=v.ui()
        match=[] if not peer_name else v.matches(root,peer_name)
        target=any(v.target_for(root,n).get('clickable')=='true' and v.visible(n) and n.get('package')==PKG for n in match)
        empty=bool(v.matches(root,['Новых устройств рядом нет','Новых устройств рядом не найдено']))
        # New stable row IDs and old ordinary saved rows must not imply pairing in this fresh fixture.
        saved=any(n.get('resource-id','').split('/')[-1].startswith('transfer-device-') for n in root.iter('node'))
        return target,empty,saved
    status={'expectedPeerModel':peer_name,'controlAdvertiserNotRunning':True,'matchedClickable':False}
    try:
        if phase=='0.13.32':
            v.activate('Дополнительно')
            v.activate('Поиск устройств рядом')
            status['ordinaryUi']='legacy-nearby-dialog'
        else:
            sc.seek('Устройства рядом',9)
            status['ordinaryUi']='inline-nearby'
        end=time.monotonic()+14
        empty=False; saved=False
        while time.monotonic()<end:
            hit,a,b=snapshot();empty|=a;saved|=b
            if hit:
                status['matchedClickable']=True
                break
            time.sleep(.2)
        status['emptyMessageObserved']=empty
        status['unexpectedSavedRowObserved']=saved
        if saved:status['matchedClickable']=False
    except Exception as e:status['errorClass']=type(e).__name__
    return status

def system_nsd(s,model,peer_model):
    # Read OS summaries, not app-private files; expose only exact lab-service
    # names, type and status markers. No raw dump or other services are saved.
    out={}
    available=shell(s,'dumpsys','-l')
    for svc in ('servicediscovery','mdns','mdnsd'):
        if svc not in available.split():continue
        data=shell(s,'dumpsys',svc,timeout=8)
        count={'linesExactProductType':0,'ownNameLines':0,'peerNameLines':0,
               'typedDiscoveryMarkers':0,'typedRegisterMarkers':0,'ownNamedRegisterMarkers':0,
               'peerNamedDiscoveryMarkers':0,'typedResolveMarkers':0}
        for line in data.splitlines():
            low=line.lower()
            typed='_pfmtransfer._tcp' in low
            own=bool(model and 'Мои файлы '+model in line)
            peer=bool(peer_model and 'Мои файлы '+peer_model in line)
            count['linesExactProductType']+=int(typed);count['ownNameLines']+=int(own);count['peerNameLines']+=int(peer)
            if typed:
                count['typedDiscoveryMarkers']+=int('discover' in low)
                count['typedRegisterMarkers']+=int('register' in low)
                count['typedResolveMarkers']+=int('resolv' in low)
            if own and 'register' in low:count['ownNamedRegisterMarkers']+=1
            if peer and 'discover' in low:count['peerNamedDiscoveryMarkers']+=1
        out[svc]=count
    out['meaning']='bounded markers only; absence is not proof no registration/discovery'
    # Only numeric multicast-filter status counters where available, no SSIDs.
    try:
        wifi=shell(s,'dumpsys','wifi',timeout=8)
        allowed={}
        pats={'multicastEnabledCount':r'(?mi)^\s*m?MulticastEnabled(?:Count)?\s*[:=]\s*(\d+)\s*$',
              'multicastDisabledCount':r'(?mi)^\s*m?MulticastDisabled(?:Count)?\s*[:=]\s*(\d+)\s*$',
              'multicastFilterEnabled':r'(?mi)^\s*m?multicastFilterEnabled\s*[:=]\s*(true|false)\s*$'}
        for key,p in pats.items():
            value=re.search(p,wifi)
            if value:allowed[key]=value[1]
        out['wifiFilterCounters']=allowed
    except Exception as e:out['wifiErrorClass']=type(e).__name__
    return out

def instrument(role,meta,peer,peer_ep,control,mode,peer_pin):
    s=roles[role]
    # The only target is the other disposable guest's own physical IPv4.
    own=meta.get('fixtureIp'); dst=peer.get('fixtureIp')
    if not own or not dst or own==dst:return {'status':'not-run-no-distinct-physical-ip'}
    if not IPv4Address(own).is_private or not IPv4Address(dst).is_private:return {'status':'not-run-nonprivate'}
    port=peer_ep.get('port',0) if peer_ep.get('host')==dst else 0
    name=base64.b64encode(('Мои файлы '+peer['model']).encode()).decode()
    args=['am','instrument','-w','-r','-e','role',role,'-e','mode',mode,'-e','own',own,'-e','peer',dst,
          '-e','peerName64',name,'-e','peerPort',str(port),'-e','control',control,
          '-e','lockdown','1' if meta.get('lockdown') else '0',fixture+'/.Probe']
    if mode=='product' and port and peer_pin:
        # Only the disposable public QR fingerprint is used for TLS identity.
        # It is not written to any file, report, or command output.
        args[-1:-1]=['-e','peerPin',peer_pin]
    try:
        raw=shell(s,*args,timeout=65)
        match=re.search(r'^INSTRUMENTATION_RESULT: json64=([A-Za-z0-9+/=]+)$',raw,re.M)
        if not match:return {'status':'fixture-no-result'}
        data=json.loads(base64.b64decode(match[1],validate=True))
        if not isinstance(data,dict):return {'status':'fixture-invalid-json'}
        return data
    except Exception as e:return {'status':'fixture-failed','errorClass':type(e).__name__}

def phase(version,prior=None):
    stage=report['phases'][version]={r:{} for r in roles}; save()
    # Do not let an install or normal UI failure in one direction suppress the other direction.
    for role,s in roles.items():
        stage[role]['install']=soft(lambda:install(s,version,prior and prior[role].get('install')))
        stage[role]['meta']=soft(lambda:local_meta(s))
        stage[role]['page']=soft(lambda:open_page(s))
        save()
    ephemeral_pins={}
    for role,s in roles.items():
        stage[role]['endpoint']=soft(lambda:endpoint(s,version,stage[role]['meta'],ephemeral_pins))
        save()
    for role,s in roles.items():
        peer=stage['tv' if role=='phone' else 'phone']
        stage[role]['ui']=soft(lambda:nearby(s,version,peer['meta'].get('model','')))
        stage[role]['osNsd']=soft(lambda:system_nsd(s,stage[role]['meta'].get('model',''),peer['meta'].get('model','')))
        save()
    # Distinct known test advertiser; never treated as product success.
    control='Files81-lab-'+secrets.token_hex(4)
    for mode,key in [('product','independent'),('control','controlProbe')]:
        # A timed-out resolution cannot poison the independent control leg.
        for s in roles.values():
            soft(lambda:shell(s,'am','force-stop',fixture))
        with ThreadPoolExecutor(2) as pool:
            jobs={}
            for role in roles:
                a=stage[role];b=stage['tv' if role=='phone' else 'phone']
                peer_s=roles['tv' if role=='phone' else 'phone']
                jobs[role]=pool.submit(instrument,role,a['meta'],b['meta'],b['endpoint'],control,mode,
                                       ephemeral_pins.get(peer_s))
            for role,j in jobs.items():
                stage[role][key]=soft(j.result);save()
    return stage

def main():
    assert os.environ.get('GITHUB_ACTIONS')=='true' and os.environ.get('RUNNER_ENVIRONMENT')=='github-hosted'
    for s in roles.values():
        sc.device(s)
    assert (D/'identity.json').is_file()
    old=phase('0.13.32')
    new=phase('0.13.33',old)
    expected={'0.13.32':80,'0.13.33':81}
    comparison={}
    complete=True
    for role in roles:
        for version in expected:
            item=report['phases'][version][role]
            fixture_result=item['independent']
            complete &= (item['install'].get('vc')==expected[version] and
                         fixture_result.get('offVpnFixture') is True and
                         isinstance(fixture_result.get('product'),dict))
        comparison[role]={}
        for label,stage in [('baseline',old),('candidate',new)]:
            x=stage[role]; f=x['independent']; product=f.get('product',{})
            comparison[role][label]={'productUiPeerMatched':x['ui'].get('matchedClickable'),
                'osPeerFoundExact':product.get('foundExact'),'osPeerResolvedExactAddress':product.get('resolvedPeer'),
                'directTcp':f.get('tcp',{}).get('status'),
                'directPeerCertificate':f.get('tcp',{}).get('tlsPeerCertificate'),
                'directSourceMatchesPhysical':f.get('tcp',{}).get('sourceIsPhysicalFixture')}
    report['comparison']=comparison
    report['diagnosticComplete']=bool(complete)
    report['candidateTwoWayDiscoveryConfirmed']=bool(complete and all(
        new[r]['ui'].get('matchedClickable') is True and new[r]['independent']['product'].get('resolvedPeer') is True
        for r in roles))
    for key,stage in [('baseline',old),('candidate',new)]:
        report[key+'DirectPinnedPeersConfirmed']=bool(all(
            stage[r]['independent'].get('tcp',{}).get('tlsPeerCertificate')=='exact-pinned-peer' and
            stage[r]['independent'].get('tcp',{}).get('sourceIsPhysicalFixture') is True for r in roles))
    save()
    print('Off-VPN diagnostic: complete=%s, candidate exact two-way discovery=%s' %
          (report['diagnosticComplete'],report['candidateTwoWayDiscoveryConfirmed']))
    # Distinguish a reported app/environment failure from a successfully collected report.
    return 0 if report['candidateTwoWayDiscoveryConfirmed'] and report['candidateDirectPinnedPeersConfirmed'] else 2

if __name__=='__main__':
    save()
    try:sys.exit(main())
    except Exception as e:
        report['harnessErrorClass']=type(e).__name__;save();sys.exit(1)
