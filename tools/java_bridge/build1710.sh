#!/bin/bash
# Builds the bridge's 1.7.10 platform (docs/java-bridge-1710.md, phase 1) from
# crates/horizon-jvm/java/platform1710 and the bridge's conversation classes (bridge/remote):
# a coremod loaded by name (`-Dfml.coreMods.load`), on the game's class path, never in mods/.
# Compiled against the jars fetch1710.py fetched (FML's loading-plugin interface, lwjgl3ify's
# window events, LWJGL's SDL); the game itself is reached by reflection, so no Minecraft classes
# are needed to build it. -> $OUT/platform1710.jar (default ~/.cache/horizon-1710/<forge>/horizon).
#   python3 -I tools/java_bridge/fetch1710.py --no-assets && tools/java_bridge/build1710.sh
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
SRC=$ROOT/crates/horizon-jvm/java/platform1710/src
CACHE=${HORIZON_1710_CACHE:-$HOME/.cache/horizon-1710}/10.13.4.1614
LAUNCH=$CACHE/launch.json
[ -f "$LAUNCH" ] || { echo "run tools/java_bridge/fetch1710.py first"; exit 1; }
JAVA_HOME=${HORIZON_JAVA_HOME:-${JAVA_HOME:-}}
if [ -z "$JAVA_HOME" ]; then
  if [ -x /usr/lib/jvm/default/bin/javac ]; then JAVA_HOME=/usr/lib/jvm/default
  else JAVA_HOME=$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")"); fi
fi
OUT=${OUT:-$CACHE/horizon}
mkdir -p "$OUT"
CP=$(python3 -I -c "import json,sys;print(':'.join(json.load(open(sys.argv[1]))['class_path']))" "$LAUNCH")
CP=$CP:$(ls "$CACHE"/mods/lwjgl3ify-*.jar | head -1)
TMP=$(mktemp -d); trap 'rm -rf "$TMP"' EXIT
"$JAVA_HOME/bin/javac" -proc:none -nowarn -encoding UTF-8 --release 17 -cp "$CP" -d "$TMP/classes" \
  $(find "$SRC" "$ROOT/crates/horizon-jvm/java/dev/horizonlab/bridge/remote" -name '*.java')
(cd "$TMP/classes" && "$JAVA_HOME/bin/jar" cf "$OUT/platform1710.jar" .)
echo "$OUT/platform1710.jar"
