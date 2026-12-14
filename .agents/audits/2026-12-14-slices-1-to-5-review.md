# Review Bug Tracker — Slices 1–5 (`52a4f93..9a684c6`)

Created: 2026-12-14  
Counts: OPEN 8 · FIXED 0 · VERIFIED 5 · ACCEPTED 0 · DEFERRED 0

| ID | Sev | Type | Component | Summary | Status |
|----|-----|------|-----------|---------|--------|
| B1 | P1 | Defect | `Transfer.kt:42-46`, `MainActivity.kt:1189-1208` | Moving an archive into itself deletes the archive file | VERIFIED |
| B2 | P1 | Defect | `ArchiveFs.kt:112` | `OutputStream.nullOutputStream()` crashes on Android 11–12 (`NoSuchMethodError`) | VERIFIED |
| B3 | P1 | Defect | `ArchiveFs.kt:512-601`, `FileActions.kt:206` | Edit-ZIP data loss on overwrite, missing password/collision checks, split `.z01` & locking | VERIFIED |
| B4 | P1 | Defect | `ArchiveFs.kt:64-122, 208, 315` | `test()` fails on locked ZIP/7z & >512 MiB TARs; `test()` and `SINGLE` lack bomb limits | VERIFIED |
| B5 | P1 | Defect | `FileActions.kt:321, 347, 353-363`, `ArchiveFs.kt:262, 277, 310, 427` | ZIP/RAR password copies leaked unzeroed on abort/cancel and in `String`s | VERIFIED |
| B6 | P2 | Defect | `Icons.kt:73-128` | Oversized (>64 MB) Shizuku thumbnails repeat 64 MB `cat` reads on every scroll | OPEN |
| B7 | P2 | Design | `MainActivity.kt:538, 640`, `FileActions.kt:315-325` | Editable ZIP creation hidden under default settings; unscrollable Create archive dialog | OPEN |
| B8 | P2 | Defect | `ArchiveFs.kt:124-178, 246-264` | Split-archive merge cache lacks path hash/atomic rename; non-local splits copy only part 1 | OPEN |
| B9 | P2 | Defect | `ArchiveKind.kt:34-59`, `ArchiveFs.kt:95, 222, 307-312, 354, 526-528` | Stream / `ZipFile` resource leaks on constructor and error paths | OPEN |
| B10 | P3 | Improvement | `FileAdapter.kt:75, 105-115` | `PackageManager.getApplicationInfo` runs synchronously on UI thread per row | OPEN |
| B11 | P3 | Defect | `MainActivity.kt:989-996` | `ShizukuAccess.State.CONNECTING` shows "stopped or isn't running" message | OPEN |
| B12 | P3 | Defect | `MainActivity.kt:583-597` | `"Filename encoding"` shown on ZIP `SEARCH` tabs without re-listing | OPEN |
| B13 | P3 | Defect | `FileSystem.kt:133, 155` | `RootFs.writeScript` `Broken pipe` on `closeStream()` can mask symlink error in stderr | OPEN |

---

## Findings

### B1 — Moving an archive into itself deletes the archive file
- **Severity:** P1 · **Type:** Defect · **Status:** OPEN
- **Evidence:** `Transfer.kt:42-46`, `Transfer.kt:201`, `MainActivity.kt:1189-1208`
- **Root cause:** `Transfer.copy` only guards self-nesting when `source.isDir`. Moving `/sdcard/foo.zip` into `arc:///sdcard/foo.zip!/` writes `foo.zip` inside itself and then `from.delete(source.path)` deletes `/sdcard/foo.zip`.
- **Fix:** Reject `Paths.isArchive(destDir) && Paths.splitArchive(destDir).first == source.path` in `Transfer.copy`.

### B2 — `OutputStream.nullOutputStream()` crashes on Android 11–12
- **Severity:** P1 · **Type:** Defect · **Status:** OPEN
- **Evidence:** `ArchiveFs.kt:112`, `mobile/build.gradle.kts:12` (`minSdk = 30`, no desugaring)
- **Root cause:** `OutputStream.nullOutputStream()` requires API 33+; on API 30–32, testing a `.rar`/`.iso`/`.cab`/`.deb`/`.rpm`/`.lzh` throws `NoSuchMethodError` (`Error`, uncaught by `catch (_: Exception)`).
- **Fix:** Replace with a simple `OutputStream` subclass whose `write` methods are no-ops.

### B3 — Edit-ZIP-in-place data loss, missing password/collision checks, and locking
- **Severity:** P1 · **Type:** Defect · **Status:** OPEN
- **Evidence:** `ArchiveFs.kt:512-601`, `FileActions.kt:206`
- **Root cause:** `write()` calls `zf.removeFile` before `zf.addStream`; `pass != null` skips `isNotEmpty()`; `isEditableZip()` doesn't reject encrypted ZIPs without a password or split `.zip`/`.z01` archives; `rename()` doesn't check target collisions or self-nesting (`newInner.startsWith("$oldInner/")`); `FileActions.rename` skips collision checks on case-only renames inside case-sensitive ZIPs; mutations lack per-archive locking and `zipError()` wrapping.
- **Fix:** Guard `isEditableZip` against split/unauthenticated encrypted ZIPs, add per-archive locking, validate collisions and self-nesting in `rename()` and `FileActions.rename`, check `pass.isNotEmpty()`, and avoid deleting before `addStream` succeeds.

### B4 — `ArchiveFs.test()` fails on locked ZIP/7z & >512 MiB TARs; missing bomb limits
- **Severity:** P1 · **Type:** Defect · **Status:** OPEN
- **Evidence:** `ArchiveFs.kt:64-122, 208, 315`
- **Root cause:** `test()` doesn't translate `ZipException` via `zipError()` or catch `PasswordRequiredException` during `seven.read()`, misclassifying locked archives as corrupt; `MAX_TAR_LIST_BYTES` caps total TAR stream reads, breaking valid >512 MiB TARs in `index()` and `test()`; `test()` on non-TAR formats and `ArchiveKind.SINGLE` `read()` have no byte limit; `SINGLE` uses `file.name` instead of `Paths.name(archive)` when cached.
- **Fix:** Translate password exceptions in `test()`, bound `SINGLE` `read()` and `test()` streams, use `Paths.name(archive)` for `SINGLE`, and separate listing skip limits from full TAR extraction/test.

### B5 — Password `CharArray` / `String` leaks on abort/cancel and in `ArchiveFs`
- **Severity:** P1 · **Type:** Defect · **Status:** OPEN
- **Evidence:** `FileActions.kt:321, 347, 353-363`, `ArchiveFs.kt:262, 277, 310, 427`
- **Root cause:** `FileActions.compress` converts `passEdit.text` to `String` and doesn't wipe `password` if `ensureWritable` aborts or `"Name already used"` is cancelled; `ArchiveFs.libarchive` creates `String(pass)` and an unzeroed UTF-8 `ByteArray`; `ArchiveFs.read()` discards a `passwordFor()` copy without zeroing.
- **Fix:** Extract `CharArray` directly from `Editable` and clear it, wipe `password` on all abort/cancel paths, and wipe `CharArray`/`ByteArray` copies in `ArchiveFs`.

### B6 — Oversized Shizuku thumbnails repeat 64 MB `cat` reads on scroll
- **Severity:** P2 · **Type:** Defect · **Status:** OPEN
- **Evidence:** `Icons.kt:73-128`
- **Root cause:** `Icons.load` doesn't check `entry.size <= MAX_THUMB_SOURCE_BYTES` before `DeviceFs.read()`, and `null` results are not cached.
- **Fix:** Skip thumbnail loading when `entry.size > MAX_THUMB_SOURCE_BYTES` (or `entry.size < 0` on shell paths) and remember failed/oversized keys in a bounded set.

### B7 — Editable ZIP creation hidden under default settings & unscrollable dialog
- **Severity:** P2 · **Type:** Design · **Status:** OPEN
- **Evidence:** `MainActivity.kt:538, 640`, `Prefs.kt:61`, `FileActions.kt:315-325`
- **Root cause:** `Prefs.newItemsInMenu` defaults to `false` and `fabAdd` is hidden for all archives; `compress()` doesn't wrap its 6-child view in a `ScrollView`.
- **Fix:** Show `fabAdd` (or New folder/file) for editable ZIPs regardless of `newItemsInMenu`, and wrap `compress()` view in `ScrollView`.

### B8 — Split-archive merge cache and non-local split bugs
- **Severity:** P2 · **Type:** Defect · **Status:** OPEN
- **Evidence:** `ArchiveFs.kt:124-178, 246-264`
- **Root cause:** `.zip.001` merge cache uses `"split-${file.name}-${file.lastModified()}.zip"` without path hash, `.part` atomic rename, or `allocatableBytes()` check; `localCopy()` only copies part 1 for non-local split archives; `cacheDir/archives/` is never pruned.
- **Fix:** Key merged `.zip` by full path hash + all parts' mtimes/sizes, write via `.part` + rename with `allocatableBytes()` check, prune `cacheDir/archives/`, and fetch sibling parts in `localCopy()`.

### B9 — Stream / `ZipFile` resource leaks on error paths
- **Severity:** P2 · **Type:** Defect · **Status:** OPEN
- **Evidence:** `ArchiveKind.kt:34-59`, `ArchiveFs.kt:95, 222, 307-312, 354, 526-528`
- **Root cause:** Unclosed `file.inputStream()` when `openTar`/`openSingle`/`ArjArchiveInputStream` throws during construction; unclosed `ZipFile` in `ArchiveFs.read()` and `ArchiveFs.write()` on early throws.
- **Fix:** Close raw streams on constructor exceptions and wrap `ZipFile` in `use` / `try-catch` cleanup.

### B10 — `PackageManager` IPC on UI thread in `FileAdapter`
- **Severity:** P3 · **Type:** Improvement · **Status:** OPEN
- **Evidence:** `FileAdapter.kt:75, 105-115`
- **Root cause:** `getApplicationInfo` + `getApplicationLabel` run synchronously on the main thread during `onBindViewHolder` on cache miss.
- **Fix:** Resolve uncached package labels asynchronously on a background thread and rebind the row.

### B11 — Misleading Shizuku message during `State.CONNECTING`
- **Severity:** P3 · **Type:** Defect · **Status:** OPEN
- **Evidence:** `MainActivity.kt:989-996`
- **Root cause:** `State.CONNECTING` falls into `else -> "Shizuku stopped or isn't running..."`.
- **Fix:** Add an explicit `State.CONNECTING` branch (`"Shizuku is connecting. Tap Retry in a moment."`).

### B12 — `"Filename encoding"` shown on ZIP `SEARCH` tabs
- **Severity:** P3 · **Type:** Defect · **Status:** OPEN
- **Evidence:** `MainActivity.kt:583-597, 943`
- **Root cause:** `tab.kind == TabKind.SEARCH` inside a ZIP shows `"Filename encoding"`, but `load(tab)` returns early for `SEARCH` tabs.
- **Fix:** Gate `"Filename encoding"` on `tab.kind != TabKind.SEARCH`.

### B13 — `RootFs.writeScript` `Broken pipe` can mask symlink error
- **Severity:** P3 · **Type:** Defect · **Status:** OPEN
- **Evidence:** `FileSystem.kt:133, 155`
- **Root cause:** On a large buffered write, `closeStream()` in `finishStreamWrite` can throw `Broken pipe` before `process.errorStream` is read.
- **Fix:** If `process.waitFor() != 0` and stderr is non-empty, prefer stderr over `Broken pipe` from `closeStream()`.
