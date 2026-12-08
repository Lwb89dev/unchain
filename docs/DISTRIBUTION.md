# Distribution

Signed APKs are available on [GitHub Releases](https://github.com/Lwb89dev/unchain/releases).
[Zapstore](https://zapstore.dev) reads its APK from the GitHub release.

## Signing

Every release must be signed with the same key: if it is lost, installed copies can no longer be
updated. Keep a backup of the keystore and its password somewhere safe, outside the repository.
Local builds read them from `local.properties` or the environment (see the
[README](../README.md#release-signing)).

## Making a release

1. Set `unchain.versionName` and `unchain.versionCode` in `gradle.properties` and update
   `CHANGELOG.md`.
2. Provide a GitHub release with the signed APKs. Zapstore reads them from there. Either:
   - **From a tag:** add the repository secrets listed at the top of
     `.github/workflows/release.yml`, then push the tag `v<versionName>`. The workflow creates a
     **draft** release with the APKs, checksums, the SBOM and the source archives of the native
     components. Review it, then publish.
   - **By hand:** build with
     `./gradlew assembleUniversalRelease assembleArm64Release assembleArmv7Release assembleX64Release`,
     name the files `unchain-<version>-<abi>.apk` (`universal`, `arm64-v8a`, `armeabi-v7a`,
     `x86_64`), and create the release with them **and** the archives in `native/work/downloads/`,
     which the LGPL requires you to offer.
3. Run [`zsp`](https://github.com/zapstore/zsp) in the repository with your own Nostr signer. The
   listing is in [`zapstore.yaml`](../zapstore.yaml).

## Renaming

Application name, ID, version and source URL are in `gradle.properties`. The icon is
`app/src/main/res/drawable/ic_launcher_foreground.xml` with the color in `values/colors.xml`.
Changing the application ID creates a different app for Android.
