package com.magk.app.sandbox.engine.toolchain

import com.magk.app.sandbox.distro.SafeTarExtractor
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.ZipFile

data class PreinstallResult(val id: String, val ok: Boolean, val message: String)

/**
 * Installs the toolchains that were bundled into the APK, directly into the
 * rootfs from the host side, so they are ready before the user (or the agent)
 * ever runs a command and need no network and no shell.
 *
 * It follows exactly what `magk-toolchain install` does for the same catalog
 * entry — same SHA-256 verification (a mismatch installs nothing), same layout
 * (/opt/magk/toolchains/<id>, commands linked into /opt/magk/bin, the same
 * `.magk-installed` marker) — so `magk-toolchain list/remove/upgrade` treats a
 * preinstalled tool like any other. Pure JVM, unit-tested on real archives.
 */
object ToolchainPreinstaller {
    private const val BIN_DIR = "opt/magk/bin"
    private const val CACHE_DIR = "var/cache/magk-toolchains"

    /** Installs every pinned entry whose package is in the guest cache and which is not installed at that version. */
    fun installBundled(rootfs: File, specs: List<ToolchainSpec>, deleteCacheAfter: Boolean = true): List<PreinstallResult> {
        val cache = File(rootfs, CACHE_DIR)
        val installed = ToolchainCatalog.installed(rootfs)
        val out = ArrayList<PreinstallResult>()
        for (s in specs) {
            if (!s.pinned) continue
            val pkg = File(cache, ToolchainCatalog.cacheName(s))
            if (!pkg.isFile) continue
            if (installed[s.id]?.version == s.version) { if (deleteCacheAfter) pkg.delete(); continue }
            val r = try { install(rootfs, s, pkg) } catch (t: Throwable) { PreinstallResult(s.id, false, "${t.javaClass.simpleName}: ${t.message}") }
            out.add(r)
            if (r.ok && deleteCacheAfter) pkg.delete()
        }
        return out
    }

    fun install(rootfs: File, s: ToolchainSpec, pkg: File): PreinstallResult {
        val actual = sha256(pkg)
        if (!actual.equals(s.sha256, ignoreCase = true)) return PreinstallResult(s.id, false, "SHA-256 mismatch, not installed")

        val tcRoot = File(rootfs, ToolchainCatalog.INSTALL_DIR).apply { mkdirs() }
        val stage = File(tcRoot, ".stage-${s.id}.${System.nanoTime()}")
        stage.deleteRecursively(); stage.mkdirs()
        try {
            when (s.format) {
                "bin" -> {
                    val rel = s.bins.first().second
                    val dest = File(stage, rel); dest.parentFile.mkdirs()
                    pkg.copyTo(dest, overwrite = true)
                }
                "tar.gz" -> {
                    val raw = File(stage.parentFile, "${stage.name}.raw").apply { deleteRecursively(); mkdirs() }
                    try {
                        pkg.inputStream().buffered().use { SafeTarExtractor(raw).extract(GZIPInputStream(it)) }
                        copyStripped(raw, stage, s.strip)
                    } finally { raw.deleteRecursively() }
                }
                "zip" -> {
                    val raw = File(stage.parentFile, "${stage.name}.raw").apply { deleteRecursively(); mkdirs() }
                    try { unzip(pkg, raw); copyStripped(raw, stage, s.strip) } finally { raw.deleteRecursively() }
                }
                else -> return PreinstallResult(s.id, false, "unknown format ${s.format}")
            }
            // every command must exist in the package, otherwise the entry (or the package) is wrong
            val missing = s.bins.filter { !File(stage, it.second).exists() }
            if (missing.isNotEmpty()) return PreinstallResult(s.id, false, "missing in package: ${missing.joinToString { it.second }}")

            val finalDir = File(tcRoot, s.id)
            unlinkBins(rootfs, s.id)
            finalDir.deleteRecursively()
            if (!stage.renameTo(finalDir)) return PreinstallResult(s.id, false, "could not move into place")
            val binDir = File(rootfs, BIN_DIR).apply { mkdirs() }
            for ((name, rel) in s.bins) {
                File(finalDir, rel).setExecutable(true, false)
                val link = File(binDir, name).toPath()
                Files.deleteIfExists(link)
                Files.createSymbolicLink(link, java.nio.file.Paths.get("/opt/magk/toolchains/${s.id}/$rel"))
            }
            postInstall(rootfs, s)
            File(finalDir, ".magk-installed").writeText(
                "version=${s.version}\nsha256=${s.sha256}\nurl=${s.url}\nbins=${s.bins.joinToString(",") { "${it.first}=${it.second}" }}\ndate=${java.time.Instant.now()}\n",
            )
            return PreinstallResult(s.id, true, "installed ${s.version}")
        } finally {
            if (stage.exists()) stage.deleteRecursively()
        }
    }

    /** Same wrappers `magk-toolchain` writes for zig. */
    private fun postInstall(rootfs: File, s: ToolchainSpec) {
        if (s.id != "zig") return
        val bin = File(rootfs, BIN_DIR)
        File(bin, "zcc").writeText("#!/bin/sh\nexec \"/opt/magk/toolchains/zig/zig\" cc \"\$@\"\n")
        File(bin, "zc++").writeText("#!/bin/sh\nexec \"/opt/magk/toolchains/zig/zig\" c++ \"\$@\"\n")
        File(bin, "zcc").setExecutable(true, false); File(bin, "zc++").setExecutable(true, false)
    }

    private fun unlinkBins(rootfs: File, id: String) {
        val bin = File(rootfs, BIN_DIR)
        bin.listFiles()?.forEach { f ->
            val t = runCatching { Files.readSymbolicLink(f.toPath()).toString() }.getOrNull()
            if (t != null && t.startsWith("/opt/magk/toolchains/$id/")) f.delete()
        }
    }

    /** strip: a number drops that many single-directory levels; a name selects that top-level directory. */
    private fun copyStripped(raw: File, dest: File, strip: String) {
        var src = raw
        val n = strip.toIntOrNull()
        if (n == null) {
            src = File(raw, strip)
            require(src.isDirectory) { "'$strip' not found in the package" }
        } else {
            repeat(n) {
                val kids = src.listFiles().orEmpty()
                if (kids.size == 1 && kids[0].isDirectory) src = kids[0]
            }
        }
        src.copyRecursively(dest, overwrite = true)
    }

    private fun unzip(zip: File, dest: File) {
        val root = dest.canonicalFile
        ZipFile(zip).use { z ->
            for (e in z.entries()) {
                val target = File(dest, e.name).canonicalFile
                require(target.path.startsWith(root.path + File.separator) || target == root) { "unsafe path in archive: ${e.name}" }
                if (e.isDirectory) { target.mkdirs(); continue }
                target.parentFile.mkdirs()
                z.getInputStream(e).use { i -> target.outputStream().use { o -> i.copyTo(o, 64 * 1024) } }
            }
        }
    }

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i -> val b = ByteArray(64 * 1024); while (true) { val n = i.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
