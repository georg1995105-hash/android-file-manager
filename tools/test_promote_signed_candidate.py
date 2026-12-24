import hashlib
import json
from pathlib import Path
import tempfile
import unittest
import zipfile

from promote_signed_candidate import (
    APK, CANDIDATE_BRANCH, CODE, VERSION, check_artifact, marker_for_head,
    successful_run, validate_archive, verify_qa,
)


class PromotionTests(unittest.TestCase):
    head = "1" * 40
    digest = "2" * 64
    repo = 112233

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


if __name__ == "__main__":
    unittest.main()
