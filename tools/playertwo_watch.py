"""Keeps the Player Two jar in a Minecraft instance up to date.

    python playertwo_watch.py "<instance folder>"

The loader and game version are read from the instance, and the folder is remembered, so later runs need no arguments.
By default it takes the newest build, whichever branch it came from.
Options: --autostart (also start at Windows login), --branch=NAME (stick to one branch; --branch=latest to stop),
--target=fabric-1.21.1 (skip detection).
"""
import hashlib, json, logging, os, shutil, sys, tempfile, time, urllib.request
from pathlib import Path

REPO = "oxwhcul/playertwo"
TARGETS = ("fabric-1.20.1", "fabric-1.21.1", "forge-1.20.1", "neoforge-1.21.1")
EVERY = 90  # seconds; GitHub allows 60 anonymous checks an hour
HERE = Path(__file__).resolve()
SAVED = HERE.with_suffix(".json")


def read_json(path):
    try:
        return json.loads(path.read_text(encoding="utf-8-sig"))
    except (OSError, ValueError):
        return {}


def detect(instance):
    """The build this instance needs, from CurseForge's files, else from a Player Two jar already there."""
    info = read_json(instance / "minecraftinstance.json")
    loader = (info.get("baseModLoader") or {}).get("name", "")
    version = info.get("gameVersion") or (info.get("baseModLoader") or {}).get("minecraftVersion", "")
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
    """The highest numbered build and the branch it came from; branch "latest" looks at all of them."""
    releases = json.loads(fetch(f"https://api.github.com/repos/{REPO}/releases?per_page=100"))
    builds = [(int(r["tag_name"].split("+")[1]), r["tag_name"], r["name"].split(" ")[1]) for r in releases
              if r["tag_name"].startswith("0.1+") and not r["draft"]]
    wanted = [b for b in builds if branch in ("latest", b[2])]
    return max(wanted)[1:] if wanted else (None, None)


def update(mods, target, branch):
    tag, built_from = latest_build(branch)
    if not tag:
        raise LookupError(f"no release for branch {branch}")
    name = f"playertwo-{target}-{tag}.jar"
    if (mods / name).exists():
        return

    base = f"https://github.com/{REPO}/releases/download/{tag.replace('+', '%2B')}"
    sums = dict(line.split()[::-1] for line in fetch(f"{base}/SHA256SUMS").decode().splitlines())
    staged = Path(tempfile.gettempdir()) / name  # kept while the game blocks the swap
    if not staged.exists() or hashlib.sha256(staged.read_bytes()).hexdigest() != sums[name]:
        data = fetch(f"{base}/{name.replace('+', '%2B')}")
        if hashlib.sha256(data).hexdigest() != sums[name]:
            raise ValueError(f"checksum mismatch for {name}")
        staged.write_bytes(data)

    for old in mods.glob(f"playertwo-{target}-*.jar"):
        old.unlink()  # fails while Minecraft has it open; we try again next round
    shutil.move(str(staged), str(mods / name))
    logging.info("updated to %s (%s)", tag, built_from)


def autostart():
    startup = Path(os.environ.get("APPDATA", "")) / "Microsoft/Windows/Start Menu/Programs/Startup"
    if not startup.is_dir():
        sys.exit("--autostart only works on Windows")
    windowless = Path(sys.executable).with_name("pythonw.exe")
    entry = startup / "playertwo_watch.cmd"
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
    branch = options.get("branch") or saved.get("pin") or "latest"
    forced = options.get("target") or saved.get("target")
    target = forced or detect(instance)
    SAVED.write_text(json.dumps({"folder": str(instance), "pin": branch, "target": forced}), encoding="utf-8")
    if "autostart" in options:
        autostart()

    logging.info("watching %s for %s builds (%s)", mods, target, "newest of any branch" if branch == "latest" else branch)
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
