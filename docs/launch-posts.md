# Root Files 1.3.0 Launch Posts

Ready-to-post drafts for after your accounts meet each community's karma/age rules. Keep them plain,
answer every comment directly, and don't spam the same link across multiple subreddits on the same day.

---

## Reddit (`r/fossdroid` / `r/androidapps`)

**Title:** Root Files 1.3.0 — open-source tabbed file manager with Shizuku, root, SFTP/FTPS/WebDAV/SMB, freedesktop.org Trash, and encrypted 7z

**Body:**
I just released **Root Files 1.3.0** (`GPL-3.0-or-later`, no ads, no analytics, no account).

It works on regular storage on its own, opens `Android/data` and `Android/obb` via **Shizuku** without root, and handles full root access if you grant it.

What's new in 1.3.0:
- **Network servers:** SFTP (password, encrypted PEM private key, key + password, 2FA/interactive prompts), FTP/FTPS (explicit and implicit TLS), WebDAV/HTTPS (Basic and Bearer token), alongside SMB 2/3.
- **Nautilus/Nemo-style Network sidebar** with disconnect/eject controls and a full-screen **Connect to server** form with **Test connection**.
- **Archives & APKs:** AES-256 encrypted `.7z` creation (random salt & IV), split-volume archives (`.001`/`.002`), and split APK bundle install (`.apks`, `.xapk`, `.apkm`).
- **Freedesktop.org Trash:** full-screen Trash view backed by `.Trash/files/` + `.Trash/info/*.trashinfo`.
- **Checksums:** MD5, SHA-1, SHA-256, SHA-512, and constant-time **Verify hash** in Details.
- **Security details:** all saved passwords, SSH keys, passphrases, and tokens are sealed with AES-256-GCM in Android Keystore; SFTP uses TOFU host-key pinning; FTPS and WebDAV HTTPS validate CA chains and hostnames against Android's trust store.

Downloads (per-ABI APKs 26–27 MB, universal 32 MB):
- GitHub: https://github.com/revdfdev/RootFiles/releases/tag/v1.3.0
- ShizuStore: search **Root Files**
- Obtainium / Zapstore: `io.github.revdfdev.rootfiles`

Happy to hear bug reports or feedback, especially from people using root, FTPS, or self-hosted WebDAV.

---

## Reddit (`r/Shizuku`)

**Title:** Root Files 1.3.0 — Shizuku file manager now supports SFTP/FTPS/WebDAV, Trash, encrypted 7z, and split APK installs

**Body:**
Sharing the 1.3.0 release of **Root Files** (free/open-source under `GPL-3.0-or-later`, no ads or trackers).

With Shizuku (no root needed), you can browse and manage `Android/data`, `Android/obb` (with app names and thumbnails), `/data/local/tmp`, and run shell scripts.

New in 1.3.0:
- SFTP (password, encrypted private key, key + password, 2FA/interactive), FTP/FTPS, and WebDAV/HTTPS alongside SMB 2/3
- Full-screen **Connect to server** and **Trash** screens
- AES-256 encrypted `.7z` creation, split archives, and `.apks`/`.xapk`/`.apkm` installer
- SHA-1/SHA-512 checksums + Verify hash
- Sequential background job queue with notification Cancel and reopenable progress

Release & source: https://github.com/revdfdev/RootFiles/releases/tag/v1.3.0 (also listed on ShizuStore).

---

## Lemmy (`c/fossdroid` / `c/androidapps`)

**Title:** Root Files 1.3.0 (GPL-3.0): Tabbed Android file manager with Shizuku, root, SFTP/FTPS/WebDAV/SMB, freedesktop.org Trash, and encrypted 7z

**Body:**
Released **Root Files 1.3.0** — GPL-3.0-or-later, zero ads/trackers/accounts, Android 11+.

Highlights:
- Local storage, Shizuku (`Android/data` & `Android/obb` without root), or full root
- **Network:** SFTP (password, encrypted PEM key, key + password, 2FA/PAM), FTP/FTPS (explicit & implicit TLS), WebDAV/HTTPS (Basic & Bearer token), SMB 2/3
- **Desktop-style Trash:** freedesktop.org `.Trash/files/` + `.Trash/info/*.trashinfo`
- **Archives & APKs:** AES-256 `.7z` creation (random salt & IV), split volumes, and `.apks`/`.xapk`/`.apkm` installer
- **Checksums:** MD5, SHA-1, SHA-256, SHA-512, constant-time Verify hash
- **Security:** Android Keystore AES-256-GCM credential sealing, TOFU SSH host-key pinning, strict CA/hostname validation on FTPS & WebDAV HTTPS, plain FTP/HTTP warning banners

Source & APKs (26–27 MB per-ABI, 32 MB universal):
https://github.com/revdfdev/RootFiles/releases/tag/v1.3.0

Also available on ShizuStore, Obtainium, and Zapstore (`io.github.revdfdev.rootfiles`).

---

## Hacker News (`Show HN`)

**Title:** Show HN: Root Files – GPL-3.0 Android file manager (Shizuku, SFTP, Trash, 7z)

**URL:** https://github.com/revdfdev/RootFiles

**First comment:**
Built Root Files because I wanted a straightforward, no-ads tabbed file manager on Android that works on normal storage, opens `Android/data` via Shizuku without root, and handles remote servers with desktop-like security defaults.

A few engineering choices in 1.3.0:
- Replaced Android's stripped built-in `BC` provider at lowest priority with bundled `bcprov-jdk18on` so `sshj` can decrypt OpenSSL PEM keys (`PBKDF-OpenSSL`) while Conscrypt stays default for TLS.
- Fixed Apache Commons Net's default `FTPSClient` trust manager (which only checks expiration dates, not the CA chain) by wiring in Android's platform `X509TrustManager` + endpoint checking.
- Added bounded HTTP/1.1 sockets for WebDAV verbs (`PROPFIND`, `MKCOL`, `MOVE`) that Android's `HttpURLConnection` rejects, with strict hostname verification and header/chunk bounds.
- Implemented freedesktop.org Trash (`.Trash/files/` + `.Trash/info/*.trashinfo`), Android Keystore AES-256-GCM sealing for all saved credentials/keys/tokens, and AES-256 `.7z` creation with fresh random salt & IV.

Source and release APKs (per-ABI 26–27 MB, universal 32 MB) are on GitHub under GPL-3.0-or-later. Feedback and bug reports welcome.
