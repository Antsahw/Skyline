#!/usr/bin/env python3
"""Fetch Forge 1.7.10 (10.13.4.1614) with lwjgl3ify for the bridge's 1.7.10 side
(docs/java-bridge-1710.md). Mojang's 1.7.10 client is copied from the player's launcher (own_minecraft.py).

    python3 -I tools/java_bridge/fetch1710.py [--out ~/.cache/horizon-1710] [--no-assets]

1.7.10 needs Java 8 and LWJGL 2 as Mojang shipped it. lwjgl3ify (GTNewHorizons) runs it on
modern Java (the bridge's 25) with LWJGL 3: its RetroFuturaBootstrap replaces launchwrapper and
its forgePatches jar patches FML for Java 9+. Its MultiMC/Prism zip lists every library it needs
(patches/*.json, MultiMC's component format); this script reads them, so the versions below are
the only pins. Everything lands outside the repo (Mojang's, Forge's and lwjgl3ify's jars are
never committed).

Writes into OUT/<forge version>/:
  libraries/...           Mojang's 1.7.10 libraries (without LWJGL 2), Forge's, lwjgl3ify's
  versions/1.7.10.jar     Mojang's client, the player's own copy
  mods/                   the jars a 1.7.10 game needs beside the user's (lwjgl3ify, UniMixins)
  assets/                 the 1.7.10 asset index and objects
  launch.json             {"class_path", "main_class", "jvm_args", "tweakers", "assets", ...}

Not yet run end to end: the release file names below are lwjgl3ify's and UniMixins' as of
2026-12; check them on the first run (it stops with the URL that failed).
"""
import argparse, concurrent.futures as cf, hashlib, json, os, platform, sys, time, urllib.error, urllib.request, zipfile

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))  # python3 -I leaves it out
import own_minecraft

MINECRAFT = "1.7.10"
FORGE = "10.13.4.1614"
FORGE_UNIVERSAL = (
    "https://maven.minecraftforge.net/net/minecraftforge/forge/"
    f"{MINECRAFT}-{FORGE}-{MINECRAFT}/forge-{MINECRAFT}-{FORGE}-{MINECRAFT}-universal.jar"
)
LWJGL3IFY = "3.0.35"
LWJGL3IFY_RELEASE = f"https://github.com/GTNewHorizons/lwjgl3ify/releases/download/{LWJGL3IFY}/"
LWJGL3IFY_FILES = {
    "multimc": f"lwjgl3ify-{LWJGL3IFY}-multimc.zip",
    "mod": f"lwjgl3ify-{LWJGL3IFY}.jar",
}
UNIMIXINS = "0.1.23"
UNIMIXINS_URL = (
    "https://github.com/LegacyModdingMC/UniMixins/releases/download/"
    f"{UNIMIXINS}/+unimixins-all-1.7.10-{UNIMIXINS}.jar"
)
MANIFEST = "https://piston-meta.mojang.com/mc/game/version_manifest_v2.json"
MOJANG_LIBS = "https://libraries.minecraft.net/"
FORGE_MAVEN = "https://maven.minecraftforge.net/"


def get(url):
    req = urllib.request.Request(url, headers={"User-Agent": "horizon-bridge-1710"})
    # A missing file stops at once; a network hiccup (DNS, a reset, 429) is tried again.
    for attempt in range(6):
        try:
            with urllib.request.urlopen(req, timeout=180) as r:
                return r.read()
        except urllib.error.HTTPError as e:
            if e.code != 429 and e.code < 500 or attempt == 5:
                raise SystemExit(f"fetching {url}: {e}")
        except (urllib.error.URLError, TimeoutError, ConnectionError) as e:
            if attempt == 5:
                raise SystemExit(f"fetching {url}: {e}")
        time.sleep(2 ** attempt)


def digest(path, algo="sha1"):
    h = hashlib.new(algo)
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def save(url, path, sha1=None):
    if os.path.exists(path) and (sha1 is None or digest(path) == sha1):
        return path
    os.makedirs(os.path.dirname(path), exist_ok=True)
    data = get(url)
    if sha1 and hashlib.sha1(data).hexdigest() != sha1:
        raise SystemExit(f"SHA-1 mismatch: {url}")
    with open(path + ".tmp", "wb") as f:
        f.write(data)
    os.replace(path + ".tmp", path)
    return path


def maven_path(coord):
    """`group:artifact:version[:classifier][@ext]` as a repository path."""
    ext = "jar"
    if "@" in coord:
        coord, ext = coord.split("@", 1)
    parts = coord.split(":")
    group, artifact, version = parts[:3]
    classifier = f"-{parts[3]}" if len(parts) > 3 else ""
    return f"{group.replace('.', '/')}/{artifact}/{version}/{artifact}-{version}{classifier}.{ext}"


def is_lwjgl2(name):
    return name.startswith(("org.lwjgl.lwjgl:", "net.java.jinput:", "net.java.jutils:"))


def skipped(l):
    """A library entry this game doesn't take, from any list (lwjgl3ify's patches carry
    MultiMC's own 1.7.10 component too): natives (LWJGL 3 brings its own), OS-ruled entries,
    Twitch's (1.7.10's stream, never on Linux) and LWJGL 2."""
    name = l.get("name", "")
    return ("natives" in l or not allowed(l) or name.startswith("tv.twitch:") or is_lwjgl2(name))


def os_name():
    return {"Linux": "linux", "Darwin": "osx", "Windows": "windows"}[platform.system()]


def allowed(l):
    """The entry's OS rules, as a launcher reads them (LWJGL 3's natives-linux jar on Linux)."""
    rules = l.get("rules")
    if not rules:
        return True
    ok = False
    for r in rules:
        o = r.get("os", {})
        if "name" not in o or o["name"] == os_name():
            ok = r.get("action") == "allow"
    return ok


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=os.path.expanduser("~/.cache/horizon-1710"))
    ap.add_argument("--no-assets", action="store_true", help="skip the asset objects (sounds, music)")
    a = ap.parse_args()
    out = os.path.join(a.out, FORGE)
    lib_dir = os.path.join(out, "libraries")
    client_jar = os.path.join(out, "versions", f"{MINECRAFT}.jar")
    # First: without it nothing else is of use.
    own_minecraft.place(MINECRAFT, client_jar)
    jobs, class_path = [], []
    # One version per group:artifact[:classifier], the last component's winning, as a launcher
    # merges components by their order (Forge's guava 17 over vanilla's 15).
    libs = {}

    def lib(url, rel, sha1=None, name=None):
        key = rel
        if name:
            parts = name.split("@")[0].split(":")
            key = ":".join(parts[:2] + parts[3:4])
        libs.pop(key, None)
        libs[key] = (url, os.path.join(lib_dir, rel), sha1)

    # 1. lwjgl3ify's component list: LWJGL 3, RetroFuturaBootstrap, the forgePatches jar, the
    # JVM flags (java9args) and its main class.
    mmc_zip = save(LWJGL3IFY_RELEASE + LWJGL3IFY_FILES["multimc"], os.path.join(out, LWJGL3IFY_FILES["multimc"]))
    main_class, jvm_args, tweakers = None, [], []
    with zipfile.ZipFile(mmc_zip) as z:
        for name in z.namelist():
            if name.startswith("libraries/") and name.endswith(".jar"):
                # Jars it carries itself (the forgePatches jar): first on the class path, so its
                # patched classes shadow Forge's.
                path = os.path.join(lib_dir, "lwjgl3ify", os.path.basename(name))
                os.makedirs(os.path.dirname(path), exist_ok=True)
                # Written only when it differs: a jar rewritten each run (a new time stamp) made the runtime's class
                # archive (-XX:SharedArchiveFile) unusable every start, and dumped again at every exit.
                data = z.read(name)
                old = None
                if os.path.exists(path):
                    with open(path, "rb") as f:
                        old = f.read()
                if old != data:
                    with open(path, "wb") as f:
                        f.write(data)
                class_path.insert(0, path)
        patches = [json.loads(z.read(n)) for n in z.namelist() if n.startswith("patches/") and n.endswith(".json")]
        # Applied as the launcher applies components: by their order, the highest last (its
        # main class wins: lwjgl3ify's MainStartOnFirstThread over Forge's RFB Main).
        for p in sorted(patches, key=lambda p: p.get("order", 0)):
            main_class = p.get("mainClass", main_class)
            jvm_args += p.get("+jvmArgs", [])
            tweakers += p.get("+tweakers", [])
            for l in p.get("libraries", []) + p.get("mavenFiles", []):
                if l.get("MMC-hint") == "local" or skipped(l):
                    continue
                art = (l.get("downloads") or {}).get("artifact")
                if art and art.get("url"):
                    lib(art["url"], art.get("path") or maven_path(l["name"]), art.get("sha1"), l.get("name"))
                elif "name" in l:
                    base = l.get("url") or MOJANG_LIBS
                    lib(base.rstrip("/") + "/" + maven_path(l["name"]), maven_path(l["name"]), None, l["name"])
    if main_class is None:
        raise SystemExit(f"{mmc_zip}: no mainClass in its patches (lwjgl3ify's zip layout changed?)")

    # 2. Forge's universal jar, when lwjgl3ify's Forge component didn't name it with a URL.
    universal_rel = maven_path(f"net.minecraftforge:forge:{MINECRAFT}-{FORGE}-{MINECRAFT}:universal")
    if not any(path.endswith(universal_rel) for _, path, _ in libs.values()):
        lib(FORGE_UNIVERSAL, universal_rel, None, f"net.minecraftforge:forge:{MINECRAFT}-{FORGE}:universal")
    for url, path, sha1 in libs.values():
        jobs.append((url, path, sha1))
        if path not in class_path:
            class_path.append(path)

    # 3. Mojang's 1.7.10 client (its libraries are lwjgl3ify's Minecraft component's).
    manifest = json.loads(get(MANIFEST))
    entry = next(v for v in manifest["versions"] if v["id"] == MINECRAFT)
    vj = json.loads(get(entry["url"]))
    class_path.append(client_jar)

    # 4. The mods a 1.7.10 game needs beside the user's.
    mods_dir = os.path.join(out, "mods")
    jobs.append((LWJGL3IFY_RELEASE + LWJGL3IFY_FILES["mod"], os.path.join(mods_dir, LWJGL3IFY_FILES["mod"]), None))
    jobs.append((UNIMIXINS_URL, os.path.join(mods_dir, os.path.basename(UNIMIXINS_URL)), None))

    with cf.ThreadPoolExecutor(4) as ex:
        list(ex.map(lambda j: save(*j), jobs))
    print(f"libraries and jars: {len(jobs)}", flush=True)

    ai = vj["assetIndex"]
    if not a.no_assets:
        idx = save(ai["url"], os.path.join(out, "assets", "indexes", ai["id"] + ".json"), ai["sha1"])
        objs = json.load(open(idx))["objects"].values()
        obj_jobs = [(f"https://resources.download.minecraft.net/{o['hash'][:2]}/{o['hash']}",
                     os.path.join(out, "assets", "objects", o["hash"][:2], o["hash"]), o["hash"]) for o in objs]
        print(f"asset objects: {len(obj_jobs)} (sounds, music; the game boots without them)", flush=True)
        done = 0
        with cf.ThreadPoolExecutor(8) as ex:
            for _ in ex.map(lambda j: save(*j), obj_jobs):
                done += 1
                if done % 100 == 0 or done == len(obj_jobs):
                    print(f"  {done}/{len(obj_jobs)}", flush=True)

    launch = {
        "minecraft": MINECRAFT,
        "forge": FORGE,
        "lwjgl3ify": LWJGL3IFY,
        "unimixins": UNIMIXINS,
        "main_class": main_class,
        "jvm_args": jvm_args,
        "tweakers": sorted(set(tweakers)),
        "class_path": class_path,
        "mods": mods_dir,
        "assets": os.path.join(out, "assets"),
        "asset_index": ai["id"],
        "java_major": 21,
    }
    with open(os.path.join(out, "launch.json"), "w") as f:
        json.dump(launch, f, indent=1)
    print(os.path.join(out, "launch.json"))


if __name__ == "__main__":
    main()
