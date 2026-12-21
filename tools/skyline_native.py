#!/usr/bin/env python3
"""Builds Skyline with the native mods in `native-mods/`, as the launcher's native build does.

The launcher can't build the 1.20.1 bridge, so this does its steps by hand:

1. installs horizon-mixins at the commit each mod names (`horizon-native.json`'s `mixins`) into
   `.local/native/tools/<commit>/`, once;
2. copies this checkout's source (tracked and new files, not ignored ones) to
   `.local/native/source/`, pinning the mods to this checkout's commit: they were made for a
   newer Horizon, and `horizon-mixins` refuses them otherwise;
3. applies the mods (`horizon-mixins apply`) and copies only what changed into
   `.local/native/stage/`, so Cargo's next build recompiles only what the mods touch;
4. links this checkout's `.local/minecraft` and `.local/bridge` into the stage, where the 26.3
   bridge's build looks for the prepared game;
5. builds the game there into this checkout's `target/` (the dependencies are shared).

    python3 tools/skyline_native.py                  # fast profile, both Java bridges
    HORIZON_JAVA_MODS=1 target/fast/horizon-client --resources .local/horizon-client/26.3 --world W
                                                     # the 26.3 mods (mods-java/) run only with it
    python3 tools/skyline_native.py --release
    python3 tools/skyline_native.py --features java-mods-120

The game is then `target/<profile>/horizon-client`, as from a plain build. Native mods are native
code with your rights: build only mods whose source you trust.
"""

import argparse
import re
import filecmp
import json
import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
MODS = ROOT / "native-mods"
WORK = ROOT / ".local" / "native"
MIXINS_GIT = "https://github.com/horizon-rust/horizon-mixins"
# horizon-mixins' commit for a mod that names none (the launcher's MIXINS_REV).
DEFAULT_MIXINS = "e8cd0aa38cffef49cb2e088ef716baa107148c02"
EXE = ".exe" if os.name == "nt" else ""


def run(cmd, **kw):
    print("+", " ".join(str(c) for c in cmd), flush=True)
    subprocess.run([str(c) for c in cmd], check=True, **kw)


def bundles():
    """The mods' bundles: folders of `native-mods/` with a `horizon-mixin.toml`."""
    if not MODS.is_dir():
        return []
    return sorted(p for p in MODS.iterdir() if (p / "horizon-mixin.toml").is_file())


def mixins_commit(mods):
    commits = set()
    for mod in mods:
        meta = mod / "horizon-native.json"
        if meta.is_file():
            commits.add(json.loads(meta.read_text(encoding="utf-8")).get("mixins") or DEFAULT_MIXINS)
        else:
            commits.add(DEFAULT_MIXINS)
    if len(commits) > 1:
        sys.exit(f"the mods need different horizon-mixins commits: {sorted(commits)}")
    return commits.pop()


def tool(commit):
    """horizon-mixins at `commit`, built once."""
    root = WORK / "tools" / commit
    exe = root / "bin" / f"horizon-mixins{EXE}"
    if not exe.is_file():
        run(["cargo", "install", "--locked", "--git", MIXINS_GIT, "--rev", commit,
             "--root", root, "horizon-mixins-cli"])
    return exe


def source_files():
    out = subprocess.run(
        ["git", "ls-files", "-z", "--cached", "--others", "--exclude-standard"],
        cwd=ROOT, check=True, capture_output=True).stdout
    for name in out.decode().split("\0"):
        path = ROOT / name
        # horizon-mixins refuses links; mods' own folder isn't game source.
        if name and not name.startswith(("native-mods/", "prof/")) and path.is_file() and not path.is_symlink():
            yield name


def copy_source(to, revision):
    if to.exists():
        shutil.rmtree(to)
    for name in source_files():
        dest = to / name
        dest.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(ROOT / name, dest)
    (to / ".horizon-revision").write_text(revision + "\n", encoding="utf-8")


def materialize(source):
    """The game's generated module lists (`include!(concat!(env!("OUT_DIR"), …))`) written out
    as plain `mod` items, since horizon-mixins does not follow includes."""
    run(["cargo", "run", "-q", "-p", "horizon-stage", "--bin", "horizon-stage",
         "--target-dir", ROOT / "target", "--", "materialize", source], cwd=ROOT)


PATH_UP = re.compile(r'^#\[path\s*=\s*"((?:\.\./)+[^"]+)"\]', re.M)


def fix_up_paths(source):
    """horizon-mixins refuses `#[path]`s with `..`: each such file of the client's source is
    copied under `__up__/` beside the module that names it, and the path points there."""
    # Its examples name the game's files with `#[path = "../src/..."]` too (not build.rs: its
    # paths are the build script's own, outside the crate's modules).
    crate = (source / "crates" / "horizon-client").resolve()
    root = source.resolve()
    files = [p for d in ("src", "examples") for p in (crate / d).rglob("*.rs")]
    for f in [p for p in files if "__up__" not in p.parts]:
        text = f.read_text(encoding="utf-8")
        if '#[path = "../' not in text:
            continue
        base = f.parent

        def fix(m):
            target = (base / m.group(1)).resolve()
            if not target.is_file():
                return m.group(0)
            here = Path("__up__") / target.relative_to(root)
            dest = base / here
            if not dest.exists():
                dest.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(target, dest)
                kids = target.with_suffix("")
                if kids.is_dir() and not dest.with_suffix("").exists():
                    shutil.copytree(kids, dest.with_suffix(""))
            return f'#[path = "{here.as_posix()}"]'

        new = PATH_UP.sub(fix, text)
        if new != text:
            f.write_text(new, encoding="utf-8")


def copy_mods(mods, to, revision):
    if to.exists():
        shutil.rmtree(to)
    to.mkdir(parents=True)
    for mod in mods:
        shutil.copytree(mod, to / mod.name)
        manifest = to / mod.name / "horizon-mixin.toml"
        lines = manifest.read_text(encoding="utf-8").splitlines()
        lines = [f'horizon_revision = "{revision}"' if l.startswith("horizon_revision") else l
                 for l in lines]
        manifest.write_text("\n".join(lines) + "\n", encoding="utf-8")


def sync(src, dest):
    """`dest` made the same as `src`, touching only the files that differ."""
    dest.mkdir(parents=True, exist_ok=True)
    seen = set()
    for dirpath, _, files in os.walk(src):
        rel = Path(dirpath).relative_to(src)
        for f in files:
            seen.add(rel / f)
            a, b = src / rel / f, dest / rel / f
            if not b.is_file() or not filecmp.cmp(a, b, shallow=False):
                b.parent.mkdir(parents=True, exist_ok=True)
                shutil.copy2(a, b)
    for dirpath, _, files in os.walk(dest):
        rel = Path(dirpath).relative_to(dest)
        for f in files:
            if rel / f not in seen:
                (dest / rel / f).unlink()
    # Folders the source no longer has: the game's module discovery reads every folder.
    for dirpath, dirs, files in os.walk(dest, topdown=False):
        if Path(dirpath) != dest and not os.listdir(dirpath):
            os.rmdir(dirpath)


def link_local(stage):
    """The checkout's prepared data where the stage's build scripts look for it.

    horizon-jvm's build compiles the 26.3 bridge's platform mod against the prepared game in
    `.local/minecraft` and Fabric API in `.local/bridge`, both beside its sources. The stage is a
    copy without `.local`, so that build found no game and left the platform mod out: the 26.3
    mods then ran without Horizon's hooks (their items, but no textures or names). Linked, not
    copied: the game is large. (Links stay out of the copied source: horizon-mixins refuses them.)
    """
    local = stage / ".local"
    local.mkdir(exist_ok=True)
    for name in ("minecraft", "bridge"):
        target, link = ROOT / ".local" / name, local / name
        if not target.exists() or link.exists() or link.is_symlink():
            continue
        try:
            link.symlink_to(target, target_is_directory=True)
        except OSError:
            if os.name != "nt":
                raise
            # Windows without the right to make links: a junction needs none.
            subprocess.run(["cmd", "/c", "mklink", "/J", str(link), str(target)], check=True,
                           capture_output=True)


def rebuild_platform_if_left_out(stage, target):
    """Has horizon-jvm's build script run again when its last run left the 26.3 platform mod out
    (an empty `horizon-platform.jar`, built before the stage could see the prepared game) and the
    game is there now: Cargo watches neither, so it would keep the empty jar."""
    outs = sorted((target / "build").glob("horizon-jvm-*/out/horizon-platform.jar"),
                  key=lambda p: p.stat().st_mtime)
    game = list((ROOT / ".local" / "minecraft").glob("*/jars/client.jar"))
    if outs and outs[-1].stat().st_size == 0 and game:
        print("the last build left the 26.3 platform mod out: building it again", flush=True)
        (stage / "crates" / "horizon-jvm" / "build.rs").touch()


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--release", action="store_true", help="the release profile instead of fast")
    # java-mods-dev: the 26.3 bridge runs outside the launcher with HORIZON_JAVA_MODS=1
    # (it implies java-mods); a player's build comes from the launcher, not from here.
    ap.add_argument("--features", default="java-mods-dev,java-mods-120,java-mods-121,java-mods-1710")
    ap.add_argument("-j", "--jobs", help="Cargo's build jobs")
    ap.add_argument("--check", action="store_true", help="`cargo check` the staged game, no build")
    args = ap.parse_args()

    mods = bundles()
    if not mods:
        sys.exit(f"no native mods in {MODS}")
    print("native mods:", ", ".join(m.name for m in mods))
    revision = subprocess.run(["git", "rev-parse", "HEAD"], cwd=ROOT, check=True,
                              capture_output=True, text=True).stdout.strip()
    exe = tool(mixins_commit(mods))
    with tempfile.TemporaryDirectory(dir=WORK) as tmp:
        tmp = Path(tmp)
        copy_source(tmp / "source", revision)
        materialize(tmp / "source")
        fix_up_paths(tmp / "source")
        copy_mods(mods, tmp / "mods", revision)
        run([exe, "apply", "--workspace", tmp / "source", "--mods", tmp / "mods", "--out", tmp / "out"])
        sync(tmp / "out", WORK / "stage")
    link_local(WORK / "stage")
    profile = "release" if args.release else "fast"
    rebuild_platform_if_left_out(WORK / "stage", ROOT / "target" / profile)
    # The binary is horizon-game's; the Java bridge's features are horizon-client's.
    cmd = ["cargo", "check" if args.check else "build", "--offline", "--profile", profile,
           "-p", "horizon-game", "--bin", "horizon-client", "--target-dir", ROOT / "target"]
    if args.features:
        cmd += ["--features", ",".join(f if "/" in f else f"horizon-client/{f}"
                                       for f in args.features.split(",") if f)]
    if args.jobs:
        cmd += ["-j", args.jobs]
    run(cmd, cwd=WORK / "stage")
    if not args.check:
        print(f"built: {ROOT / 'target' / profile / ('horizon-client' + EXE)}")


if __name__ == "__main__":
    WORK.mkdir(parents=True, exist_ok=True)
    main()
