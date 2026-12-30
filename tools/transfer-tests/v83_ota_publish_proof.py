"""Resume already accepted v83 signed candidate; never assemble, sign, waive gates or publish itself."""
import hashlib
import io
import json
import os
from pathlib import Path
import re
import subprocess
import zipfile

REPO = "repos/georg1995105-hash/android-file-manager"
SOURCE = "515e8c25a6bae1307ae6464c8f1d69c671f9d84d"
OLD_SOURCE = "acc80cecbc37ca4c542efa9c7b2ef8ee9568fb30"
OLD_OTA = "76553be315f56c3aee0879be3a5b7cceefd6cadf"
CANDIDATE = "fix/files-transfer-01335-15821"
PROD = "feature/compact-create-files-20261110"
APK = "personal-file-manager-0.13.35-release-vc83-universal.apk"
OLD_APK = "personal-file-manager-0.13.32-release-vc80-universal.apk"
CERT = "d282ae0bb49c30bd848fcae3ae02533ff446a12ef7e3691863af53c4aa0ecda7"
APK_SHA = "5e6743cad47365ae6279abf65c0006e3d95ac2bbf7cb4db93be04f6190bfa41e"
OLD_SHA = "d06006941980904b41029a9f50b0da3167cdd5da2b44dc4f7cc9357f41ae8a46"
OWNER_PREVIOUS_SHA = "1c7b4f60dccb1b013f2f1857ee33e9fd3e9efb881965192269497112e229017f"

def need(condition, message):
    if not condition: raise RuntimeError(message)

def gh(path, raw=False):
    data = subprocess.check_output(["gh","api",REPO+"/"+path],timeout=90)
    return data if raw else json.loads(data)

def digest(data):
    return hashlib.sha256(data).hexdigest()

def ref(branch):
    return gh("git/ref/heads/"+branch)["object"]["sha"]

def check_run(rid, head, success=False):
    obj=gh("actions/runs/"+str(rid))
    need(obj["id"]==rid and obj["head_sha"]==head and obj["status"]=="completed", "Unaccepted run "+str(rid))
    if success: need(obj["conclusion"]=="success","Unsuccessful acceptance "+str(rid))
    return obj

def job(jid,rid,steps=()):
    obj=gh("actions/jobs/"+str(jid))
    need(obj["run_id"]==rid and obj["status"]=="completed" and obj["conclusion"]=="success","Unaccepted job "+str(jid))
    done={v["name"] for v in obj.get("steps",[]) if v["conclusion"]=="success"}
    need(set(steps)<=done,"Required build steps missing")
    return obj

def parent_is(head,source):
    need([v["sha"] for v in gh("git/commits/"+head)["parents"]]==[source],"QA source lineage mismatch")

def archive(aid,rid,head,expected_sha):
    meta=gh("actions/artifacts/"+str(aid))
    need(not meta["expired"] and meta["workflow_run"]["id"]==rid and meta["workflow_run"]["head_sha"]==head,"Artifact lineage mismatch "+str(aid))
    packed=gh("actions/artifacts/"+str(aid)+"/zip",True)
    need(digest(packed)==expected_sha==meta["digest"].removeprefix("sha256:"),"Archive digest mismatch "+str(aid))
    return zipfile.ZipFile(io.BytesIO(packed))

def read_suffix(z,suffix):
    names=[n for n in z.namelist() if n.endswith(suffix)]
    need(len(names)==1,"Exact evidence absent: "+suffix)
    return z.read(names[0]).decode()

def markers(text, expected, label):
    need(all(m in text for m in expected),"Missing actual proof "+label)

def test_pass(text,name):
    # Inspect the test-specific AndroidInstrumentation success code; never treat
    # another method's result or an overall partial QA run as this method's PASS.
    lines=text.splitlines()
    current=None
    for line in lines:
        if line.startswith("INSTRUMENTATION_STATUS: test="): current=line.split("=",1)[1]
        elif line=="INSTRUMENTATION_STATUS_CODE: 0" and current==name: return True
    return False

def verify():
    need(os.environ.get("GITHUB_ACTIONS")=="true" and os.environ.get("RUNNER_ENVIRONMENT")=="github-hosted","Hosted release resume only")
    need(ref(PROD)==OLD_SOURCE and ref(CANDIDATE)==SOURCE and ref("apk-downloads")==OLD_OTA,"Source or OTA changed; refusing stale release")
    live=json.loads(__import__("base64").b64decode(gh("contents/RELEASE_IDENTITY.json?ref=apk-downloads")["content"]))
    need(len(live)==1 and (live[0]["version_code"],live[0]["version_name"],live[0]["sha256"],live[0]["file"],live[0]["certificate_sha256"])==(80,"0.13.32",OLD_SHA,OLD_APK,CERT),"Unexpected live predecessor")
    need(gh("compare/"+OLD_SOURCE+"..."+SOURCE)["status"]=="ahead","Not a fast-forward candidate")
    running=gh("actions/runs?per_page=50")["workflow_runs"]
    this=os.environ.get("GITHUB_RUN_ID")
    need(not any(str(v["id"])!=this and v["status"]!="completed" and (v["head_branch"] in (PROD,"apk-downloads") or "resume exact signed ota" in v["name"].lower()) for v in running),"Competing release in progress")
    # Exact original unit/release build; previous device-helper failures were
    # resolved in independent accepted QA lanes, not mistaken for an overall PASS.
    build=52639147262
    raw=check_run(build,SOURCE)
    need(raw["head_branch"]==CANDIDATE and raw["event"]=="push","Unexpected original build")
    job(162896302934,build,("Unit tests and debug APK","Inspect APK","Release APK","Upload signed APK artifact"))
    z=archive(18194756856,build,SOURCE,"282d289fd80cd1576c308c14a8ffd4c40bedc9b70ad8fba7c10e48bfe0e8e9ab")
    identity=json.loads(z.read("RELEASE_IDENTITY.json")); need(len(identity)==1,"Invalid candidate identity")
    r=identity[0]
    need((r["package"],r["version_code"],r["version_name"],r["certificate_sha256"],r["sha256"],r["file"],r["abi"])==("io.personal.filemanager",83,"0.13.35",CERT,APK_SHA,APK,"universal"),"Signed identity mismatch")
    need(r["signature_verified"] and not r["debuggable"] and r["zipalign_16k"],"Original signing verification missing")
    b=z.read(APK); need(len(b)==6316643 and digest(b)==APK_SHA,"APK file mismatch")
    d=gh("releases/503265189"); asset=gh("releases/assets/968594797")
    need(d["draft"] and d["target_commitish"]==SOURCE and not d.get("published_at") and asset["digest"]=="sha256:"+APK_SHA and asset["size"]==len(b),"Private candidate differs")
    # Actual signed TV upgrade from the public predecessor and Android17 upgrade
    # from the owner-installed .33, both executed on the identical signed APK.
    sg=52648323100; sghead="5d1e149078fad0cd3e8ee8193c233e17bba94df4"
    check_run(sg,sghead,True); parent_is(sghead,SOURCE)
    job(162927089295,sg); job(162927089801,sg)
    phone=archive(18198453133,sg,sghead,"ea392fc29cdd7b8f6afca376718566f97e2f6beb6ad7cfa73956a7964f656e3c")
    tv=archive(18198770807,sg,sghead,"e557ff9e788bb5fba45c6fd7d466dd0b04282190c7ac78566b6b1e886e42401d")
    report=read_suffix(phone,"RELEASE_UPGRADE.json"); p=json.loads(report)
    need(p["result"]=="PASS" and p["same_uid"] and p["note_title_preserved"] and p["note_body_preserved"] and not p["uninstall_performed"] and not p["data_clear_performed"],"Native signed data preservation absent")
    for item,code,sha in ((p["previous"],81,OWNER_PREVIOUS_SHA),(p["next"],83,APK_SHA)):
        need(item["package"]=="io.personal.filemanager" and item["version_code"]==code and item["sha256"]==sha and item["certificate_sha256"]==CERT and item["signature_verified"] and not item["debuggable"] and item["zipalign_16k"], "Native proof identity differs")
    markers(read_suffix(tv,"tv-signed.txt"),["PASS: TV showed the QR directly, received after QR pairing and received after app restart without additional approval","PASS: verified signed candidate, upgraded vc80 -> vc83 without uninstall, same UID"],"TV from public predecessor")
    # Original .35 successful actual viewer phases, before the independently
    # diagnosed Kotlin-only fixture crashed. The replacement fixture then passed.
    sent=["missing-sent-returned","missing-received-returned",
          "sent-jpg-real-viewer-pixels-verified","sent-jpg-single-back-exact-journal-returned",
          "sent-mp4-real-viewer-pixels-verified","sent-mp4-single-back-exact-journal-returned",
          "rapid-double-open-two-clicks-dispatched","rapid-double-open-single-back-exact-journal-returned",
          "viewer-after-recreate-real-viewer-pixels-verified","viewer-after-recreate-single-back-exact-journal-returned"]
    for aid,sha,mode in ((18195600599,"e40731630c33ae0bb6996b361a033e1cae7adfefc0e49224ac59b577452d9ed6","phone"),(18194619933,"f6191e0daf7d99d7c01760340ca80f00ed8ffbaeb45ae8c89d7828be866887a4","tv")):
        a=archive(aid,build,SOURCE,sha)
        markers(read_suffix(a,mode+"-logcat.txt"),sent,mode+" real media/lifecycle")
    last=52650690014; lasthead="4a2747030bab02c8059cdbff0d546de5701a4446"
    check_run(last,lasthead,True);parent_is(lasthead,SOURCE)
    job(162934987750,last);job(162936672541,last);job(162936672667,last)
    remaining=["sent-bin-independent-view-grant-bytes-verified","received-bin-independent-view-grant-bytes-verified","HISTORY_FIXTURE_VIEW exact read grant verified","received-jpg-real-viewer-pixels-verified","received-mp4-real-viewer-pixels-verified","received-jpg-single-back-exact-journal-returned","received-mp4-single-back-exact-journal-returned","remaining-only-persisted-history-verified"]
    for aid,sha,mode in ((18198753116,"33ffe41b00696f47b4b3c461c07197cc06bc0d213134cf2258dee3d4e7b92b38","phone"),(18198673736,"af14a2c0aac4d0a687008f060bc560eb8c4432abae2b644ee9ce45aef673bd13","tv")):
        a=archive(aid,last,lasthead,sha)
        log=read_suffix(a,mode+"-logcat.txt")
        markers(log,remaining,mode+" remaining independent file/media")
        need("HISTORY_V82_FAILURE" not in log and "OK (1 test)" in read_suffix(a,mode+"-instrumentation.txt"),"Remaining native run failed")
    # Migration and legacy TLS method PASS belong to .34; those product inputs
    # must be unchanged in .35 before their exact proof may be reused.
    b34="b58c9a8fa0845350bae5efd21d0429d0b641f88a"; parent_is(SOURCE,b34)
    for path in ("app/src/main/java/io/personal/filemanager/data/transfer/TransferHistory.kt","app/src/main/java/io/personal/filemanager/data/transfer/TransferClient.kt","app/src/main/java/io/personal/filemanager/data/transfer/TransferLanPath.kt","app/src/main/java/io/personal/filemanager/data/transfer/TransferManager.kt","app/src/main/java/io/personal/filemanager/data/transfer/LocalShareFiles.kt"):
        need(gh("contents/"+path+"?ref="+SOURCE)["sha"]==gh("contents/"+path+"?ref="+b34)["sha"],"Covered journal/LAN input changed "+path)
    legacy=52632672649; legacyhead="49f5fc2399855f439eee2d8237f830be6986e1f7"
    check_run(legacy,legacyhead);parent_is(legacyhead,b34)
    for aid,sha,mode in ((18192680487,"b4414b9f3e3143bb9e80851ebae97054943b4f260511bf0db1f3df1ebd876bb5","phone"),(18192212911,"0e536e7f053f92e4d8fd3e9c3fedaf0a8d7dfcf4cde8bc4c13b990e75337db51","tv")):
        a=archive(aid,legacy,legacyhead,sha); t=read_suffix(a,mode+"-instrumentation.txt")
        need(test_pass(t,"fortyTwoPersistedV81RowsSurviveReopenAndOneNewReceipt"),"Legacy journal method did not pass")
        if mode=="phone": need(test_pass(t,"movedKnownPeerAndLegacyWireRemainPinned"),"TLS pin method did not pass")
    dist=Path("dist");dist.mkdir(exist_ok=True)
    (dist/APK).write_bytes(b);(dist/"RELEASE_IDENTITY.json").write_bytes(z.read("RELEASE_IDENTITY.json"));(dist/"SHA256SUMS.txt").write_bytes(z.read("SHA256SUMS.txt"))
    # Carry the actual signed report, never a manufactured PASS.
    (dist/"RELEASE_UPGRADE.json").write_text(report)
    Path("accepted-v83-proof.json").write_text(json.dumps({"source":SOURCE,"apk_sha256":APK_SHA,"cert":CERT,"prior_public_source":OLD_SOURCE,"prior_ota_commit":OLD_OTA,"original_build":build,"signed_gate_run":sg,"remaining_ui_run":last,"legacy_methods_run":legacy,"physical_home_lan_confirmed":False,"owner_authorized_ota":True},indent=2)+"\n")
    print("PASS: actual original signed build, independent native gates, exact media/binary/legacy proofs; previous public baseline preserved")
if __name__=="__main__": verify()
