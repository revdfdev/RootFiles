# Root Files

**A tabbed file manager that reaches every folder you allow it to.**
Use it on its own for your storage, add [Shizuku](https://shizuku.rikka.app/) to open other apps'
`Android/data` folders without root, or grant root to work on the whole system.

Free software under GPL-3.0-or-later: no ads, no tracking, no account.

<p>
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1.png" width="24%" alt="A folder with tabs and free space">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2.png" width="24%" alt="The side menu, connected through Shizuku">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/4.png" width="24%" alt="Browsing inside a tar.gz archive">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/5.png" width="24%" alt="File details with MD5 and SHA-256">
</p>

## Download

- **[GitHub Releases](https://github.com/revdfdev/RootFiles/releases/latest)**: the latest signed APK
- **[Obtainium](https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22io.github.revdfdev.rootfiles%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Frevdfdev%2FRootFiles%22%2C%22author%22%3A%22revdfdev%22%2C%22name%22%3A%22Root%20Files%22%7D)**: install and get updates straight from GitHub
- **ShizuStore**: search for Root Files
- **Zapstore**: search for Root Files (`io.github.revdfdev.rootfiles`)

Signing certificate SHA-256, to check the APK you install:
`39:D5:33:D4:93:1A:0E:B4:34:4E:DE:B5:F9:08:82:B4:A0:9E:93:3F:E9:74:A3:60:D4:AC:AC:D8:FB:C5:09:86`

## How far it reaches

| | What you can open |
|---|---|
| **On its own** | Your storage, SD cards and USB drives, and system folders to look through |
| **With Shizuku** (no root) | Also other apps' `Android/data` and `Android/obb` folders (with thumbnails and app names), `/data/local/tmp`, and scripts with shell rights |
| **With root** | The whole device: owners and SELinux labels, remounting partitions read-write, links and scripts |

## Features

**Files**
- Tabs that remember where you were; detailed, simple and icon views
- Copy, move, rename, delete, create and share; select many items at once
- Long copies and extractions keep running in the background
- Find files by name, with `*` and `?` wildcards
- Sort by name, date, size or type, for every folder, one tab or one folder
- Saved places, home screen shortcuts and "copy location"
- Used and free space, and whether the folder can be changed, above the list

**Archives**
- Open and extract zip, jar, 7z, tar, tar.gz, tar.bz2, tar.xz, tar.zst, rar, iso, cab, cpio, deb, rpm, lzh, arj, zipx, split 7z/rar/zip sets, and single-file `.gz`, `.bz2`, `.xz`, `.zst`, `.lz4`
- Password-protected zip (AES-256), 7z, and RAR5 files
- Create AES-256 zip, 7z, tar, tar.gz, tar.bz2, tar.xz, tar.zst, and single-file `.gz`/`.bz2`/`.xz` archives with Store/Fast/Normal/Maximum compression levels
- Add, rename, and delete files inside zip archives; test archives for errors; pick zip filename encodings (UTF-8, CP437, GBK, Shift-JIS, Windows-1251, ISO-8859-1)

**Built-in tools**
- Text editor with search; the previous version is kept as a `.bak` file when you save
- SQLite database viewer, which works on a copy so the original is never changed
- File details: permissions, owner, SELinux label, MD5 and SHA-256

**Network shares**
- Windows and Samba shares (SMB 2 and 3), encrypted when the server offers it
- Logins with a user name are signed, so nobody on the network can alter what you see

**Looks**
- 26 themes, among them the cyan *mkodekar Originals* collection
- Make your own theme from five colours

## Privacy and safety

- No ads, no analytics, no account. The app only goes online for network shares you add.
- Saved share passwords are sealed with an AES-256 key that never leaves the Android Keystore.
- App data stays out of cloud backups and device transfers.
- Root saves to system files swap in the whole new file at once, so a cut-off save can't leave a
  half-written file behind.
- Files other apps send are opened read-only; only your own home screen shortcuts open them for editing.
- Archives stop unpacking before they would fill your phone, and limit memory when reading compressed headers.
- ZIP passwords use AES-256 encryption.

## Requirements

Android 11 or later. Root and Shizuku are optional.

## Using Shizuku

1. Install [Shizuku](https://shizuku.rikka.app/download/) and start it on the phone with wireless
   debugging. It has to be started again after each restart.
2. In Root Files, open **Settings → Shizuku** and allow access.

Shizuku gives shell (adb) rights, not root: it can't open other apps' private data or change the
system. If your Shizuku itself runs as root, Root Files gets root rights through it.

## Permissions

| Permission | Why |
|---|---|
| All files access / storage | To manage your files |
| Install packages | To open `.apk` files you tap |
| See installed apps | To show the names of app owners and offer apps that can open a file |
| Network | Only for the network shares you add |
| Notifications, foreground service, wake lock | To finish long copies and extractions |
| Superuser, Shizuku | Only used if you grant them |

## Known limits

- Root features and network shares have had little testing on real devices. Reports are welcome in
  [Issues](https://github.com/revdfdev/RootFiles/issues).
- The app is in English only.
- Files are changed directly, and root access can damage a system. Keep backups.

## Building

You need JDK 17 or later and the Android SDK (platform 36). Tell Gradle where the SDK is with the
`ANDROID_HOME` variable or a `local.properties` file containing `sdk.dir=...`.

```sh
git clone https://github.com/revdfdev/RootFiles.git
cd RootFiles
./gradlew :mobile:assembleDebug            # the app, in mobile/build/outputs/apk/debug/
./gradlew :mobile:testDebugUnitTest        # tests
```

`python3 main.py` builds the app and opens it on a connected phone or a virtual phone.
How releases are made is described in [RELEASING.md](RELEASING.md).

### Layout

| Folder | Contents |
|---|---|
| `mobile/src/main/java/com/rootfiles/app/fs` | Local, root, archive and network file systems |
| `.../shell` | The root shell and the Shizuku user service |
| `.../ops` | Copy, move, delete, archive and extract |
| `.../ui`, `.../viewer` | Screens, text editor, database viewer |
| `.../theme` | Themes and the theme creator |
| `fastlane/` | Store listing text and pictures |

## Contributing

Issues and pull requests are welcome. Please contribute only code you wrote yourself or code whose
licence allows it to be included under GPL-3.0-or-later.

## Licence

Copyright (C) 2026 the Root Files authors.

This program is free software: you can redistribute it and/or modify it under the terms of the
[GNU General Public License](LICENSE) as published by the Free Software Foundation, either version 3
of the License, or (at your option) any later version. It is distributed without any warranty.

Libraries, fonts and icons keep their own licences: see
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
