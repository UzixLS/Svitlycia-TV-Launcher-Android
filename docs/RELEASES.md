# Android releases

The **Android releases** workflow signs a universal APK for Android TV 8.0 and later. Both channels use the same release certificate and Android package.

| Trigger | Result |
| --- | --- |
| Daily at 02:17 UTC, or a manual run with the tag field empty | A **prerelease** for the default branch commit, never marked Latest. An existing nightly for the same commit is skipped. |
| Push a new version tag such as `v1.2.3` | A **draft** for that tag. Review it in Releases and publish it yourself. |
| Manual run with an existing version tag | Create or resume that draft. Published releases stay untouched. |

## One-time setup

1. Enable GitHub Actions. Protect the default branch and restrict who can create or move `v*` tags. Allow the built-in `GITHUB_TOKEN` to dispatch workflows and manage releases. No personal access token is needed.
2. In **Settings → Environments**, create **`release-signing`**. Under **Deployment branches and tags**, select **Selected branches and tags**. Add just the default **branch** by its exact name, for example `main`. Do not add a tag rule. Keep signing secrets in this environment only. A required reviewer will also pause nightly signing.
3. Choose a long-lived Android release keystore. Keep an encrypted backup and store the passwords separately. An existing app needs its original release identity. A new key cannot update a developer-signed installation in place. Back up the app settings before switching.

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

## Prepare a version

1. Increase `versionCode` and set `versionName` in `app/build.gradle.kts`, then merge the changes into the default branch. Use three numeric components, for example `1.2.3`. Nightlies retain the source version and include the short commit ID in the APK filename.
2. Push a new `v1.2.3` tag pointing at that commit. The **Request version draft** workflow starts **Android releases** on the default branch. The tag must be reachable from that branch and match both Gradle and the APK manifest.
3. To retry or use an older tag, go to **Actions → Android releases → Run workflow**, select the default branch and enter the existing tag. **Leaving the field empty publishes a nightly.**
4. In **Releases**, verify the files, edit the draft notes and choose **Publish release** when ready. The workflow never publishes a version draft.

Each release includes a signed APK, a project source ZIP, a dependency source ZIP with both FFmpeg revisions, and `SHA256SUMS`. Keep both archives with the APK. In the download directory run `sha256sum --check SHA256SUMS` to verify the three files.

## Checks and recovery

- A read-only Ubuntu job uses JDK 21 and the [Android build setup](BUILD.md). It runs `:app:assembleRelease :app:testDebugUnitTest :app:lintRelease`. A separate runner signs the APK. Only the final job has permission to write release assets.
- Each nightly uses `nightly-<full commit SHA>`. The workflow leaves earlier releases and their tags in place and supports immutable releases. GitHub may delay scheduled runs or disable them after 60 days of inactivity in a public repository.
- If an upload stops, rerun from the default branch with the same tag. The workflow keeps completed assets, uses their actual GitHub SHA-256 digests and leaves your draft notes intact. It can replace an empty, unfinished upload from its own draft. A foreign draft, moved tag or conflicting asset stops the workflow for review.
- When runtime dependencies change, inspect `./gradlew :app:dependencies --configuration releaseRuntimeClasspath` and update the reviewed source pins in `tools/release/sources.py`. A mismatch or unavailable source prevents publication. See [build and licensing details](BUILD.md).
- To exercise publication logic offline, run `python3 -m unittest discover -s tools/release` with Python 3.12. This creates no tags, releases or signing keys.
