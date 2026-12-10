#!/bin/bash
# Starts Forge 1.7.10 with lwjgl3ify on modern Java, as fetch1710.py prepared it, with the mods
# in mods-java-1.7.10/ (docs/java-bridge-1710.md, phase 1's first check: does it boot at all).
# A normal window for now; the bridge's hidden child comes after.
#   python3 -I tools/java_bridge/fetch1710.py --no-assets && tools/java_bridge/run1710.sh
# Log: <game dir>/logs/fml-client-latest.log; the game dir is .local/run1710 in the repo.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
CACHE=${HORIZON_1710_CACHE:-$HOME/.cache/horizon-1710}/10.13.4.1614
LAUNCH=$CACHE/launch.json
[ -f "$LAUNCH" ] || { echo "run tools/java_bridge/fetch1710.py first"; exit 1; }
JAVA_HOME=${HORIZON_JAVA_HOME:-${JAVA_HOME:-}}
if [ -z "$JAVA_HOME" ]; then
  for j in /usr/lib/jvm/java-25-openjdk /usr/lib/jvm/java-25-openjdk-amd64 /usr/lib/jvm/java-21-openjdk /usr/lib/jvm/java-21-openjdk-amd64 /usr/lib/jvm/default; do
    [ -x "$j/bin/java" ] && { JAVA_HOME=$j; break; }
  done
fi
JAVA=${JAVA_HOME:+$JAVA_HOME/bin/}java
GAME=${HORIZON_1710_GAME:-$ROOT/.local/run1710}
mkdir -p "$GAME/mods" "$GAME/config"
# The mods: lwjgl3ify's and UniMixins' (from the cache), then the user's. Copied, not linked:
# FML 1.7.10 reads mods/ itself and old code can trip on links.
for jar in "$CACHE"/mods/*.jar "$ROOT"/mods-java-1.7.10/*.jar; do
  [ -f "$jar" ] || continue
  cmp -s "$jar" "$GAME/mods/$(basename "$jar")" || cp "$jar" "$GAME/mods/"
done
mapfile -t ARGS < <(python3 -I - "$LAUNCH" "$GAME" <<'PY'
import json, sys
l = json.load(open(sys.argv[1]))
game = sys.argv[2]
cp, seen = [], set()
for p in l["class_path"]:
    if p not in seen:
        seen.add(p)
        cp.append(p)
out = list(l["jvm_args"]) + ["-Xmx4G", "-cp", ":".join(cp), l["main_class"]]
for t in l["tweakers"]:
    out += ["--tweakClass", t]
out += ["--username", "Player", "--version", l["minecraft"], "--gameDir", game,
        "--assetsDir", l["assets"], "--assetIndex", l["asset_index"],
        "--uuid", "00000000000000000000000000000000", "--accessToken", "0",
        "--userProperties", "{}", "--userType", "legacy"]
print("\n".join(out))
PY
)
echo "java: $("$JAVA" -version 2>&1 | head -1)"
echo "game dir: $GAME"
cd "$GAME"
exec "$JAVA" "${ARGS[@]}" "$@"
