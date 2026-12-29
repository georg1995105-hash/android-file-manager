"""Stage the already-signed candidate only; never compile or publish here."""
from pathlib import Path
import hashlib, json, os, zipfile
base=Path(os.environ['RUNNER_TEMP'])/'files81'
identity=json.loads((base/'identity.json').read_text())
src=base/'candidate.zip'
expected='a8bba63bb56c613d3eee0bacb262a96561a3fc928f0a83b27b17d0eac25ae8f0'
assert hashlib.sha256(src.read_bytes()).hexdigest()==expected
expected_apk='1c7b4f60dccb1b013f2f1857ee33e9fd3e9efb881965192269497112e229017f'
name='personal-file-manager-0.13.33-release-vc81-universal.apk'
dest=Path('dist'); dest.mkdir(exist_ok=True)
with zipfile.ZipFile(src) as f:
 assert set(f.namelist())=={name,'RELEASE_IDENTITY.json','SHA256SUMS.txt'}
 raw=f.read('RELEASE_IDENTITY.json'); row=json.loads(raw)
 assert len(row)==1 and row[0]['sha256']==expected_apk==identity['candidate']['sha256']
 assert row[0]['file']==name and row[0]['version_code']==81 and row[0]['signature_verified'] and not row[0]['debuggable']
 apk=(base/'candidate.apk').read_bytes()
 assert hashlib.sha256(apk).hexdigest()==expected_apk and apk==f.read(name)
 (dest/name).write_bytes(apk);(dest/'RELEASE_IDENTITY.json').write_bytes(raw)
Path('stock-identity.txt').write_text('0.13.33/81 '+expected_apk+'\\n')
