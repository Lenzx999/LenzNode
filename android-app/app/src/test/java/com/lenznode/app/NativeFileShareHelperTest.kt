package com.lenznode.app

import com.lenznode.app.runtime.NativeFileShareHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile

class NativeFileShareHelperTest {

    @Test
    fun `maps native android and legacy paths safely and blocks traversal`() {
        val base = Files.createTempDirectory("lenz-share-path-test").toFile()
        try {
            val appRoot = File(base, "app").apply { mkdirs() }
            val filesDir = File(appRoot, "files").apply { mkdirs() }
            File(appRoot, "usr").mkdirs()
            val workspace = File(appRoot, "home/workspace").apply { mkdirs() }
            val sample = File(workspace, "hello.txt").apply { writeText("halo") }

            val resolvedNative = NativeFileShareHelper.resolveServerPath(
                filesDir,
                "/data/data/com.lenznode.app/home/workspace/hello.txt"
            )
            assertEquals(sample.canonicalPath, resolvedNative.canonicalPath)

            val resolvedHome = NativeFileShareHelper.resolveServerPath(filesDir, "~/workspace/hello.txt")
            assertEquals(sample.canonicalPath, resolvedHome.canonicalPath)

            val resolvedLegacy = NativeFileShareHelper.resolveServerPath(filesDir, "/root/workspace/hello.txt")
            assertEquals(sample.canonicalPath, resolvedLegacy.canonicalPath)

            val sdcardDir = File(base, "sdcard").apply { mkdirs() }
            val sdFile = File(sdcardDir, "Download/doc.pdf").apply {
                parentFile?.mkdirs()
                writeText("pdf")
            }
            val resolvedSd = NativeFileShareHelper.resolveServerPath(
                filesDir,
                "/sdcard/Download/doc.pdf",
                externalStorageDir = sdcardDir
            )
            assertEquals(sdFile.canonicalPath, resolvedSd.canonicalPath)
        } finally {
            base.deleteRecursively()
        }
    }

    @Test(expected = SecurityException::class)
    fun `rejects traversal outside sdcard`() {
        val base = Files.createTempDirectory("lenz-share-sd-traversal-test").toFile()
        try {
            val filesDir = File(base, "app/files").apply { mkdirs() }
            val sdcardDir = File(base, "sdcard").apply { mkdirs() }
            NativeFileShareHelper.resolveServerPath(
                filesDir,
                "/sdcard/../../secret.txt",
                externalStorageDir = sdcardDir
            )
        } finally {
            base.deleteRecursively()
        }
    }

    @Test(expected = SecurityException::class)
    fun `rejects traversal outside app root`() {
        val base = Files.createTempDirectory("lenz-share-traversal-test").toFile()
        try {
            val appRoot = File(base, "app").apply { mkdirs() }
            val filesDir = File(appRoot, "files").apply { mkdirs() }
            NativeFileShareHelper.resolveServerPath(filesDir, "/data/data/com.lenznode.app/../../secret.txt")
        } finally {
            base.deleteRecursively()
        }
    }

    @Test
    fun `prepares file directly and zips directory into shared-exports`() {
        val base = Files.createTempDirectory("lenz-share-zip-test").toFile()
        try {
            val appRoot = File(base, "app").apply { mkdirs() }
            val filesDir = File(appRoot, "files").apply { mkdirs() }
            val cacheDir = File(appRoot, "cache").apply { mkdirs() }
            val projectDir = File(appRoot, "home/workspace/my-app").apply { mkdirs() }
            File(projectDir, "index.js").writeText("console.log(1);")
            File(projectDir, "sub").mkdirs()
            File(projectDir, "sub/readme.md").writeText("# App")

            val (fileTarget, fileMime) = NativeFileShareHelper.prepareSharePayload(
                filesDir,
                cacheDir,
                "/data/data/com.lenznode.app/home/workspace/my-app/index.js"
            )
            assertEquals("index.js", fileTarget.name)
            assertEquals("text/javascript", fileMime)

            val (zipTarget, zipMime) = NativeFileShareHelper.prepareSharePayload(
                filesDir,
                cacheDir,
                "~/workspace/my-app"
            )
            assertEquals("my-app.zip", zipTarget.name)
            assertEquals("application/zip", zipMime)
            assertTrue(zipTarget.exists())

            ZipFile(zipTarget).use { zf ->
                val names = zf.entries().toList().map { it.name }
                assertTrue(names.contains("my-app/index.js"))
                assertTrue(names.contains("my-app/sub/readme.md"))
            }
        } finally {
            base.deleteRecursively()
        }
    }
}
