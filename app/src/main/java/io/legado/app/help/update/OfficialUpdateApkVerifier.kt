package io.legado.app.help.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

/**
 * Only official updater downloads use this gate. Verify a private, bounded
 * copy rather than asking Android to install an unchecked public Download file.
 * Android's package installer remains the final APK signature verifier.
 */
internal object OfficialUpdateApkVerifier {
    @Suppress("DEPRECATION")
    fun copyAndVerify(context: Context, uri: Uri, expectation: OfficialUpdateExpectation): File {
        require(OfficialUpdatePolicy.supportsInstalledPackage(context.packageName))
        require(OfficialUpdatePolicy.validExpectation(expectation))
        require(expectation.abi in Build.SUPPORTED_ABIS)
        val folder = File(context.cacheDir, "verified-app-updates").apply {
            check(isDirectory || mkdirs()) { "Cannot create update verification cache" }
        }
        // Clean up only old private verifier copies, never the public downloaded artifact.
        val cutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1)
        folder.listFiles()?.filter { file ->
            file.isFile && file.name.startsWith("verified-") &&
                file.extension == "apk" && file.lastModified() < cutoff
        }?.forEach { it.delete() }
        val copy = File.createTempFile("verified-", ".apk", folder)
        var verified = false
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            checkNotNull(context.contentResolver.openInputStream(uri)) {
                "Cannot open official update download"
            }.use { input ->
                copy.outputStream().buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        require(total <= expectation.size) { "Official update size exceeds the release asset" }
                        output.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                    }
                }
            }
            require(total == expectation.size) { "Official update size differs from the release asset" }
            expectation.sha256?.let {
                require(digest.digest().toHex().equals(it, ignoreCase = true)) {
                    "Official update SHA-256 differs from the release asset"
                }
            }
            val manager = context.packageManager
            val signingFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageManager.GET_SIGNING_CERTIFICATES
            } else PackageManager.GET_SIGNATURES
            val current = manager.getPackageInfo(context.packageName, signingFlag)
            val archive = checkNotNull(manager.getPackageArchiveInfo(copy.absolutePath, signingFlag)) {
                "Downloaded update is not a readable APK"
            }
            val nativeAbis = ZipFile(copy).use { zip ->
                val abis = linkedSetOf<String>()
                val entries = zip.entries()
                var count = 0
                while (entries.hasMoreElements()) {
                    require(++count <= 100_000) { "APK contains too many entries" }
                    val entry = entries.nextElement()
                    val parts = entry.name.split('/')
                    if (!entry.isDirectory && parts.size == 3 && parts[0] == "lib" && parts[2].endsWith(".so")) {
                        abis += parts[1]
                    }
                }
                abis
            }
            require(OfficialUpdatePolicy.verifiedApkMatches(
                installedPackage = context.packageName,
                installedCode = versionCode(current),
                installedSigners = signers(current),
                apkPackage = archive.packageName,
                apkCode = versionCode(archive),
                apkSigners = signers(archive),
                apkAbis = nativeAbis,
                supportedAbis = Build.SUPPORTED_ABIS.toList(),
                expected = expectation
            )) { "Official update package, signer, version, or ABI differs" }
            verified = true
            return copy
        } finally {
            if (!verified) copy.delete()
        }
    }

    @Suppress("DEPRECATION")
    private fun versionCode(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else info.versionCode.toLong()

    @Suppress("DEPRECATION")
    private fun signers(info: PackageInfo): Set<String> {
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.apkContentsSigners
        } else info.signatures
        return signatures.orEmpty().map {
            MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).toHex()
        }.toSet()
    }

    private fun ByteArray.toHex(): String =
        joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
