"""Prepare an isolated compatibility test for a single local MediaStore video."""
import argparse
import io
import json
from pathlib import Path
import shutil
import subprocess
import sys
import zipfile

root = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(root))
from tools.probe.prepare import patch

cli = argparse.ArgumentParser(description=__doc__)
cli.add_argument("revision")
cli.add_argument("new_directory", type=Path)
args = cli.parse_args()
target = args.new_directory.resolve()
target.mkdir(parents=True, exist_ok=False)
with zipfile.ZipFile(io.BytesIO(subprocess.check_output(['git','archive','--format=zip',args.revision], cwd=root))) as f:
    f.extractall(target)
setup=target/'app/build.gradle.kts'
patch(setup, 'applicationId = "org.quiettv.launcher"', 'applicationId = "org.quiettv.launcher.playbackprobe"')
patch(setup, 'rootProject.file(".local/debug.keystore")','File(' + json.dumps((root / ".local/debug.keystore").as_posix()) + ')')
patch(target / 'tools/local-maven.init.gradle', 'new File(settings.rootDir, ".local/maven")','new File("' + (root / ".local/maven").as_posix() + '")')
main=target/'app/src/main'
(main/'AndroidManifest.xml').write_text("""<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <uses-permission android:name="android.permission.READ_MEDIA_VIDEO"/>
    <uses-permission android:name="android.permission.READ_MEDIA_AUDIO"/>
    <uses-permission android:name="android.permission.READ_MEDIA_IMAGES"/>
    <application android:theme="@style/QuietTheme" android:label="Svitlycia Playback Probe" android:allowBackup="false">
        <activity android:name=".player.ScanActivity" android:exported="true" android:permission="android.permission.DUMP"/>
        <activity android:name=".player.PlaybackProbeActivity" android:exported="true" android:permission="android.permission.DUMP"/>
    </application>
</manifest>""")
player=main/'java/org/quiettv/launcher/player'
playback = (player / "Playback.kt").read_text(encoding="utf-8")
factory = "QuietRenderers" if "QuietRenderers(app)" in playback else "DefaultRenderersFactory"
extended = f"{factory}(app)" in playback
for f in (root/'tools/playback').glob('*.kt'):
    if not extended and f.name == 'ControlsProbeActivity.kt':
        continue
    if f.name == 'InspectTail.kt' and not (player/'MatroskaClusters.kt').exists():
        continue
    shutil.copyfile(f,player/f.name)
patch(player / 'PhotoViewer.kt', 'private fun decode(resolver:', 'internal fun decode(resolver:')
s=player/'Playback.kt'
patch(s,'private val app = context.applicationContext','private val app = context.applicationContext\n    internal val probeRenderers = ProbeRenderers(app)')
if extended:
    line = '        <activity android:name=".player.ControlsProbeActivity" android:exported="true" android:permission="android.permission.DUMP" android:excludeFromRecents="true"/>'
    patch(main/"AndroidManifest.xml", "    </application>", line + "\n    </application>")
    screen=player/"PlayerScreen.kt"
    patch(screen, "var showSpinner by remember", "BindControlProbe(session, input, showControls)\n    var showSpinner by remember")
    patch(screen, "SoundConfirmed(it, Modifier.align", "ProbeSoundConfirmed(it, Modifier.align")
    patch(screen, "TrackMenu(session.choices,", "ProbeTrackMenu(session.choices,")
    patch(s, f"{factory}(app)", "probeRenderers")
    if factory == "QuietRenderers":
        patch(player / "ProbeAudio.kt", ": DefaultRenderersFactory(context)", ": QuietRenderers(context)")
else:
    patch(s, "ExoPlayer.Builder(app)", "ExoPlayer.Builder(app, probeRenderers)")
patch(s, "if (muted && type == C.TRACK_TYPE_AUDIO) continue", "")
patch(s, "if (muted && choice.type == C.TRACK_TYPE_AUDIO) return", "")
patch(s,'.setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, muted)','.setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)')
if not extended:
    scan = player / "ScanActivity.kt"
    patch(scan, 'row.put("externalAudio",entry.externalAudio.size).put("externalText",entry.externalText.size)', '')

fallback = player / "UnindexedMatroska.kt"
if fallback.exists():
    patch(fallback, "val position = point?.position ?: input.position",
          'val position = point?.position ?: input.position\n'
          '            android.util.Log.i("QSeek", "target=$timeUs cluster=${point?.timeUs} position=$position")')

else:
    scan = player / "ScanActivity.kt"
    text = scan.read_text(encoding='utf-8')
    begin = text.index('                            if (intent.getBooleanExtra("trackEnds"')
    end = text.index('                            if (result.optBoolean', begin)
    scan.write_text(text[:begin] + text[end:], encoding='utf-8')

if not (player / 'MovieLength.kt').exists():
    if extended:
        patch(player / 'ControlsProbeActivity.kt', '!session.inspectingLength', 'true')
    scan = player / "ScanActivity.kt"
    text = scan.read_text(encoding='utf-8')
    begin = text.index('            // Measure actual startup')
    end = text.index('            if (!ended && !s.failed && player.isCurrentMediaItemSeekable', begin)
    scan.write_text(text[:begin] + text[end:], encoding='utf-8')


if (player / "OpenDmlPlayback.kt").exists():
    patch(player / "AviExtractorsFactory.kt", "destination.seekMap(reader)",
          "if (BoundaryProbe.offset > 0) BoundaryProbe.atUs = reader.videoTimeAt(BoundaryProbe.offset)\n"
          "            destination.seekMap(reader)")
