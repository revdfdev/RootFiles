# IzzyOnDroid Inclusion Request

Submit this as a new issue at <https://codeberg.org/IzzyOnDroid/repo/issues> **after** publishing
the `v1.0.0` GitHub release with `root-files-1.0.0-release.apk` attached.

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

A simple, tabbed file manager for Android with optional root and Shizuku access, archive browsing/extraction (zip, tar, 7z, rar via libarchive), SMB 2/3 network shares, built-in text editor and SQLite viewer, and custom themes.

### Compliance Notes

- **FOSS only:** All dependencies are open source (no ads, no trackers, no proprietary SDKs or Play Services).
- **DependencyInfoBlock:** Disabled (`dependenciesInfo { includeInApk = false; includeInBundle = false }`).
- **APK:** Release-signed universal APK (`root-files-<version>-release.apk`), ~19 MB, `minSdk 26`, `targetSdk 35`, `zipalign` verified, non-debuggable.
- **Reproducible Builds:** An F-Droid recipe is included at `release/fdroid/io.github.revdfdev.rootfiles.yml` for verification.
