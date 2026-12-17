package com.magk.app.sandbox.engine

import com.magk.app.sandbox.engine.snapshot.SnapshotStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.nio.file.Paths

class SnapshotStoreTest {
    private fun fixture(): Triple<SnapshotStore, File, File> {
        val root = Files.createTempDirectory("sn").toFile(); val live = Files.createTempDirectory("live").toFile()
        return Triple(SnapshotStore(root, live), root, live)
    }
    private fun File.w(p: String, c: String) = File(this, p).apply { parentFile.mkdirs(); writeText(c) }

    @Test fun `rollback restores modified deleted and removed-new entries but never excluded paths`() {
        val (store, _, live) = fixture()
        live.w("etc/passwd", "root"); live.w("usr/bin/tool", "#!/bin/sh\n").setExecutable(true); live.w("root/notes.txt", "hello")
        live.w("var/magk/memory/keep", "DO NOT TOUCH"); live.w("tmp/x", "tmp")
        Files.createSymbolicLink(File(live, "bin_link").toPath(), Paths.get("usr/bin/tool"))
        File(live, "root/emptydir").mkdirs()
        val base = store.create("base")
        assertEquals(3, base.files)

        live.w("etc/passwd", "HACKED"); File(live, "usr/bin/tool").delete(); live.w("root/new_file", "x")
        File(live, "root/emptydir").deleteRecursively()
        File(live, "bin_link").delete(); Files.createSymbolicLink(File(live, "bin_link").toPath(), Paths.get("/evil"))
        live.w("newdir/a/b/c", "deep"); live.w("var/magk/memory/keep", "CHANGED-BY-USER"); live.w("tmp/y", "t2")
        val ch = store.changesSince(base.id)
        assertTrue(ch.added >= 2 && ch.modified >= 1 && ch.removed >= 2)

        val rep = store.rollback(base.id)
        assertEquals(emptyList<String>(), rep.errors)
        assertEquals("root", File(live, "etc/passwd").readText())
        assertTrue(File(live, "usr/bin/tool").canExecute())
        assertFalse(File(live, "root/new_file").exists()); assertFalse(File(live, "newdir").exists())
        assertTrue(File(live, "root/emptydir").isDirectory)
        assertEquals("usr/bin/tool", Files.readSymbolicLink(File(live, "bin_link").toPath()).toString())
        assertEquals("CHANGED-BY-USER", File(live, "var/magk/memory/keep").readText()); assertTrue(File(live, "tmp/y").exists())
        assertEquals(0, store.changesSince(base.id).total)
    }

    @Test fun `read-only directories do not block rollback and keep their mode`() {
        val (store, _, live) = fixture()
        live.w("ro/f", "ro-data"); File(live, "ro").setWritable(false)
        try {
            val base = store.create("b")
            File(live, "ro").setWritable(true); File(live, "ro/f").delete(); File(live, "ro").deleteRecursively()
            assertEquals(emptyList<String>(), store.rollback(base.id).errors)
            assertEquals("ro-data", File(live, "ro/f").readText())
            assertTrue(Files.getPosixFilePermissions(File(live, "ro").toPath()).none { it.name.endsWith("WRITE") })
        } finally { File(live, "ro").setWritable(true) }
    }

    @Test fun `snapshots deduplicate content and gc frees only unreferenced objects`() {
        val (store, _, live) = fixture()
        live.w("a", "one"); val base = store.create("base")
        val size = store.storeBytes()
        store.create("again")
        assertEquals(size, store.storeBytes())
        live.w("a", "version two"); val s2 = store.create("v2", auto = true)
        assertEquals(3, store.list().size)
        store.rollback(base.id); assertEquals("one", File(live, "a").readText())
        store.rollback(s2.id); assertEquals("version two", File(live, "a").readText())
        store.delete(s2.id)
        assertEquals(emptyList<String>(), store.rollback(base.id).errors)
        store.list().filter { it.id != base.id }.forEach { store.delete(it.id) }
        assertTrue(store.storeBytes() <= size)
    }

    @Test fun `pruneAuto keeps the newest automatic snapshots only`() {
        val (store, _, live) = fixture()
        live.w("a", "1")
        repeat(4) { store.create("auto$it", auto = true) }
        val manual = store.create("manual")
        store.pruneAuto(2)
        val left = store.list()
        assertEquals(2, left.count { it.auto }); assertTrue(left.any { it.id == manual.id })
    }
}
