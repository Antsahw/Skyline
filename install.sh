#!/usr/bin/env bash
# Installs Skyline on Linux: builds it from this folder and sets it up in the official Horizon
# launcher, which has the Microsoft sign-in (docs/skyline-dev.md, 5).
# Download that launcher yourself first and leave it in Downloads (README.md has the link).
#
#   ./install.sh                       everything: game files, mod runtimes, the game, the launcher
#   ./install.sh --launcher FILE       the launcher you downloaded (the .tar.gz or the program in it)
#   ./install.sh --mods 1.21.1         only these Minecraft versions' mods (comma-separated:
#                                      1.21.1, 1.20.1, 1.7.10; "none" for 26.3 only)
#   ./install.sh --pack FOLDER         also play this game folder (its mods, worlds) where it is
#   ./install.sh --args "--dark-guis"  the game's own arguments
#   ./install.sh --heap 6G             memory for each mod runtime (default: chosen by itself)
#   ./install.sh --setup-only          skip the building: put the game already built in the launcher
#   ./install.sh --user                only for you: no password asked, no horizon-launcher command
#   ./install.sh --minecraft-dir DIR   where your Minecraft is (default: ~/.minecraft)
#
# Run it again after pulling or changing Skyline. The launcher is installed for the whole computer
# (/opt/skyline, the command /usr/local/bin/horizon-launcher and a menu entry), which asks for your
# password when something there changes. Skyline itself, the mods and worlds are yours, in
# ~/.local/share/skyline (SKYLINE_HOME); the mod runtimes are in ~/.cache.
# The launcher is used as it is and does not update itself.
set -euo pipefail

# The launcher this was tried with, the nearest to Skyline's own code.
LAUNCHER_VERSION=0.2.113
LAUNCHER_PAGE="https://github.com/horizon-rust/horizon/releases/tag/launcher%40$LAUNCHER_VERSION"
LAUNCHER_FILE=horizon-launcher-linux-x86_64.tar.gz

repo="$(cd "$(dirname "$(readlink -f "$0")")" && pwd)"
data="${XDG_DATA_HOME:-$HOME/.local/share}"
home="${SKYLINE_HOME:-$data/skyline}"
mods=1.21.1,1.20.1,1.7.10
pack= args= heap= build=1 minecraft= system=1 launcher=
# Only for trying this script: a folder that stands in for / in the system part.
root="${SKYLINE_ROOT:-}"

say() { printf '\n\033[1m==> %s\033[0m\n' "$*"; }
die() { echo "install: $*" >&2; exit 1; }

while [ $# -gt 0 ]; do
    case "$1" in
        --mods) mods="${2:?--mods needs a list}"; shift 2 ;;
        --launcher) launcher="$(readlink -f "${2:?--launcher needs a file}")"; shift 2 ;;
        --pack) pack="$(readlink -f "${2:?--pack needs a folder}")"; shift 2 ;;
        --args) args="${2?--args needs a text}"; shift 2 ;;
        --heap) heap="${2:?--heap needs a size}"; shift 2 ;;
        --minecraft-dir) minecraft="$(readlink -f "${2:?--minecraft-dir needs a folder}")"; shift 2 ;;
        --setup-only) build=; shift ;;
        --user) system=; shift ;;
        -h | --help) sed -n '2,/^set -/p' "$0" | sed '$d; s/^# \{0,1\}//'; exit 0 ;;
        *) die "unknown option $1 (see --help)" ;;
    esac
done
for v in ${mods//,/ }; do
    case "$v" in 1.21.1 | 1.20.1 | 1.7.10 | none) ;; *) die "no bridge for $v mods" ;; esac
done
wants() { case ",$mods," in *",$1,"*) return 0 ;; *) return 1 ;; esac; }
[ -z "$pack" ] || [ -d "$pack" ] || die "$pack is not a folder"
case "$args" in *"'"*) die "--args can't hold a single quote" ;; esac
[ "$(id -u)" != 0 ] || die "run this as yourself, not with sudo: it asks when it needs to"
[ "$(uname -s)-$(uname -m)" = Linux-x86_64 ] || die "this script is for 64-bit x86 Linux"

version="$(python3 -I -c 'import json,sys; print(json.load(open(sys.argv[1]))["minecraft"]["version"])' \
    "$repo/research-lock.json")" || die "Python 3 is needed"
game="$repo/target/fast/horizon-client"
server="$repo/target/fast/horizon-server"
files="$repo/.local/horizon-client/$version"

# ---- What the computer needs
missing=()
need() { command -v "$1" > /dev/null || missing+=("$2"); }
need tar tar
if [ -n "$build" ]; then
    need cargo "Rust (https://rustup.rs)"
    need cc "a C compiler (gcc or clang)"
    need pkg-config pkg-config
    if command -v pkg-config > /dev/null; then
        pkg-config --exists alsa || missing+=("ALSA's headers (libasound2-dev, alsa-lib-devel or alsa-lib)")
        pkg-config --exists libudev || missing+=("udev's headers (libudev-dev, systemd-devel or systemd-libs)")
    fi
    # A JDK 25, not only a runtime.
    jdk() { [ -x "$1/bin/javac" ] && grep -q '^JAVA_VERSION="25' "$1/release" 2> /dev/null; }
    java=
    for dir in "${JAVA_HOME:-}" /usr/lib/jvm/* "$HOME"/.jdks/* "$HOME"/.sdkman/candidates/java/*; do
        if [ -n "$dir" ] && jdk "$dir"; then java="$(readlink -f "$dir")"; break; fi
    done
    if [ -n "$java" ]; then export JAVA_HOME="$java"; else missing+=("a Java 25 JDK (openjdk-25-jdk, java-25-openjdk-devel or jdk-openjdk)"); fi
fi
if [ ${#missing[@]} -gt 0 ]; then
    echo "Install these first, then run this again:" >&2
    printf '  - %s\n' "${missing[@]}" >&2
    exit 1
fi
# The launcher: the file given, else the one set up before, else the download where browsers put it.
bin="$home/horizon-launcher"
if [ -z "$launcher" ] && [ ! -x "$bin" ]; then
    downloads="$(xdg-user-dir DOWNLOAD 2> /dev/null || true)"
    for file in "$downloads/$LAUNCHER_FILE" "$HOME/Downloads/$LAUNCHER_FILE" "$repo/$LAUNCHER_FILE"; do
        if [ -f "$file" ]; then launcher="$file"; break; fi
    done
fi
if [ -n "$launcher" ]; then
    [ -f "$launcher" ] || die "$launcher is not a file"
elif [ ! -x "$bin" ]; then
    echo "Skyline is played from the official Horizon launcher. Download it first:" >&2
    echo "  1. open $LAUNCHER_PAGE" >&2
    echo "  2. download $LAUNCHER_FILE and leave it in Downloads" >&2
    echo "  3. run this again (somewhere else: --launcher FILE)" >&2
    exit 1
fi
# The older versions' own game jars: from the player's Minecraft launcher, never downloaded.
if [ -n "$build" ]; then
    look=()
    if wants 1.21.1 && [ ! -f "${HORIZON_121_CACHE:-$HOME/.cache/horizon-121}/1.21.1/versions/1.21.1.jar" ]; then look+=(1.21.1); fi
    if wants 1.20.1 && [ ! -f "${HORIZON_120_CACHE:-$HOME/.cache/horizon-120}/1.20.1/versions/1.20.1.jar" ]; then look+=(1.20.1); fi
    if wants 1.7.10 && [ ! -f "${HORIZON_1710_CACHE:-$HOME/.cache/horizon-1710}/10.13.4.1614/versions/1.7.10.jar" ]; then look+=(1.7.10); fi
    if [ ${#look[@]} -gt 0 ]; then
        python3 -I "$repo/tools/java_bridge/own_minecraft.py" "${look[@]}" ||
            die "or leave versions out with --mods (now: $mods)"
    fi
fi
# The runtimes' jars and the launcher's copy of the game must not change under a running game.
# (The launcher runs the game for a moment to ask what it can do: that ends by itself.)
for _ in 1 2 3 4 5 6 7 8 9 10; do pgrep -x horizon-client > /dev/null || break; sleep 0.5; done
if pgrep -x horizon-client > /dev/null; then die "close the game first"; fi

if [ -n "$build" ]; then
    cd "$repo"
    if [ ! -f "$files/horizon-resources.json" ]; then
        say "Preparing the game files from your own Minecraft $version"
        from=()
        [ -z "$minecraft" ] || from=(--minecraft-dir "$minecraft")
        cargo run --release -p horizon-prepare -- --prepare ${from[@]+"${from[@]}"} ||
            die "that needs Minecraft $version, started once in the official Minecraft launcher (another folder: --minecraft-dir)"
        cargo run --release -p horizon-prepare -- sounds ${from[@]+"${from[@]}"} ||
            echo "No sounds found: the game will be silent."
    fi

    if ! wants none; then
        echo "The older versions' runtimes download files from Mojang, Fabric, NeoForge and Forge, among them"
        echo "Minecraft's 1.21.1 server. Using them means agreeing to Minecraft's EULA: https://aka.ms/MinecraftEULA"
    fi
    # The runtimes are fetched once; the bridge's own jars are built each time (they must fit the game).
    tool="$repo/tools/java_bridge"
    if wants 1.21.1; then
        say "The 1.21.1 runtimes (NeoForge and Fabric)"
        cache="${HORIZON_121_CACHE:-$HOME/.cache/horizon-121}/1.21.1"
        [ -f "$cache/launch.json" ] || python3 -I "$tool/fetch120.py" --runtime fabric121
        "$tool/build121.sh"
        [ -f "$cache/neoforge/launch.json" ] || python3 -I "$tool/fetch121neo.py"
        "$tool/build121neo.sh"
    fi
    if wants 1.20.1; then
        say "The 1.20.1 runtimes (Fabric and Forge)"
        cache="${HORIZON_120_CACHE:-$HOME/.cache/horizon-120}/1.20.1"
        [ -f "$cache/launch.json" ] || python3 -I "$tool/fetch120.py"
        "$tool/build120.sh"
        [ -d "$cache/forge" ] || python3 -I "$tool/fetch120forge.py"
        "$tool/build120forge.sh"
    fi
    if wants 1.7.10; then
        say "The 1.7.10 runtime (Forge)"
        [ -f "${HORIZON_1710_CACHE:-$HOME/.cache/horizon-1710}/10.13.4.1614/launch.json" ] ||
            python3 -I "$tool/fetch1710.py" --no-assets
        "$tool/build1710.sh"
    fi

    say "Building the game (the first time takes long)"
    features=horizon-client/java-mods
    if wants 1.21.1; then features+=,horizon-client/java-mods-121; fi
    if wants 1.20.1; then features+=,horizon-client/java-mods-120; fi
    if wants 1.7.10; then features+=,horizon-client/java-mods-1710; fi
    CARGO_TARGET_DIR="$repo/target" cargo build --profile fast -p horizon-game --bin horizon-client \
        --features "$features"
    CARGO_TARGET_DIR="$repo/target" cargo build --profile fast -p horizon-server --bin horizon-server
fi
[ -x "$game" ] || die "no built game at $game: run this without --setup-only"
[ -x "$server" ] || die "no server program at $server: run this without --setup-only"
[ -f "$files/horizon-resources.json" ] || die "no game files at $files: run this without --setup-only"

# ---- The launcher, in a home of its own: a Horizon launcher you have stays as it is
export HORIZON_LAUNCHER_HOME="$home/launcher" HORIZON_HOME="$home/game" HORIZON_LAUNCHER_NO_SELF_UPDATE=1
mkdir -p "$HORIZON_LAUNCHER_HOME/versions" "$HORIZON_HOME/instances"
if [ -n "$launcher" ]; then
    part="$(mktemp -d "$home/launcher.XXXXXX")"
    trap 'rm -rf "$part"' EXIT
    case "$launcher" in
        *.tar.gz | *.tgz) tar -xzf "$launcher" -C "$part" horizon-launcher || die "$launcher holds no horizon-launcher" ;;
        *) cp "$launcher" "$part/horizon-launcher" ;;
    esac
    chmod +x "$part/horizon-launcher"
    case "$("$part/horizon-launcher" --version 2> /dev/null)" in
        "horizon-launcher $LAUNCHER_VERSION") ;;
        "horizon-launcher "*) echo "Note: Skyline was tried with launcher $LAUNCHER_VERSION, this is another version." ;;
        *) die "$launcher is not the Horizon launcher for Linux" ;;
    esac
    mv "$part/horizon-launcher" "$bin"
    rm -rf "$part"
fi
if [ ! -f "$HORIZON_LAUNCHER_HOME/settings.json" ]; then
    # It has the menu entry below, not one of its own.
    # And the older Minecraft versions shown: Skyline's is one.
    echo '{"desktop_entry": false, "show_outdated_versions": true}' > "$HORIZON_LAUNCHER_HOME/settings.json"
fi
"$bin" settings install-new-versions off > /dev/null
"$bin" settings prune-old-versions off > /dev/null

# ---- Skyline in it
say "Putting Skyline in the launcher"
if [ -n "$pack" ]; then
    id="$(basename "$pack" | tr '[:upper:]' '[:lower:]' | tr -cs 'a-z0-9' - | sed 's/^-//; s/-$//')"
    id="${id:-pack}"
    link="$HORIZON_HOME/instances/$id"
    [ -e "$link" ] || ln -s "$pack" "$link"
    [ "$(readlink -f "$link")" = "$pack" ] || die "$link is something else: not touched"
else
    id=skyline
    mkdir -p "$HORIZON_HOME/instances/$id"
    for dir in mods-java mods-java-neoforge-1.21.1 mods-java-fabric-1.21.1 mods-java-1.20.1 \
        mods-java-forge-1.20.1 mods-java-1.7.10; do
        mkdir -p "$HORIZON_HOME/instances/$id/$dir"
    done
fi
"$bin" instance select "$id" > /dev/null

# The launcher imports a game onto a version it has, and offers none for Minecraft $version any more:
# this checkout stands in for one while it does.
base=v0.0.0-skyline
stand_in="$HORIZON_LAUNCHER_HOME/versions/$base"
rm -rf "$stand_in"
trap 'rm -rf "$stand_in"' EXIT
mkdir -p "$stand_in/crates/horizon-prepare"
cp "$repo/research-lock.json" "$repo/LICENSE" "$stand_in/"
cp -r "$repo/crates/horizon-prepare/." "$stand_in/crates/horizon-prepare/"
cp "$game" "$stand_in/horizon-client"
# With Skyline's prepared files in it from the start: the launcher registers what it imports, and the
# game refuses files that aren't. A copy, as the launcher may write there.
mkdir -p "$stand_in/.local/horizon-client"
cp -r --reflink=auto "$files" "$stand_in/.local/horizon-client/$version"
touch "$stand_in/.installed"
import() {
    "$bin" --json import-build --version "$base" --trust-unsigned "$game" |
        python3 -I -c 'import json,sys; print(json.load(sys.stdin)["imported"])'
}
# The launcher's "Horizon" instance taken off its list still holds the build it played: back while this runs.
hidden="$(python3 -I -c '
import json, sys
print("yes" if json.load(open(sys.argv[1])).get("default_hidden") else "")' "$HORIZON_LAUNCHER_HOME/instances.json" 2> /dev/null || true)"
[ -z "$hidden" ] || "$bin" instance restore > /dev/null
# The instances that play an earlier Skyline of this script, or no version of their own (as the launcher's
# "Horizon" one, which would hold an old build): they all move to this one.
playing="$("$bin" --json instance list | python3 -I -c '
import json, os, sys
versions, base = sys.argv[1:]
for i in json.load(sys.stdin):
    if not i.get("pinned"):
        if not i.get("java"):
            print(i["id"])
        continue
    try:
        record = json.load(open(os.path.join(versions, i["pinned"], "imported.json")))
    except (OSError, ValueError):
        continue
    if record.get("base") == base:
        print(i["id"])' "$HORIZON_LAUNCHER_HOME/versions" "$base")"
tag="$(import)"
if ! cmp -s "$files/horizon-resources.json" \
    "$HORIZON_LAUNCHER_HOME/versions/$tag/.local/horizon-client/$version/horizon-resources.json"; then
    # The same game as before with other files: made again, once nothing plays it.
    for i in $playing "$id"; do "$bin" instance version "$i" "$base" > /dev/null; done
    "$bin" remove "$tag" > /dev/null
    tag="$(import)"
fi
rm -rf "$stand_in"
for i in $playing "$id"; do "$bin" instance version "$i" "$tag" > /dev/null; done

# The program that hosts servers, which an imported build has none of: with it they can be Skyline's too.
cp "$server" "$HORIZON_LAUNCHER_HOME/versions/$tag/horizon-server"
# Servers run a copy of their own, made with the first of them: that copy is this build now, unless one is on.
runtime="$HORIZON_LAUNCHER_HOME/server-runtime/current"
if [ -L "$runtime" ] &&
    { [ "$(basename "$(readlink "$runtime")")" != "$tag" ] || ! cmp -s "$server" "$runtime/horizon-server"; }; then
    on="$("$bin" --json servers list | python3 -I -c '
import json, sys
print("\n".join(s["name"] for s in json.load(sys.stdin) if s.get("phase") != "stopped"))')"
    if [ -n "$on" ]; then
        echo "Servers keep the earlier build: stop them and run this again ($(tr '\n' ' ' <<< "$on"))."
    elif [ "$(basename "$(readlink "$runtime")")" = "$tag" ]; then
        # The same game with another server program.
        cp "$server" "$runtime/horizon-server.new"
        mv "$runtime/horizon-server.new" "$runtime/horizon-server"
    else
        before="$(readlink "$runtime")"
        rm "$runtime"
        "$bin" servers set-up --version "$tag" > /dev/null || { ln -s "$before" "$runtime"; die "the servers could not be moved to this build"; }
    fi
fi

env="HORIZON_MORE_SPRITE_ARRAYS=1 HORIZON_ACQUIRE_FENCE=0"
[ -z "$heap" ] || env+=" HORIZON_RUNTIME_HEAP=$heap"
wrapper=
[ -z "$args" ] || wrapper="sh -c 'exec \"\$@\" $args' sh"
gpu=off
[ ! -d /proc/driver/nvidia/gpus ] || gpu=on
"$bin" instance launch "$id" --env "$env" --wrapper "$wrapper" --dedicated-gpu "$gpu" > /dev/null

# Builds of before that no instance plays.
used="$("$bin" --json instance list | python3 -I -c '
import json, sys
print("\n".join(str(i.get("pinned")) for i in json.load(sys.stdin)))')"
for old in "$HORIZON_LAUNCHER_HOME"/versions/imported-*; do
    old="$(basename "$old")"
    grep -qxF "$old" <<< "$used" || "$bin" remove "$old" > /dev/null || echo "The earlier build $old stays installed."
done
[ -z "$hidden" ] || "$bin" instance delete horizon > /dev/null

# ---- How to start it
mine="# Starts the Skyline launcher (written by Skyline's install.sh)."
icon=packaging/icons/hicolor/256x256/apps/horizon.png
start() { # the launcher's program
    cat << START
#!/bin/sh
$mine
home="\${SKYLINE_HOME:-\${XDG_DATA_HOME:-\$HOME/.local/share}/skyline}"
export HORIZON_LAUNCHER_HOME="\$home/launcher" HORIZON_HOME="\$home/game" HORIZON_LAUNCHER_NO_SELF_UPDATE=1
# For the instances made in the launcher's window too: room for many mods' textures, no wait between frames.
export HORIZON_MORE_SPRITE_ARRAYS=1 HORIZON_ACQUIRE_FENCE=0
exec "$1" "\$@"
START
}
entry() { # what to start, the icon
    cat << ENTRY
[Desktop Entry]
Type=Application
Name=Horizon
GenericName=Game launcher
Comment=The Horizon launcher, with Skyline in it
Exec="$1"
Icon=$2
Terminal=false
Categories=Game;
Keywords=Skyline;Minecraft;
ENTRY
}
start "$bin" > "$home/skyline"
chmod +x "$home/skyline"
own_entry="$data/applications/skyline.desktop"
command="$home/skyline"

if [ -n "$system" ]; then
    command=/usr/local/bin/horizon-launcher
    stage="$home/system"
    rm -rf "$stage"
    mkdir -p "$stage/opt/skyline" "$stage/usr/local/bin" "$stage/usr/local/share/applications"
    cp "$bin" "$stage/opt/skyline/horizon-launcher"
    cp "$repo/$icon" "$stage/opt/skyline/horizon.png"
    start /opt/skyline/horizon-launcher > "$stage$command"
    entry "$command" /opt/skyline/horizon.png > "$stage/usr/local/share/applications/skyline.desktop"
    if [ -e "$root$command" ] && ! grep -qF "$mine" "$root$command"; then
        rm -rf "$stage"
        die "$command is another program's: move it away, or run this with --user"
    fi
    changed=()
    while IFS= read -r file; do
        cmp -s "$stage/$file" "$root/$file" || changed+=("$file")
    done < <(cd "$stage" && find . -type f | sed 's,^\./,,')
    if [ ${#changed[@]} -gt 0 ]; then
        say "Installing the launcher for the whole computer (asks for your password)"
        as_root=(sudo)
        [ -z "$root" ] || as_root=()
        for file in "${changed[@]}"; do
            mode=644
            case "$file" in *horizon-launcher) mode=755 ;; esac
            "${as_root[@]}" install -D -m "$mode" "$stage/$file" "$root/$file" ||
                die "not installed for the whole computer: run this again, or with --user"
        done
    fi
    rm -rf "$stage"
    # The menu entry of an install with --user, or of before this one.
    if grep -qsF "$home/skyline" "$own_entry"; then rm "$own_entry"; fi
else
    mkdir -p "$data/applications"
    cp "$repo/$icon" "$home/horizon.png"
    entry "$home/skyline" "$home/horizon.png" > "$own_entry"
fi

say "Skyline is ready"
echo "Start the launcher from the applications menu (Horizon) or with $command"
echo "Sign in with Microsoft there, then press Play."
echo "Mods and worlds: $(readlink -f "$HORIZON_HOME/instances/$id")"
