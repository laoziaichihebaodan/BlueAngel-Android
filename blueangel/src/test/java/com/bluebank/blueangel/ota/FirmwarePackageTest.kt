package com.bluebank.blueangel.ota

import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class FirmwarePackageTest {

    private fun zipOf(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, data) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    @Test
    fun emptyManifestThrowsIllegalArgumentInsteadOfNpe() {
        val bytes = zipOf("manifest.json" to ByteArray(0))
        try {
            FirmwarePackage.parse(bytes)
            fail("expected IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("manifest.json"))
        }
    }

    @Test
    fun nullFilesInManifestThrowsIllegalArgumentInsteadOfNpe() {
        val bytes = zipOf("manifest.json" to """{"files": null}""".toByteArray())
        try {
            FirmwarePackage.parse(bytes)
            fail("expected IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("没有 MCUboot 固件"))
        }
    }

    @Test
    fun nestedManifestReportsHelpfulHint() {
        val bytes = zipOf("release/manifest.json" to """{"files": []}""".toByteArray())
        try {
            FirmwarePackage.parse(bytes)
            fail("expected IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("dfu_application.zip"))
        }
    }
}
