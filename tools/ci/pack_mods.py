#!/usr/bin/env python3
"""Download the newest Forge 1.20.1 release of each Modrinth project, with required dependencies. usage: pack_mods.py <dir> <slug>...

Jars and metadata go through the CI mod cache (tools/ci/mod_cache.py):
restored by GitHub Actions before this runs, saved after; never committed.
"""
import os, sys, time
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import mod_cache

out, seen = sys.argv[1], set()
started = time.time()

def fetch(project):
    info = mod_cache.get_json(f"project-{project}", f"https://api.modrinth.com/v2/project/{project}")
    if info["id"] in seen: return
    seen.add(info["id"])
    versions = mod_cache.get_json(
        f"versions-{info['id']}-forge-1.20.1",
        f"https://api.modrinth.com/v2/project/{info['id']}/version?loaders=%5B%22forge%22%5D&game_versions=%5B%221.20.1%22%5D")
    if not versions: sys.exit(f"{project}: no Forge 1.20.1 version")
    version = ([v for v in versions if v["version_type"] == "release"] or versions)[0]
    file = next((f for f in version["files"] if f["primary"]), version["files"][0])
    data = mod_cache.get_jar(f"{version['id']}-{os.path.basename(file['filename'])}",
                             file["url"], file.get("hashes", {}).get("sha512"))
    with open(os.path.join(out, os.path.basename(file["filename"])), "wb") as f: f.write(data)
    print(info["slug"], version["version_number"], flush=True)
    for dep in version["dependencies"]:
        if dep["dependency_type"] == "required" and dep.get("project_id"): fetch(dep["project_id"])

for slug in sys.argv[2:]: fetch(slug)
mod_cache.summary(f"pack forge-1.20.1 in {time.time() - started:.1f}s")
