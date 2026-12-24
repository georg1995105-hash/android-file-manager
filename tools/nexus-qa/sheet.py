#!/usr/bin/env python3
import json,shutil,subprocess,sys
from pathlib import Path
base=Path(sys.argv[1]); manifests=sorted(base.glob("*/manifest.json"))
for m in manifests:
    data=json.loads(m.read_text())
    source=[(m.parent/s["file"],s["name"]) for s in data["screens"]]
    # ImageMagick is preinstalled on standard Ubuntu GitHub-hosted runners.
    tool=shutil.which("magick") or shutil.which("montage")
    if not tool:raise SystemExit("Missing ImageMagick for actual-screen contact sheet")
    for off in range(0,len(source),8):
        args=[tool]+(["montage"] if Path(tool).name=="magick" else [])
        args+=["-background","#192633","-fill","white","-font","DejaVu-Sans","-pointsize","13"]
        for file,label in source[off:off+8]:args+=["-label",label,str(file)]
        target=m.parent/("sheet-%02d.jpg"%(off//8+1))
        args+=["-thumbnail","304x235","-tile","2x","-geometry","316x263+3+5","-quality","83",str(target)]
        subprocess.run(args,check=True)
    data["contactSheets"]=[p.name for p in sorted(m.parent.glob("sheet-*.jpg"))]
    m.write_text(json.dumps(data,ensure_ascii=False,indent=2))
