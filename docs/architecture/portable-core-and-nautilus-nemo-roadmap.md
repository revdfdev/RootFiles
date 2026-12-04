# Portable Core and Nautilus/Nemo-Inspired Roadmap

**Repository baseline:** `main` at `0894c4e967a72bbad9ba37021461d4cbbec6954c` (reviewed 5 December 2026)

## Product direction

Bring the useful, mature workflows of GNOME Files (Nautilus) and Linux Mint's Nemo to Android, adapting them to touch interaction, Android storage permissions, removable media, root/Shizuku access, and network filesystems.

This is an incremental evolution of Root Files, not a rewrite. Preserve the working Kotlin application and introduce Rust only where a portable, backend-independent core provides measurable value.

## Current foundations

The reviewed codebase already has substantial filesystem functionality:

- A `FileSystem` abstraction with list/stat/read/write/mkdir/delete/rename/setModified operations.
- Local, root, device, archive, and SMB filesystem implementations.
- Recursive copy/move, conflict handling (merge/replace/skip/cancel), cancellation, link handling, depth protection, and temporary `.rfpart` writes.
- Background operation management with progress, cancellation, questions, errors, and job state.
- Archive browsing and extraction with path-traversal protections, plus archive creation.
- SMB 2/3 support, saved places, tabs, multiple views, sorting, wildcard name search, properties, text editing, and SQLite viewing.
- Root and Shizuku workflows, including access to protected Android locations where permitted.
- Tests covering path behavior, sorting, archive traversal, and shell parsing/quoting.

This is a baseline from source review and project documentation, not a claim that every workflow has been exhaustively tested on devices.

## Architecture direction: Kotlin first, Rust selectively

### Keep in Kotlin / Android

- UI, navigation, themes, Android lifecycle, and app integration.
- Storage Access Framework and URI permission management.
- Removable storage integration.
- Root and Shizuku services, shell sessions, and Android-specific permissions.
- Foreground services, notifications, and Android Keystore credential handling.
- Concrete Android filesystem adapters and platform-specific SMB/archive integrations unless a measured reason says otherwise.

### Candidate portable core

- Typed location and entry models.
- Explicit backend capability descriptions.
- Backend-neutral operation planning and conflict policy.
- Traversal/path validation and other pure domain logic.
- Progress, cancellation, and structured operation outcomes.
- Eventually, a backend-neutral transfer engine if a small pilot proves worthwhile.

### Why Rust is worth evaluating

The existing filesystem abstraction is useful, but paths are represented through string conventions and transfer orchestration is intertwined with Kotlin job management, platform adapters, root helpers, and UI questions. A small Rust core could provide stronger types, explicit invariants, reusable pure logic, and a natural route to non-Android clients later.

Rust is not automatically better for every layer. JNI/FFI introduces build, lifecycle, callback, debugging, and streaming complexity. Do not port Android-specific code or third-party libraries merely to increase Rust usage.

## Phased roadmap

### Phase 0 — Establish the contract

- [ ] Record the current behavior of each filesystem backend.
- [ ] Document path/location forms and their invariants.
- [ ] Inventory transfer semantics: conflict handling, cancellation, temporary writes, links, metadata, and error behavior.
- [ ] Add regression tests around existing behavior before refactoring.
- [ ] Identify backend-specific limitations rather than assuming every backend supports every operation.

**Exit criteria:** a testable description of current behavior and a regression baseline.

### Phase 1 — Strengthen the Kotlin domain boundary

- [ ] Introduce typed location and entry models where they reduce stringly-typed branching.
- [ ] Define explicit backend capabilities (for example: atomic rename, seek, symlink, chmod, timestamps, streaming, and cancellation).
- [ ] Standardize structured errors and operation outcomes.
- [ ] Separate operation policy from Android UI prompts and job presentation.
- [ ] Add contract tests for each backend.

**Exit criteria:** transfer and navigation decisions can use typed domain contracts without depending on UI implementation details.

### Phase 2 — Rust proof of value

- [ ] Create a small Rust library for a bounded, pure domain slice such as location parsing/normalization and operation planning.
- [ ] Keep Android objects, credentials, shell execution, and platform permissions out of the Rust crate.
- [ ] Create shared fixture cases so Kotlin and Rust implementations must agree.
- [ ] Add Rust formatting, lint, and test checks to CI.
- [ ] Measure build complexity, APK impact, debugging cost, performance, and maintenance burden.

**Exit criteria:** Rust demonstrates a concrete correctness, reuse, or maintainability benefit. If it does not, retain the improved Kotlin boundary and stop the port.

### Phase 3 — Bounded operation-engine pilot

- [ ] Select one narrow transfer workflow and define its backend interface.
- [ ] Keep existing Kotlin filesystem adapters as the platform boundary.
- [ ] Prove parity for conflict behavior, cancellation, progress, and safe temporary-file writes.
- [ ] Preserve archive traversal protections and depth limits.
- [ ] Integrate through JNI/UniFFI only after the pure Rust library and contract tests are stable.
- [ ] Keep a Kotlin implementation or fallback until parity and operational reliability are demonstrated.

**Exit criteria:** the pilot passes the same behavioral contract as the existing implementation and its FFI cost is justified.

### Phase 4 — Nautilus/Nemo-inspired workflow improvements

Prioritize features by Android usefulness and user demand, not desktop feature count.

- [ ] Batch rename with preview, validation, and undo/recovery strategy.
- [ ] More capable operation queue; investigate pause/resume and durable recovery separately from current cancellation support.
- [ ] Better scoped search and filters; distinguish filename search from content search.
- [ ] Richer previews and thumbnail handling with caching and memory limits.
- [ ] Improve bookmark/saved-place management and destination selection.
- [ ] Evaluate dual-pane navigation for tablets and landscape layouts.
- [ ] Evaluate SFTP and WebDAV after the backend contract is stable.
- [ ] Improve properties and permission presentation while respecting backend/platform limits.

**Exit criteria:** each feature has Android-specific UX, tests, and clear backend capability handling.

### Phase 5 — Reliability and extensibility

- [ ] Add durable recovery for interrupted operations where safe and meaningful.
- [ ] Expand backend failure, low-storage, disconnect, and cancellation tests.
- [ ] Profile large-directory browsing, transfers, memory use, and thumbnail caching.
- [ ] Consider constrained, permission-aware custom actions/scripts.
- [ ] Defer a general plugin/extension system until there is a demonstrated need and a credible security model.

**Exit criteria:** reliability and security are demonstrated across supported backends before adding broad extensibility.

## Engineering guardrails

1. No big-bang rewrite. Keep the current Kotlin application working throughout.
2. Preserve user-visible behavior unless a deliberate change is documented.
3. Treat backend capabilities as explicit; do not assume local filesystem semantics apply to SMB, archives, SAF, root, or device storage.
4. Preserve safe-write behavior, archive traversal defenses, cancellation, and conflict semantics.
5. Keep Android permissions, credentials, and platform objects outside the portable core.
6. Add parity/contract tests before moving logic across language boundaries.
7. Introduce FFI only after a pure Rust pilot proves value.
8. Prefer a small number of complete, reliable workflows over a large feature checklist.

## Reference projects

- [GNOME Files (Nautilus)](https://apps.gnome.org/en/Nautilus/)
- [GNOME Files user guide](https://help.gnome.org/gnome-help/files.html)
- [Nautilus source](https://github.com/GNOME/nautilus)
- [Nemo source](https://github.com/linuxmint/nemo)
- [Nemo custom action format](https://github.com/linuxmint/nemo/blob/master/files/usr/share/nemo/action-info.md)
