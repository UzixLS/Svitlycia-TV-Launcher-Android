"""Make a disposable Android instrumentation project from a trusted Svitlycia revision."""
import argparse
import hashlib
import io
import json
from pathlib import Path
import subprocess
import zipfile

ROOT = Path(__file__).resolve().parents[2]


def cases(lines):
    seen = set()
    for line in lines:
        if not line.strip():
            continue
        item = json.loads(line)
        number = item["id"]
        assert type(number) is int and 0 < number < 2**31 and number not in seen
        seen.add(number)
        assert len(seen) <= 100_000
        segments = item["path"].replace("\\", "/").split("/")
        assert 1 <= len(segments) <= 128
        assert all(s and s not in {".", ".."} and ":" not in s and "\x00" not in s for s in segments)
        result = {"id": number, "parts": [hashlib.sha256(s.encode("utf-8")).hexdigest() for s in segments]}
        if "size" in item:
            assert type(item["size"]) is int and 0 <= item["size"] < 2**63
            result["size"] = item["size"]
        yield json.dumps(result, separators=(",", ":"))


def prepare(target, entries, revision):
    def git(*args):
        return subprocess.check_output(["git", *args], cwd=ROOT)

    rev = git("rev-parse", "--verify", "--end-of-options", revision + "^{commit}").decode().strip()
    target.mkdir(parents=True, exist_ok=False)
    with zipfile.ZipFile(io.BytesIO(git("archive", "--format=zip", rev))) as archive:
        archive.extractall(target)
    setup = target / "app/build.gradle.kts"
    script = setup.read_text(encoding="utf-8")
    script = script.replace('namespace = "org.quiettv.launcher"',
                            'namespace = "org.quiettv.launcher"\n    testBuildType = "local"')
    script = script.replace('applicationId = "org.quiettv.launcher"',
                            'applicationId = "org.quiettv.launcher"\n'
                            '        testApplicationId = "org.quiettv.launcher.codecprobe"\n'
                            '        testInstrumentationRunner = "org.quiettv.launcher.player.BatchProbe"')
    key = ROOT / ".local/debug.keystore"
    if key.exists():
        script = script.replace('rootProject.file(".local/debug.keystore")',
                                "file(" + json.dumps(key.as_posix()) + ")")
    assert "testBuildType" in script and "testInstrumentationRunner" in script
    setup.write_text(script, encoding="utf-8")
    test = target / "app/src/androidTest"
    java = test / "java/org/quiettv/launcher/player"
    java.mkdir(parents=True)
    for name in ("BatchProbe.kt", "ProbeAudio.kt", "ProbeCatalog.kt"):
        (target / "tools/media-probe" / name).rename(java / name)
    assets = test / "assets"
    assets.mkdir()
    with entries.open("r", encoding="utf-8-sig") as src:
        content = "\n".join(cases(src))
    if not content:
        raise ValueError("An explicit list of test items is required")
    (assets / "cases.jsonl").write_text(content + "\n", encoding="utf-8")


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("revision")
    cli.add_argument("new_directory", type=Path)
    cli.add_argument("manifest", type=Path)
    args = cli.parse_args()
    prepare(args.new_directory.resolve(), args.manifest, args.revision)
