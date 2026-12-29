"""Bounds and runs only the two independent ordinary Android topology companions."""
import base64,concurrent.futures,ipaddress,json,os,re,secrets,shlex,subprocess as sp,sys
from pathlib import Path
assert os.environ.get('GITHUB_ACTIONS')=='true' and os.environ.get('RUNNER_ENVIRONMENT')=='github-hosted'
D=Path(os.environ['RUNNER_TEMP'])/'files81';OUT=Path('files81-evidence')
PHASE=sys.argv[1]
assert PHASE in ('initial','camera','mixed','phone-pair-tap','phone-pair-ethernet','phone-pair-shared-wifi')
ROLES=('phone1','phone2') if PHASE.startswith('phone-pair-') else ('phone','tv')
S=dict(zip(ROLES,('emulator-5554','emulator-5556')))
PKG='test.files81.lan'
g=json.loads((OUT/('lan-topology-'+PHASE+'.json')).read_text())
assert g['verified'] and g['noAdbForwarding'] and g['distinctActualMac']
addresses={r:str(ipaddress.IPv4Interface(g['selectedIPv4'][r]).ip) for r in ROLES}
expected={r:g['profiles'][r]['interface'] for r in ROLES}
api={r:30 if r=='tv' else 35 for r in ROLES}
assert all(i in ('wlan0','eth0') for i in expected.values())
assert all(ipaddress.IPv4Address(x).is_private for x in addresses.values()) and len(set(addresses.values()))==2
nonce=secrets.token_hex(6)
out={'phase':PHASE,'scope':'no Files run; fixture ordinary physical Android Network NSD and bidirectional TCP',
     'profileInterfaces':expected,'expectedPeerIPv4':addresses,'results':{}}
def call(s,*a,timeout=30):
    return sp.check_output(['adb','-s',s,*map(str,a)],stderr=sp.STDOUT,timeout=timeout).decode(errors='replace').strip()
def shell(s,*a,timeout=30):return call(s,'shell',shlex.join(list(map(str,a))),timeout=timeout)
def run(role):
    s=S[role];other=ROLES[1] if role==ROLES[0] else ROLES[0]
    try:
        # Never pass guest privileges or expose local test nonce.
        q=shell(s,'getprop','ro.kernel.qemu')
        if q!='1' and shell(s,'getprop','ro.boot.qemu')!='1':return {'status':'not-disposable-emulator'}
        if ('package:'+PKG) not in shell(s,'pm','list','packages',PKG).splitlines():
            if 'Success' not in call(s,'install',D/'lan-fixture.apk',timeout=90):return {'status':'fixture-install-failed'}
        lockdown=shell(s,'settings','get','secure','always_on_vpn_lockdown')
        if lockdown not in ('0','null',''):return {'status':'not-run-lockdown-unknown-or-active'}
        shell(s,'am','force-stop',PKG)
        args=['am','instrument','-w','-r','-e','role',role,'-e','other',other,'-e','iface',expected[role],'-e','own',addresses[role],
              '-e','peer',addresses[other],'-e','nonce',nonce,'-e','lockdown','off',PKG+'/.TopologyProbe']
        raw=shell(s,*args,timeout=80)
        m=re.search(r'^INSTRUMENTATION_RESULT: json64=([A-Za-z0-9+/=]+)$',raw,re.M)
        if not m:return {'status':'fixture-no-result'}
        data=json.loads(base64.b64decode(m[1],validate=True))
        if not isinstance(data,dict):return {'status':'invalid-fixture-result'}
        return data
    except Exception as e:return {'status':'fixture-failed','errorClass':type(e).__name__}
with concurrent.futures.ThreadPoolExecutor(2) as pool:
    jobs={r:pool.submit(run,r) for r in S}
    for r,j in jobs.items():out['results'][r]=j.result()
def passed(role):
    r=out['results'][role];a=r.get('advertisement',{});b=r.get('androidNsd',{})
    sock=lambda k:r.get(k,{}).get('status')=='peer-confirmed' and r.get(k,{}).get('sourceMatches') is True and r.get(k,{}).get('exactChallengeEcho') is True
    return (r.get('role')==role and r.get('api')==api[role] and
       r.get('offVpnPolicy') is True and r.get('interface')==expected[role] and
       r.get('transport')==('wifi' if expected[role]=='wlan0' else 'ethernet') and
       r.get('exactOwnAddress') is True and r.get('connectedRouteToPeer') is True and
       a.get('registered') is True and a.get('exactName') is True and b.get('started') is True and
       b.get('exactServiceFound') is True and b.get('exactPeerResolved') is True and
       sock('directSocket') and sock('nsdSocket') and r.get('incomingDirect') is True and r.get('incomingNsd') is True)
out['bilateralProof']=all(passed(r) for r in S)
filename='lan-topology-peer-probe.json' if PHASE=='initial' else 'lan-topology-'+PHASE+'-peer-probe.json'
(OUT/filename).write_text(json.dumps(out,ensure_ascii=False,indent=2))
if out['bilateralProof'] and os.environ.get('F81_TOPOLOGY_ONLY')!='1':
    assert PHASE in ('initial','camera')
    item={'check':'real-shared-emulator-lan-topology','phase':PHASE,'distinctIPv4':True,
          'distinctActualMac':True,'exactWifiNetworkRoutes':True,'bilateralNativeNsd':True,
          'bilateralDirectAndNsdSocket':True,'noAdbForwarding':True}
    with (OUT/'checks.jsonl').open('a') as f:f.write(json.dumps(item)+'\n')
print('Bilateral independent Android NSD + exact physical TCP '+PHASE+': '+('confirmed' if out['bilateralProof'] else 'unconfirmed'))
sys.exit(0 if out['bilateralProof'] else 2)
