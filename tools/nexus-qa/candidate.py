#!/usr/bin/env python3
"""Read just the known signed APK from an immutable artifact; never extract executable scripts."""
import hashlib, json, os, re, sys, zipfile, subprocess
from pathlib import Path
src,dst=map(Path,sys.argv[1:])
want=os.environ["NEXUS_APK_SHA"]
assert re.fullmatch(r"[a-f0-9]{64}",want)
with zipfile.ZipFile(src) as z:
    names=[i for i in z.infolist() if i.filename.rsplit("/",1)[-1]=="RELEASE_IDENTITY.json"]
    assert len(names)==1 and names[0].file_size<100_000, "Exactly one candidate manifest required"
    rows=json.loads(z.read(names[0])); row=next(i for i in rows if i["abi"]=="universal" and i["sha256"]==want)
    assert row["package"]=="io.personal.filemanager" and row["version_code"]==68 and row["version_name"]=="0.13.20"
    assert row["signature_verified"] and not row["debuggable"]
    assert row["certificate_sha256"].replace(":","").lower()=="d282ae0bb49c30bd848fcae3ae02533ff446a12ef7e3691863af53c4aa0ecda7"
    assert re.fullmatch(r'personal-file-manager-[0-9A-Za-z.]+-release-vc68-universal\.apk',row["file"])
    files=[i for i in z.infolist() if i.filename.rsplit("/",1)[-1]==row["file"]]
    assert len(files)==1 and 0<files[0].file_size<512*1024*1024
    h=hashlib.sha256()
    with z.open(files[0]) as source, dst.open("wb") as target:
        for chunk in iter(lambda:source.read(1<<20),b""):
            h.update(chunk);target.write(chunk)
    assert h.hexdigest()==want, "APK bytes differ from verified build/manifest"

tools_root=Path(os.environ["ANDROID_HOME"],"build-tools")
def ver(path):
    nums=re.search(r"^(\d+(?:\.\d+)*)",path.name)
    return tuple(map(int,nums.group(1).split("."))) if nums else (0,)
versions=sorted([p for p in tools_root.iterdir() if (p/"apksigner").is_file() and (p/"aapt2").is_file() and (p/"zipalign").is_file()],key=ver)
assert versions, "Required Android SDK signature, package and alignment tools are missing"
sdk=versions[-1]
def inspect(cmd):
    return subprocess.check_output([str(sdk/cmd[0]),*cmd[1:]],text=True,stderr=subprocess.STDOUT)
cert=inspect(["apksigner","verify","--verbose","--print-certs",str(dst)])
hashes=re.findall(r"^Signer #[0-9]+ certificate SHA-256 digest:\s*([0-9A-Fa-f]{64})\s*$",cert,re.M)
assert [v.lower() for v in hashes]==["d282ae0bb49c30bd848fcae3ae02533ff446a12ef7e3691863af53c4aa0ecda7"],"APK signature/sole signer differs from production"
badging=inspect(["aapt2","dump","badging",str(dst)])
package=next(l for l in badging.splitlines() if l.startswith("package:"))
assert "name='io.personal.filemanager'" in package and "versionCode='68'" in package and "versionName='0.13.20'" in package
assert not any(l.startswith("application-debuggable") for l in badging.splitlines())
subprocess.run([str(sdk/"zipalign"),"-c","-P","16","4",str(dst)],check=True)
print("Actual APK identity verified by apksigner, aapt2 and zipalign -P 16.")
