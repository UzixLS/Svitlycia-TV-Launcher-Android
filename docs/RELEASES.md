# Android releases

The **Android releases** workflow signs a universal APK for Android TV 8.0 and later. Nightly and versioned builds use the same Android package and release certificate.

| Trigger | Result |
| --- | --- |
| Daily at 02:17 UTC or a manual run with an empty tag field | Updates the **Nightly** prerelease when the default branch has a new commit. |
| A new version tag such as `v1.2.3` | Creates a **draft** for manual review and publication. |
| A manual run with an existing version tag | Creates or resumes its draft. Published versions stay untouched. |

## Nightly downloads

The [Nightly prerelease](https://github.com/UzixLS/Svitlycia-TV-Launcher-Android/releases/tag/nightly) has four files with permanent names.

| File | Contents |
| --- | --- |
| `Svitlycia-nightly.apk` | Signed preview build |
| `Svitlycia-nightly-source.zip` | App sources and build scripts for the exact commit |
| `Svitlycia-nightly-dependencies.zip` | Dependency sources, including both FFmpeg revisions |
| `SHA256SUMS` | SHA-256 checksums of the three downloads |

Download all four into one directory and run `sha256sum --check SHA256SUMS` there to verify the set. Keep both source archives with the APK when redistributing it.

After each successful update, `nightly` points to the exact commit used for the APK. The APK keeps the version from Gradle, so two builds can have the same version number. Use the commit ID on the release page to tell them apart. Nightly is never marked **Latest**.

## One-time setup

1. Enable GitHub Actions. Protect the default branch and restrict who can create or move `v*` tags. Allow the built-in `GITHUB_TOKEN` to dispatch workflows and manage releases.
2. Allow the workflow to update the `nightly` tag and replace its release files. Immutable releases and rules that block updates to this tag prevent rolling updates.
3. In **Settings → Environments**, create **`release-signing`**. Under **Deployment branches and tags**, select **Selected branches and tags**. Add only the default branch by its exact name (`master` here). Keep signing secrets in this environment. A required reviewer will also pause nightly signing.
4. Choose a long-lived Android release keystore. Keep an encrypted backup and store the passwords separately. An existing app needs its original release identity. A new key cannot update a developer-signed installation in place. Back up the app settings before switching.

### Windows example for a new signing identity

With JDK 21 on your path, run this once in PowerShell, outside the checkout. Skip key generation if you already have a release key. Enter the password at the prompt. The certificate subject is visible in the APK. Use a project name and leave personal details out.

```powershell
$store = Join-Path $HOME 'svitlycia-release.p12'
if (Test-Path -LiteralPath $store) { throw 'Choose a new keystore path' }
keytool -genkeypair -keystore $store -storetype PKCS12 -alias svitlycia -keyalg RSA -keysize 3072 -validity 10000 -dname 'CN=Svitlycia TV Launcher'
keytool -list -v -keystore $store -alias svitlycia
```

Record the certificate's **SHA256** fingerprint from the second command. Do not put keys or passwords in the repository, command arguments, workflow inputs or chat.

| In `release-signing` | Name | Value |
| --- | --- | --- |
| Secret | `ANDROID_KEYSTORE_BASE64` | The entire PKCS12 or JKS file encoded as one Base64 line |
| Secret | `ANDROID_KEYSTORE_PASSWORD` | Keystore password |
| Secret | `ANDROID_KEY_ALIAS` | Key alias, e.g. `svitlycia` |
| Secret | `ANDROID_KEY_PASSWORD` | Key password. For the PKCS12 example, use the same password again. |
| Variable | `ANDROID_CERT_SHA256` | Public certificate SHA-256 fingerprint, with or without colons |

With the GitHub CLI signed in, replace `OWNER/REPO` with the exact repository name. This command sets only the environment's keystore secret via standard input, without printing it or copying it to the clipboard. Set the other three secrets and the fingerprint variable in the environment settings.

```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes($store)) | gh secret set ANDROID_KEYSTORE_BASE64 --env release-signing --repo OWNER/REPO
```

Keep the encoded value below GitHub's 48 KB secret limit. Base64 provides no confidentiality. Never use an Android debug key.

## Update Nightly

1. Go to **Actions → Android releases → Run workflow**, select the default branch and leave the tag field empty. Use this option if the scheduled run is delayed.
2. Check the **publish** job and confirm that the commit on the Nightly page matches the workflow run. Runs for an already published commit are skipped. The workflow rejects stale reruns to keep older builds from replacing newer ones.

Only one Nightly run can publish at a time. The workflow checks the new files before replacing the previous set in the same prerelease. GitHub updates assets, release details and tags in separate API calls. A download can briefly be unavailable or belong to a different build during the switch. If verification fails, wait for the run to finish and download all four files again.

If the switch fails, the workflow tries to restore the previous set. After an interrupted run, start a fresh run from the default branch to recover automatically. If permissions block recovery or the files cannot be matched to a single build, inspect the run logs, tag and asset checksums before making any manual changes.

## Prepare a version

1. Increase `versionCode` and set `versionName` in `app/build.gradle.kts`, then merge the changes into the default branch. Use three numeric components, for example `1.2.3`.
2. Push a new `v1.2.3` tag pointing at that commit. The **Request version draft** workflow starts **Android releases** on the default branch. The tag must be reachable from that branch and match both Gradle and the APK manifest.
3. To run this manually, go to **Actions → Android releases → Run workflow**, select the default branch and enter the existing version tag.
4. In **Releases**, verify the files, edit the draft notes and choose **Publish release** when ready. The workflow never publishes a version draft.

For `v1.2.3`, the file prefix is `Svitlycia-1.2.3`. Use the same checksum command as for Nightly. If an upload stops, retry with the same tag. Completed files and draft notes are preserved. The workflow stops for review if it finds a conflicting file, a draft owned by someone else or a moved tag.

## Build checks

- A read-only Ubuntu job uses JDK 21 and the [Android build setup](BUILD.md). It runs `:app:assembleRelease :app:testDebugUnitTest :app:lintRelease`. A separate runner signs the APK. Only the final job has permission to write release assets.
- A second Ubuntu job runs the [Android end-to-end suite](E2E.md) on the candidate commit. The same check applies to scheduled and manual Nightlies, new version tags and manual drafts. A fresh runner validates the complete report against that commit and the required scenarios on the default branch. Missing tests, an old tag without the suite, a skipped or failed case, or a broken emulator block signing and publication. See the workflow artifact `android-e2e-<attempt>` for diagnostics.
- When runtime dependencies change, inspect `./gradlew :app:dependencies --configuration releaseRuntimeClasspath` and update the reviewed source pins in `tools/release/sources.py`. A mismatch or unavailable source prevents publication. See [build and licensing details](BUILD.md).
- To exercise publication logic offline, run `python3 -m unittest discover -s tools/release` with Python 3.12. This creates no tags, releases or signing keys.
