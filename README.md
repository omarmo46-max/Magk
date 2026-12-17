# Magk.ai

[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)
[![Platform](https://img.shields.io/badge/Platform-Android-3DDC84.svg)](#building-from-source)
[![Android build](https://github.com/omarmo46-max/Magk/actions/workflows/android-build.yml/badge.svg)](https://github.com/omarmo46-max/Magk/actions/workflows/android-build.yml)
[![PRoot patches](https://github.com/omarmo46-max/Magk/actions/workflows/proot-patches.yml/badge.svg)](https://github.com/omarmo46-max/Magk/actions/workflows/proot-patches.yml)
[![Latest build](https://img.shields.io/github/v/release/omarmo46-max/Magk?include_prereleases&label=latest%20build)](https://github.com/omarmo46-max/Magk/releases)

### 📲 [**Download the APK — direct link, no sign-in needed**](https://github.com/omarmo46-max/Magk/releases/download/0-beta-build42/Magk.apk)
*(or browse all builds on the [Releases page](https://github.com/omarmo46-max/Magk/releases))*

**Your private, on-device AI agent for Android.**

Magk.ai brings leading models — Claude, GPT, Gemini and more — into a native
Android app, and gives them a real computer to work with: a full Linux shell
running on-device, browser automation, extensible skills, persistent memory,
and deep system integration.

It is free and fully open source, licensed under the GNU GPL v3.

Arabic is the app's default language; every other language the app ships
with is still one tap away in Settings → Appearance → Language.

---

## Why Magk.ai

Most AI apps give you a chatbot. Magk.ai gives your model a **real computer** —
on your own phone, under your own control, with nothing leaving the device
unless you choose to connect it. It is the only on-device agent that pairs a
genuine multi-distribution Linux environment with full device control, and
ships it free, open source, and auditable line by line.

## What it does

### 🧠 Bring your own model
Claude, GPT, Gemini and other providers — your own API keys or account
sign-in, your own choice of model, your own cost. No lock-in, no middleman.

### 🐧 A real, multi-distribution Linux environment
Not a toy sandbox — a genuine on-device Linux machine the agent can install
packages on, compile code in, and run real workloads in:

- **Alpine Linux**, bundled and ready instantly, zero setup.
- **Debian 13 and Ubuntu 24.04**, downloaded and SHA-256-verified on demand,
  for the glibc binaries (Playwright, manylinux Python wheels, prebuilt
  Node/Go/Rust tools) that Alpine can't run.
- **One package command** (`magk-pkg`) that works identically across every
  distribution — no need to remember `apk` vs `apt`.
- **One-line dev environment setup** (`magk-bootstrap`) — compilers, Python,
  Node and git, ready in a single command.
- **Background services** (`magk-service`) that keep running and can
  restart themselves automatically.
- **Backup and restore** any distribution's full state in one tap.
- **A full self-check** (`magk-selftest`) that verifies the sandbox, every
  tool, and network reachability in one shot.

### 🌍 Reach your sandbox from anywhere
- **SSH access** (`magk-sshd`) into the on-device shell — on by default but
  locked until you explicitly add a key or password, so nothing is ever
  silently exposed.
- **A full desktop environment** (`magk-desktop`) over VNC, or straight in
  your phone's browser via noVNC — no extra app required.
- **Built-in Tailscale** (`magk-net`) for secure access to your sandbox and
  its services from anywhere on the internet, not just your current Wi-Fi —
  no port forwarding, no extra setup.

### 🛡️ Security the agent cannot talk its way around
A code-level command guard sits beneath the model, not inside it — it blocks
a fixed list of unambiguous attack patterns (network-attack tools,
credential-cracking tools, destructive filesystem commands, fork bombs)
before they ever reach the shell. It is independent of the model's own
judgment, so no prompt, jailbreak, or personality-prompt edit can bypass it;
only you, from Settings, can turn it off.

### 📱 Deep device integration
Calendar, Contacts, Clipboard, Media, Alarms, notifications, screen reading
and control via Accessibility, and more — all exposed to the agent as tools
it can actually use, not just read about.

### 🌐 Browser automation
The agent can browse and interact with the web on your behalf — fill forms,
read pages, click through flows — the same way a person would.

### 🧩 Skills, memory & MCP
Extensible skills, persistent memory across sessions, and full Model
Context Protocol support — connect any MCP server with a Claude
Desktop–compatible config and the agent gains its tools instantly.

### ⚡ Native performance where it counts
Heavy or platform-specific work (file sync, networking, media) is handed to
compiled native code instead of the sandbox, so the agent stays fast even on
modest hardware.

### 🖥️ Multiple Linux distributions, managed from the app
Pick **Alpine, Debian 13 or Ubuntu 24.04** from **Rootfs Management**. Each
distribution keeps its own packages and `/root`, while your workspace, memory,
skills and mounted folders are shared across all of them. Downloads are verified
and installed atomically, you can back up and restore each distribution
separately, choose download **mirrors**, set the sandbox **DNS** (follow the
system or use your own), and switch back to Alpine automatically if a selected
distribution goes missing.

### 🧰 A real terminal and file tools
- **Magk.ai Shell**: a built-in terminal with a full emulator, ANSI colors and
  selectable fonts, plus a persistent shell the agent shares with you.
- **File browser and previews** for the sandbox: text, Markdown, images, media and
  office documents (opened in an external viewer), with safe-delete protection.
- **Web preview** of pages the agent builds, in a sheet or full screen.
- **Agent file tools** (read, write, edit, read-image) with vision support for
  models that can see images.

### 📲 More on-device integration
Health, weather, alarms, scheduled notifications, media playback and calendar
access are available to the agent, each behind its own permission screen. A
**tool overlay** shows what the agent is doing while you use other apps.

### 🗂️ Stay organised
Group chats into folders (with optional auto-grouping of new chats), search
across sessions and folders, auto-generate or regenerate chat titles, and see
a retry badge when a request had to be retried.

### 🔌 Many providers, signed in your way
Besides API keys, sign in with OAuth or device-login flows for Claude, OpenAI
(Codex), Gemini, Antigravity, GitHub Copilot, Kimi, xAI and OpenRouter.
**Model groups** give you automatic fallback and load balancing across models,
**thinking rules** adapt reasoning settings to each endpoint's wire format, and
**usage and quota tracking** shows what each provider has consumed.

### 💬 A chat built for real work
- **Sub-agents**: named agents the assistant can delegate to, with background jobs.
- **Slash commands** (`/compact`, `/thinking`, `/clear`), `@` file mentions,
  attachments, pasted-text handling and in-chat search.
- **Fork sessions**, move chats between groups, and export or share a chat.
- **Auto-compaction** of long conversations, with context-usage hints and
  safeguards against context overflow.
- **Math rendering** (KaTeX) and rich Markdown, with code and text selection tools.
- **Ask-the-user prompts** so the agent can pause and ask you before it goes on.

### 🎙️ Voice in and out
Speech recognition (system or cloud providers) with voice-activity detection,
**voice correction** that learns your vocabulary, and read-aloud of replies with
system or provider voices, in many languages.

### ⏰ Scheduled tasks & background work
Schedule agent tasks to run later or on repeat, run one now, and get notified
when they finish. Long-running work continues in a foreground service, with
battery-optimisation and OEM auto-start helpers so Android doesn't kill it, and
live-update notifications on supported devices.

### 🔐 Backup, sync & your data
- **Encrypted backup and restore** of sessions, settings, providers and files.
- **Remote backup destinations** through rclone (many cloud backends), plus local
  folders.
- **Mounted folders**: bind folders from your phone into the sandbox, read-only or
  read-write, and share files through a built-in documents provider.
- **Environment variables** injected into the sandbox, with privacy redaction.

### 🛠️ Power-user controls
- **Shizuku / AXManager / Sui** support for privileged Android control: installing
  apps, permissions, settings, input, services and more.
- **Network settings**: Tailscale, proxies, custom DNS and routes, with alerts.
- **Web apps**: pin a website to your home screen as its own app.
- **Browser tools**: tabs, history, downloads and idle-tab cleanup.
- **`magk-config`**: the agent can read and change settings, with confirmation and
  a full audit log of every change.
- **Stable and beta update channels**, in-app update checks and logs you can export.
- **Personality (SOUL.md)**, global memory and per-session skills and MCP servers.

### 💯 Free, open, and yours
Fully open source under the GNU GPL v3 — no subscription, no telemetry you
didn't ask for, no vendor lock-in. Read every line, build it yourself, trust
it because you can verify it.

---

## Building from source

This repository ships a Linux sandbox inside the app, so the native
dependencies (PRoot, and the rclone + Tailscale/tsnet gomobile library) and
the Alpine rootfs are **built from source** rather than committed as
binaries.

### Easiest: let GitHub Actions do it

Push this repo to GitHub and the included workflow
(`.github/workflows/android-build.yml`) builds `rclone.aar`, PRoot and the guest
client, then assembles a debug APK on every push. Builds from `main` are
published as a pre-release (`0-beta-build<N>`) on the
[Releases](https://github.com/omarmo46-max/Magk/releases) page. You can also trigger it by
hand from the Actions tab (`workflow_dispatch`).

### Building locally

```sh
git clone https://github.com/omarmo46-max/Magk.git
cd Magk

# 1. Build the native rclone + Tailscale library (needs Go — version is
#    pinned in deps/rclone-mobile/go.mod — the Android NDK via
#    ANDROID_NDK_HOME or ANDROID_HOME, and gomobile):
go install golang.org/x/mobile/cmd/gomobile@latest
go install golang.org/x/mobile/cmd/gobind@latest
gomobile init
./deps/build_rclone_android.sh
mkdir -p android/app/libs
cp deps/build/rclone/rclone.aar android/app/libs/

# 1b. Build PRoot (the Linux sandbox's user-space chroot) into jniLibs:
ANDROID_NDK_HOME=/path/to/ndk ./deps/build_proot.sh
#     (applies deps/proot-patches: --fake-netlink; regression test: deps/proot-patches/tests/run_tests.sh)
pip install ziglang && ./deps/build_offload_client.sh       # guest client for the magk-* tools (static musl)
#     (the Alpine rootfs is downloaded + checksum-verified by Gradle itself
#      via the fetchAlpineRootfs task, so there is nothing to do for it)

# 2. Build the app
cd android
./gradlew :app:assembleDebug
```

Requirements: Android Studio / an Android SDK with API 36, and the NDK
version pinned in `android/app/build.gradle.kts` (the CI workflow uses NDK
r27c as a known-good default since none is pinned there).

Skipping step 1 still produces a working build — Gradle will just fail to
resolve `rclone.aar` as a dependency, so remove that `implementation(...)`
line in `android/app/build.gradle.kts` first if you want to build without
the remote-backup-destinations and Tailscale/VPN features.

---

## Repository layout

```
android/                              Android app (Kotlin / Jetpack Compose) + JNI native code
  app/src/main/java/com/magk/app/     App sources (agent, sandbox, backup, providers, UI, ...)
  app/src/main/cpp/                   Native code: PTY bridge, crash handler, jieba
  app/src/test/                       Unit tests
deps/
  build_proot.sh                      Builds PRoot (+ our patches) into jniLibs/libproot.so
  proot-patches/                      PRoot extensions: --fake-netlink (rtnetlink answered in PRoot)
    tests/run_tests.sh                Regression test for the patches (runs on any x86_64 Linux box)
    tests/rootfs_smoke.sh             Boots the real Alpine aarch64 rootfs (qemu-user) and checks shell, network, tools
  magk-offload-client.c               Guest-side client that lets magk-* tools run with any PRoot
  build_offload_client.sh             Builds it into jniLibs/libmagk_offload.so
  rclone-mobile/                      Go source for the rclone + Tailscale/tsnet gomobile library
  build_rclone_android.sh             Builds rclone-mobile into android/app/libs/rclone.aar
docs/                                 Privacy policy (served by GitHub Pages)
.github/                              CI workflows, issue / PR templates, Dependabot
```

---

## How the Linux sandbox works

The agent's shell runs Alpine Linux under **PRoot** (no root needed). Three pieces
make it complete on a stock Android device:

- **Alpine rootfs** — downloaded and SHA-256-verified at build time (`fetchAlpineRootfs`).
- **PRoot + `--fake-netlink`** — Android denies `NETLINK_ROUTE` sockets to apps, so
  anything that lists network interfaces (Go programs, `ip`, Node, ...) would fail.
  Our PRoot extension answers those requests itself (loopback only).
- **`magk-offload` client** — the `magk-*` tools are served by the app through a local
  socket; the client in the sandbox talks to it, so they work with any PRoot build.

The app only passes PRoot options the bundled binary lists in `--help`
(`ProotCapabilities`), so a PRoot without the extensions still starts a shell.

### Linux distributions and environment tools

**Settings → Storage → Linux Environment** (Storage opens the Rootfs Management screen) chooses what the sandbox runs:

| Distribution | libc | Packages | Source |
|---|---|---|---|
| Alpine Linux (default) | musl | `apk` | bundled in the APK |
| Debian 13 (trixie) | glibc | `apt` | official Debian images (debuerreotype), downloaded on demand |
| Ubuntu 24.04 LTS | glibc | `apt` | Canonical Ubuntu Base, downloaded on demand |

Debian/Ubuntu run prebuilt binaries that need glibc (manylinux wheels, Playwright,
prebuilt Node/Go/Rust tools). Downloads are verified against the publisher's SHA-256,
extracted into a staging directory with chroot-safe path handling
(`sandbox/distro/SafeTarExtractor.kt`) and moved into place only when complete.
Each distribution keeps its own packages and `/root`; workspace, memory, skills and
mounted folders are shared. Switching applies after an app restart; if the selected
distribution is missing, the app falls back to Alpine.

Tools available inside every distribution:

- `magk-bootstrap [core|dev|python|node|net|full]` — install a ready toolset.
- `magk-pkg install|remove|search|update|upgrade` — one command for `apk` and `apt`.
- `magk-service add|start|stop|status|logs|enable` — background services (no init under PRoot).
- `magk-sshd setup --key "<pubkey>"` / `start` — SSH into the sandbox on port 8022.
- `magk-net` — the sandbox's LAN IP and, if signed into the device's embedded Tailscale (Settings > Tailscale, under the Network section), its Tailscale IP/name — reachable from anywhere on the internet, not just the current Wi-Fi, with nothing extra to configure. `magk-sshd start` prints both automatically.
- `magk-desktop install` / `start` / `view` — XFCE desktop over VNC (`127.0.0.1:5901`), or inside the phone browser through noVNC (`view`).
- `magk-selftest` — runs `magk-doctor` plus a check of every tool above in one go; the first thing to run (or ask the agent to run) after an update or a fresh install. Does NOT cover Scheduled Tasks, MCP connectors, memory, or permissions — those live in the app itself, not this sandbox.
- Backups: back up any distribution and restore it later from the Linux Environment screen.

### Shell command guard (code-level, not the AI model)

Settings → Agent Runtime → Tools → **Block risky shell commands** (on by default).

Every other safeguard — the system prompt, the Personality/SOUL.md text, the model's
own judgment — lives in text the model reads and can be talked out of (a jailbreak, a
user editing SOUL.md, or switching to a different/uncensored model). `security/
ShellCommandGuard.kt` runs in compiled Kotlin before a `shell_execute` command ever
reaches the sandbox, with no access to the model's reasoning: it only pattern-matches
the literal command string against a short, fixed list — network-attack tools (nmap,
sqlmap, metasploit...), credential-cracking tools (hydra, hashcat...), destroying the
device's own storage, fork bombs. Nothing in the conversation, in SOUL.md, or in a tool
call can change what it matches. It is one narrow layer, not a full security product,
and the user can turn it off in Settings if it produces a false positive.
- Optional `/sdcard` (off by default; needs All files access), like `termux-setup-storage`.

Not possible on stock Android, in Magk or Termux: real root, systemd, Docker, kernel modules.

---

### Advanced sandbox (engines, networking, snapshots, limits, toolchains)

Settings → Linux Environment → **Advanced sandbox**: choose the **PRoot** or **gVisor (runsc)**
engine (gVisor is verified on your device by a real test and PRoot remains the fallback),
give each session a **private IP** and forward ports to your LAN, take **snapshots** and
roll the rootfs back, cap **CPU / memory / processes** (and protect against heat and the
Android low-memory killer), and install **pre-built static toolchains** (`zig`, `go`, `uv`,
`jq`, `fd`, `rustup`) with `magk-toolchain`. Details, limits and build steps:
[docs/advanced-sandbox.md](docs/advanced-sandbox.md).

## Acknowledgements

Magk.ai stands on a good deal of open-source work, including:

- **[PRoot](https://github.com/termux/proot)** (GPLv2) — user-space chroot
  powering the sandbox; **[talloc](https://talloc.samba.org)** (LGPLv3+)
  underpins it.
- **[Alpine Linux](https://alpinelinux.org)** — the minirootfs the sandbox boots.
- **[rclone](https://rclone.org)** (MIT) and **[Tailscale](https://tailscale.com)**
  (BSD-3-Clause) — the backends behind remote backup destinations and the
  optional VPN/network integration (see the build note above).
- **[AndroidX & Jetpack Compose](https://developer.android.com/jetpack)**,
  **[OkHttp](https://square.github.io/okhttp/)**, **[Coil](https://coil-kt.github.io/coil/)**,
  **[kotlinx](https://github.com/Kotlin)** serialization & coroutines,
  **[multiplatform-markdown-renderer](https://github.com/mikepenz/multiplatform-markdown-renderer)**,
  **[Reorderable](https://github.com/Calvin-LL/Reorderable)**,
  **[ACRA](https://github.com/ACRA/acra)** (all Apache-2.0), and
  **[Shizuku](https://github.com/RikkaApps/Shizuku-API)** (MIT).
- **[cppjieba](https://github.com/yanyiwu/cppjieba)** (MIT) and
  **[KaTeX](https://katex.org)** (MIT).

---

## Troubleshooting the sandbox

Inside the sandbox shell run **`magk-doctor`** (add `--net` to also test internet access). It checks
the Alpine rootfs, the filesystem, `apk`, network-interface listing and the `magk-*` tool service, and
prints PASS/FAIL with a hint for each failure — paste its output when reporting a problem.

CI runs the same checks on the real Alpine aarch64 rootfs
(`deps/proot-patches/tests/rootfs_smoke.sh`, via qemu-user) on every change to the sandbox code.

---

## Contributing

Issues and pull requests are welcome — see [CONTRIBUTING.md](CONTRIBUTING.md). Please report
security problems privately as described in [SECURITY.md](SECURITY.md).

---

## License

Magk.ai is licensed under the **[GNU General Public License v3.0](LICENSE)**.
The app links GPLv2-licensed PRoot, so the combined work is distributed
under GPLv3.

---

## Contact

- **Telegram**: [@O_P_E_2009](https://t.me/O_P_E_2009) — the single point of
  contact for feedback, bug reports and questions.
- **Privacy policy**: [omarmo46-max.github.io/Magk/privacy-policy.html](https://omarmo46-max.github.io/Magk/privacy-policy.html)
- **Issues**: also tracked via [GitHub Issues](https://github.com/omarmo46-max/Magk/issues).

---

Founded by **Omar Barbar**.
