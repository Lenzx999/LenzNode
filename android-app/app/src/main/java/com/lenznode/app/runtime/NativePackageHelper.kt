package com.lenznode.app.runtime

import android.system.Os
import android.system.OsConstants
import com.lenznode.app.BuildConfig
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream

data class DebPackage(
    val name: String,
    val version: String,
    val architecture: String,
    val depends: List<String>,
    val provides: List<String>,
    val filename: String,
    val size: Long,
    val sha256: String,
    val rawStanza: String
)

object NativePackageHelper {

    const val OLD_PREFIX_STR = "/data/data/com.termux/files"
    const val NEW_PREFIX_STR = "/data/data/com.lenznode.app"
    const val TERMUX_REPO = "https://packages.termux.dev/apt/termux-main"
    const val BOOTSTRAP_BASE_URL = "https://github.com/termux/termux-packages/releases/latest/download"

    private val OLD_PREFIX_BYTES = OLD_PREFIX_STR.toByteArray(Charsets.US_ASCII)
    private val NEW_PREFIX_BYTES = NEW_PREFIX_STR.toByteArray(Charsets.US_ASCII)

    init {
        require(OLD_PREFIX_BYTES.size == 27 && NEW_PREFIX_BYTES.size == 27)
    }

    fun relocatePathString(value: String): String {
        return value.replace(OLD_PREFIX_STR, NEW_PREFIX_STR)
    }

    fun relocateBytesInPlace(buf: ByteArray, length: Int = buf.size) {
        val patLen = OLD_PREFIX_BYTES.size
        if (length < patLen) return
        val first = OLD_PREFIX_BYTES[0]
        var i = 0
        val limit = length - patLen
        while (i <= limit) {
            if (buf[i] == first) {
                var matched = true
                var j = 1
                while (j < patLen) {
                    if (buf[i + j] != OLD_PREFIX_BYTES[j]) {
                        matched = false
                        break
                    }
                    j++
                }
                if (matched) {
                    System.arraycopy(NEW_PREFIX_BYTES, 0, buf, i, patLen)
                    i += patLen
                    continue
                }
            }
            i++
        }
    }

    fun copyAndRelocateStream(input: InputStream, output: OutputStream): ByteArray {
        val patLen = OLD_PREFIX_BYTES.size
        val overlap = patLen - 1
        val chunkSize = 64 * 1024
        val buf = ByteArray(overlap + chunkSize)
        var carry = 0
        val headerSample = ByteArray(4)
        var headerCount = 0

        while (true) {
            val read = input.read(buf, carry, chunkSize)
            if (read <= 0) break
            val total = carry + read
            if (headerCount < 4) {
                val needed = minOf(4 - headerCount, read)
                System.arraycopy(buf, carry, headerSample, headerCount, needed)
                headerCount += needed
            }
            relocateBytesInPlace(buf, total)
            if (total > overlap) {
                val flushLen = total - overlap
                output.write(buf, 0, flushLen)
                System.arraycopy(buf, flushLen, buf, 0, overlap)
                carry = overlap
            } else {
                carry = total
            }
        }
        if (carry > 0) {
            relocateBytesInPlace(buf, carry)
            output.write(buf, 0, carry)
        }
        return headerSample.copyOf(headerCount)
    }

    private fun isExecutableHeader(header: ByteArray): Boolean {
        if (header.size >= 4 &&
            header[0] == 0x7F.toByte() &&
            header[1] == 'E'.code.toByte() &&
            header[2] == 'L'.code.toByte() &&
            header[3] == 'F'.code.toByte()
        ) {
            return true
        }
        if (header.size >= 2 && header[0] == '#'.code.toByte() && header[1] == '!'.code.toByte()) {
            return true
        }
        return false
    }

    private fun isExecutablePath(relPath: String): Boolean {
        val norm = relPath.trimStart('/')
        return norm.startsWith("bin/") ||
            norm.startsWith("sbin/") ||
            norm.startsWith("libexec/") ||
            norm.startsWith("lib/apt/") ||
            norm.contains(".so")
    }

    fun applyPosixMode(file: File, executable: Boolean) {
        val mode = if (executable) 493 else 420 // 0755 : 0644
        try {
            Os.chmod(file.absolutePath, mode)
        } catch (_: Throwable) {
            if (executable) file.setExecutable(true, false)
        }
    }

    private fun defaultSymlinkCreator(target: String, linkFile: File) {
        linkFile.parentFile?.mkdirs()
        if (linkFile.exists() || isSymlinkFile(linkFile)) {
            linkFile.delete()
        }
        Os.symlink(target, linkFile.absolutePath)
    }

    fun isSymlinkFile(file: File): Boolean {
        return try {
            val st = Os.lstat(file.absolutePath)
            OsConstants.S_ISLNK(st.st_mode)
        } catch (_: Throwable) {
            false
        }
    }

    fun extractBootstrapZip(
        zipFile: File,
        usrDir: File,
        symlinkCreator: (String, File) -> Unit = ::defaultSymlinkCreator,
        onEntryExtracted: ((Int) -> Unit)? = null
    ): Int {
        usrDir.mkdirs()
        val usrCanon = usrDir.canonicalPath
        val symlinks = mutableListOf<Pair<String, File>>()
        var count = 0

        ZipInputStream(BufferedInputStream(FileInputStream(zipFile), 64 * 1024)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                val rawName = entry.name.replace('\\', '/').trimStart('/')
                if (rawName.isEmpty()) {
                    zis.closeEntry()
                    continue
                }

                val relocatedName = relocatePathString(rawName).trimStart('/')
                if (relocatedName == "SYMLINKS.txt") {
                    val content = zis.bufferedReader(Charsets.UTF_8).readText()
                    for (line in content.lineSequence()) {
                        val trimmed = line.trim()
                        if (trimmed.isEmpty()) continue
                        val sepIdx = trimmed.indexOf('\u2190')
                        if (sepIdx <= 0) continue
                        val target = relocatePathString(trimmed.substring(0, sepIdx))
                        val linkRel = relocatePathString(trimmed.substring(sepIdx + 1)).trimStart('/')
                        val linkFile = File(usrDir, linkRel)
                        if (isInsideDir(usrCanon, linkFile)) {
                            symlinks.add(target to linkFile)
                        }
                    }
                    zis.closeEntry()
                    continue
                }

                val outFile = File(usrDir, relocatedName)
                if (!isInsideDir(usrCanon, outFile)) {
                    throw SecurityException("Entri ZIP tidak valid di luar target: ${entry.name}")
                }

                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    if (outFile.exists() || isSymlinkFile(outFile)) {
                        outFile.delete()
                    }
                    val header = FileOutputStream(outFile).use { fos ->
                        copyAndRelocateStream(zis, fos)
                    }
                    val execFlag = isExecutablePath(relocatedName) || isExecutableHeader(header)
                    applyPosixMode(outFile, execFlag)
                    count++
                    onEntryExtracted?.invoke(count)
                }
                zis.closeEntry()
            }
        }

        for ((target, linkFile) in symlinks) {
            symlinkCreator(target, linkFile)
        }
        return count
    }

    private fun isInsideDir(baseCanon: String, candidate: File): Boolean {
        val candPath = candidate.canonicalPath
        val prefix = if (baseCanon.endsWith(File.separator)) baseCanon else baseCanon + File.separator
        return candPath == baseCanon || candPath.startsWith(prefix)
    }

    fun parseDpkgStatus(statusFile: File): Set<String> {
        if (!statusFile.exists()) return emptySet()
        val installed = linkedSetOf<String>()
        var currentPkg = ""
        var currentProvides = emptyList<String>()
        var isInstalled = false

        fun flush() {
            if (currentPkg.isNotEmpty() && isInstalled) {
                installed.add(currentPkg)
                installed.addAll(currentProvides)
            }
            currentPkg = ""
            currentProvides = emptyList()
            isInstalled = false
        }

        BufferedReader(InputStreamReader(FileInputStream(statusFile), Charsets.UTF_8)).use { reader ->
            var line: String?
            while (reader.readLine().also { line = it } != null) {
                val l = line ?: continue
                if (l.isBlank()) {
                    flush()
                    continue
                }
                when {
                    l.startsWith("Package:") -> currentPkg = l.substringAfter(':').trim()
                    l.startsWith("Status:") -> isInstalled = l.contains("installed")
                    l.startsWith("Provides:") -> currentProvides = splitCommaTokens(l.substringAfter(':'))
                }
            }
            flush()
        }
        return installed
    }

    fun parsePackagesIndex(rawText: String): Map<String, DebPackage> {
        val map = linkedMapOf<String, DebPackage>()
        val stanzas = rawText.split(Regex("\\r?\\n\\r?\\n"))
        for (stanza in stanzas) {
            val trimmed = stanza.trim()
            if (trimmed.isEmpty()) continue
            var name = ""
            var version = ""
            var arch = ""
            var dependsRaw = ""
            var providesRaw = ""
            var filename = ""
            var size = 0L
            var sha256 = ""
            val cleanLines = StringBuilder()

            for (rawLine in trimmed.lineSequence()) {
                val line = relocatePathString(rawLine)
                cleanLines.append(line).append('\n')
                val colonIdx = line.indexOf(':')
                if (colonIdx <= 0 || line.startsWith(" ") || line.startsWith("\t")) continue
                val key = line.substring(0, colonIdx)
                val value = line.substring(colonIdx + 1).trim()
                when (key) {
                    "Package" -> name = value
                    "Version" -> version = value
                    "Architecture" -> arch = value
                    "Depends" -> dependsRaw = value
                    "Provides" -> providesRaw = value
                    "Filename" -> filename = value
                    "Size" -> size = value.toLongOrNull() ?: 0L
                    "SHA256" -> sha256 = value
                }
            }
            if (name.isNotEmpty() && filename.isNotEmpty()) {
                map[name] = DebPackage(
                    name = name,
                    version = version,
                    architecture = arch,
                    depends = splitCommaTokens(dependsRaw),
                    provides = splitCommaTokens(providesRaw),
                    filename = filename,
                    size = size,
                    sha256 = sha256,
                    rawStanza = cleanLines.toString().trimEnd()
                )
            }
        }
        return map
    }

    private fun splitCommaTokens(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        return raw.split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
    }

    private fun stripVersionAndArch(depToken: String): String {
        return depToken
            .substringBefore('(')
            .substringBefore(':')
            .trim()
    }

    fun resolveDependencies(
        targets: List<String>,
        index: Map<String, DebPackage>,
        alreadyInstalled: Set<String>
    ): List<DebPackage> {
        val providesLookup = mutableMapOf<String, DebPackage>()
        for (pkg in index.values) {
            for (p in pkg.provides) {
                val cleanP = stripVersionAndArch(p)
                providesLookup.putIfAbsent(cleanP, pkg)
            }
        }

        val ordered = mutableListOf<DebPackage>()
        val visiting = hashSetOf<String>()
        val visited = hashSetOf<String>()

        fun visit(pkgName: String) {
            if (pkgName in visited || pkgName in alreadyInstalled || pkgName in visiting) return
            val pkg = index[pkgName] ?: providesLookup[pkgName] ?: return
            if (pkg.name in visited || pkg.name in alreadyInstalled || pkg.name in visiting) return
            visiting.add(pkg.name)

            for (depGroup in pkg.depends) {
                val alternatives = depGroup.split('|').map { stripVersionAndArch(it) }.filter { it.isNotEmpty() }
                if (alternatives.any { it in alreadyInstalled || it in visited }) continue
                val chosen = alternatives.firstOrNull { it in index || it in providesLookup } ?: continue
                visit(chosen)
            }

            visiting.remove(pkg.name)
            visited.add(pkg.name)
            ordered.add(pkg)
        }

        for (target in targets) {
            visit(target)
        }
        return ordered
    }

    fun extractArDataMember(debFile: File, outFile: File): String {
        FileInputStream(debFile).use { fis ->
            val magic = ByteArray(8)
            if (fis.read(magic) != 8 || !String(magic, Charsets.US_ASCII).startsWith("!<arch>\n")) {
                throw IllegalStateException("File .deb tidak valid (header ar rusak): ${debFile.name}")
            }
            val hdr = ByteArray(60)
            while (true) {
                var off = 0
                while (off < 60) {
                    val r = fis.read(hdr, off, 60 - off)
                    if (r <= 0) {
                        throw IllegalStateException("Member data.tar tidak ditemukan di ${debFile.name}")
                    }
                    off += r
                }
                val name = String(hdr, 0, 16, Charsets.US_ASCII).trim().trimEnd('/')
                val sizeStr = String(hdr, 48, 10, Charsets.US_ASCII).trim()
                val memberSize = sizeStr.toLongOrNull()
                    ?: throw IllegalStateException("Ukuran ar member tidak valid di ${debFile.name}: $sizeStr")

                if (name.startsWith("data.tar")) {
                    outFile.parentFile?.mkdirs()
                    FileOutputStream(outFile).use { fos ->
                        val buf = ByteArray(32 * 1024)
                        var remaining = memberSize
                        while (remaining > 0) {
                            val toRead = minOf(buf.size.toLong(), remaining).toInt()
                            val r = fis.read(buf, 0, toRead)
                            if (r <= 0) break
                            fos.write(buf, 0, r)
                            remaining -= r
                        }
                    }
                    return name
                } else {
                    var toSkip = memberSize + (memberSize and 1L)
                    val discard = ByteArray(16 * 1024)
                    while (toSkip > 0) {
                        val skipped = fis.skip(toSkip)
                        if (skipped > 0) {
                            toSkip -= skipped
                        } else {
                            val r = fis.read(discard, 0, minOf(discard.size.toLong(), toSkip).toInt())
                            if (r <= 0) break
                            toSkip -= r
                        }
                    }
                }
            }
        }
    }

    fun installPackages(
        targets: List<String>,
        usrDir: File,
        cacheDir: File,
        termuxArch: String,
        onLine: (String) -> Unit,
        onProgress: (Int, String) -> Unit
    ) {
        val statusFile = File(usrDir, "var/lib/dpkg/status")
        val dpkgInfoDir = File(usrDir, "var/lib/dpkg/info").apply { mkdirs() }
        val pkgCacheDir = File(usrDir, "var/lib/lenz-pkg").apply { mkdirs() }
        val debCacheDir = File(cacheDir, "debs").apply { mkdirs() }
        val stageBase = File(usrDir, "tmp/pkg-stage").apply { mkdirs() }
        val tarBin = File(usrDir, "bin/tar")
        if (!tarBin.exists()) {
            throw IllegalStateException("Binary tar tidak ditemukan di ${tarBin.absolutePath}")
        }

        val installed = parseDpkgStatus(statusFile)
        val indexFile = File(pkgCacheDir, "Packages")
        onProgress(45, "Mengunduh daftar paket Termux ($termuxArch)...")
        onLine("Mengunduh indeks Packages.gz ($termuxArch)...")
        val indexUrl = "$TERMUX_REPO/dists/stable/main/binary-$termuxArch/Packages.gz"
        val gzFile = File(pkgCacheDir, "Packages.gz")
        downloadFile(indexUrl, gzFile)
        GZIPInputStream(BufferedInputStream(FileInputStream(gzFile))).use { gzis ->
            FileOutputStream(indexFile).use { fos ->
                gzis.copyTo(fos, 64 * 1024)
            }
        }
        gzFile.delete()

        val index = parsePackagesIndex(indexFile.readText(Charsets.UTF_8))
        val toInstall = resolveDependencies(targets, index, installed)
        if (toInstall.isEmpty()) {
            onLine("Semua paket inti sudah terpasang.")
            onProgress(88, "Paket inti sudah siap.")
            return
        }

        onLine("Memasang ${toInstall.size} paket native Android: ${toInstall.joinToString(", ") { it.name }}")
        val envMap = linkedMapOf(
            "LD_LIBRARY_PATH" to File(usrDir, "lib").absolutePath,
            "PATH" to "${File(usrDir, "bin").absolutePath}:/system/bin:/system/xbin",
            "TMPDIR" to File(usrDir, "tmp").absolutePath
        )

        toInstall.forEachIndexed { idx, pkg ->
            val basePct = 48 + ((idx * 40) / maxOf(1, toInstall.size))
            onProgress(basePct, "Memasang ${pkg.name} (${pkg.version})...")
            onLine("[${idx + 1}/${toInstall.size}] Mengunduh ${pkg.name} ${pkg.version}...")

            val debFile = File(debCacheDir, "${pkg.name}_${pkg.architecture}.deb")
            if (!debFile.exists() || (pkg.size > 0 && debFile.length() != pkg.size)) {
                downloadFile("$TERMUX_REPO/${pkg.filename}", debFile)
            }
            if (pkg.sha256.isNotBlank()) {
                val actualHash = sha256Hex(debFile)
                if (!actualHash.equals(pkg.sha256, ignoreCase = true)) {
                    debFile.delete()
                    throw IllegalStateException("Checksum SHA256 gagal untuk ${pkg.name}: diharapkan ${pkg.sha256}, didapat $actualHash")
                }
            }

            val pkgStage = File(stageBase, pkg.name)
            if (pkgStage.exists()) pkgStage.deleteRecursively()
            pkgStage.mkdirs()

            val dataTarTemp = File(pkgStage, ".data.tar")
            val memberName = extractArDataMember(debFile, dataTarTemp)
            val dataTarFinal = File(pkgStage, memberName)
            if (!dataTarTemp.renameTo(dataTarFinal)) {
                dataTarTemp.copyTo(dataTarFinal, overwrite = true)
                dataTarTemp.delete()
            }

            val extractStage = File(pkgStage, "root").apply { mkdirs() }
            val tarArgs = mutableListOf(tarBin.absolutePath)
            when {
                memberName.endsWith(".xz") -> {
                    tarArgs.add("-xJf")
                }
                memberName.endsWith(".gz") -> {
                    tarArgs.add("-xzf")
                }
                memberName.endsWith(".zst") -> {
                    tarArgs.add("--zstd")
                    tarArgs.add("-xf")
                }
                else -> {
                    tarArgs.add("-xf")
                }
            }
            tarArgs.add(dataTarFinal.absolutePath)
            tarArgs.add("-C")
            tarArgs.add(extractStage.absolutePath)
            tarArgs.add("--no-same-owner")

            val proc = ProcessBuilder(tarArgs).apply {
                directory(usrDir)
                redirectErrorStream(true)
                environment().putAll(envMap)
            }.start()
            val tarOut = proc.inputStream.bufferedReader().readText()
            val rc = proc.waitFor()
            if (rc != 0) {
                throw IllegalStateException("Gagal mengekstrak ${pkg.name} ($memberName, kode $rc): $tarOut")
            }

            val extractedUsr = File(extractStage, "data/data/com.termux/files/usr")
            val installedPaths = mutableListOf<String>()
            if (extractedUsr.exists()) {
                copyRelocatedTree(extractedUsr, usrDir, installedPaths, "")
            }

            val listFile = File(dpkgInfoDir, "${pkg.name}.list")
            listFile.writeText(installedPaths.joinToString("\n") + "\n", Charsets.UTF_8)
            appendDpkgStatus(statusFile, pkg)

            pkgStage.deleteRecursively()
            debFile.delete()
        }
        onProgress(88, "Paket Node.js, Git, OpenSSH & Cloudflare terpasang!")
    }

    private fun copyRelocatedTree(srcDir: File, destDir: File, recorded: MutableList<String>, relPrefix: String) {
        destDir.mkdirs()
        val entries = srcDir.listFiles() ?: return
        for (entry in entries) {
            val rel = if (relPrefix.isEmpty()) entry.name else "$relPrefix/${entry.name}"
            val destEntry = File(destDir, entry.name)
            if (isSymlinkFile(entry)) {
                val rawTarget = Os.readlink(entry.absolutePath)
                val newTarget = relocatePathString(rawTarget)
                defaultSymlinkCreator(newTarget, destEntry)
                recorded.add("$NEW_PREFIX_STR/usr/$rel")
            } else if (entry.isDirectory) {
                copyRelocatedTree(entry, destEntry, recorded, rel)
            } else {
                destEntry.parentFile?.mkdirs()
                if (destEntry.exists() || isSymlinkFile(destEntry)) {
                    destEntry.delete()
                }
                val wasExecutable = try {
                    (Os.lstat(entry.absolutePath).st_mode and 73) != 0 // S_IXUSR|S_IXGRP|S_IXOTH
                } catch (_: Throwable) {
                    entry.canExecute()
                }
                val header = FileInputStream(entry).use { fis ->
                    FileOutputStream(destEntry).use { fos ->
                        copyAndRelocateStream(fis, fos)
                    }
                }
                val execFlag = wasExecutable || isExecutablePath(rel) || isExecutableHeader(header)
                applyPosixMode(destEntry, execFlag)
                recorded.add("$NEW_PREFIX_STR/usr/$rel")
            }
        }
    }

    private fun appendDpkgStatus(statusFile: File, pkg: DebPackage) {
        statusFile.parentFile?.mkdirs()
        val stanza = buildString {
            append("\nPackage: ").append(pkg.name).append('\n')
            append("Status: install ok installed\n")
            if (pkg.architecture.isNotBlank()) append("Architecture: ").append(pkg.architecture).append('\n')
            append("Version: ").append(pkg.version).append('\n')
            if (pkg.provides.isNotEmpty()) append("Provides: ").append(pkg.provides.joinToString(", ")).append('\n')
            if (pkg.depends.isNotEmpty()) append("Depends: ").append(pkg.depends.joinToString(", ")).append('\n')
            append("Description: Installed via LenzNode native runtime\n")
        }
        FileOutputStream(statusFile, true).use { fos ->
            fos.write(stanza.toByteArray(Charsets.UTF_8))
        }
    }

    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { fis ->
            val buf = ByteArray(32 * 1024)
            while (true) {
                val r = fis.read(buf)
                if (r <= 0) break
                digest.update(buf, 0, r)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun downloadFile(
        urlStr: String,
        destFile: File,
        onProgress: ((downloaded: Long, total: Long) -> Unit)? = null
    ) {
        destFile.parentFile?.mkdirs()
        val partFile = File(destFile.parentFile, "${destFile.name}.part")
        if (partFile.exists()) partFile.delete()

        var currentUrl = urlStr
        var connection: HttpURLConnection? = null
        var redirects = 0
        while (redirects < 6) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 20_000
                readTimeout = 45_000
                requestMethod = "GET"
                setRequestProperty("User-Agent", "LenzNode-Android/${BuildConfig.VERSION_NAME}")
            }
            val code = conn.responseCode
            if (code in 301..308) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) break
                currentUrl = URL(URL(currentUrl), loc).toString()
                redirects++
                continue
            }
            connection = conn
            break
        }

        val conn = connection ?: throw IllegalStateException("Koneksi gagal ke $urlStr")
        try {
            val status = conn.responseCode
            if (status !in 200..299) {
                throw IllegalStateException("HTTP $status saat mengunduh $urlStr")
            }
            val totalBytes = conn.contentLengthLong
            var downloaded = 0L
            conn.inputStream.use { input ->
                FileOutputStream(partFile).use { output ->
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        val r = input.read(buf)
                        if (r <= 0) break
                        output.write(buf, 0, r)
                        downloaded += r
                        onProgress?.invoke(downloaded, totalBytes)
                    }
                }
            }
        } catch (e: Exception) {
            if (partFile.exists()) partFile.delete()
            throw e
        } finally {
            conn.disconnect()
        }

        if (destFile.exists()) destFile.delete()
        if (!partFile.renameTo(destFile)) {
            partFile.copyTo(destFile, overwrite = true)
            partFile.delete()
        }
    }
}
