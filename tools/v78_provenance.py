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
                "tools/v78_provenance.py", "tools/nexus-qa/visual.py", "tools/nexus-qa/transfer_probe.py"}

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

def main():
    require(os.environ["GITHUB_REPOSITORY"]==REPO,"Unexpected repository")
    def api(p):
        return json.loads(subprocess.check_output(["gh","api","repos/"+REPO+("/"+p if p else "")],timeout=45))
    verify(api,os.environ["GITHUB_SHA"],int(sys.argv[1]),int(sys.argv[2]),sys.argv[3])
    print("Validated immutable signed vc78 producer, product, artifact and acceptance provenance")

if __name__=="__main__":
    main()
