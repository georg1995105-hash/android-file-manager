"""Bounded per-guest observations; never discard one guest when the other lacks WLAN."""
import concurrent.futures,ipaddress,json,os,re,subprocess as sp,sys,time
from pathlib import Path
assert os.environ.get('GITHUB_ACTIONS')=='true' and os.environ.get('RUNNER_ENVIRONMENT')=='github-hosted'
D=Path(os.environ['RUNNER_TEMP'])/'files81'; OUT=Path('files81-evidence')
OUT.mkdir(exist_ok=True)
phase=sys.argv[1]
PHASES=('initial','camera','mixed','phone-pair-tap','phone-pair-ethernet','phone-pair-shared-wifi','phone-wifi','phone-wifi-camera')
assert phase in PHASES
phone_proof=phase in ('phone-wifi','phone-wifi-camera')
phonepair=phase.startswith('phone-pair-') or phone_proof
roles=('phone1','phone2') if phonepair else ('phone','tv')
S=dict(zip(roles,('emulator-5554','emulator-5556')))
I={r:'wlan0' for r in roles}
if phase=='mixed':I['tv']='eth0'
if phase=='phone-pair-ethernet':I={r:'eth0' for r in roles}
API={r:35 if r!='tv' else 30 for r in roles}
LOG={roles[0]:'lan-phone',roles[1]:'lan-phone2' if phonepair else 'lan-tv'}
BR=os.environ['F81_L2_BR']
T=dict(zip(roles,(os.environ['F81_L2_TAP_PHONE'],os.environ['F81_L2_TAP_TV'])))
SUBNET=ipaddress.IPv4Network(os.environ['F81_L2_SUBNET'])
assert BR=='f81qa-br' and tuple(T.values())==('f81qa-phone','f81qa-tv') and SUBNET.is_private and SUBNET.prefixlen==24
shared=phase=='phone-pair-shared-wifi'
file=OUT/('lan-topology-'+phase+'.json')
result={'phase':phase,'profiles':{r:{'api':API[r],'interface':I[r]} for r in roles},
        'sdkBackend':'official WiFiPacketStream' if shared else 'official wifi-tap/net-tap on isolated L2',
        'verified':False,'scope':'host+guest topology preflight only; ordinary Android peer proof separate',
        'guests':{},'firstGuestObservations':{},
        'guestMacAccessAttempted':not phone_proof,
        'guestMacProofRequired':not phone_proof}
ALLOWED_SSID=('VirtWifi','AndroidWifi')
IFACES=('wlan0','eth0')
def persist():file.write_text(json.dumps(result,ensure_ascii=False,indent=2))
def command(a,timeout=5):
    try:
        p=sp.run(list(map(str,a)),stdout=sp.PIPE,stderr=sp.PIPE,timeout=timeout,text=True,errors='replace')
        msg=(p.stdout+'\n'+p.stderr).lower()
        reason=None
        if p.returncode:
            for pat,name in [('unauthorized','adb-unauthorized'),('offline','adb-offline'),
                             ('no devices','adb-no-device'),('device not found','adb-no-device'),
                             ('does not exist','interface-absent'),('no such device','interface-absent'),
                             ('not supported','unsupported'),('unknown command','unsupported'),
                             ('invalid argument','unsupported'),('permission denied','permission-denied')]:
                if pat in msg:reason=name;break
            if reason is None:reason='command-nonzero'
        return p.stdout,{'code':p.returncode,'reason':reason}
    except sp.TimeoutExpired:return '',{'code':None,'reason':'timeout'}
    except Exception as e:return '',{'code':None,'reason':type(e).__name__}
def adb(s,*a):return command(['adb','-s',s,*a])
def shell(s,*a):return adb(s,'shell',*a)
def observed(s,detail):
    o={'commands':{},'interfaces':{x:{'present':False,'ipv4':[],'macObserved':None if phone_proof else False} for x in IFACES}}
    macs={x:None for x in IFACES}; text,st=adb(s,'get-state')
    o['commands']['adbState']=st;o['adbState']=text.strip() if text.strip() in ('device','offline','unauthorized') else 'unavailable'
    if o['adbState']!='device':return o,macs
    def q(key,*a):
        raw,st=shell(s,*a);o['commands'][key]=st;return raw if st['code']==0 else ''
    # Android35's ordinary shell denies link/MAC visibility. Phone-only proof
    # never attempts a guest link/MAC read or a substitute privileged lookup.
    link=''
    if not phone_proof:
        link=q('ipOneLineLink','ip','-o','link','show')
        if not link:link=q('ipLinkFallback','ip','link','show')
    chunks=re.split(r'(?m)(?=^\s*\d+:\s+[\w@.-]+:)',link)
    for x in chunks:
        m=re.match(r'\s*\d+:\s+(wlan0|eth0)(?:@[^: ]+)?:',x)
        if not m:continue
        iface=m[1];data=o['interfaces'][iface];data['present']=True
        data['linkUp']=bool(re.search(r'<[^>]*\bUP\b[^>]*>',x))
        data['carrier']=bool(re.search(r'\bLOWER_UP\b',x))
        ma=re.search(r'link/ether\s+([0-9a-f]{2}(?::[0-9a-f]{2}){5})',x.lower())
        if ma and ma[1] not in ('02:00:00:00:00:00','00:00:00:00:00:00') and not int(ma[1][:2],16)&1:
            macs[iface]=ma[1];data['macObserved']=True
    addr=q('ipOneLineV4','ip','-o','-4','addr','show')
    if not addr:addr=q('ipV4Fallback','ip','-4','addr','show')
    cur=None
    for line in addr.splitlines():
        m=re.match(r'\s*\d+:\s+(wlan0|eth0)(?:@[^: ]+)?(?::|\s)',line)
        if m:cur=m[1];o['interfaces'][cur]['present']=True
        elif re.match(r'^\s*\d+:\s+',line):cur=None
        if not cur:continue
        for ip in re.findall(r'\binet\s+(\d+\.\d+\.\d+\.\d+/\d+)\b',line):
            try:a=ipaddress.IPv4Interface(ip)
            except ValueError:continue
            if a.ip.is_private and not a.ip.is_loopback and not a.ip.is_link_local:
                o['interfaces'][cur]['ipv4'].append(str(a))
    if detail:
        model=q('model','getprop','ro.product.model').strip()
        o['model']=model[:120] if model and '\n' not in model else None
        api=q('api','getprop','ro.build.version.sdk').strip();o['api']=int(api) if api.isdigit() else None
        feat=q('features','pm','list','features')
        o['leanback']=('feature:android.software.leanback' in feat.splitlines()) if o['commands']['features']['code']==0 else None
        o['bootFlags']={}
        props=('ro.boot.qemu.virtiowifi','ro.boot.qemu.wifi') if phone_proof else ('ro.boot.qemu.virtiowifi','ro.boot.qemu.wifi','vendor.net.wifi_mac_prefix')
        for prop in props:
            v=q(prop,'getprop',prop).strip()
            o['bootFlags'][prop]=v if v.isdigit() and len(v)<=8 else ('unset' if not v else 'non-numeric')
        status=q('wifiStatus','cmd','wifi','status')
        if not status:
            setting=q('wifiEnabledSetting','settings','get','global','wifi_on').strip()
            o['wifiEnabled']=True if setting=='1' else False if setting=='0' else None
        else:
            o['wifiEnabled']=True if re.search(r'wifi is enabled|wi-fi is enabled',status,re.I) else False if re.search(r'wifi is disabled|wi-fi is disabled',status,re.I) else None
        o['currentSyntheticSSID']=next((name for name in ALLOWED_SSID if re.search(r'(?i)\bSSID\s*[:=]\s*"?' + name + r'(?:"|,|\s|$)',status)),None)
        o['wifiCompleted']=bool(re.search(r'Supplicant state:\s*COMPLETED|connected to',status,re.I))
    return o,macs
def synthetic_connect(s):
    # AOSP CTS recognizes only these two virtual AP names and only adds one found by scan.
    a={'status':'no-visible-open-synthetic-ap'}
    _,a['startScan']=shell(s,'cmd','wifi','start-scan')
    time.sleep(2)
    raw,a['scanResults']=shell(s,'cmd','wifi','list-scan-results')
    hits=[]
    if a['scanResults']['code']==0:
        for line in raw.splitlines():
            for name in ALLOWED_SSID:
                if re.search(r'(?<![\w-])'+name+r'(?![\w-])',line):
                    is_open=bool(re.search(r'\[ESS\]',line)) and not re.search(r'WPA|WEP|RSN|SAE|OWE|EAP|PSK',line,re.I)
                    hits.append({'ssid':name,'open':is_open})
    a['syntheticVisible']=hits
    choose=next((x['ssid'] for x in hits if x['open']),None)
    if choose:
        helptext,a['help']=shell(s,'cmd','wifi','help')
        if a['help']['code']==0 and 'connect-network' in helptext:
            _,a['connect']=shell(s,'cmd','wifi','connect-network',choose,'open')
            a['status']='ordinary-connect-requested' if a['connect']['code']==0 else 'ordinary-connect-rejected'
            a['ssid']=choose
        else:a['status']='ordinary-connect-command-not-supported'
    return a
def candidate(o,iface):
    vals=o.get('interfaces',{}).get(iface,{}).get('ipv4',[])
    for raw in vals:
        a=ipaddress.IPv4Interface(raw)
        if shared or a.network==SUBNET and a.ip in SUBNET and 100<=int(str(a.ip).split('.')[-1])<=103:return a
    return None
def route(s,own,peer,iface):
    r={}
    for mode,args in [('shellDefault',[]),('explicitInterfaceSource',['from',str(own.ip),'oif',iface])]:
        raw,st=shell(s,'ip','-4','route','get',str(peer.ip),*args)
        dev=re.search(r'(?:^|\s)dev\s+(\S+)',raw); src=re.search(r'(?:^|\s)src\s+(\d+\.\d+\.\d+\.\d+)',raw)
        r[mode]={'command':st,'expectedInterface':bool(dev and dev[1]==iface),
                 'sourceMatches':bool(src and src[1]==str(own.ip)),'noGateway':not bool(re.search(r'\bvia\s',raw))}
    return r
def host_l2(macs):
    out={}
    try:
        paths=Path('/sys/class/net');ports=sorted(p.name for p in (paths/BR/'brif').iterdir())
        forward=Path('/proc/sys/net/ipv4/conf')/BR/'forwarding'
        clean=ports==sorted(T.values()) and forward.read_text().strip()=='0'
        rd,st=command(['ip','-4','route','show','default','dev',BR]);noDefault=st['code']==0 and not rd.strip()
        links={}
        for role,iface in T.items():
            p=paths/iface
            links[role]={'rxPackets':int((p/'statistics'/'rx_packets').read_text()),'txPackets':int((p/'statistics'/'tx_packets').read_text())}
        raw,fdb=command(['bridge','-j','fdb','show','br',BR])
        if fdb['code']==0:
            try:
                table=json.loads(raw)
                for role,iface in T.items():
                    if phone_proof:
                        # Optional host TAP FDB entry count only. No raw address
                        # and no claim that a guest MAC was independently read.
                        links[role]['hostFdbEntryCount']=sum(x.get('dev')==iface for x in table)
                    else:
                        links[role]['guestMacLearnedOnOwnTap']=bool(macs[role] and any(x.get('dev')==iface and x.get('mac','').lower()==macs[role] for x in table))
            except Exception:pass
        out={'exactOwnBridgePorts':ports==sorted(T.values()),'noBridgeDefaultRoute':noDefault,
             'tapTrafficCounters':links,'hostIsolated':bool(clean and noDefault),'dhcpBackend':os.environ.get('F81_L2_DHCP','unknown')}
    except Exception as e:out={'errorClass':type(e).__name__}
    return out
def markers():
    out={}
    for role,log in LOG.items():
        p=D/(log+'.log');data=''
        if p.is_file():
            with p.open('rb') as f:f.seek(max(0,p.stat().st_size-262144));data=f.read().decode(errors='replace')
        out[role]={'wifiTapLines':len(re.findall(r'(?im)^.*(?:wifi-tap|virtio.wifi|virtiowifi).*$',data)),
                   'netTapLines':len(re.findall(r'(?im)^.*net-tap.*$',data)),
                   'wifiPacketStreamLines':len(re.findall(r'(?im)^.*WiFiPacketStream.*$',data)),
                   'ownTapMentions':data.count(T[role]),
                   'networkErrorLines':len(re.findall(r'(?im)^(?=.*(?:wifi|tap|network))(?=.*(?:error|failed|unsupported)).*$',data))}
    return out
def snapshot():
    with concurrent.futures.ThreadPoolExecutor(2) as pool:
        futures={r:pool.submit(observed,s,True) for r,s in S.items()}
        return {r:futures[r].result() for r in roles}
def evaluate(items):
    result['guests']={r:items[r][0] for r in roles}
    addresses={r:candidate(items[r][0],I[r]) for r in roles}
    rawmacs={r:items[r][1][I[r]] for r in roles}
    result['wlan0']={r:next(iter(items[r][0]['interfaces']['wlan0']['ipv4']),None) for r in roles}
    result['selectedIPv4']={r:str(v) if v else None for r,v in addresses.items()}
    distinct=all(addresses.values()) and len({a.ip for a in addresses.values()})==2
    expected=bool(distinct and len({a.network for a in addresses.values()})==1)
    result['distinctIPv4']=bool(distinct)
    result['sameExpectedDhcpSubnet']=bool(expected and not shared)
    result['sameObservedLocalSubnet']=expected
    result['distinctActualMac']=None if phone_proof else bool(all(rawmacs.values()) and len(set(rawmacs.values()))==2)
    result['actualMacObserved']={r:None if phone_proof else bool(v) for r,v in rawmacs.items()}
    result['model']={r:items[r][0].get('model') for r in roles}
    result['profileVerified']=all(items[r][0].get('api')==API[r] and items[r][0].get('leanback') is (r=='tv') for r in roles)
    result['host']=host_l2(rawmacs)
    f,fs=command(['adb','forward','--list'])
    rs={r:adb(S[r],'reverse','--list') for r in roles}
    clean=fs['code']==0 and not f.strip() and all(st['code']==0 and not raw.strip() for raw,st in rs.values())
    result['noAdbForwarding']=clean;result['mappingCheckCodes']={'forward':fs,**{r:rs[r][1] for r in roles}}
    result['routeLookup']={}
    if expected:result['routeLookup']={r:route(S[r],addresses[r],addresses[roles[1] if r==roles[0] else roles[0]],I[r]) for r in roles}
    sameTv=True
    if phase=='camera':
        initial=json.loads((OUT/'lan-topology-initial.json').read_text())
        sameTv=bool(initial.get('verified') and result['wlan0']['tv']==initial['wlan0']['tv'])
        result['sameTVAddressAfterCameraBoot']=sameTv
    elif phase=='phone-wifi-camera':
        initial=json.loads((OUT/'lan-topology-phone-wifi.json').read_text())
        sameTv=bool(initial.get('verified') and result['wlan0']['phone2']==initial['wlan0']['phone2'])
        result['sameQrReceiverPhone2AddressAfterCameraBoot']=sameTv
    traffic=all(x['rxPackets']>0 and x['txPackets']>0 for x in result['host'].get('tapTrafficCounters',{}).values()) and len(result['host'].get('tapTrafficCounters',{}))==2
    hostokay=shared or (result['host'].get('hostIsolated') is True and traffic)
    result['verified']=bool(expected and (phone_proof or result['distinctActualMac']) and result['profileVerified'] and hostokay and clean and sameTv)
    if phone_proof:
        result['scope']='two ordinary phone35 WLAN address/host-TAP preflight only; peer identity, Android NSD and bidirectional socket proof are separate'
    result['emulatorNetworkMarkers']=markers();persist()

# Save first independently observed guest facts even if there is no interface.
first=snapshot()
result['firstGuestObservations']={r:first[r][0] for r in roles}
evaluate(first)
if not result['verified']:
    # One normal scan/connect only for an expected Wi-Fi guest without a valid lease.
    needed=[r for r in roles if I[r]=='wlan0' and not candidate(first[r][0],I[r]) and first[r][0].get('adbState')=='device' and not (phase=='phone-wifi-camera' and r=='phone2')]
    with concurrent.futures.ThreadPoolExecutor(2) as pool:
        work={r:pool.submit(synthetic_connect,S[r]) for r in needed}
        result['normalWifiConnect']={r:f.result() for r,f in work.items()}
    persist()
    end=time.monotonic()+(10 if phase=='phone-wifi-camera' else 34)
    while time.monotonic()<end:
        evaluate(snapshot())
        if result['verified']:break
        time.sleep(3)
persist()
if result['verified'] and os.environ.get('F81_TOPOLOGY_ONLY')!='1':
    if phone_proof:
        item={'check':'isolated-two-phone-wlan-preflight','phase':phase,'distinctIPv4':True,
              'guestMacAccessAttempted':False,'sameExpectedDhcpSubnet':True,'noAdbForwarding':True,'hostOnlyL2':True}
        if phase=='phone-wifi-camera':item['sameQrReceiverPhone2AddressAfterCameraBoot']=True
    else:
        assert phase in ('initial','camera')
        item={'check':'isolated-emulator-wifi-tap-preflight','phase':phase,'distinctIPv4':True,
              'distinctActualMac':True,'sameExpectedDhcpSubnet':True,'noAdbForwarding':True,'hostOnlyL2':True}
    with (OUT/'checks.jsonl').open('a') as f:f.write(json.dumps(item)+'\n')
print('Topology '+phase+': '+('confirmed distinct addresses' if result['verified'] else 'unconfirmed; per-guest evidence saved'))
sys.exit(0 if result['verified'] else 2)
