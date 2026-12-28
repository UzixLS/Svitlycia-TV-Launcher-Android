"""Create an isolated instrumentation application without modifying production sources."""

import argparse
from pathlib import Path
import shutil
import subprocess

import fixtures
from gate import REQUIRED
import home
import media

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
SCENE = "org.quiettv.launcher.e2e.Scene"


def patch(path, before, after):
    text = path.read_text(encoding="utf-8")
    if text.count(before) != 1:
        raise ValueError(f"{path.name}: expected one occurrence of {before!r}")
    path.write_text(text.replace(before, after), encoding="utf-8")


def observe(main):
    root = main / "java/org/quiettv/launcher"
    ui = root / "home"
    patch(root / "MainActivity.kt", "launchIntent = intent\n        WindowCompat",
          f"launchIntent = intent\n        {SCENE}.activity = this\n        {SCENE}.model = model\n        WindowCompat")
    patch(ui / "QuietHome.kt", "LaunchedEffect(navigator) { navigator.refresh() }",
          f"SideEffect {{ if ({SCENE}.current === owner) {{ {SCENE}.nav = navigator; {SCENE}.menu = menu?.name }} }}\n"
          "        LaunchedEffect(navigator) { navigator.refresh() }")
    patch(ui / "QuietHome.kt", "DisposableEffect(browsing) {",
          f"SideEffect {{ if ({SCENE}.current === owner) {SCENE}.observeHome(browsing) }}\n"
          "        DisposableEffect(browsing) {")
    patch(ui / "QuietHome.kt", "hold.begin(event, { onConfirm(pressed, false) }",
          f"{SCENE}.catalogPresses++\n                        hold.begin(event, {{ onConfirm(pressed, false) }}")
    patch(ui / "QuietHome.kt", "if (!it.hasFocus) navigator.stopRepeating()",
          f"if ({SCENE}.current === owner) {SCENE}.catalogFocus = it.hasFocus; if (!it.hasFocus) navigator.stopRepeating()")
    patch(ui / "Options.kt", "import androidx.compose.ui.focus.focusRequester",
          "import androidx.compose.ui.focus.focusRequester\nimport androidx.compose.ui.focus.onFocusChanged")
    patch(ui / "Options.kt", "val page = (viewport / pixels).coerceAtLeast(1)", f"""
    val page = (viewport / pixels).coerceAtLeast(1)
    val screen = androidx.activity.compose.LocalActivity.current
    val marker = remember(screen) {{ Any() }}
    SideEffect {{
        if (screen != null && {SCENE}.current === screen) {SCENE}.apply {{
            this.page = marker
            panel = title
            choices = options
            this.index = index
            this.help = help
        }}
    }}
    DisposableEffect(marker) {{
        onDispose {{ {SCENE}.disposePage(marker) }}
    }}
""")
    patch(ui / "Options.kt", ".focusRequester(requester).onPreviewKeyEvent", f""".focusRequester(requester)
                .onFocusChanged {{
                    if ({SCENE}.current === screen) {SCENE}.optionFocusChanged(marker, it.hasFocus)
                }}.onPreviewKeyEvent""")
    confirm = "if (confirmDown != null && (item.app != null || item.holdable)) confirmDown(key, item)"
    patch(ui / "Options.kt", confirm, f"""if (key.keyCode == KeyEvent.KEYCODE_DPAD_CENTER) {{
                    {SCENE}.onOptionDown?.invoke(marker, item.id)
                }}
                {confirm}""")
    ref = "val ref = sources.firstOrNull { it.id == selected }"
    patch(ui / "IptvPanel.kt", ref, ref + "\n    SideEffect { org.quiettv.launcher.e2e.Stations.detail = "
          "ref?.takeIf { page == IptvPage.DETAIL } }")
    # Use the actual Android text fields and listeners without showing a user's keyboard.
    for name, dialog, fields in [
        ("NetworkFoldersPanel", "dialog", "listOf(input)"),
        ("IptvPanel", "panel", "listOf(input)"),
        ("BackupPanel", "dialog", "listOfNotNull(password, repeat)"),
    ]:
        path = ui / f"{name}.kt"
        text = path.read_text(encoding="utf-8")
        marker = f"        {dialog}.show()"
        patch(path, marker, f"""        {SCENE}.dialog = {dialog}
        {SCENE}.fields = {fields}
        {SCENE}.fields.forEach {{ it.showSoftInputOnFocus = false }}
        {dialog}.show()""")
        field = "password" if name == "BackupPanel" else "input"
        start = text.index(f"        {field}.post {{")
        end = text.index("        }\n", text.index(".showSoftInput(", start)) + len("        }\n")
        end = text.index("        }\n", end) + len("        }\n")
        patch(path, text[start:end], "")

def isolate(main):
    root = main / "java/org/quiettv/launcher"
    model = root / "home/HomeModel.kt"
    patch(model, "listOf(UsbSource(app), network, iptv)", "listOf(fixtures, network, iptv)")
    patch(model, "    private val sources: List<CatalogSource>", """
    private val usb = MutableStateFlow(emptyList<Volume>())
    private val fixtures = object : CatalogSource {
        override fun volumes(showOther: Boolean) = usb.asStateFlow()
    }
    fun fixtureVolumes(next: List<Volume>) { usb.value = next }
    fun fixtureApps(next: List<TvApp>) { apps = next }
    private val sources: List<CatalogSource>""")
    patch(model, """        viewModelScope.launch {
            DeviceApps(app).observe().flowOn(Dispatchers.IO).collect { apps = it }
        }""", """        access = Access.FULL
        update(prefs.copy(language = "en"))""")
    patch(model, "access = mediaAccess(app)", "access = Access.FULL")
    # Keep the actual request policy, HLS parser, storage and Media3 source. Redirect
    # only sockets for our specific simulated LAN origin to the in-process server.
    patch(root / "iptv/IptvPlain.kt", "val socket = Socket(Proxy.NO_PROXY)",
          """check(uri.host == "192.168.9.9" && port == org.quiettv.launcher.e2e.Stations.port)
        val socket = Socket(Proxy.NO_PROXY)""")
    patch(root / "iptv/IptvPlain.kt", "InetSocketAddress(ip, port)",
          "InetSocketAddress(java.net.InetAddress.getByName(\"127.0.0.1\"), port)")
    patch(root / "iptv/IptvPlain.kt", "socket.inetAddress != ip", "!socket.inetAddress.isLoopbackAddress")
    # A local socket works even with no default network. Never start a background job.
    patch(root / "iptv/IptvService.kt", "connectivity?.activeNetwork != null", "true")
    patch(root / "iptv/PlaylistJobs.kt", "{ delay -> plan(app, delay) }", "{ _ -> }")
    # SAF replacement provides a real private content URI and regular file descriptor.
    path = root / "backup/BackupDocuments.kt"
    text = path.read_text(encoding="utf-8")
    patch(path, text[text.index("    fun picker("):text.index("    suspend fun read(")], """
    fun picker(export: Boolean): Intent = Intent(app, org.quiettv.launcher.e2e.ArchivePicker::class.java)
        .putExtra("export", export)

""")
    patch(root / "smb/SmbSource.kt", "        SmbTransport.visit(location, path) { row ->",
          """        if (org.quiettv.launcher.e2e.Share.list(location, path, catalog)) {
            return@runInterruptible catalog.entries()
        }
        SmbTransport.visit(location, path) { row ->""")
    patch(root / "smb/SmbTransport.kt", 'directory(location, "") { it.iterator().hasNext() }',
          'if (!org.quiettv.launcher.e2e.Share.check(location)) directory(location, "") { it.iterator().hasNext() }')


def prepare(project, source=ROOT):
    if any(project == root or root in project.parents for root in (ROOT, source)):
        raise ValueError("Choose a fresh workspace outside the repository")
    # For version tags, take the test code and pass criteria from the trusted branch.
    # An older candidate without the complete suite is not eligible for signing.
    suite = source / "tools/e2e"
    for path in HERE.iterdir():
        if path.suffix in (".kt", ".py", ".xml") and not path.name.startswith("test_"):
            if not (suite / path.name).is_file() or not (suite / path.name).stat().st_size:
                raise ValueError(f"Missing E2E input: {path.name}")
    declared = "\n".join(p.read_text(encoding="utf-8") for p in suite.glob("*Cases.kt"))
    for name in REQUIRED:
        if declared.count(f'"{name}" to ') != 1:
            raise ValueError(f"Missing or duplicated E2E case: {name}")
    revision = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=source, text=True).strip()
    project.mkdir(parents=True, exist_ok=False)
    # Copy tracked application and build inputs only. Never copy .git, keys or developer data.
    names = subprocess.check_output(
        ["git", "ls-files", "-z", "--", "app/src/main", "app/build.gradle.kts",
         "settings.gradle.kts", "build.gradle.kts", "gradle.properties", "gradle", "gradlew", "gradlew.bat"],
        cwd=source,
    ).decode("utf-8").split("\0")
    for name in filter(None, names):
        item = source / name
        if not item.resolve().is_relative_to(source) or item.is_symlink():
            raise ValueError("Unexpected project symlink")
        dest = project / name
        dest.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(item, dest)
    setup = project / "app/build.gradle.kts"
    patch(setup, 'applicationId = "org.quiettv.launcher"', 'applicationId = "org.quiettv.launcher.e2e"')
    main = project / "app/src/main"
    shutil.copyfile(HERE / "AndroidManifest.xml", main / "AndroidManifest.xml")
    observe(main)
    isolate(main)
    media.prepare(main)
    home.prepare(main)
    cases = main / "java/org/quiettv/launcher/e2e"
    cases.mkdir(parents=True, exist_ok=True)
    for path in HERE.glob("*.kt"):
        shutil.copyfile(path, cases / path.name)
    fixtures.generate(main / "assets")
    (project / "revision").write_text(revision, encoding="ascii")


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("project", type=Path)
    cli.add_argument("--source", type=Path, default=ROOT)
    args = cli.parse_args()
    prepare(args.project.resolve(), args.source.resolve())
