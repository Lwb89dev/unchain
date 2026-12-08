# Changelog

All notable changes are listed here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and versions follow
[Semantic Versioning](https://semver.org/).

## [Unreleased]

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
