# Install the one system image requested by the existing Android TV QA. Never use sdkmanager --licenses.
import hashlib, os, re, selectors, subprocess, time
from pathlib import Path
assert os.environ.get('GITHUB_ACTIONS')=='true' and os.environ.get('RUNNER_ENVIRONMENT')=='github-hosted'
sdk=Path(os.environ['ANDROID_HOME']); package='system-images;android-30;android-tv;x86'
tools=sdk/'cmdline-tools'/'latest'/'bin'/'sdkmanager'
proc=subprocess.Popen([str(tools),'--sdk_root='+str(sdk),'--channel=0','--install',package],stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.STDOUT)
sel=selectors.DefaultSelector(); sel.register(proc.stdout,selectors.EVENT_READ)
out=bytearray();accepted=False;deadline=time.monotonic()+360
try:
 while True:
  if time.monotonic()>deadline: raise TimeoutError('Android TV SDK installer timed out')
  if not sel.select(2):
   if proc.poll() is not None:break
   continue
  chunk=os.read(proc.stdout.fileno(),8192)
  if not chunk:break
  out.extend(chunk)
  if len(out)>3_000_000:raise RuntimeError('Unexpected SDK output size')
  text=re.sub(r'\x1b\[[0-9;]*[A-Za-z]','',out.decode(errors='replace'))
  match=re.search(r'Accept\?\s*\(y/N\)\s*:',text)
  if match:
   if accepted:raise RuntimeError('Another terms prompt refused')
   prompt=text[:match.start()]
   # sdkmanager writes progress records with CR and can append the license header to a progress line.
   headers=list(re.finditer(r'\bLicense[ \t]+([a-zA-Z0-9._-]+):', prompt))
   ids=[h.group(1) for h in headers]
   if ids!=['android-sdk-preview-license']:raise RuntimeError('Unexpected agreement identity: refused ('+repr(ids)+')')
   normalized=' '.join(prompt[headers[0].start():].split())
   digest=hashlib.sha256(normalized.encode()).hexdigest()
   if digest!='eb76d2ee937d680e8de463dc0283f16538d0661bf2f16a2635fa4586718759e1':raise RuntimeError('Agreement text differs from owner-approved June 2014 text; refused sha256='+digest+' chars='+str(len(normalized)))
   if 'June 2014.' not in normalized:raise RuntimeError('Agreement revision mismatch')
   proc.stdin.write(b'y\n');proc.stdin.flush();proc.stdin.close()
   accepted=True;out.clear()
 if proc.wait()!=0:raise RuntimeError('Official SDK manager failed')
 if not (sdk/'system-images'/'android-30'/'android-tv'/'x86'/'package.xml').is_file():raise RuntimeError('Official Android TV API30 x86 image unavailable')
 print('Official Android TV API30 x86 ready; new agreement acceptance count:',int(accepted))
finally:
 if proc.poll() is None:proc.kill();proc.wait()
