#!/usr/bin/env python3
"""The GLFW the 1.21.1 NeoForge and 1.20.1 Forge clients draw with on a machine with no display (a server's).

    python3 -I tools/java_bridge/fetch_glfw.py [INSTALL ...]

Both games' own GLFW is a 3.4 from before it could draw through EGL with no window system, so on such a machine the mods'
client could not start. LWJGL 3.3.6 has the finished 3.4 (zlib licence). It goes to INSTALL/no-display/libglfw.so, by default
of the installs there are, and is used only where there is no display (crates/horizon-jvm-remote/src/child.rs).
"""
import hashlib, io, os, sys, urllib.request, zipfile

URL = "https://repo1.maven.org/maven2/org/lwjgl/lwjgl-glfw/3.3.6/lwjgl-glfw-3.3.6-natives-linux.jar"
SHA1 = "797e0965709ad180d9b00c88a086dbda15002203"


def fetch(*installs):
    installs = [i for i in installs if os.path.isdir(i) and not os.path.exists(f"{i}/no-display/libglfw.so")]
    if not installs or sys.platform != "linux" or os.uname().machine != "x86_64":
        return
    data = urllib.request.urlopen(URL, timeout=60).read()
    if hashlib.sha1(data).hexdigest() != SHA1:
        sys.exit(f"{URL}: not the file expected")
    with zipfile.ZipFile(io.BytesIO(data)) as jar:
        library = jar.read("linux/x64/org/lwjgl/glfw/libglfw.so")
    for install in installs:
        os.makedirs(f"{install}/no-display", exist_ok=True)
        with open(f"{install}/no-display/libglfw.so", "wb") as f:
            f.write(library)
        print(f"{install}/no-display/libglfw.so")


if __name__ == "__main__":
    cache = os.path.expanduser("~/.cache")
    fetch(*(sys.argv[1:] or [f"{cache}/horizon-121/1.21.1", f"{cache}/horizon-120/1.20.1"]))
