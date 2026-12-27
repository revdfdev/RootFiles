# Root Files

**One file manager for local storage, Shizuku, root, archives, and remote servers.**
Manage your phone on its own, open `Android/data` and `Android/obb` through [Shizuku](https://shizuku.rikka.app/)
without root, connect over SMB, SFTP, FTP/FTPS, or WebDAV, and create encrypted `.7z` archives or
install split APKs — with no ads, no tracking, and no account.

Free software under **GPL-3.0-or-later**.

<p>
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1.png" width="24%" alt="A folder with tabs and free space">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2.png" width="24%" alt="The side menu, connected through Shizuku">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/4.png" width="24%" alt="Browsing inside a tar.gz archive">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/5.png" width="24%" alt="File details with MD5 and SHA-256">
</p>

## Download

- **[GitHub Releases](https://github.com/revdfdev/RootFiles/releases/latest)** — signed per-ABI APKs (`9–10 MB`) and universal APK (`16 MB`)
- **[Obtainium](https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22io.github.revdfdev.rootfiles%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Frevdfdev%2FRootFiles%22%2C%22author%22%3A%22revdfdev%22%2C%22name%22%3A%22Root%20Files%22%7D)** — direct updates from GitHub
- **ShizuStore** — search for **Root Files**
- **Zapstore** — search for **Root Files** (`io.github.revdfdev.rootfiles`)

Signing certificate SHA-256, to verify any APK you install:
`39:D5:33:D4:93:1A:0E:B4:34:4E:DE:B5:F9:08:82:B4:A0:9E:93:3F:E9:74:A3:60:D4:AC:AC:D8:FB:C5:09:86`

## What's new in 1.3.2

- **Self-signed TLS trust (FTPS & WebDAV HTTPS):** inspect certificate details (subject, issuer, validity, SHA-256 fingerprint) before trusting, block changed certificates, and revoke pins from **Edit server**.
- **Nautilus/Nemo-style sidebar:** compact header, single-line rows with active highlight, quick folders (`Downloads`, `Documents`, `Pictures`, `Music`, `Movies`), and **Pin to sidebar** for any folder (with confirmation before removing).

## What's new in 1.3.1

- **Smaller release APKs:** enabled R8 code and resource shrinking, stripped unused BouncyCastle PQC/message resources, and trimmed intermediate weights from bundled Fira Code and Ubuntu fonts — cutting APK sizes roughly in half (`9–10 MB` per-ABI, `16 MB` universal).

## What's new in 1.3.0

- **Multi-protocol networking:** SFTP (Password, encrypted Private key, Key + Password, 2FA/interactive prompts), FTP/FTPS (explicit and implicit TLS), WebDAV/HTTPS (Basic and Bearer token), alongside existing SMB 2/3.
- **Nautilus/Nemo-style Network sidebar:** saved servers with eject/disconnect controls and a full-screen **Connect to server** form with **Test** connection.
- **Encrypted 7z & split archives:** create AES-256 encrypted `.7z` archives (random salt & IV) and split-volume archives (`.001`/`.002`…).
- **Split APK installer:** install `.apks`, `.xapk`, and `.apkm` bundles directly via Android's `PackageInstaller`.
- **Freedesktop.org Trash:** full-screen Trash view backed by `.Trash/files/` and `.Trash/info/*.trashinfo` with restore, permanent delete, and empty actions.
- **Stronger checksums:** MD5, SHA-1, SHA-256, SHA-512, and constant-time **Verify hash** in **Details**.
- **Better background operations:** sequential FIFO queue, notification Cancel button, active job count, completion alerts, and reopenable progress.
- **Themed dialogs & per-ABI builds:** dialogs follow your active theme's surface, border, and radius tokens; release builds ship per-ABI APKs (`26–27 MB`) plus a universal APK (`32 MB`).

## How far it reaches

| Mode | What you can open |
|---|---|
| **On its own** | Internal storage, SD cards, USB drives, Trash, archives, and remote servers |
| **With Shizuku** (no root) | Also `Android/data` and `Android/obb` (with thumbnails and app names), `/data/local/tmp`, and shell scripts |
| **With root** | The whole device: ownership, SELinux labels, read-write remounts, symlinks, and root scripts |

## Features

**Files & navigation**
- Persistent tabs; detailed, simple, and icon views
- Copy, move, rename, delete, create, and share; multi-select
- Full-screen freedesktop.org **Trash** (`.Trash/files/` + `.Trash/info/*.trashinfo`) with restore, permanent delete, and empty actions
- Sequential background queue with Cancel, job count, completion notifications, and reopenable progress
- Search by name with `*` and `?` wildcards
- Sort by name, date, size, or type globally, per tab, or per folder
- Saved places, home screen shortcuts, and **Copy location**
- Live used/free space and read/write status above every folder

**Archives & APKs**
- Browse and extract `zip`, `jar`, `7z`, `tar`, `tar.gz`, `tar.bz2`, `tar.xz`, `tar.zst`, `rar`, `iso`, `cab`, `cpio`, `deb`, `rpm`, `lzh`, `arj`, `zipx`, split `7z`/`rar`/`zip` sets, and single-file `.gz`, `.bz2`, `.xz`, `.zst`, `.lz4`
- Open password-protected ZIP (AES-256), 7z, and RAR5 archives
- Create AES-256 encrypted **ZIP and 7z** archives, split-volume archives (`.001`/`.002`…), `tar`, `tar.gz`, `tar.bz2`, `tar.xz`, `tar.zst`, and `.gz`/`.bz2`/`.xz` with Store / Fast / Normal / Maximum levels
- Edit ZIP archives in place (add, rename, delete), test archive integrity, and choose ZIP filename encodings (UTF-8, CP437, GBK, Shift-JIS, Windows-1251, ISO-8859-1)
- Install `.apks`, `.xapk`, and `.apkm` split APK bundles

**Network servers**
- Unified **Network** section in the sidebar with eject/disconnect controls and a full-screen **Connect to server** screen with **Test**
- **SMB 2/3** (Windows and Samba shares) with encryption when offered and signed logins
- **SFTP** with Password, encrypted Private key (bundled BouncyCastle for OpenSSL PEM decryption), Key + Password, and 2FA/keyboard-interactive prompts, plus strict TOFU SSH host-key verification
- **FTP / FTPS** (explicit and implicit TLS) with platform CA certificate chain and hostname verification
- **WebDAV / WebDAV (HTTPS)** with Basic auth or Bearer token
- Plain FTP and HTTP WebDAV display an unencrypted warning banner

**Built-in tools**
- Text editor with search and automatic `.bak` backup on save
- SQLite viewer that reads a working copy so the original database stays untouched
- File **Details**: permissions, owner, SELinux label, MD5, SHA-1, SHA-256, SHA-512, and constant-time **Verify hash**

**Themes**
- 26 built-in themes, including the cyan *mkodekar Originals* collection
- Create your own theme from five colours
- Screens and dialogs follow your active theme's surface, border, and corner radius tokens

## Security & privacy

- **Zero telemetry:** no ads, no analytics, no account. Network access is only used for servers you configure.
- **Hardware-backed secrets:** saved passwords, SSH private keys, key passphrases, and WebDAV tokens are sealed with an AES-256-GCM key in the Android Keystore.
- **Strict transport verification:** SFTP uses trust-on-first-use host-key pinning and refuses changed keys; FTPS and WebDAV HTTPS validate CA certificate chains and hostnames against Android's trust store.
- **Safe local storage:** app data is excluded from cloud backups and device transfers; root saves swap in the new file atomically; files opened from other apps are read-only by default.
- **Archive & parser guards:** decompression size/entry limits, memory limits on compressed headers, bounded WebDAV response headers/chunks, and AES-256 encryption for ZIP and 7z passwords.

## Requirements

Android 11 or later. Root and Shizuku are optional.

## Using Shizuku

1. Install [Shizuku](https://shizuku.rikka.app/download/) and start it on the phone with wireless debugging (needs restarting after each reboot).
2. In Root Files, open **Settings → Shizuku** and allow access.

Shizuku grants shell (`adb`) rights, not root: it opens `Android/data` and `Android/obb`, not other apps' private `/data/data` or system partitions. If Shizuku itself runs as root, Root Files receives root rights through it.

## Permissions

| Permission | Why |
|---|---|
| All files access / storage | To manage your files and Trash |
| Install packages | To open `.apk`, `.apks`, `.xapk`, and `.apkm` files you tap |
| See installed apps | To show app names for owners/`Android/data` folders and offer openers |
| Network | Only for remote servers you add |
| Notifications, foreground service, wake lock | To run and report background file operations |
| Superuser, Shizuku | Only used if you grant them |

## Known limits

- Verified on device (OnePlus Nord, Android 12): SFTP (password, encrypted PEM key, OpenSSH Key + Password, OpenSSH PAM 2FA/interactive), FTP & WebDAV HTTP, FTPS/WebDAV HTTPS certificate rejection, freedesktop.org Trash, SHA-1 Verify hash, and AES-256 `.7z` creation.
- Root-only paths, split-APK installs, and CA-trusted FTPS/WebDAV HTTPS happy-path logins still need wider device testing. Reports are welcome in [Issues](https://github.com/revdfdev/RootFiles/issues).
- English only.
- Root operations modify system files directly — keep backups.

## Building

Requires JDK 17+ and the Android SDK (platform 36). Set `ANDROID_HOME` or add `sdk.dir=...` to `local.properties`.

```sh
git clone https://github.com/revdfdev/RootFiles.git
cd RootFiles
./gradlew :mobile:assembleDebug        # debug APK
./gradlew :mobile:testDebugUnitTest    # unit tests
./gradlew :mobile:assembleRelease      # unsigned per-ABI + universal release APKs
```

`python3 main.py` builds and launches on a connected device or emulator.
Release signing and store steps are in [RELEASING.md](RELEASING.md).

### Layout

| Folder | Contents |
|---|---|
| `mobile/src/main/java/com/rootfiles/app/fs` | Local, root, archive, Trash, and network file systems |
| `.../shell` | Root shell and Shizuku user service |
| `.../ops` | Background queue, copy, move, delete, archive, and extract |
| `.../ui`, `.../viewer` | Screens, dialogs, APK installer, text editor, database viewer |
| `.../theme` | Themes and theme editor |
| `fastlane/` | Store listing metadata and screenshots |
| `release/` | F-Droid recipe, ShizuStore, and IzzyOnDroid submission templates |

## Contributing

Issues and pull requests are welcome. Contribute only code you wrote or code licensed compatibly with GPL-3.0-or-later.

The application code is written by hand in Android Studio and tested on real devices; AI tools are used only to help with documentation, release notes, automation tests, and review/test checklists.

## Licence

Copyright (C) 2026 the Root Files authors.

Free software under the [GNU General Public License v3.0 or later](LICENSE). Distributed without any warranty.
Third-party notices and licenses are in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
