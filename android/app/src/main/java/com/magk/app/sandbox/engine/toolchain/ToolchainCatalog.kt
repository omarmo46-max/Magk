package com.magk.app.sandbox.engine.toolchain

import java.io.File

/** One line of toolchains.lock. */
data class ToolchainSpec(
    val id: String,
    val version: String,
    val kind: String,
    val url: String,
    val sha256: String,
    val format: String,
    val strip: String,
    val bins: List<Pair<String, String>>,
    val description: String,
) {
    /** True when URL and checksum are fixed in the catalog, so it can be bundled or downloaded offline. */
    val pinned: Boolean get() = kind == "pinned"
}

data class InstalledToolchain(val id: String, val version: String)

/** Parser for toolchains.lock and reader of the install markers `magk-toolchain` writes. Pure JVM. */
object ToolchainCatalog {
    const val LOCK_GUEST_PATH = "usr/local/share/magk/toolchains.lock"
    const val INSTALL_DIR = "opt/magk/toolchains"

    fun parse(text: String): List<ToolchainSpec> = text.lineSequence()
        .filter { it.isNotBlank() && !it.startsWith("#") }
        .mapNotNull { line ->
            val f = line.split('\t')
            if (f.size < 9) return@mapNotNull null
            ToolchainSpec(
                id = f[0], version = f[1], kind = f[2], url = f[3], sha256 = f[4], format = f[5], strip = f[6],
                bins = f[7].split(',').filter { it.contains('=') }.map { it.substringBefore('=') to it.substringAfter('=') },
                description = f[8],
            )
        }.toList()

    fun load(rootfs: File): List<ToolchainSpec> {
        val f = File(rootfs, LOCK_GUEST_PATH)
        return if (f.exists()) parse(f.readText()) else emptyList()
    }

    fun installed(rootfs: File): Map<String, InstalledToolchain> {
        val dir = File(rootfs, INSTALL_DIR)
        val out = LinkedHashMap<String, InstalledToolchain>()
        dir.listFiles()?.forEach { d ->
            val marker = File(d, ".magk-installed")
            if (marker.isFile) {
                val v = marker.readLines().firstOrNull { it.startsWith("version=") }?.substringAfter('=') ?: "?"
                out[d.name] = InstalledToolchain(d.name, v)
            }
        }
        return out
    }

    /** File name the guest script looks for in its cache for an offline install. */
    fun cacheName(spec: ToolchainSpec) = "${spec.id}-${spec.version}.pkg"
}
