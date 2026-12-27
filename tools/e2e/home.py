"""Add a second, same-signature APK to a disposable Android test build."""

from pathlib import Path


def prepare(main: Path) -> None:
    main = main.resolve()
    project = main.parents[2]
    original = Path(__file__).resolve().parents[2]
    if main != project / "app/src/main" or project == original:
        raise ValueError("Use a fresh disposable E2E checkout.")
    settings = project / "settings.gradle.kts"
    root = main / "java/org/quiettv/launcher"
    target = project / "target"
    if target.exists() or target.is_symlink() or settings.resolve().parent != project:
        raise ValueError("Unexpected E2E checkout layout.")
    edits = {}

    def replace(name, before, after):
        path = (root / f"{name}.kt").resolve()
        if main not in path.parents:
            raise ValueError("Source outside E2E checkout")
        text = edits[path] if path in edits else path.read_text(encoding="utf-8")
        if text.count(before) != 1:
            raise ValueError(f"Update the E2E fixture for {name}")
        edits[path] = text.replace(before, after)

    # Only the test recipient should be discovered, even if a real player is installed.
    # No changes to grants, sharing, launch checks, UI callbacks or the application list.
    replace("openwith/ExternalViewer", ".setPackage(recipient)",
            '.setPackage(recipient ?: "org.quiettv.launcher.e2e.target")')
    fixtures = "org.quiettv.launcher.e2e"
    # Check what actually passed viewport clipping and reached the painter, not just cursor state.
    painted = "row.first, row.last, focused, opacity, frame.anchor != null && t < 1f)"
    replace("home/CatalogViewport", painted, painted + "\n                            if (focused && t >= 1f) "
            f"{fixtures}.HomePaint.record(frame.startedAtNanos, file.key, picture)")
    capture = "val capture by rememberUpdatedState<() -> Unit> {"
    replace("home/Options", capture, f"""DisposableEffect(list) {{
        {fixtures}.HomePaint.options = list
        onDispose {{ if ({fixtures}.HomePaint.options === list) {fixtures}.HomePaint.options = null }}
    }}
    {capture}""")
    # Inject only provider inputs. AppFeeds still observes, selects, refreshes and drops rows.
    replace("home/AppFeeds", "private val provider = ChannelProvider(context)",
            f"private val provider = {fixtures}.FeedFixture")
    replace("home/AppFeeds", "context.checkSelfPermission(LISTINGS_PERMISSION) == PackageManager.PERMISSION_GRANTED",
            "provider.enabled")
    replace("home/HomeModel", "    var playing by mutableStateOf", """
    fun fixturePlaying(value: NowPlaying?) { playing = value }
    var playing by mutableStateOf""")
    gradle = settings.read_text(encoding="utf-8")

    source = target / "src/main/java/org/quiettv/launcher/e2e/target"
    source.mkdir(parents=True)
    (target / "build.gradle.kts").write_text(BUILD, encoding="utf-8")
    (target / "src/main/AndroidManifest.xml").write_text(MANIFEST, encoding="utf-8")
    (source / "SampleActivity.kt").write_text(ACTIVITY, encoding="utf-8")
    for path, text in edits.items():
        path.write_text(text, encoding="utf-8")
    settings.write_text(gradle.rstrip() + '\ninclude(":target")\n', encoding="utf-8")


BUILD = """plugins { id("com.android.application") }

android {
    namespace = "org.quiettv.launcher.e2e.target"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }
    defaultConfig {
        applicationId = "org.quiettv.launcher.e2e.target"
        minSdk = 26
        targetSdk = 36
    }
}
"""

MANIFEST = """<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <permission android:name="org.quiettv.launcher.e2e.target.RUN" android:protectionLevel="signature" />
    <uses-permission android:name="org.quiettv.launcher.e2e.target.RUN" />
    <application android:label="Fixture viewer" android:allowBackup="false"
        android:theme="@android:style/Theme.Material.NoActionBar">
        <activity android:name=".SampleActivity" android:exported="true"
            android:permission="org.quiettv.launcher.e2e.target.RUN" android:excludeFromRecents="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LEANBACK_LAUNCHER" />
            </intent-filter>
            <intent-filter>
                <action android:name="android.intent.action.VIEW" />
                <category android:name="android.intent.category.DEFAULT" />
                <data android:scheme="content" android:mimeType="video/mp4" />
            </intent-filter>
        </activity>
    </application>
</manifest>
"""

ACTIVITY = '''package org.quiettv.launcher.e2e.target

import android.app.Activity
import android.content.Intent
import android.provider.OpenableColumns
import android.system.Os

private const val HOST = "org.quiettv.launcher.e2e"

// Test both real intent routes without any storage or network permissions.
// Report only the kind of successful operation, never a path, grant or file contents.
class SampleActivity : Activity() {
    private var started = false

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || started) return
        started = true
        Thread {
            val result = try {
                when (intent.action) {
                    Intent.ACTION_MAIN -> {
                        check(intent.hasCategory(Intent.CATEGORY_LEANBACK_LAUNCHER))
                        check(intent.data == null && intent.clipData == null)
                        "launch"
                    }
                    Intent.ACTION_VIEW -> {
                        verifyMedia()
                        "media"
                    }
                    else -> "action"
                }
            } catch (_: Exception) { "failed" }
            runOnUiThread {
                sendBroadcast(Intent("$HOST.target.RESULT").setPackage(HOST).putExtra("operation", result),
                    "$HOST.target.RUN")
                finish()
            }
        }.start()
    }

    private fun verifyMedia() {
        val uri = requireNotNull(intent.data)
        check(uri.scheme == "content" && uri.authority == "$HOST.openmedia")
        check(uri.pathSegments.size == 2 && uri.lastPathSegment == "media.mp4")
        check(uri.query == null && uri.fragment == null && intent.type == "video/mp4")
        val clip = requireNotNull(intent.clipData)
        check(clip.itemCount == 1 && clip.getItemAt(0).uri == uri)
        val grants = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PREFIX_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
        check(intent.flags and grants == Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val length = requireNotNull(contentResolver.query(uri, null, null, null, null)).use {
            check(it.count == 1 && it.moveToFirst() && it.getColumnIndex("_data") < 0)
            check(it.getString(it.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) == "tracks.mp4")
            it.getLong(it.getColumnIndexOrThrow(OpenableColumns.SIZE))
        }
        check(length > 16)
        repeat(2) {
            requireNotNull(contentResolver.openFileDescriptor(uri, "r")).use { descriptor ->
                val bytes = ByteArray(4)
                check(Os.pread(descriptor.fileDescriptor, bytes, 0, 4, length - 4) == 4)
                check(Os.pread(descriptor.fileDescriptor, bytes, 0, 4, 4) == 4)
                check(bytes.contentEquals("ftyp".toByteArray()))
            }
        }
        check(runCatching { contentResolver.openFileDescriptor(uri, "rw")?.use { true } }.getOrNull() != true)
    }
}
'''
