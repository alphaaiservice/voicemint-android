# Releasing voicemint-android

Two artifacts are released together, always with the same version:

- `com.alphaaiservice.voicemint:voicemint-core` (pure Kotlin/JVM)
- `com.alphaaiservice.voicemint:voicemint-android` (AAR, depends on core)

Releases are cut by pushing a tag. `.github/workflows/release.yml` then checks
the version, runs CI, publishes both modules to Maven Local (checking the POM,
sources and javadoc jars), uploads them to the
[Central Portal](https://central.sonatype.com) signed with the project GPG key
(`publishAndReleaseToMavenCentral`, vanniktech maven-publish plugin), and
creates the GitHub Release.

voicemint-react-native and voicemint-flutter depend on `voicemint-android` from
Maven Central, so release this repository **before** them.

## Cut a release

1. Bump `VERSION_NAME` in `gradle.properties` (it is the version of both
   modules and of `VoiceMintSession.VERSION`). While the major version is 0, a
   breaking change bumps the minor version.
2. Add a `## X.Y.Z` section at the top of `CHANGELOG.md`. It becomes the
   GitHub Release notes, and the release fails without it.
3. Check locally, then merge to `main` through a pull request:

   ```bash
   .github/scripts/release-verify.sh X.Y.Z   # prints the release notes
   ./gradlew publishToMavenLocal             # needs the Android SDK
   ```
4. Tag the merged commit on `main` and push the tag:

   ```bash
   git switch main && git pull
   git tag -a vX.Y.Z -m "voicemint-android X.Y.Z"
   git push origin vX.Y.Z
   ```
5. Approve the `maven-central` environment deployment if it has required
   reviewers. With automatic release, the artifacts are on Maven Central
   (repo1.maven.org) within about 30 minutes; search.maven.org can lag hours.

Maven Central versions are immutable: a broken release is fixed by releasing
the next patch version.

### Dry run

Actions → **Release** → Run workflow, leave **dry_run** ticked: CI and
`publishToMavenLocal` with the artifact checks, nothing uploaded. A manual run
on a tag with **dry_run** unticked publishes.

## One-time setup

### Central Portal (central.sonatype.com)

1. Sign in with the Alpha AI Service account (account e-mail
   `developers@alphaaiservice.com`).
2. **Namespaces → Add namespace → `com.alphaaiservice`**. Verify it with the
   DNS TXT record the portal shows, added on `alphaaiservice.com`. (Keep the
   record; it costs nothing.)
3. **Account → Generate User Token**. The token's username and password are
   the `MAVEN_CENTRAL_USERNAME` / `MAVEN_CENTRAL_PASSWORD` secrets (not the
   portal login).

### GPG signing key

```bash
gpg --quick-gen-key "Alpha AI Service Pvt Ltd <developers@alphaaiservice.com>" ed25519 sign 3y
gpg --list-secret-keys --keyid-format long          # note the key id
gpg --keyserver keyserver.ubuntu.com --send-keys <KEYID>
gpg --keyserver keys.openpgp.org --send-keys <KEYID>
gpg --armor --export-secret-keys <KEYID>            # value of SIGNING_KEY
```

Central checks signatures against public keyservers, so publish the public
key before the first release. Keep a backup of the secret key and its
passphrase in the company password manager.

### GitHub (repository settings)

- **Environments → New environment → `maven-central`**. Recommended: required
  reviewers, and deployment tags limited to `v*`.
- Environment secrets:

  | secret | value |
  |---|---|
  | `MAVEN_CENTRAL_USERNAME` | Central Portal user-token username |
  | `MAVEN_CENTRAL_PASSWORD` | Central Portal user-token password |
  | `SIGNING_KEY` | ASCII-armored secret key (`gpg --armor --export-secret-keys`) |
  | `SIGNING_KEY_PASSWORD` | its passphrase |

The workflow passes them to Gradle as `ORG_GRADLE_PROJECT_mavenCentralUsername`,
`…mavenCentralPassword`, `…signingInMemoryKey` and `…signingInMemoryKeyPassword`.

## Build notes

- The plugin is `com.vanniktech.maven.publish` 0.34.0, the newest release that
  supports this build's Gradle 8.7 / AGP 8.5 / Kotlin 1.9. Moving to 0.35+
  needs Gradle 8.13 (0.36+: Gradle 9, AGP 8.13, Kotlin 2.2).
- POM fields shared by both modules (URL, MIT license, SCM, developer) are in
  the root `build.gradle.kts`; each module sets its name and description.
- Artifacts are signed whenever `signingInMemoryKey` is set, so
  `publishToMavenLocal` works without a key (unsigned) and a release always
  signs (the workflow refuses to publish without the signing secrets).
- `voicemint-core` ships an empty javadoc jar (accepted by Central);
  `voicemint-android` ships the javadoc AGP generates.
- `settings.gradle.kts` leaves `:voicemint-android` out when no Android SDK is
  configured; the release workflow fails rather than publish only the core.
