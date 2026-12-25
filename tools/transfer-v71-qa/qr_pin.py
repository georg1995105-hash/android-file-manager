#!/usr/bin/env python3
import os,json,subprocess as S,hashlib,zipfile,io,pathlib
R="repos/georg1995105-hash/android-file-manager"
F="28babb7b2459c969cf93e526ca1d61759c6d38c4"
RUN=51840562117;ART=17870331158
SHA="3813797784d233677658f5505066863281b69e6bba7f1e0c6feeab3d16e28182"
CERT="d282ae0bb49c30bd848fcae3ae02533ff446a12ef7e3691863af53c4aa0ecda7"
def api(p):return json.loads(S.check_output(["gh","api",R+"/"+p],timeout=30))
r=api("actions/runs/"+str(RUN));assert r["head_sha"]==F and r["conclusion"]=="success"
a=api("actions/artifacts/"+str(ART));assert not a["expired"] and a["workflow_run"]["id"]==RUN and a["workflow_run"]["head_sha"]==F
raw=S.check_output(["gh","api",R+"/actions/artifacts/"+str(ART)+"/zip"],timeout=45)
assert len(raw)==a["size_in_bytes"] and "sha256:"+hashlib.sha256(raw).hexdigest()==a["digest"]
fn="personal-file-manager-0.13.23-release-vc71-universal.apk"
with zipfile.ZipFile(io.BytesIO(raw)) as z:
 assert sorted(z.namelist())==sorted(["RELEASE_IDENTITY.json","SHA256SUMS.txt",fn])
 m=json.loads(z.read("RELEASE_IDENTITY.json"))[0];blob=z.read(fn)
 assert m["file"]==fn and m["version_code"]==71 and m["package"]=="io.personal.filemanager" and m["certificate_sha256"].lower()==CERT and m["signature_verified"] is True
 assert len(blob)==6250867 and hashlib.sha256(blob).hexdigest()==SHA==m["sha256"]
 out=pathlib.Path(os.environ["RUNNER_TEMP"])/"v71-qr-exact.apk";out.write_bytes(blob)
 print("SAME_DELIVERED_SIGNED_APK",F,RUN,ART,SHA)
