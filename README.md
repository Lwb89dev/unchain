# Unchain

**Download videos on your Android phone and keep them where you decide: on the device, on your own
[Blossom](https://github.com/hzrd149/blossom) servers, and, only if you ask, on
[Nostr](https://github.com/nostr-protocol/nostr).**

Everything runs on the phone. There is no backend, no account to create, no telemetry, no ads, no
Google services. Downloading works without any login.

> **Status: early (0.2.3).** The main paths work on an Android emulator.
> [PROGRESS.md](PROGRESS.md) says exactly what has and has not been verified.

<p>
  <img src="docs/images/screenshot-1.png" width="24%" alt="Preview of a link">
  <img src="docs/images/screenshot-2.png" width="24%" alt="Library">
  <img src="docs/images/screenshot-3.png" width="24%" alt="A library item">
  <img src="docs/images/screenshot-4.png" width="24%" alt="Settings">
</p>

<sub>The video in the screenshots is “What is PeerTube?” by Framasoft, CC BY-SA 4.0.</sub>

## Features

**Download**
- On-device [yt-dlp](https://github.com/yt-dlp/yt-dlp), plus direct files, HLS, DASH and `blossom:` links
- Paste, share from another app, open a link, or import a text file with many links; playlists
- Preview with only the facts the source reports (sizes are never guessed)
- Presets (original, Nostr compatible, maximum compatibility, data saver, small file, audio only),
  format, audio and subtitle selection, trimming
- A persistent queue: pause, resume, retry, priorities, bandwidth limit, Wi-Fi or charging only,
  recovery after the app is killed

**Blossom**
- Upload, mirror, list, verify and delete your blobs; several servers with a choice of upload policy
- Files are streamed, hashed on the device, and checked on the server before anything local is removed
- Authorizations are short-lived, limited to one server, one file and one action, and never published

**Nostr**
- Sign in with a signer app (NIP-55), a remote signer (NIP-46) or, discouraged, an imported key held
  with the Android Keystore; several accounts that never share anything
- A composer for notes (kind 1 with NIP-92), video events (NIP-71) and file metadata (NIP-94) that
  credits the original source
- **Nothing is ever published without you pressing Publish and confirming**

**Web search:** use the **Web search** card at the top of Home and press **Search**, or open it from
the toolbar. Enter words for Brave Search or a web address, including `.onion` sites.
The built-in Tor client runs during the browsing session. The
reader displays page text and links without JavaScript or remote media.

**Also:** library with search, filters and multiple selection, built-in player with background audio and
picture-in-picture, HTTP and SOCKS5 proxy (works with Orbot), 21 themes with a visual theme
gallery, 27 languages.

To delete several library files, tap their selection circles or press **Select**, then select the
files and tap the trash icon. Long press also starts selection; **Select all** applies to the current
search and filters. Deletion asks for confirmation and removes files from the device.

## What Unchain does not do

- It does not break DRM.
- It does not publish, pay, or upload anything on its own.
- It does not watch your clipboard.

You are responsible for having the right to download and share what you save.

## Supported sites

Whatever yt-dlp supports, with no list of allowed domains. Sites change constantly, so treat this as
a snapshot (December 2026, yt-dlp 2026.12.06, tested from one residential connection):

| Result | Sites |
|---|---|
| Downloaded on the Android emulator | YouTube, PeerTube |
| Link analysis worked (tested on a computer with the app's Python bridge) | Internet Archive, Twitch (VOD), Instagram (reel), Facebook (public video), X, Dailymotion, Odysee, BitChute, Bluesky, Mastodon, generic HLS |
| Failed | Vimeo and Rumble (they require a browser TLS fingerprint that is not available here), Reddit (asks for login), TikTok (the test address was blocked), some Facebook videos (login) |

## Install

Download the latest signed APK from [GitHub Releases](https://github.com/Lwb89dev/unchain/releases)
(pick `arm64-v8a` for most modern phones, or `universal`), or install through
[Zapstore](https://zapstore.dev). You can also build from source.

## Build

You need Linux with:

| Tool | Version |
|---|---|
| JDK | 21 |
| Android SDK | platform `37.1`, build tools |
| Android NDK | `28.2.13676358` |
| Rust | `1.95.0` via rustup and `cargo-ndk` `4.1.2` |
| Python | 3.11 (used at build time by [Chaquopy](https://chaquo.com/chaquopy/)) |
| Others | `make`, `pkg-config`, `curl`, `tar`, a host C compiler |

```sh
export ANDROID_HOME=$HOME/Android/Sdk

# 1. FFmpeg, FFprobe and QuickJS from source (once; checks the SHA-256 of every download)
native/build.sh
cargo install cargo-ndk --version 4.1.2 --locked
native/arti/build.sh

# 2. The app
./gradlew :app:assembleArm64Debug
```

If `python3.11` is not on your `PATH`, set `UNCHAIN_BUILD_PYTHON=/path/to/python3.11`, or add
`unchain.buildPython=...` to `local.properties`.

### Variants

There is one variant per ABI set, for example `arm64Release`.

| ABI | Contents | Version code |
|---|---|---|
| `universal` | arm64-v8a, armeabi-v7a, x86_64 | base × 10 |
| `armv7` | armeabi-v7a | base × 10 + 1 |
| `arm64` | arm64-v8a | base × 10 + 2 |
| `x64` | x86_64 | base × 10 + 3 |

### Release signing

Release APKs are unsigned unless you provide a key, through the environment or `local.properties`
(never commit either):

| Environment variable | `local.properties` |
|---|---|
| `UNCHAIN_KEYSTORE` | `unchain.keystore` |
| `UNCHAIN_KEYSTORE_PASSWORD` | `unchain.keystorePassword` |
| `UNCHAIN_KEY_ALIAS` | `unchain.keyAlias` |
| `UNCHAIN_KEY_PASSWORD` | `unchain.keyPassword` |

`UNCHAIN_DEBUG_SIGN=1` signs a release build with the debug key, only to try the minified app locally.

Name, application ID and version live in [`gradle.properties`](gradle.properties).

## Test

```sh
./gradlew unitTests                              # unit and integration tests, no device needed
./gradlew :app:testX64DebugUnitTest                # web reader and Tor routing tests
./gradlew :app:lintX64Debug
./gradlew :app:connectedX64DebugAndroidTest   # on an emulator or a phone you can use for tests
```

`UNCHAIN_NETWORK_TESTS=1` and `UNCHAIN_LARGE_TESTS=1` enable the tests that need the internet or
write large files. On a device, pass
`-Pandroid.testInstrumentationRunnerArguments.network=true` for the internet tests.

## Privacy and security

See [SECURITY.md](SECURITY.md). In short: no analytics, HTTPS by default, logs stay in memory and are
redacted, keys never leave the device or enter backups.

The web reader fetches searches and pages through its embedded Tor client. The page renderer is
offline and this session keeps no history on disk. Tor hides the source IP from destinations, but
sites can still recognize you by what you share. Plain HTTP leaves clearnet content visible to the
exit relay. Downloads, Blossom and Nostr use their own proxy settings. FFmpeg has no network support.

## Known limitations

- Vimeo and probably Rumble need TLS fingerprint impersonation, which is not available
- A playlist link opens the playlist; a video link inside a playlist downloads that video only
- Trimming downloads the whole file first, then cuts it
- The bandwidth limit applies to each transfer, not to their sum
- Before Android 10, exported files go to the app's own folder unless you pick one
- The *small file* preset aims for a size but cannot promise it
- Only system certificate authorities are trusted; plain HTTP is allowed for local servers
- Translations were produced by a machine and need review by native speakers

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md) and [ARCHITECTURE.md](ARCHITECTURE.md).

## License

Unchain's code is under the [MIT License](LICENSE). The APK includes components under other licenses,
among them FFmpeg and LAME under the LGPL: see [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md).
