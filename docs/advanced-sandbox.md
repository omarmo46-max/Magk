# Advanced sandbox

Settings → Linux Environment → **Advanced sandbox** collects five features that sit
next to the existing PRoot sandbox. Nothing here replaces PRoot: it stays the default
and the fallback, and every feature is designed so that a failure leaves you with the
behaviour you had before.

| Page | What it gives you | Works on every phone? |
|---|---|---|
| Execution engine | Choose **PRoot** or **gVisor (runsc)** | PRoot yes; gVisor only where the device allows it (tested in-app) |
| Userspace networking | Private per-session IP, port forwarding, optional passt (gVisor) | Forwarding + private IP: yes. passt: experimental |
| Snapshots and rollback | Restore the whole rootfs to a saved state | Yes |
| Resource limits | CPU / memory / process caps, thermal and low-memory protection | Yes |
| Pre-built toolchains | Static arm64 `zig`, `go`, `uv`, `jq`, `fd`, `rustup` without compiling (small ones bundled, the rest on demand) | Yes (needs internet for the on-demand ones) |

## Execution engine

`SandboxEngine.PROOT` is the existing ptrace sandbox. `SandboxEngine.GVISOR` runs the
same rootfs, mounts, working directory and command through `runsc run --bundle`
(an OCI bundle is generated per process and removed afterwards).

The four launchers (agent shell, persistent shell, fresh-process shell, interactive
terminal) keep building the PRoot command line. `EngineManager.plan()` translates it for
the selected engine at the single spawn point (`SpawnSignalMask.start` and the PTY
path), so both engines see identical mounts and environment.

**Honest limits.** gVisor is an application kernel. To start it needs things Android may
refuse to an unprivileged app: user namespaces, and a seccomp/ptrace policy that lets
`systrap` or `ptrace` work. Whether *your* phone allows that cannot be known in advance, so:

* the **Test gVisor on this device** button actually boots a throw-away container, trying
  `systrap` then `ptrace`, and shows the exact error if all fail;
* until that test succeeds the app keeps using PRoot, and with *Fall back to PRoot*
  enabled (default) a gVisor failure never prevents a shell from starting;
* the `runsc` binary (~50 MB) is not in the repository. Install it with
  `deps/build_runsc.sh` (official release, SHA-512 verified, or `BUILD_FROM_SOURCE=1`).
  It must be packaged in `jniLibs` because Android only executes files from there.

The `magk-*` tools talk to the app over an abstract unix socket, which a gVisor sandbox
cannot reach, so the app also listens on a filesystem socket
(`filesDir/engine/offload/offload.sock`) that is bind-mounted into gVisor sandboxes
(`MAGK_OFFLOAD_SOCKET` then holds a path; the guest client accepts both forms).

*Native overlay* adds gVisor's own write layer (`--overlay2=root:self`): writes go to a
backing file instead of the rootfs, and discarding that file is an instant reset.

## Userspace networking

Modes (Settings → Advanced sandbox → Userspace networking):

* **Shared** – today's behaviour.
* **Private session address** – every session gets a loopback alias such as `127.41.7.19`
  (`MAGK_SESSION_IP`). The whole 127.0.0.0/8 block is bindable without privileges, so two
  sessions can each run a server on port 8080 without colliding. Works with both engines.
* **passt (gVisor, experimental)** – gVisor's own rootless networking: `runsc --rootless
  --network=sandbox --passt-binary=...` starts passt and gVisor's netgofer, and the sandbox gets a real
  network stack (10.0.2.15, gateway 10.0.2.2, outbound IPv4). Needs passt >= 2024_07_26
  (`deps/build_passt.sh` builds it statically) and a device that lets gVisor start rootless. If the
  binary is missing the app silently uses the shared network instead of leaving the sandbox offline.

**Port forwarding** is an in-app TCP/UDP relay (plain sockets, no root/TUN): expose a
service from the sandbox on `127.0.0.1` or on `0.0.0.0` (your LAN / Tailscale). Rules are
persisted and restored at app start. A real TUN device is not available to an unrooted
app, which is why this is done in userspace.

## Snapshots and rollback

Android's `/data` refuses cross-directory hard links and has no overlay filesystem, so
the layering is done in the app:

* **Read-only base**: a content-addressed store (`objects/ab/<sha256>`). A file's bytes
  are stored once however many snapshots contain them; objects are never modified.
* **Write layer**: the live rootfs the shells use, at full native speed.
* A snapshot is a small manifest (path, mode, size, mtime, hash). Creating one copies only
  objects not already stored; **rolling back removes what was added and restores only what
  differs**, so undoing a bad `apk upgrade` touches the changed files, not the whole tree.

A rollback is applied at the next boot, before any shell can use the rootfs (the app
restarts itself). `/proc`, `/sys`, `/dev`, `/tmp`, `/run` and `/var/magk` (the shared
folders bound from outside the rootfs) are never captured, deleted or restored.
This is checkpoint/rollback, not a kernel overlay: it does not speed up file I/O, and the
first snapshot of a large distro copies the whole tree once.

## Resource limits

Userspace stand-in for cgroups (`ResourceGovernor`), per process tree:

* **CPU** – duty-cycled `SIGSTOP`/`SIGCONT` steered by a feedback controller; the long-run
  average converges on the cap (simulated: 50.5 % for a 50 % cap). Also scaled down when
  Android reports thermal stress.
* **Memory** – tree RSS is sampled; over the cap, the biggest process is killed by the app
  with an explanation, instead of Android's low-memory killer taking the whole app. The
  same happens, with a cooldown, when the device itself is critically low on memory.
* **Processes** – runaway forks are cut back to the cap.

Profiles scale with the phone (Light / Balanced / Performance / Custom / Unlimited);
**Balanced** is the default. Limits are exported to the guest as `MAGK_LIMIT_MEM_MB` and
`MAGK_LIMIT_CPU_PERCENT`. These are soft-real-time userspace limits (sampled every 500 ms),
not kernel-enforced: a process can briefly exceed a cap between samples.

## Pre-built toolchains (inside the app)

The GitHub build bundles the 11 small tools in the APK (`-Pmagk.bundleToolchains=jq,yq,fd,fzf,bat,sd,dust,hyperfine,just,xh,shfmt`, about 25 MB); the larger ones install on demand with `magk-toolchain install <id>` (about 105 MB APK instead of 210 MB). On first launch the app
verifies each package against its SHA-256 and installs it host-side into the Linux filesystem
(`/opt/magk/toolchains/<id>`, commands linked into `/opt/magk/bin`, already on `PATH`) — no network, no
shell, nothing for the user to download. The agent is told they exist.

| tools (static arm64) | |
|---|---|
| `jq`, `yq`, `fd`, `fzf`, `bat`, `sd`, `dust`, `hyperfine`, `just`, `xh`, `shfmt` | everyday CLI (**bundled**) |
| `uv`, `ruff` | Python: install on demand |
| `gh`, `lazygit` | Git: install on demand |
| `caddy`, `cloudflared`, `websocat`, `age` | web / tunnels / crypto: install on demand |
| `go`, `rustup` | **not bundled**: resolved from go.dev / static.rust-lang.org at install time |
| `zig` (+ `zcc`, `zc++` C/C++ compilers) | **not bundled** (~100 MB): `magk-toolchain install zig` |

`magk-toolchain list | install <id> | remove <id> | info <id>` (also in the UI) manages them; the agent can
install a missing one itself. Every package is checked against its SHA-256 before it is unpacked; a mismatch
aborts and removes the download, and a failed install never leaves a half toolchain. Local Gradle builds
bundle nothing by default (`-Pmagk.bundleToolchains=none`); use `=all` or a comma list to bundle.

## Building the optional native pieces

```
./deps/build_runsc.sh         # gVisor runsc, ~50 MB (official release, falls back to a source build)
./deps/build_passt.sh         # static passt via zig (gVisor rootless networking)
```
CI runs both on every build; each step is non-fatal, so a failure only leaves that
feature reporting "not installed" while PRoot keeps working.

## The assistant and the Advanced sandbox

The agent is told about all of this in its system prompt and tool description, and has one CLI,
`android-sandbox` (registered like the other `android-*` tools):

* `status` – engine, network mode, limits, live memory/CPU, recent protection events (so it can
  tell why one of its commands was killed).
* `snapshot list | create` – it takes a snapshot before risky filesystem changes.
* `request <engine|limits|network|rollback> <value> --reason "..."` – it can only **ask**. The request
  appears under *Requests from the assistant* on the Advanced sandbox page with Approve / Deny; nothing
  changes until the user approves, and a rollback is only ever executed by the user.

## What was verified against the real projects

* Every `runsc` flag and value we emit was checked against gVisor's source (`runsc/config`): names,
  `--overlay2=root:self|none`, `--network=sandbox|host|none`, `--platform=systrap|ptrace|kvm`,
  `--passt-binary`, and the rule that `--file-access=shared` is rejected together with an enabled
  overlay (so the native-overlay mode does not pass it).
* The generated `config.json` parses with the real OCI `runtime-spec` Go types in strict mode (no
  unknown fields) and satisfies gVisor's spec validation (absolute cwd, args, root path, mount options).
* The governor was run against real processes: a real busy loop held near its cap with real
  `SIGSTOP`/`SIGCONT`, a real fan-out cut to the process cap.

Not verified here (no Android device, no network path to the gVisor release bucket): running `runsc`
itself, passt, and the Compose pages. See "Honest limits" above.

## Tests

`android/app/src/test/java/com/magk/app/sandbox/engine/` covers argv translation, OCI
generation, the gVisor probe and fallback logic, port forwarding over real sockets,
snapshot create/rollback/dedupe/gc, and the governor (including a CPU-cap simulation).
The guest installer `magk-toolchain` was exercised against real downloads, tampered
packages, cached/offline installs and a go.dev-format fixture.
