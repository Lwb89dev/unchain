# Contributing

## Ground rules

- Code comments, documentation, commit messages and changelogs are written in **English**.
- No proprietary services, trackers, telemetry, ads, or dependencies that need Google Play services.
- No code that circumvents DRM.
- Nothing may publish, upload or pay without an explicit action by the user.

## Licenses

Contributions are accepted under the [MIT License](LICENSE). Do not copy code from projects with
incompatible licenses (many Android downloaders are GPL). When adding a dependency:

1. Check its license and the licenses of what it pulls in.
2. Run `scripts/sbom.py`; it stops on a license nobody has reviewed.
3. Update [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md) and commit the new `sbom.cdx.json`.

## Before opening a pull request

```sh
./gradlew unitTests :app:lintStandardX64Debug
```

Changes to engines, background work or anything that touches the network should also be run on an
emulator or a phone: JVM tests cannot catch Android-only behaviour such as network use on the main
thread. See [README.md](README.md#test).

Say in the pull request what you actually ran, and what you did not.

## Translations

Strings are in `core/ui/src/main/res/values*/strings.xml`. English (`values/`) is the source.

- Keep placeholders such as `%1$s` unchanged and every plural form your language needs.
- Corrections by native speakers are very welcome: the current translations are machine made.
- A new language also needs an entry in `app/src/main/res/xml/locales_config.xml` and in
  `core/ui/src/main/kotlin/app/unchain/core/ui/Languages.kt`; a test checks that they match.

## Updating the bundled engine

Change the `yt-dlp` and `yt-dlp-ejs` pins in `app/build.gradle.kts` (and `ytDlpVersion` there, in the
release tag's format), then run the tests with `UNCHAIN_NETWORK_TESTS=1`.

Native versions and their checksums are at the top of `native/build.sh`.
