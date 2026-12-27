import hashlib
import json
import subprocess
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import patch

import check_android_resources as gate


class AndroidResourceTest(unittest.TestCase):
    def test_signing_material_and_distribution_files_are_rejected(self):
        for name in [
            "dist/release.json", "backup/HITA.apk.1", "app.APK", "split.apks", "foo.aab",
            "Release.jks.bak", "store.keystore", "upload.pk8", "a.PEM", "local.properties",
            ".env", ".env.local", "signing.properties", "keystore.properties", "SHA256SUMS.txt",
        ]:
            with self.subTest(name=name), self.assertRaises(ValueError):
                gate.check_file(name, b"100644", "unused")
        for mode in [b"120000", b"160000"]:
            with self.assertRaises(ValueError):
                gate.check_file("tools/example", mode, "unused")

    def test_renamed_files_are_checked_without_echoing_private_values(self):
        for data in [
            b"\x00\xfa", b"PK\x03\x04", b"\xff", b"-----BEGIN " + b"RSA PRIVATE KEY-----",
            b"storePassword = dummy-value", b"keyPassword: dummy-value",
        ]:
            with patch.object(gate, "blob", return_value=data):
                with self.assertRaises(ValueError) as err:
                    gate.check_file("docs/notes.md", b"100644", "unused")
                self.assertNotIn("dummy-value", str(err.exception))

    def test_pins_cannot_authorize_arbitrary_paths_or_formats(self):
        for name in ["app/debug/app.apk", "lib/payload.jar", "app/src/main/res/raw/foreign.bks",
                     "app/src/main/res/../secret.ttf", "tools/data.png", "secrets.key", "docs/foo.md"]:
            with self.subTest(name=name), self.assertRaises(ValueError):
                gate.resource_pins(json.dumps({name: "a" * 64}).encode())
        path = "app/src/main/res/drawable/icon.png"
        with self.assertRaises(ValueError):
            gate.resource_pins(json.dumps({path: "not-a-digest"}).encode())
        for data in (b"PK\x03\x04payload", b"plain text", b"\x89PNG\r\n\x1a\nkeyPassword=dummy"):
            with patch.object(gate, "blob", return_value=data), self.assertRaises(ValueError):
                gate.check_file(path, b"100644", "unused", expected=hashlib.sha256(data).hexdigest())

    def test_listed_resources_cannot_be_executable_or_symlinks(self):
        data = b"wOF2\x00sample"
        name = "app/src/main/assets/blog/katex/fonts/example.woff2"
        for mode in [b"100755", b"120000", b"160000"]:
            with patch.object(gate, "blob", return_value=data), self.assertRaises(ValueError):
                gate.check_file(name, mode, "unused", expected=hashlib.sha256(data).hexdigest())


    def test_android_resources_are_pinned_to_index_bytes_and_path(self):
        work = TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.root = Path(work.name)
        root = patch.object(gate, "ROOT", self.root)
        root.start()
        self.addCleanup(root.stop)
        subprocess.run(["git", "init", "--quiet"], cwd=self.root, check=True)
        self.git = gate.git
        font = "app/src/main/res/font/example.ttf"
        data = b"\x00\x01\x00\x00" + b"x" * gate.TEXT_LIMIT
        (self.root / font).parent.mkdir(parents=True)
        (self.root / font).write_bytes(data)
        pins = self.root / gate.RESOURCES
        pins.parent.mkdir()
        pins.write_text(json.dumps({font: hashlib.sha256(data).hexdigest()}), encoding="utf-8")
        self.git("add", "--", font, gate.RESOURCES)
        self.assertEqual(2, gate.check_index())

        # 暂存区字体被替换，再把工作区改回原样。检查必须看出暂存的改动。
        (self.root / font).write_bytes(data + b"changed")
        self.git("add", "--", font)
        (self.root / font).write_bytes(data)
        with self.assertRaisesRegex(ValueError, "SHA-256"):
            gate.check_index()

        # 改动清单但不暂存，仍按原摘要检查。
        self.git("add", "--", font)
        pins.write_text("{}", encoding="utf-8")
        self.assertEqual(2, gate.check_index())
        self.git("add", "--", gate.RESOURCES)
        with self.assertRaises(ValueError):
            gate.check_index()


if __name__ == "__main__":
    unittest.main()
