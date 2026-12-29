"""tools/java_bridge/own_minecraft.py: the older versions' jars come from a launcher that has them."""
import hashlib
import os
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "tools/java_bridge"))
import own_minecraft  # noqa: E402


class OwnMinecraft(unittest.TestCase):
    def test_finds_each_launchers_copy_and_only_mojangs_bytes(self):
        jar = b"mojang's"
        good = hashlib.sha1(jar).hexdigest()
        for place in (
            ".minecraft/versions/1.21.1/1.21.1.jar",
            ".var/app/com.mojang.Minecraft/.minecraft/versions/1.21.1/1.21.1.jar",
            ".local/share/PrismLauncher/libraries/com/mojang/minecraft/1.21.1/minecraft-1.21.1-client.jar",
            ".var/app/x.PandoraLauncher/data/PandoraLauncher/libraries/net/minecraft/1.21.1/minecraft-client-1.21.1.jar",
            ".local/share/ModrinthApp/meta/versions/1.21.1-0.17.2/1.21.1-0.17.2.jar",
        ):
            with self.subTest(place), tempfile.TemporaryDirectory() as home:
                path = Path(home, place)
                path.parent.mkdir(parents=True)
                path.write_bytes(b"patched by a loader")
                self.assertIsNone(own_minecraft.find("1.21.1", home, {}, good))
                path.write_bytes(jar)
                self.assertEqual(own_minecraft.find("1.21.1", home, {}, good), str(path))
                self.assertIsNone(own_minecraft.find("1.20.1", home, {}, good))

    def test_searches_a_folder_the_player_names(self):
        with tempfile.TemporaryDirectory() as home, tempfile.TemporaryDirectory() as other:
            path = Path(other, "deep/er/client-1.7.10.jar")
            path.parent.mkdir(parents=True)
            path.write_bytes(b"x")
            env = {"HORIZON_MINECRAFT_DIRS": os.pathsep.join(["/nowhere", other])}
            self.assertEqual(own_minecraft.find("1.7.10", home, env, hashlib.sha1(b"x").hexdigest()), str(path))


if __name__ == "__main__":
    unittest.main()
