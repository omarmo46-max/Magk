# Changelog

All notable changes to this project are documented here. The format follows
[Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [Unreleased]

### Added (advanced sandbox)
- Execution engine selector: PRoot or gVisor (`runsc`), with an on-device probe, platform fallback
  (systrap → ptrace) and automatic fallback to PRoot. Engine-neutral launch via `ProotArgv` + OCI bundle.
- Filesystem offload socket so `magk-*` tools work inside gVisor sandboxes (`magk-offload` client accepts a path).
- Userspace networking: private per-session loopback IP (`MAGK_SESSION_IP`), TCP/UDP port-forward manager,
  optional passt networking for rootless gVisor (`deps/build_passt.sh`).
- Layered snapshots: content-addressed read-only object store + live write layer, rollback at next boot.
- `ResourceGovernor`: userspace CPU/memory/process limits, thermal and low-memory protection.
- 22 checksum-verified static arm64 tools (19 bundled, `zig`/`go`/`rustup` on demand: `uv`, `ruff`, `jq`, `yq`, `fd`, `fzf`, `bat`, `gh`, `lazygit`, `caddy`, `cloudflared`, ...)
  bundled in the APK and installed on first launch with no network; `magk-toolchain` installs more (incl. `go`, `rustup`).
- `android-sandbox` CLI and system-prompt guidance so the assistant knows the sandbox features; changes it wants
  are requests the user approves in the app.
- New pages under Linux Environment → Advanced sandbox (English and Arabic strings), `docs/advanced-sandbox.md`.

### Added
- `--fake-netlink` PRoot extension (`deps/proot-patches`): rtnetlink answered inside PRoot so
  Go programs, `ip`, Node and others work in the sandbox; regression tests included.
- Guest-side `magk-offload` client so the `magk-*` tools work with any PRoot build.
- `ProotCapabilities`: the app only passes PRoot options the binary lists in `--help`.
- Gradle task `fetchAlpineRootfs` (downloads and checksum-verifies the Alpine rootfs).
- `LegacyNameMigration`: moves data of installs that used the old names.
- Agents (main and helper) state that Magk was founded by Omar Barbar.
- Project documentation: contributing guide, security policy, code of conduct, issue/PR templates.

- `magk-doctor`: one-command self-check of the Linux sandbox (rootfs, apk, network listing, `magk-*` tool service).
- CI smoke test that boots the shipped Alpine aarch64 rootfs and verifies shell, `ip addr` and the tool round trip.
- `--fake-netlink` tries several temp directories and warns clearly when none allows a FIFO.

### Changed
- The guest-side offload client is now a static musl binary built with zig (matches the Alpine guest).
- Everything is named `Magk` consistently: UI, tool names, paths (`/var/magk`), backup
  extension (`.magkbak`), preference and database names.

### Fixed
- Text-selection bar (Copy / Add to Chat Input / Copy Full Text / ...) cut the bottom off every label with a larger system font size or Arabic text: the bar now sizes itself to its content (minimum 40dp) instead of a fixed 40dp, and its dividers follow the label height.
- JNI symbol names did not match the Kotlin package, which broke the native shell bridge.
- The Linux shell could not start: missing rootfs and PRoot binaries, and PRoot rejecting
  options it does not know.
