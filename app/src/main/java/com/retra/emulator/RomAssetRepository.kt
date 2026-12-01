package com.retra.emulator

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.util.Base64
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Locale

/** Owns per-ROM config and user-selected artwork persistence. */
class RomAssetRepository(
    private val fileOps: RetraFileOps,
    private val artworkRepository: ArtworkRepository
) {
    fun getConfig(romId: String): String {
        if (romId.isBlank()) return "{}"
        val file = configFile(romId)
        if (!file.exists() || file.length() <= 0L) return "{}"
        return runCatching { JSONObject(file.readText()).toString() }.getOrDefault("{}")
    }

    fun setConfig(romId: String, json: String): Boolean {
        if (romId.isBlank()) return false
        val normalized = runCatching { JSONObject(json).toString(2) }.getOrNull() ?: return false
        return runCatching {
            fileOps.atomicWriteText(configFile(romId), normalized)
            true
        }.getOrDefault(false)
    }

    fun saveMedia(romId: String, kind: String, dataUrl: String): Boolean {
        val target = mediaFile(romId, kind) ?: return false
        val base64 = dataUrl.substringAfter("base64,", "")
        if (base64.isBlank()) return false
        val isCover = kind.equals("cover", true)
        return runCatching {
            val bytes = Base64.decode(base64, Base64.DEFAULT)
            // Phone photos are routinely 12-200 MP. Decoding them at full size
            // runs out of memory or exceeds WebP's 16383 px limit, so the pick
            // silently failed. Decode down-sampled, then fit to the display size.
            val bitmap = decodeUserImage(
                bytes,
                if (isCover) COVER_MAX_WIDTH else BACKGROUND_MAX_EDGE,
                if (isCover) COVER_MAX_HEIGHT else BACKGROUND_MAX_EDGE
            ) ?: throw IOException("Unsupported image")
            val temp = File(target.parentFile, ".${target.name}.${System.nanoTime()}.tmp")
            try {
                FileOutputStream(temp).use { output ->
                    if (!bitmap.compress(Bitmap.CompressFormat.WEBP, MANUAL_QUALITY, output)) {
                        throw IOException("Could not encode WebP")
                    }
                    output.flush()
                    runCatching { output.fd.sync() }
                }
                bitmap.recycle()
                if (temp.length() <= 0L) throw IOException("Empty image")

                // Mark the user's choice before the final file swap so the
                // automatic artwork worker cannot win a race and overwrite it.
                artworkRepository.beginManual(romId, kind)
                try {
                    fileOps.moveTempIntoPlace(temp, target, "Could not replace artwork")
                    artworkRepository.markManual(romId, kind)
                } catch (error: Throwable) {
                    artworkRepository.cancelManual(romId, kind)
                    throw error
                }
                // A background derived from the old cover would keep showing the
                // previous game art; rebuild it unless the user picked their own.
                if (isCover) runCatching { artworkRepository.refreshDerivedBackground(romId) }
                true
            } finally {
                if (!bitmap.isRecycled) bitmap.recycle()
                temp.delete()
            }
        }.getOrDefault(false)
    }

    private fun decodeUserImage(bytes: ByteArray, maxWidth: Int, maxHeight: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val orientation = runCatching {
            ExifInterface(ByteArrayInputStream(bytes))
                .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val swapsAxes = orientation in setOf(
            ExifInterface.ORIENTATION_ROTATE_90,
            ExifInterface.ORIENTATION_ROTATE_270,
            ExifInterface.ORIENTATION_TRANSPOSE,
            ExifInterface.ORIENTATION_TRANSVERSE
        )
        // Bounds are compared in the orientation the image will be shown in.
        val shownWidth = if (swapsAxes) bounds.outHeight else bounds.outWidth
        val shownHeight = if (swapsAxes) bounds.outWidth else bounds.outHeight

        var sample = 1
        while (shownWidth / (sample * 2) >= maxWidth || shownHeight / (sample * 2) >= maxHeight) sample *= 2
        val decoded = BitmapFactory.decodeByteArray(
            bytes, 0, bytes.size,
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
        ) ?: return null

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.setRotate(90f); matrix.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.setRotate(-90f); matrix.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
        }
        val decodedShownWidth = if (swapsAxes) decoded.height else decoded.width
        val decodedShownHeight = if (swapsAxes) decoded.width else decoded.height
        val scale = minOf(maxWidth.toFloat() / decodedShownWidth, maxHeight.toFloat() / decodedShownHeight, 1f)
        if (scale < 1f) matrix.postScale(scale, scale)
        if (matrix.isIdentity) return decoded

        val result = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
        if (result !== decoded) decoded.recycle()
        return result
    }

    fun mediaUrl(romId: String, kind: String): String {
        val target = mediaFile(romId, kind) ?: return ""
        if (!target.exists() || target.length() <= 0L) return ""
        val safeId = fileOps.sanitizeFileName(romId)
        val root = if (kind.equals("cover", true)) "covers" else "backgrounds"
        return "https://appassets.androidplatform.net/$root/$safeId/${target.name}?v=${target.lastModified()}"
    }

    fun mediaFile(romId: String, kind: String): File? {
        if (romId.isBlank()) return null
        val safeId = fileOps.sanitizeFileName(romId)
        return when (kind.lowercase(Locale.US)) {
            "cover" -> File(File(fileOps.persistentCategoryDir("Covers"), safeId).apply { mkdirs() }, "cover.webp")
            "background" -> File(File(fileOps.persistentCategoryDir("Backgrounds"), safeId).apply { mkdirs() }, "background.webp")
            else -> null
        }
    }

    private fun configFile(romId: String): File =
        File(File(fileOps.persistentCategoryDir("Config"), fileOps.sanitizeFileName(romId)).apply { mkdirs() }, "config.json")

    private companion object {
        const val COVER_MAX_WIDTH = 1200
        const val COVER_MAX_HEIGHT = 1800
        const val BACKGROUND_MAX_EDGE = 1920
        const val MANUAL_QUALITY = 90
    }
}
