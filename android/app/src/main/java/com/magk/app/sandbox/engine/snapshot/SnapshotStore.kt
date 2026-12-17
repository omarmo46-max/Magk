package com.magk.app.sandbox.engine.snapshot

import java.io.File
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermission
import java.security.MessageDigest

data class SnapshotInfo(
    val id: String,
    val name: String,
    val createdAt: Long,
    val files: Int,
    val bytes: Long,
    val auto: Boolean,
    val note: String = "",
    /** Entries that could not be read and are NOT in this snapshot (0 = complete). See [SnapshotStore.skippedEntries]. */
    val skipped: Int = 0,
)

data class RollbackReport(
    val restoredFiles: Int,
    val deletedEntries: Int,
    val recreatedDirs: Int,
    val restoredBytes: Long,
    val elapsedMs: Long,
    val errors: List<String>,
    /** Entries that could not be read while scanning; they were neither compared nor restored. Also listed in [errors]. */
    val skipped: Int = 0,
)

data class ChangeSummary(val added: Int, val modified: Int, val removed: Int) {
    val total: Int get() = added + modified + removed
}

/**
 * Layered snapshots of the sandbox root filesystem.
 *
 * Structure (the "copy-on-write" idea expressed without kernel support):
 *  - READ-ONLY BASE: a content-addressed object store (`objects/ab/<sha256>`).
 *    A file's content is stored once, however many snapshots contain it, and
 *    objects are never modified after they are written.
 *  - WRITE LAYER: the live rootfs directory the shells use, untouched and at
 *    full native speed (no per-I/O overhead).
 *  - A snapshot is only a small manifest (path, mode, size, mtime, hash).
 *    Taking one copies just the objects not yet in the store; rolling back
 *    removes what was added, and restores only what differs from the manifest —
 *    so an undo after a bad `apk upgrade` touches the changed files, not the
 *    whole tree.
 *
 * Android's /data refuses hardlinks across directories, so objects are real
 * copies; deduplication keeps each snapshot's extra cost proportional to what
 * actually changed.
 *
 * Paths in [excludes] (relative to the rootfs, no leading slash) are never
 * scanned, stored, deleted or restored — bind-mount targets and pseudo
 * filesystems must stay as they are.
 *
 * Nothing in here must run while a shell is using the rootfs; the app applies
 * rollbacks at boot (see SnapshotService).
 */
class SnapshotStore(
    private val root: File,
    private val live: File,
    private val excludes: List<String> = DEFAULT_EXCLUDES,
) {
    private val objects = File(root, "objects")
    private val snaps = File(root, "snapshots")

    /**
     * One lock per store directory, shared by every [SnapshotStore] instance on it (the app creates a new
     * instance per call). Without it a `delete`/`pruneAuto` (which garbage-collects) running during a
     * `create` could remove objects that the new, not yet published, manifest is about to reference.
     */
    private val lock: Any = locks.computeIfAbsent(root.absoluteFile.path) { Any() }

    // ---- public API --------------------------------------------------------

    fun list(): List<SnapshotInfo> =
        snaps.listFiles()?.mapNotNull { readMeta(it) }?.sortedByDescending { it.createdAt } ?: emptyList()

    fun create(name: String, auto: Boolean = false, note: String = "", onProgress: (Int) -> Unit = {}): SnapshotInfo =
        synchronized(lock) { createLocked(name, auto, note, onProgress) }

    private fun createLocked(name: String, auto: Boolean, note: String, onProgress: (Int) -> Unit): SnapshotInfo {
        objects.mkdirs(); snaps.mkdirs()
        val id = newId()
        val tmpDir = File(snaps, "$id.tmp").apply { mkdirs() }
        val cache = loadHashCache()
        val skips = Skips()
        var files = 0
        var bytes = 0L
        var seen = 0
        val manifest = File(tmpDir, MANIFEST).bufferedWriter()
        try {
            scan(skips) { entry ->
                when (entry) {
                    is Entry.Dir -> manifest.appendLine("D\t${entry.mode}\t${esc(entry.path)}")
                    is Entry.Link -> manifest.appendLine("L\t${esc(entry.target)}\t${esc(entry.path)}")
                    is Entry.File -> {
                        val src = File(live, entry.path)
                        val cached = cache[entry.path]
                        val sha = if (cached != null && cached.size == entry.size && cached.mtime == entry.mtime && objectFile(cached.sha).exists()) {
                            cached.sha
                        } else {
                            // One file that vanished or cannot be read must not discard the whole snapshot,
                            // but it must not be silently missing either: it is counted and listed.
                            try { storeObject(src) } catch (e: IOException) {
                                skips.add(entry.path, e.javaClass.simpleName); return@scan
                            } catch (e: SecurityException) {
                                skips.add(entry.path, e.javaClass.simpleName); return@scan
                            }
                        }
                        manifest.appendLine("F\t${entry.mode}\t${entry.size}\t${entry.mtime}\t$sha\t${esc(entry.path)}")
                        files++; bytes += entry.size
                    }
                }
                if (++seen % 500 == 0) onProgress(seen)
            }
        } catch (t: Throwable) {
            runCatching { manifest.close() }
            tmpDir.deleteRecursively()
            throw t
        }
        manifest.close()
        val info = SnapshotInfo(id, name.ifBlank { id }, System.currentTimeMillis(), files, bytes, auto, note, skips.count)
        if (skips.count > 0) File(tmpDir, SKIPPED).writeText(skips.lines.joinToString("\n") + "\n")
        writeMeta(tmpDir, info)
        if (!tmpDir.renameTo(File(snaps, id))) { tmpDir.deleteRecursively(); throw IOException("could not finalize snapshot $id") }
        onProgress(seen)
        return info
    }

    /** What changed in the live rootfs since [id] (no modification). */
    fun changesSince(id: String): ChangeSummary {
        val m = readManifest(id)
        var added = 0; var modified = 0
        val present = HashSet<String>()
        scan(null) { e ->
            present.add(e.path)
            val old = m[e.path]
            if (old == null) added++ else if (differs(old, e)) modified++
        }
        val removed = m.keys.count { it !in present && !isExcluded(it) }
        return ChangeSummary(added, modified, removed)
    }

    /** Restores the live rootfs to snapshot [id]. */
    fun rollback(id: String): RollbackReport = synchronized(lock) { rollbackLocked(id) }

    private fun rollbackLocked(id: String): RollbackReport {
        val t0 = System.nanoTime()
        val m = readManifest(id)
        val errors = ArrayList<String>()
        var deleted = 0; var restored = 0; var dirs = 0; var bytes = 0L

        // 1. everything present now that the snapshot does not have (or has with another type)
        val current = HashMap<String, Entry>()
        val skips = Skips()
        scan(skips) { current[it.path] = it }
        // Anything that could not be read now was neither compared nor restored: say so instead of
        // reporting a clean rollback that quietly left those paths as they were.
        skips.lines.forEach { errors.add("not scanned: $it") }
        if (skips.count > skips.lines.size) errors.add("not scanned: ${skips.count - skips.lines.size} more entries")
        val doomed = current.values.filter { cur ->
            val old = m[cur.path]
            old == null || kindOf(old) != kindOf(cur)
        }.map { it.path }.sortedByDescending { it.length }
        for (p in doomed) {
            if (deletePath(File(live, p))) deleted++ else errors.add("cannot delete $p")
        }

        // 2. restore what is missing or different, parents before children
        val dirModes = ArrayList<Pair<File, Int>>()
        for ((path, old) in m.entries.sortedBy { it.key }) {
            if (isExcluded(path) && old !is Entry.Dir) continue
            val target = File(live, path)
            try {
                when (old) {
                    is Entry.Dir -> {
                        if (!target.isDirectory) { target.mkdirs(); dirs++ }
                        makeWritable(target)
                        dirModes.add(target to old.mode)
                    }
                    is Entry.Link -> {
                        val nowTarget = runCatching { Files.readSymbolicLink(target.toPath()).toString() }.getOrNull()
                        if (nowTarget != old.target) {
                            deletePath(target)
                            ensureParentWritable(target)
                            Files.createSymbolicLink(target.toPath(), java.nio.file.Paths.get(old.target))
                            restored++
                        }
                    }
                    is Entry.File -> {
                        val cur = current[path]
                        val same = cur is Entry.File && cur.size == old.size && cur.mtime == old.mtime && cur.mode == old.mode && target.exists()
                        if (!same) {
                            restoreFile(target, old)
                            restored++; bytes += old.size
                        }
                    }
                }
            } catch (t: Throwable) {
                errors.add("$path: ${t.javaClass.simpleName}: ${t.message}")
            }
        }
        // 3. final directory permissions, deepest first (so read-only dirs do not block earlier steps)
        for ((dir, mode) in dirModes.sortedByDescending { it.first.path.length }) runCatching { setMode(dir, mode) }

        return RollbackReport(restored, deleted, dirs, bytes, (System.nanoTime() - t0) / 1_000_000, errors, skips.count)
    }

    fun delete(id: String) = synchronized(lock) {
        File(snaps, id).deleteRecursively()
        gc()
        Unit
    }

    /** Deletes objects no remaining snapshot references. Returns bytes freed. */
    fun gc(): Long = synchronized(lock) {
        val referenced = HashSet<String>()
        snaps.listFiles()?.forEach { d ->
            val mf = File(d, MANIFEST)
            if (mf.exists()) mf.forEachLine { line ->
                if (line.startsWith("F\t")) referenced.add(line.split('\t')[4])
            }
        }
        var freed = 0L
        objects.listFiles()?.forEach { shard ->
            shard.listFiles()?.forEach { o ->
                if (o.name !in referenced) { freed += o.length(); o.delete() }
            }
            if (shard.list().isNullOrEmpty()) shard.delete()
        }
        freed
    }

    /** Keeps the newest [keep] automatic snapshots, deletes older ones. */
    fun pruneAuto(keep: Int) = synchronized(lock) {
        list().filter { it.auto }.drop(keep).forEach { File(snaps, it.id).deleteRecursively() }
        gc()
        Unit
    }

    /** Paths (with the reason) that [create] could not read for snapshot [id]; empty when it is complete. */
    fun skippedEntries(id: String): List<String> {
        val f = File(File(snaps, id), SKIPPED)
        return if (f.isFile) f.readLines().filter { it.isNotBlank() } else emptyList()
    }

    fun storeBytes(): Long = objects.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    // ---- scanning ----------------------------------------------------------

    /** Collects entries a scan could not read: the full count, and the first [MAX_SKIP_LINES] as text. */
    private class Skips {
        var count = 0
        val lines = ArrayList<String>()
        fun add(path: String, reason: String) { count++; if (lines.size < MAX_SKIP_LINES) lines.add("$path ($reason)") }
    }

    private sealed class Entry(val path: String) {
        class Dir(path: String, val mode: Int) : Entry(path)
        class Link(path: String, val target: String) : Entry(path)
        class File(path: String, val mode: Int, val size: Long, val mtime: Long, val sha: String = "") : Entry(path)
    }

    private fun kindOf(e: Entry) = when (e) { is Entry.Dir -> 'D'; is Entry.Link -> 'L'; is Entry.File -> 'F' }

    private fun differs(old: Entry, cur: Entry): Boolean {
        if (kindOf(old) != kindOf(cur)) return true
        return when (old) {
            is Entry.Dir -> false
            is Entry.Link -> old.target != (cur as Entry.Link).target
            is Entry.File -> { val c = cur as Entry.File; old.size != c.size || old.mtime != c.mtime || old.mode != c.mode }
        }
    }

    private fun isExcluded(rel: String) = excludes.any { rel == it || rel.startsWith("$it/") }

    /**
     * Walks [live] without following symlinks, in a stable order.
     *
     * Whatever cannot be read is recorded in [skips] (never silently dropped). A directory the guest made
     * unreadable to the app (`chmod 000`) is opened temporarily: it is ours, so its owner bits are raised,
     * the subtree is walked, and the original mode is put back — and the mode stored for it is the original.
     */
    private fun scan(skips: Skips?, sink: (Entry) -> Unit) {
        val base = live.toPath()
        val modeOverride = HashMap<Path, Int>()
        val visitor = object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (dir == base) return FileVisitResult.CONTINUE
                val rel = base.relativize(dir).toString()
                sink(Entry.Dir(rel, modeOverride[dir] ?: modeOf(dir)))
                return if (isExcluded(rel)) FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                val rel = base.relativize(file).toString()
                if (isExcluded(rel)) return FileVisitResult.CONTINUE
                when {
                    attrs.isSymbolicLink -> {
                        val target = try { Files.readSymbolicLink(file).toString() } catch (e: IOException) { null }
                        if (target == null) skips?.add(rel, "unreadable symlink") else sink(Entry.Link(rel, target))
                    }
                    attrs.isRegularFile -> sink(Entry.File(rel, modeOf(file), attrs.size(), attrs.lastModifiedTime().toMillis()))
                    else -> {} // sockets, fifos, devices: not part of a snapshot
                }
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                val rel = base.relativize(file).toString()
                if (rel.isEmpty() || isExcluded(rel)) return FileVisitResult.CONTINUE
                if (exc is AccessDeniedException && file !in modeOverride && Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS)) {
                    val original = modeOf(file)
                    if (runCatching { setMode(file.toFile(), original or 0b111_000_000) }.isSuccess) {
                        modeOverride[file] = original
                        try { Files.walkFileTree(file, this) } finally {
                            runCatching { setMode(file.toFile(), original) }
                            modeOverride.remove(file)
                        }
                        return FileVisitResult.CONTINUE
                    }
                }
                skips?.add(rel, exc.javaClass.simpleName)
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult = FileVisitResult.CONTINUE
        }
        Files.walkFileTree(base, visitor)
    }

    // ---- objects -----------------------------------------------------------

    private fun objectFile(sha: String) = File(File(objects, sha.take(2)), sha)

    /** Copies [src] into the store, returning the SHA-256 of exactly the bytes copied. */
    private fun storeObject(src: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        val tmp = File(objects, ".tmp-${System.nanoTime()}")
        try {
            src.inputStream().use { i -> tmp.outputStream().use { o ->
                val buf = ByteArray(64 * 1024)
                while (true) { val n = i.read(buf); if (n < 0) break; md.update(buf, 0, n); o.write(buf, 0, n) }
            } }
        } catch (t: Throwable) { tmp.delete(); throw t }
        val sha = md.digest().joinToString("") { "%02x".format(it) }
        val dest = objectFile(sha)
        if (dest.exists()) { tmp.delete() } else {
            dest.parentFile.mkdirs()
            Files.move(tmp.toPath(), dest.toPath(), StandardCopyOption.ATOMIC_MOVE)
            dest.setReadOnly()
        }
        return sha
    }

    private fun restoreFile(target: File, e: Entry.File) {
        val obj = objectFile(e.sha)
        if (!obj.exists()) throw IOException("object ${e.sha.take(12)} missing from store")
        target.parentFile?.mkdirs()
        ensureParentWritable(target)
        if (target.exists()) { makeWritable(target) }
        val tmp = File(target.parentFile, ".magk-restore-${System.nanoTime()}")
        obj.inputStream().use { i -> tmp.outputStream().use { o -> i.copyTo(o, 64 * 1024) } }
        tmp.setLastModified(e.mtime)
        setMode(tmp, e.mode)
        Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    // ---- manifest ----------------------------------------------------------

    private fun readManifest(id: String): Map<String, Entry> {
        val f = File(File(snaps, id), MANIFEST)
        if (!f.exists()) throw IOException("snapshot $id not found")
        val out = HashMap<String, Entry>()
        f.forEachLine { line ->
            val p = line.split('\t')
            when (p[0]) {
                "D" -> out[unesc(p[2])] = Entry.Dir(unesc(p[2]), p[1].toInt())
                "L" -> out[unesc(p[2])] = Entry.Link(unesc(p[2]), unesc(p[1]))
                "F" -> out[unesc(p[5])] = Entry.File(unesc(p[5]), p[1].toInt(), p[2].toLong(), p[3].toLong(), p[4])
            }
        }
        return out
    }

    private class Cached(val size: Long, val mtime: Long, val sha: String)

    /** path -> last known (size, mtime, sha), taken from the newest snapshot, to skip rehashing unchanged files. */
    private fun loadHashCache(): Map<String, Cached> {
        val newest = list().firstOrNull() ?: return emptyMap()
        val out = HashMap<String, Cached>()
        File(File(snaps, newest.id), MANIFEST).forEachLine { line ->
            if (line.startsWith("F\t")) {
                val p = line.split('\t')
                out[unesc(p[5])] = Cached(p[2].toLong(), p[3].toLong(), p[4])
            }
        }
        return out
    }

    private fun writeMeta(dir: File, i: SnapshotInfo) {
        File(dir, META).writeText(
            "id=${i.id}\nname=${i.name.replace('\n', ' ')}\ncreated=${i.createdAt}\nfiles=${i.files}\nbytes=${i.bytes}\nauto=${if (i.auto) 1 else 0}\nnote=${i.note.replace('\n', ' ')}\nskipped=${i.skipped}\n",
        )
    }

    private fun readMeta(dir: File): SnapshotInfo? {
        if (dir.name.endsWith(".tmp")) return null
        val f = File(dir, META)
        if (!f.exists()) return null
        val m = f.readLines().mapNotNull { l -> l.indexOf('=').takeIf { it > 0 }?.let { l.substring(0, it) to l.substring(it + 1) } }.toMap()
        return runCatching {
            SnapshotInfo(m["id"]!!, m["name"] ?: dir.name, m["created"]!!.toLong(), m["files"]!!.toInt(), m["bytes"]!!.toLong(), m["auto"] == "1", m["note"] ?: "", m["skipped"]?.toIntOrNull() ?: 0)
        }.getOrNull()
    }

    // ---- filesystem helpers ------------------------------------------------

    private fun modeOf(p: Path): Int = try {
        permsToMode(Files.getPosixFilePermissions(p, LinkOption.NOFOLLOW_LINKS))
    } catch (_: Throwable) { 0b110_100_100 }

    private fun setMode(f: File, mode: Int) {
        Files.setPosixFilePermissions(f.toPath(), modeToPerms(mode))
    }

    private fun makeWritable(f: File) {
        runCatching { if (!Files.isSymbolicLink(f.toPath())) setMode(f, modeOf(f.toPath()) or 0b110_000_000 or (if (f.isDirectory) 0b001_000_000 else 0)) }
    }

    private fun ensureParentWritable(f: File) { f.parentFile?.let { makeWritable(it) } }

    /** Deletes a file or a whole subtree; read-only directories (git pack dirs, 0555) are unlocked first. */
    private fun deletePath(f: File): Boolean {
        val p = f.toPath()
        if (!Files.exists(p, LinkOption.NOFOLLOW_LINKS)) return true
        if (Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) {
            makeWritable(f)
            f.listFiles()?.forEach { deletePath(it) }
        }
        return try {
            Files.delete(p); true
        } catch (_: AccessDeniedException) {
            ensureParentWritable(f)
            runCatching { Files.delete(p) }.isSuccess
        } catch (_: Throwable) { false }
    }

    private var idCounter = 0
    private fun newId(): String = "s%013d%02d".format(System.currentTimeMillis(), idCounter++ % 100)

    private fun esc(s: String) = s.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n")
    private fun unesc(s: String): String {
        if (!s.contains('\\')) return s
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (s[i + 1]) { 't' -> sb.append('\t'); 'n' -> sb.append('\n'); '\\' -> sb.append('\\'); else -> sb.append(s[i + 1]) }
                i += 2
            } else { sb.append(c); i++ }
        }
        return sb.toString()
    }

    companion object {
        private const val MANIFEST = "manifest.tsv"
        private const val META = "meta"
        private const val SKIPPED = "skipped.txt"
        private val locks = java.util.concurrent.ConcurrentHashMap<String, Any>()
        private const val MAX_SKIP_LINES = 200

        /** Never captured or touched: pseudo filesystems, bind-mount targets, scratch space. */
        val DEFAULT_EXCLUDES = listOf("proc", "sys", "dev", "tmp", "run", "var/magk")

        fun permsToMode(perms: Set<PosixFilePermission>): Int {
            var m = 0
            for (p in perms) m = m or when (p) {
                PosixFilePermission.OWNER_READ -> 0b100_000_000; PosixFilePermission.OWNER_WRITE -> 0b010_000_000; PosixFilePermission.OWNER_EXECUTE -> 0b001_000_000
                PosixFilePermission.GROUP_READ -> 0b000_100_000; PosixFilePermission.GROUP_WRITE -> 0b000_010_000; PosixFilePermission.GROUP_EXECUTE -> 0b000_001_000
                PosixFilePermission.OTHERS_READ -> 0b000_000_100; PosixFilePermission.OTHERS_WRITE -> 0b000_000_010; PosixFilePermission.OTHERS_EXECUTE -> 0b000_000_001
            }
            return m
        }

        fun modeToPerms(mode: Int): Set<PosixFilePermission> {
            val s = HashSet<PosixFilePermission>()
            if (mode and 0b100_000_000 != 0) s += PosixFilePermission.OWNER_READ
            if (mode and 0b010_000_000 != 0) s += PosixFilePermission.OWNER_WRITE
            if (mode and 0b001_000_000 != 0) s += PosixFilePermission.OWNER_EXECUTE
            if (mode and 0b000_100_000 != 0) s += PosixFilePermission.GROUP_READ
            if (mode and 0b000_010_000 != 0) s += PosixFilePermission.GROUP_WRITE
            if (mode and 0b000_001_000 != 0) s += PosixFilePermission.GROUP_EXECUTE
            if (mode and 0b000_000_100 != 0) s += PosixFilePermission.OTHERS_READ
            if (mode and 0b000_000_010 != 0) s += PosixFilePermission.OTHERS_WRITE
            if (mode and 0b000_000_001 != 0) s += PosixFilePermission.OTHERS_EXECUTE
            return s
        }
    }
}
