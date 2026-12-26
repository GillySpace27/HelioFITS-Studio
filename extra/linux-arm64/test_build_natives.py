"""Offline tests of build_natives.py."""
import io
import json
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))
import build_natives as b  # noqa: E402

ARM = b"\x7fELF\x02\x01\x01" + bytes(11) + (183).to_bytes(2, "little") + bytes(40)
X86 = ARM[:18] + (62).to_bytes(2, "little") + ARM[20:]


class BuildNativesTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.dir = Path(directory.name)
        self.pins = json.loads((b.HERE / "natives.json").read_text(encoding="utf-8"))

    def test_only_arm64_elf_passes(self):
        b.check_elf("a.so", ARM)
        for wrong in (X86, b"MZ" + bytes(60), b""):
            with self.assertRaises(ValueError):
                b.check_elf("a.so", wrong)

    def test_pins_match_the_jars_in_lib(self):
        b.check_versions(self.pins, b.ROOT)
        with self.assertRaisesRegex(ValueError, "update the pin with the jar"):
            b.check_versions(self.pins, self.dir)

    def test_a_changed_download_is_refused(self):
        with mock.patch.object(b.urllib.request, "urlopen", return_value=io.BytesIO(b"changed")):
            with self.assertRaisesRegex(ValueError, "SHA-256 is"):
                b.fetch("https://example.invalid/x", "0" * 64)

    def test_only_the_wanted_folder_is_taken_from_a_jar(self):
        data = io.BytesIO()
        with zipfile.ZipFile(data, "w") as jar:
            jar.writestr("linux/arm64/a.so", ARM)
            jar.writestr("linux/x64/a.so", X86)
        item = {"url": "u", "prefix": ["linux/arm64/"]}
        self.assertEqual(b.collect(item, data.getvalue(), self.dir), {"linux/arm64/a.so": ARM})
        item["prefix"] = ["linux/riscv64/"]
        with self.assertRaisesRegex(ValueError, "holds no library"):
            b.collect(item, data.getvalue(), self.dir)

    def test_the_jar_is_the_same_twice(self):
        for name in ("one.jar", "two.jar"):
            b.write_jar({"b.so": ARM, "a.so": ARM}, self.dir / name)
        self.assertEqual((self.dir / "one.jar").read_bytes(), (self.dir / "two.jar").read_bytes())

    def test_every_library_studio_unpacks_is_pinned(self):
        members = {i.get("member") for i in self.pins["downloads"]} | {self.pins["openjpeg"]["member"], b.FFMPEG_MEMBER}
        for name in ("ffmpeg", "libEGL.so", "libGLESv2.so", "libJNISpice.so", "libopenjp2.so"):
            self.assertIn("jhv/linux-arm64/" + name, members)


if __name__ == "__main__":
    unittest.main()
