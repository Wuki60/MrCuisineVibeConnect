import copy
import hashlib
import io
import json
from pathlib import Path
import tempfile
import unittest

from mirror import ASSET_PREFIX, LATEST_URL, mirror_release


def release(version, files, publish_digest=True):
    assets = []
    for i, (name, data) in enumerate(files.items()):
        asset = {
            "name": name, "id": i + 1, "updated_at": f"{version}-timestamp",
            "size": len(data), "browser_download_url": f"{ASSET_PREFIX}v{version}/{name}",
        }
        if publish_digest:
            asset["digest"] = "sha256:" + hashlib.sha256(data).hexdigest()
        assets.append(asset)
    return {"tag_name": f"v{version}", "assets": assets, "draft": False, "prerelease": False}


class MirrorTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.output = Path(self.temp.name)
        self.requests = []
        self.files = {"Toque-1.0.0.apk": b"connect", "Toque-smart-1.0.0.apk": b"smart"}
        self.metadata = release("1.0.0", self.files)

    def fetch(self, url, accept):
        self.requests.append(url)
        if url == LATEST_URL:
            return io.BytesIO(json.dumps(self.metadata).encode())
        return io.BytesIO(self.files[url.rsplit("/", 1)[-1]])

    def run_mirror(self):
        mirror_release(self.output, self.fetch)

    def test_publishes_both_apks_and_original_metadata(self):
        self.run_mirror()
        self.assertEqual(self.metadata, json.loads((self.output / "release.json").read_text()))
        for name, data in self.files.items():
            self.assertEqual(data, (self.output / name).read_bytes())
        self.requests.clear()
        self.run_mirror()
        self.assertEqual([LATEST_URL], self.requests)

    def test_missing_digest_is_computed_and_reused(self):
        self.metadata = release("1.0.0", self.files, publish_digest=False)
        self.run_mirror()
        published = json.loads((self.output / "release.json").read_text())
        for asset in published["assets"]:
            self.assertEqual("sha256:" + hashlib.sha256(self.files[asset["name"]]).hexdigest(), asset["digest"])
        self.requests.clear()
        self.run_mirror()
        self.assertEqual([LATEST_URL], self.requests)

    def test_failed_new_release_keeps_previous_release_and_files(self):
        self.run_mirror()
        previous = (self.output / "release.json").read_bytes()
        old_files = copy.copy(self.files)
        self.files = {"Toque-2.0.0.apk": b"connect2", "Toque-smart-2.0.0.apk": b"smart2"}
        self.metadata = release("2.0.0", self.files)
        self.files["Toque-smart-2.0.0.apk"] = b"broken"  # same size, wrong digest
        with self.assertRaises(ValueError):
            self.run_mirror()
        self.assertEqual(previous, (self.output / "release.json").read_bytes())
        for name, data in old_files.items():
            self.assertEqual(data, (self.output / name).read_bytes())
        self.assertFalse((self.output / "Toque-2.0.0.apk").exists())
        self.assertEqual([], list(self.output.glob(".staging-*")))
        self.files["Toque-smart-2.0.0.apk"] = b"smart2"
        self.run_mirror()
        self.assertEqual("v2.0.0", json.loads((self.output / "release.json").read_text())["tag_name"])
        self.assertTrue((self.output / "Toque-1.0.0.apk").exists())

    def test_rejects_truncated_file(self):
        self.files["Toque-smart-1.0.0.apk"] = b"cut"
        with self.assertRaises(ValueError):
            self.run_mirror()
        self.assertFalse((self.output / "release.json").exists())

    def test_rejects_asset_from_unexpected_host(self):
        self.metadata["assets"][0]["browser_download_url"] = "https://outside.invalid/file.apk"
        with self.assertRaises(ValueError):
            self.run_mirror()
        self.assertEqual([LATEST_URL], self.requests)

    def test_rejects_replaced_published_version(self):
        self.run_mirror()
        previous = (self.output / "release.json").read_bytes()
        self.files["Toque-1.0.0.apk"] = b"changed"
        self.metadata = release("1.0.0", self.files)
        with self.assertRaises(ValueError):
            self.run_mirror()
        self.assertEqual(previous, (self.output / "release.json").read_bytes())
        self.assertEqual(b"connect", (self.output / "Toque-1.0.0.apk").read_bytes())

    def test_repairs_locally_corrupted_file_with_original_bytes(self):
        self.run_mirror()
        (self.output / "Toque-1.0.0.apk").write_bytes(b"corrupt")
        self.run_mirror()
        self.assertEqual(b"connect", (self.output / "Toque-1.0.0.apk").read_bytes())


if __name__ == "__main__":
    unittest.main()
