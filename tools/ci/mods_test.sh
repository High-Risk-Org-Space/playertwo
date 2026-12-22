#!/bin/bash
# Boot a Fabric dev server with third-party mods (test only, never shipped) and record which recipe types lack an adapter.
# usage: mods_test.sh <mc-version> <modrinth-slug>...   Results land in ci-out/.
set -eu
MC=$1; shift
MOD=fabric-$MC
OUT=$PWD/ci-out; mkdir -p "$OUT"
JARS=$(mktemp -d); RUN=$PWD/$MOD/run; mkdir -p "$RUN"
IDS=$(python3 -I tools/dev/resolve_mods.py "$MC" "$@")
echo "mods: $IDS"
# Loom doesn't unpack the libraries a runtime-only mod nests, so extract them (recursively) as loose jars.
python3 -I - "$JARS" "$IDS" <<'PY'
import io, json, os, sys, time, zipfile
sys.path.insert(0, os.path.join(os.getcwd(), "tools", "ci"))
import mod_cache
out, ids = sys.argv[1], sys.argv[2]
started = time.time()
best = {}
def version_key(v):
    return tuple(int(x) if x.isdigit() else x for x in __import__('re').split(r'[^0-9A-Za-z]+', v) if x)
def nested(data):
    z = zipfile.ZipFile(io.BytesIO(data))
    for n in z.namelist():
        if n.startswith('META-INF/jars/') and n.endswith('.jar'):
            inner = z.read(n); name = os.path.basename(n)
            if not name.startswith('fabric-'):  # Fabric API modules already come with the build
                # Loose extraction bypasses Fabric's one-version-per-mod-id selection;
                # duplicate older/newer copies (e.g. Porting Lib) break worldgen.
                try:
                    meta = json.loads(zipfile.ZipFile(io.BytesIO(inner)).read('fabric.mod.json'))
                    key, ver = meta['id'], version_key(str(meta.get('version','')))
                except Exception:
                    key, ver = name, ()
                if key not in best or ver > best[key][0]:
                    best[key] = (ver, name, inner)
            nested(inner)
for item in ids.split(','):
    vid = item.split(':')[1]
    v = mod_cache.get_json('version-' + vid, 'https://api.modrinth.com/v2/version/' + vid)
    f = next((f for f in v['files'] if f['primary']), v['files'][0])
    nested(mod_cache.get_jar(vid + '-' + os.path.basename(f['filename']), f['url'],
                             f.get('hashes', {}).get('sha512')))
for ver, name, inner in best.values(): open(os.path.join(out, name), 'wb').write(inner)
print(len(os.listdir(out)), 'nested libraries')
mod_cache.summary(f"nested jars in {time.time() - started:.1f}s")
PY
echo "eula=true" > "$RUN/eula.txt"
printf 'level-type=minecraft\\:flat\nonline-mode=false\nserver-port=%s\n' "${MC_PORT:-25565}" > "$RUN/server.properties"
LOG=$OUT/mods-$MC.log; FIFO=$(mktemp -u); mkfifo "$FIFO"
( until grep -q 'Done (' "$LOG" 2>/dev/null; do sleep 2; done; echo "companion debug"; sleep 5; echo stop ) > "$FIFO" &
FEEDER=$!
timeout 1500 sh ./gradlew --no-daemon --console=plain "-PtestMods-$MC=$IDS" "-PtestModJars-$MC=$JARS" ":$MOD:runServer" < "$FIFO" > "$LOG" 2>&1 || true
kill $FEEDER 2>/dev/null || true
grep -E 'Companion knowledge|No adapter for|Adapter station missing|unsupported recipe types' "$LOG" | sed 's/^.*\]: //' | tee "$OUT/recipe-types-$MC.txt"
[ -s "$OUT/recipe-types-$MC.txt" ] || { tail -60 "$LOG"; exit 1; }

# End-to-end: does the companion actually get the item out of the mod's station?
case $1 in create-fabric) SET=create;; inmis) SET=backpacks;; hephaestus) SET=tinkers;; *) SET=$1;; esac
SCENARIO_SET=$SET python3 tools/ci/scenarios.py "$MOD" "-PtestMods-$MC=$IDS" "-PtestModJars-$MC=$JARS"
