#!/usr/bin/env python3
"""Download the newest Forge 1.20.1 release of each Modrinth project, with required dependencies. usage: pack_mods.py <dir> <slug>..."""
import json, os, sys, urllib.request

def get(url):
    return urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "dev-test-resolver"}), timeout=180).read()

out, seen = sys.argv[1], set()

def fetch(project):
    info = json.loads(get(f"https://api.modrinth.com/v2/project/{project}"))
    if info["id"] in seen: return
    seen.add(info["id"])
    versions = json.loads(get(f"https://api.modrinth.com/v2/project/{info['id']}/version?loaders=%5B%22forge%22%5D&game_versions=%5B%221.20.1%22%5D"))
    if not versions: sys.exit(f"{project}: no Forge 1.20.1 version")
    version = ([v for v in versions if v["version_type"] == "release"] or versions)[0]
    file = next((f for f in version["files"] if f["primary"]), version["files"][0])
    with open(os.path.join(out, os.path.basename(file["filename"])), "wb") as f: f.write(get(file["url"]))
    print(info["slug"], version["version_number"], flush=True)
    for dep in version["dependencies"]:
        if dep["dependency_type"] == "required" and dep.get("project_id"): fetch(dep["project_id"])

for slug in sys.argv[2:]: fetch(slug)
