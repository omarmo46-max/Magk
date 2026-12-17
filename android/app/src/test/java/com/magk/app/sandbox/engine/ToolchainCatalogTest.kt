package com.magk.app.sandbox.engine

import com.magk.app.sandbox.engine.toolchain.ToolchainCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ToolchainCatalogTest {
    private val lock = File("src/main/assets/default_mount/usr/local/share/magk/toolchains.lock")

    @Test fun `shipped catalog is well formed and pins real checksums`() {
        val specs = ToolchainCatalog.parse(lock.readText())
        assertEquals(specs.map { it.id }.toSet().size, specs.size)                         // unique ids
        for (id in listOf("jq", "fd", "uv", "zig", "go", "rustup", "gh", "ruff", "caddy", "yq", "bat")) assertTrue("$id in catalog", specs.any { it.id == id })
        assertTrue(specs.count { it.pinned } >= 20)
        assertEquals(listOf("go", "rustup"), specs.filter { !it.pinned }.map { it.id })   // only these resolve at install time
        for (s in specs.filter { it.pinned }) {
            assertTrue("${s.id}: https url", s.url.startsWith("https://"))
            assertTrue("${s.id}: sha256", Regex("[0-9a-f]{64}").matches(s.sha256))
            assertTrue("${s.id}: has commands", s.bins.isNotEmpty())
        }
        assertEquals(listOf("uv" to "uv", "uvx" to "uvx"), specs.first { it.id == "uv" }.bins)
        assertEquals("ziglang", specs.first { it.id == "zig" }.strip)
        assertTrue(specs.filter { !it.pinned }.all { it.sha256 == "-" })
    }

    @Test fun `installed markers are read from the rootfs`() {
        val root = Files.createTempDirectory("rf").toFile()
        File(root, "opt/magk/toolchains/jq").mkdirs()
        File(root, "opt/magk/toolchains/jq/.magk-installed").writeText("version=1.8.2\nsha256=x\n")
        File(root, "opt/magk/toolchains/half").mkdirs() // no marker: not installed
        assertEquals("1.8.2", ToolchainCatalog.installed(root)["jq"]!!.version)
        assertEquals(1, ToolchainCatalog.installed(root).size)
    }
}
