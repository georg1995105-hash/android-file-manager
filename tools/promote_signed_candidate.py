#!/usr/bin/env python3
"""Carry one independently accepted signed Nexus candidate into the existing OTA gates."""
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import zipfile

from release_signing import build_tools, inspect, pinned_certificate
from nexus_release_version import CURRENT_CODE, CURRENT_VERSION, protected_identity, universal_apk_name

PRODUCTION = "refs/heads/feature/compact-create-files-20261110"
CANDIDATE_BRANCH = "ui/nexus-fluid-20261225"
VERSION = CURRENT_VERSION
CODE = CURRENT_CODE
MARKER = re.compile(r"nexus-qa-([1-9][0-9]*)-([1-9][0-9]*)-([a-f0-9]{64})")
CERTIFICATE_FILE = Path("tools/release-signing.sha256")
APK = universal_apk_name(CODE, VERSION)
MAX_ARCHIVE = 200 * 1024 * 1024


def require(condition, message):
    if not condition:
        raise ValueError(message)


def command(args):
    p = subprocess.run(args, capture_output=True, timeout=60, check=False)
    require(p.returncode == 0, f"{args[0]} could not read authenticated release metadata")
    return p.stdout


def marker_for_head(head, refs, *, revision_pin=False):
    names = []
    for line in refs.splitlines():
        sha, tag = line.split("\t")
        if sha == head and tag.startswith("refs/tags/nexus-qa-"):
            names.append(tag.removeprefix("refs/tags/"))
    require(len(names) == 1, "Protected Nexus release requires exactly one QA pin on the exact source SHA")
    name = names[0]
    if revision_pin:
        suffix = "-r" + head
        require(bool(re.fullmatch(r"[a-f0-9]{40}",head)) and name.endswith(suffix),
                "vc78 QA revision tag must contain the complete checked-out release SHA")
        name = name[:-len(suffix)]
    match = MARKER.fullmatch(name)
    require(match is not None, "Invalid QA pin format")
    return names[0], int(match[1]), int(match[2]), match[3]


def successful_run(run, repo_id, head, branch, path):
    return (
        run.get("head_sha") == head
        and run.get("head_branch") in (branch, "refs/tags/" + branch)
        and run.get("path", "").split("@", 1)[0] == path
        and run.get("event") == "push"
        and run.get("repository", {}).get("id") == repo_id
        and (run.get("head_repository") or {}).get("id") == repo_id
        and run.get("status") == "completed"
        and run.get("conclusion") == "success"
    )


def pages(api, path, key):
    rows = []
    separator = "&" if "?" in path else "?"
    for page in range(1, 6):
        result = api(path + f"{separator}per_page=100&page={page}")
        values = result[key]
        rows.extend(values)
        if len(values) < 100:
            return rows
    raise ValueError("Too many results to identify an unambiguous QA run")


def verify_qa(api, repo_id, head, tag):
    path = ".github/workflows/nexus-visual.yml"
    runs = pages(api, f"actions/runs?head_sha={head}&event=push", "workflow_runs")
    matches = [
        r for r in runs
        if r.get("path", "").split("@", 1)[0] == path
        and r.get("head_branch") in (tag, "refs/tags/" + tag)
    ]
    require(len(matches) == 1, "Require a single QA workflow run for the exact tag")
    run = matches[0]
    require(successful_run(run, repo_id, head, tag, path), "Nexus acceptance did not succeed")
    run_id = int(run["id"])
    attempt = int(run["run_attempt"])
    jobs = pages(api, f"actions/runs/{run_id}/attempts/{attempt}/jobs", "jobs")
    expected = {"visual (phone)", "visual (tablet)", "visual (tv)"}
    require({j["name"] for j in jobs} == expected and len(jobs) == len(expected)
            and all(j["status"] == "completed" and j["conclusion"] == "success" for j in jobs),
            "Phone, tablet and TV acceptance must all succeed")
    evidence = pages(api, f"actions/runs/{run_id}/artifacts", "artifacts")
    for role in ("phone", "tablet", "tv"):
        name = f"Nexus-Fluid-{role}-{head}"
        items = [a for a in evidence if a["name"] == name and not a.get("expired")]
        require(len(items) == 1, f"Missing or ambiguous visual evidence: {role}")
    return run_id


def check_artifact(meta, repo_id, run_id, head, artifact_id):
    run = meta.get("workflow_run") or {}
    require(meta.get("id") == artifact_id and not meta.get("expired")
            and 0 < meta.get("size_in_bytes", 0) <= MAX_ARCHIVE,
            "Signed candidate artifact is missing, expired or oversized")
    require(run.get("id") == run_id and run.get("head_sha") == head
            and run.get("repository_id") == repo_id
            and run.get("head_repository_id") == repo_id
            and run.get("head_branch") == CANDIDATE_BRANCH,
            "Signed artifact is not linked to the exact candidate build")


def read_member(z, name, maximum):
    members = [x for x in z.infolist() if x.filename == name]
    require(len(members) == 1, f"Missing or duplicate signed artifact member: {name}")
    require(0 < members[0].file_size <= maximum, f"Invalid member size: {name}")
    return z.read(members[0])


def validate_archive(archive, target, digest, certificate, inspector, *, version_code=CODE, version_name=VERSION):
    """Trust only verified APK bytes, not self-declared archive metadata."""
    apk_name = universal_apk_name(version_code, version_name)
    require(not target.exists(), "A pre-existing dist cannot be silently replaced")
    with zipfile.ZipFile(archive) as z, tempfile.TemporaryDirectory(dir=target.parent) as tmp:
        tmp = Path(tmp)
        identity = read_member(z, "RELEASE_IDENTITY.json", 32 * 1024)
        checksums = read_member(z, "SHA256SUMS.txt", 32 * 1024)
        require(re.fullmatch(digest + r" [ *]" + re.escape(apk_name) + r"\n?", checksums.decode()),
                "Unexpected candidate checksum manifest")
        records = json.loads(identity)
        require(isinstance(records, list) and len(records) == 1 and isinstance(records[0], dict),
                "Expected one universal signed APK identity")
        r = records[0]
        expected = {"package": "io.personal.filemanager", "version_code": version_code,
                    "version_name": version_name, "certificate_sha256": certificate,
                    "sha256": digest, "signature_verified": True,
                    "debuggable": False, "zipalign_16k": True}
        require(all(r.get(k) == v for k, v in expected.items()) and r.get("file") == apk_name
                and r.get("abi") == "universal", "Signed identity does not match the release pin")
        apk = tmp / apk_name
        apk.write_bytes(read_member(z, apk_name, MAX_ARCHIVE))
        require(hashlib.sha256(apk.read_bytes()).hexdigest() == digest, "APK SHA-256 mismatch")
        checked = inspector(apk)
        require(all(checked.get(k) == v for k, v in expected.items()),
                "Actual APK failed the existing signature/package/version/zipalign checks")
        (tmp / "RELEASE_IDENTITY.json").write_bytes(identity)
        (tmp / "SHA256SUMS.txt").write_bytes(checksums)
        target.mkdir()
        for filename in (apk_name, "RELEASE_IDENTITY.json", "SHA256SUMS.txt"):
            shutil.move(str(tmp / filename), target / filename)


def main():
    # Every explicitly protected Nexus identity retains the strict exact-signed promotion gate.
    # No protected version may fall through to the ordinary builder.
    release = protected_identity(Path("app/build.gradle.kts").read_text())
    if release is None:
        return
    version_code, version_name = release
    require(os.environ.get("GITHUB_REF") == PRODUCTION and os.environ.get("GITHUB_EVENT_NAME") == "push",
            "Promotion is restricted to the established production source push")
    require(os.environ.get("HAS_RELEASE_KEY") == "true", "Release key configuration missing; refusing to skip old gates")
    sha = os.environ["GITHUB_SHA"]
    require(re.fullmatch(r"[a-f0-9]{40}", sha)
            and command(["git", "rev-parse", "HEAD"]).decode().strip() == sha,
            "Checkout does not match the production push SHA")
    tag, run_id, artifact_id, digest = marker_for_head(
        sha, command(["git", "ls-remote", "--tags", "--refs", "origin", "refs/tags/nexus-qa-*"]).decode(),
        revision_pin=(version_code == 78))
    repo = os.environ["GITHUB_REPOSITORY"]

    def api(path):
        url = f"repos/{repo}" + ("/" + path if path else "")
        return json.loads(command(["gh", "api", "--method", "GET", url]))

    repo_id = api("")["id"]
    if version_code == 78:
        from v78_provenance import verify
        meta = verify(api, sha, run_id, artifact_id, digest)
    else:
        run = api(f"actions/runs/{run_id}")
        require(successful_run(run, repo_id, sha, CANDIDATE_BRANCH, ".github/workflows/android.yml"),
                "Original signed build did not complete successfully on the pinned candidate SHA")
        meta = api(f"actions/artifacts/{artifact_id}")
        check_artifact(meta, repo_id, run_id, sha, artifact_id)
    qa_run = verify_qa(api, repo_id, sha, tag)
    # Download by immutable numeric artifact id, not a mutable filename or 'latest'.
    with tempfile.TemporaryDirectory(dir=os.environ["RUNNER_TEMP"]) as d:
        archive = Path(d) / "candidate.zip"
        with archive.open("wb") as out:
            subprocess.run(["gh", "api", "--method", "GET",
                            f"repos/{repo}/actions/artifacts/{artifact_id}/zip"],
                           stdout=out, check=True, timeout=180)
        require(0 < archive.stat().st_size <= MAX_ARCHIVE, "Invalid download size")
        if meta.get("digest"):
            require(meta["digest"] == "sha256:" + hashlib.sha256(archive.read_bytes()).hexdigest(),
                    "Signed artifact archive digest mismatch")
        certificate = pinned_certificate(CERTIFICATE_FILE)
        tools = build_tools()
        validate_archive(archive, Path("dist"), digest, certificate,
                         lambda p: inspect(p, certificate, tools), version_code=version_code, version_name=version_name)
    print(f"Accepted exact signed vc{version_code} SHA256={digest} from run {run_id}, "
          f"artifact {artifact_id}, QA {qa_run}, source {sha}")
    with open(os.environ["GITHUB_OUTPUT"], "a") as out:
        out.write("reuse=true\n")


if __name__ == "__main__":
    main()
