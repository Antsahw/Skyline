#!/bin/bash
# Builds the bridge's 1.21.1 platform (docs/java-bridge-121.md, phase 2) from
# crates/horizon-jvm/java/platform121, as Fabric's Loom builds a mod, without Gradle:
#   1. mappings: official, intermediary and Mojang's names in one Tiny file (once)
#   2. the compile jar: Mojang's 1.21.1 client remapped to Mojang's names (once)
#   3. platform121's sources (written with Mojang's names) compiled against it
#   4. the classes remapped to intermediary, the names 1.21.1 runs under in Fabric, with the
#      class table platform121's Names reads -> $OUT/platform121.jar (a Fabric mod)
# The compile jar and the table come from Mojang's files: they stay in the cache, never in the
# repo. OUT defaults to ~/.cache/horizon-121/1.21.1/horizon.
#   python3 -I tools/java_bridge/fetch120.py --runtime fabric121 && tools/java_bridge/build121.sh
# Java: HORIZON_JAVA_HOME, JAVA_HOME, /usr/lib/jvm/default (Arch), then javac on the PATH.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
SRC=$ROOT/crates/horizon-jvm/java/platform121
TOOL_SRC=$ROOT/crates/horizon-jvm/java/platform120/build   # the remapper is the same for every version
JAVA_HOME=${HORIZON_JAVA_HOME:-${JAVA_HOME:-}}
if [ -z "$JAVA_HOME" ]; then
  if [ -x /usr/lib/jvm/default/bin/javac ]; then JAVA_HOME=/usr/lib/jvm/default
  else JAVA_HOME=$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")"); fi
fi
CACHE=${HORIZON_121_CACHE:-$HOME/.cache/horizon-121}/1.21.1
LAUNCH=$CACHE/launch.json
[ -f "$LAUNCH" ] || { echo "run tools/java_bridge/fetch120.py --runtime fabric121 first"; exit 1; }
OUT=${OUT:-$CACHE/horizon}
DEV=$CACHE/dev
mkdir -p "$OUT" "$DEV"
field() { python3 -I -c "import json,sys;d=json.load(open(sys.argv[1]));v=d[sys.argv[2]];print(':'.join(v) if isinstance(v,list) else v)" "$LAUNCH" "$1"; }
REMAPPER=$(field build_tools)
[ -f "$REMAPPER" ] || { echo "no remapper in launch.json: run tools/java_bridge/fetch120.py --runtime fabric121 again"; exit 1; }
# Mojang's libraries (not the game jar, not the loader): what Minecraft's code compiles against.
LIBS=$(python3 -I -c "import json,sys;print(':'.join(p for p in json.load(open(sys.argv[1]))['class_path'] if '/libraries/' in p))" "$LAUNCH")
# Mixin and ASM (the loader's): platform121's Mixins compile against their annotations.
MIXIN=$(python3 -I -c "import json,sys;print(':'.join(p for p in json.load(open(sys.argv[1]))['class_path'] if 'sponge-mixin' in p.rsplit('/',1)[-1] or p.rsplit('/',1)[-1].startswith('asm')))" "$LAUNCH")
TMP=$(mktemp -d); trap 'rm -rf "$TMP"' EXIT
JAVAC=("$JAVA_HOME/bin/javac" -proc:none -nowarn -encoding UTF-8 --release 21)
"${JAVAC[@]}" -cp "$REMAPPER" -d "$TMP/tool" $(find "$TOOL_SRC" -name '*.java')
REMAP=("$JAVA_HOME/bin/java" -Xmx3G -cp "$TMP/tool:$REMAPPER" dev.horizonlab.build120.Remap120)
MAPPINGS=$DEV/mappings-1.21.1.tiny
NAMED=$DEV/minecraft-1.21.1-named.jar
# 1. and 2., once (a fetch120.py --runtime fabric121 with other pins starts them over: delete $DEV).
[ -f "$MAPPINGS" ] || "${REMAP[@]}" mappings "$(dirname "$(field game_jar)")/../fabric/$(basename "$(python3 -I -c "import json,sys;print([p for p in json.load(open(sys.argv[1]))['class_path'] if 'intermediary-' in p][0])" "$LAUNCH")")" "$(field mojang_mappings)" "$MAPPINGS"
if [ ! -f "$NAMED" ]; then
  # shellcheck disable=SC2046
  "${REMAP[@]}" remap "$MAPPINGS" official named "$(field game_jar)" "$NAMED" $(echo "$LIBS" | tr ':' ' ') 2>&1 | grep -v '^\[WARN\]' || true
  [ -f "$NAMED" ] || { echo "the compile jar failed"; exit 1; }
fi
# The Fabric API modules platform121 calls (the Transfer API for Horizon's hoppers, the events
# it fires), remapped
# to Mojang's names to compile against, as Loom remaps a mod's dependencies; once, like the
# compile jar. Compile-only: at run time the loader's own Fabric API is there.
API_NAMED=$DEV/fabric-api-named
# M2 so far reads registries only: no Fabric API at compile time yet (modules are added here as
# platform121 starts calling them).
API_MODULES="fabric-rendering-data-attachment-v1 fabric-screen-api-v1 fabric-networking-api-v1 fabric-api-base fabric-lifecycle-events-v1 fabric-events-interaction-v0 fabric-model-loading-api-v1 fabric-renderer-api-v1 fabric-renderer-indigo fabric-resource-loader-v0 fabric-biome-api-v1 fabric-rendering-v1 fabric-transfer-api-v1 fabric-api-lookup-api-v1 fabric-entity-events-v1 fabric-message-api-v1"
mkdir -p "$API_NAMED"
for m in $API_MODULES; do
  [ -s "$API_NAMED/$m.jar" ] && continue
  unzip -p "$(field fabric_api)" "META-INF/jars/$m-*.jar" > "$TMP/$m.jar"
  "${REMAP[@]}" remap "$MAPPINGS" intermediary named "$TMP/$m.jar" "$API_NAMED/$m.jar" "$NAMED" 2>&1 | grep -v '^\[WARN\]' || true
  [ -s "$API_NAMED/$m.jar" ] || { echo "remapping Fabric API's $m failed"; exit 1; }
done
API=$(for m in $API_MODULES; do printf '%s:' "$API_NAMED/$m.jar"; done)
# 3. Compile.
"${JAVAC[@]}" -cp "$NAMED:$LIBS:$MIXIN:$API" -d "$TMP/classes" $(find "$SRC/src" -name '*.java')
cp "$SRC/src/fabric.mod.json" "$SRC/src/horizon-platform121.mixins.json" "$TMP/classes/"
mkdir -p "$TMP/classes/horizon"
python3 -I - "$MAPPINGS" "$TMP/classes/horizon/classes-1.21.1.tsv" "$TMP/classes/horizon/methods-1.21.1.tsv" <<'PY'
import sys
# Tiny v2: "c<TAB>official<TAB>intermediary<TAB>named" for every class, and under it
# "<TAB>m<TAB>desc<TAB>official<TAB>intermediary<TAB>named" for its methods.
with open(sys.argv[1]) as f, open(sys.argv[2], "w") as out, open(sys.argv[3], "w") as methods:
    header = f.readline().rstrip("\n").split("\t")
    names = header[3:]
    i, n = names.index("intermediary"), names.index("named")
    seen = set()
    for line in f:
        if line.startswith("c\t"):
            parts = line.rstrip("\n").split("\t")[1:]
            out.write(parts[i].replace("/", ".") + "\t" + parts[n].replace("/", ".") + "\n")
        elif line.startswith("\tm\t"):
            parts = line.rstrip("\n").split("\t")[3:]
            # Intermediary method names are unique: one line each, its Mojang name.
            if parts[i].startswith("method_") and parts[i] not in seen:
                seen.add(parts[i])
                methods.write(parts[i] + "\t" + parts[n] + "\n")
PY
(cd "$TMP/classes" && "$JAVA_HOME/bin/jar" cf "$TMP/platform121-named.jar" .)
# 4. Remap to intermediary.
# shellcheck disable=SC2046
"${REMAP[@]}" remap "$MAPPINGS" named intermediary "$TMP/platform121-named.jar" "$OUT/platform121.jar" "$NAMED" $(echo "$MIXIN:$LIBS:$API" | tr ':' ' ') 2>&1 | grep -v '^\[WARN\]'
echo "$OUT/platform121.jar"
