"""Generate all media locally. Neither network input nor third-party clips are used."""

from pathlib import Path
import subprocess


def generate(assets: Path) -> None:
    assets = assets.resolve()
    if assets == (Path(__file__).resolve().parents[2] / "app/src/main/assets").resolve():
        raise ValueError("Use the disposable E2E checkout for generated media.")
    assets.mkdir(parents=True, exist_ok=True)

    def ffmpeg(name, *args):
        subprocess.run(
            ["ffmpeg", "-nostdin", "-v", "error", "-y", *args, str(assets / name)],
            check=True, timeout=180,
        )

    def tone(hz):
        # A low-level calibration tone. The test player also sets its volume to zero.
        return ["-f", "lavfi", "-i", f"sine=frequency={hz}:sample_rate=24000,volume=0.01"]

    def pattern(rate, width=160):
        return ["-f", "lavfi", "-i", f"testsrc=size={width}x96:rate={rate},format=yuv420p",
                *tone(431)]

    audio = ["-c:a", "aac", "-b:a", "24k"]
    avc = ["-c:v", "libx264", "-threads:v", "2", "-preset", "veryfast", "-crf", "32",
           "-g", "12", "-bf", "0", "-sc_threshold", "0"]
    fast = ["-movflags", "+faststart"]
    ffmpeg("live.ts", *pattern(12), "-t", "4", *avc, *audio, "-f", "mpegts")
    ffmpeg("seek.mp4", *pattern(12), "-t", "1200", *avc, *audio, *fast)
    ffmpeg("ending.mp4", *pattern(24), "-t", "15", *avc, *audio, *fast)
    # Distinct widths identify frames from each movie even if a decoder is reused.
    ffmpeg("part2.mp4", *pattern(24, 192), "-t", "3", *avc, *audio, *fast)
    ffmpeg("part10.mp4", *pattern(24, 224), "-t", "4", *avc, *audio, *fast)
    # Keep the decoder recovery case outside the low-frame-rate software preference.
    ffmpeg("tracks.mp4", *pattern(30), *tone(733), "-t", "60", "-map", "0:v", "-map", "1:a",
           "-map", "2:a", *avc, *audio, "-metadata:s:a:0", "language=eng",
           "-metadata:s:a:1", "language=ukr", *fast)
    ffmpeg("short.m4a", *tone(349), "-t", "3", *audio, *fast)
    ffmpeg("long.m4a", *tone(517), "-t", "240", *audio, *fast)
    for name, spec in [("wide.png", "blue:s=320x180"), ("tall.png", "yellow:s=180x320")]:
        ffmpeg(name, "-f", "lavfi", "-i", f"color=c={spec}", "-frames:v", "1",
               "-threads:v", "1", "-update", "1")
