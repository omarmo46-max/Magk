package com.magk.app.sandbox.distro

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class DistroSourcesTest {

    @Test
    fun `debian manifest layer digest and size are parsed`() {
        val manifest = """{"schemaVersion":2,"config":{"digest":"sha256:${"9".repeat(64)}","size":466},""" +
            """"layers":[{"mediaType":"application/vnd.oci.image.layer.v1.tar+gzip","digest":"sha256:${"a".repeat(64)}","size":49770086}]}"""
        val (sha, size) = DistroSources.parseOciLayer(manifest)
        assertEquals("a".repeat(64), sha)
        assertEquals(49770086L, size)
    }

    @Test
    fun `newest ubuntu base arm64 tarball is chosen`() {
        val sums = """
            ${"0".repeat(64)} *ubuntu-base-24.04-base-arm64.tar.gz
            ${"1".repeat(64)} *ubuntu-base-24.04.3-base-arm64.tar.gz
            ${"2".repeat(64)} *ubuntu-base-24.04.3-base-amd64.tar.gz
            ${"3".repeat(64)} *ubuntu-base-24.04.2-base-arm64.tar.gz
        """.trimIndent()
        val (file, sha, version) = DistroSources.pickUbuntuBase(sums)
        assertEquals("ubuntu-base-24.04.3-base-arm64.tar.gz", file)
        assertEquals("1".repeat(64), sha)
        assertEquals("24.04.3", version)
    }

    @Test
    fun `resolve uses the publisher checksum`() {
        val a = DistroSources.resolve(LinuxDistro.UBUNTU) { "${"f".repeat(64)}  ubuntu-base-24.04.1-base-arm64.tar.gz" }
        assertTrue(a.url.endsWith("/ubuntu-base-24.04.1-base-arm64.tar.gz"))
        assertEquals("f".repeat(64), a.sha256)
    }

    @Test
    fun `post install makes apt work under proot and is idempotent`() {
        val root = Files.createTempDirectory("rootfs").toFile()
        java.io.File(root, "etc").mkdirs()
        java.io.File(root, "etc/group").writeText("root:x:0:\n")
        Files.createSymbolicLink(java.io.File(root, "etc/resolv.conf").toPath(), java.nio.file.Paths.get("/run/systemd/resolve/stub-resolv.conf"))
        repeat(2) { DistroPostInstall.apply(root, LinuxDistro.DEBIAN, listOf(3003, 3003, 0)) }
        assertFalse(Files.isSymbolicLink(java.io.File(root, "etc/resolv.conf").toPath()))
        assertTrue(java.io.File(root, "etc/apt/apt.conf.d/99-magk-proot").readText().contains("APT::Sandbox::User \"root\""))
        assertEquals(1, java.io.File(root, "etc/group").readLines().count { it.startsWith("aid_3003:") })
        assertEquals(1, java.io.File(root, "etc/environment").readLines().count { it.startsWith("DEBIAN_FRONTEND") })
        assertEquals("debian", java.io.File(root, DistroPostInstall.MARKER_FILE).readText().trim())
    }
}
