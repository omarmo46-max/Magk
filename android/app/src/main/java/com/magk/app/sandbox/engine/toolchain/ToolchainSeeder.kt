package com.magk.app.sandbox.engine.toolchain

import android.content.Context
import android.util.Log
import java.io.File

/**
 * Copies toolchain packages bundled in the APK (the .pkg files under assets/toolchains, added
 * with `-Pmagk.bundleToolchains=jq,uv,...`, see android/app/build.gradle.kts)
 * into the guest download cache, so `magk-toolchain install` works with no
 * internet. The installer still verifies each package against the pinned SHA-256.
 * With nothing bundled (the default) this does nothing.
 */
object ToolchainSeeder {
    private const val TAG = "ToolchainSeeder"
    const val ASSET_DIR = "toolchains"
    const val GUEST_CACHE = "var/cache/magk-toolchains"

    @Volatile private var started = false

    /** Installs the seeded packages into the rootfs off the main path; shells need not wait for it. */
    private fun installInBackground(rootfs: File) {
        if (started) return
        started = true
        Thread({
            try {
                val specs = ToolchainCatalog.load(rootfs)
                val results = ToolchainPreinstaller.installBundled(rootfs, specs)
                results.forEach { Log.i(TAG, "preinstall ${it.id}: ${if (it.ok) "ok" else "FAILED"} (${it.message})") }
            } catch (t: Throwable) {
                Log.w(TAG, "toolchain preinstall failed: ${t.message}")
            }
        }, "toolchain-preinstall").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
    }

    fun seed(context: Context, rootfs: File) {
        try {
            val names = context.assets.list(ASSET_DIR)?.filter { it.endsWith(".pkg") } ?: return
            if (names.isEmpty()) return
            val cache = File(rootfs, GUEST_CACHE).apply { mkdirs() }
            for (n in names) {
                val dest = File(cache, n)
                if (dest.exists()) continue
                val tmp = File(cache, "$n.part")
                context.assets.open("$ASSET_DIR/$n").use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
                tmp.renameTo(dest)
            }
            Log.i(TAG, "seeded ${names.size} bundled toolchain package(s)")
            installInBackground(rootfs)
        } catch (t: Throwable) {
            Log.w(TAG, "toolchain seeding skipped: ${t.message}")
        }
    }
}
