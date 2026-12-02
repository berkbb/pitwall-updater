package com.berkbb.pitwall

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import java.io.File
import java.security.MessageDigest
import java.util.Locale

/**
 * SHA-256 of the signing certificate of the upstream F1 TV bundles ([UPSTREAM_REPO]): 64 hex digits,
 * colons and letter case do not matter. EMPTY = not pinned: no signer check runs and the app behaves
 * as before. Take the value from a known-good bundle's base.apk with
 * `apksigner verify --print-certs base.apk` ("Signer #1 certificate SHA-256 digest").
 */
// Pinned 2026-12-01 from the upstream releases v3.0.48.2, v3.0.50 and v3.0.51 (all three carry this certificate,
// DN "CN=F1TV UHD Patch"). If upstream ever changes its signing key, bundles are refused until this is updated.
const val UPSTREAM_CERT_SHA256 = "9bfcaee25a3d8138edb92a2a0c93f76cb9c2f92b666385ef870d3bcb67376bec"

enum class SignerCheck { NOT_PINNED, MATCH, MISMATCH }

object UpstreamSigner {

    /** "AB:cd:…" and "abcd…" are the same digest. */
    fun normalize(digest: String): String = digest.filterNot { it == ':' || it.isWhitespace() }.lowercase(Locale.ROOT)

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { String.format(Locale.ROOT, "%02x", it) }

    /**
     * Compares a package's signing certificates with [pin]. Without a pin [signers] is not even read.
     * With one, the package must be signed by exactly that certificate; unreadable signers are a mismatch.
     */
    fun check(pin: String, signers: () -> Set<String>?): SignerCheck {
        val expected = normalize(pin)
        if (expected.isEmpty()) return SignerCheck.NOT_PINNED
        val actual = signers()?.map { normalize(it) }?.toSet()
        return if (actual == setOf(expected)) SignerCheck.MATCH else SignerCheck.MISMATCH
    }

    /** Signing certificate digests of an APK file, or null when they cannot be read. */
    fun signersOfArchive(packageManager: PackageManager, apk: File): Set<String>? =
        signersOf { flags -> packageManager.getPackageArchiveInfo(apk.path, flags) }

    /** Signing certificate digests of an installed package, or null when they cannot be read. */
    fun signersOfInstalled(packageManager: PackageManager, packageName: String): Set<String>? =
        signersOf { flags -> packageManager.getPackageInfo(packageName, flags) }

    @Suppress("DEPRECATION")
    private fun signersOf(read: (Int) -> PackageInfo?): Set<String>? {
        // API 28+: the current signers; older TVs (and archives whose signingInfo comes back empty) use GET_SIGNATURES
        val current = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            read(PackageManager.GET_SIGNING_CERTIFICATES)?.signingInfo?.apkContentsSigners
        } else null
        val signatures = current?.takeIf { it.isNotEmpty() } ?: read(PackageManager.GET_SIGNATURES)?.signatures
        return signatures?.takeIf { it.isNotEmpty() }?.map { sha256Hex(it.toByteArray()) }?.toSet()
    }
}
