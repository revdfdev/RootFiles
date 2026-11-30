# Releasing

## Before the first release (check these yourself)

1. **Theme colours.** Many themes come from the theme list of a company app (Modern, Paper and
   Glass among them were the company's own). Work made as an employee normally belongs to the
   employer, even if you wrote it. Get your employer's written permission, or remove those themes.
2. **Names.** Monokai, Dracula, Solarized and One Dark Pro are names of other people's colour
   schemes. Also check that nobody else's app or trademark is already called "Root Files".
3. **Application ID** `io.github.revdfdev.rootfiles` is fixed once published.

## 1. Publish the source

Run inside this folder:

```sh
git init -b main
git add .
git status            # check: no keys, no MECHANICS.md, no shots/
git commit -m "Root Files 1.0.0"
git remote add origin git@github.com:revdfdev/RootFiles.git
git push -u origin main
git tag v1.0.0
git push origin v1.0.0
```

## 2. Make the signed app

```sh
python3 release.py
```

The first run creates your signing key in `~/RootFiles-signing/`. Back it up with its password.

## 3. GitHub release

On <https://github.com/revdfdev/RootFiles/releases>, create a release from the tag `v1.0.0` and
attach `dist/root-files-1.0.0-release.apk`. Keep "release" in the file name.

## 4. ShizuStore

ShizuStore lists what is in [awesome-shizuku](https://github.com/timschneeb/awesome-shizuku) and
downloads the app from your GitHub release. After step 3, send a pull request adding this line to
its README under **File management**, in alphabetical order
([contribution guide](https://github.com/timschneeb/awesome-shizuku/blob/master/CONTRIBUTING.md),
ready-to-use checklist in `release/shizustore/submission.md`):

```
* [Root Files](https://github.com/revdfdev/RootFiles) - Tabbed file manager with root and Shizuku access, archives, network shares and custom themes `GPL-3.0-or-later`
```

The store reads the icon from the app, the description from `README.md`, the changelog from your
GitHub release notes, and the pictures from `fastlane/`. A new entry appears after the store has
checked it.

## 5. IzzyOnDroid

[IzzyOnDroid](https://apt.izzysoft.de/fdroid/) is an F-Droid-compatible repository that takes the
signed APK from your GitHub release and syncs metadata directly from `fastlane/metadata/android/`.

After step 3 (once the `v1.0.0` GitHub release with `root-files-1.0.0-release.apk` is live):

1. Open a new app inclusion issue at <https://codeberg.org/IzzyOnDroid/repo/issues>.
2. Paste the template from `release/izzyondroid/submission.md`.
3. Answer any reviewer questions. Once accepted, IzzyOnDroid tracks new GitHub release tags and
   `fastlane/metadata/android/en-US/changelogs/<versionCode>.txt` automatically.

## 6. F-Droid

F-Droid builds the app from your source and signs it with its own key, so its version can't update
a GitHub install (or the reverse).

Its [inclusion policy](https://f-droid.org/docs/Inclusion_Policy/) asks for at least **three months of
active development** before an app is accepted, unless it can show it has users or you already
maintain apps there. Then:

1. Fork <https://gitlab.com/fdroid/fdroiddata>.
2. Copy `release/fdroid/io.github.revdfdev.rootfiles.yml` into its `metadata/` folder.
3. Open a merge request and answer the reviewers.

## Later versions

1. In `mobile/build.gradle.kts`, raise `versionCode` by one and set `versionName`.
2. Add `fastlane/metadata/android/en-US/changelogs/<versionCode>.txt`.
3. Commit, tag `v<versionName>`, push, run `python3 release.py`, and make the GitHub release.
