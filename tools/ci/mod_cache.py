"""CI-only cache for third-party mod jars and Modrinth metadata.

The cache directory is restored/saved by GitHub Actions (see build.yml and
release-nightly.yml); jars are never committed or redistributed. Outside CI
it is just a local directory under ~/.cache, overridable with
PLAYERTWO_MOD_CACHE. Metadata is reused for a day, and stale metadata is used
if Modrinth rate-limits (HTTP 429) or is unreachable, so a warm cache keeps
working through an outage. Jar bytes are verified against Modrinth's sha512
when available; a corrupt cache entry is re-downloaded.
"""
import hashlib, json, os, re, sys, time, urllib.request

ROOT = os.environ.get("PLAYERTWO_MOD_CACHE") or os.path.expanduser("~/.cache/playertwo/mod-jars")
TTL = 24 * 3600
stats = {"hits": 0, "downloads": 0, "metadata_hits": 0, "metadata_downloads": 0, "stale": 0}

def _path(name):
    return os.path.join(ROOT, re.sub(r"[^A-Za-z0-9._-]+", "_", name))

def _fetch(url):
    req = urllib.request.Request(url, headers={"User-Agent": "dev-test-resolver"})
    return urllib.request.urlopen(req, timeout=180).read()

def _atomic_write(path, data):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    tmp = path + ".tmp"
    with open(tmp, "wb") as f:
        f.write(data)
    os.replace(tmp, path)

def get_json(name, url):
    """Modrinth metadata, cached for TTL; stale copy wins over a failed refresh."""
    path = _path("meta-" + name + ".json")
    cached = None
    try:
        with open(path) as f:
            cached = json.load(f)
    except (OSError, ValueError):
        pass
    if cached and time.time() - cached.get("fetched", 0) < TTL:
        stats["metadata_hits"] += 1
        return cached["data"]
    try:
        data = json.loads(_fetch(url))
    except Exception as e:
        if cached:
            stats["stale"] += 1
            print(f"mod-cache: refresh failed ({e}); using stale metadata for {name}", file=sys.stderr)
            return cached["data"]
        raise
    stats["metadata_downloads"] += 1
    _atomic_write(path, json.dumps({"fetched": time.time(), "data": data}).encode())
    return data

def get_jar(name, url, sha512=None):
    """Jar bytes by immutable name (version id + filename), hash-verified."""
    path = _path(name)
    try:
        with open(path, "rb") as f:
            data = f.read()
        if not sha512 or hashlib.sha512(data).hexdigest() == sha512:
            stats["hits"] += 1
            return data
        print(f"mod-cache: hash mismatch for {name}; re-downloading", file=sys.stderr)
    except OSError:
        pass
    data = _fetch(url)
    if sha512 and hashlib.sha512(data).hexdigest() != sha512:
        raise ValueError(f"{name}: downloaded jar does not match Modrinth sha512")
    stats["downloads"] += 1
    _atomic_write(path, data)
    return data

def summary(label):
    print(f"mod-cache {label}: jar hits={stats['hits']} jar downloads={stats['downloads']} "
          f"metadata hits={stats['metadata_hits']} metadata downloads={stats['metadata_downloads']} "
          f"stale={stats['stale']} dir={ROOT}", file=sys.stderr)
