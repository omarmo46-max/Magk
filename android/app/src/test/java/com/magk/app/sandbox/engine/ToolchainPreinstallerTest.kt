package com.magk.app.sandbox.engine

import com.magk.app.sandbox.engine.toolchain.ToolchainCatalog
import com.magk.app.sandbox.engine.toolchain.ToolchainPreinstaller
import com.magk.app.sandbox.engine.toolchain.ToolchainSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ToolchainPreinstallerTest {
    private fun sha(f: File) = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }

    private fun tar(entries: List<Pair<String, String>>): ByteArray {
        val o = ByteArrayOutputStream()
        for ((name, body) in entries) {
            val h = ByteArray(512)
            name.toByteArray().copyInto(h)
            "0000755".toByteArray().copyInto(h, 100); "0000000".toByteArray().copyInto(h, 108); "0000000".toByteArray().copyInto(h, 116)
            "%011o".format(body.length).toByteArray().copyInto(h, 124); "00000000000".toByteArray().copyInto(h, 136)
            h[156] = '0'.code.toByte(); "ustar".toByteArray().copyInto(h, 257); "00".toByteArray().copyInto(h, 263)
            for (i in 148 until 156) h[i] = ' '.code.toByte()
            val sum = h.sumOf { it.toInt() and 0xff }
            "%06o".format(sum).toByteArray().copyInto(h, 148); h[154] = 0; h[155] = ' '.code.toByte()
            o.write(h); o.write(body.toByteArray()); o.write(ByteArray((512 - body.length % 512) % 512))
        }
        o.write(ByteArray(1024))
        return o.toByteArray()
    }

    private fun spec(id: String, f: File, format: String, strip: String, bins: List<Pair<String, String>>) =
        ToolchainSpec(id, "1.0", "pinned", "https://example.invalid/$id", sha(f), format, strip, bins, "test")

    private fun fixture(): Triple<File, File, File> {
        val rootfs = Files.createTempDirectory("rf").toFile()
        val cache = File(rootfs, "var/cache/magk-toolchains").apply { mkdirs() }
        return Triple(rootfs, cache, Files.createTempDirectory("pk").toFile())
    }

    @Test fun `tar_gz zip and single binary packages install, link and clean up`() {
        val (rootfs, cache, tmp) = fixture()
        val tgz = File(tmp, "a.tgz").also { f -> GZIPOutputStream(f.outputStream()).use { it.write(tar(listOf("tool-1.0/bin/tool" to "#!/bin/sh\necho hi\n", "tool-1.0/README" to "r"))) } }
        val zip = File(tmp, "b.zip").also { f -> ZipOutputStream(f.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("pkg/zigx")); z.write("ZIG".toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("pkg/lib/x.zig")); z.write("lib".toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("pkg-1.0.dist-info/METADATA")); z.write("m".toByteArray()); z.closeEntry() } }
        val bin = File(tmp, "c.bin").also { it.writeText("BINARY") }
        val specs = listOf(
            spec("tgz", tgz, "tar.gz", "1", listOf("tool" to "bin/tool")),
            spec("zip", zip, "zip", "pkg", listOf("zigx" to "zigx")),
            spec("bin", bin, "bin", "0", listOf("bn" to "bn")),
        )
        specs.zip(listOf(tgz, zip, bin)).forEach { (s, f) -> f.copyTo(File(cache, ToolchainCatalog.cacheName(s))) }

        val res = ToolchainPreinstaller.installBundled(rootfs, specs)
        assertEquals(emptyList<String>(), res.filter { !it.ok }.map { "${it.id}: ${it.message}" })
        assertEquals(3, res.size)
        assertEquals("#!/bin/sh\necho hi\n", File(rootfs, "opt/magk/toolchains/tgz/bin/tool").readText())
        assertTrue(File(rootfs, "opt/magk/toolchains/zip/lib/x.zig").exists())
        assertFalse(File(rootfs, "opt/magk/toolchains/zip/METADATA").exists())
        assertEquals("/opt/magk/toolchains/tgz/bin/tool", Files.readSymbolicLink(File(rootfs, "opt/magk/bin/tool").toPath()).toString())
        assertTrue(File(rootfs, "opt/magk/toolchains/bin/bn").canExecute())
        assertEquals(setOf("tgz", "zip", "bin"), ToolchainCatalog.installed(rootfs).keys)
        assertTrue(cache.listFiles().isNullOrEmpty())
        assertTrue(ToolchainPreinstaller.installBundled(rootfs, specs).isEmpty())   // nothing left to do
    }

    @Test fun `a package that does not match its pinned checksum is refused`() {
        val (rootfs, cache, tmp) = fixture()
        val bin = File(tmp, "c.bin").also { it.writeText("BINARY") }
        val s = spec("bin", bin, "bin", "0", listOf("bn" to "bn"))
        File(cache, ToolchainCatalog.cacheName(s)).writeText("TAMPERED")
        val r = ToolchainPreinstaller.installBundled(rootfs, listOf(s)).single()
        assertFalse(r.ok); assertTrue(r.message.contains("mismatch"))
        assertFalse(File(rootfs, "opt/magk/toolchains/bin").exists()); assertFalse(File(rootfs, "opt/magk/bin/bn").exists())
    }

    @Test fun `a package missing a declared command is not installed`() {
        val (rootfs, cache, tmp) = fixture()
        val tgz = File(tmp, "a.tgz").also { f -> GZIPOutputStream(f.outputStream()).use { it.write(tar(listOf("x/other" to "o"))) } }
        val s = spec("t", tgz, "tar.gz", "1", listOf("tool" to "tool"))
        tgz.copyTo(File(cache, ToolchainCatalog.cacheName(s)))
        val r = ToolchainPreinstaller.installBundled(rootfs, listOf(s)).single()
        assertFalse(r.ok); assertFalse(File(rootfs, "opt/magk/toolchains/t").exists())
    }
}
