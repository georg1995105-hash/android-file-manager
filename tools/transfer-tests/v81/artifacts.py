"""Download two exact same-repository artifacts, extract only APK bytes; never run input code."""
import os,subprocess as sp,json,zipfile,hashlib,re
from pathlib import Path
D=Path(os.environ["RUNNER_TEMP"])/"files81";D.mkdir(exist_ok=True)
repo=os.environ['GITHUB_REPOSITORY']; head=os.environ['SIGNED_SOURCE']; qa=os.environ['GITHUB_SHA']
assert re.fullmatch('[a-f0-9]{40}',head) and re.fullmatch('[a-f0-9]{40}',qa)
sp.run(['git','merge-base','--is-ancestor',head,qa],check=True)
diff=sp.check_output(['git','diff','--name-only','-z',head,qa]).decode().split('\0')
assert all(not p or p.startswith('tools/transfer-tests/v81/') or p=='.github/workflows/transfer-validation.yml' for p in diff),'Non-QA changes after signed source'
assert repo.lower()=='georg1995105-hash/android-file-manager'
def get(path):return sp.check_output(['gh','api',f'repos/{repo}/'+path])
def verify(run,aid,source,want,version,vc,destination):
 assert run.isdecimal() and aid.isdecimal()
 row=json.loads(get('actions/runs/'+run));a=json.loads(get('actions/artifacts/'+aid))
 assert row['head_sha']==source and row['head_repository']['full_name'].lower()==repo.lower()
 assert row['conclusion']=='success' and row['path']=='.github/workflows/android.yml'
 assert a['workflow_run']['id']==int(run) and a['workflow_run']['head_sha']==source and not a['expired']
 arch=D/(destination+'.zip')
 with arch.open('wb') as f:sp.run(['gh','api',f'repos/{repo}/actions/artifacts/{aid}/zip'],check=True,stdout=f)
 bt=Path(os.environ['ANDROID_HOME'])/'build-tools'
 bt=sorted([p for p in bt.iterdir() if (p/'apksigner').is_file() and re.fullmatch(r'\d+\.\d+\.\d+',p.name)],key=lambda p:tuple(map(int,p.name.split('.'))))[-1]
 apk=D/(destination+'.apk')
 with zipfile.ZipFile(arch) as z:
  choices=[i for i in z.infolist() if i.filename.lower().endswith('.apk') and ('universal' in i.filename.lower() or '-release.apk' in i.filename.lower()) and 'androidtest' not in i.filename.lower()]
  assert 0<len(choices)<=12, 'Missing universal signed APK'
  candidates=[]
  for file in choices:
   assert file.file_size<500_000_000
   raw=z.read(file); digest=hashlib.sha256(raw).hexdigest()
   if want is None or digest==want:candidates.append((digest,raw))
  assert len(candidates)==1,'Signed APK absent or ambiguous'
  digest,raw=candidates[0];apk.write_bytes(raw)
 # The SDK CLI has more than one rendering for v3/v3.1 signers. Authenticated
 # signer identity must come from the verified certificates, not human-readable output.
 expected='d282ae0bb49c30bd848fcae3ae02533ff446a12ef7e3691863af53c4aa0ecda7'
 jar=bt/'lib'/'apksigner.jar'
 classes=D/'apksig-classes';classes.mkdir(exist_ok=True)
 if not (classes/'VerifyApkSigner.class').is_file():
  sp.run(['javac','-cp',str(jar),'-d',str(classes),'tools/nexus-qa/VerifyApkSigner.java'],check=True)
 sp.run([bt/'apksigner','verify',apk],check=True)
 sp.run(['java','-cp',str(classes)+os.pathsep+str(jar),'VerifyApkSigner',str(apk),expected],check=True)
 badging=sp.check_output([bt/'aapt','dump','badging',apk],text=True)
 assert re.search(r"^package: name='io.personal.filemanager' versionCode='"+str(vc)+r"' versionName='"+re.escape(version)+r"'",badging,re.M)
 assert "application-debuggable" not in badging
 labels=set(re.findall(r"^application-label(?:-[^:]*)?:'([^'\n]+)'",badging,re.M))
 perms=set(re.findall(r"uses-permission[^:]*: name='([^']+)'",badging))
 return {'sha256':digest,'version':version,'vc':vc,'run':run,'artifact':aid,'source':source,'chooserLabels':sorted(labels),'permissions':sorted(perms)}
assert re.fullmatch('[a-f0-9]{64}',os.environ['APK_SHA256'])
a=verify('52584312504','18171986859','acc80cecbc37ca4c542efa9c7b2ef8ee9568fb30','d06006941980904b41029a9f50b0da3167cdd5da2b44dc4f7cc9357f41ae8a46','0.13.32',80,'baseline')
b=verify(os.environ['SIGNED_RUN'],os.environ['SIGNED_ARTIFACT'],head,os.environ['APK_SHA256'],'0.13.33',81,'candidate')
assert set(b['permissions'])<=set(a['permissions']),'Candidate requests additional permissions'
(D/'identity.json').write_text(json.dumps({'baseline':a,'candidate':b},ensure_ascii=False))
print('Verified official .32 and source-bound .33; same release certificate; no new manifest permissions')
