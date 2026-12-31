#!/usr/bin/env python3
"""Publish official Toque releases in a directory served by an HTTP(S) server."""

import argparse
import fcntl
import hashlib
import json
from pathlib import Path
import re
import sys
import tempfile
import time
from urllib.request import Request, urlopen

REPO = "Wuki60/MrCuisineVibeConnect"
LATEST_URL = f"https://api.github.com/repos/{REPO}/releases/latest"
ASSET_PREFIX = f"https://github.com/{REPO}/releases/download/"


def fetch(url, accept):
    return urlopen(Request(url, headers={
        "Accept": accept, "User-Agent": "Toque-update-mirror",
    }), timeout=30)


def checksum(path):
    digest = hashlib.sha256()
    with path.open("rb") as source:
        for chunk in iter(lambda: source.read(64 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def release_assets(release):
    tag = release["tag_name"]
    if release.get("draft") or release.get("prerelease") or not isinstance(tag, str) or not re.fullmatch(r"v?\d+(?:\.\d+)+", tag):
        raise ValueError(f"Not a stable Toque release: {tag}")
    version = tag.removeprefix("v")
    names = {f"Toque-{version}.apk", f"Toque-smart-{version}.apk"}
    assets = [asset for asset in release["assets"] if asset["name"] in names]
    if not assets or len(assets) != len({asset["name"] for asset in assets}):
        raise ValueError("Release has no usable APKs or contains duplicate names")
    for asset in assets:
        name = asset["name"]
        if asset["browser_download_url"] != f"{ASSET_PREFIX}{tag}/{name}":
            raise ValueError(f"Unexpected download URL for {name}")
        if type(asset["size"]) is not int or asset["size"] <= 0:
            raise ValueError(f"Invalid APK size for {name}")
        digest = asset.get("digest")
        if digest and (not isinstance(digest, str) or (digest.lower().startswith("sha256:") and not re.fullmatch(r"sha256:[0-9a-f]{64}", digest, re.IGNORECASE))):
            raise ValueError(f"Invalid SHA-256 for {name}")
    return assets


def mirror_release(output, opener=fetch):
    """Publish metadata last. Versioned APK filenames remain available to in-flight clients."""
    output = Path(output)
    output.mkdir(parents=True, exist_ok=True)
    with (output / ".mirror.lock").open("a") as lock:
        fcntl.flock(lock, fcntl.LOCK_EX)
        with opener(LATEST_URL, "application/vnd.github+json") as response:
            release = json.load(response)
        assets = release_assets(release)
        # A previous locally computed digest can avoid re-downloading an unchanged
        # upstream asset that does not publish its own digest.
        try:
            previous = json.loads((output / "release.json").read_text(encoding="utf-8"))
            previous_assets = {asset["name"]: asset for asset in previous["assets"]}
        except (OSError, ValueError, KeyError, TypeError):
            previous_assets = {}
        with tempfile.TemporaryDirectory(prefix=".staging-", dir=output) as temp:
            staging = Path(temp)
            pending = []
            for asset in assets:
                name = asset["name"]
                target = output / name
                expected_size = asset["size"]
                published = asset.get("digest") or ""
                expected_hash = published.split(":", 1)[1].lower() if published.lower().startswith("sha256:") else None
                old = previous_assets.get(name, {})
                old_digest = old.get("digest") or ""
                old_hash = old_digest[7:].lower() if re.fullmatch(r"sha256:[0-9a-f]{64}", old_digest, re.IGNORECASE) else None
                unchanged = asset.get("id") is not None and asset.get("updated_at") is not None and all(
                    asset.get(key) == old.get(key) for key in ("id", "updated_at", "size")
                )
                if expected_hash is None and unchanged:
                    expected_hash = old_hash
                if old_hash and expected_hash and old_hash != expected_hash:
                    raise ValueError(f"Published APK differs: {name}")
                if expected_hash and target.is_file() and target.stat().st_size == expected_size and checksum(target) == expected_hash:
                    asset["digest"] = "sha256:" + expected_hash
                    continue
                partial = staging / name
                digest = hashlib.sha256()
                size = 0
                with opener(asset["browser_download_url"], "application/octet-stream") as response, partial.open("wb") as dest:
                    for chunk in iter(lambda: response.read(64 * 1024), b""):
                        size += len(chunk)
                        if size > expected_size:
                            raise ValueError(f"Size mismatch for {name}")
                        dest.write(chunk)
                        digest.update(chunk)
                actual_hash = digest.hexdigest()
                if size != expected_size or (expected_hash and actual_hash != expected_hash):
                    raise ValueError(f"Size or SHA-256 mismatch for {name}")
                # Never replace the bytes of a published version with different bytes. Older
                # clients may still have the release's metadata and be downloading this file.
                if old_hash and old_hash != actual_hash:
                    raise ValueError(f"Published APK differs: {name}")
                if target.exists() and checksum(target) != actual_hash and old_hash != actual_hash:
                    raise ValueError(f"Published APK differs: {name}")
                asset["digest"] = "sha256:" + actual_hash
                pending.append((partial, target))

            # Other upstream attachments are irrelevant to Toque and are not mirrored.
            release["assets"] = assets
            metadata = staging / "release.json"
            metadata.write_text(json.dumps(release, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
            for partial, target in pending:
                partial.replace(target)
            metadata.replace(output / "release.json")
        print(f"Published {release['tag_name']} in {output}", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path, help="directory to publish")
    parser.add_argument("--interval", type=int, default=0, help="repeat every N seconds (0: once)")
    args = parser.parse_args()
    if args.interval < 0:
        parser.error("--interval must be non-negative")
    while True:
        try:
            mirror_release(args.output)
        except (OSError, ValueError, KeyError, TypeError) as error:
            print(f"Update mirror failed: {error}", file=sys.stderr, flush=True)
            if not args.interval:
                return 1
        if not args.interval:
            return 0
        time.sleep(args.interval)


if __name__ == "__main__":
    sys.exit(main())
