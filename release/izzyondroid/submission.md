# IzzyOnDroid Inclusion Request

Submit this as a new issue at <https://codeberg.org/IzzyOnDroid/repo/issues> **after** publishing
the `v1.3.1` GitHub release with the signed APKs attached.

---

**Issue title:** `New app: Root Files (io.github.revdfdev.rootfiles)`

**Issue body:**

- **App Name:** Root Files
- **Package ID:** `io.github.revdfdev.rootfiles`
- **License:** GPL-3.0-or-later (`LICENSE` + `THIRD_PARTY_NOTICES.md` + `licenses/`)
- **Source Code:** <https://github.com/revdfdev/RootFiles>
- **Releases (APK):** <https://github.com/revdfdev/RootFiles/releases>
- **Issue Tracker:** <https://github.com/revdfdev/RootFiles/issues>
- **Category:** System
- **Fastlane Metadata:** `fastlane/metadata/android/en-US/` (title, short & full descriptions, per-version changelogs, icon, feature graphic, phone screenshots)

### Description

A tabbed file manager for Android with optional root and Shizuku access, SMB 2/3, SFTP (password, private key, key+password, 2FA/interactive), FTP/FTPS, WebDAV/HTTPS, freedesktop.org Trash, archive browsing/creation (including AES-256 7z and split volumes), split APK installer, text editor, SQLite viewer, checksum verification, and custom themes.

### Compliance Notes

- **FOSS only:** All dependencies are open source (no ads, no trackers, no proprietary SDKs or Play Services).
- **DependencyInfoBlock:** Disabled (`dependenciesInfo { includeInApk = false; includeInBundle = false }`).
- **APK:** Release-signed per-ABI APKs (`root-files-<version>-arm64-v8a-release.apk`, `armeabi-v7a`, `x86`, `x86_64`, **9–10 MB** each — well under the 30 MB cap) plus universal APK (`root-files-<version>-release.apk`, ~16 MB). `minSdk 30`, `targetSdk 35`, non-debuggable.
- **Reproducible Builds:** An F-Droid recipe is included at `release/fdroid/io.github.revdfdev.rootfiles.yml` for verification.
