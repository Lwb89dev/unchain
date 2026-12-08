# Architecture

Unchain is a single-process Android app (Kotlin, Compose, coroutines) split into modules that depend
inwards: screens know interfaces, engines implement them, and only `app` knows which is which.

```
                 app  (wiring, navigation, background work, Python)
                  │
     ┌────────────┼──────────────┐
 feature/*     engine/*      protocol/signer
     │            │              │
     └──── core:model (types and interfaces) ────┐
                  │                              │
          protocol:blossom ──► protocol:nostr ──► core:common
```

| Module | Responsibility |
|---|---|
| `core:common` | Errors, URL policy, file names, hashing, redaction, in-memory log. Pure Kotlin |
| `core:model` | Domain types and the interfaces everything else implements. Pure Kotlin |
| `core:network` | OkHttp clients that apply the user's proxy |
| `core:database` | Room, DataStore and file storage (app folders, MediaStore, SAF) |
| `core:security` | Secrets encrypted with an Android Keystore key |
| `core:design-system` | Themes |
| `core:ui` | Shared composables and **every translated string** |
| `protocol:nostr` | Events, NIP-19, NIP-44, relays, NIP-46, publication builder. Pure Kotlin |
| `protocol:blossom` | Blossom HTTP client and authorizations. Pure Kotlin |
| `protocol:signer` | NIP-55 signer apps and account login |
| `engine:ytdlp` | yt-dlp options and parsing, HLS and DASH checks, signed engine updates |
| `engine:ffmpeg` | FFmpeg and FFprobe command lines and processes |
| `engine:downloader` | Direct and Blossom downloads, the transfer pipeline, uploads, publishing |
| `feature/*` | One screen area each |
| `build-logic` | Gradle convention plugins |

There is no dependency injection framework: `AppContainer` builds the object graph and exposes it to
screens as `AppServices`.

## Web search and browsing

The search bar on Home opens the reader in `app.unchain.browser`. The query is handed over in
memory, never as a navigation argument, which would be written to the saved instance state.
`BrowserViewModel` holds the session, so it survives rotation and tab switches and ends, with Tor,
when the screen is closed. Search queries go to Brave's
onion service. A bound loopback SOCKS port from Arti carries the reader's OkHttp requests, and
the client rejects local DNS. After sanitization, only text, basic HTML and generated local links
reach a network-disabled WebView. Tapping a link makes a new OkHttp request. Brave's own result links get the results page as
`Referer`; an interceptor removes it from every request to any other host. The address and page
history live in memory for the session, while Arti keeps its relay directory and guard state in the
app's private data directory.

## From a link to a file

1. `ExtractorRouter` picks a `DownloadEngine`: `blossom:` URIs, direct media files, HLS and DASH
   manifests (rejected here if they are DRM protected), otherwise yt-dlp.
2. The engine returns an `Analysis`: one item or a playlist.
3. `PipelineTransferManager` stores a task and moves it through download → processing → upload.
   Every step is persisted, so a killed process resumes where it stopped and a failed upload never
   causes a new download.
4. `ProcessingPlanner` decides the smallest amount of FFmpeg work for the chosen preset: nothing,
   a remux, or a re-encode.
5. The result is hashed (SHA-256), stored, and added to the library.
6. `UploadCoordinator` signs one authorization per server, uploads by streaming, and confirms with
   the server before reporting success.

Publishing is a separate, manual step (`PublicationManager`). Nothing in the pipeline can publish.

## Background execution

| Android | Mechanism |
|---|---|
| 14 and later | User-initiated data transfer job |
| 8 to 13 | `dataSync` foreground service |
| All | A WorkManager job as a safety net after process death or reboot |

## Native code

- **Python** runs inside the process through Chaquopy. `unchain_ytdlp.py` is the only bridge; options
  are passed as a dictionary, never as a command line.
- **FFmpeg, FFprobe and QuickJS** are executables built by `native/build.sh`, packaged as `lib*.so`
  (the only way Android lets an app run them) and started with an argument list, never through a
  shell. FFmpeg has no network support and no playlist demuxers.
- **Arti** is built by `native/arti/build.sh` from the pinned Rust dependencies and the JNI wrapper
  adapted from Outkast. The app closes the Arti runtime when the reader session ends.

## Engine updates

The app can replace the bundled yt-dlp with a newer release, when the user asks. The updater verifies
the OpenPGP signature of the release's checksum file with the yt-dlp key compiled into the app, then
the archive's SHA-256, never goes below the bundled version, and can roll back.

## Identities

Every account has its own relays, servers, pending uploads and publications, keyed by public key.
A task remembers which identity started it, and a signature from a different key is rejected.
Guest mode has no key and can only download.

## Strings and languages

Shared UI text lives in `core:ui`. `TranslationsTest` checks missing strings, placeholders and the
list of languages offered in the app.
