#!/usr/bin/env python3
"""Download the newest Forge 1.20.1 release of each Modrinth project, with required dependencies. usage: pack_mods.py <dir> <slug>..."""
import hashlib, json, os, shutil, sys, urllib.request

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
    name = os.path.basename(file["filename"])
    cache = os.environ.get("PACK_MOD_CACHE")
    cached = os.path.join(cache, name) if cache else None
    want = (file.get("hashes") or {}).get("sha512")
    def ok(path):
        return path and os.path.exists(path) and (not want or hashlib.sha512(open(path, "rb").read()).hexdigest() == want)
    if ok(cached):
        shutil.copyfile(cached, os.path.join(out, name))
        print(info["slug"], version["version_number"], "cached", flush=True)
    else:
        data = get(file["url"])
        with open(os.path.join(out, name), "wb") as f: f.write(data)
        if cache:
            os.makedirs(cache, exist_ok=True)
            with open(cached, "wb") as f: f.write(data)
        print(info["slug"], version["version_number"], "downloaded", flush=True)
    for dep in version["dependencies"]:
        if dep["dependency_type"] == "required" and dep.get("project_id"): fetch(dep["project_id"])

for slug in sys.argv[2:]: fetch(slug)
