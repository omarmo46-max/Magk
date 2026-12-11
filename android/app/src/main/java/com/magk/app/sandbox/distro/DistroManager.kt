package com.magk.app.sandbox.distro

import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import kotlin.coroutines.coroutineContext

/** Progress of a distribution download + install. */
sealed class DistroInstallProgress {
    object Resolving : DistroInstallProgress()
    /** [fraction] is null when the server does not send a length. */
    data class Downloading(val bytes: Long, val total: Long, val fraction: Float?) : DistroInstallProgress()
    object Verifying : DistroInstallProgress()
    data class Extracting(val entries: Int) : DistroInstallProgress()
    object Finalizing : DistroInstallProgress()
}

/**
 * Installs, removes and selects the Linux distribution the sandbox runs.
 *
 * Design rules (so the existing Alpine sandbox is never put at risk):
 *  - Alpine keeps its original directory (`alpine-rootfs`) and stays the
 *    default; nothing here ever deletes it.
 *  - A downloaded distribution is extracted into `<dir>.staging` and only
 *    renamed into place once verified, extracted and post-installed, so an
 *    interrupted install can never leave a half-written rootfs that looks
 *    installed.
 *  - The active distribution is read once at process start
 *    ([resolveActiveAtStartup]); switching takes effect after a restart, so a
 *    running shell never has its root swapped from under it.
 */
class DistroManager private constructor(private val context: Context) {

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val mutex = Mutex()

    fun dirOf(distro: LinuxDistro): File = File(context.filesDir, distro.dirName)

    fun isInstalled(distro: LinuxDistro): Boolean = isInstalledDir(dirOf(distro))

    /** Distribution selected for the next start (may differ from the running one). */
    val selected: LinuxDistro
        get() = LinuxDistro.fromId(prefs.getString(KEY_ACTIVE, null)) ?: LinuxDistro.DEFAULT

    /** Distribution the sandbox is running right now (fixed for this process). */
    val running: LinuxDistro get() = resolveActiveAtStartup(context)

    /** Expose shared storage (/storage/emulated/0) at /sdcard inside the guest. */
    var exposeSharedStorage: Boolean
        get() = prefs.getBoolean(KEY_SDCARD, false)
        set(value) { prefs.edit().putBoolean(KEY_SDCARD, value).apply() }

    fun select(distro: LinuxDistro) {
        require(distro.bundled || isInstalled(distro)) { "${distro.displayName} is not installed" }
        prefs.edit().putString(KEY_ACTIVE, distro.id).commit()
        Log.i(TAG, "selected ${distro.id} (takes effect on next start)")
    }

    fun sizeOf(distro: LinuxDistro): Long {
        val dir = dirOf(distro)
        if (!dir.exists()) return 0L
        return dir.walkTopDown().onEnter { !java.nio.file.Files.isSymbolicLink(it.toPath()) }
            .filter { it.isFile }.sumOf { it.length() }
    }

    /** Downloads, verifies and installs [distro]. Safe to call again to repair or update it. */
    suspend fun install(distro: LinuxDistro, onProgress: (DistroInstallProgress) -> Unit = {}) =
        withContext(Dispatchers.IO) {
            require(!distro.bundled) { "${distro.displayName} ships with the app" }
            check(distro != running) { "Switch to another distribution before reinstalling the running one" }
            mutex.withLock {
                val staging = File(context.filesDir, distro.dirName + ".staging")
                staging.deleteRecursively()
                try {
                    downloadAndExtract(distro, staging, onProgress)
                    onProgress(DistroInstallProgress.Finalizing)
                    prepareLayout(staging)
                    val target = dirOf(distro)
                    target.deleteRecursively()
                    if (!staging.renameTo(target)) throw IOException("could not move ${staging.name} into place")
                    Log.i(TAG, "installed ${distro.id} at $target")
                } catch (t: Throwable) {
                    staging.deleteRecursively()
                    throw t
                }
            }
        }

    /**
     * Downloads [distro] and extracts it straight into [target] (which the
     * caller owns). Used by RootfsManager when the running distribution is
     * reinstalled; it writes its own `.arch` marker afterwards.
     */
    suspend fun downloadAndExtract(distro: LinuxDistro, target: File, onProgress: (DistroInstallProgress) -> Unit) {
        onProgress(DistroInstallProgress.Resolving)
        val artifact = DistroSources.resolve(distro)
        Log.i(TAG, "${distro.id}: ${artifact.version} from ${artifact.url}")
        val tarball = File(context.cacheDir, "${distro.id}-rootfs.tar.gz")
        try {
            download(artifact, tarball, onProgress)
            coroutineContext.ensureActive()
            target.mkdirs()
            val extractor = SafeTarExtractor(target)
            var lastReported = 0
            val ctx = coroutineContext
            GZIPInputStream(tarball.inputStream().buffered(256 * 1024)).use { gz ->
                extractor.extract(gz) {
                    if (extractor.entriesWritten - lastReported >= 200) {
                        lastReported = extractor.entriesWritten
                        onProgress(DistroInstallProgress.Extracting(lastReported))
                    }
                    !ctx.isActiveSafe()
                }
            }
            if (extractor.skipped.isNotEmpty()) Log.i(TAG, "${distro.id}: skipped ${extractor.skipped.size} entries (devices/fifos)")
            DistroPostInstall.apply(target, distro, DistroPostInstall.currentGids())
        } finally {
            tarball.delete()
        }
    }

    private suspend fun download(artifact: RootfsArtifact, out: File, onProgress: (DistroInstallProgress) -> Unit) {
        val conn = DistroSources.openConnection(artifact.url)
        try {
            if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode} downloading ${artifact.url}")
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: artifact.sizeBytes
            val md = MessageDigest.getInstance("SHA-256")
            var bytes = 0L
            var lastPct = -1
            conn.inputStream.use { input ->
                out.outputStream().use { output ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = input.read(buf)
                        if (n < 0) break
                        md.update(buf, 0, n)
                        output.write(buf, 0, n)
                        bytes += n
                        val pct = if (total > 0) (bytes * 100 / total).toInt() else (bytes shr 20).toInt()
                        if (pct != lastPct) {
                            lastPct = pct
                            onProgress(DistroInstallProgress.Downloading(bytes, total, if (total > 0) bytes.toFloat() / total else null))
                        }
                    }
                }
            }
            onProgress(DistroInstallProgress.Verifying)
            if (artifact.sizeBytes > 0 && bytes != artifact.sizeBytes) {
                throw IOException("download size mismatch: got $bytes, expected ${artifact.sizeBytes}")
            }
            val hex = md.digest().joinToString("") { "%02x".format(it) }
            if (!hex.equals(artifact.sha256, ignoreCase = true)) {
                throw SecurityException("SHA-256 mismatch for ${artifact.url} (got $hex, expected ${artifact.sha256})")
            }
        } finally {
            conn.disconnect()
        }
    }

    /** Same layout RootfsManager creates for Alpine, plus the install marker. */
    private fun prepareLayout(dir: File) {
        for (sub in MAGK_SUBDIRS) File(dir, "var/magk/$sub").mkdirs()
        File(dir, "opt/bin").mkdirs()
        File(dir, ARCH_MARKER).writeText(ARCH)
    }

    // ── backups (like proot-distro backup / restore) ─────────────────────

    data class Backup(val file: File, val distro: LinuxDistro, val createdAt: Long, val sizeBytes: Long)

    private val backupDir: File get() = File(context.filesDir, "distro-backups").apply { mkdirs() }

    fun listBackups(): List<Backup> =
        backupDir.listFiles { f -> f.name.endsWith(".tar.gz") }.orEmpty().mapNotNull { f ->
            val id = f.name.substringBefore('-')
            val distro = LinuxDistro.fromId(id) ?: return@mapNotNull null
            Backup(f, distro, f.lastModified(), f.length())
        }.sortedByDescending { it.createdAt }

    /** Archives [distro]'s rootfs. Works for the running one too (best taken while idle). */
    suspend fun backup(distro: LinuxDistro): Backup = withContext(Dispatchers.IO) {
        mutex.withLock {
            check(distro.bundled || isInstalled(distro)) { "${distro.displayName} is not installed" }
            val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date())
            val part = File(backupDir, "${distro.id}-$stamp.tar.gz.part")
            val ctx = coroutineContext
            try {
                part.outputStream().use { DistroBackup.backup(dirOf(distro), it) { !ctx.isActiveSafe() } }
                val done = File(backupDir, part.name.removeSuffix(".part"))
                if (!part.renameTo(done)) throw IOException("could not finalize backup")
                Backup(done, distro, done.lastModified(), done.length())
            } catch (t: Throwable) {
                part.delete(); throw t
            }
        }
    }

    /** Replaces [backup]'s distribution with the archived state. Not allowed for the running one. */
    suspend fun restore(backup: Backup) = withContext(Dispatchers.IO) {
        val distro = backup.distro
        check(distro != running) { "Switch to another distribution before restoring ${distro.displayName}" }
        mutex.withLock {
            val staging = File(context.filesDir, distro.dirName + ".staging")
            staging.deleteRecursively()
            val ctx = coroutineContext
            try {
                DistroBackup.restore(backup.file, staging) { !ctx.isActiveSafe() }
                prepareLayout(staging)
                val target = dirOf(distro)
                target.deleteRecursively()
                if (!staging.renameTo(target)) throw IOException("could not move restored rootfs into place")
            } catch (t: Throwable) {
                staging.deleteRecursively(); throw t
            }
        }
    }

    fun deleteBackup(backup: Backup) { backup.file.delete() }

    /** Removes a downloaded distribution. Alpine and the running distribution cannot be removed. */
    suspend fun remove(distro: LinuxDistro) = withContext(Dispatchers.IO) {
        require(!distro.bundled) { "${distro.displayName} ships with the app and cannot be removed" }
        check(distro != running) { "Switch to another distribution before removing the running one" }
        mutex.withLock {
            if (selected == distro) prefs.edit().putString(KEY_ACTIVE, LinuxDistro.DEFAULT.id).commit()
            dirOf(distro).deleteRecursively()
            File(context.filesDir, distro.dirName + ".staging").deleteRecursively()
        }
    }

    /** Relaunches the app so a newly selected distribution becomes the sandbox root. */
    fun restartApp() {
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        context.startActivity(intent)
        Runtime.getRuntime().exit(0)
    }

    companion object {
        private const val TAG = "DistroManager"
        private const val PREFS = "linux_distro"
        private const val KEY_ACTIVE = "active"
        private const val KEY_SDCARD = "expose_sdcard"
        internal const val ARCH = "aarch64"
        internal const val ARCH_MARKER = ".arch"

        /** Mirrors the /var/magk subdirectories RootfsManager pre-creates for Alpine. */
        val MAGK_SUBDIRS = listOf("attachments", "offloads", "workspace", "skills", "memory", "shared", "mounts")

        @Volatile private var startupDistro: LinuxDistro? = null
        @Volatile private var instance: DistroManager? = null

        fun getInstance(context: Context): DistroManager =
            instance ?: synchronized(this) {
                instance ?: DistroManager(context.applicationContext).also { instance = it }
            }

        internal fun isInstalledDir(dir: File): Boolean {
            val marker = File(dir, ARCH_MARKER)
            return dir.isDirectory && marker.isFile && marker.readText().trim() == ARCH
        }

        /**
         * The distribution this process runs, decided once. Falls back to
         * Alpine whenever the selected one is not fully installed, so a broken
         * or removed download can never leave the app without a sandbox.
         */
        fun resolveActiveAtStartup(context: Context): LinuxDistro {
            startupDistro?.let { return it }
            synchronized(this) {
                startupDistro?.let { return it }
                val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                val wanted = LinuxDistro.fromId(prefs.getString(KEY_ACTIVE, null)) ?: LinuxDistro.DEFAULT
                val chosen = if (wanted.bundled || isInstalledDir(File(context.applicationContext.filesDir, wanted.dirName))) {
                    wanted
                } else {
                    Log.w(TAG, "${wanted.id} selected but not installed; using ${LinuxDistro.DEFAULT.id}")
                    LinuxDistro.DEFAULT
                }
                startupDistro = chosen
                return chosen
            }
        }

        fun exposeSharedStorage(context: Context): Boolean =
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_SDCARD, false)
    }
}

private fun kotlin.coroutines.CoroutineContext.isActiveSafe(): Boolean =
    this[kotlinx.coroutines.Job]?.isActive ?: true
