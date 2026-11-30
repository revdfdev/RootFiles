# Root Files

A simple, tabbed file manager for Android, with root and [Shizuku](https://shizuku.rikka.app/)
access, archives, network shares and 26 themes you can add to with your own.

Free software: no ads, no tracking, no account.

<p>
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/1.png" width="24%" alt="Browsing storage">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/2.png" width="24%" alt="Choosing a theme">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/4.png" width="24%" alt="Making your own theme">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/3.png" width="24%" alt="The side menu">
</p>

## Download

- **[GitHub Releases](https://github.com/revdfdev/RootFiles/releases/latest)** — download the latest signed APK directly
- **[Get it on Obtainium](https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22io.github.revdfdev.rootfiles%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Frevdfdev%2FRootFiles%22%2C%22author%22%3A%22revdfdev%22%2C%22name%22%3A%22Root%20Files%22%7D)** — one-click install and automatic updates via [Obtainium](https://github.com/ImranR98/Obtainium)

## Features

**Files**
- Tabs that remember where you were; detailed, simple and icon views
- Copy, move, delete, rename, create files and folders, send and share
- Select many items at once; long operations continue in the background
- Search by name, including `*` and `?` wildcards
- Sort by name, date, size or type, for everything, one tab or one folder
- Saved places, home screen shortcuts, "copy location"
- Properties, and permissions where the system allows changing them

**Archives**
- Create zip and tar (`.tar.gz`) files in the folder you are in
- Extract to any folder you choose
- Browse and extract zip, jar, tar, tar.gz, tar.bz2, tar.xz, 7z and rar
- Password-protected zip and 7z files are supported; password-protected rar files are not

**Built-in viewers**
- Text editor with search; the old version is kept as a `.bak` file when you save
- SQLite database viewer with sorting

**Network and drives**
- Windows/Samba shares (SMB 2 and 3)
- SD cards and USB drives

**More access**
- With root: protected folders, owners, security contexts, remounting, links, running scripts
- With Shizuku (no root needed): other apps' `Android/data` and `Android/obb` folders,
  `/data/local/tmp`, and scripts run with shell rights

**Looks**
- 26 themes, among them the cyan *mkodekar Originals* collection
- Create your own theme from five colours (Android 11 and later)

## Requirements

Android 8.0 or later. Root and Shizuku are optional.

## Using Shizuku

1. Install [Shizuku](https://shizuku.rikka.app/download/) and start it. On Android 11 and later this
   can be done on the phone with wireless debugging; older phones need a computer. It has to be
   started again after each restart.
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
