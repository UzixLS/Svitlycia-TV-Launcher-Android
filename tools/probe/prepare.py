"""Build a disposable, offline Svitlycia input probe from an unmodified Git revision."""
import argparse
import io
import json
from pathlib import Path
import subprocess
import zipfile


def patch(path, before, after):
    text = path.read_text(encoding="utf-8")
    if text.count(before) != 1:
        raise ValueError(f"{path.name}: expected exactly one occurrence of {before!r}")
    path.write_text(text.replace(before, after), encoding="utf-8")


def prepare(root, target, revision):
    target.mkdir(parents=True, exist_ok=False)
    archive = subprocess.check_output(["git", "archive", "--format=zip", revision], cwd=root)
    with zipfile.ZipFile(io.BytesIO(archive)) as source:
        source.extractall(target)
    setup = target / "app/build.gradle.kts"
    patch(setup, 'applicationId = "org.quiettv.launcher"', 'applicationId = "org.quiettv.launcher.probe"')
    patch(setup, 'rootProject.file(".local/debug.keystore")',
          'File(' + json.dumps((root / ".local/debug.keystore").as_posix()) + ')')
    patch(target / "tools/local-maven.init.gradle", 'new File(settings.rootDir, ".local/maven")',
          'new File("' + (root / ".local/maven").as_posix() + '")')

    main = target / "app/src/main"
    manifest = main / "AndroidManifest.xml"
    # No HOME, launcher icon, services, media grants, notifications, or application queries.
    manifest.write_text("""<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <application android:theme="@style/QuietTheme" android:label="Svitlycia Probe" android:allowBackup="false">
        <activity android:name=".MainActivity" android:exported="true"/>
    </application>
</manifest>""", encoding="utf-8")
    app = main / "java/org/quiettv/launcher"
    home = app / "home"
    activity = app / "MainActivity.kt"
    patch(activity, "launchIntent = intent\n        WindowCompat", """launchIntent = intent
        Probe.start(this, model)
        WindowCompat""")
    patch(activity, "    override fun onResume()", """
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.keyCode == android.view.KeyEvent.KEYCODE_BUTTON_3) {
            android.util.Log.i("QTVProbe", "shortcut BUTTON_3 action=" + event.action)
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onResume()""")
    model = home / "HomeModel.kt"
    text = model.read_text(encoding="utf-8")
    text = text[:text.index("    init {")] + """
    init {
        access = Access.FULL
        volumes = Probe.volumes
    }
    fun fixtureCount(count: Int) { volumes = Probe.fixture(count) }
    fun fixtureVolumes(next: List<org.quiettv.launcher.data.Volume>) { volumes = next }
    fun pause() = Unit
    fun resume() = Unit
    fun home() = Unit

""" + text[text.index("    fun update("):]
    model.write_text(text, encoding="utf-8")
    viewport = home / "CatalogViewport.kt"
    if viewport.exists():
        patch(viewport, "val selection = navigator.current", """val selection = navigator.current
    Probe.track(navigator)""")
        patch(viewport, "val canvas = output.nativeCanvas", """val canvas = output.nativeCanvas
                Probe.startFrame()""")
        modern = "for ((index, motion) in frame.files.withIndex())" in viewport.read_text(encoding="utf-8")
        if modern:
            patch(viewport, "                            painter.paint(canvas, file, tx, ty,",
                  "                            if (!motion.leaving) Probe.cell(cell.key, ty)\n"
                  "                            painter.paint(canvas, file, tx, ty,")
            tail = "                    }\n                }\n            }\n        }\n\n        // Retain full accessible names"
            patch(viewport, tail, tail.replace("            }\n        }\n\n",
                  "                Probe.finishFrame(canvas, size.width, geometry)\n            }\n        }\n\n"))
        else:
            patch(viewport, "row.first, row.last, !motion.leaving && file.key == active, opacity)\n                }", """
                        row.first, row.last, !motion.leaving && file.key == active, opacity)
                    if (!motion.leaving) Probe.cell(file.key, y)
                }
                Probe.finishFrame(canvas, size.width, geometry)""")
        patch(home / "CatalogNavigator.kt", "    fun resize(height: Int) {", """
    fun fixturePosition(key: String, y: Int) {
        set(key)
        present(layout.top(requireNotNull(structure.nav.locate(key)).row) - y, animate = false)
    }

    fun resize(height: Int) {""")
        for name in ("Probe.kt", "CatalogStress.kt"):
            (home / name).write_bytes((root / "tools/probe" / name).read_bytes())
    else:
        patch(home / "Dashboard.kt", "is SectionRow.Files -> FileRow(row, columns, active, onPick)", """
            is SectionRow.Files -> Probe.track(row, active) { FileRow(row, columns, active, onPick) }
        """)
        (home / "Probe.kt").write_bytes((target / "tools/probe/Probe.kt").read_bytes())


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("revision")
    cli.add_argument("new_directory", type=Path)
    args = cli.parse_args()
    prepare(Path(__file__).resolve().parents[2], args.new_directory.resolve(), args.revision)
