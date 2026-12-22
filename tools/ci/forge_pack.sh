#!/bin/bash
# The real thing: a production Forge 1.20.1 server with our built jar and all the target mods together, then end-to-end
# checks. Test only; none of these mods is shipped. usage: forge_pack.sh [scenario set]   Results land in ci-out/.
set -eu
SET=${1:-pack}
FORGE=1.20.1-47.4.29
ROOT=$PWD; OUT=$ROOT/ci-out; SERVER=$ROOT/pack-server; mkdir -p "$OUT" "$SERVER/mods"
JAR=$(ls "$ROOT"/out/*forge*.jar "$ROOT"/forge-1.20.1/build/libs/*.jar 2>/dev/null | grep -v -- '-dev\|-sources' | head -1)
[ -n "$JAR" ] || { echo "no built Forge jar"; exit 1; }
# Forge 1.20.1 runs on Java 17; the build uses a newer one.
JDK17=${JAVA_HOME_17_X64:-${JAVA17_HOME:-/opt/jdk-17}}
export PATH="$JDK17/bin:$PATH" JAVA_HOME="$JDK17"

# Forge installer through the same CI mod cache as the pack jars (restored/saved
# by GitHub Actions; see tools/ci/mod_cache.py). Keyed by exact Forge version.
MOD_CACHE=${PLAYERTWO_MOD_CACHE:-$HOME/.cache/playertwo/mod-jars}
mkdir -p "$MOD_CACHE"
INSTALLER="$MOD_CACHE/forge-$FORGE-installer.jar"
if [ -s "$INSTALLER" ]; then
  echo "mod-cache forge installer: hit $FORGE"
else
  echo "mod-cache forge installer: download $FORGE"
  curl -sSfL --retry 5 --retry-all-errors -A dev-build -o "$INSTALLER.tmp" "https://maven.minecraftforge.net/net/minecraftforge/forge/$FORGE/forge-$FORGE-installer.jar"
  mv "$INSTALLER.tmp" "$INSTALLER"
fi
cp "$INSTALLER" "$SERVER/installer.jar"
(cd "$SERVER" && java -jar installer.jar --installServer > "$OUT/forge-install.log" 2>&1)
cp "$JAR" "$SERVER/mods/"
MODS="create botania mekanism mekanism-generators thermal-expansion ae2 refined-storage ars-nouveau immersiveengineering tinkers-construct \
  powah enderio industrial-foregoing mystical-agriculture blood-magic farmers-delight touhou-little-maid travelersbackpack sophisticated-backpacks"
# a second argument runs the set against just those mods
[ $# -gt 1 ] && MODS="${*:2}"
python3 -I tools/ci/pack_mods.py "$SERVER/mods" $MODS | tee "$OUT/pack-mods.txt"
echo "-Xmx${PACK_HEAP:-4G}" > "$SERVER/user_jvm_args.txt"

SCENARIO_SET=$SET SERVER_DIR=$SERVER python3 tools/ci/scenarios.py forge-1.20.1 && rc=0 || rc=$?
LOG=$OUT/scenarios-forge-1.20.1$SET.log
grep -E 'Companion knowledge|No adapter for|Adapter station missing|Bad adapter|playertwo.*(Exception|ERROR)' "$LOG" | sed 's/^.*\]: //' > "$OUT/recipe-types-pack.txt" || true
head -5 "$OUT/recipe-types-pack.txt"
exit $rc
