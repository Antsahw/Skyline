#!/bin/bash
# Builds the bridge's 1.21.1 platform as a NeoForge mod (docs/java-bridge-121.md, M7): its
# NeoForge side (crates/horizon-jvm/java/platform121/neoforge) and the bridge's conversation
# classes (bridge/remote: JDK types only), compiled against NeoForge's patched client (Mojang's
# names at run time too, so no remap) -> $OUT/platform121-neoforge.jar.
# Everything made from Mojang's or NeoForge's files stays in the cache, never in the repo.
#   python3 -I tools/java_bridge/fetch121.py && python3 -I tools/java_bridge/fetch121neo.py \
#     && tools/java_bridge/build121neo.sh
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
SRC=$ROOT/crates/horizon-jvm/java/platform121
JAVA_HOME=${HORIZON_JAVA_HOME:-${JAVA_HOME:-}}
if [ -z "$JAVA_HOME" ]; then
  if [ -x /usr/lib/jvm/default/bin/javac ]; then JAVA_HOME=/usr/lib/jvm/default
  else JAVA_HOME=$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")"); fi
fi
CACHE=${HORIZON_121_CACHE:-$HOME/.cache/horizon-121}/1.21.1
NEO=$CACHE/neoforge
[ -f "$NEO/launch.json" ] || { echo "run tools/java_bridge/fetch121neo.py first"; exit 1; }
OUT=${OUT:-$CACHE/horizon}
mkdir -p "$OUT"
VERSION=$(python3 -I -c "import json,sys;print(json.load(open(sys.argv[1]))['neoforge'])" "$NEO/launch.json")
LIB=$NEO/libraries
# NeoForge's patched classes first (where it patched a class, its version is the one to see),
# then the whole game in Mojang's names, NeoForge itself and every library.
PATCHED=$LIB/net/neoforged/neoforge/$VERSION/neoforge-$VERSION-client.jar
UNIVERSAL=$LIB/net/neoforged/neoforge/$VERSION/neoforge-$VERSION-universal.jar
GAME=$(find "$LIB/net/minecraft/client" -name 'client-*-srg.jar' | head -1)
[ -f "$PATCHED" ] && [ -f "$GAME" ] || { echo "NeoForge's client isn't installed (fetch121neo.py)"; exit 1; }
LIBS=$(python3 -I -c "import json,sys;print(':'.join(p for p in json.load(open(sys.argv[1]))['class_path']))" "$NEO/launch.json")
TMP=$(mktemp -d); trap 'rm -rf "$TMP"' EXIT
"$JAVA_HOME/bin/javac" -proc:none -nowarn -encoding UTF-8 --release 21 -cp "$PATCHED:$GAME:$UNIVERSAL:$LIBS" -d "$TMP/classes" \
  $(find "$SRC/neoforge" "$ROOT/crates/horizon-jvm/java/dev/horizonlab/bridge/remote" -name '*.java')
cp -r "$SRC/neoforge/META-INF" "$TMP/classes/"
(cd "$TMP/classes" && "$JAVA_HOME/bin/jar" cf "$OUT/platform121-neoforge.jar" .)
echo "$OUT/platform121-neoforge.jar"
