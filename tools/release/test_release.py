"""Exercise release state transitions entirely in memory. No tokens, tags or remotes needed."""

from copy import deepcopy
import hashlib
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from urllib.parse import parse_qs
from zipfile import ZipFile

import release


COMMIT = "abcd" * 10
STABLE = release.Plan(COMMIT, "1.2.3", False)
NIGHTLY = release.Plan(COMMIT, "1.2.3", True)


class Releases:
    def __init__(self):
        self.target = COMMIT
        self.record = None
        self.assets = {}
        self.changes = []
        self.bytes = {}

    def __call__(self, path, method="GET", body=None, *, file=None, missing_ok=False):
        route, _, query = path.partition("?")
        if method != "GET":
            self.changes.append((method, route))
        if route.startswith("/git/ref/tags/"):
            if self.target is None:
                return None
            return {"object": {"type": "tag", "sha": "1" * 40}}
        if route.startswith("/git/tags/"):
            return {"object": {"type": "commit", "sha": self.target}}
        if route.startswith("/releases/tags/"):
            return self.record if self.record and not self.record["draft"] else None
        if route == "/releases" and method == "POST":
            if self.record:
                raise AssertionError("A duplicate draft was created")
            self.record = {"id": 17, "author": {"login": release.BOT}, "target_commitish": "main", **body}
            return self.record
        if route == "/releases":
            return [self("/releases/17")] if self.record else []
        if route == "/releases/17":
            if method == "PATCH":
                self.record.update(body)
            return dict(self.record, assets=list(self.assets.values()))
        if route == "/releases/17/assets" and method == "POST":
            fields = parse_qs(query)
            name = fields["name"][0]
            if name in self.assets:
                raise AssertionError("An existing file was replaced")
            data = file.read_bytes()
            self.bytes[name] = data
            self.assets[name] = {
                "id": len(self.assets) + 1, "name": name, "label": fields["label"][0],
                "state": "uploaded", "size": len(data), "uploader": {"login": release.BOT},
                "digest": "sha256:" + hashlib.sha256(data).hexdigest(),
            }
            return self.assets[name]
        if route == "/releases/17/assets":
            return list(self.assets.values())
        if method == "DELETE" and route.startswith("/releases/assets/"):
            key = next(k for k, v in self.assets.items() if v["id"] == int(route.split("/")[-1]))
            del self.assets[key]
            return None
        raise AssertionError((method, path))


class Publishing(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.folder = Path(folder.name)
        self.api = Releases()
        for name in STABLE.files:
            (self.folder / name).write_bytes(name.encode())

    def publish(self, plan=STABLE):
        release.publish(self.api, plan, self.folder)

    def test_both_archives_must_match_the_build_even_with_fixed_filenames(self):
        for changed in [None, *NIGHTLY.files[1:]]:
            with self.subTest(stale=changed):
                for name in NIGHTLY.files[1:]:
                    with ZipFile(self.folder / name, "w") as archive:
                        archive.writestr("source.txt", b"fixture")
                        archive.comment = b"f" * 40 if name == changed else COMMIT.encode("ascii")
                if changed:
                    with self.assertRaisesRegex(ValueError, "Wrong revision"):
                        release.verify_archives(self.folder, NIGHTLY)
                else:
                    release.verify_archives(self.folder, NIGHTLY)

    def test_manual_edits_and_completed_assets_survive_a_rebuild(self):
        self.publish()
        self.assertTrue(self.api.record["draft"])
        self.api.record.update(name="Reviewed title", body="My notes")
        before = deepcopy(self.api.record)
        self.api.changes.clear()
        for name in STABLE.files:
            (self.folder / name).write_bytes(b"different ZIP timestamp or signature")
        self.publish()
        self.assertFalse(self.api.changes)
        self.assertEqual(self.api.record, before)

    def test_resume_uses_real_digests_even_if_bytes_change(self):
        release.find_draft(self.api, STABLE)
        apk = STABLE.files[0]
        release.add_asset(self.api, "/releases/17", STABLE, self.folder / apk, None)
        (self.folder / apk).write_bytes(b"different on rerun")
        self.api.record["body"] = "Notes in progress"
        self.publish()
        self.assertEqual(self.api.record["body"], "Notes in progress")
        self.assertEqual(self.api.bytes[apk], apk.encode())
        self.assertEqual(len(self.api.assets), 4)
        for line in self.api.bytes["SHA256SUMS"].decode().splitlines():
            sha, filename = line.split()
            self.assertEqual(sha, hashlib.sha256(self.api.bytes[filename]).hexdigest())

    def test_recover_bot_owned_zero_byte_starter_only(self):
        release.find_draft(self.api, STABLE)
        name = STABLE.files[0]
        asset = release.add_asset(self.api, "/releases/17", STABLE, self.folder / name, None)
        self.api.assets[name].update(state="starter", size=1)
        with self.assertRaises(ValueError):
            self.publish()
        self.api.assets[name].update(size=0)
        self.publish()
        self.assertEqual(self.api.assets[name]["digest"], "sha256:" + asset)

    def test_published_release_never_modified(self):
        self.publish()
        self.api.record.update(draft=False, immutable=True)
        self.api.changes.clear()
        self.publish()
        self.assertFalse(self.api.changes)

    def test_foreign_draft_and_immutable_draft_never_modified(self):
        for other in ({"author": {"login": "developer"}}, {"immutable": True},
                      {"target_commitish": "b" * 40}):
            self.api = Releases()
            release.find_draft(self.api, STABLE)
            self.api.record.update(other)
            self.api.changes.clear()
            with self.assertRaises(ValueError):
                self.publish()
            self.assertFalse(self.api.changes)

    def test_preexisting_user_asset_is_not_replaced(self):
        self.publish()
        self.api.assets[STABLE.files[0]]["uploader"]["login"] = "developer"
        self.api.changes.clear()
        with self.assertRaises(ValueError):
            self.publish()
        self.assertFalse(self.api.changes)

    def test_deleted_or_moved_tag(self):
        for self.api.target in [None, "0" * 40]:
            with self.assertRaises(ValueError):
                self.publish()
        self.assertIsNone(self.api.record)

    def test_missing_source_archive_prevents_publication(self):
        (self.folder / STABLE.files[2]).unlink()
        with self.assertRaises(ValueError):
            self.publish()
        self.assertFalse(self.api.changes)

    def test_corrupted_digest_stops_version_draft(self):
        release.find_draft(self.api, STABLE)
        name = STABLE.files[0]
        release.add_asset(self.api, "/releases/17", STABLE, self.folder / name, None)
        self.api.assets[name]["digest"] = None
        self.api.changes.clear()
        with self.assertRaises(ValueError):
            self.publish()
        self.assertTrue(self.api.record["draft"])
        self.assertFalse(self.api.changes)

    @patch("release.subprocess.run")
    @patch("release.git")
    def test_tag_must_match_version_and_be_on_default_branch(self, git, run):
        git.side_effect = lambda *args: 'versionName = "1.2.3"' if args[0] == "show" else COMMIT
        run.return_value.returncode = 0
        self.assertEqual(release.resolve("v1.2.3", COMMIT), STABLE)
        self.assertEqual(release.resolve("", COMMIT), NIGHTLY)
        for tag in ["v1.2.4", "v1.2.3;exit", "main", "v01.2.3", "v1.2.3\n"]:
            with self.assertRaises(ValueError):
                release.resolve(tag, COMMIT)
        run.return_value.returncode = 1
        with self.assertRaisesRegex(ValueError, "default branch"):
            release.resolve("v1.2.3", COMMIT)
