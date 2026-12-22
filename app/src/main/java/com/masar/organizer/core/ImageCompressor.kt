package com.masar.organizer.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Real photo compressor using WebP/JPEG with downscaling and strict anti-bloat guard.
 */
object ImageCompressor {

    fun probeImageDimensions(context: Context, uri: Uri): Pair<Int, Int> {
        return runCatching {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeStream(stream, null, opts)
                opts.outWidth.coerceAtLeast(0) to opts.outHeight.coerceAtLeast(0)
            } ?: (0 to 0)
        }.getOrDefault(0 to 0)
    }

    private fun resolveOutputFile(context: Context, inputName: String, ext: String): File {
        val canWritePublic = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager())
        val targetDir = if (canWritePublic) {
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "MasarCompressed")
        } else {
            File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES), "MasarCompressed")
        }
        targetDir.mkdirs()

        val stem = inputName.substringBeforeLast('.').ifEmpty { "photo" }
            .replace(Regex("[^a-zA-Z0-9_\\-\\u0600-\\u06FF ]"), "_")
            .trim()
            .ifEmpty { "photo" }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        var candidate = File(targetDir, "${stem}_masar_$stamp.$ext")
        var counter = 1
        while (candidate.exists()) {
            candidate = File(targetDir, "${stem}_masar_${stamp}_$counter.$ext")
            counter++
        }
        return candidate
    }

    fun compress(
        context: Context,
        inputUri: Uri,
        inputName: String,
        preset: ImageCompressionPreset,
        knownOrigBytes: Long = 0L
    ): CompressionResult {
        val startedAt = System.currentTimeMillis()
        val origBytes = if (knownOrigBytes > 0L) knownOrigBytes else VideoCompressor.resolveExactUriSizeBytes(context, inputUri)

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(inputUri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IllegalStateException("تعذر قراءة أبعاد الصورة")
        }

        val maxDim = max(bounds.outWidth, bounds.outHeight)
        var inSample = 1
        while (maxDim / inSample > preset.maxEdgePx * 2) {
            inSample *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = inSample }
        val decoded = context.contentResolver.openInputStream(inputUri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOpts)
        } ?: throw IllegalStateException("تعذر فتح الصورة")

        val decodedMax = max(decoded.width, decoded.height)
        val bitmapToSave = if (decodedMax > preset.maxEdgePx) {
            val scale = preset.maxEdgePx.toFloat() / decodedMax.toFloat()
            val targetW = max(1, (decoded.width * scale).roundToInt())
            val targetH = max(1, (decoded.height * scale).roundToInt())
            val scaled = Bitmap.createScaledBitmap(decoded, targetW, targetH, true)
            if (scaled !== decoded) decoded.recycle()
            scaled
        } else {
            decoded
        }

        // Prefer WebP lossy (smaller than JPEG at same visual quality)
        val useWebP = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
        val compressFormat = if (useWebP) {
            Bitmap.CompressFormat.WEBP_LOSSY
        } else {
            Bitmap.CompressFormat.JPEG
        }
        val ext = if (useWebP) "webp" else "jpg"
        val mime = if (useWebP) "image/webp" else "image/jpeg"
        val outFile = resolveOutputFile(context, inputName, ext)

        try {
            FileOutputStream(outFile).use { fos ->
                val ok = bitmapToSave.compress(compressFormat, preset.quality, fos)
                if (!ok) throw IllegalStateException("فشل حفظ الصورة المضغوطة")
            }
        } finally {
            bitmapToSave.recycle()
        }

        val compressedBytes = outFile.length()
        if (origBytes > 0L && !Formatters.isMeaningfullySmaller(origBytes, compressedBytes)) {
            outFile.delete()
            return CompressionResult(
                outputPath = "",
                originalBytes = origBytes,
                compressedBytes = origBytes,
                savedPercent = 0,
                durationMs = System.currentTimeMillis() - startedAt,
                skippedBecauseOptimal = true,
                codecUsed = ext.uppercase(Locale.US)
            )
        }

        runCatching {
            MediaScannerConnection.scanFile(
                context,
                arrayOf(outFile.absolutePath),
                arrayOf(mime),
                null
            )
        }

        return CompressionResult(
            outputPath = outFile.absolutePath,
            originalBytes = origBytes,
            compressedBytes = compressedBytes,
            savedPercent = Formatters.computeSavedPercent(origBytes, compressedBytes),
            durationMs = System.currentTimeMillis() - startedAt,
            skippedBecauseOptimal = false,
            codecUsed = ext.uppercase(Locale.US)
        )
    }
}
