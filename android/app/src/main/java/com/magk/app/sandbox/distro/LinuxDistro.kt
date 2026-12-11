package com.magk.app.sandbox.distro

/**
 * Linux distributions the sandbox can run under PRoot.
 *
 * [ALPINE] is the original, bundled rootfs (assets/alpine-minirootfs.tar.gz) and
 * stays the default: its directory name is the historical `alpine-rootfs`, so
 * existing installs keep working untouched. The glibc distributions are
 * downloaded on demand from their official publishers and verified with
 * SHA-256 before anything is extracted (see [DistroSources]).
 *
 * Each distribution lives in its own directory under `filesDir`, so switching
 * between them never deletes the other one's packages or `/root`.
 */
enum class LinuxDistro(
    /** Stable id stored in preferences and written to `.magk-distro`. */
    val id: String,
    /** Human readable name shown in the UI. */
    val displayName: String,
    /** Directory under `Context.filesDir` that holds this rootfs. */
    val dirName: String,
    /** True when the rootfs ships inside the APK (no download needed). */
    val bundled: Boolean,
    /** C library the userland is built against. */
    val libc: String,
    /** Native package manager inside the guest. */
    val packageManager: String,
    /** Approximate compressed download size in MB (UI hint only). */
    val approxDownloadMb: Int,
) {
    ALPINE("alpine", "Alpine Linux", "alpine-rootfs", bundled = true, libc = "musl", packageManager = "apk", approxDownloadMb = 0),
    DEBIAN("debian", "Debian 13 (trixie)", "debian-rootfs", bundled = false, libc = "glibc", packageManager = "apt", approxDownloadMb = 50),
    UBUNTU("ubuntu", "Ubuntu 24.04 LTS", "ubuntu-rootfs", bundled = false, libc = "glibc", packageManager = "apt", approxDownloadMb = 30);

    companion object {
        val DEFAULT = ALPINE

        fun fromId(id: String?): LinuxDistro? = entries.firstOrNull { it.id == id }
    }
}
