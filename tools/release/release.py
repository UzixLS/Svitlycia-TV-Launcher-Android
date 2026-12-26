#!/usr/bin/env python3
"""Publish a rolling nightly or prepare a reviewable version draft."""

import argparse
from dataclasses import dataclass
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import urllib.error
import urllib.parse
import urllib.request
from zipfile import BadZipFile, ZipFile


VERSION = r"(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)"
BOT = "github-actions[bot]"


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def git(*args):
    return subprocess.check_output(["git", *args], text=True, encoding="utf-8").strip()


@dataclass(frozen=True)
class Plan:
    commit: str
    version: str
    nightly: bool

    @property
    def tag(self):
        return "nightly" if self.nightly else f"v{self.version}"

    @property
    def base(self):
        label = "nightly" if self.nightly else self.version
        return f"Svitlycia-{label}"

    @property
    def files(self):
        return [self.base + suffix for suffix in (".apk", "-source.zip", "-dependencies.zip")]

    def label(self, name):
        if self.nightly:
            return f"{name} ({self.version}, {self.commit})"
        return f"{name} ({self.commit[:12]})"


def resolve(tag, head):
    require(re.fullmatch(r"[a-f0-9]{40}", head) and git("rev-parse", "HEAD") == head,
            "Expected the workflow's default-branch checkout.")
    commit = head
    if tag:
        require(re.fullmatch("v" + VERSION, tag), "Expected an existing vMAJOR.MINOR.PATCH tag.")
        commit = git("rev-parse", "--verify", f"refs/tags/{tag}^{{commit}}")
        # Never build a detached tag from an unrelated branch in this pipeline.
        require(subprocess.run(["git", "merge-base", "--is-ancestor", commit, head]).returncode == 0,
                "The version tag must point to a commit on the default branch.")
    gradle = git("show", f"{commit}:app/build.gradle.kts")
    names = re.findall(r'^\s*versionName\s*=\s*"(' + VERSION + r')"\s*$', gradle, re.M)
    require(len(names) == 1, "Expected one numeric versionName in app/build.gradle.kts.")
    plan = Plan(commit, names[0], not tag)
    require(not tag or tag == plan.tag, "Tag and Gradle versionName differ.")
    return plan


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


class GitHub:
    """Only contact GitHub.com. Never forward a token to a redirect or an upload URL from JSON."""

    def __init__(self):
        repository = os.environ["GITHUB_REPOSITORY"]
        require(re.fullmatch(r"[\w.-]+/[\w.-]+", repository), "Invalid repository.")
        self.prefix = f"/repos/{repository}"
        self.opener = urllib.request.build_opener(NoRedirect)
        self.headers = {
            "Authorization": "Bearer " + os.environ["GH_TOKEN"],
            "Accept": "application/vnd.github+json",
            "X-GitHub-Api-Version": "2022-11-28",
            "User-Agent": "Svitlycia-releases",
        }

    def __call__(self, path, method="GET", body=None, *, file=None, missing_ok=False):
        api = "https://uploads.github.com" if file else "https://api.github.com"
        headers = self.headers.copy()
        if file:
            body = file.open("rb")
            headers.update({"Content-Type": "application/octet-stream",
                            "Content-Length": str(file.stat().st_size)})
        elif body is not None:
            body = json.dumps(body).encode()
            headers["Content-Type"] = "application/json"
        request = urllib.request.Request(api + self.prefix + path, body, headers, method=method)
        try:
            with self.opener.open(request, timeout=300) as response:
                return json.load(response) if response.status != 204 else None
        except urllib.error.HTTPError as error:
            if missing_ok and error.code == 404:
                return None
            raise ValueError(f"{method} {path.split('?')[0]} returned HTTP {error.code}.") from None
        finally:
            if file:
                body.close()


def pages(api, path):
    page = 1
    while True:
        rows = api(f"{path}?per_page=100&page={page}")
        yield from rows
        if len(rows) < 100:
            return
        page += 1


def published(api, plan):
    if plan.nightly:
        current_head(api, plan)
        record = nightly_record(api)
        if not record or record["draft"] or identify(record) != plan:
            return False
        path = f"/releases/{int(record['id'])}"
        if len(files_at(api, path)) != 4:
            return False  # Finish interrupted cleanup in the write-enabled job.
        verify_live(api, path, plan)
        return True
    release = api(f"/releases/tags/{plan.tag}", missing_ok=True)
    return bool(release and not release["draft"])


def check_tag(api, plan):
    ref = api(f"/git/ref/tags/{plan.tag}", missing_ok=True)
    require(ref is not None, "Version tag was deleted.")
    obj = ref["object"]
    # Both lightweight and annotated tags are valid.
    for _ in range(8):
        if obj["type"] != "tag":
            break
        obj = api("/git/tags/" + obj["sha"])["object"]
    require(obj["type"] == "commit" and obj["sha"] == plan.commit, "Tag target changed.")


def owned_draft(release, plan):
    # For an existing tag GitHub can ignore target_commitish and report a branch.
    # The tag itself is checked separately, including before final publication.
    target = release.get("target_commitish") or ""
    exact = target == plan.commit
    if not exact and not re.fullmatch(r"[a-f0-9]{40}", target):
        exact = plan.commit in (release.get("body") or "") or any(
            a["name"] in plan.files and a.get("label") == plan.label(a["name"])
            and a["uploader"]["login"] == BOT for a in release.get("assets", [])
        )
    require(release["draft"] and not release.get("immutable")
            and release["author"]["login"] == BOT and release["tag_name"] == plan.tag
            and exact,
            "Refusing to modify a published, foreign or mismatched release.")


def find_draft(api, plan):
    matches = [r for r in pages(api, "/releases") if r["tag_name"] == plan.tag]
    require(len(matches) <= 1, "Ambiguous drafts for this tag.")
    if matches:
        owned_draft(matches[0], plan)
        return matches[0]
    name = f"Svitlycia TV Launcher {plan.version}"
    text = f"Built from {plan.commit}. Download the APK for Android TV 8.0 or later."
    text += "\n\nSHA256SUMS covers the APK, project source and dependency sources."
    release = api("/releases", "POST", {
        "tag_name": plan.tag,
        "name": name, "body": text, "draft": True, "prerelease": False,
    })
    owned_draft(release, plan)
    return release


def digest(asset, plan):
    require(asset["uploader"]["login"] == BOT and asset["label"] == plan.label(asset["name"])
            and asset["state"] == "uploaded" and asset["size"] > 0
            and re.fullmatch(r"sha256:[0-9a-f]{64}", asset.get("digest") or ""),
            f"Unverified or conflicting asset {asset['name']}.")
    return asset["digest"][7:]


def add_asset(api, path, plan, file, previous):
    if previous:
        if previous["state"] != "starter":
            # A rerun may produce different ZIP timestamps. Keep verified files from
            # this exact revision, and checksum the bytes that GitHub actually has.
            return digest(previous, plan)
        # GitHub can leave a zero-byte starter after an interrupted HTTP upload.
        require(previous["size"] == 0 and previous["uploader"]["login"] == BOT
                and previous["label"] == plan.label(file.name), "Unrecognized unfinished upload.")
        owned_draft(api(path), plan)
        api(f"/releases/assets/{int(previous['id'])}", "DELETE")
    owned_draft(api(path), plan)
    params = urllib.parse.urlencode({"name": file.name, "label": plan.label(file.name)}, quote_via=urllib.parse.quote)
    asset = api(f"{path}/assets?{params}", "POST", file=file)
    with file.open("rb") as stream:
        checksum = hashlib.file_digest(stream, "sha256").hexdigest()
    require(asset["name"] == file.name and digest(asset, plan) == checksum,
            "GitHub upload checksum mismatch.")
    return checksum


def current_head(api, plan):
    branch = urllib.parse.quote(os.environ["GITHUB_REF_NAME"], safe="/")
    head = api("/git/ref/heads/" + branch)["object"]
    require(head["type"] == "commit" and head["sha"] == plan.commit,
            "Stale nightly. Start a fresh run from the default branch.")


def nightly_ref(api):
    ref = api("/git/ref/tags/nightly", missing_ok=True)
    if ref is None:
        return None
    require(ref["object"]["type"] == "commit", "Refusing to move an annotated nightly tag.")
    return ref["object"]["sha"]


def details(plan):
    return {
        "name": f"Nightly · Svitlycia TV Launcher {plan.version} · {plan.commit[:12]}",
        "body": ("Preview build for Android TV 8.0 or later.\n\n"
                 f"Version **{plan.version}** · Built from {plan.commit}.\n\n"
                 "Download the signed APK and both source archives. Verify the three files with "
                 "`sha256sum --check SHA256SUMS`.\n\n"
                 f"<!-- svitlycia-nightly-v1 {plan.version} {plan.commit} -->"),
        "prerelease": True, "make_latest": "false",
    }


def identify(record):
    text = (record.get("body") or "").replace("\r\n", "\n")
    match = re.search(r"<!-- svitlycia-nightly-v1 (" + VERSION + r") ([a-f0-9]{40}) -->\Z", text)
    require(match and record["author"]["login"] == BOT and record["prerelease"]
            and not record.get("immutable") and record["tag_name"] == "nightly",
            "Refusing to edit a foreign, stable or immutable release.")
    version, sha = match.groups()
    plan = Plan(sha, version, True)
    expected = details(plan)
    require(text == expected["body"] and record["name"] == expected["name"],
            "Nightly release notes or title have been edited.")
    return plan


def nightly_record(api):
    records = [r for r in pages(api, "/releases") if r["tag_name"] == "nightly"]
    require(len(records) <= 1, "Conflicting nightly releases.")
    if not records:
        require(not nightly_ref(api), "An unmanaged nightly tag already exists.")
        return None
    record = records[0]
    plan = identify(record)
    if record["draft"]:
        require(record["target_commitish"] == plan.commit and not nightly_ref(api),
                "Conflicting nightly draft or tag.")
    else:
        require(nightly_ref(api), "The nightly tag is missing.")
    return record


def manifest(checks):
    return "".join(f"{sha}  {name}\n" for name, sha in checks.items()).encode("ascii")


def complete(assets, plan):
    files = {a["name"]: a for a in assets}
    require(len(files) == len(assets) and set(files) == {*plan.files, "SHA256SUMS"},
            "Incomplete nightly asset set.")
    expected = manifest({name: digest(files[name], plan) for name in plan.files})
    require(digest(files["SHA256SUMS"], plan) == hashlib.sha256(expected).hexdigest(),
            "Invalid nightly SHA256SUMS.")
    return files


def asset_plan(asset):
    """Recognize only our own canonical files and recoverable transaction names."""
    label = asset.get("label") or ""
    match = re.fullmatch(r"([^ ]+) \((" + VERSION + r"), ([a-f0-9]{40})\)", label)
    require(match and asset["uploader"]["login"] == BOT, "Foreign nightly asset.")
    name, version, sha = match.groups()
    plan = Plan(sha, version, True)
    require(name in [*plan.files, "SHA256SUMS"] and asset["name"] in
            (name, f"candidate-{sha}-{name}", f"previous-{sha}-{name}"),
            "Unexpected nightly filename or label.")
    return plan, name


def rename(api, asset, name):
    changed = api(f"/releases/assets/{int(asset['id'])}", "PATCH",
                  {"name": name, "label": asset["label"]})
    require(changed["name"] == name and changed["digest"] == asset["digest"]
            and changed["id"] == asset["id"], "Asset rename failed.")


def remove(api, assets):
    for asset in assets:
        api(f"/releases/assets/{int(asset['id'])}", "DELETE")


def files_at(api, path):
    return list(pages(api, path + "/assets"))


def check_inventory(api, path, expected):
    # Download counters and timestamps can legitimately change during the swap.
    def identity(a):
        return (a["id"], a["name"], a["label"], a["uploader"]["login"],
                a["state"], a["size"], a["digest"])

    require(sorted(map(identity, files_at(api, path))) == sorted(map(identity, expected)),
            "Nightly asset inventory changed during publication.")


def verify_live(api, path, plan):
    record = api(path)
    require(not record["draft"] and identify(record) == plan
            and nightly_ref(api) == plan.commit, "Nightly changed during publication.")
    return complete(files_at(api, path), plan)


def recover(api, path):
    """The tag is the commit point. Before it moves, restore the previous files.
    After it moves, finish updating metadata. This also handles a lost HTTP reply.
    """
    record = api(path)
    old = identify(record)
    tag = nightly_ref(api)
    require(tag and not record["draft"], "Cannot recover a missing nightly.")
    live, spare = [], []
    for asset in files_at(api, path):
        owner, name = asset_plan(asset)
        if owner.commit == tag:
            require(not asset["name"].startswith("candidate-"), "Unexpected candidate for live tag.")
            live.append((asset, name, owner))
        else:
            spare.append((asset, name, owner))
    require(live, "The nightly tag moved outside the workflow.")
    active = live[0][2]
    complete([dict(a, name=n) for a, n, _ in live], active)
    if old != active:
        require(all(a["name"] == n for a, n, _ in live)
                and all(a["name"].startswith("previous-") for a, _, _ in spare),
                "Unrecognized nightly tag change.")
        complete([dict(a, name=n) for a, n, _ in spare], old)
        api(path, "PATCH", details(active))
    else:
        for asset, name, owner in spare:
            if asset["name"] == name:
                rename(api, asset, f"candidate-{owner.commit}-{name}")
        for asset, name, _ in live:
            if asset["name"] != name:
                rename(api, asset, name)
    require(nightly_ref(api) == tag and identify(api(path)) == active, "Nightly changed.")
    remove(api, [a for a, _, _ in spare])
    verify_live(api, path, active)
    return active


def stage(api, path, plan, directory, prefix):
    checks, uploads = {}, []
    for name in [*plan.files, "SHA256SUMS"]:
        file = directory / name
        if name == "SHA256SUMS":
            require(not file.is_symlink(), "Invalid checksum path.")
            file.write_bytes(manifest(checks))
        with file.open("rb") as stream:
            checksum = hashlib.file_digest(stream, "sha256").hexdigest()
        params = urllib.parse.urlencode({"name": prefix + name, "label": plan.label(name)},
                                        quote_via=urllib.parse.quote)
        asset = api(f"{path}/assets?{params}", "POST", file=file)
        require(asset["name"] == prefix + name and digest(dict(asset, name=name), plan) == checksum,
                "Invalid nightly upload.")
        uploads.append(asset)
        checks[name] = checksum
    return uploads


def initial(api, plan, directory, record):
    current_head(api, plan)
    metadata = {**details(plan), "target_commitish": plan.commit}
    if not record:
        record = api("/releases", "POST", {**metadata, "tag_name": plan.tag, "draft": True})
    path = f"/releases/{int(record['id'])}"
    old = identify(record)
    require(record["draft"], "Not the first nightly draft.")
    partial = files_at(api, path)
    require(all(asset_plan(a)[0] == old and a["name"] in [*old.files, "SHA256SUMS"]
                for a in partial), "Unexpected files in first nightly draft.")
    remove(api, partial)
    if old != plan:
        api(path, "PATCH", metadata)
    staged = stage(api, path, plan, directory, "")
    complete(staged, plan)
    check_inventory(api, path, staged)
    draft = api(path)
    require(identify(draft) == plan and draft["draft"] and
            draft["target_commitish"] == plan.commit and not nightly_ref(api), "Draft changed.")
    current_head(api, plan)
    # Publishing the first draft creates the single lightweight tag at this exact commit.
    api(path, "PATCH", {**metadata, "draft": False})
    verify_live(api, path, plan)


def replace_nightly(api, path, previous, plan, directory):
    def check_previous():
        record = api(path)
        require(not record["draft"] and identify(record) == previous
                and nightly_ref(api) == previous.commit, "Nightly changed during upload.")

    old = verify_live(api, path, previous)
    prefix = f"candidate-{plan.commit}-"
    try:
        pending = stage(api, path, plan, directory, prefix)
        check_inventory(api, path, [*old.values(), *pending])
        candidates = complete([dict(a, name=a["name"].removeprefix(prefix)) for a in pending], plan)
        check_previous()
        current_head(api, plan)
        backups = []
        for name, new in candidates.items():
            previous_name = f"previous-{previous.commit}-{name}"
            rename(api, old[name], previous_name)
            rename(api, new, name)
            backups.append(dict(old[name], name=previous_name))
        check_inventory(api, path, [*backups, *candidates.values()])
        current_head(api, plan)
        check_previous()
        api("/git/refs/tags/nightly", "PATCH", {"sha": plan.commit, "force": True})
        require(recover(api, path) == plan, "Tag was not updated.")
    except Exception:
        recover(api, path)
        raise


def publish_nightly(api, plan, directory):
    current_head(api, plan)
    record = nightly_record(api)
    if not record or record["draft"]:
        initial(api, plan, directory, record)
    else:
        path = f"/releases/{int(record['id'])}"
        active = recover(api, path)
        if plan != active:
            replace_nightly(api, path, active, plan, directory)
    print(f"Nightly is ready at {plan.commit}.")


def publish(api, plan, directory):
    if published(api, plan):
        print("Already published. Leaving the release untouched.")
        return
    for name in plan.files:
        file = directory / name
        require(file.is_file() and not file.is_symlink() and file.stat().st_size > 0, f"Missing {name}.")
    if plan.nightly:
        return publish_nightly(api, plan, directory)
    check_tag(api, plan)
    release = find_draft(api, plan)
    path = f"/releases/{int(release['id'])}"
    assets = {a["name"]: a for a in pages(api, path + "/assets")}
    sums = directory / "SHA256SUMS"
    if sums.name in assets and assets[sums.name]["state"] != "starter":
        require(all(name in assets for name in plan.files), "Incomplete draft with an existing manifest.")
    checks = {}
    for name in plan.files:
        checks[name] = add_asset(api, path, plan, directory / name, assets.get(name))
    text = manifest(checks)
    require(not sums.is_symlink(), "Invalid checksum path.")
    sums.write_bytes(text)
    checks[sums.name] = add_asset(api, path, plan, sums, assets.get(sums.name))
    require(checks[sums.name] == hashlib.sha256(text).hexdigest(), "Existing checksum manifest differs.")
    final = {a["name"]: a for a in pages(api, path + "/assets")}
    require(all(name in final and digest(final[name], plan) == sha for name, sha in checks.items()),
            "Release assets changed during verification.")
    check_tag(api, plan)
    owned_draft(api(path), plan)
    print(f"Draft for {plan.tag} is ready for human review.")


def verify_archives(directory, plan):
    # Nightly filenames intentionally carry no revision. Both exporters embed
    # their exact checkout SHA in the archive comment.
    for name in plan.files[1:]:
        with ZipFile(directory / name) as archive:
            require(archive.comment == plan.commit.encode("ascii"), f"Wrong revision in {name}.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=["plan", "publish"])
    args = parser.parse_args()
    plan = resolve(os.getenv("RELEASE_TAG", ""), os.environ["GITHUB_SHA"])
    api = GitHub()
    if args.command == "plan":
        skip = published(api, plan)
        if not skip and not plan.nightly:
            check_tag(api, plan)
        with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as output:
            print(f"skip={str(skip).lower()}", f"commit={plan.commit}", f"version={plan.version}",
                  f"base={plan.base}", sep="\n", file=output)
        print(f"{plan.tag} already published." if skip else f"Build {plan.tag} from {plan.commit}.")
    else:
        require(plan.commit == os.environ["BUILD_COMMIT"], "Tag changed after planning.")
        verify_archives(Path("bundle"), plan)
        publish(api, plan, Path("bundle"))


if __name__ == "__main__":
    try:
        main()
    except (ValueError, KeyError, OSError, BadZipFile, subprocess.CalledProcessError) as error:
        sys.exit(f"Release failed: {error}")
