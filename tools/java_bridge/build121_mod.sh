#!/bin/bash
# Builds a small 1.21.1 Fabric mod from source (a test fixture, or any mod of your own) against
# Mojang's 1.21.1 names, as build121.sh builds the platform, and writes its jar:
#   tools/java_bridge/build121_mod.sh SRC_DIR OUT.jar
# SRC_DIR holds fabric.mod.json and src/**/*.java written with Mojang's names. Needs build121.sh
# to have run once (it makes the named compile jar and the mappings in the cache).
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
SRC=$(realpath "$1"); OUTJAR=$(realpath -m "$2")
JAVA_HOME=${HORIZON_JAVA_HOME:-${JAVA_HOME:-}}
if [ -z "$JAVA_HOME" ]; then JAVA_HOME=$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")"); fi
CACHE=${HORIZON_121_CACHE:-$HOME/.cache/horizon-121}/1.21.1
LAUNCH=$CACHE/launch.json; DEV=$CACHE/dev
NAMED=$DEV/minecraft-1.21.1-named.jar; MAPPINGS=$DEV/mappings-1.21.1.tiny
[ -f "$NAMED" ] && [ -f "$MAPPINGS" ] || { echo "run tools/java_bridge/build121.sh first"; exit 1; }
field() { python3 -I -c "import json,sys;d=json.load(open(sys.argv[1]));v=d[sys.argv[2]];print(':'.join(v) if isinstance(v,list) else v)" "$LAUNCH" "$1"; }
REMAPPER=$(field build_tools)
LIBS=$(python3 -I -c "import json,sys;print(':'.join(p for p in json.load(open(sys.argv[1]))['class_path'] if '/libraries/' in p))" "$LAUNCH")
LOADER=$(python3 -I -c "import json,sys;print(':'.join(p for p in json.load(open(sys.argv[1]))['class_path'] if 'fabric-loader-' in p.rsplit('/',1)[-1]))" "$LAUNCH")
TMP=$(mktemp -d); trap 'rm -rf "$TMP"' EXIT
JAVAC=("$JAVA_HOME/bin/javac" -proc:none -nowarn -encoding UTF-8 --release 21)
"${JAVAC[@]}" -cp "$REMAPPER" -d "$TMP/tool" $(find "$ROOT/crates/horizon-jvm/java/platform120/build" -name '*.java')
REMAP=("$JAVA_HOME/bin/java" -Xmx3G -cp "$TMP/tool:$REMAPPER" dev.horizonlab.build120.Remap120)
API=$(for j in "$DEV"/fabric-api-named/*.jar; do [ -f "$j" ] && printf '%s:' "$j"; done || true)
"${JAVAC[@]}" -cp "$NAMED:$LIBS:$LOADER:$API" -d "$TMP/classes" $(find "$SRC/src" -name '*.java')
cp "$SRC/fabric.mod.json" "$TMP/classes/"
[ -d "$SRC/assets" ] && cp -r "$SRC/assets" "$TMP/classes/"
[ -d "$SRC/data" ] && cp -r "$SRC/data" "$TMP/classes/"
(cd "$TMP/classes" && "$JAVA_HOME/bin/jar" cf "$TMP/named.jar" .)
# shellcheck disable=SC2046
"${REMAP[@]}" remap "$MAPPINGS" named intermediary "$TMP/named.jar" "$OUTJAR" "$NAMED" $(echo "$LOADER:$LIBS" | tr ':' ' ') 2>&1 | grep -v '^\[WARN\]'
echo "$OUTJAR"
