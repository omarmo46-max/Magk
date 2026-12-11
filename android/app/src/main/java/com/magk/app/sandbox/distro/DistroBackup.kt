package com.magk.app.sandbox.distro

import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Backup / restore of a distribution rootfs as a `.tar.gz`, like
 * `proot-distro backup` / `restore`.
 *
 * Writes POSIX tar with PAX headers for long paths, keeps symlinks as symlinks
 * (never follows them, so a link to `/` cannot pull the host into the archive)
 * and the exec bit. Restore goes through [SafeTarExtractor], so an archive
 * can never write outside its target. Pure JVM; unit-tested on the host.
 */
object DistroBackup {

    /** Directories under the rootfs that are runtime state, not user data. */
    private val SKIP_TOP = setOf("proc", "sys", "dev", "tmp", "run", "sdcard", "var/magk")

    fun backup(root: File, out: OutputStream, isCancelled: () -> Boolean = { false }): Int {
        val rootPath = root.toPath().toAbsolutePath().normalize()
        var count = 0
        GZIPOutputStream(out, 256 * 1024).use { gz ->
            val w = TarWriter(gz)
            Files.walk(rootPath).use { stream ->
                for (p in stream) {
                    if (isCancelled()) throw InterruptedException("backup cancelled")
                    if (p == rootPath) continue
                    val rel = rootPath.relativize(p).toString().replace(File.separatorChar, '/')
                    if (SKIP_TOP.any { rel == it || rel.startsWith("$it/") }) continue
                    when {
                        Files.isSymbolicLink(p) -> w.symlink(rel, Files.readSymbolicLink(p).toString())
                        Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS) -> w.dir(rel)
                        Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS) -> w.file(rel, p)
                        else -> continue // sockets, fifos
                    }
                    count++
                }
            }
            w.finish()
        }
        return count
    }

    fun restore(archive: File, target: File, isCancelled: () -> Boolean = { false }): Int {
        val ex = SafeTarExtractor(target)
        GZIPInputStream(archive.inputStream().buffered(256 * 1024)).use { ex.extract(it, isCancelled) }
        for (d in SKIP_TOP) File(target, d).mkdirs()
        return ex.entriesWritten
    }

    /** Minimal POSIX (ustar + PAX) tar writer. */
    internal class TarWriter(private val out: OutputStream) {
        fun dir(name: String) = header("$name/", '5', 0, 493, "")
        fun symlink(name: String, target: String) = header(name, '2', 0, 511, target)
        fun file(name: String, path: Path) {
            val size = Files.size(path)
            header(name, '0', size, if (path.toFile().canExecute()) 493 else 420, "")
            var written = 0L
            Files.newInputStream(path).use { input ->
                val buf = ByteArray(64 * 1024)
                while (written < size) {
                    val n = input.read(buf, 0, minOf(buf.size.toLong(), size - written).toInt())
                    if (n < 0) throw IOException("file shrank while backing up: $name")
                    out.write(buf, 0, n); written += n
                }
            }
            pad(size)
        }

        fun finish() { out.write(ByteArray(1024)); out.flush() }

        private fun header(name: String, type: Char, size: Long, mode: Int, link: String) {
            val nameBytes = name.toByteArray(StandardCharsets.UTF_8)
            val linkBytes = link.toByteArray(StandardCharsets.UTF_8)
            if (nameBytes.size > 100 || linkBytes.size > 100) {
                val pax = StringBuilder()
                if (nameBytes.size > 100) pax.append(record("path", name))
                if (linkBytes.size > 100) pax.append(record("linkpath", link))
                val data = pax.toString().toByteArray(StandardCharsets.UTF_8)
                raw("PaxHeaders/entry", 'x', data.size.toLong(), 420, "")
                out.write(data); pad(data.size.toLong())
            }
            raw(name, type, size, mode, link)
        }

        private fun raw(name: String, type: Char, size: Long, mode: Int, link: String) {
            val h = ByteArray(512)
            put(h, 0, 100, name)
            put(h, 100, 8, "%07o".format(mode))
            put(h, 108, 8, "0000000"); put(h, 116, 8, "0000000")
            put(h, 124, 12, "%011o".format(size))
            put(h, 136, 12, "%011o".format(System.currentTimeMillis() / 1000))
            h[156] = type.code.toByte()
            put(h, 157, 100, link)
            put(h, 257, 6, "ustar"); put(h, 263, 2, "00")
            for (i in 148 until 156) h[i] = ' '.code.toByte()
            put(h, 148, 8, "%06o\u0000 ".format(h.sumOf { it.toInt() and 0xff }))
            out.write(h)
        }

        private fun pad(size: Long) { val r = (size % 512).toInt(); if (r != 0) out.write(ByteArray(512 - r)) }

        private fun put(h: ByteArray, off: Int, len: Int, s: String) {
            val b = s.toByteArray(StandardCharsets.UTF_8)
            System.arraycopy(b, 0, h, off, minOf(b.size, len))
        }

        private fun record(key: String, value: String): String {
            val body = " $key=$value\n"
            var len = body.toByteArray(StandardCharsets.UTF_8).size + 1
            while (("$len$body").toByteArray(StandardCharsets.UTF_8).size != len) len = ("$len$body").toByteArray(StandardCharsets.UTF_8).size
            return "$len$body"
        }
    }
}
