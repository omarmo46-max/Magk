package com.magk.app.sandbox.distro

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.nio.file.Paths

class DistroBackupTest {
    @Test
    fun `backup and restore round trip keeps files, links and exec bit`() {
        val root = Files.createTempDirectory("src").toFile()
        File(root, "usr/bin").mkdirs()
        File(root, "usr/bin/tool").apply { writeText("#!/bin/sh"); setExecutable(true, false) }
        val long = "deep/" + "x".repeat(130) + "/f"
        File(root, long).apply { parentFile.mkdirs(); writeText("long") }
        Files.createSymbolicLink(File(root, "bin").toPath(), Paths.get("usr/bin"))
        Files.createSymbolicLink(File(root, "hostlink").toPath(), Paths.get("/"))
        File(root, "proc/self").mkdirs()
        File(root, "var/magk/workspace").mkdirs(); File(root, "var/magk/workspace/x").writeText("shared")

        val archive = File.createTempFile("backup", ".tar.gz")
        archive.outputStream().use { DistroBackup.backup(root, it) }
        val out = Files.createTempDirectory("dst").toFile()
        DistroBackup.restore(archive, out)

        assertTrue(File(out, "usr/bin/tool").canExecute())
        assertEquals("long", File(out, long).readText())
        assertEquals("usr/bin", Files.readSymbolicLink(File(out, "bin").toPath()).toString())
        assertTrue(Files.isSymbolicLink(File(out, "hostlink").toPath()))
        assertFalse(File(out, "proc/self").exists())
        assertFalse(File(out, "var/magk/workspace/x").exists())
    }
}
