package com.lenznode.app.runtime

import android.content.Context
import android.content.res.AssetManager
import android.os.Build
import com.lenznode.app.BuildConfig
import com.lenznode.app.model.AbiHelper
import com.lenznode.app.model.ProgressParser
import com.lenznode.app.model.ProgressUpdate
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

class RootfsManager(private val context: Context) {

    val filesDir: File = context.filesDir
    val runtimeRoot: File = filesDir.parentFile ?: filesDir
    val usrDir: File = File(runtimeRoot, "usr")
    val homeDir: File = File(runtimeRoot, "home")
    val tmpDir: File = File(usrDir, "tmp")
    val appDir: File = File(homeDir, "LenzNode")
    val workspaceDir: File = File(homeDir, "workspace")
    val nativeLibDir: String = context.applicationInfo.nativeLibraryDir
    val bootstrapDir: File = File(filesDir, "bootstrap")
    val bundleDir: File = File(filesDir, "lenznode-bundle")
    val cacheDir: File = File(filesDir, "cache")
    val logsDir: File = File(appDir, "logs")
    val legacyRootfsDir: File = File(filesDir, "rootfs")

    private val bootstrapMarker: File
        get() = File(usrDir, ".lenznode_bootstrapped")

    private val readyMarker: File
        get() = File(homeDir, ".lenznode-ready")

    private val panelEntry: File
        get() = File(appDir, "panel/server.js")

    private val bashBinary: File
        get() = File(usrDir, "bin/bash")

    private val nodeBinary: File
        get() = File(usrDir, "bin/node")

    private val sshdBinary: File
        get() = File(usrDir, "bin/sshd")

    private val cloudflaredBinary: File
        get() = File(usrDir, "bin/cloudflared")

    private val bundleVersionFile: File
        get() = File(bundleDir, ".bundle_version")

    fun resolvePrimaryAbi(): String = AbiHelper.resolvePrimaryAbi(Build.SUPPORTED_ABIS ?: emptyArray())

    fun resolveLinuxArch(): String = AbiHelper.resolveLinuxArch(resolvePrimaryAbi())

    fun resolveTermuxArch(): String = AbiHelper.resolveTermuxArch(resolvePrimaryAbi())

    fun isBootstrapped(): Boolean {
        return (bootstrapMarker.exists() || readyMarker.exists()) &&
            bashBinary.exists() &&
            nodeBinary.exists() &&
            cloudflaredBinary.exists() &&
            panelEntry.exists()
    }

    fun ensureDirectories() {
        listOf(bootstrapDir, bundleDir, usrDir, homeDir, tmpDir, cacheDir, appDir, workspaceDir, logsDir).forEach { dir ->
            if (!dir.exists()) {
                dir.mkdirs()
            }
        }
        try {
            android.system.Os.chmod(tmpDir.absolutePath, 511) // 0777
        } catch (_: Throwable) {
        }
    }

    fun extractAssetsIfNeeded(force: Boolean = false) {
        ensureDirectories()
        copyAssetTree(context.assets, "bootstrap", bootstrapDir)
        bootstrapDir.listFiles()?.forEach { file ->
            if (file.name.endsWith(".sh") || file.name.endsWith(".js")) {
                file.setExecutable(true, false)
            }
        }

        @Suppress("DEPRECATION")
        val lastUpdateTime = try {
            context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
        } catch (_: Exception) {
            0L
        }
        val currentVersion = "${BuildConfig.VERSION_NAME}-${BuildConfig.VERSION_CODE}-$lastUpdateTime"
        val installedVersion = if (bundleVersionFile.exists()) bundleVersionFile.readText().trim() else ""
        val bundlePanel = File(bundleDir, "panel/server.js")

        if (force || installedVersion != currentVersion || !bundlePanel.exists()) {
            if (bundleDir.exists()) {
                bundleDir.deleteRecursively()
            }
            bundleDir.mkdirs()

            val hasEncryptedBundle = try {
                context.assets.list("")?.contains("lenznode-bundle.dat") == true
            } catch (_: Exception) {
                false
            }

            if (hasEncryptedBundle) {
                BundleCrypto.verifyPackageName(context.packageName)
                val key = BundleCrypto.deriveKey(context.packageName)
                context.assets.open("lenznode-bundle.dat").use { encryptedStream ->
                    val count = BundleCrypto.extractXorZip(encryptedStream, bundleDir, key)
                    if (count <= 0 || !bundlePanel.exists()) {
                        throw IllegalStateException("Ekstraksi lenznode-bundle.dat gagal atau tidak lengkap.")
                    }
                }
            } else {
                copyAssetTree(context.assets, "lenznode-bundle", bundleDir)
            }
            bundleVersionFile.writeText(currentVersion)
        }
    }

    fun clearBootstrap() {
        cleanupOrphanedProcesses()
        if (usrDir.exists()) usrDir.deleteRecursively()
        if (appDir.exists()) appDir.deleteRecursively()
        if (readyMarker.exists()) readyMarker.delete()
        if (legacyRootfsDir.exists()) legacyRootfsDir.deleteRecursively()
        val oldTmp = File(filesDir, "tmp")
        if (oldTmp.exists()) oldTmp.deleteRecursively()
        ensureDirectories()
    }

    private fun ensureBootstrapExtracted(
        termuxArch: String,
        onLine: (String) -> Unit,
        onProgress: (ProgressUpdate) -> Unit
    ) {
        val tarBin = File(usrDir, "bin/tar")
        val statusFile = File(usrDir, "var/lib/dpkg/status")
        if (bashBinary.exists() && tarBin.exists() && statusFile.exists()) {
            onLine("Lingkungan sistem dasar ($termuxArch) sudah terpasang.")
            onProgress(ProgressUpdate(40, "Lingkungan dasar siap digunakan.", com.lenznode.app.model.ServerPhase.INSTALLING_ROOTFS))
            return
        }

        val zipName = AbiHelper.bootstrapZipName(termuxArch)
        val zipFile = File(cacheDir, zipName)
        if (!zipFile.exists() || zipFile.length() < 10_000_000L) {
            val url = "${NativePackageHelper.BOOTSTRAP_BASE_URL}/$zipName"
            onLine("Mengunduh runtime Android native ($zipName)...")
            onProgress(ProgressUpdate(5, "Mengunduh runtime Android ($termuxArch)...", com.lenznode.app.model.ServerPhase.INSTALLING_ROOTFS))
            var lastPct = 5
            NativePackageHelper.downloadFile(url, zipFile) { downloaded, total ->
                if (total > 0) {
                    val pct = 5 + ((downloaded * 20) / total).toInt().coerceIn(0, 20)
                    if (pct != lastPct) {
                        lastPct = pct
                        val mbDone = downloaded / (1024 * 1024)
                        val mbTotal = total / (1024 * 1024)
                        onProgress(ProgressUpdate(pct, "Mengunduh runtime Android (${mbDone}/${mbTotal} MB)...", com.lenznode.app.model.ServerPhase.INSTALLING_ROOTFS))
                    }
                }
            }
            onLine("Unduhan selesai: ${zipFile.length() / (1024 * 1024)} MB")
        }

        onProgress(ProgressUpdate(28, "Mengekstrak runtime Android native...", com.lenznode.app.model.ServerPhase.INSTALLING_ROOTFS))
        onLine("Mengekstrak $zipName & menyesuaikan path ke ${NativePackageHelper.NEW_PREFIX_STR}...")
        val count = NativePackageHelper.extractBootstrapZip(zipFile, usrDir) { n ->
            if (n % 250 == 0) {
                val pct = (28 + (n / 180)).coerceIn(28, 42)
                onProgress(ProgressUpdate(pct, "Menyiapkan sistem ($n berkas)...", com.lenznode.app.model.ServerPhase.INSTALLING_ROOTFS))
            }
        }
        zipFile.delete()
        onLine("Ekstraksi selesai ($count berkas siap berjalan native).")
        onProgress(ProgressUpdate(43, "Runtime dasar berhasil dipasang.", com.lenznode.app.model.ServerPhase.INSTALLING_DEPS))
    }

    fun buildEnvironment(linuxArch: String = resolveLinuxArch()): Map<String, String> {
        val usrPath = usrDir.absolutePath
        val binDir = "$usrPath/bin"
        return linkedMapOf(
            "PREFIX" to usrPath,
            "HOME" to homeDir.absolutePath,
            "USER" to "lenznode",
            "TMPDIR" to tmpDir.absolutePath,
            "FILES_DIR" to filesDir.absolutePath,
            "RUNTIME_ROOT" to runtimeRoot.absolutePath,
            "LD_LIBRARY_PATH" to "$usrPath/lib",
            "SSL_CERT_FILE" to "$usrPath/etc/tls/cert.pem",
            "GIT_EXEC_PATH" to "$usrPath/libexec/git-core",
            "GIT_TEMPLATE_DIR" to "$usrPath/share/git-core/templates",
            "LENZ_BRIDGE_URL" to "http://127.0.0.1:48080",
            "LENZ_APP_MODE" to "android-apk",
            "LENZ_APK_VERSION" to BuildConfig.VERSION_NAME,
            "LENZ_ARCH" to linuxArch,
            "PANEL_PORT" to "8080",
            "SSH_PORT" to "2222",
            "LANG" to "C.UTF-8",
            "TERM" to "xterm-256color",
            "PATH" to "$binDir:$binDir/applets:/system/bin:/system/xbin"
        )
    }

    fun runBootstrapSetup(
        onLine: (String) -> Unit,
        onProgress: (ProgressUpdate) -> Unit
    ): Result<Unit> {
        return try {
            extractAssetsIfNeeded()
            if (legacyRootfsDir.exists()) {
                onLine("Membersihkan sisa runtime PRoot versi lama...")
                legacyRootfsDir.deleteRecursively()
            }

            val linuxArch = resolveLinuxArch()
            val termuxArch = resolveTermuxArch()

            ensureBootstrapExtracted(termuxArch, onLine, onProgress)

            if (!nodeBinary.exists() || !sshdBinary.exists() || !File(usrDir, "bin/git").exists() || !File(usrDir, "bin/cloudflared").exists()) {
                NativePackageHelper.installPackages(
                    targets = listOf("nodejs-lts", "git", "openssh", "termux-auth", "cloudflared"),
                    usrDir = usrDir,
                    cacheDir = cacheDir,
                    termuxArch = termuxArch,
                    onLine = onLine,
                    onProgress = { pct, msg ->
                        onProgress(ProgressUpdate(pct, msg, com.lenznode.app.model.ServerPhase.INSTALLING_DEPS))
                    }
                )
            }

            val script = File(bootstrapDir, "setup-lenznode.sh")
            if (!script.exists()) {
                return Result.failure(IllegalStateException("Skrip setup-lenznode.sh tidak ditemukan di aset."))
            }

            val pb = ProcessBuilder(buildShellCommand(script)).apply {
                directory(homeDir)
                redirectErrorStream(true)
                environment().putAll(buildEnvironment(linuxArch))
            }

            val process = pb.start()
            BufferedReader(InputStreamReader(process.inputStream)).use { reader ->
                var line: String?
                while (reader.readLine().also { line = it } != null) {
                    val raw = line ?: continue
                    val clean = ProgressParser.stripAnsi(raw)
                    if (clean.isNotBlank()) {
                        onLine(clean)
                    }
                    ProgressParser.parseLine(raw)?.let { update ->
                        onProgress(update)
                    }
                }
            }

            val exitCode = process.waitFor()
            if (exitCode != 0) {
                return Result.failure(IllegalStateException("Konfigurasi runtime berhenti dengan kode $exitCode"))
            }
            if (!panelEntry.exists()) {
                return Result.failure(IllegalStateException("Panel server.js tidak ditemukan setelah instalasi."))
            }
            if (!bootstrapMarker.exists()) {
                bootstrapMarker.writeText("ok\n")
            }
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun startServerProcess(): Process {
        extractAssetsIfNeeded()
        cleanupOrphanedProcesses()
        BundleCrypto.syncBundleIfNewer(
            bundleDir = bundleDir,
            targetAppDir = appDir,
            fallbackBundleVersion = BuildConfig.VERSION_NAME
        )
        val linuxArch = resolveLinuxArch()
        val script = File(bootstrapDir, "start-lenznode-app.sh")
        if (!script.exists()) {
            throw IllegalStateException("Skrip start-lenznode-app.sh tidak ditemukan.")
        }
        val pb = ProcessBuilder(buildShellCommand(script)).apply {
            directory(homeDir)
            redirectErrorStream(true)
            environment().putAll(buildEnvironment(linuxArch))
        }
        return pb.start()
    }

    fun terminateProcessTree(proc: Process?) {
        if (proc != null) {
            try {
                proc.destroy()
            } catch (_: Exception) {
            }
        }

        cleanupOrphanedProcesses()

        if (proc != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                if (proc.isAlive) {
                    proc.destroyForcibly()
                }
            } catch (_: Exception) {
            }
        }
    }

    fun cleanupOrphanedProcesses() {
        val myPid = android.os.Process.myPid()
        val pidFiles = listOf(
            File(tmpDir, "lenz-node.pid"),
            File(tmpDir, "lenz-supervisor.pid"),
            File(usrDir, "var/run/sshd.pid"),
            File(filesDir, "tmp/lenz-node.pid"),
            File(filesDir, "tmp/lenz-proot.pid")
        )

        val pidsToKill = linkedSetOf<Int>()
        for (pidFile in pidFiles) {
            if (!pidFile.exists()) continue
            try {
                val pid = pidFile.readText().trim().toIntOrNull()
                if (pid != null && pid > 1 && pid != myPid) {
                    pidsToKill.add(pid)
                }
            } catch (_: Exception) {
            }
        }

        for (pid in pidsToKill) {
            try {
                android.system.Os.kill(pid, android.system.OsConstants.SIGTERM)
            } catch (_: Exception) {
            }
        }
        if (pidsToKill.isNotEmpty()) {
            try {
                Thread.sleep(250)
            } catch (_: InterruptedException) {
            }
            for (pid in pidsToKill) {
                try {
                    android.system.Os.kill(pid, android.system.OsConstants.SIGKILL)
                } catch (_: Exception) {
                }
            }
        }

        killResidualSandboxProcesses(myPid)

        for (pidFile in pidFiles) {
            try {
                if (pidFile.exists()) pidFile.delete()
            } catch (_: Exception) {
            }
        }
    }

    private fun killResidualSandboxProcesses(myPid: Int) {
        val myUid = android.os.Process.myUid()
        val markers = listOf(
            "panel/server.js",
            "start-lenznode-app.sh",
            "cloudflared",
            "sshd",
            "${usrDir.absolutePath}/bin/node",
            "${NativePackageHelper.NEW_PREFIX_STR}/usr/bin/node"
        )
        try {
            val procDir = File("/proc")
            val entries = procDir.listFiles() ?: return
            for (entry in entries) {
                val pid = entry.name.toIntOrNull() ?: continue
                if (pid <= 1 || pid == myPid) continue
                try {
                    val stat = android.system.Os.stat(entry.absolutePath)
                    if (stat.st_uid != myUid) continue
                    val cmdlineFile = File(entry, "cmdline")
                    if (!cmdlineFile.exists()) continue
                    val cmdline = cmdlineFile.readBytes()
                        .toString(Charsets.UTF_8)
                        .replace('\u0000', ' ')
                        .trim()
                    if (cmdline.isEmpty()) continue
                    if (markers.any { marker -> cmdline.contains(marker) }) {
                        try {
                            android.system.Os.kill(pid, android.system.OsConstants.SIGKILL)
                        } catch (_: Exception) {
                        }
                    }
                } catch (_: Exception) {
                }
            }
        } catch (_: Exception) {
        }
    }

    fun waitForPanelReady(
        probeUrl: String = "http://127.0.0.1:8080/api/auth/status",
        timeoutMs: Long = 60_000L,
        isProcessAlive: () -> Boolean
    ): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline && isProcessAlive()) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(probeUrl).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    instanceFollowRedirects = false
                    connectTimeout = 1000
                    readTimeout = 1000
                }
                val code = conn.responseCode
                if (code in 200..399) {
                    return true
                }
            } catch (_: Exception) {
            } finally {
                try {
                    conn?.disconnect()
                } catch (_: Exception) {
                }
            }
            try {
                Thread.sleep(500)
            } catch (_: InterruptedException) {
                return false
            }
        }
        return false
    }

    private fun buildShellCommand(script: File): List<String> {
        val shell = if (bashBinary.exists() && bashBinary.canExecute()) {
            bashBinary.absolutePath
        } else {
            "/system/bin/sh"
        }
        return listOf(shell, script.absolutePath)
    }

    private fun copyAssetTree(assets: AssetManager, assetPath: String, destDir: File) {
        val children = assets.list(assetPath)
        if (children.isNullOrEmpty()) {
            destDir.parentFile?.mkdirs()
            try {
                assets.open(assetPath).use { input ->
                    FileOutputStream(destDir).use { output ->
                        input.copyTo(output)
                    }
                }
            } catch (_: java.io.IOException) {
                if (!destDir.exists()) {
                    destDir.mkdirs()
                }
            }
            return
        }
        if (!destDir.exists()) {
            destDir.mkdirs()
        }
        for (child in children) {
            val childAssetPath = if (assetPath.isEmpty()) child else "$assetPath/$child"
            val childDest = File(destDir, child)
            copyAssetTree(assets, childAssetPath, childDest)
        }
    }
}
