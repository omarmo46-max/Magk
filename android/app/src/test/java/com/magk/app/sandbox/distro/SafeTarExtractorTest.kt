package com.magk.app.sandbox.distro

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files

/** Builds small tar archives in memory to exercise [SafeTarExtractor]. */
class SafeTarExtractorTest {

    private class TarBuilder {
        private val out = ByteArrayOutputStream()

        fun file(name: String, content: String, mode: Int = 420) = entry(name, '0', content.toByteArray(), mode = mode)
        fun dir(name: String) = entry(name, '5', ByteArray(0), mode = 493)
        fun symlink(name: String, target: String) = entry(name, '2', ByteArray(0), link = target)
        fun hardlink(name: String, target: String) = entry(name, '1', ByteArray(0), link = target)
        fun gnuLongName(name: String, content: String): TarBuilder {
            entry("././@LongLink", 'L', (name + "\u0000").toByteArray())
            return entry(name.take(99), '0', content.toByteArray())
        }
        fun paxPath(name: String, content: String): TarBuilder {
            val rec = "path=$name\n"
            var len = rec.length + 3
            while ("$len $rec".length != len) len = "$len $rec".length
            entry("PaxHeaders/x", 'x', "$len $rec".toByteArray())
            return entry("short-name", '0', content.toByteArray())
        }

        fun entry(name: String, type: Char, data: ByteArray, mode: Int = 420, link: String = ""): TarBuilder {
            val h = ByteArray(512)
            put(h, 0, name.take(100))
            put(h, 100, "%07o".format(mode))
            put(h, 108, "0000000"); put(h, 116, "0000000")
            put(h, 124, "%011o".format(data.size))
            put(h, 136, "00000000000")
            h[156] = type.code.toByte()
            put(h, 157, link)
            put(h, 257, "ustar"); put(h, 263, "00")
            for (i in 148 until 156) h[i] = ' '.code.toByte()
            val sum = h.sumOf { it.toInt() and 0xff }
            put(h, 148, "%06o\u0000 ".format(sum))
            out.write(h)
            out.write(data)
            val pad = (512 - data.size % 512) % 512
            out.write(ByteArray(pad))
            return this
        }

        fun build(): ByteArray { out.write(ByteArray(1024)); return out.toByteArray() }

        private fun put(h: ByteArray, off: Int, s: String) {
            val b = s.toByteArray(); System.arraycopy(b, 0, h, off, b.size)
        }
    }

    private fun extract(tar: ByteArray): Pair<File, SafeTarExtractor> {
        val root = Files.createTempDirectory("tar-test").toFile()
        val ex = SafeTarExtractor(root)
        ex.extract(ByteArrayInputStream(tar))
        return root to ex
    }

    @Test
    fun `regular files, dirs and exec bit`() {
        val (root, _) = extract(TarBuilder().dir("usr/bin").file("usr/bin/tool", "x", mode = 493).file("etc/a", "hello").build())
        assertEquals("hello", File(root, "etc/a").readText())
        assertTrue(File(root, "usr/bin/tool").canExecute())
    }

    @Test
    fun `merged usr symlink is followed inside the root`() {
        val (root, _) = extract(TarBuilder().dir("usr/bin").symlink("bin", "usr/bin").file("bin/sh", "shell").build())
        assertEquals("shell", File(root, "usr/bin/sh").readText())
        assertTrue(Files.isSymbolicLink(File(root, "bin").toPath()))
    }

    @Test
    fun `absolute symlink cannot redirect writes outside the root`() {
        val outside = Files.createTempDirectory("outside").toFile()
        val (root, _) = extract(TarBuilder().symlink("evil", outside.absolutePath).file("evil/pwned", "x").build())
        assertFalse(File(outside, "pwned").exists())
        // Resolved with chroot semantics: lands under <root>/<outside path>.
        assertTrue(File(root, outside.absolutePath.trimStart('/') + "/pwned").exists())
    }

    @Test
    fun `dot-dot traversal entries are skipped`() {
        val (root, ex) = extract(TarBuilder().file("../../escape", "x").file("ok", "y").build())
        assertFalse(File(root.parentFile, "escape").exists())
        assertEquals("y", File(root, "ok").readText())
        assertEquals(1, ex.skipped.size)
    }

    @Test
    fun `gnu long names and pax paths`() {
        val long = "a/" + "b".repeat(120) + "/file.txt"
        val pax = "p/" + "c".repeat(150) + "/x"
        val (root, _) = extract(TarBuilder().gnuLongName(long, "L").paxPath(pax, "P").build())
        assertEquals("L", File(root, long).readText())
        assertEquals("P", File(root, pax).readText())
    }

    @Test
    fun `hard link to a later entry is resolved at the end`() {
        val (root, _) = extract(TarBuilder().hardlink("usr/bin/b", "usr/bin/a").file("usr/bin/a", "same", mode = 493).build())
        assertEquals("same", File(root, "usr/bin/b").readText())
        assertTrue(File(root, "usr/bin/b").canExecute())
    }

    @Test
    fun `symlink entry replaces an existing file`() {
        val (root, _) = extract(TarBuilder().file("etc/resolv.conf", "old").symlink("etc/resolv.conf", "../run/x").build())
        assertTrue(Files.isSymbolicLink(File(root, "etc/resolv.conf").toPath()))
    }
}
