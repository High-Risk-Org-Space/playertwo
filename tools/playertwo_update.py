"""Keeps the Player Two jar in a Minecraft instance up to date with the signed builds of the `dev` branch.

    python playertwo_update.py "<instance folder>"

The loader and game version are read from the instance (CurseForge, Modrinth app, or a Player Two jar already there), and the
folder is remembered, so later runs need no arguments. Only builds from `dev` are installed, and only after
  1. the jar matches SHA256SUMS, and
  2. its detached Ed25519 signature (<jar>.sig) was made by the key whose fingerprint is PINNED_FINGERPRINT below.
The fingerprint lives in this file on purpose: it is not fetched from the repo or the release, so a tampered release can't
swap it. Options: --autostart (also start at Windows login), --branch=NAME (default dev), --target=fabric-1.21.1 (skip detection).
"""
import hashlib, json, logging, os, shutil, sqlite3, sys, tempfile, time, urllib.request
from pathlib import Path

REPO = "High-Risk-Org-Space/playertwo"
TARGETS = ("fabric-1.20.1", "fabric-1.21.1", "forge-1.20.1", "neoforge-1.21.1")
# SHA-256 of the raw 32-byte Ed25519 public key that signs releases (see tools/signing/README in TESTING.md). Empty = refuse to install.
PINNED_FINGERPRINT = "a7c161e633f4f7f4efae106c459a86597f07867456a82e13a9294a40ad7b254d"
BRANCH = "dev"
EVERY = 90  # seconds; GitHub allows 60 anonymous checks an hour
HERE = Path(__file__).resolve()
SAVED = HERE.with_suffix(".json")


# ---- Ed25519 verification (RFC 8032, pure Python so the script needs nothing installed) ----
_P = 2**255 - 19
_L = 2**252 + 27742317777372353535851937790883648493
_D = -121665 * pow(121666, _P - 2, _P) % _P
_I = pow(2, (_P - 1) // 4, _P)


def _recover_x(y, sign):
    if y >= _P:
        return None
    x2 = (y * y - 1) * pow(_D * y * y + 1, _P - 2, _P) % _P
    if x2 == 0:
        return None if sign else 0
    x = pow(x2, (_P + 3) // 8, _P)
    if (x * x - x2) % _P:
        x = x * _I % _P
    if (x * x - x2) % _P:
        return None
    return _P - x if (x & 1) != sign else x


_BY = 4 * pow(5, _P - 2, _P) % _P
_B = (_recover_x(_BY, 0), _BY, 1, _recover_x(_BY, 0) * _BY % _P)


def _add(a, b):
    A, B = (a[1] - a[0]) * (b[1] - b[0]) % _P, (a[1] + a[0]) * (b[1] + b[0]) % _P
    C, D = 2 * a[3] * b[3] * _D % _P, 2 * a[2] * b[2] % _P
    E, F, G, H = B - A, D - C, D + C, B + A
    return (E * F % _P, G * H % _P, F * G % _P, E * H % _P)


def _mul(s, pt):
    q = (0, 1, 1, 0)
    while s:
        if s & 1:
            q = _add(q, pt)
        pt = _add(pt, pt)
        s >>= 1
    return q


def _decode(b):
    y = int.from_bytes(b, "little")
    sign, y = y >> 255, y & ((1 << 255) - 1)
    x = _recover_x(y, sign)
    return None if x is None else (x, y, 1, x * y % _P)


def _same(a, b):
    return (a[0] * b[2] - b[0] * a[2]) % _P == 0 and (a[1] * b[2] - b[1] * a[2]) % _P == 0


def ed25519_verify(public, message, signature):
    if len(public) != 32 or len(signature) != 64:
        return False
    A, R = _decode(public), _decode(signature[:32])
    s = int.from_bytes(signature[32:], "little")
    if A is None or R is None or s >= _L:
        return False
    h = int.from_bytes(hashlib.sha512(signature[:32] + public + message).digest(), "little") % _L
    return _same(_mul(s, _B), _add(R, _mul(h, A)))


def verify_signature(jar_bytes, sig_text):
    """A .sig file is two hex lines: the public key, then the signature. The key must hash to the pinned fingerprint."""
    if not PINNED_FINGERPRINT:
        raise ValueError("no signing key is pinned in this script (PINNED_FINGERPRINT is empty); refusing to install")
    try:
        pub_hex, sig_hex = sig_text.split()
        public, signature = bytes.fromhex(pub_hex), bytes.fromhex(sig_hex)
    except ValueError:
        raise ValueError("malformed signature file")
    if hashlib.sha256(public).hexdigest() != PINNED_FINGERPRINT.lower():
        raise ValueError("signed by an unknown key (fingerprint does not match the pinned one)")
    if not ed25519_verify(public, jar_bytes, signature):
        raise ValueError("bad signature")



def read_json(path):
    try:
        return json.loads(path.read_text(encoding="utf-8-sig"))
    except (OSError, ValueError):
        return {}


def modrinth_profile(instance):
    """(loader, game version) of a Modrinth app profile, or ("", ""). The app keeps profiles in <data>/profiles/<name> and their
    settings in <data>/app.db (older versions: profile.json inside the folder); exported packs carry modrinth.index.json."""
    legacy = (read_json(instance / "profile.json").get("metadata") or {})
    if legacy.get("loader") and legacy.get("game_version"):
        return legacy["loader"], legacy["game_version"]
    db = instance.parent.parent / "app.db"
    if instance.parent.name == "profiles" and db.is_file():
        try:
            con = sqlite3.connect(f"{db.as_uri()}?mode=ro", uri=True, timeout=2)
            try:
                row = con.execute("SELECT mod_loader, game_version FROM profiles WHERE path = ?", (instance.name,)).fetchone()
            finally:
                con.close()
            if row and row[0] and row[1]:
                return row[0], row[1]
        except sqlite3.Error:
            pass
    deps = read_json(instance / "modrinth.index.json").get("dependencies") or {}
    for name in ("fabric-loader", "neoforge", "forge"):
        if name in deps and deps.get("minecraft"):
            return name.replace("-loader", ""), deps["minecraft"]
    return "", ""


def detect(instance):
    """The build this instance needs, from CurseForge's or Modrinth's files, else from a Player Two jar already there."""
    info = read_json(instance / "minecraftinstance.json")
    loader = (info.get("baseModLoader") or {}).get("name", "")
    version = info.get("gameVersion") or (info.get("baseModLoader") or {}).get("minecraftVersion", "")
    if not loader:
        loader, version = modrinth_profile(instance)
    if not loader:  # an exported or imported modpack
        pack = read_json(instance / "manifest.json").get("minecraft") or {}
        loader = next((m.get("id", "") for m in pack.get("modLoaders", [])), "")
        version = pack.get("version", "")
    if loader and version:
        target = f"{loader.split('-')[0].lower()}-{version}"
        if target not in TARGETS:
            sys.exit(f"There is no Player Two build for {target}. Builds exist for: {', '.join(TARGETS)}")
        return target
    for jar in (instance / "mods").glob("playertwo-*.jar"):
        for target in TARGETS:
            if jar.name.startswith(f"playertwo-{target}-"):
                return target
    sys.exit(f"Couldn't tell the loader and version of {instance}. Add --target=, one of: {', '.join(TARGETS)}")


def fetch(url):
    with urllib.request.urlopen(url, timeout=60) as response:
        return response.read()


def latest_build(branch):
    """The highest numbered published build of `branch`. Release titles read "<version> <branch> <sha>"."""
    releases = json.loads(fetch(f"https://api.github.com/repos/{REPO}/releases?per_page=100"))
    builds = [(int(r["tag_name"].split("+")[1]), r["tag_name"], r["name"].split(" ")[1]) for r in releases
              if r["tag_name"].startswith("0.1+") and not r["draft"] and len(r["name"].split(" ")) > 1
              and r["name"].split(" ")[1] == branch]
    return max(builds)[1:] if builds else (None, None)


def update(mods, target, branch):
    tag, built_from = latest_build(branch)
    if not tag:
        raise LookupError(f"no release for branch {branch}")
    name = f"playertwo-{target}-{tag}.jar"
    if (mods / name).exists():
        return

    base = f"https://github.com/{REPO}/releases/download/{tag.replace('+', '%2B')}"
    sums = dict(line.split()[::-1] for line in fetch(f"{base}/SHA256SUMS").decode().splitlines())
    if name not in sums or name + ".sig" not in sums:
        raise ValueError(f"{tag} has no signed {name}")
    sig = fetch(f"{base}/{name.replace('+', '%2B')}.sig")
    if hashlib.sha256(sig).hexdigest() != sums[name + ".sig"]:
        raise ValueError(f"checksum mismatch for {name}.sig")
    staged = Path(tempfile.gettempdir()) / name  # kept while the game blocks the swap
    if staged.exists() and hashlib.sha256(staged.read_bytes()).hexdigest() != sums[name]:
        staged.unlink()
    if not staged.exists():
        data = fetch(f"{base}/{name.replace('+', '%2B')}")
        if hashlib.sha256(data).hexdigest() != sums[name]:
            raise ValueError(f"checksum mismatch for {name}")
        verify_signature(data, sig.decode("ascii", "replace"))  # before anything touches the mods folder
        staged.write_bytes(data)
    else:
        verify_signature(staged.read_bytes(), sig.decode("ascii", "replace"))

    for old in mods.glob(f"playertwo-{target}-*.jar"):
        old.unlink()  # fails while Minecraft has it open; we try again next round
    shutil.move(str(staged), str(mods / name))
    logging.info("updated to %s (%s)", tag, built_from)


def autostart():
    startup = Path(os.environ.get("APPDATA", "")) / "Microsoft/Windows/Start Menu/Programs/Startup"
    if not startup.is_dir():
        sys.exit("--autostart only works on Windows")
    windowless = Path(sys.executable).with_name("pythonw.exe")
    entry = startup / "playertwo_update.cmd"
    entry.write_text(f'@start "" "{windowless}" "{HERE}"\n', encoding="mbcs")
    logging.info("will start at login (delete %s to undo)", entry)


def main():
    handlers = [logging.FileHandler(HERE.with_suffix(".log"), encoding="utf-8")]
    if sys.stderr:  # absent when started without a window
        handlers.append(logging.StreamHandler())
    logging.basicConfig(handlers=handlers, format="%(asctime)s %(message)s", level=logging.INFO)

    args = sys.argv[1:]
    options = dict(a[2:].partition("=")[::2] for a in args if a.startswith("--"))
    folder = " ".join(a for a in args if not a.startswith("--")).strip().strip('"')
    saved = read_json(SAVED)
    if not folder:
        folder = saved.get("folder") or (sys.stdin and input("Instance folder: ").strip().strip('"'))
        if not folder:
            sys.exit("no instance folder given")
    else:
        saved = {}  # a newly given folder starts from the defaults

    instance = Path(folder).expanduser().resolve()
    if instance.name.lower() == "mods":
        instance = instance.parent
    mods = instance / "mods"
    if not mods.is_dir():
        sys.exit(f"No mods folder in {instance}")
    branch = options.get("branch") or saved.get("pin") or BRANCH
    forced = options.get("target") or saved.get("target")
    target = forced or detect(instance)
    SAVED.write_text(json.dumps({"folder": str(instance), "pin": branch, "target": forced}), encoding="utf-8")
    if "autostart" in options:
        autostart()

    logging.info("watching %s for %s (%s)", mods, target, f"{branch} builds")
    last_error = None
    while True:
        try:
            if not forced:
                target = detect(instance)  # follows a change of game version or loader
            update(mods, target, branch)
            last_error = None
        except (Exception, SystemExit) as e:  # keep running; log each new problem once
            if str(e) != last_error:
                last_error = str(e)
                logging.info("waiting: %s", e)
        time.sleep(EVERY)


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        pass
    except SystemExit as e:
        if e.code:
            logging.error("%s", e.code)
            sys.exit(1)
