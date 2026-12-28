"""The explicit, immutable producer contract for the single approved vc78 release."""
import json
import os
import subprocess
import sys

PRODUCT = "2dda126d7e14ea617d401dce408176a84b3d6f36"
SIGNED_HEAD = "272f7f5cc6137f308e8786f9e9ed8b78d3f61caf"
RUN, ARTIFACT = 52282009123, 18044428690
DIGEST = "208f6d213e0f138c5b6ecf1ad6ab302dce6ab3c0aa5969f5169472d8ad186df4"
ARCHIVE = "0b88a2a8dfc9b8ffa989bf7490d0a69ceca7ebd323a795ae47058f640721cc46"
REPO = "georg1995105-hash/android-file-manager"
REPO_ID = 1432887537
RELEASE_ONLY = {".github/workflows/nexus-visual.yml", "tools/promote_signed_candidate.py",
                "tools/nexus_release_version.py", "tools/test_promote_signed_candidate.py",
                "tools/v78_provenance.py", "tools/nexus-qa/visual.py", "tools/nexus-qa/transfer_probe.py", "tools/nexus-qa/extra_routes.py"}

def require(ok, message):
    if not ok:
        raise ValueError(message)

def verify(api, checkout, run_id, artifact_id, digest):
    require((run_id, artifact_id, digest) == (RUN, ARTIFACT, DIGEST), "Unexpected vc78 producer or bytes")
    require(api("")["id"] == REPO_ID, "Unexpected repository")
    def tree_pin(head, allowed, direct_child=False):
        # Compare actual complete trees, including modes/submodules; never accept truncated trees.
        base = api("git/commits/" + PRODUCT)
        target = api("git/commits/" + head)
        if direct_child:
            require([p["sha"] for p in target["parents"]] == [PRODUCT], "Release checkout must have original product as sole parent")
        def tree(commit):
            r = api("git/trees/" + commit["tree"]["sha"] + "?recursive=1")
            require(r.get("truncated") is False,"Incomplete source tree")
            return {i["path"]:(i["mode"],i["type"],i["sha"]) for i in r["tree"] if i["type"]!="tree"}
        b, t = tree(base),tree(target)
        require({p for p in set(b)|set(t) if b.get(p)!=t.get(p)} == allowed,"Non-attested source differences")
    tree_pin(checkout, RELEASE_ONLY, True)
    tree_pin(SIGNED_HEAD, {".github/workflows/transfer-v78-final.yml","tools/transfer-tests/v78-final-overlay.sh","tools/transfer-tests/v78-final-signed-focus.py"})
    proofs = [(RUN,SIGNED_HEAD,"deliver/transfer-v78-final-20261228","transfer-v78-final",[(ARTIFACT,"transfer-v78-signed-candidate",ARCHIVE),(18045341525,"transfer-v78-signed-tv-proof","9c648110a6c704e8cad508070721604c1fe6c039f550cfad19d76905f5eadaee")]),
              (52282553349,"268a7d3a0ff49aeace7ecc3bdaab440f1f2d491c","qa/transfer-v78-cancel-boundary","transfer-v78-cancel-boundary",[(18044792013,"transfer-v78-cancel-tv9-proof","5870964fe0d079155685003799baf6cd03cc6d7d7739b37de284ca1ecca68497")])]
    proofs.append((52283533853,"4d266a0071555c930e01d9eef0e85a8c47e96bef","deliver/transfer-v78-final-owner-20261228","transfer-v78-final-owner-draft",[(18046170327,"transfer-v78-delivery-proof","4c2b216a7bb8bc17254f6cdc659f98026f4fdd912e0148ddab93c62e94cec4ad")]))
    proofs.append((52271106998,"1dd68487effdb1dbe810457fa4e38cf4d9b485ab","qa/transfer-v78-legacy-consent-20261228","transfer-v78-legacy-proof",[(18040361473,"transfer-v78-legacy-tv9-evidence","98897fd9921610504247fdbd77b6cc0d6e842029a003f98d6092049eb14fbb63")]))
    for rid,sha,branch,wf,artifacts in proofs:
        r=api(f"actions/runs/{rid}")
        require(r["id"]==rid and r["head_sha"]==sha and r["head_branch"]==branch and r["path"]==f".github/workflows/{wf}.yml" and r["status"]=="completed" and r["conclusion"]=="success" and r["event"]=="push" and r["run_attempt"]==1 and r["repository"]["id"]==r["head_repository"]["id"]==REPO_ID, "Wrong or unsuccessful acceptance run")
        for aid,name,d in artifacts:
            a=api(f"actions/artifacts/{aid}"); w=a["workflow_run"]
            require(a["id"]==aid and a["name"]==name and a["digest"]=="sha256:"+d and not a["expired"] and 0<a["size_in_bytes"]<=200*1024*1024 and w["id"]==rid and w["head_sha"]==sha and w["head_branch"]==branch and w["repository_id"]==w["head_repository_id"]==REPO_ID,"Invalid vc78 artifact provenance")
    for jid,name,step in [(161684335224,"exact-signed-product","Build once with original protected release signing identity"),(161686828866,"signed-tv-upgrade",".29 to exact signed final .30, same UID and targeted signed remote selection and short OK")]:
        j=api(f"actions/jobs/{jid}")
        require(j["id"]==jid and j["run_id"]==RUN and j["run_attempt"]==1 and j["name"]==name and j["status"]=="completed" and j["conclusion"]=="success" and any(s["name"]==step and s["conclusion"]=="success" for s in j["steps"]),"Missing signed build or runtime proof")
    return api(f"actions/artifacts/{ARTIFACT}")


HIST_HEAD="e4bccbc5a220c18491772f49e12c4bd749d13f88"
HIST_RUN=52312009244
HISTORY={
 "phone":(161784703649,18057943284,"55e3e78183bdfb5af75a1c1456688427d7c03f6c1218b5868113f68c96ee0004"),
 "tv":(161784703242,18056453743,"6b3adb4c4de3b17d959aa4fea5dc76d56f5b0640ea4a07e7ab597895550ff9b1"),
 "tablet":(161784703593,18058038670,"121051e1d14ae574ff43121d2491aa8d3a6dc2f6c2a9a58da4a244311b754f42")}
def scoped_evidence(phase,role):
    import hashlib,io,zipfile,xml.etree.ElementTree as ET
    from pathlib import Path
    def api(rel):
        return json.loads(subprocess.check_output(["gh","api","repos/"+REPO+("/"+rel if rel else "")],timeout=45))
    require(os.environ["GITHUB_REPOSITORY"]==REPO and os.environ["GITHUB_REF_NAME"].endswith("-r"+os.environ["GITHUB_SHA"]),"Not the pinned QA revision")
    role_paths={"phone":["phone"],"tablet":["tablet-portrait","tablet-landscape"],"tv":["tv"]}[role]
    p=Path("nexus-evidence")/"prior-verification";p.mkdir(parents=True,exist_ok=True)
    job,aid,digest=HISTORY[role]
    base="nexus-qa-"+str(RUN)+"-"+str(ARTIFACT)+"-"+DIGEST+"-r"+HIST_HEAD
    r=api("actions/runs/"+str(HIST_RUN));j=api("actions/jobs/"+str(job));a=api("actions/artifacts/"+str(aid));w=a["workflow_run"]
    require(r["id"]==HIST_RUN and r["head_sha"]==HIST_HEAD and r["head_branch"]==base and r["path"]==".github/workflows/nexus-visual.yml" and r["run_attempt"]==1 and r["status"]=="completed" and r["conclusion"]=="failure" and r["event"]=="push" and r["repository"]["id"]==r["head_repository"]["id"]==REPO_ID,"Invalid historical acceptance run; never reinterpret its failure as success")
    expected_job="success" if role=="phone" else "failure"
    require(j["id"]==job and j["run_id"]==HIST_RUN and j["run_attempt"]==1 and j["name"]=="visual ("+role+")" and j["status"]=="completed" and j["conclusion"]==expected_job,"Unexpected recorded role")
    require(w["id"]==HIST_RUN and w["head_sha"]==HIST_HEAD and w["head_branch"]==base and w["repository_id"]==w["head_repository_id"]==REPO_ID and a["id"]==aid and not a["expired"] and a["digest"]=="sha256:"+digest and a["name"]=="Nexus-Fluid-"+role+"-"+HIST_HEAD and 0<a["size_in_bytes"]<90_000_000,"Unexpected historical role evidence")
    failures={"phone":{},"tablet":{"transfer_view":"Closing QR did not retain the actual idle receiving listener card"},"tv":{"extra_video_viewer":"No live interactive application window"}}[role]
    common=set("home_view nested_storage vault-secure-locked-entry settings_view links_view adb-binary-reference receiver-approved-exact-bytes receiver-browser-second-exact-bytes transfer_view extra_update_screen extra_tile_settings extra_tab_settings extra_fixture_install extra_file_actions extra_search extra_text_viewer extra_pdf_viewer extra_archive_viewer extra_apk_viewer extra_audio_viewer extra_photo_viewer extra_video_viewer extra_route_suite".split())
    expected=common|({"phone-primary-send-visible","immediate-file-picker","receiver-known-native-reconnect","verify_upgrade"} if role=="phone" else {"immediate-file-picker"} if role=="tablet" else {"tv-direct-picker-real-selection"})
    require(phase in ("prior","join"),"Unknown phase")
    for layout in role_paths:
        target=p/(layout+".json")
        if phase=="prior":
            if "z" not in locals():
                raw=subprocess.check_output(["gh","api","repos/"+REPO+"/actions/artifacts/"+str(aid)+"/zip"],timeout=120)
                require(len(raw)==a["size_in_bytes"] and hashlib.sha256(raw).hexdigest()==digest,"Historical archive bytes differ")
                z=zipfile.ZipFile(io.BytesIO(raw))
            m=json.loads(z.read(layout+"/manifest.json"))
            require(m["sourceSha"]==HIST_HEAD and m["apkSha256"]==DIGEST and m["device"]==layout and not m.get("diagnosticOnly") and m["deviceType"]=="Android emulator","Historical APK or role differs")
            rows=m["checks"]; checks={c["check"]:c for c in rows}
            require(len(rows)==len(checks) and set(checks)==expected and all(checks[k]["status"]==("fail" if k in failures else "pass") for k in expected) and all(t in checks[k]["error"] for k,t in failures.items()),"Different prior checks or unexpected failures")
            require(m["screens"] and m["contactSheets"],"No prior visual evidence")
            for screen in m["screens"]:
                n=screen["file"];require(n==Path(n).name and n.endswith(".png") and hashlib.sha256(z.read(layout+"/"+n)).hexdigest()==screen["sha256"],"Prior screenshot integrity mismatch")
            if role in ("tablet","tv"):
                name="failure-"+next(iter(failures))+".xml"
                xml=z.read(layout+"/"+name);root=ET.fromstring(xml)
                true_app=[n for n in root.iter("node") if n.get("package")=="io.personal.filemanager"]
                tags={n.get("resource-id") for n in true_app}; texts={n.get("text") for n in true_app}
                if role=="tv":require("tv-media-surface" in tags and "Назад" not in texts,"Expected original auto-hidden but real same-app surface")
                else:require({"transfer.mode.receive","transfer.mode.send"}<=tags and {"Полученные файлы","Принять","Отправить"}<=texts and "QR подключения" not in texts,"Expected actual idle wide transfer controls")
                (p/(layout+"-"+name)).write_bytes(xml)
            target.write_text(json.dumps({"run":HIST_RUN,"job":job,"artifact":aid,"digest":digest,"originalConclusion":expected_job,"originalFailedChecks":failures,"manifest":m},ensure_ascii=False))
        else:
            saved=json.loads(target.read_text()); m=saved["manifest"]
            require(saved["run"]==HIST_RUN and saved["job"]==job and saved["artifact"]==aid and saved["digest"]==digest and saved["originalFailedChecks"]==failures,"Missing prior proof")
            fresh=json.loads((Path("nexus-evidence")/layout/"manifest.json").read_text())
            require(fresh["sourceSha"]==os.environ["GITHUB_SHA"] and fresh["apkSha256"]==DIGEST and fresh["device"]==layout and fresh["screens"] and not fresh.get("diagnosticOnly"),"Mismatch in fresh runtime evidence")
            fresh_checks={c["check"] for c in fresh["checks"] if c["status"]=="pass"}
            require(all(c["status"]=="pass" for c in fresh["checks"]),"Failed live check")
            required={"home_view","verify_upgrade"} if role=="phone" else {"transfer_view","compact-live-listener-after-qr-close","receiver-approved-exact-bytes","receiver-browser-second-exact-bytes","receiver-stop-on-original-endpoint"} if role=="tablet" else {"extra_fixture_install","extra_video_viewer"}
            require(required<=fresh_checks and set(failures)<=fresh_checks,"Unresolved historical failure or incomplete current runtime")
            if role=="tv":
                proof=json.loads((Path("nexus-evidence")/layout/"extra-video-viewer-actual-state.json").read_text())
                require(proof["titleVisibleInPng"] and proof["pinnedVideoFrameVisible"] and proof["timeline"],"No fresh decoded frame, controls or loaded timeline")
            resumed={c["check"] for c in m["checks"] if c["status"]=="pass"}|fresh_checks
            require(expected<=resumed,"Incomplete per-scenario acceptance")
            (p/(layout+"-joined.json")).write_text(json.dumps({"apk":DIGEST,"previousRecordedFailures":failures,"sourceOfPreviousChecks":{"run":HIST_RUN,"job":job,"artifact":aid},"freshRun":os.environ["GITHUB_RUN_ID"],"freshChecks":sorted(fresh_checks),"allRequired":sorted(expected),"passed":True},ensure_ascii=False))
    if phase=="prior":
        with open(os.environ["GITHUB_ENV"],"a") as out:out.write("NEXUS_V78_SCOPED_QA=1\n")

def main():
    require(os.environ["GITHUB_REPOSITORY"]==REPO,"Unexpected repository")
    def api(p):
        return json.loads(subprocess.check_output(["gh","api","repos/"+REPO+("/"+p if p else "")],timeout=45))
    verify(api,os.environ["GITHUB_SHA"],int(sys.argv[1]),int(sys.argv[2]),sys.argv[3])
    print("Validated immutable signed vc78 producer, product, artifact and acceptance provenance")

if __name__=="__main__":
    if len(sys.argv)==3 and sys.argv[1] in ("prior","join"):
        scoped_evidence(sys.argv[1],sys.argv[2])
    else:
        main()
