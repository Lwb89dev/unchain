# Distribution

Nothing has been published to any store yet.

## GitHub Releases

1. Create a release keystore and keep it safe: losing it means users cannot update.
2. Add the repository secrets listed at the top of `.github/workflows/release.yml`.
3. Set `unchain.versionName` and `unchain.versionCode` in `gradle.properties`, update
   `CHANGELOG.md` and add `fastlane/metadata/android/en-US/changelogs/<code>.txt` for the four
   version codes (code × 10 + 0…3).
4. Push the tag `v<versionName>`. The workflow creates a **draft** release with the APKs, checksums,
   the SBOM and the source archives of the native components. Review it, then publish.

## Zapstore

After a release is published, run [`zsp`](https://github.com/zapstore/zsp) in the repository with
your own signer. The listing is in [`zapstore.yaml`](../zapstore.yaml).

## IzzyOnDroid

IzzyOnDroid takes signed APKs from GitHub releases and reads the listing from `fastlane/`. Request
inclusion in their issue tracker. Their size limit is a likely obstacle: the per-ABI APKs are around
40 MB because they carry Python, yt-dlp and FFmpeg, so ask about it in the request.

## F-Droid

A draft recipe is in [`fdroid/`](../fdroid/). The `fdroid` distribution never downloads code at run
time. Open questions before submitting:

- Chaquopy fetches a prebuilt Python runtime from Maven Central, and prebuilt wheels for
  `pycryptodomex` and `Brotli`. F-Droid may require these to be built from source.
- The build server needs a Python 3.11 interpreter.
- The recipe has not been run with `fdroidserver`.

## Renaming

Application name, ID, version and source URL are in `gradle.properties`. The icon is
`app/src/main/res/drawable/ic_launcher_foreground.xml` with the color in `values/colors.xml`.
Changing the application ID creates a different app for Android.
