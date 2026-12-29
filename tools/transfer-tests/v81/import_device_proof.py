#!/usr/bin/env python3
"""Reuse only the real completed device subphase of a known failed full acceptance.
This file never claims a current network result; no synthetic lines are substituted.
"""
import hashlib
import io
import json
import os
from pathlib import Path
import re
import subprocess
import zipfile

REPO = "georg1995105-hash/android-file-manager"
REPO_ID = 1432887537
PRODUCT = "205a47520bc687b35100869fcbdc9993e9bc94c2"
SIGNED_RUN = 52593297230
SIGNED_ARTIFACT = 18174653892
SIGNED_SHA = "1c7b4f60dccb1b013f2f1857ee33e9fd3e9efb881965192269497112e229017f"
BASELINE = dict(source="acc80cecbc37ca4c542efa9c7b2ef8ee9568fb30", run="52584312504",
                artifact="18171986859", sha256="d06006941980904b41029a9f50b0da3167cdd5da2b44dc4f7cc9357f41ae8a46",
                vc=80,version="0.13.32")
CANDIDATE = dict(source=PRODUCT,run=str(SIGNED_RUN),artifact=str(SIGNED_ARTIFACT),
                 sha256=SIGNED_SHA,vc=81,version="0.13.33")
PRIOR_RUN, PRIOR_JOB, PRIOR_ARTIFACT = 52605553235,162782251662,18181027618
PRIOR_SHA = "8641778786ae145d3d2648088ab629872c512478"
PRIOR_TAG = "files-qa-01333-86417787"
PRIOR_ZIP = "a8b80b84ed0d6befc501bd2266442cdf415296566fd4ba3f07766429ea697502"
PRIOR_FAILURE = "AssertionError: Fresh unpaired TV not discovered on shared virtual Wi-Fi: off"
PHONE,TV,TABLET="emulator-5554","emulator-5556","emulator-5558"
METHOD="ACTION_VIEW ContentResolver, received root"
EXACT_PRIOR_PATHS = {".github/workflows/transfer-validation.yml"} | {
    "tools/transfer-tests/v81/"+n for n in ("README.md","artifacts.py","check_tv_image.py",
    "fixture/AndroidManifest.xml","fixture/Emit.java","fixture/Streams.java","fixture/TestVpn.java",
    "fixture/VpnSetup.java","fixture/build.sh","instrument.sh","rotation.py","run.sh","scenario.py","screens.py")
}


def require(ok, why):
    if not ok:
        raise ValueError(why)


def sha256(raw):
    return hashlib.sha256(raw).hexdigest()


def fixture(name):
    raw=("Files81|"+name+"\n").encode()*197
    return [name,len(raw),sha256(raw)]


def one(rows,check,**fields):
    hits=[r for r in rows if r.get("check")==check and all(r.get(k)==v for k,v in fields.items())]
    require(len(hits)==1,"Prior missing/ambiguous observation: "+check)
    return hits[0]


def validate_identity(identity):
    for k,expected in (("baseline",BASELINE),("candidate",CANDIDATE)):
        row=identity[k]
        require(all(row.get(n)==v for n,v in expected.items()),"Different exact signed "+k+" input")
        require(isinstance(row.get("permissions"),list) and all(isinstance(p,str) for p in row["permissions"]),
                "Missing manifest permission evidence")
    require(set(identity["candidate"]["permissions"])<=set(identity["baseline"]["permissions"]),
            "Unexpected manifest permissions")


def tree(api,head):
    data=api("git/commits/"+head)
    require(data["sha"]==head,"Wrong prior Git commit")
    node=api("git/trees/"+data["tree"]["sha"]+"?recursive=1")
    require(node.get("truncated") is False and node["sha"]==data["tree"]["sha"],"Incomplete prior source tree")
    rows=[v for v in node["tree"] if v["type"]!="tree"]
    paths={v["path"]:(v["mode"],v["type"],v["sha"]) for v in rows}
    require(len(rows)==len(paths),"Ambiguous prior tree")
    return paths


def require_log(log, marker):
    # Match the exact genuine emitted environment or result line, not arbitrary prose or traceback source.
    found=[line for line in log.splitlines() if re.sub(r"^\d{4}-\d\d-\d\dT\S+Z?\s+","",line).strip()==marker]
    require(len(found)==1,"Exact prior execution log evidence missing: "+marker)


def validate_prior_rows(rows):
    require(len(rows)==13 and all(isinstance(r,dict) and "origin" not in r and "check" in r for r in rows),
            "Wrong phase boundary or ambiguous source rows")
    required=[]
    for s,role in ((PHONE,"phone"),(TV,"TV"),(TABLET,"tablet AVD")):
        old=one(rows,"baseline-ui",device=s,vc=80)
        new=one(rows,"preserved-install",device=s,vc=81)
        require(old["uid"]==new["uid"] and isinstance(new["uid"],str) and new["uid"].isdigit() and
                old["first"]==new["first"] and bool(new["first"]),"No same-install state")
        view=one(rows,"main-layout",device=s,formFactor=role,embeddedQr=s==TV,
                 headings=["Сохранённые устройства","Устройства рядом","Недавние файлы"])
        required.extend([old,new,view])
    share=one(rows,"baseline-ordinary-share",device=PHONE,chooserReachedProduction=True,recipientHeadingVisible=False)
    n,size,digest=fixture("fa81-old-tv.bin")
    received=one(rows,"read-granted-received-file",device=TV,vc=80,name=n,sha256=digest,bytes=size,method=METHOD)
    require(isinstance(received.get("readerUid"),str) and received["readerUid"].isdigit() and
            received["readerUid"] != one(rows,"baseline-ui",device=TV)["uid"],"No independent baseline reader UID")
    baseline=one(rows,"baseline-file-on-signed-32",fixtureOnly="local ADB forwarded pinned receiver, not Wi-Fi",
                 proof=[[n,size,digest]],measuredVc=80,oracle="actual old signed UI, received ACTION_VIEW read grant")
    journal=one(rows,"recent-file",device=TV,direction="Получено",name=n)
    required.extend([share,received,baseline,journal])
    require(len(required)==len(rows) and all(row in required for row in rows),"Unexpected later/unproved observation")
    return rows


def prior_origin():
    return dict(kind="imported-device-proof",run=PRIOR_RUN,job=PRIOR_JOB,attempt=1,head=PRIOR_SHA,
                artifact=PRIOR_ARTIFACT,archive_sha256=PRIOR_ZIP,overall_conclusion="failure")


def verify_prior(api, download, joblog):
    """Read immutable metadata, old source, genuine log and artifact; return exact 13 observed rows."""
    require(api("")["id"]==REPO_ID,"Wrong repository")
    ref=api("git/ref/tags/"+PRIOR_TAG)
    require(ref["ref"]=="refs/tags/"+PRIOR_TAG and ref["object"]["sha"]==PRIOR_SHA and
            ref["object"]["type"]=="commit","Prior exact tag no longer pinned")
    before,after=tree(api,PRODUCT),tree(api,PRIOR_SHA)
    diff={p for p in before.keys()|after.keys() if before.get(p)!=after.get(p)}
    require(diff==EXACT_PRIOR_PATHS and all(after[p][1]=="blob" and after[p][0] in ("100644","100755") for p in diff),
            "Prior differs in unreviewed application/build inputs")
    run=api(f"actions/runs/{PRIOR_RUN}")
    require(run["id"]==PRIOR_RUN and run["head_sha"]==PRIOR_SHA and run["head_branch"]==PRIOR_TAG and
            run["event"]=="workflow_dispatch" and run["path"].split("@",1)[0]==".github/workflows/transfer-validation.yml" and
            run["run_attempt"]==1 and run["status"]=="completed" and run["conclusion"]=="failure" and
            run["repository"]["id"]==REPO_ID==(run.get("head_repository") or {}).get("id"),
            "Prior run is not the fixed partially failed run")
    job=api(f"actions/jobs/{PRIOR_JOB}")
    require(job["id"]==PRIOR_JOB and job["run_id"]==PRIOR_RUN and job["run_attempt"]==1 and
            job["name"]=="exact-signed-01333" and job["status"]=="completed" and job["conclusion"]=="failure",
            "Wrong prior hosted full job")
    for step,conclusion in (("Verify both immutable signed artifacts, package, cert and versions","success"),
            ("Preflight the complete hosted harness before installing AVD images","success"),
            ("Signed installed update and scoped device checks","failure"),("Run actions/upload-artifact@v4","success")):
        hits=[s for s in job["steps"] if s["name"]==step]
        require(len(hits)==1 and hits[0]["status"]=="completed" and hits[0]["conclusion"]==conclusion,
                "Unexpected prior step outcome: "+step)
    # The earlier failing run never copied identity.json from its private runner temp.
    # Prove provenance via the exact immutable workflow, the successful signature step,
    # its actual input logs and the independently checked original artifact, not invented JSON.
    text=joblog(PRIOR_JOB).decode(errors="replace")
    for marker in (f"SIGNED_SOURCE: {PRODUCT}",f"SIGNED_RUN: {SIGNED_RUN}",
                   f"SIGNED_ARTIFACT: {SIGNED_ARTIFACT}",f"APK_SHA256: {SIGNED_SHA}",
                   "Verified official .32 and source-bound .33; same release certificate; no new manifest permissions",
                   "FILES81_MOBILE_ONLY: false",PRIOR_FAILURE):
        require_log(text,marker)
    a=api(f"actions/artifacts/{PRIOR_ARTIFACT}"); w=a["workflow_run"]
    require(a["id"]==PRIOR_ARTIFACT and a["name"]=="signed-01333-device-evidence" and
            a.get("expired") is False and 0<a["size_in_bytes"]<=1024*1024 and a["digest"]=="sha256:"+PRIOR_ZIP and
            w["id"]==PRIOR_RUN and w["head_sha"]==PRIOR_SHA and w["head_branch"]==PRIOR_TAG and
            w["repository_id"]==REPO_ID==w["head_repository_id"],"Wrong prior immutable device artifact")
    raw=download(PRIOR_ARTIFACT)
    require(0<len(raw)<=1024*1024 and sha256(raw)==PRIOR_ZIP,"Prior device archive hash differs")
    with zipfile.ZipFile(io.BytesIO(raw)) as z:
        names=sorted(x.filename for x in z.infolist())
        require(names==["checks.jsonl","scope.txt"] and all(0<x.file_size<32768 for x in z.infolist()),
                "Unexpected prior artifact files")
        checks_raw=z.read("checks.jsonl"); scope=z.read("scope.txt").decode()
    require("PASS:" not in scope and "PHONE/TABLET ONLY" not in scope and
            "tv=system-images;android-30;android-tv;x86" in scope.splitlines(),"Incorrect prior incomplete scope")
    rows=validate_prior_rows([json.loads(l) for l in checks_raw.decode().splitlines()])
    phase=dict(origin=prior_origin(), original_failure=PRIOR_FAILURE, original_checks_sha256=sha256(checks_raw),
               rows=len(rows), signed_source=PRODUCT,signed_run=SIGNED_RUN,signed_artifact=SIGNED_ARTIFACT,
               apk_sha256=SIGNED_SHA,scope_text=scope,provenance="actual prior immutable source, failed full job log, passed signature step and exact partial evidence")
    return [dict(row,origin=prior_origin()) for row in rows],phase


def command(path,maximum):
    raw=subprocess.check_output(["gh","api","--method","GET","repos/"+REPO+("/"+path if path else "")],timeout=180)
    require(0<len(raw)<=maximum,"GitHub read out of bounded scope")
    return raw


def api(path):
    return json.loads(command(path,4*1024*1024))


def download(artifact):
    return command(f"actions/artifacts/{artifact}/zip",1024*1024)


def joblog(job):
    require(job==PRIOR_JOB, "Unexpected prior job")
    # Read the official bounded ZIP as binary data. Never print raw terminal/control sequences.
    logzip=command(f"actions/runs/{PRIOR_RUN}/attempts/1/logs",4*1024*1024)
    with zipfile.ZipFile(io.BytesIO(logzip)) as z:
        matches=[v for v in z.infolist() if v.filename=="1_exact-signed-01333.txt"]
        require(len(matches)==1 and 0<matches[0].file_size<4*1024*1024,"Missing exact named prior job log")
        data=z.read(matches[0])
    return re.sub(rb"\x1b\[[0-?]*[ -/]*[@-~]",b"",data)


def main():
    require(os.environ.get("GITHUB_ACTIONS")=="true" and os.environ.get("RUNNER_ENVIRONMENT")=="github-hosted" and
            os.environ.get("GITHUB_REPOSITORY")==REPO and bool(os.environ.get("GH_TOKEN")),
            "Import is restricted to authenticated GitHub-hosted CI")
    current_sha=os.environ["GITHUB_SHA"];current_run=int(os.environ["GITHUB_RUN_ID"]);attempt=int(os.environ["GITHUB_RUN_ATTEMPT"])
    require(re.fullmatch(r"[a-f0-9]{40}",current_sha) and current_sha not in (PRODUCT,PRIOR_SHA) and
            current_run>0 and current_run!=PRIOR_RUN and attempt>0,"Not a new current QA phase")
    identity=json.loads((Path(os.environ["RUNNER_TEMP"])/"files81/identity.json").read_text())
    validate_identity(identity)  # independently verified in this runner by artifacts.py
    rows,phase=verify_prior(api,download,joblog)
    out=Path("files81-evidence");out.mkdir(exist_ok=True)
    require(not (out/"checks.jsonl").exists() and not (out/"artifacts.json").exists(),
            "Evidence phase is already populated; refusing duplicate or overwriting data")
    with (out/"checks.jsonl").open("x") as f:
        for row in rows:f.write(json.dumps(row,ensure_ascii=False)+"\n")
    with (out/"artifacts.json").open("x") as f:
        json.dump({"schema":1,"prior_device_phase":phase,"current_phase":{
            "head":current_sha,"run":current_run,"attempt":attempt,"scope":"new network and mutual trust; no inherited result"}},
            f,ensure_ascii=False)
    print("Imported exactly 13 proven earlier device rows; prior full run FAILED discovery. Current network acceptance is still pending.")


if __name__=="__main__":
    main()
