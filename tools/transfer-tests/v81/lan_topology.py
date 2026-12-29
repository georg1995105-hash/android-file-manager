"""Bounded host/guest checks of the SDK wifi-tap L2 only; no packet capture."""
import ipaddress,json,os,re,subprocess as sp,sys,time
from pathlib import Path
assert os.environ.get('GITHUB_ACTIONS')=='true' and os.environ.get('RUNNER_ENVIRONMENT')=='github-hosted'
D=Path(os.environ['RUNNER_TEMP'])/'files81'; OUT=Path('files81-evidence');OUT.mkdir(exist_ok=True)
phase=sys.argv[1]
assert phase in ('initial','camera')
S={'phone':'emulator-5554','tv':'emulator-5556'}
BR=os.environ['F81_L2_BR']
T={'phone':os.environ['F81_L2_TAP_PHONE'],'tv':os.environ['F81_L2_TAP_TV']}
SUBNET=ipaddress.IPv4Network(os.environ['F81_L2_SUBNET'])
assert BR=='f81qa-br' and T=={'phone':'f81qa-phone','tv':'f81qa-tv'}
assert SUBNET.is_private and SUBNET.prefixlen==24
def read(*a,timeout=8):
    return sp.check_output(list(map(str,a)),stderr=sp.STDOUT,timeout=timeout).decode(errors='replace').strip()
def address(s):
    out=read('adb','-s',s,'shell','ip','-o','-4','addr','show','wlan0')
    v=re.findall(r'\binet\s+(\d+\.\d+\.\d+\.\d+/\d+)\b',out)
    if len(v)!=1:return None
    a=ipaddress.IPv4Interface(v[0])
    if not a.ip.is_private or a.ip.is_loopback or a.ip.is_link_local:return None
    return a
def mac(s):
    out=read('adb','-s',s,'shell','ip','link','show','dev','wlan0')
    m=re.search(r'link/ether\s+([0-9a-f]{2}(?::[0-9a-f]{2}){5})',out.lower())
    if not m or m[1] in ('02:00:00:00:00:00','00:00:00:00:00:00'):return None
    if int(m[1].split(':')[0],16)&1:return None
    return m[1]
def route(s,own,peer):
    # Shell's default can be cellular when this local-only Wi-Fi has no WAN.
    # Record lookup facts, and prove selected Android Network in the independent companion.
    r={}
    for mode,args in [('shellDefault',[]),('explicitWlanSource',['from',str(own.ip),'oif','wlan0'])]:
        try:
            out=read('adb','-s',s,'shell','ip','-4','route','get',str(peer.ip),*args)
            dev=re.search(r'(?:^|\s)dev\s+(\S+)',out)
            src=re.search(r'(?:^|\s)src\s+(\d+\.\d+\.\d+\.\d+)',out)
            r[mode]={'wlan0':bool(dev and dev[1]=='wlan0'),'sourceMatches':bool(src and src[1]==str(own.ip)),
                     'noGateway':not bool(re.search(r'\bvia\s',out))}
        except Exception as e:r[mode]={'errorClass':type(e).__name__}
    return r
def host_l2(macs):
    paths=Path('/sys/class/net')
    ports=sorted(p.name for p in (paths/BR/'brif').iterdir())
    clean=ports==sorted(T.values())
    forward=Path('/proc/sys/net/ipv4/conf')/BR/'forwarding'
    clean &= forward.read_text().strip()=='0'
    noDefault=not read('ip','-4','route','show','default','dev',BR)
    links={}
    for role,iface in T.items():
        p=paths/iface
        links[role]={'rxPackets':int((p/'statistics'/'rx_packets').read_text()),
                     'txPackets':int((p/'statistics'/'tx_packets').read_text())}
    try:
        table=json.loads(read('bridge','-j','fdb','show','br',BR))
        for role,iface in T.items():
            links[role]['guestMacLearnedOnOwnTap']=bool(macs[role] and any(
                x.get('dev')==iface and x.get('mac','').lower()==macs[role] for x in table))
    except Exception:pass
    return {'exactOwnBridgePorts':bool(clean),'noBridgeDefaultRoute':noDefault,
            'tapTrafficCounters':links,'hostIsolated':bool(clean and noDefault),
            'dhcpBackend':os.environ.get('F81_L2_DHCP','unknown')}
def markers():
    out={}
    for role in S:
        p=D/('lan-'+role+'.log')
        text=p.read_text(errors='replace')[-262144:] if p.is_file() else ''
        out[role]={'wifiTapLines':len(re.findall(r'(?im)^.*(?:wifi-tap|virtio.wifi|virtiowifi).*$',text)),
          'networkErrorLines':len(re.findall(r'(?im)^(?=.*(?:wifi|tap|network))(?=.*(?:error|failed|unsupported)).*$',text))}
    return out
file=OUT/('lan-topology-'+phase+'.json')
result={'phase':phase,'sdkBackend':'VirtioWifi wifi-tap; WiFiPacketStream disabled',
        'verified':False,'scope':'host-only two-TAP L2 and DHCP-assigned wlan0; companion separate'}
deadline=time.monotonic()+80
while time.monotonic()<deadline:
    try:
        ads={role:address(s) for role,s in S.items()}
        macs={role:mac(s) for role,s in S.items()}
        result['wlan0']={r:str(v) if v else None for r,v in ads.items()}
        result['model']={r:read('adb','-s',s,'shell','getprop','ro.product.model')[:120] for r,s in S.items()}
        distinct=all(ads.values()) and ads['phone'].ip!=ads['tv'].ip
        expected=bool(distinct and all(a.network==SUBNET and a.ip in SUBNET and 100<=int(str(a.ip).split('.')[-1])<=103 for a in ads.values()))
        result['distinctIPv4']=bool(distinct);result['sameExpectedDhcpSubnet']=expected
        result['distinctActualMac']=bool(all(macs.values()) and macs['phone']!=macs['tv'])
        result['actualMacObserved']={r:bool(v) for r,v in macs.items()}
        result['host']=host_l2(macs)
        clean=not read('adb','forward','--list') and all(not read('adb','-s',s,'reverse','--list') for s in S.values())
        result['noAdbForwarding']=clean
        result['routeLookup']={}
        if expected:
            result['routeLookup']={r:route(S[r],ads[r],ads['tv' if r=='phone' else 'phone']) for r in S}
        sameTv=True
        if phase=='camera':
            initial=json.loads((OUT/'lan-topology-initial.json').read_text())
            sameTv=bool(initial.get('verified') and result['wlan0']['tv']==initial['wlan0']['tv'])
            result['sameTVAddressAfterCameraBoot']=sameTv
        traffic=all(x['rxPackets']>0 and x['txPackets']>0 for x in result['host']['tapTrafficCounters'].values())
        result['verified']=bool(expected and result['distinctActualMac'] and result['host']['hostIsolated'] and
                                traffic and clean and sameTv)
        if result['verified']:break
    except Exception as e:result['errorClass']=type(e).__name__
    time.sleep(2)
result['emulatorNetworkMarkers']=markers()
file.write_text(json.dumps(result,ensure_ascii=False,indent=2))
if result['verified'] and os.environ.get('F81_TOPOLOGY_ONLY')!='1':
    item={'check':'isolated-emulator-wifi-tap-preflight','phase':phase,'distinctIPv4':True,
          'distinctActualMac':True,'sameExpectedDhcpSubnet':True,'noAdbForwarding':True,'hostOnlyL2':True}
    with (OUT/'checks.jsonl').open('a') as f:f.write(json.dumps(item)+'\n')
print('WiFi TAP topology '+phase+': '+('confirmed distinct addresses on isolated TAPs' if result['verified'] else 'unconfirmed'))
sys.exit(0 if result['verified'] else 2)
