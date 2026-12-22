#!/usr/bin/env python3
"""SPIKE ONLY: fetch upstream Automatone 0.11.0 jar and inject fabric.mod.json
so Fabric Loom remaps it. Dependency fetched at build time, never vendored."""
import pathlib, urllib.request, zipfile
url = "https://maven.ladysnake.org/releases/io/github/ladysnake/automatone/0.11.0/automatone-0.11.0.jar"
out = pathlib.Path("fabric-1.20.1/build/spike/automatone-fabric.jar")
out.parent.mkdir(parents=True, exist_ok=True)
req = urllib.request.Request(url, headers={"User-Agent": "playertwo-spike/1.0"})
data = urllib.request.urlopen(req).read()
src = pathlib.Path("/tmp/automatone-0.11.0.jar"); src.write_bytes(data)
meta = pathlib.Path("fabric-1.20.1/src/spike/automatone-fabric.mod.json").read_bytes()
with zipfile.ZipFile(src) as zin, zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as zout:
    for item in zin.infolist():
        if item.filename != "quilt.mod.json":
            zout.writestr(item, zin.read(item.filename))
    zout.writestr("fabric.mod.json", meta)
print("spike automatone jar:", out, out.stat().st_size)
