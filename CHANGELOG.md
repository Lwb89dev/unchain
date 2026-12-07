# Changelog

All notable changes are listed here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and versions follow
[Semantic Versioning](https://semver.org/).

## [Unreleased]

### Added

- Pre-configured 4 verified free public Blossom servers (`blossom.primal.net`, `blossom.band`,
  `nostr.download`, `blossom.yakihonne.com`) for new accounts and empty server lists, with
  one-tap quick-add chips on the Servers screen and automatic `FAILOVER` upload policy by default.

### Fixed

- Blossom authentication fallback: retry standard padded Base64 when a server rejects BUD-11
  unpadded base64url with HTTP `400` (fixes uploads to `blossom.primal.net`, `blossom.band`,
  `nostr.download`, `blossom.yakihonne.com` and similar BUD-02 servers), cache the server's
  preferred encoding after preflight, and surface plain-text server error bodies in failure details.

## [0.1.0] - 2026-12-07

First public release.

### Added

- Downloads with on-device yt-dlp, direct files, HLS, DASH and `blossom:` links; playlists and
  batches; presets, track selection and trimming.
- Persistent transfer queue with pause, resume, retry, priorities, limits, live navigation badge
  and recovery.
- Library with grid/list cards, duration and resolution overlays, collections, filters, formatted
  descriptions and built-in player with PiP and background audio.
- Blossom upload, mirroring, listing, verification and deletion across several servers.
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
