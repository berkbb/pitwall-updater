package com.berkbb.pitwall

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** The upstream signing-certificate pin, the bundle's base APK hand-over and the installer confirmation gate. */
class UpstreamSignerTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val pin = "ab".repeat(32)
    private val other = "cd".repeat(32)

    @Test
    fun anEmptyPinChecksNothingAndNeverReadsTheSigners() {
        var read = false
        assertEquals(SignerCheck.NOT_PINNED, UpstreamSigner.check("") { read = true; setOf(other) })
        assertEquals(SignerCheck.NOT_PINNED, UpstreamSigner.check("  ") { read = true; null })
        assertFalse(read)
    }

    @Test
    fun aPinnedCertificateMatchesOnlyThatSingleSigner() {
        assertEquals(SignerCheck.MATCH, UpstreamSigner.check(pin) { setOf(pin) })
        // apksigner prints colon-separated or upper-case digests on some versions
        assertEquals(SignerCheck.MATCH, UpstreamSigner.check(pin.uppercase().chunked(2).joinToString(":")) { setOf(pin) })
        assertEquals(SignerCheck.MISMATCH, UpstreamSigner.check(pin) { setOf(other) })
        assertEquals(SignerCheck.MISMATCH, UpstreamSigner.check(pin) { setOf(pin, other) })
        assertEquals(SignerCheck.MISMATCH, UpstreamSigner.check(pin) { emptySet() })
        assertEquals("Unreadable signers must never pass", SignerCheck.MISMATCH, UpstreamSigner.check(pin) { null })
    }

    @Test
    fun theShippedPinIsEmptyOrAWellFormedSha256() {
        val shipped = UpstreamSigner.normalize(UPSTREAM_CERT_SHA256)
        assertTrue(shipped.isEmpty() || (shipped.length == 64 && shipped.all { it in "0123456789abcdef" }))
    }

    @Test
    fun sha256HexIsLowercaseHex() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", UpstreamSigner.sha256Hex("abc".toByteArray()))
    }

    private fun bundle(vararg entries: Pair<String, String>): File {
        val file = folder.newFile()
        ZipOutputStream(file.outputStream()).use { zip ->
            entries.forEach { (name, content) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
        }
        return file
    }

    @Test
    fun theBaseApkIsCopiedToTheGivenFileWhateverItsEntryPath() {
        val target = File(folder.newFolder(), "check.apk")
        val apkm = bundle("split_config.arm64_v8a.apk" to "abi", "../../evil/base.apk" to "base bytes", "info.json" to "{}")
        assertTrue(PackageInstallerHelper.extractBaseApk(apkm, target))
        assertEquals("base bytes", target.readText())
        assertEquals(listOf("check.apk"), target.parentFile!!.list()!!.toList())
    }

    @Test
    fun aBundleWithoutABaseApkYieldsNothing() {
        val target = File(folder.newFolder(), "check.apk")
        assertFalse(PackageInstallerHelper.extractBaseApk(bundle("split_config.en.apk" to "lang", "notbase.apk" to "x"), target))
        assertFalse(target.exists())
    }

    @Test
    fun aConfirmationThatArrivesInTheBackgroundWaitsForTheNextResume() {
        val gate = ConfirmationGate<String>()
        assertFalse("Not on screen: the start would be dropped on Android 10+", gate.offer("confirm"))
        assertEquals("confirm", gate.onResumed())
        assertNull("Handed over only once", gate.onResumed())
    }

    @Test
    fun aConfirmationThatArrivesOnScreenIsShownRightAwayAndNotKept() {
        val gate = ConfirmationGate<String>()
        assertNull(gate.onResumed())
        assertTrue(gate.offer("confirm"))
        gate.onPaused() // the installer prompt covers the app
        assertNull(gate.onResumed())
    }

    @Test
    fun aFinishedSessionDropsItsWaitingConfirmation() {
        val gate = ConfirmationGate<String>()
        gate.onResumed()
        gate.onPaused()
        assertFalse(gate.offer("confirm"))
        gate.clear()
        assertNull(gate.onResumed())
    }
}
