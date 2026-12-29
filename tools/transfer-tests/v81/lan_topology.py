"""Read-only, bounded host/guest checks before using the two official QA guests."""
import ipaddress,json,os,re,subprocess as sp,sys,time
from pathlib import Path
assert os.environ.get('GITHUB_ACTIONS')=='true' and os.environ.get('RUNNER_ENVIRONMENT')=='github-hosted'
D=Path(os.environ['RUNNER_TEMP'])/'files81'; OUT=Path('files81-evidence');OUT.mkdir(exist_ok=True)
phase=sys.argv[1]
assert phase in ('initial','camera')
S={'phone':'emulator-5554','tv':'emulator-5556'}

def read(*a,timeout=8):
    return sp.check_output(list(map(str,a)),stderr=sp.STDOUT,timeout=timeout).decode(errors='replace').strip()
def address(s):
    out=read('adb','-s',s,'shell','ip','-o','-4','addr','show','wlan0')
    v=re.findall(r'\binet\s+(\d+\.\d+\.\d+\.\d+/\d+)\b',out)
    if len(v)!=1:return None
    a=ipaddress.IPv4Interface(v[0])
    if not a.ip.is_private or a.ip.is_loopback or a.ip.is_link_local:return None
    return a
def route(s,own,peer):
    try:
        # Route inquiry only; no route creation, NAT, ping or redirection.
        r=read('adb','-s',s,'shell','ip','-4','route','get',str(peer.ip))
        dev=re.search(r'(?:^|\s)dev\s+(\S+)',r)
        src=re.search(r'(?:^|\s)src\s+(\d+\.\d+\.\d+\.\d+)',r)
        return {'wlan0':bool(dev and dev[1]=='wlan0'),'sourceMatches':bool(src and src[1]==str(own.ip)),
                'noGateway':not bool(re.search(r'\bvia\s',r))}
    except Exception as e:return {'errorClass':type(e).__name__}
def netsimd():
    # The only host process data exposed are counts and same-daemon booleans.
    a=read('ps','-eo','pid=,comm=').splitlines()
    return sorted(int(x.split()[0]) for x in a if len(x.split())==2 and x.split()[1] in ('netsimd','netsim'))
def markers():
    # Count known emulator network messages only, never raw logs/PCAPs/argv.
    out={}
    for role in S:
        p=D/('lan-'+role+'.log')
        text=p.read_text(errors='replace')[-262144:] if p.is_file() else ''
        out[role]={'wifiPacketStreamLines':len(re.findall(r'(?im)^.*WiFiPacketStream.*$',text)),
          'netsimLines':len(re.findall(r'(?im)^.*netsim.*$',text)),
          'networkErrorLines':len(re.findall(r'(?im)^(?=.*(?:wifi|netsim|network))(?=.*(?:error|failed|disabled)).*$',text))}
    return out

file=OUT/('lan-topology-'+phase+'.json')
result={'phase':phase,'featureExplicit':'WiFiPacketStream',
        'verified':False,'scope':'official Android emulator Wi-Fi; route lookup not proof of TCP'}
deadline=time.monotonic()+55
while time.monotonic()<deadline:
    try:
        ads={role:address(s) for role,s in S.items()}
        result['wlan0']={r:str(v) if v else None for r,v in ads.items()}
        distinct=all(ads.values()) and ads['phone'].ip!=ads['tv'].ip
        sameSubnet=bool(distinct and ads['phone'].ip in ads['tv'].network and ads['tv'].ip in ads['phone'].network)
        result['distinctIPv4']=bool(distinct);result['sameConnectedSubnet']=sameSubnet
        allpids=netsimd()
        result['netsimProcessCount']=len(allpids)
        # Compare with the daemon that the first standard emulator booted.
        first=(D/'first-netsim.pid').read_text().strip() if (D/'first-netsim.pid').is_file() else ''
        result['sameSingleNetsim']=len(allpids)==1 and first==str(allpids[0])
        clean=not read('adb','forward','--list') and all(not read('adb','-s',s,'reverse','--list') for s in S.values())
        result['noAdbForwarding']=clean
        result['routeLookup']={}
        if sameSubnet:
            result['routeLookup']={r:route(S[r],ads[r],ads['tv' if r=='phone' else 'phone']) for r in S}
        sameTv=True
        if phase=='camera':
            initial=json.loads((OUT/'lan-topology-initial.json').read_text())
            sameTv=bool(initial.get('verified') and result['wlan0']['tv']==initial['wlan0']['tv'])
            result['sameTVAddressAfterCameraBoot']=sameTv
        result['verified']=bool(sameSubnet and result['sameSingleNetsim'] and clean and sameTv and
            len(result['routeLookup'])==2 and all(all(v.get(k) is True for k in ('wlan0','sourceMatches','noGateway'))
                                                for v in result['routeLookup'].values()))
        if result['verified']:break
    except Exception as e:result['errorClass']=type(e).__name__
    time.sleep(2)
result['emulatorNetworkMarkers']=markers()
file.write_text(json.dumps(result,ensure_ascii=False,indent=2))
if result['verified']:
    item={'check':'real-shared-emulator-lan-topology','phase':phase,'distinctIPv4':True,
          'sameConnectedSubnet':True,'sameSingleNetsim':True,'noAdbForwarding':True,'routesWlan0':True}
    with (OUT/'checks.jsonl').open('a') as f:f.write(json.dumps(item)+'\n')
print('Shared-LAN topology '+phase+': '+('confirmed' if result['verified'] else 'unconfirmed'))
sys.exit(0 if result['verified'] else 2)
