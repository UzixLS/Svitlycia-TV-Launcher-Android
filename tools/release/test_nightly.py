"""Test the moving nightly release locally, including failures at GitHub write boundaries."""

from contextlib import redirect_stdout
from copy import deepcopy
import hashlib
import io
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
from urllib.parse import parse_qs

import release


OLD = release.Plan("a" * 40, "1.2.3", True)
NEW = release.Plan("b" * 40, "1.2.4", True)
FILES = ("Svitlycia-nightly.apk", "Svitlycia-nightly-source.zip",
         "Svitlycia-nightly-dependencies.zip")
NAMES = (*FILES, "SHA256SUMS")


class Stopped(BaseException):
    """The runner was killed without an opportunity to roll back."""


class NightlyAPI:
    """A write can fail before it reaches GitHub, or after GitHub has applied it."""

    def __init__(self, head=OLD.commit):
        self.refs = {"heads/master": head}
        self.releases = {}
        self.data = {}
        self.last_asset = 0
        self.annotated = set()
        self.changes = []
        self.failure = None
        self.error = ValueError
        self.stopped = False
        self.after_write = None

    @property
    def nightly(self):
        return next((r for r in self.releases.values() if r["tag_name"] == "nightly"), None)

    def interrupt(self, stage):
        if self.failure == (len(self.changes), stage):
            self.failure = None
            self.stopped = self.error is Stopped
            raise self.error("Interrupted " + stage + " write")

    def __call__(self, path, method="GET", body=None, *, file=None, missing_ok=False):
        if self.stopped:
            raise Stopped()
        route, _, query = path.partition("?")
        args = parse_qs(query)
        if method != "GET":
            name = args.get("name", [(body or {}).get("name", "")])[0]
            self.changes.append((method, route, name))
            self.interrupt("before")
        result = self.request(method, route, args, body, file)
        if result is None and not missing_ok and method == "GET":
            raise ValueError(f"{method} {route} returned HTTP 404.")
        # Callers never share objects with server state, including on a lost response.
        response = deepcopy(result)
        if method != "GET":
            if self.after_write:
                self.after_write(self.changes[-1], response)
            self.interrupt("after")
        return response

    def request(self, method, route, args, body, file):
        def page(rows):
            size = int(args.get("per_page", [30])[0])
            start = (int(args.get("page", [1])[0]) - 1) * size
            return list(rows)[start:start + size]

        def ref(key):
            kind = "tag" if key in self.annotated else "commit"
            return {"ref": "refs/" + key, "object": {"type": kind, "sha": self.refs[key]}}

        if route.startswith("/git/ref/") and method == "GET":
            key = route.removeprefix("/git/ref/")
            return ref(key) if key in self.refs else None
        if route == "/git/refs/tags/nightly" and method == "PATCH":
            if "tags/nightly" not in self.refs:
                raise ValueError("Missing ref")
            if body["force"] is True:
                self.refs["tags/nightly"] = body["sha"]
                return ref("tags/nightly")
        if route.startswith("/releases/tags/") and method == "GET":
            tag = route.removeprefix("/releases/tags/")
            return next((r for r in self.releases.values() if r["tag_name"] == tag and not r["draft"]), None)
        if route == "/releases" and method == "GET":
            return page(self.releases.values())
        if route == "/releases" and method == "POST":
            rid = max(self.releases, default=0) + 1
            self.releases[rid] = {"id": rid, "assets": [], "author": {"login": release.BOT},
                                  "target_commitish": "master", "immutable": False, **body}
            return self.releases[rid]
        if route.startswith("/releases/assets/"):
            aid = int(route.split("/")[-1])
            for record in self.releases.values():
                for asset in record["assets"]:
                    if asset["id"] != aid:
                        continue
                    if method == "GET":
                        return asset
                    if method == "DELETE":
                        record["assets"].remove(asset)
                        del self.data[aid]
                        return None
                    if method == "PATCH":
                        if any(a["id"] != aid and a["name"] == body.get("name") for a in record["assets"]):
                            raise ValueError("Duplicate asset name")
                        asset.update(body)
                        return asset
            if method == "GET":
                return None
            raise ValueError("Missing release asset")
        if route.startswith("/releases/"):
            rid = int(route.split("/")[2])
            if method == "GET" and rid not in self.releases:
                return None
            record = self.releases[rid]
            if route == f"/releases/{rid}":
                if method == "GET":
                    return record
                if method == "PATCH":
                    record.update(body)
                    if not record["draft"]:
                        # Editing target_commitish cannot move an existing tag.
                        target = record["target_commitish"]
                        self.refs.setdefault("tags/" + record["tag_name"], self.refs.get("heads/" + target, target))
                    return record
            if route == f"/releases/{rid}/assets":
                if method == "GET":
                    return page(record["assets"])
                if method == "POST":
                    name = args["name"][0]
                    if any(a["name"] == name for a in record["assets"]):
                        raise ValueError("Duplicate upload")
                    self.last_asset += 1
                    aid = self.last_asset
                    data = self.data[aid] = file.read_bytes()
                    asset = {"id": aid, "name": name, "label": args.get("label", [None])[0],
                             "size": len(data), "state": "uploaded", "uploader": {"login": release.BOT},
                             "digest": "sha256:" + hashlib.sha256(data).hexdigest()}
                    record["assets"].append(asset)
                    return asset
        raise AssertionError((method, route))


def bundle(plan):
    data = {name: f"{plan.commit} {name}\n".encode() for name in FILES}
    data["SHA256SUMS"] = "".join(
        f"{hashlib.sha256(data[name]).hexdigest()}  {name}\n" for name in FILES
    ).encode()
    return data


class NightlyPublishing(unittest.TestCase):
    def setUp(self):
        self.directory = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.enterContext(patch.dict(os.environ, {"GITHUB_REF_NAME": "master"}))
        self.enterContext(patch("socket.create_connection", side_effect=AssertionError("Unexpected network access")))
        self.enterContext(redirect_stdout(io.StringIO()))
        self.api = NightlyAPI()

    def prepare(self, plan):
        data = bundle(plan)
        for name in FILES:
            (self.directory / name).write_bytes(data[name])

    def publish(self, plan):
        self.prepare(plan)
        release.publish(self.api, plan, self.directory)

    def start_update(self):
        self.publish(OLD)
        self.api.refs["heads/master"] = NEW.commit
        self.api.changes.clear()

    def assert_public(self, plan, *, clean=True):
        record = self.api.nightly
        self.assertEqual(self.api.refs.get("tags/nightly"), plan.commit)
        self.assertIn(plan.commit, record["body"])
        self.assertIn("Nightly", record["name"])
        self.assertTrue(record["prerelease"])
        self.assertFalse(record["draft"])
        self.assertEqual("false", record.get("make_latest"))
        files = {a["name"]: a for a in record["assets"]}
        if clean:
            self.assertCountEqual([a["name"] for a in record["assets"]], NAMES)
        for name, content in bundle(plan).items():
            self.assertIn(name, files)
            asset = files[name]
            self.assertEqual(asset["state"], "uploaded")
            self.assertEqual(self.api.data[asset["id"]], content)
            self.assertEqual(asset["digest"], "sha256:" + hashlib.sha256(content).hexdigest())

    def test_create_and_skip_repeat_without_a_second_write(self):
        for plan in (OLD, NEW):
            self.assertEqual(plan.tag, "nightly")
            self.assertEqual(plan.base, "Svitlycia-nightly")
            self.assertEqual(tuple(plan.files), FILES)
        self.assertFalse(release.published(self.api, OLD))
        self.publish(OLD)
        self.assert_public(OLD)
        self.assertEqual(len(self.api.releases), 1)
        self.api.changes.clear()
        self.assertTrue(release.published(self.api, OLD))
        (self.directory / FILES[0]).write_bytes(b"rebuild")
        release.publish(self.api, OLD, self.directory)
        self.assertFalse(self.api.changes)
        self.assert_public(OLD)

    def test_planning_a_new_revision_is_read_only_even_with_an_existing_tag(self):
        self.start_update()
        output = self.directory / "outputs"
        with patch.dict(os.environ, {"GITHUB_SHA": NEW.commit, "GITHUB_OUTPUT": str(output), "RELEASE_TAG": ""}), \
                patch("sys.argv", ["release.py", "plan"]), patch("release.resolve", return_value=NEW), \
                patch("release.GitHub", return_value=self.api):
            release.main()
        fields = dict(line.split("=", 1) for line in output.read_text().splitlines())
        self.assertEqual(fields["skip"], "false")
        self.assertEqual(fields["base"], "Svitlycia-nightly")
        self.assertEqual(fields["commit"], NEW.commit)
        self.assertFalse(self.api.changes)
        self.assert_public(OLD)

    def test_update_in_place_on_second_page_keeps_old_bundle_until_uploads_finish(self):
        for i in range(1, 101):
            self.api.releases[i] = {"id": i, "tag_name": f"v1.0.{i}", "draft": False, "assets": []}
        sibling = "nightly-test"
        self.api.releases[42]["tag_name"] = sibling
        self.api.refs["tags/" + sibling] = OLD.commit
        unrelated = deepcopy(self.api.releases)
        self.start_update()
        rid = self.api.nightly["id"]
        staged = []

        def observe(change, _):
            if change[0] == "POST":
                self.assert_public(OLD, clean=False)
                staged.append(change[2])

        self.api.after_write = observe
        self.assertFalse(release.published(self.api, NEW))
        self.assertFalse(self.api.changes)
        self.publish(NEW)
        self.assertCountEqual(staged, [f"candidate-{NEW.commit}-{name}" for name in NAMES])
        self.assert_public(NEW)
        self.assertEqual(self.api.nightly["id"], rid)
        self.assertEqual({i: r for i, r in self.api.releases.items() if i != rid}, unrelated)
        self.assertEqual(self.api.refs, {"heads/master": NEW.commit, "tags/nightly": NEW.commit,
                                         "tags/" + sibling: OLD.commit})
        self.assertEqual(len(self.api.data), 4)

    def test_stale_reruns_cannot_create_or_replace_nightly(self):
        self.api.refs["heads/master"] = NEW.commit
        for existing in (False, True):
            with self.subTest(existing=existing):
                if existing:
                    self.publish(NEW)
                    self.api.changes.clear()
                with self.assertRaises(ValueError):
                    release.published(self.api, OLD)
                with self.assertRaises(ValueError):
                    self.publish(OLD)
                self.assertFalse(self.api.changes)
                if existing:
                    self.assert_public(NEW)

    def test_default_branch_advanced_after_staging(self):
        self.start_update()

        def advance(change, _):
            if change[0] == "POST":
                self.api.refs["heads/master"] = "c" * 40

        self.api.after_write = advance
        with self.assertRaises(ValueError):
            self.publish(NEW)
        self.assertFalse(any(path == "/git/refs/tags/nightly" for _, path, _ in self.api.changes))
        self.assert_public(OLD, clean=False)

    def test_edit_during_rename_blocks_the_tag_switch(self):
        self.start_update()
        baseline = deepcopy(self.api)

        def edit(change, _):
            if change[0] != "PATCH" or change[2] != "SHA256SUMS":
                return
            self.api.after_write = None  # Do not repeat the edit during rollback.
            assets = self.api.nightly["assets"]
            backup = next(a for a in assets if a["name"].startswith("previous-"))
            current = next(a for a in assets if a["name"] == FILES[0])
            if target == "title":
                self.api.nightly["name"] = "Hold for review"
            elif target == "backup label":
                backup["label"] = "Hold for review"
            elif target == "backup digest":
                backup["digest"] = "sha256:" + "0" * 64
            else:
                # A different upload can have identical bytes but a different asset id.
                replaced = backup if target == "backup id" else current
                self.api.data[999] = self.api.data.pop(replaced["id"])
                replaced["id"] = 999

        for target in ("title", "backup label", "backup digest", "backup id", "new id"):
            with self.subTest(target=target):
                self.api = deepcopy(baseline)
                self.api.after_write = edit
                with self.assertRaises(ValueError):
                    self.publish(NEW)
                if target == "title":
                    self.assertEqual(self.api.nightly["name"], "Hold for review")
                if target == "backup label":
                    self.assertIn("Hold for review", [a["label"] for a in self.api.nightly["assets"]])
                self.assertEqual(self.api.refs["tags/nightly"], OLD.commit)
                self.assertFalse(any(path == "/git/refs/tags/nightly" for _, path, _ in self.api.changes))

    def test_never_adopt_an_existing_tag_without_a_release(self):
        for target in (NEW.commit, OLD.commit):
            with self.subTest(target=target):
                self.api = NightlyAPI(NEW.commit)
                self.api.refs["tags/nightly"] = target
                with self.assertRaises(ValueError):
                    release.published(self.api, NEW)
                with self.assertRaises(ValueError):
                    self.publish(NEW)
                self.assertFalse(self.api.changes)

    def interrupted_draft(self):
        self.api.failure = (2, "after")  # First attachment saved, draft still private.
        self.api.error = Stopped
        with self.assertRaises(Stopped):
            self.publish(OLD)
        self.api.stopped = False
        self.api.refs["heads/master"] = NEW.commit
        self.api.changes.clear()
        self.assertTrue(self.api.nightly["draft"])
        self.assertEqual(len(self.api.nightly["assets"]), 1)
        self.assertNotIn("tags/nightly", self.api.refs)

    def test_resume_own_draft_on_a_new_head_without_mixing_files(self):
        self.interrupted_draft()
        draft_id = self.api.nightly["id"]
        self.assertFalse(release.published(self.api, NEW))
        self.publish(NEW)
        self.assert_public(NEW)
        self.assertEqual(self.api.nightly["id"], draft_id)
        self.assertEqual(len(self.api.data), 4)

    def test_do_not_clear_a_conflicting_first_draft(self):
        self.interrupted_draft()
        baseline = deepcopy(self.api)
        for reason in ("target", "tag", "title", "body", "owner", "unrelated attachment", "wrong revision"):
            with self.subTest(reason=reason):
                self.api = deepcopy(baseline)
                record = self.api.nightly
                asset = record["assets"][0]
                if reason == "target":
                    record["target_commitish"] = NEW.commit
                elif reason == "tag":
                    self.api.refs["tags/nightly"] = OLD.commit
                elif reason == "title":
                    record["name"] = "Manual review"
                elif reason == "body":
                    record["body"] = "Manual changes\n" + record["body"]
                elif reason == "owner":
                    record["author"]["login"] = "editor"
                elif reason == "unrelated attachment":
                    asset["uploader"]["login"] = "editor"
                else:
                    asset["label"] = NEW.label(asset["name"])
                with self.assertRaises(ValueError):
                    self.publish(NEW)
                self.assertFalse(self.api.changes)
                self.assertEqual(self.api.data, baseline.data)

    def test_conflicts_abort_before_any_write(self):
        self.start_update()
        baseline = deepcopy(self.api)
        for reason in ("immutable", "foreign", "stable", "unverified", "manually relabeled",
                       "foreign upload", "extra file", "ref moved", "duplicate draft",
                       "wrong checksum", "ref missing", "annotated tag"):
            with self.subTest(reason=reason):
                self.api = deepcopy(baseline)
                record = self.api.nightly
                asset = record["assets"][0]
                if reason == "immutable":
                    record["immutable"] = True
                elif reason == "foreign":
                    record["author"]["login"] = "editor"
                elif reason == "stable":
                    record["prerelease"] = False
                elif reason == "unverified":
                    asset["digest"] = None
                elif reason == "manually relabeled":
                    asset["label"] = "Keep this copy"
                elif reason == "foreign upload":
                    asset["uploader"]["login"] = "editor"
                elif reason == "extra file":
                    record["assets"].append(dict(asset, name="notes.txt", id=500))
                elif reason == "ref moved":
                    self.api.refs["tags/nightly"] = "f" * 40
                elif reason == "ref missing":
                    del self.api.refs["tags/nightly"]
                elif reason == "wrong checksum":
                    asset["digest"] = "sha256:" + "0" * 64
                elif reason == "annotated tag":
                    self.api.annotated.add("tags/nightly")
                else:
                    self.api.releases[99] = dict(record, id=99, draft=True)
                with self.assertRaises(ValueError):
                    self.publish(NEW)
                self.assertFalse(self.api.changes)

    def test_missing_local_file_keeps_previous_release(self):
        self.start_update()
        self.prepare(NEW)
        (self.directory / FILES[-1]).unlink()
        with self.assertRaises(ValueError):
            release.publish(self.api, NEW, self.directory)
        self.assertFalse(self.api.changes)
        self.assert_public(OLD)

    def test_failed_or_corrupt_upload_never_replaces_public_files(self):
        self.start_update()
        baseline = deepcopy(self.api)
        for mode in ("starter", "bad receipt"):
            with self.subTest(mode=mode):
                self.api = deepcopy(baseline)

                def fail_upload(change, result):
                    if change[0] != "POST" or not change[2].endswith(FILES[1]):
                        return
                    if mode == "starter":
                        asset = next(a for a in self.api.nightly["assets"] if a["id"] == result["id"])
                        asset.update(state="starter", size=0, digest=None)
                        self.api.data[asset["id"]] = b""
                        raise ValueError("Upload interrupted")
                    result["digest"] = "sha256:" + "0" * 64

                self.api.after_write = fail_upload
                with self.assertRaises(ValueError):
                    self.publish(NEW)
                self.assert_public(OLD, clean=False)
                self.api.after_write = None
                self.publish(NEW)
                self.assert_public(NEW)

    def test_each_update_write_can_fail_or_lose_its_response(self):
        self.start_update()
        baseline = deepcopy(self.api)
        self.publish(NEW)
        writes = self.api.changes
        switch = next(i for i, (_, path, _) in enumerate(writes, 1) if path == "/git/refs/tags/nightly")
        for i, change in enumerate(writes, 1):
            for stage in ("before", "after"):
                with self.subTest(write=i, request=change, failure=stage):
                    self.api = deepcopy(baseline)
                    self.api.failure = (i, stage)
                    try:
                        self.publish(NEW)
                    except ValueError:
                        pass  # The workflow may fail even when recovery succeeds.
                    self.assertIsNone(self.api.failure)
                    committed = i > switch or i == switch and stage == "after"
                    self.assert_public(NEW if committed else OLD, clean=False)
                    self.publish(NEW)
                    self.assert_public(NEW)

    def test_new_runner_recovers_after_each_completed_write(self):
        later = release.Plan("c" * 40, NEW.version, True)
        for first, retry in ((True, NEW), (False, NEW), (False, later)):
            self.api = NightlyAPI(head=NEW.commit if first else OLD.commit)
            if not first:
                self.start_update()
            baseline = deepcopy(self.api)
            self.publish(NEW)
            for i, change in enumerate(self.api.changes, 1):
                with self.subTest(initial=first, retry=retry.commit[:7], write=i, request=change):
                    self.api = deepcopy(baseline)
                    self.api.failure = (i, "after")
                    self.api.error = Stopped
                    with self.assertRaises(Stopped):
                        self.publish(NEW)
                    self.api.stopped = False
                    self.api.refs["heads/master"] = retry.commit
                    # A clean rerun goes through both planning and publication.
                    count = len(self.api.changes)
                    skip = release.published(self.api, retry)
                    self.assertEqual(len(self.api.changes), count)
                    if not skip:
                        self.publish(retry)
                    self.assert_public(retry)
                    self.assertEqual(len(self.api.releases), 1)
