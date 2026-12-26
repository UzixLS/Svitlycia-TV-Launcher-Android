#!/usr/bin/env python3
"""Plan a release, then resume a bot-owned draft without replacing uploaded files."""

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
        return f"nightly-{self.commit}" if self.nightly else f"v{self.version}"

    @property
    def base(self):
        label = f"{self.version}-nightly-{self.commit[:12]}" if self.nightly else self.version
        return f"Svitlycia-{label}"

    @property
    def files(self):
        return [self.base + suffix for suffix in (".apk", "-source.zip", "-dependencies.zip")]

    def label(self, name):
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
    release = api(f"/releases/tags/{plan.tag}", missing_ok=True)
    return bool(release and not release["draft"])


def check_tag(api, plan):
    ref = api(f"/git/ref/tags/{plan.tag}", missing_ok=True)
    if ref is None:
        require(plan.nightly, "Version tag was deleted.")
        return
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
    if not exact and not plan.nightly and not re.fullmatch(r"[a-f0-9]{40}", target):
        exact = plan.commit in (release.get("body") or "") or any(
            a["name"] in plan.files and a.get("label") == plan.label(a["name"])
            and a["uploader"]["login"] == BOT for a in release.get("assets", [])
        )
    require(release["draft"] and not release.get("immutable")
            and release["author"]["login"] == BOT and release["tag_name"] == plan.tag
            and exact
            and (not plan.nightly or release["prerelease"]),
            "Refusing to modify a published, foreign or mismatched release.")


def find_draft(api, plan):
    matches = [r for r in pages(api, "/releases") if r["tag_name"] == plan.tag]
    require(len(matches) <= 1, "Ambiguous drafts for this tag.")
    if matches:
        owned_draft(matches[0], plan)
        return matches[0]
    name = f"Svitlycia TV Launcher {plan.version}"
    if plan.nightly:
        name += f" · Nightly {plan.commit[:12]}"
    text = "Nightly preview. " if plan.nightly else ""
    text += f"Built from {plan.commit}. Download the APK for Android TV 8.0 or later."
    text += "\n\nSHA256SUMS covers the APK, project source and dependency sources."
    release = api("/releases", "POST", {
        "tag_name": plan.tag,
        **({"target_commitish": plan.commit} if plan.nightly else {}),
        "name": name, "body": text, "draft": True, "prerelease": plan.nightly,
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


def publish(api, plan, directory):
    if published(api, plan):
        print("Already published. Leaving the release untouched.")
        return
    for name in plan.files:
        file = directory / name
        require(file.is_file() and not file.is_symlink() and file.stat().st_size > 0, f"Missing {name}.")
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
    text = "".join(f"{sha}  {name}\n" for name, sha in checks.items()).encode("ascii")
    require(not sums.is_symlink(), "Invalid checksum path.")
    sums.write_bytes(text)
    checks[sums.name] = add_asset(api, path, plan, sums, assets.get(sums.name))
    require(checks[sums.name] == hashlib.sha256(text).hexdigest(), "Existing checksum manifest differs.")
    final = {a["name"]: a for a in pages(api, path + "/assets")}
    require(all(name in final and digest(final[name], plan) == sha for name, sha in checks.items()),
            "Release assets changed during verification.")
    check_tag(api, plan)
    owned_draft(api(path), plan)
    if plan.nightly:
        require(set(checks) == set(final), "Unexpected assets in the nightly draft.")
        api(path, "PATCH", {"draft": False, "prerelease": True, "make_latest": "false"})
        print(f"Published {plan.tag} as a prerelease.")
    else:
        print(f"Draft for {plan.tag} is ready for human review.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=["plan", "publish"])
    args = parser.parse_args()
    plan = resolve(os.getenv("RELEASE_TAG", ""), os.environ["GITHUB_SHA"])
    api = GitHub()
    if args.command == "plan":
        skip = published(api, plan)
        if not skip:
            check_tag(api, plan)
        with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as output:
            print(f"skip={str(skip).lower()}", f"commit={plan.commit}", f"version={plan.version}",
                  f"base={plan.base}", sep="\n", file=output)
        print(f"{plan.tag} already published." if skip else f"Build {plan.tag} from {plan.commit}.")
    else:
        require(plan.commit == os.environ["BUILD_COMMIT"], "Tag changed after planning.")
        publish(api, plan, Path("bundle"))


if __name__ == "__main__":
    try:
        main()
    except (ValueError, KeyError, OSError, subprocess.CalledProcessError) as error:
        sys.exit(f"Release failed: {error}")
