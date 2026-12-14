package com.magk.app.sandbox.distro

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption

/**
 * Tar extractor for full distribution root filesystems (Debian / Ubuntu).
 *
 * The existing extractor in RootfsManager is tuned for the small Alpine
 * minirootfs and is left exactly as it is. Full distributions need more:
 *  - GNU long names / long link names (`L` / `K`) and PAX headers (`x`), which
 *    Debian and Ubuntu tarballs use for paths longer than 100 bytes;
 *  - chroot semantics: every path is resolved *inside* [root], following
 *    symlinks the way the guest kernel would (absolute targets restart at
 *    [root]). Merged-/usr layouts (`/bin -> usr/bin`) therefore work, and no
 *    entry, crafted or accidental, can ever write outside [root];
 *  - hard links copied (Android's /data refuses cross-directory hard links for
 *    app uids; PRoot's --link2symlink takes over at runtime);
 *  - device nodes and FIFOs skipped (the host /dev is bind-mounted).
 *
 * Pure JVM: no Android APIs, so it is unit-testable on the host.
 */
class SafeTarExtractor(private val root: File) {

    private val rootPath: Path = root.toPath().toAbsolutePath().normalize()

    /** Number of regular files, directories, symlinks and hard links written. */
    var entriesWritten: Int = 0
        private set

    /** Entries skipped (devices, fifos, unsafe names). Logged by callers. */
    val skipped = mutableListOf<String>()

    /** Hard links whose target appeared later in the archive; retried at the end. */
    private val pendingHardLinks = mutableListOf<Pair<String, String>>()

    fun extract(input: InputStream, isCancelled: () -> Boolean = { false }) {
        Files.createDirectories(rootPath)
        val header = ByteArray(BLOCK)
        var longName: String? = null
        var longLink: String? = null
        var paxPath: String? = null
        var paxLink: String? = null
        var paxSize: Long? = null

        while (true) {
            if (isCancelled()) throw InterruptedException("extraction cancelled")
            if (readFully(input, header) < BLOCK) break
            if (header.all { it == 0.toByte() }) break
            if (!checksumOk(header)) throw IOException("corrupt tar header (bad checksum)")

            val type = header[156].toInt().toChar()
            val size = paxSize ?: parseNumeric(header, 124, 12)
            val name = paxPath ?: longName ?: ustarName(header)
            val link = paxLink ?: longLink ?: cString(header, 157, 100)
            val mode = parseNumeric(header, 100, 8).toInt()

            when (type) {
                'L' -> { longName = readString(input, size); continue }
                'K' -> { longLink = readString(input, size); continue }
                'x' -> {
                    val pax = parsePax(readString(input, size))
                    paxPath = pax["path"]; paxLink = pax["linkpath"]; paxSize = pax["size"]?.toLongOrNull()
                    continue
                }
                'g' -> { skipData(input, size); continue }
            }
            longName = null; longLink = null; paxPath = null; paxLink = null; paxSize = null

            val rel = sanitize(name)
            if (rel == null) {
                skipped += name
                skipData(input, if (type == '0' || type == '\u0000' || type == '7') size else 0)
                continue
            }

            when (type) {
                '0', '\u0000', '7' -> { writeFile(rel, input, size, mode); skipPadding(input, size) }
                '5' -> { val dir = resolve(rel); Files.createDirectories(dir); applyDirMode(dir.toFile()); entriesWritten++ }
                '2' -> { writeSymlink(rel, link) }
                '1' -> { if (!writeHardLink(rel, link)) pendingHardLinks += rel to link }
                '3', '4', '6' -> skipped += rel
                else -> { skipped += rel; skipData(input, size) }
            }
        }
        for ((rel, link) in pendingHardLinks) if (!writeHardLink(rel, link)) skipped += "$rel (hardlink to missing $link)"
    }

    // ── writers ──────────────────────────────────────────────────────────

    private fun writeFile(rel: String, input: InputStream, size: Long, mode: Int) {
        val target = resolveParentThenName(rel)
        Files.createDirectories(target.parent)
        if (Files.isSymbolicLink(target) || (Files.exists(target, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS))) {
            Files.delete(target)
        }
        Files.newOutputStream(target).use { out ->
            var remaining = size
            val buf = ByteArray(64 * 1024)
            while (remaining > 0) {
                val n = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                if (n < 0) throw IOException("truncated tar: $rel")
                out.write(buf, 0, n)
                remaining -= n
            }
        }
        applyFileMode(target.toFile(), mode)
        entriesWritten++
    }

    private fun writeSymlink(rel: String, linkTarget: String) {
        val target = resolveParentThenName(rel)
        Files.createDirectories(target.parent)
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            if (Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) File(target.toString()).deleteRecursively() else Files.delete(target)
        }
        // The link text is stored verbatim: it is only ever followed by the
        // guest (under PRoot) or by [resolve], both of which confine it to root.
        Files.createSymbolicLink(target, Paths.get(linkTarget))
        entriesWritten++
    }

    private fun writeHardLink(rel: String, linkName: String): Boolean {
        val srcRel = sanitize(linkName) ?: return false
        val src = resolveParentThenName(srcRel)
        if (!Files.exists(src, LinkOption.NOFOLLOW_LINKS)) return false
        val dst = resolveParentThenName(rel)
        Files.createDirectories(dst.parent)
        Files.copy(src, dst, LinkOption.NOFOLLOW_LINKS, StandardCopyOption.REPLACE_EXISTING)
        if (!Files.isSymbolicLink(dst) && src.toFile().canExecute()) dst.toFile().setExecutable(true, false)
        entriesWritten++
        return true
    }

    // ── path handling ────────────────────────────────────────────────────

    /** Normalizes an archive path to a root-relative one, or null if it is empty / unusable. */
    internal fun sanitize(raw: String): String? {
        val parts = ArrayList<String>()
        for (p in raw.replace('\\', '/').split('/')) {
            when (p) {
                "", "." -> Unit
                ".." -> if (parts.isEmpty()) return null else parts.removeAt(parts.size - 1)
                else -> parts += p
            }
        }
        return if (parts.isEmpty()) null else parts.joinToString("/")
    }

    /** Resolves the parent with chroot semantics, keeping the last component unresolved. */
    private fun resolveParentThenName(rel: String): Path {
        val idx = rel.lastIndexOf('/')
        val parent = if (idx < 0) rootPath else resolve(rel.substring(0, idx))
        return parent.resolve(rel.substring(idx + 1))
    }

    /** Resolves [rel] inside [root], following symlinks as the guest kernel would. */
    internal fun resolve(rel: String): Path {
        var current = rootPath
        val queue = ArrayDeque(rel.split('/').filter { it.isNotEmpty() && it != "." })
        var hops = 0
        while (queue.isNotEmpty()) {
            val part = queue.removeFirst()
            if (part == "..") { if (current != rootPath) current = current.parent; continue }
            val next = current.resolve(part)
            if (Files.isSymbolicLink(next)) {
                if (++hops > MAX_SYMLINK_HOPS) throw IOException("too many symlink levels resolving $rel")
                val text = Files.readSymbolicLink(next).toString()
                val linkParts = text.split('/').filter { it.isNotEmpty() && it != "." }
                if (text.startsWith("/")) current = rootPath
                for (i in linkParts.indices.reversed()) queue.addFirst(linkParts[i])
                continue
            }
            current = next
        }
        check(current.startsWith(rootPath)) { "escaped rootfs: $rel" }
        return current
    }

    // ── tar primitives ───────────────────────────────────────────────────

    private fun ustarName(h: ByteArray): String {
        val name = cString(h, 0, 100)
        val magic = cString(h, 257, 6)
        val prefix = if (magic.startsWith("ustar")) cString(h, 345, 155) else ""
        return if (prefix.isNotEmpty()) "$prefix/$name" else name
    }

    private fun readString(input: InputStream, size: Long): String {
        require(size in 0..MAX_META) { "tar metadata entry too large: $size" }
        val buf = ByteArray(size.toInt())
        if (readFully(input, buf) < buf.size) throw IOException("truncated tar metadata")
        skipPadding(input, size)
        return String(buf, StandardCharsets.UTF_8).trimEnd('\u0000', '\n')
    }

    private fun skipData(input: InputStream, size: Long) {
        if (size <= 0) return
        skipFully(input, (size + BLOCK - 1) / BLOCK * BLOCK)
    }

    private fun skipPadding(input: InputStream, size: Long) {
        val r = (size % BLOCK).toInt()
        if (r != 0) skipFully(input, (BLOCK - r).toLong())
    }

    private fun applyFileMode(f: File, mode: Int) {
        f.setReadable(true, mode and 0b000_100_100 == 0)
        f.setWritable(true, true)
        if (mode and 0b001_001_001 != 0) f.setExecutable(true, false)
    }

    private fun applyDirMode(f: File) {
        f.setReadable(true, false); f.setExecutable(true, false); f.setWritable(true, true)
    }

    companion object {
        private const val BLOCK = 512
        private const val MAX_META = 1L shl 20
        private const val MAX_SYMLINK_HOPS = 40

        internal fun parsePax(text: String): Map<String, String> {
            val out = HashMap<String, String>()
            for (line in text.split('\n')) {
                val sp = line.indexOf(' ')
                val eq = line.indexOf('=')
                if (sp < 0 || eq < sp) continue
                out[line.substring(sp + 1, eq)] = line.substring(eq + 1)
            }
            return out
        }

        internal fun cString(h: ByteArray, off: Int, len: Int): String {
            var end = off
            while (end < off + len && h[end] != 0.toByte()) end++
            return String(h, off, end - off, StandardCharsets.UTF_8)
        }

        /** Octal, or GNU base-256 when the high bit of the first byte is set. */
        internal fun parseNumeric(h: ByteArray, off: Int, len: Int): Long {
            if (h[off].toInt() and 0x80 != 0) {
                var v = (h[off].toLong() and 0x7f)
                for (i in off + 1 until off + len) v = (v shl 8) or (h[i].toLong() and 0xff)
                return v
            }
            val s = cString(h, off, len).trim()
            return if (s.isEmpty()) 0 else s.toLong(8)
        }

        private fun checksumOk(h: ByteArray): Boolean {
            val stored = cString(h, 148, 8).trim().toLongOrNull(8) ?: return false
            var unsigned = 0L
            for (i in h.indices) unsigned += if (i in 148 until 156) 32 else (h[i].toLong() and 0xff)
            return unsigned == stored
        }

        private fun readFully(input: InputStream, buf: ByteArray): Int {
            var off = 0
            while (off < buf.size) { val n = input.read(buf, off, buf.size - off); if (n < 0) break; off += n }
            return off
        }

        private fun skipFully(input: InputStream, count: Long) {
            var remaining = count
            val buf = ByteArray(8192)
            while (remaining > 0) {
                val n = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                if (n < 0) throw IOException("truncated tar")
                remaining -= n
            }
        }
    }
}
