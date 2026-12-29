#!/bin/bash
# The bridge's 1.21.1 runtime standalone (docs/java-bridge-121.md, phase 1): Fabric 1.21.1 with
# unmodified mods boots hidden (no window, no game loop) in a JVM of its own, and Boot121 writes
# its report: mods and how their entrypoints went, blocks, items, entities, biomes, dimensions.
#   tools/java_bridge/run121.sh [MODS_DIR] [REPORT.json]
# MODS_DIR: 1.21.1 Fabric mods (copied into a fresh game folder; GAME=DIR uses that folder and
# its mods/ instead). Fabric API comes along unless the mods hold their own. Needs fetch120.py --runtime fabric121.
# Java: HORIZON_JAVA_HOME, JAVA_HOME, /usr/lib/jvm/default (Arch), then java on the PATH.
# The same boot through Rust and the socket: cargo test -p horizon-jvm-remote --test boot121
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
# Java: HORIZON_JAVA_HOME, JAVA_HOME; else the best JDK under /usr/lib/jvm (25 if there is one,
# then the newest of 21-24: what boot121.rs's java() picks), then javac on the PATH.
JAVA_HOME=${HORIZON_JAVA_HOME:-${JAVA_HOME:-}}
if [ -z "$JAVA_HOME" ]; then
  BEST=""; BEST_RANK=-1
  for home in /usr/lib/jvm/* "$HOME"/.sdkman/candidates/java/* "$HOME"/.jdks/*; do
    [ -x "$home/bin/javac" ] || continue
    major=$(sed -n 's/^JAVA_VERSION="\([0-9]*\).*/\1/p' "$home/release" 2>/dev/null | head -1)
    [ -n "$major" ] || continue
    if [ "$major" -eq 25 ]; then rank=1000
    elif [ "$major" -ge 21 ] && [ "$major" -lt 25 ]; then rank=$major
    elif [ "$major" -gt 25 ]; then rank=$((500 - major))
    else continue; fi
    [ "$rank" -gt "$BEST_RANK" ] && { BEST=$home; BEST_RANK=$rank; }
  done
  if [ -n "$BEST" ]; then JAVA_HOME=$BEST
  else JAVA_HOME=$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")"); fi
fi
CACHE=${HORIZON_121_CACHE:-$HOME/.cache/horizon-121}/1.21.1
LAUNCH=$CACHE/launch.json
[ -f "$LAUNCH" ] || { echo "run tools/java_bridge/fetch120.py --runtime fabric121 first"; exit 1; }
REPORT=$(realpath -m "${2:-$PWD/report121.json}")
field() { python3 -I -c "import json,sys;d=json.load(open(sys.argv[1]));v=d[sys.argv[2]];print(':'.join(v) if isinstance(v,list) else v)" "$LAUNCH" "$1"; }
CP=$(field class_path)
TMP=$(mktemp -d); trap 'rm -rf "$TMP"' EXIT
"$JAVA_HOME/bin/javac" -proc:none -nowarn --release 21 -d "$TMP/boot" \
  "$ROOT"/crates/horizon-jvm/java/dev/horizonlab/bridge/remote/*.java \
  "$ROOT"/crates/horizon-jvm/java/dev/horizonlab/bridge/r121/*.java
GAME=${GAME:-$(mktemp -d)}
mkdir -p "$GAME/mods"
[ -n "${1:-}" ] && cp "$1"/*.jar "$GAME/mods/"
MODS_ADD=()
ls "$GAME/mods" | grep -q '^fabric-api-' || MODS_ADD+=("$(field fabric_api)")
# FACTS=FILE: with build121.sh's platform121.jar, also write the content facts (the oracle
# horizon-port-pack's carry-over reads) to FILE.
EXTRA=()
if [ -n "${FACTS:-}" ]; then
  PLATFORM=$CACHE/horizon/platform121.jar
  [ -f "$PLATFORM" ] || { echo "run tools/java_bridge/build121.sh first"; exit 1; }
  MODS_ADD+=("$PLATFORM"); EXTRA=(--facts "$(realpath -m "$FACTS")")
fi
ADD=()
[ ${#MODS_ADD[@]} -gt 0 ] && ADD=(--add-mods "$(IFS=:; echo "${MODS_ADD[*]}")")
# What 1.21.1's libraries need from a newer Java (horizon-jvm-remote's boot121.rs does the same).
MAJOR=$("$JAVA_HOME/bin/java" -XshowSettings:properties -version 2>&1 | sed -n 's/^ *java.specification.version = //p')
OPTS=()
[ "${MAJOR%%.*}" -ge 22 ] 2>/dev/null && OPTS+=(--enable-native-access=ALL-UNNAMED)
[ "${MAJOR%%.*}" -ge 24 ] 2>/dev/null && OPTS+=(--sun-misc-unsafe-memory-access=allow)
echo "game folder: $GAME, Java $MAJOR"
cd "$GAME"
"$JAVA_HOME/bin/java" -Xmx${XMX:-3G} "${OPTS[@]}" -cp "$TMP/boot:$CP" dev.horizonlab.bridge.r121.Boot121 \
  "${EXTRA[@]}" --report "$REPORT" --game-jar "$(field game_jar)" --mappings "$(field mojang_mappings)" \
  --game-dir "$GAME" "${ADD[@]}"
python3 -I - "$REPORT" <<'PY'
import json, sys
r = json.load(open(sys.argv[1]))
failed = [f"{m} {k}: {v}" for m, e in r["entrypoints"].items() for k, v in e.items() if v != "ok"]
print(f"{len(r['mods'])} mods, {len(r['blocks'])} blocks, {len(r['items'])} items in {r['start_ms']} ms on Java {r['java']}")
print(f"entrypoints failed: {len(failed)}" + "".join("\n  " + f for f in failed))
over = r.get("dependency_overrides") or {}
print(f"loader ranges overridden: {len(over)}" + "".join(f"\n  {m} (declares {o['fabricloader']}, {o['by']})" for m, o in over.items()))
print(f"problems: {r['problems'] or 'none'}")
PY
