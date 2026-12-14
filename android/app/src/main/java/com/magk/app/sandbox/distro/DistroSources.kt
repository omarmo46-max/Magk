package com.magk.app.sandbox.distro

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** A rootfs tarball to download: where it is and what it must hash to. */
data class RootfsArtifact(
    val url: String,
    /** Lower-case hex SHA-256 the downloaded bytes must match. */
    val sha256: String,
    /** Expected size in bytes, or -1 when the publisher does not state it. */
    val sizeBytes: Long,
    /** Human readable version, e.g. "24.04.3". */
    val version: String,
)

/**
 * Resolves the current official aarch64 rootfs for each downloadable
 * distribution. Nothing is hard-coded except the publisher locations, so the
 * app keeps picking up point releases / security rebuilds without an update,
 * and the checksum always comes from the publisher, never from this code.
 *
 *  - Debian: the official images published by the Debian docker maintainers
 *    (debuerreotype). The OCI manifest names the layer by its SHA-256 digest,
 *    so the tarball is verified against the digest the manifest declares.
 *  - Ubuntu: Canonical's "Ubuntu Base" on cdimage.ubuntu.com, verified with
 *    the SHA256SUMS file published next to it.
 */
object DistroSources {

    private const val DEBIAN_BASE =
        "https://raw.githubusercontent.com/debuerreotype/docker-debian-artifacts/dist-arm64v8/trixie/oci/blobs"
    private const val UBUNTU_BASE = "https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release"

    fun resolve(distro: LinuxDistro, fetchText: (String) -> String = ::httpGetText): RootfsArtifact = when (distro) {
        LinuxDistro.DEBIAN -> {
            val (sha, size) = parseOciLayer(fetchText("$DEBIAN_BASE/image-manifest.json"))
            val version = runCatching {
                fetchText("https://raw.githubusercontent.com/debuerreotype/docker-debian-artifacts/dist-arm64v8/trixie/rootfs.debian_version").trim()
            }.getOrDefault("13")
            RootfsArtifact("$DEBIAN_BASE/rootfs.tar.gz", sha, size, version)
        }
        LinuxDistro.UBUNTU -> {
            val (file, sha, version) = pickUbuntuBase(fetchText("$UBUNTU_BASE/SHA256SUMS"))
            RootfsArtifact("$UBUNTU_BASE/$file", sha, -1, version)
        }
        LinuxDistro.ALPINE -> throw IllegalArgumentException("Alpine is bundled with the app")
    }

    /** Returns (sha256 hex, size) of the single gzip layer in an OCI image manifest. */
    internal fun parseOciLayer(manifest: String): Pair<String, Long> {
        val layers = manifest.substringAfter("\"layers\"", "")
        require(layers.isNotEmpty()) { "OCI manifest has no layers" }
        val digest = Regex("\"digest\"\\s*:\\s*\"sha256:([0-9a-f]{64})\"").find(layers)?.groupValues?.get(1)
            ?: throw IOException("OCI manifest layer has no sha256 digest")
        val size = Regex("\"size\"\\s*:\\s*(\\d+)").find(layers)?.groupValues?.get(1)?.toLong() ?: -1L
        return digest to size
    }

    /** Picks the newest `ubuntu-base-24.04[.N]-base-arm64.tar.gz` line: (file, sha256, version). */
    internal fun pickUbuntuBase(sums: String): Triple<String, String, String> {
        val re = Regex("^([0-9a-f]{64}) [ *]?(ubuntu-base-(24\\.04(?:\\.(\\d+))?)-base-arm64\\.tar\\.gz)\\s*$")
        val best = sums.lineSequence().mapNotNull { re.find(it.trim()) }
            .maxByOrNull { it.groupValues[4].toIntOrNull() ?: 0 }
            ?: throw IOException("no arm64 Ubuntu Base tarball listed in SHA256SUMS")
        return Triple(best.groupValues[2], best.groupValues[1], best.groupValues[3])
    }

    fun httpGetText(url: String): String {
        val conn = openConnection(url)
        try {
            if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode} for $url")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    fun openConnection(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Magk-Android (rootfs installer)")
        }
}
