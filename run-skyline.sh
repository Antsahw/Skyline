#!/usr/bin/env bash
# Builds the game, then every Java bridge jar, then runs it.
#   ./run-skyline.sh                 everything, world MyWorld
#   WORLD="New World" ./run-skyline.sh
#   SKIP_BUILD=1 ./run-skyline.sh    just run
set -euo pipefail
cd "$(dirname "$(readlink -f "$0")")"

if [ -z "${SKIP_BUILD:-}" ]; then
    echo "== game (Rust) =="
    cargo build --profile fast -p horizon-game --bin horizon-client \
        --features horizon-client/java-mods-dev,horizon-client/java-mods-120,horizon-client/java-mods-121,horizon-client/java-mods-1710

    for s in build120 build120forge build121 build121neo build1710; do
        echo "== $s =="
        "tools/java_bridge/$s.sh"
    done
fi

export HORIZON_JAVA_MODS=1
export HORIZON_SOUND_LOG=1
export HORIZON_ACQUIRE_FENCE=0
export __NV_PRIME_RENDER_OFFLOAD=1
export __VK_LAYER_NV_optimus=NVIDIA_only
export __GLX_VENDOR_LIBRARY_NAME=nvidia

echo "== run =="
target/fast/horizon-client --resources .local/horizon-client/26.3 --world "${WORLD:-MyWorld}" "$@" 2>&1 | tee horizon-debug.log
