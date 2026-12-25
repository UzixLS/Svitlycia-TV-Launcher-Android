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
    <application android:theme="@style/QuietTheme" android:label="QuietTV Playback Probe" android:allowBackup="false">
        <activity android:name=".player.PlaybackProbeActivity" android:exported="true" android:permission="android.permission.DUMP"/>
    </application>
</manifest>""")
player=main/'java/org/quiettv/launcher/player'
for f in (root/'tools/playback').glob('*.kt'):
    shutil.copyfile(f,player/f.name)
s=player/'Playback.kt'
patch(s,'private val app = context.applicationContext','private val app = context.applicationContext\n    internal val probeRenderers = ProbeRenderers(app)')
patch(s,'ExoPlayer.Builder(app)','ExoPlayer.Builder(app, probeRenderers)')
patch(s,'.setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, muted)','.setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)')
