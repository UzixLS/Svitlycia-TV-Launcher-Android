# SMB client in QuietTV 0.1.5

## Access and boundaries

The optional SMB source uses [SMBJ 0.15.0](https://github.com/hierynomus/smbj/releases/tag/v0.15.0). It connects to a manually configured host, TCP port, share and optional directory. It supports SMB 2.0.2, 2.1, 3.0, 3.0.2 and 3.1.1. Network discovery, SMB1 negotiation, DFS referrals and directory leases are disabled.

Use a read-only account on a trusted network. Authenticated connections request signing and reject an unexpected guest or anonymous session. Guest access uses the guest account without a password and requires server support. A server enforcing mandatory signing may reject guest access. Signing alone does not provide confidentiality. The client does not require encryption for every share.

At target SDK 36, [Android grants local network access through INTERNET](https://developer.android.com/privacy-and-security/local-network-permission). Revisit the permission flow before changing the target to 37 or later. These SMB libraries run on the JVM or Android runtime and contain no native binaries specific to one CPU architecture.

The client uses a separate connection for each listing or open file. It opens existing entries with read and metadata access. The listing skips hidden, system and reparse entries. Opening a directory lists that directory alone. Child folders load on demand. Audio and subtitle matching uses filenames in the same listing. Directories below it are not searched for sidecars.

The virtual URI contains an opaque share ID and an encoded path relative to the configured directory. It omits the endpoint, share, account and password. A relative path can still disclose filenames. Avoid logging URIs or connection parameters.

TCP connection attempts have a 5-second timeout. SMB requests have a 10-second timeout each. DNS resolution and multiple requests may extend the overall time. An idle player can pause without a fixed socket read deadline. A file reader keeps at most one 256 KiB read-ahead window and supports 64-bit offsets. On failure, a caller can close and reopen the same source. The transport does not switch accounts or hosts.

## Dependencies and distribution

Gradle obtains the following unmodified artifacts from Maven Central. Each link points to the exact release directory, including its source JAR.

| Artifact | Version | License |
| --- | --- | --- |
| [com.hierynomus:smbj](https://repo.maven.apache.org/maven2/com/hierynomus/smbj/0.15.0/) | 0.15.0 | Apache-2.0 |
| [com.hierynomus:asn-one](https://repo.maven.apache.org/maven2/com/hierynomus/asn-one/0.6.0/) | 0.6.0 | Apache-2.0 |
| [org.bouncycastle:bcprov-jdk18on](https://repo.maven.apache.org/maven2/org/bouncycastle/bcprov-jdk18on/1.85.2/) | 1.85.2 | [Bouncy Castle MIT terms](https://www.bouncycastle.org/about/license/) |
| [net.engio:mbassador](https://repo.maven.apache.org/maven2/net/engio/mbassador/1.3.2/) | 1.3.2 | [MIT](https://github.com/bennidi/mbassador/blob/master/LICENSE) |
| [org.slf4j:slf4j-api](https://repo.maven.apache.org/maven2/org/slf4j/slf4j-api/2.0.18/) | 2.0.18 | [MIT](https://www.slf4j.org/license.html) |

Keep the upstream [copyright and license notices](../app/src/main/assets/licenses/smb/) in the APK and source distribution. See the [Apache Software Foundation guidance for GPLv3](https://www.apache.org/licenses/GPL-compatibility.html). The source companion for SMB includes the five source JARs, POMs, Gradle module metadata, notices and a SHA256SUMS manifest. Supply it alongside the matching QuietTV source and the [decoder source](DECODER.md) when distributing the APK. Each source JAR opens as a ZIP file. Verify the extracted companion with `sha256sum -c SHA256SUMS`.

## Checksums

The artifacts were checked against Maven Central's published hashes. For MBassador, which publishes SHA-1, the bytes were also compared by SHA-256 across the repo.maven.apache.org and repo1.maven.org endpoints. The checks verify artifact integrity without independently authenticating publisher keys or establishing a reproducible build.

| File | SHA-256 |
| --- | --- |
| `smbj-0.15.0.pom` | `41635696081ae5e701736ce58a2cc9748cf3d6a82bb0f58b7ee2d9a7d2721435` |
| `smbj-0.15.0.module` | `3d66a7a5830d135d81643c6bab7240e03db318cf2cdf58d1dd560384805b159f` |
| `smbj-0.15.0.jar` | `af60f2ada54e51e3c511bbff292af516f9cfc007630aa7a53ccc1409403800fe` |
| `smbj-0.15.0-sources.jar` | `725551143172e86e3323153870f327bd9aff9282923935f5245f817a3137608b` |
| `bcprov-jdk18on-1.85.2.pom` | `774ffb514ef342d7e7543805944fec32e4da2c4292ba5d7d8560f05a65a7c2dd` |
| `bcprov-jdk18on-1.85.2.jar` | `986b0fb92ec10e0c66b43e036ce0077e6150cfaecd1db9fb92b56672e157afe5` |
| `bcprov-jdk18on-1.85.2-sources.jar` | `b37ac84b1d5435ab7b8d166c16ab9f75e09f68f8ec50479bae433939b241b03f` |
| `mbassador-1.3.2.pom` | `fb4999fb26ab41bc6918a5e8b468e764a2b6f397cedd0394883b4f86abd11c43` |
| `mbassador-1.3.2.jar` | `469e2e9c68271eadaff12483bbb1abc640ea9973af7fa0519250e04f503aca67` |
| `mbassador-1.3.2-sources.jar` | `cac49d28a65502b5b8c9fd433162e4a280f3f00d9fad52cf2aed0993e89d7840` |
| `asn-one-0.6.0.pom` | `c2e7f76d229f2a35e392922a23a53a0e3110e9e9877da7e71566d3baa33d07d2` |
| `asn-one-0.6.0.module` | `91317ae53ae49648e2e620bb90253cc33f18f9a2a96f3c541e663c5f22180c2e` |
| `asn-one-0.6.0.jar` | `e4f70fd92849b52240048b8ebace0c9a17d3bb7b9c882b3c7778cec3458495f5` |
| `asn-one-0.6.0-sources.jar` | `4a1c44c43d335d93f22d95c096e088bc4a4a11a45fd0f0df1d2e02a245708487` |
| `slf4j-api-2.0.18.pom` | `6c2c7f2c02774cc2b7b619fbd2df7873cdad29718926e44754b87f70d1eb43cb` |
| `slf4j-api-2.0.18.jar` | `44508fd1576500688c790b190acdd16fec4f8c79a3e0b900afd70503cf055f55` |
| `slf4j-api-2.0.18-sources.jar` | `192e007cf7f2be41d40574e44521fc0b7ce55e01f13dbe0fa8707c8ae3329075` |
| `slf4j-parent-2.0.18.pom` | `0b3896bedad2c9ed9697edcbea1da0c54cd238a723583a81358a83bfb782e9fa` |
| `slf4j-bom-2.0.18.pom` | `9219aab601575126c4e66e1331eb2b0c6c17a330ac4d5a07e3cd11d580a0c12d` |
