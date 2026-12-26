"""Create an offline, permission-free wallpaper test app in a new directory."""
import argparse
import io
import json
from pathlib import Path
import shutil
import struct
import subprocess
import sys
import zipfile
import zlib

root = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(root))
from tools.probe.prepare import patch


def large_png(path):
    """Emit a striped 7680 x 4320 RGB test pattern one row at a time."""
    def chunk(name, data):
        return struct.pack(">I", len(data)) + name + data + struct.pack(">I", zlib.crc32(name + data))

    width, height = 7680, 4320
    compressor = zlib.compressobj(1)
    left = b"\xff\xc0\x33" * (width // 4)
    center = b"\x18\x3b\x79" * (width // 2)
    right = b"\x1a\xe0\xcd" * (width // 4)
    row = b"\x00" + left + center + right
    compressed = b"".join(compressor.compress(row) for _ in range(height)) + compressor.flush()
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(b"\x89PNG\r\n\x1a\n" +
                     chunk(b"IHDR", struct.pack(">2I5B", width, height, 8, 2, 0, 0, 0)) +
                     chunk(b"IDAT", compressed) + chunk(b"IEND", b""))


def prepare(revision, target):
    target.mkdir(parents=True, exist_ok=False)
    base = "HEAD" if revision == "WORKTREE" else revision
    archive = subprocess.check_output(["git", "archive", "--format=zip", base], cwd=root)
    with zipfile.ZipFile(io.BytesIO(archive)) as source:
        source.extractall(target)
    setup = target / "app/build.gradle.kts"
    patch(setup, 'applicationId = "org.quiettv.launcher"',
          'applicationId = "org.quiettv.launcher.wallpaperprobe"')
    patch(setup, 'rootProject.file(".local/debug.keystore")',
          'File(' + json.dumps((root / ".local/debug.keystore").as_posix()) + ')')
    patch(target / "tools/local-maven.init.gradle", 'new File(settings.rootDir, ".local/maven")',
          'new File("' + (root / ".local/maven").as_posix() + '")')

    main = target / "app/src/main"
    app = main / "java/org/quiettv/launcher"
    if revision == "WORKTREE":
        for path in (app / "home/Options.kt", app / "home/PictureBrowser.kt",
                     app / "data/Wallpaper.kt", *main.glob("res/values*/background.xml")):
            shutil.copyfile(root / path.relative_to(target), path)

    (main / "AndroidManifest.xml").write_text("""<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <application android:theme="@style/QuietTheme" android:label="Svitlycia Wallpaper Probe" android:allowBackup="false">
        <activity android:name="org.quiettv.launcher.home.WallpaperProbeActivity" android:exported="true"
            android:permission="android.permission.DUMP"/>
        <provider android:name="org.quiettv.launcher.home.FixtureProvider" android:exported="false"
            android:authorities="org.quiettv.launcher.wallpaperprobe.images"/>
    </application>
</manifest>""", encoding="utf-8")
    large_png(main / "assets/large.png")
    shutil.copyfile(root / "tools/wallpaper/WallpaperProbe.kt", app / "home/WallpaperProbe.kt")

    # Replace storage discovery, the content URI builder and the allowlist only in this test copy.
    catalog = app / "data/PictureCatalog.kt"
    patch(catalog, "ContentUris.withAppendedId(MediaStore.Images.Media.getContentUri(folder.volume), id)",
          'Uri.parse("content://org.quiettv.launcher.wallpaperprobe.images/$id")')
    text = catalog.read_text(encoding="utf-8")
    catalog.write_text(text[:text.index("/** Independently indexes pictures.")] + """
internal class PictureCatalog(context: Context) {
    fun canReadImages() = true
    suspend fun folders() = listOf(
        PictureFolder("probe", "Cards", "Test", "Cards", 100),
        PictureFolder("probe", "Empty", "Test", "Empty", 0),
    )
    suspend fun pictures(folder: PictureFolder) = List(folder.count) { i ->
        val name = when (i) {
            0 -> "01 Landscape.jpg"
            1 -> "02 EXIF 90.jpg"
            2 -> "03 Large 8K.png"
            3 -> "04 Corrupt.jpg"
            4 -> "05 Slow read.jpg"
            else -> "Picture ${i + 1}.jpg"
        }
        Picture(i + 1L, name)
    }
}
""", encoding="utf-8")
    patch(app / "data/Wallpaper.kt",
          'uri.authority != MediaStore.AUTHORITY && !DocumentsContract.isDocumentUri(app, uri)',
          'uri.authority != "org.quiettv.launcher.wallpaperprobe.images"')
    patch(app / "home/PictureBrowser.kt",
          'selection.complete(request, wallpaper.preview(focused.uri(folder)))',
          """val start = android.os.SystemClock.elapsedRealtime()
        android.util.Log.i("QuietTVWallpaper", "focus id=${focused.id}")
        val image = wallpaper.preview(focused.uri(folder))
        selection.complete(request, image)
        val ms = android.os.SystemClock.elapsedRealtime() - start
        android.util.Log.i("QuietTVWallpaper", "preview id=${focused.id} size=${image?.width}x${image?.height} ms=$ms")""")


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("revision", help="Git revision or WORKTREE to overlay the current picker on HEAD")
    cli.add_argument("new_directory", type=Path)
    args = cli.parse_args()
    prepare(args.revision, args.new_directory.resolve())
