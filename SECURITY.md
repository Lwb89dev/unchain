# Security

## Reporting a vulnerability

Please do not open a public issue with the details. Use **Security → Report a vulnerability** on the
GitHub repository. If that button is not available, open an issue that only asks for a private
contact.

Include the version, the Android version, and the steps to reproduce. Never send a real private key,
signer secret or authorization token: reproduce with a throwaway identity.

## What the app protects

**Keys**
- Signer apps (NIP-55) and remote signers (NIP-46) are preferred: the app never sees the key.
- An imported `nsec` is encrypted with a key held in the Android Keystore. Screenshots are blocked
  while it can be visible.
- Android backups and device transfer are disabled for all app data.
- Keys, signer secrets and tokens are never logged.

**Authorizations**
- A Blossom authorization is limited to one action, one server and one file, expires quickly, and is
  never published to a relay.
- Authenticated requests do not follow redirects, so credentials cannot reach another host.

**Untrusted input**
- Links, metadata, relay events and server answers are treated as hostile.
- A request that started on the public internet may not end up on the local network.
- File names are sanitized. No input is ever concatenated into a shell command.
- Other apps can hand Unchain a link, but cannot choose yt-dlp or FFmpeg options.
- FFmpeg is built without network support and without playlist demuxers, so a downloaded file cannot
  make it fetch or open something else.
- TLS certificate validation is never disabled.

**Privacy**
- No analytics, crash reporting, advertising or Google services.
- The diagnostic log lives in memory, is redacted, and leaves the device only if you export it.
- Reader requests use embedded Tor and fail if its SOCKS connection is unavailable. The offline
  WebView receives filtered HTML. JavaScript and remote subresources are disabled.

## Known limits

- Plain `http://` is permitted so that servers on a local network can be used; the app warns when an
  address is not encrypted.
- Proxy support has not been audited with a packet capture. yt-dlp is given the proxy and FFmpeg has
  no network, but do not rely on Unchain alone for anonymity.
- The reader uses Tor for web traffic. Identifying information sent to a site can still identify
  the user. Clearnet HTTP traffic can be read by the exit relay.
- The app is not independently audited, and the NIP-44 and OpenPGP verification code is part of this
  repository.
- Downloading and processing media means parsing complex files with FFmpeg and yt-dlp. Keep the app
  up to date.
- Anything uploaded to Blossom is public to anyone who has its hash, and publications cannot be
  reliably deleted.
