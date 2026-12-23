#!/usr/bin/env python3
"""Downloads one test modpack of common mods for each bridge from Modrinth, with the mods each
one requires (checked by SHA-1).

    python3 -I tools/java_bridge/make_packs.py [OUT] [pack ...]     (default OUT: test-packs)

OUT/<pack>/ is then copied to the folder the game reads for that bridge (see FOLDERS), one
1.21.1 loader at a time or both. 1.7.10 has no pack here: its mods (LOTR, Electrical Age,
CoFHCore) are not on Modrinth.
"""
import hashlib, json, os, sys, urllib.parse, urllib.request

COMMON = "jade appleskin cloth-config"
PACKS = {
    "26.3-fabric": ("26.3", "fabric", f"""fabric-api {COMMON} farmers-delight-refabricated rei
        architectury-api naturalist friends-and-foes toms-storage travelers-backpack"""),
    "1.21.1-fabric": ("1.21.1", "fabric", f"""fabric-api {COMMON} modmenu farmers-delight-refabricated
        techreborn supplementaries waystones terralith"""),
    "1.21.1-neoforge": ("1.21.1", "neoforge", f"""{COMMON} create farmers-delight travelersbackpack
        jei waystones"""),
    "1.20.1-fabric": ("1.20.1", "fabric", f"""fabric-api {COMMON} modmenu farmers-delight-refabricated
        techreborn friends-and-foes towns-and-towers"""),
    "1.20.1-forge": ("1.20.1", "forge", f"""{COMMON} create farmers-delight jei waystones"""),
}
FOLDERS = {
    "26.3-fabric": "mods-java",
    "1.21.1-fabric": "mods-java-fabric-1.21.1",
    "1.21.1-neoforge": "mods-java-neoforge-1.21.1",
    "1.20.1-fabric": "mods-java-1.20.1",
    "1.20.1-forge": "mods-java-forge-1.20.1",
}
HEADERS = {"User-Agent": "horizon-java-bridge-test-pack"}


def fetch(url):
    return urllib.request.urlopen(urllib.request.Request(url, headers=HEADERS), timeout=300).read()


def latest(project, game, loader):
    query = urllib.parse.urlencode({"game_versions": json.dumps([game]), "loaders": json.dumps([loader])})
    try:
        versions = json.loads(fetch(f"https://api.modrinth.com/v2/project/{project}/version?{query}"))
    except urllib.error.HTTPError:
        return None
    releases = [v for v in versions if v["version_type"] == "release"]
    return (releases or versions or [None])[0]


def build(name, out):
    game, loader, mods = PACKS[name]
    folder = os.path.join(out, name)
    os.makedirs(folder, exist_ok=True)
    seen, todo, got, missing = set(), [(m, m) for m in mods.split()], [], []
    while todo:
        project, wanted = todo.pop(0)
        version = latest(project, game, loader)
        if not version:
            missing.append(wanted)
            continue
        if version["project_id"] in seen:
            continue
        seen.add(version["project_id"])
        file = next((f for f in version["files"] if f["primary"]), version["files"][0])
        filename = os.path.basename(file["filename"])
        path = os.path.join(folder, filename)
        if not os.path.exists(path):
            data = fetch(file["url"])
            if hashlib.sha1(data).hexdigest() != file["hashes"]["sha1"]:
                sys.exit("checksum mismatch: " + filename)
            with open(path, "wb") as f:
                f.write(data)
        got.append(filename)
        todo += [(d["project_id"], f"(needed by {wanted})") for d in version.get("dependencies", [])
                 if d.get("dependency_type") == "required" and d.get("project_id")]
    print(f"{name}: {len(got)} jars -> {folder} (game folder: {FOLDERS[name]})")
    for filename in got:
        print("  " + filename)
    if missing:
        print(f"  no {game} {loader} release: " + " ".join(missing))


if __name__ == "__main__":
    out = sys.argv[1] if len(sys.argv) > 1 else "test-packs"
    for name in sys.argv[2:] or PACKS:
        build(name, out)
