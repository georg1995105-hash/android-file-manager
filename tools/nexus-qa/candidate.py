#!/usr/bin/env python3
"""Verify the exact signed artifact without exporting keys or using manifest-only trust."""
import hashlib
import json
import os
import re
import struct
import subprocess
import sys
import zipfile
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from nexus_release_version import protected_identity, universal_apk_name

EXPECTED_CERT = "d282ae0bb49c30bd848fcae3ae02533ff446a12ef7e3691863af53c4aa0ecda7"

def build_tools():
    sdk_root=Path(os.environ["ANDROID_HOME"],"build-tools")
    # Match production selection, including rc version components.
    versions=[p for p in sdk_root.iterdir() if all((p/tool).is_file() for tool in ("apksigner","aapt2","zipalign"))]
    assert versions,"Android SDK signature, package and alignment tools are missing"
    version=max(versions,key=lambda p:tuple(map(int,re.findall(r"\d+",p.name))))
    print("Android SDK build tools",version.name)
    return version

def inspect_apk(apk,version_code,version_name,sha):
    apk=Path(apk)
    assert re.fullmatch(r"[a-f0-9]{64}",sha)
    assert hashlib.sha256(apk.read_bytes()).hexdigest()==sha,"Exact APK digest differs"
    sdk=build_tools()
    def inspect(args):
        # The verified tool exit status must be zero; no metadata-only or downgrade fallback.
        return subprocess.check_output([str(sdk/args[0]),*args[1:]],text=True,
            stderr=subprocess.STDOUT,env={**os.environ,"LC_ALL":"C.UTF-8","LANG":"C.UTF-8"})
    # CLI independently verifies every supported SDK from the declared minimum.
    # Same official apksig library as packaged with this SDK performs the
    # certificate count/hash check directly, without depending on stdout syntax.
    inspect(["apksigner","verify",str(apk)])
    jar=sdk/"lib"/"apksigner.jar"
    assert jar.is_file(), "Official SDK apksigner library missing"
    with zipfile.ZipFile(jar) as z:
        assert "com/android/apksig/ApkVerifier.class" in z.namelist(), "SDK CLI does not contain ApkVerifier"
    helper=Path(__file__).with_name("VerifyApkSigner.java")
    cmd=["java","-cp",str(jar),str(helper)]
    subprocess.run([*cmd,"--self-test"],check=True)
    subprocess.run([*cmd,str(apk),EXPECTED_CERT],check=True)
    # Retain exact diagnostic range verifier used by the production build.
    inspect(["apksigner","verify","--min-sdk-version","30",str(apk)])
    badging=inspect(["aapt2","dump","badging",str(apk)])
    package=next(l for l in badging.splitlines() if l.startswith("package:"))
    assert "name='io.personal.filemanager'" in package
    assert f"versionCode='{version_code}'" in package and f"versionName='{version_name}'" in package
    assert not any(l.startswith("application-debuggable") for l in badging.splitlines())
    subprocess.run([str(sdk/"zipalign"),"-c","-P","16","4",str(apk)],check=True)
    print("Actual APK identity verified by apksigner, aapt2 and zipalign -P 16.")

def checkout_identity():
    source=(Path(__file__).resolve().parents[2]/"app"/"build.gradle.kts").read_text()
    release=protected_identity(source)
    if release is None:
        raise ValueError("Candidate QA requires an explicitly protected Nexus checkout")
    return release


def extract_candidate(src,dst,want):
    # Version comes from this exact QA tag checkout, not from its downloaded manifest.
    version_code,version_name=checkout_identity()
    apk_name=universal_apk_name(version_code,version_name)
    assert re.fullmatch(r"[a-f0-9]{64}",want)
    with zipfile.ZipFile(src) as z:
        names=[i for i in z.infolist() if i.filename.rsplit("/",1)[-1]=="RELEASE_IDENTITY.json"]
        assert len(names)==1 and names[0].file_size<100000,"Exactly one manifest required"
        rows=json.loads(z.read(names[0]))
        assert isinstance(rows,list) and len(rows)==1 and isinstance(rows[0],dict)
        row=rows[0]
        assert row["abi"]=="universal" and row["sha256"]==want
        assert row["package"]=="io.personal.filemanager" and row["version_code"]==version_code and row["version_name"]==version_name
        assert row["signature_verified"] is True and row["debuggable"] is False and row["zipalign_16k"] is True
        assert row["certificate_sha256"].replace(":","").lower()==EXPECTED_CERT
        assert row["file"]==apk_name
        files=[i for i in z.infolist() if i.filename.rsplit("/",1)[-1]==row["file"]]
        assert len(files)==1 and 0<files[0].file_size<512*1024*1024
        h=hashlib.sha256()
        with z.open(files[0]) as source,Path(dst).open("wb") as target:
            for chunk in iter(lambda:source.read(1<<20),b""):
                h.update(chunk);target.write(chunk)
        assert h.hexdigest()==want
    inspect_apk(dst,version_code,version_name,want)

if __name__=="__main__":
    if len(sys.argv)==6 and sys.argv[1]=="--apk":
        inspect_apk(Path(sys.argv[2]),int(sys.argv[3]),sys.argv[4],sys.argv[5])
    elif len(sys.argv)==3:
        extract_candidate(Path(sys.argv[1]),Path(sys.argv[2]),os.environ["NEXUS_APK_SHA"])
    else:
        raise SystemExit("usage: candidate.py <artifact.zip> <apk> | --apk <apk> <versionCode> <versionName> <sha256>")
