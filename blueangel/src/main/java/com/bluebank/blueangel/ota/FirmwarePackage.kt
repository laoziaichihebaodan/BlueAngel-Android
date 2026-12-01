package com.bluebank.blueangel.ota

import com.google.gson.GsonBuilder
import com.google.gson.FieldNamingPolicy
import no.nordicsemi.android.mcumgr.dfu.mcuboot.model.ImageSet
import no.nordicsemi.android.mcumgr.dfu.mcuboot.model.TargetImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

/** Parses the MCUboot image package formats used by the BlueAngel firmware. */
object FirmwarePackage {

    private val gson = GsonBuilder()
        .setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
        .create()

    /** A raw .bin or a Nordic MCUboot ZIP package with manifest.json. */
    fun parse(bytes: ByteArray): ImageSet {
        if (!isZip(bytes)) return ImageSet().add(bytes)

        val entries = readZip(bytes)
        val manifestBytes = entries["manifest.json"] ?: run {
            val nested = entries.keys.any { it.endsWith("/manifest.json") }
            throw IllegalArgumentException(
                if (nested) "请选择内层的 dfu_application.zip（manifest.json 需在压缩包根目录）"
                else "ZIP 包中缺少 manifest.json"
            )
        }
        val manifest = gson.fromJson(String(manifestBytes), ManifestDto::class.java)
            ?: throw IllegalArgumentException("ZIP 包中 manifest.json 为空或格式错误")
        val files = manifest.files.orEmpty()
            .filter { it.type == null || it.type == "mcuboot" || it.type == "application" }
        if (files.isEmpty()) throw IllegalArgumentException("ZIP 包中没有 MCUboot 固件")

        val images = ImageSet()
        files.forEach { file ->
            val content = entries[file.file]
                ?: throw IllegalArgumentException("ZIP 包中缺少 ${file.file}")
            val slot = if (file.slot >= 0) file.slot else TargetImage.SLOT_SECONDARY
            images.add(TargetImage(file.imageIndex, slot, content))
        }
        return images
    }

    private fun isZip(bytes: ByteArray): Boolean =
        bytes.size > 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte()

    private fun readZip(bytes: ByteArray): Map<String, ByteArray> {
        val result = mutableMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue
                val output = ByteArrayOutputStream()
                zip.copyTo(output)
                result[entry.name] = output.toByteArray()
            }
        }
        return result
    }

    private class ManifestDto {
        val files: List<FileDto>? = emptyList()
    }

    private class FileDto {
        val file: String = ""
        val type: String? = null
        val imageIndex: Int = 0
        val slot: Int = -1
    }
}

