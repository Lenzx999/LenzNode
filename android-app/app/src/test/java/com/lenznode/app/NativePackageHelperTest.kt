package com.lenznode.app

import com.lenznode.app.runtime.NativePackageHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class NativePackageHelperTest {

    @Test
    fun `relocates 27-byte termux prefix across arbitrary stream buffer boundaries`() {
        val raw = ("prefix=/data/data/com.termux/files/usr/lib\u0000" +
            "home=/data/data/com.termux/files/home\u0000").repeat(2000)
        val inputBytes = raw.toByteArray(Charsets.US_ASCII)
        val out = ByteArrayOutputStream()
        NativePackageHelper.copyAndRelocateStream(ByteArrayInputStream(inputBytes), out)
        val resultBytes = out.toByteArray()

        assertEquals(inputBytes.size, resultBytes.size)
        val resultStr = String(resultBytes, Charsets.US_ASCII)
        assertTrue(!resultStr.contains("/data/data/com.termux/files"))
        assertTrue(resultStr.contains("/data/data/com.lenznode.app/usr/lib"))
        assertTrue(resultStr.contains("/data/data/com.lenznode.app/home"))
    }

    @Test
    fun `parses dpkg status, Packages index, and resolves dependencies recursively`() {
        val base = Files.createTempDirectory("lenz-pkg-deps").toFile()
        try {
            val status = File(base, "status").apply {
                writeText(
                    """
                    Package: zlib
                    Status: install ok installed
                    Version: 1.3.1

                    Package: openssl
                    Status: install ok installed
                    Provides: libssl
                    Version: 3.4.0
                    """.trimIndent()
                )
            }
            val installed = NativePackageHelper.parseDpkgStatus(status)
            assertTrue("zlib" in installed)
            assertTrue("libssl" in installed)

            val packagesTxt = """
                Package: libc++
                Version: 27c
                Architecture: aarch64
                Filename: pool/main/libcpp.deb
                Size: 100

                Package: c-ares
                Version: 1.34
                Architecture: aarch64
                Depends: libc++
                Filename: pool/main/cares.deb
                Size: 200

                Package: nodejs-lts
                Version: 24.22.3
                Architecture: aarch64
                Depends: libc++, openssl (>= 3.0), c-ares | libares, zlib
                Filename: pool/main/node.deb
                Size: 300
            """.trimIndent()

            val index = NativePackageHelper.parsePackagesIndex(packagesTxt)
            val plan = NativePackageHelper.resolveDependencies(listOf("nodejs-lts"), index, installed)
            assertEquals(listOf("libc++", "c-ares", "nodejs-lts"), plan.map { it.name })
        } finally {
            base.deleteRecursively()
        }
    }

    @Test
    fun `extracts data tar member from ar archive`() {
        val base = Files.createTempDirectory("lenz-ar-test").toFile()
        try {
            val payload = "DATA_TAR_XZ_CONTENT_12345".toByteArray(Charsets.US_ASCII) // odd length = 25 -> padded 1 byte in ar
            val debFile = File(base, "sample.deb")
            FileOutputStream(debFile).use { fos ->
                fos.write("!<arch>\n".toByteArray(Charsets.US_ASCII))
                val debVer = "2.0\n".toByteArray(Charsets.US_ASCII)
                fos.write(String.format("%-16s%-12s%-6s%-6s%-8s%-10d`\n", "debian-binary", "0", "0", "0", "100644", debVer.size).toByteArray(Charsets.US_ASCII))
                fos.write(debVer)
                fos.write(String.format("%-16s%-12s%-6s%-6s%-8s%-10d`\n", "data.tar.xz", "0", "0", "0", "100644", payload.size).toByteArray(Charsets.US_ASCII))
                fos.write(payload)
                if (payload.size % 2 == 1) fos.write('\n'.code)
            }
            val outTar = File(base, "out.tar")
            val memberName = NativePackageHelper.extractArDataMember(debFile, outTar)
            assertEquals("data.tar.xz", memberName)
            assertEquals("DATA_TAR_XZ_CONTENT_12345", outTar.readText(Charsets.US_ASCII))
        } finally {
            base.deleteRecursively()
        }
    }

    @Test
    fun `extracts bootstrap zip relocating prefix and capturing symlinks`() {
        val base = Files.createTempDirectory("lenz-bootstrap-zip").toFile()
        try {
            val zipFile = File(base, "bootstrap.zip")
            ZipOutputStream(FileOutputStream(zipFile)).use { zos ->
                zos.putNextEntry(ZipEntry("bin/hello.sh"))
                zos.write("#!/data/data/com.termux/files/usr/bin/sh\necho hi\n".toByteArray(Charsets.UTF_8))
                zos.closeEntry()

                zos.putNextEntry(ZipEntry("SYMLINKS.txt"))
                zos.write("/data/data/com.termux/files/usr/bin/hello.sh\u2190bin/hi\n".toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }

            val usrDir = File(base, "usr")
            val capturedLinks = mutableListOf<Pair<String, String>>()
            val count = NativePackageHelper.extractBootstrapZip(zipFile, usrDir, symlinkCreator = { target, linkFile ->
                capturedLinks.add(target to linkFile.name)
            })

            assertEquals(1, count)
            val script = File(usrDir, "bin/hello.sh").readText(Charsets.UTF_8)
            assertTrue(script.startsWith("#!/data/data/com.lenznode.app/usr/bin/sh"))
            assertEquals(listOf("/data/data/com.lenznode.app/usr/bin/hello.sh" to "hi"), capturedLinks)
        } finally {
            base.deleteRecursively()
        }
    }
}
