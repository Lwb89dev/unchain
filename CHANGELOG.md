# Changelog

All notable changes are listed here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and versions follow
[Semantic Versioning](https://semver.org/).

## [Unreleased]

## [0.2.3] - 2026-12-13

### Changed

- Home now labels web search in its own card with a visible Search button and a toolbar shortcut.
- Library files show selection controls in both grid and list views. A visible **Select** button also
  starts multiple selection; long press, select all and deselect all remain available.

### Fixed

- A failed device deletion keeps the library entry and its companion files. Bulk deletion continues
  with the remaining files and keeps failed items selected for retry.
- The bulk deletion confirmation keeps the exact list of files being confirmed.

## [0.2.2] - 2026-12-08

### Added

- Web search bar at the top of Home: type a search or an address and press search. What you type
  while Tor is still connecting opens as soon as it is ready.
- Select several files in the Library (long press, or **Select** in the menu), select all, and delete
  them in one go.
- Web search screen: Tor connection progress, a toolbar with back, reload, copy link and new search,
  and search results laid out as title, address and snippet.
- The web search is translated into all 27 languages of the app.

### Changed

- Search results open directly, without Brave's "check this link" page. The search is never sent on
  to the site you open.
- Site menus are folded away in reader mode, and going back returns to where you were reading.
- The browsing session survives rotation and switching tabs.
- The privacy and proxy notes now say that the web search uses Brave and its own Tor connection.

### Fixed

- The web search was hard to find: its only entry was a small magnifier icon on Home.
- The Tor library no longer embeds directory paths of the machine that built it.
- The licenses of the embedded Tor client are now shown in **About and licenses**.

## [0.2.0] - 2026-12-08

### Added

- Search the web from Home with Brave Search via its official onion service.
- Browse HTTP, HTTPS and `.onion` pages with the embedded Arti Tor client on all supported ABIs.
  The reader displays text and links in an offline Android WebView. Searches and pages use Tor,
  with no direct connection fallback and no browsing history saved by Unchain.

## [0.1.0] - 2026-12-07

First public release.

### Added

- Downloads with on-device yt-dlp, direct files, HLS, DASH and `blossom:` links; playlists and
  batches; presets, track selection and trimming.
- Persistent transfer queue with pause, resume, retry, priorities, limits, live navigation badge
  and recovery.
- Library with grid/list cards, duration and resolution overlays, collections, filters, formatted
  descriptions and built-in player with PiP and background audio.
- Blossom upload, mirroring, listing, verification and deletion across several servers, with 4
  verified free public Blossom servers pre-configured (`blossom.primal.net`, `blossom.band`,
  `nostr.download`, `blossom.yakihonne.com`), one-tap quick-add chips, and automatic `FAILOVER`
  upload policy by default.
- Blossom authentication fallback supporting both BUD-11 base64url and standard padded Base64
  (including servers that return HTTP `400` on unpadded base64url such as `blossom.primal.net`),
  with per-server encoding caching and plain-text error reporting.
- Nostr sign in with Amber and other NIP-55 signer apps (including explicit Android package
  queries, direct `nostrsigner:` fallback and multi-format background signing), remote signers
  (NIP-46) or an imported key; multiple accounts; publication composer with source attribution.
- 21 animated themes (System, Light, Sakura, Catppuccin Latte, Solarized Light, Dark, AMOLED,
  Nostr Purple, Synthwave '84, Sunset, Ocean, Forest, Rosé Pine, Catppuccin Mocha, Tokyo Night,
  Dracula, Nord, Gruvbox, Graphite, Terminal Green, Amber) with a live visual theme gallery.
- Redesigned adaptive app icon (with monochrome Material You variant) and dynamic theme-aware
  in-app brand mark.
- Redesigned card-based interface across Home, Transfers, Library, Blossom, Settings, Accounts
  and Composer, with grouped settings, live status subtitles and smooth transitions.
- HTTP and SOCKS5 proxy support and 27 languages.
- Verified updates of the download engine.
