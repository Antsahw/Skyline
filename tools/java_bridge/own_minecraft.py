#!/usr/bin/env python3
"""The game's own jar of an older Minecraft, from the copy a launcher on this computer already has.

    python3 -I tools/java_bridge/own_minecraft.py 1.21.1 1.20.1     are they here? (exit 1: not all)

Skyline doesn't download Minecraft itself: the player's launcher does, for an account that owns it
(NOTICE.md). The jar is Mojang's, byte for byte: only one with the SHA-1 below is taken. Another
launcher's folder: HORIZON_MINECRAFT_DIRS (several with `:`, `;` on Windows), searched whole.
"""
import glob, hashlib, os, shutil, sys

# Mojang's client jars, by the SHA-1 its version files give.
SHA1 = {
    "1.21.1": "30c73b1c5da787909b2f73340419fdf13b9def88",
    "1.20.1": "0c3ec587af28e5a785c0b4a7b8a30f9a8f78f838",
    "1.7.10": "e80d9b3bf5085002218d4be59e668bac718abbc6",
}


def places(version, home, env):
    """Where launchers keep `version`'s jar, as glob patterns."""
    share = env.get("XDG_DATA_HOME") or os.path.join(home, ".local", "share")
    roots = [share, os.path.join(home, "Library", "Application Support")]
    roots += [env[k] for k in ("APPDATA", "LOCALAPPDATA") if env.get(k)]
    # Flatpaks: each app has a data folder of its own.
    apps = os.path.join(home, ".var", "app", "*")
    roots += [os.path.join(apps, "data"), os.path.join(apps, ".local", "share")]
    own = [home, os.path.join(apps), os.path.join(home, "Library", "Application Support")]
    out = [os.path.join(r, m, "versions", version + "*", "*.jar") for r in own + roots for m in (".minecraft", "minecraft")]
    for r in roots:
        for app in ("PandoraLauncher*",):
            out.append(os.path.join(r, app, "libraries", "net", "minecraft", version, "*.jar"))
        for app in ("PrismLauncher", "multimc", "MultiMC", "PolyMC"):
            out.append(os.path.join(r, app, "libraries", "com", "mojang", "minecraft", version, "*.jar"))
        out.append(os.path.join(r, "ModrinthApp", "meta", "versions", version + "*", "*.jar"))
        for app in ("atlauncher", "ATLauncher"):
            out.append(os.path.join(r, app, "libraries", "net", "minecraft", "client", version, "*.jar"))
    return out


def sha1(path):
    h = hashlib.sha1()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def find(version, home=None, env=None, expected=None):
    """The path of `version`'s jar in a launcher here, or None."""
    env = os.environ if env is None else env
    home = home or os.path.expanduser("~")
    expected = expected or SHA1[version]
    extra = [d for d in env.get("HORIZON_MINECRAFT_DIRS", "").split(os.pathsep) if d]
    patterns = [os.path.join(glob.escape(d), "**", f"*{version}*.jar") for d in extra] + places(version, home, env)
    for pattern in patterns:
        for path in sorted(glob.glob(pattern, recursive=True, include_hidden=True)):
            try:
                if sha1(path) == expected:
                    return path
            except OSError:
                continue
    return None


def missing(versions):
    """What to tell the player when `versions` are in no launcher here."""
    names = " and ".join(versions)
    return (f"Minecraft {names} is not on this computer yet. Start {'it' if len(versions) == 1 else 'each'} once in your "
            "Minecraft launcher (the official one, Pandora, Prism, Modrinth, ATLauncher...), without mods, to the title "
            "screen, then run this again. For a launcher somewhere else: HORIZON_MINECRAFT_DIRS=its folder.")


def place(version, target):
    """Puts `version`'s jar at `target` unless it is there already; stops when no launcher has it."""
    if os.path.exists(target) and sha1(target) == SHA1[version]:
        return target
    found = find(version)
    if found is None:
        raise SystemExit(missing([version]))
    os.makedirs(os.path.dirname(target), exist_ok=True)
    shutil.copyfile(found, target + ".tmp")
    if sha1(target + ".tmp") != SHA1[version]:
        os.remove(target + ".tmp")
        raise SystemExit(f"{found} changed while it was copied: run this again")
    os.replace(target + ".tmp", target)
    print(f"Minecraft {version}: from {found}", flush=True)
    return target


def main(versions):
    lacking = [v for v in versions if find(v) is None]
    if lacking:
        print(missing(lacking), file=sys.stderr)
    return 1 if lacking else 0


if __name__ == "__main__":
    unknown = [v for v in sys.argv[1:] if v not in SHA1]
    sys.exit(f"no such version here: {unknown[0]}" if unknown else main(sys.argv[1:]))
