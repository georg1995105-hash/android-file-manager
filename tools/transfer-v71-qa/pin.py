#!/usr/bin/env python3
"""Read only exact official signed APKs and debug companion for a disposable focused test."""
import os, json, subprocess as S, hashlib, zipfile, io, pathlib, re
R="repos/georg1995105-hash/android-file-manager"
NEW_SOURCE=os.environ["CANDIDATE_SHA"]
NEW_RUN=int(os.environ["CANDIDATE_RUN"])
OLD_SOURCE="ff3b4df1b2d127b895b972dd3a73295980e33788"
OLD_RUN=51830266851
OLD_ART=17865697489
OLD_SHA="c497d1c12dd10c6037167423a047057dd96aa7c0680fba8405d1f23edd9d468d"
CERT="d282ae0bb49c30bd848fcae3ae02533ff446a12ef7e3691863af53c4aa0ecda7"
out=pathlib.Path(os.environ["RUNNER_TEMP"])/"transfer-v71"
out.mkdir(exist_ok=True)
def api(path):
 return json.loads(S.check_output(["gh","api",R+"/"+path],timeout=45))
def digest(raw):return hashlib.sha256(raw).hexdigest()
def exact_run(run,source):
 r=api("actions/runs/"+str(run))
 assert r["id"]==run and r["head_sha"]==source and r["head_branch"]=="ui/nexus-fluid-20261225" and r["path"]==".github/workflows/android.yml" and r["conclusion"]=="success"
 return r
def artifacts(run,source):
 exact_run(run,source)
 return api("actions/runs/"+str(run)+"/artifacts?per_page=100")["artifacts"]
def open_artifact(item,run,source):
 a=api("actions/artifacts/"+str(item["id"]))
 assert not a["expired"] and a["workflow_run"]["id"]==run and a["workflow_run"]["head_sha"]==source
 assert a["workflow_run"]["head_repository_id"]==a["workflow_run"]["repository_id"]
 assert re.fullmatch("sha256:[a-f0-9]{64}",a["digest"]) and 0<a["size_in_bytes"]<150_000_000
 raw=S.check_output(["gh","api",R+"/actions/artifacts/"+str(a["id"])+"/zip"],timeout=70)
 assert len(raw)==a["size_in_bytes"] and "sha256:"+digest(raw)==a["digest"]
 return zipfile.ZipFile(io.BytesIO(raw))
def signed(run,source,version,code,prefix,expected_art=None,expected_sha=None):
 hits=[a for a in artifacts(run,source) if not a["expired"] and a["name"]==f"personal-file-manager-{version}-vc{code}-{source[:7]}"]
 assert len(hits)==1
 a=hits[0];assert expected_art is None or a["id"]==expected_art
 fn=f"personal-file-manager-{version}-release-vc{code}-universal.apk"
 with open_artifact(a,run,source) as z:
  assert sorted(z.namelist())==sorted(["RELEASE_IDENTITY.json","SHA256SUMS.txt",fn])
  m=json.loads(z.read("RELEASE_IDENTITY.json"))[0]
  assert m["file"]==fn and m["package"]=="io.personal.filemanager" and m["version_name"]==version and m["version_code"]==code
  assert m["certificate_sha256"].lower()==CERT and m["signature_verified"] is True and m["debuggable"] is False
  blob=z.read(fn);sha=digest(blob)
  assert sha==m["sha256"] and (expected_sha is None or sha==expected_sha)
  assert z.read("SHA256SUMS.txt").decode().splitlines()==[sha+"  "+fn]
  (out/(prefix+".apk")).write_bytes(blob)
 return {"source":source,"run":run,"artifact":a["id"],"sha256":sha,"version":code,"certificate":CERT}
old=signed(OLD_RUN,OLD_SOURCE,"0.13.22",70,"old",OLD_ART,OLD_SHA)
new=signed(NEW_RUN,NEW_SOURCE,"0.13.23",71,"new")
hits=[a for a in artifacts(NEW_RUN,NEW_SOURCE) if not a["expired"] and a["name"]=="transfer-batch-tests-"+NEW_SOURCE]
assert len(hits)==1
with open_artifact(hits[0],NEW_RUN,NEW_SOURCE) as z:
 members=[i for i in z.infolist() if not i.is_dir()]
 names={pathlib.Path(i.filename).name for i in members}
 assert len(members)==2 and names=={"app-universal-debug.apk","app-debug-androidTest.apk"}
 for i in members:
  assert 0<i.file_size<100_000_000
  (out/pathlib.Path(i.filename).name).write_bytes(z.read(i))
report={"old":old,"new":new,"companion":hits[0]["id"]}
(out/"identity.json").write_text(json.dumps(report,indent=2))
print(json.dumps(report))
