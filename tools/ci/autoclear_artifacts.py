#!/usr/bin/env python3
"""Delete older Actions artifacts of one name, keeping the newest KEEP (2).

Artifact storage quota is shared across repos; logs/checkpoints/screenshots
refill it at lane pace. Each upload is followed by this step so only the
newest copies survive. Keep 2, not 1: same name can upload concurrently on
parallel pushes. Never fails the run: problems print ::warning:: and exit 0.
"""
import json, os, sys, urllib.parse, urllib.request

KEEP = 2

def main():
    name = sys.argv[1] if len(sys.argv) > 1 else ""
    repo = os.environ.get("GITHUB_REPOSITORY", "")
    token = os.environ.get("GH_TOKEN", "")
    if not name or not repo or not token:
        print(f"::warning::autoclear skipped (name={name!r} repo set={bool(repo)} token set={bool(token)})")
        return
    def req(method, path):
        r = urllib.request.Request(
            f"https://api.github.com{path}", method=method,
            headers={"Authorization": f"Bearer {token}",
                     "Accept": "application/vnd.github+json",
                     "X-GitHub-Api-Version": "2022-11-28"})
        with urllib.request.urlopen(r, timeout=30) as resp:
            body = resp.read()
            return json.loads(body) if body else {}
    try:
        arts, page = [], 1
        while True:
            q = urllib.parse.urlencode({"name": name, "per_page": 100, "page": page})
            data = req("GET", f"/repos/{repo}/actions/artifacts?{q}")
            batch = [a for a in data.get("artifacts", []) if a["name"] == name and not a.get("expired")]
            arts += batch
            if len(data.get("artifacts", [])) < 100:
                break
            page += 1
        arts.sort(key=lambda a: a["created_at"], reverse=True)
        old = arts[KEEP:]
        print(f"autoclear {name}: {len(arts)} present, keeping newest {min(KEEP, len(arts))}, deleting {len(old)}")
        for a in old:
            try:
                req("DELETE", f"/repos/{repo}/actions/artifacts/{a['id']}")
                print(f"  deleted {a['id']} created {a['created_at']} {a['size_in_bytes']} bytes")
            except Exception as e:  # warn, never fail the run
                print(f"::warning::autoclear delete {a['id']} failed: {e}")
    except Exception as e:
        print(f"::warning::autoclear {name} failed: {e}")

if __name__ == "__main__":
    main()
