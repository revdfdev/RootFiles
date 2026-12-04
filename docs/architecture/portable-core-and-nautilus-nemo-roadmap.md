# Root Files — Android File Workspace Roadmap

**Repository baseline:** `main` at `0894c4e967a72bbad9ba37021461d4cbbec6954c` (reviewed 5 December 2026)

## Product vision

Root Files is an Android file workspace: a capable file manager with useful built-in tools for working with files, inspired by the strengths of desktop Linux applications.

Nautilus and Nemo are references for file-management workflows. gedit is a reference for the integrated text editor. These are design inspirations, not feature-parity targets and not templates to copy wholesale.

The product should make it possible to browse, organize, inspect, edit, transfer, and manage files across Android storage, removable media, root/Shizuku-accessible locations, archives, and network shares—without turning the app into a bloated desktop clone or a full IDE.

## Product pillars

### 1. Filesystem-first file management

Build on the existing foundations: tabs, saved places, multiple views, sorting, search, file operations, archives, SMB, properties, and Android-specific access. Improve reliability and workflows before accumulating features.

### 2. Built-in tools

Make common file tasks possible without constantly switching apps. The integrated text editor is a first-class tool, alongside existing archive handling and SQLite viewing. Keep each tool focused and coherent.

### 3. Advanced access without ordinary-use complexity

Root, Shizuku, permissions, scripts, network shares, and advanced operations should be discoverable when needed without making normal browsing intimidating.

### 4. Performance and reliability over language choice

Kotlin remains the primary implementation language. Rust is optional and should be introduced only for a demonstrated, measured benefit. The product is not a Rust rewrite and does not need Rust to be successful.

## Current foundations

The reviewed codebase already includes:

- A `FileSystem` abstraction with list/stat/read/write/mkdir/delete/rename/setModified operations.
- Local, root, device, archive, and SMB filesystem implementations.
- Recursive copy/move, conflict handling (merge/replace/skip/cancel), cancellation, link handling, depth protection, and temporary `.rfpart` writes.
- Background operation management with progress, cancellation, questions, errors, and job state.
- Archive browsing and extraction with path-traversal protections, plus archive creation.
- SMB 2/3 support, saved places, tabs, multiple views, sorting, wildcard name search, properties, a basic text editor, and SQLite viewing.
- Root and Shizuku workflows, including access to protected Android locations where permitted.
- Tests covering path behavior, sorting, archive traversal, and shell parsing/quoting.

This baseline is based on source review and project documentation, not exhaustive device-level verification.

## Architecture and technology principles

### Kotlin-first

Keep these responsibilities in Kotlin/Android:

- UI, navigation, themes, lifecycle, and app integration.
- Storage Access Framework, URI grants, removable storage, and Android permissions.
- Root and Shizuku services, shell sessions, foreground services, and notifications.
- Android Keystore and credential persistence.
- Concrete Android filesystem adapters and existing SMB/archive library integration.
- File operation orchestration unless profiling demonstrates a specific bottleneck.

### Rust is optional, not a roadmap milestone

Do not create a Rust layer just to have one. First profile real workloads and improve the Kotlin implementation. Consider Rust only for a bounded CPU-intensive or portable domain component where benchmarks or maintainability evidence justify it—for example, a costly hashing/indexing/parser workload.

Do not assume Rust makes ordinary file I/O faster: Android storage providers, SAF, SMB, compression libraries, disk speed, and stream handling may dominate. JNI/FFI adds build, lifecycle, callback, data-conversion, and debugging costs. Any Rust experiment must include a Kotlin baseline, representative benchmarks, parity tests, and a clear go/no-go decision. If it does not produce a meaningful benefit, do not ship it.

## Roadmap

### Phase 0 — Reliability and behavioral baseline

- [ ] Document current backend behavior and supported capabilities.
- [ ] Record transfer invariants: conflicts, cancellation, temporary writes, links, metadata, and errors.
- [ ] Add regression tests for existing behavior before refactoring.
- [ ] Profile representative workloads: large directories, many small files, large transfers, archives, SMB, and SAF providers.
- [ ] Identify actual performance bottlenecks rather than optimizing based on language assumptions.

**Exit criteria:** reliable behavioral baseline, useful regression coverage, and measured performance profile.

### Phase 1 — Strengthen filesystem foundations

- [ ] Clarify typed location/entry models where they simplify current Kotlin logic.
- [ ] Define explicit backend capabilities (atomic rename, seek, symlink, chmod, timestamps, streaming, cancellation, and other relevant operations).
- [ ] Standardize errors and operation outcomes.
- [ ] Separate operation policy from UI prompts and presentation where this improves testability.
- [ ] Add contract tests for local, root, device, archive, and SMB backends.
- [ ] Improve low-storage, disconnect, permission-loss, and partial-failure handling.

**Exit criteria:** predictable behavior across backends with clear capability limits and tested failure paths.

### Phase 2 — Integrated text editor (gedit-inspired)

The editor should be a lightweight, dependable text editor—not an IDE.

- [ ] Review and improve the existing editor rather than replacing it without reason.
- [ ] Multiple open documents/tabs with clear dirty-state indicators.
- [ ] Syntax highlighting for common formats and languages.
- [ ] Line numbers, word wrap, configurable font size, and readable themes.
- [ ] Find and replace, including current-document scope.
- [ ] Auto indentation, bracket matching, and sensible tab/space behavior.
- [ ] Encoding and line-ending awareness; avoid silently corrupting files.
- [ ] Read-only mode for files that cannot safely be written.
- [ ] Safe save behavior, backups/recovery, and unsaved-change protection.
- [ ] Handle large files deliberately: warn, limit, or use a suitable loading strategy rather than freezing the UI.
- [ ] Test editing files from local storage, SAF, root/Shizuku, archives where supported, and SMB according to backend write capabilities.

**Exit criteria:** editing is reliable across supported locations, preserves content/encoding safely, and remains responsive for its declared file-size limits.

### Phase 3 — File workspace workflow improvements

Prioritize based on user value and Android ergonomics:

- [ ] Batch rename with preview, validation, and safe recovery.
- [ ] Improve operation queue visibility and error recovery; assess pause/resume separately from existing cancellation.
- [ ] Better scoped search and filters; distinguish filename search from content search.
- [ ] Improve previews and thumbnail caching with memory limits.
- [ ] Improve bookmarks/saved-place management and destination selection.
- [ ] Evaluate dual-pane navigation for tablets and landscape layouts.
- [ ] Evaluate SFTP and WebDAV after backend contracts are dependable.
- [ ] Improve properties and permission presentation while respecting backend/platform limits.

**Exit criteria:** each feature solves a clear workflow problem, fits Android interaction patterns, and has backend-aware tests.

### Phase 4 — Built-in file tools and advanced workflows

- [ ] Improve the existing SQLite viewer and define its read/write safety model.
- [ ] Consider lightweight viewers for logs, JSON, and other useful text formats.
- [ ] Improve archive browsing, extraction, creation, and error reporting.
- [ ] Improve script handling and custom actions only with explicit permissions and clear trust boundaries.
- [ ] Keep tools integrated through consistent navigation, file opening, and save behavior.

**Exit criteria:** built-in tools feel like coherent parts of one file workspace, not unrelated mini-apps.

### Phase 5 — Reliability, polish, and measured optimization

- [ ] Expand tests for backend failures, low storage, disconnections, cancellation, and permission changes.
- [ ] Add durable recovery for interrupted operations where safe and meaningful.
- [ ] Profile browsing, transfers, editor responsiveness, memory, and thumbnails.
- [ ] Optimize Kotlin paths first; evaluate native/Rust code only for measured hotspots.
- [ ] Defer a general plugin system until there is demonstrated demand and a credible security model.

**Exit criteria:** stable behavior and measured performance across supported storage backends and built-in tools.

## Engineering guardrails

1. No big-bang rewrite. Keep the current Kotlin application working.
2. Kotlin is the default; Rust is optional and evidence-driven.
3. Do not equate language choice with performance. Benchmark representative workloads.
4. Treat backend capabilities explicitly; local filesystem semantics do not automatically apply to SMB, archives, SAF, root, or device storage.
5. Preserve safe-write behavior, archive traversal defenses, cancellation, and conflict semantics.
6. Keep Android permissions, credentials, and platform objects in the Android layer.
7. The editor is gedit-inspired and lightweight; do not turn it into a full IDE.
8. Prefer coherent, reliable workflows over feature-count competition with desktop file managers.
9. Design for Android touch, lifecycle, storage restrictions, and varying device resources.

## Reference projects

- [GNOME Files (Nautilus)](https://apps.gnome.org/en/Nautilus/)
- [GNOME Files user guide](https://help.gnome.org/gnome-help/files.html)
- [Nautilus source](https://github.com/GNOME/nautilus)
- [Nemo source](https://github.com/linuxmint/nemo)
- [gedit](https://gedit-technology.github.io/)
- [gedit source](https://github.com/GNOME/gedit)
