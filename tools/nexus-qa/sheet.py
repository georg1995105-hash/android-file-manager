#!/usr/bin/env python3
"""Build a labeled JPEG contact sheet from exact AVD PNGs using preinstalled JDK ImageIO."""
import argparse
import hashlib
import json
import struct
import subprocess
from pathlib import Path

PNG=b"\x89PNG\r\n\x1a\n"

def compose(entries, java_source):
    """entries: (label, PNG bytes, capture manifest record); returns actual contact-sheet JPEG."""
    assert 1<=len(entries)<=8
    frame=bytearray(struct.pack(">I",len(entries)))
    for label,png,record in entries:
        assert png[:8]==PNG, "Invalid source image: "+label
        assert hashlib.sha256(png).hexdigest()==record["sha256"], "Capture SHA changed: "+label
        assert struct.unpack(">II",png[16:24])==(record["width"],record["height"]), "Capture geometry changed: "+label
        data=label.encode("utf-8")
        frame+=struct.pack(">I",len(data))+data+struct.pack(">I",len(png))+png
    result=subprocess.run(["java","-Djava.awt.headless=true",str(java_source)],
        input=frame,stdout=subprocess.PIPE,check=True,timeout=45).stdout
    assert result[:2]==b"\xff\xd8" and result[-2:]==b"\xff\xd9", "Invalid generated JPEG"
    return result

def main():
    parser=argparse.ArgumentParser()
    parser.add_argument("base",type=Path)
    args=parser.parse_args()
    base=args.base
    java_source=Path(__file__).with_name("ComposeNexusSheet.java")
    for manifest in sorted(base.glob("*/manifest.json")):
        data=json.loads(manifest.read_text())
        shots=data["screens"]
        assert shots,"No captured screenshots in "+str(manifest)
        sheets=[]
        for off in range(0,len(shots),8):
            entries=[]
            for shot in shots[off:off+8]:
                path=manifest.parent/shot["file"]
                assert path.parent==manifest.parent and path.suffix==".png"
                entries.append((shot["name"],path.read_bytes(),shot))
            target=manifest.parent/("sheet-%02d.jpg"%(off//8+1))
            target.write_bytes(compose(entries,java_source)); sheets.append(target.name)
        data["contactSheets"]=sheets
        manifest.write_text(json.dumps(data,ensure_ascii=False,indent=2))
if __name__=="__main__":
    main()
