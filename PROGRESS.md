# Progress

Real status of version 0.1.0 as of **2026-12-07**. “Verified” means it was run and observed, not that
the code exists.

## Search and selection visibility (0.2.3, 2026-12-13)

Verified on an Android 14 x86_64 emulator: five new UI tests cover the Home search button and
shortcut, direct grid selection, list long press, select/deselect all, cancelling and confirming
deletion, deleting only search results, and continuing a batch after a failed deletion while keeping
the failed file in the library. The updated Home was also checked visually.

The JVM suite completed without failures (129 tests, including two skipped opt-in tests), and Android
lint reported no errors. Signed release APKs built for all four shipped variants, with version codes
40–43 and the same signing certificate as 0.2.2. The universal release was installed and launched on
the emulator, where the Home search controls were checked. No physical phone was tested; the UI
tests do not exercise live Brave or Tor connections.

## Web search and multiple selection (0.2.2, 2026-12-08)

Verified on an Android 14 x86_64 emulator with the minified release build: Tor starting, a Brave
search from the Home bar, opening a result, going back to the same place, selecting and deleting
library files (gone from storage too), and the Italian screens. Not verified: the web search on a
physical phone, on `armeabi-v7a`, and with TalkBack.

## Verified

The sections below describe version 0.1.0.

### On the computer

- 116 unit and integration tests, none failing or skipped, with the network and large-file tests
  enabled. Blossom and relay behaviour is tested against fake servers written for this repository.
- Android lint (`x64Debug`): no errors.
- Engine update from the real yt-dlp GitHub releases (stable and nightly), signature check included.
- Release builds for the universal, arm64-v8a, armeabi-v7a and x86_64 variants, each containing the
  native libraries for its ABIs.
- No path of the build machine is embedded in the native binaries.

### On emulators (x86_64, without Google services)

Nine instrumented tests with the real engines, on **Android 17 (API 37)** and **Android 8 (API 26)**:
engine start, HTTP download, HLS and DASH through yt-dlp, conversion to the Nostr preset, audio
extraction, upload and publication signed with a key kept by the Keystore, and real downloads from
**YouTube** and **PeerTube**.

By hand, on Android 17:

- share a link, preview, download, library, playback;
- the **minified release build**: key import, download and Blossom upload, thumbnail upload and a
  kind 1 publication with `imeta` and source attribution. A separate script checked the event ID and
  signatures with its own BIP-340 implementation;
- a download killed with `kill -9` halfway: the process came back and resumed with an HTTP range
  request; the audio and video streams were identical to the original;
- Italian, English and German screens.

The emulator's own H.264 decoder fails; the player's fallback to the software decoder was observed
working there.

## Not verified

- **Any physical device.** ARM builds compile but have never been run.
- Real public Blossom servers and relays.
- NIP-55 with an actual signer app (for example Amber).
- NIP-46 with an actual bunker.
- Proxy and Tor behaviour with a traffic capture.
- Recovery after a device reboot; long transfers with the screen off.
- Notifications actions, picture-in-picture, background audio, SAF folder export.
- The GitHub Actions workflows and the Zapstore listing.
- Accessibility with TalkBack.
- The translations, by native speakers.

## Not done

- No release published, on GitHub or on Zapstore.
- TLS fingerprint impersonation (needed by Vimeo and probably Rumble).
