import hashlib
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import os
import importlib.util
import zipfile

from nexus_release_version import PROTECTED_RELEASES, protected_identity, universal_apk_name
from promote_signed_candidate import (
    APK, CANDIDATE_BRANCH, CODE, VERSION, check_artifact, marker_for_head,
    successful_run, validate_archive, verify_qa,
)


class PromotionTests(unittest.TestCase):
    head = "1" * 40
    digest = "2" * 64
    repo = 112233

    def test_debug_inspection_leaves_dist_for_release_owner(self):
        # The protected resolver refuses pre-existing dist by design. Debug
        # inspection must create only its own output, while ordinary signing
        # still creates and populates an initially absent release directory.
        repo = Path(__file__).resolve().parents[1]
        workflow = (repo / ".github/workflows/android.yml").read_text()
        inspect = workflow.split("      - name: Inspect APK\n", 1)[1].split("\n      - name:", 1)[0]
        mkdirs = [line.strip() for line in inspect.splitlines() if line.strip().startswith("mkdir ")]
        self.assertEqual(mkdirs, ["mkdir -p debug-dist"],
                         "Debug inspection must leave protected dist absent")
        self.assertLess(workflow.index("      - name: Inspect APK"),
                        workflow.index("      - name: Resolve exact signed Nexus candidate"))
        builder = (repo / "tools/build_signed_release.sh").read_text()
        self.assertIn('--output-dir "${RELEASE_OUTPUT_DIR:-dist}"', builder)
        import release_signing as signer
        # Exercise the actual filesystem ownership of publish_outputs independently
        # of its separately tested signature inspector; no real key/APK is used here.
        with tempfile.TemporaryDirectory() as d:
            root = Path(d)
            source = root / "release"
            source.mkdir()
            payload = b"ordinary signed output directory unit fixture"
            (source / "app-universal-release.apk").write_bytes(payload)
            dist = root / "dist"
            self.assertFalse(dist.exists())
            certificate = "3" * 64
            digest = hashlib.sha256(payload).hexdigest()
            identity = dict(package="io.personal.filemanager", version_code=CODE,
                            version_name=VERSION, certificate_sha256=certificate,
                            sha256=digest, signature_verified=True, debuggable=False,
                            zipalign_16k=True)
            with patch.object(signer, "build_tools", return_value=Path("/fixture-tools")), \
                    patch.object(signer, "inspect", return_value=identity.copy()) as inspected:
                signer.publish_outputs(source, dist, certificate)
            inspected.assert_called_once()
            self.assertEqual((dist / APK).read_bytes(), payload)
            self.assertEqual(json.loads((dist / "RELEASE_IDENTITY.json").read_text()),
                             [dict(identity, file=APK, abi="universal")])
            self.assertEqual((dist / "SHA256SUMS.txt").read_text(), f"{digest}  {APK}\n")

    def test_exact_single_immutable_marker(self):
        tag = f"nexus-qa-12-34-{self.digest}"
        self.assertEqual(marker_for_head(self.head, f"{self.head}\trefs/tags/{tag}\n"),
                         (tag, 12, 34, self.digest))
        line = f"{self.head}\trefs/tags/{tag}\n"
        for refs in ("", line + line, line.replace(self.head, "0" * 40),
                     line.replace(self.digest, "not-a-hash")):
            with self.subTest(refs=refs), self.assertRaises(ValueError):
                marker_for_head(self.head, refs)

    def test_build_provenance(self):
        run = dict(head_sha=self.head, head_branch=CANDIDATE_BRANCH,
                   path=".github/workflows/android.yml", event="push",
                   repository={"id": self.repo}, head_repository={"id": self.repo},
                   status="completed", conclusion="success")
        def valid(value):
            return successful_run(value, self.repo, self.head, CANDIDATE_BRANCH,
                                  ".github/workflows/android.yml")
        self.assertTrue(valid(run))
        for key, value in (("conclusion", "failure"), ("head_sha", "0" * 40),
                           ("head_branch", "main"), ("event", "pull_request"),
                           ("head_repository", {"id": 9}), ("path", "other.yml")):
            with self.subTest(key=key):
                self.assertFalse(valid(dict(run, **{key: value})))

    def test_artifact_provenance(self):
        run = dict(id=12, head_sha=self.head, repository_id=self.repo,
                   head_repository_id=self.repo, head_branch=CANDIDATE_BRANCH)
        artifact = dict(id=34, expired=False, size_in_bytes=100, workflow_run=run)
        check_artifact(artifact, self.repo, 12, self.head, 34)
        for changed in (dict(artifact, id=35), dict(artifact, expired=True),
                        dict(artifact, workflow_run=dict(run, id=13)),
                        dict(artifact, workflow_run=dict(run, head_sha="0" * 40))):
            with self.assertRaises(ValueError):
                check_artifact(changed, self.repo, 12, self.head, 34)

    def test_required_qa_matrix(self):
        tag = f"nexus-qa-12-34-{self.digest}"
        run = dict(id=42, run_attempt=1, head_sha=self.head, head_branch=tag,
                   path=".github/workflows/nexus-visual.yml", event="push",
                   repository={"id": self.repo}, head_repository={"id": self.repo},
                   status="completed", conclusion="success")
        roles = ["phone", "tablet", "tv"]
        jobs = [dict(name=f"visual ({role})", status="completed", conclusion="success")
                for role in roles]
        artifacts = [dict(name=f"Nexus-Fluid-{role}-{self.head}", expired=False) for role in roles]

        def api(path):
            if path.startswith("actions/runs?"):
                return {"workflow_runs": [run]}
            if "/jobs?" in path:
                return {"jobs": jobs}
            return {"artifacts": artifacts}

        self.assertEqual(verify_qa(api, self.repo, self.head, tag), 42)
        jobs[2]["conclusion"] = "skipped"
        with self.assertRaises(ValueError):
            verify_qa(api, self.repo, self.head, tag)
        jobs[2]["conclusion"] = "success"
        artifacts[1]["expired"] = True
        with self.assertRaises(ValueError):
            verify_qa(api, self.repo, self.head, tag)

    def test_archive_uses_exact_bytes_and_inspects_real_identity(self):
        payload = b"fixture: opaque signed APK bytes"
        digest = hashlib.sha256(payload).hexdigest()
        cert = "3" * 64
        identity = dict(package="io.personal.filemanager", version_code=CODE,
                        version_name=VERSION, certificate_sha256=cert, sha256=digest,
                        signature_verified=True, debuggable=False, zipalign_16k=True)
        record = dict(identity, file=APK, abi="universal")

        def fixture(path, body):
            with zipfile.ZipFile(path, "w") as z:
                z.writestr("RELEASE_IDENTITY.json", json.dumps([record]))
                z.writestr("SHA256SUMS.txt", f"{digest}  {APK}\n")
                z.writestr(APK, body)

        with tempfile.TemporaryDirectory() as d:
            root = Path(d)
            archive = root / "candidate.zip"
            target = root / "dist"
            fixture(archive, payload)
            validate_archive(archive, target, digest, cert, lambda _: identity)
            self.assertEqual((target / APK).read_bytes(), payload)
            with self.assertRaises(ValueError):
                validate_archive(archive, target, digest, cert, lambda _: identity)
            invalid = root / "invalid"
            with self.assertRaises(ValueError):
                validate_archive(archive, invalid, digest, cert,
                                 lambda _: dict(identity, debuggable=True))
            self.assertFalse(invalid.exists())
            fixture(archive, b"different fixture")
            with self.assertRaises(ValueError):
                validate_archive(archive, invalid, digest, cert, lambda _: identity)
            self.assertFalse(invalid.exists())


    def test_both_protected_release_versions_never_fall_through(self):
        import promote_signed_candidate as p
        for code,name in PROTECTED_RELEASES.items():
            source=f'val appVersionCode = {code}\nval appVersionName = "{name}"\n'
            self.assertEqual(protected_identity(source),(code,name))
            with self.assertRaises(ValueError):
                protected_identity(source.replace(name,"0.0.0"))
            with self.assertRaises(ValueError):
                protected_identity(source+source)
            env={"GITHUB_REF":p.PRODUCTION,"GITHUB_EVENT_NAME":"push","HAS_RELEASE_KEY":"true","GITHUB_SHA":self.head}
            # Runtime dispatch must reach the exact tag gate for BOTH identities,
            # and missing tag must fail instead of allowing an ordinary rebuild.
            with patch.object(p.Path,"read_text",return_value=source), patch.dict(os.environ,env,clear=False), patch.object(p,"command",side_effect=[self.head.encode()+b"\n",b""]):
                with self.assertRaisesRegex(ValueError,"exactly one QA pin"):
                    p.main()
        self.assertIsNone(protected_identity('val appVersionCode = 67\nval appVersionName = "0.13.19"\n'))

    def test_archive_strict_for_historical_and_new_protected_identity(self):
        payload=b"synthetic release identity unit fixture"
        digest=hashlib.sha256(payload).hexdigest();cert="3"*64
        with tempfile.TemporaryDirectory() as d:
            root=Path(d)
            for code,name in PROTECTED_RELEASES.items():
                other=69 if code==68 else 68
                apk=universal_apk_name(code,name)
                identity=dict(package="io.personal.filemanager",version_code=code,version_name=name,certificate_sha256=cert,sha256=digest,signature_verified=True,debuggable=False,zipalign_16k=True)
                archive=root/f"{code}.zip"
                with zipfile.ZipFile(archive,"w") as z:
                    z.writestr("RELEASE_IDENTITY.json",json.dumps([dict(identity,file=apk,abi="universal")]))
                    z.writestr("SHA256SUMS.txt",f"{digest}  {apk}\n")
                    z.writestr(apk,payload)
                target=root/f"ok-{code}"
                validate_archive(archive,target,digest,cert,lambda _:identity,version_code=code,version_name=name)
                self.assertEqual((target/apk).read_bytes(),payload)
                with self.assertRaises(ValueError):
                    validate_archive(archive,root/f"wrong-{code}",digest,cert,lambda _:identity,version_code=other,version_name=PROTECTED_RELEASES[other])
                self.assertFalse((root/f"wrong-{code}").exists())

    def test_v78_revision_marker_requires_exact_head_and_keeps_old_grammar(self):
        old = f"nexus-qa-1-2-{self.digest}"
        new = old + "-r" + self.head
        row = lambda name: self.head + "\trefs/tags/" + name
        self.assertEqual(marker_for_head(self.head,row(new),revision_pin=True),(new,1,2,self.digest))
        for bad in [old,old+"-r"+"0"*40,new+"x"]:
            with self.assertRaises(ValueError):
                marker_for_head(self.head,row(bad),revision_pin=True)
        with self.assertRaises(ValueError):
            marker_for_head(self.head,row(new))
        with self.assertRaises(ValueError):
            marker_for_head(self.head,row(old)+"\n"+row(new),revision_pin=True)

    def test_v78_rejects_wrong_pins_before_github_access(self):
        import v78_provenance as v
        for run, art, digest in [(v.RUN+1,v.ARTIFACT,v.DIGEST),(v.RUN,v.ARTIFACT+1,v.DIGEST),(v.RUN,v.ARTIFACT,"0"*64)]:
            with self.assertRaisesRegex(ValueError,"Unexpected vc78 producer or bytes"):
                v.verify(lambda _: self.fail("untrusted producer reached API"),self.head,run,art,digest)

    def test_candidate_archive_version_is_pinned_to_checkout_not_manifest(self):
        file=Path(__file__).resolve().parent/"nexus-qa"/"candidate.py"
        spec=importlib.util.spec_from_file_location("nexus_candidate_unit",file)
        probe=importlib.util.module_from_spec(spec);spec.loader.exec_module(probe)
        payload=b"synthetic opaque APK candidate test"
        digest=hashlib.sha256(payload).hexdigest()
        with tempfile.TemporaryDirectory() as d:
            root=Path(d)
            for code,name in PROTECTED_RELEASES.items():
                apk=universal_apk_name(code,name);other=69 if code==68 else 68
                row=dict(abi="universal",package="io.personal.filemanager",version_code=code,version_name=name,certificate_sha256=probe.EXPECTED_CERT,sha256=digest,signature_verified=True,debuggable=False,zipalign_16k=True,file=apk)
                src=root/f"qa-{code}.zip"
                with zipfile.ZipFile(src,"w") as z:
                    z.writestr("RELEASE_IDENTITY.json",json.dumps([row]));z.writestr(apk,payload)
                with patch.object(probe,"checkout_identity",return_value=(code,name)), patch.object(probe,"inspect_apk") as inspect:
                    dst=root/f"good-{code}.apk";probe.extract_candidate(src,dst,digest)
                    inspect.assert_called_once_with(dst,code,name,digest)
                with patch.object(probe,"checkout_identity",return_value=(other,PROTECTED_RELEASES[other])), patch.object(probe,"inspect_apk") as inspect:
                    with self.assertRaises(AssertionError):
                        probe.extract_candidate(src,root/f"bad-{code}.apk",digest)
                    inspect.assert_not_called()
            checkout = root / "app" / "build.gradle.kts"
            checkout.parent.mkdir()
            with patch.object(probe, "__file__", str(root / "tools/nexus-qa/candidate.py")):
                checkout.write_text('val appVersionCode = 78\nval appVersionName = "0.13.30"\n')
                self.assertEqual(probe.checkout_identity(), (78, "0.13.30"))
                checkout.write_text('val appVersionCode = 79\nval appVersionName = "0.13.31"\n')
                with self.assertRaisesRegex(ValueError, "explicitly protected Nexus checkout"):
                    probe.checkout_identity()


if __name__ == "__main__":
    unittest.main()
