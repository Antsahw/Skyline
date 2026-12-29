#!/usr/bin/env python3
"""Fetch and install NeoForge 1.21.1 for the bridge's NeoForge runtime (docs/java-bridge-121.md, M7).

    python3 -I tools/java_bridge/fetch121neo.py [--out ~/.cache/horizon-121] [--neoforge 21.1.268]

NeoForge's own installer does the install, as a launcher runs it (NeoForge is LGPL: it is run
as it ships, never read, never committed). Installs a server first (libraries, the processors),
then the client half over Horizon's Mojang 1.21.1 client jar (OUT/1.21.1/versions/1.21.1.jar,
which fetch120.py --runtime fabric121 / the Fabric child already keep): the patched client and server jars land in
OUT/1.21.1/neoforge/libraries/net/neoforged/neoforge/<v>/.

If the machine can't reach Mojang's mappings host, the installer's DOWNLOAD_MOJMAPS step fails;
then the Mojang names are taken from Fabric's mappings file (OUT/1.21.1/dev/mappings-1.21.1.tiny,
its "named" column is Mojang's) converted to ProGuard form, and the installer's remaining
processors are run here from its install_profile.json.

Then OUT/1.21.1/neoforge/launch.json: the client's launch as a launcher would run it (main
class, JVM and game arguments, class path: NeoForge's libraries, then Mojang's), which the
bridge's NeoForge child starts (crates/horizon-jvm-remote/src/neoforge121.rs).
"""
import argparse, json, os, re, shutil, subprocess, sys, urllib.request, zipfile

MAVEN = "https://maven.neoforged.net/releases/net/neoforged/neoforge"


def java_home():
    for k in ("HORIZON_JAVA_HOME", "JAVA_HOME"):
        if os.environ.get(k):
            return os.environ[k]
    return os.path.dirname(os.path.dirname(os.path.realpath(shutil.which("java"))))


def maven_path(lib, coord):
    coord = coord.strip("[]")
    ext = "jar"
    if "@" in coord:
        coord, ext = coord.split("@")
    p = coord.split(":")
    cl = ("-" + p[3]) if len(p) > 3 else ""
    return f"{lib}/{p[0].replace('.', '/')}/{p[1]}/{p[2]}/{p[1]}-{p[2]}{cl}.{ext}"


def tiny_to_proguard(tiny, out):
    lines = open(tiny).read().split("\n")[1:]
    classes = {}
    for l in lines:
        if l.startswith("c\t"):
            p = l.split("\t")
            classes[p[1]] = p[3]
    prim = dict(B="byte", C="char", D="double", F="float", I="int", J="long", S="short", Z="boolean", V="void")

    def one(d, i):
        dims = 0
        while d[i] == "[":
            dims += 1
            i += 1
        if d[i] == "L":
            j = d.index(";", i)
            n = d[i + 1:j]
            i = j + 1
            t = classes.get(n, n).replace("/", ".")
        else:
            t = prim[d[i]]
            i += 1
        return t + "[]" * dims, i

    res = []
    for l in lines:
        p = l.split("\t")
        if l.startswith("c\t"):
            res.append(f"{p[3].replace('/', '.')} -> {p[1].replace('/', '.')}:")
        elif l.startswith("\tf\t"):
            t, _ = one(p[2], 0)
            res.append(f"    {t} {p[5]} -> {p[3]}")
        elif l.startswith("\tm\t"):
            if p[3].startswith("<") or p[5].startswith("<"):
                continue
            d, i, a = p[2], 1, []
            while d[i] != ")":
                t, i = one(d, i)
                a.append(t)
            r, _ = one(d, i + 1)
            res.append(f"    {r} {p[5]}({','.join(a)}) -> {p[3]}")
    open(out, "w").write("\n".join(res) + "\n")


def run_processors(installer, inst, side, first, java):
    lib = inst + "/libraries"
    prof = json.loads(zipfile.ZipFile(installer).read("install_profile.json"))
    data = {k: v[side] for k, v in prof["data"].items()}
    data.update(SIDE=side, ROOT=inst, INSTALLER=installer, LIBRARY_DIR=lib,
                MINECRAFT_JAR=maven_path(lib, f"[net.minecraft:{side}:1.21.1]"))
    extract = os.path.join(os.path.dirname(installer), "data-" + os.path.basename(installer))
    zipfile.ZipFile(installer).extractall(extract, [n for n in zipfile.ZipFile(installer).namelist() if n.startswith("data/")])

    def sub(a):
        def r(m):
            v = data[m.group(1)]
            if v.startswith("["):
                return maven_path(lib, v)
            if v.startswith("/") and not os.path.exists(v):
                return extract + v
            return v.strip("'")
        a = re.sub(r"\{(\w+)\}", r, a)
        return maven_path(lib, a) if a.startswith("[") and a.endswith("]") else a

    for i, p in enumerate(prof["processors"]):
        if i < first or (p.get("sides") and side not in p["sides"]):
            continue
        cp = [maven_path(lib, "[" + c + "]") for c in p["classpath"]] + [maven_path(lib, "[" + p["jar"] + "]")]
        jar = maven_path(lib, "[" + p["jar"] + "]")
        main = re.search(r"Main-Class: (\S+)", zipfile.ZipFile(jar).read("META-INF/MANIFEST.MF").decode()).group(1)
        r = subprocess.run([java + "/bin/java", "-cp", ":".join(cp), main] + [sub(a) for a in p["args"]],
                           capture_output=True, text=True)
        if r.returncode:
            sys.exit(f"processor {i} failed:\n{r.stderr[-800:]}")


def launch(base, inst, v):
    """launch.json: the client's launch from the installer's version JSON over Mojang's."""
    vjson = json.loads(zipfile.ZipFile(f"{inst}/neoforge-{v}-installer.jar").read("version.json"))
    lib = inst + "/libraries"
    values = {"library_directory": lib, "classpath_separator": os.pathsep, "version_name": vjson["id"]}

    def subst(a):
        return re.sub(r"\$\{(\w+)\}", lambda m: values.get(m.group(1), m.group(0)), a)

    class_path, seen = [], set()
    for l in vjson["libraries"]:
        art = l.get("downloads", {}).get("artifact", {})
        p = f"{lib}/{art['path']}" if art.get("path") else maven_path(lib, "[" + l["name"] + "]")
        if p not in seen:
            seen.add(p)
            class_path.append(p)
    # Mojang's libraries after NeoForge's (a launcher's order), Fabric's and the game jar left
    # out: NeoForge runs the patched client its processors made.
    for p in json.load(open(f"{base}/launch.json"))["class_path"]:
        if "/libraries/" in p and p not in seen and "/net/fabricmc/" not in p:
            seen.add(p)
            class_path.append(p)
    args = vjson.get("arguments", {})
    out = {
        "minecraft": "1.21.1",
        "neoforge": v,
        "version_id": vjson["id"],
        "main_class": vjson["mainClass"],
        "jvm_args": [subst(a) for a in args.get("jvm", []) if isinstance(a, str)],
        "game_args": [subst(a) for a in args.get("game", []) if isinstance(a, str)],
        "class_path": class_path,
    }
    with open(f"{inst}/launch.json", "w") as f:
        json.dump(out, f, indent=1)
    missing = [p for p in class_path if not os.path.exists(p)]
    print(f"launch: {inst}/launch.json ({len(class_path)} class path entries, {len(missing)} missing)")
    for p in missing[:10]:
        print(f"  missing: {p}")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=os.path.expanduser("~/.cache/horizon-121"))
    ap.add_argument("--neoforge", default="21.1.268")
    a = ap.parse_args()
    base = f"{a.out}/1.21.1"
    inst = f"{base}/neoforge"
    os.makedirs(inst, exist_ok=True)
    v = a.neoforge
    installer = f"{inst}/neoforge-{v}-installer.jar"
    if not os.path.exists(installer):
        req = urllib.request.Request(f"{MAVEN}/{v}/neoforge-{v}-installer.jar", headers={"User-Agent": "horizon-bridge-121"})
        open(installer, "wb").write(urllib.request.urlopen(req, timeout=180).read())
    java = java_home()
    patched = f"{inst}/libraries/net/neoforged/neoforge/{v}/neoforge-{v}-server.jar"
    r = subprocess.run([java + "/bin/java", "-jar", installer, "--installServer", inst], capture_output=True, text=True)
    if r.returncode and not os.path.exists(patched):
        # Mojang's mappings host unreachable: the names come from Fabric's file.
        tiny = f"{base}/dev/mappings-1.21.1.tiny"
        if not os.path.exists(tiny):
            sys.exit("the installer failed and there is no mappings file to fall back on:\n" + r.stdout[-800:])
        prof = json.loads(zipfile.ZipFile(installer).read("install_profile.json"))
        for side in ("server", "client"):
            ver = re.search(r"([\d.]+-\d+\.\d+)", prof["data"]["MOJMAPS"][side]).group(1)
            path = maven_path(inst + "/libraries", f"[net.minecraft:{side}:{ver}:mappings@txt]")
            os.makedirs(os.path.dirname(path), exist_ok=True)
            tiny_to_proguard(tiny, path)
        run_processors(installer, inst, "server", 5, java)
    # The client half over Horizon's own Mojang client jar.
    client_jar = f"{base}/versions/1.21.1.jar"
    cj = maven_path(inst + "/libraries", "[net.minecraft:client:1.21.1]")
    os.makedirs(os.path.dirname(cj), exist_ok=True)
    shutil.copy(client_jar, cj)
    prof = json.loads(zipfile.ZipFile(installer).read("install_profile.json"))
    ver = re.search(r"([\d.]+-\d+\.\d+)", prof["data"]["MOJMAPS"]["client"]).group(1)
    cm = maven_path(inst + "/libraries", f"[net.minecraft:client:{ver}:mappings@txt]")
    # Mojang's own client mappings (fetch120.py keeps them as versions/client.txt) when there are
    # any: the patcher checks every class against the names they give, and Fabric's file, turned
    # back into Mojang's format, differs from them in places ("expected checksum ... but it was").
    os.makedirs(os.path.dirname(cm), exist_ok=True)
    official = f"{base}/versions/client.txt"
    if os.path.exists(official) and os.path.getsize(official) > 1_000_000:
        shutil.copy(official, cm)
    elif not os.path.exists(cm):
        tiny_to_proguard(f"{base}/dev/mappings-1.21.1.tiny", cm)
    # `--installServer` leaves a 22-byte placeholder where the patched client goes: that is not it.
    patched_client = f"{inst}/libraries/net/neoforged/neoforge/{v}/neoforge-{v}-client.jar"
    if not os.path.exists(patched_client) or os.path.getsize(patched_client) < 4096:
        # From MERGE_MAPPING (5): the merged mappings are one file for both sides, made from the
        # server's mojmaps by the server's run, and the client's patch wants its own.
        run_processors(installer, inst, "client", 5, java)
    launch(base, inst, v)
    # For a machine with no display (a server).
    subprocess.run([sys.executable, "-I", os.path.join(os.path.dirname(os.path.abspath(__file__)), "fetch_glfw.py"), base], check=False)
    print(inst)


if __name__ == "__main__":
    main()
