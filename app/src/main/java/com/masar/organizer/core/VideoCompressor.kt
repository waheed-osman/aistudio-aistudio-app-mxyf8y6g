package com.masar.organizer.core

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Fast hardware-accelerated, anti-bloat video compressor:
 * - Prefers TRUE hardware H.264 encoder (5x-15x faster than software/slow HEVC on phones).
 * - Strictly excludes slow software codecs (c2.android.*, OMX.google.*).
 * - Computes smart target bitrate strictly below source bitrate so files shrink without bloating.
 * - Omits empty Effects pipeline when not downscaling to avoid unnecessary GPU/OpenGL copies.
 * - Strict anti-bloat guard deletes output unless meaningfully smaller (>= 2%).
 */
object VideoCompressor {

    private const val MIN_VIDEO_BITRATE_BPS = 90_000L

    fun hasFastHardwareEncoder(mime: String): Boolean {
        return runCatching {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            list.codecInfos.any { info ->
                if (!info.isEncoder) return@any false
                if (!info.supportedTypes.any { it.equals(mime, ignoreCase = true) }) return@any false
                val name = info.name.lowercase(Locale.US)
                val isSoftware = name.startsWith("c2.android.") ||
                    name.startsWith("omx.google.") ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && info.isSoftwareOnly)
                val isHw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    info.isHardwareAccelerated && !isSoftware
                } else {
                    !isSoftware
                }
                isHw
            }
        }.getOrDefault(false)
    }

    fun supportsHardwareHevcEncoder(): Boolean = hasFastHardwareEncoder("video/hevc")

    fun computeSmartTargetBitrateBps(
        origBytes: Long,
        durationMs: Long,
        metadataBitrateBps: Int,
        preset: VideoCompressionPreset,
        useHevc: Boolean,
        keepAudio: Boolean
    ): Int {
        val maxCap = if (useHevc) preset.h265MaxBitrateBps.toLong() else preset.h264MaxBitrateBps.toLong()
        val ratio = if (useHevc) preset.h265Ratio else preset.h264Ratio

        val bytesDerivedBps = if (origBytes > 0L && durationMs > 0L) {
            (origBytes * 8_000L) / durationMs
        } else 0L

        val sourceTotalBps = when {
            bytesDerivedBps > 0L && metadataBitrateBps > 0 -> min(bytesDerivedBps, metadataBitrateBps.toLong())
            bytesDerivedBps > 0L -> bytesDerivedBps
            metadataBitrateBps > 0 -> metadataBitrateBps.toLong()
            else -> 0L
        }

        if (sourceTotalBps <= 0L) return maxCap.toInt()

        val estAudioBudget = if (keepAudio) preset.audioBitrateBps.toLong() else 0L
        val estVideoBps = max(MIN_VIDEO_BITRATE_BPS, sourceTotalBps - estAudioBudget)
        val adaptiveTarget = (estVideoBps * ratio).toLong()

        val strictCeiling = max(MIN_VIDEO_BITRATE_BPS, (estVideoBps * 0.72).toLong())
        return min(min(maxCap, adaptiveTarget), strictCeiling)
            .coerceIn(MIN_VIDEO_BITRATE_BPS, maxCap)
            .toInt()
    }

    fun shouldPreSkipAlreadyOptimal(
        origBytes: Long,
        durationMs: Long,
        width: Int,
        height: Int,
        preset: VideoCompressionPreset
    ): Boolean {
        if (origBytes <= 0L || durationMs <= 0L) return false
        val totalBps = (origBytes * 8_000L) / durationMs
        val shortEdge = if (width > 0 && height > 0) min(width, height) else height
        val alreadyFitsResolution = shortEdge in 1..preset.targetHeight
        val floorBps = when (preset) {
            VideoCompressionPreset.BALANCED_720P -> 320_000L
            VideoCompressionPreset.COMPACT_480P -> 250_000L
            VideoCompressionPreset.TINY_360P -> 180_000L
        }
        return alreadyFitsResolution && totalBps <= floorBps
    }

    fun shouldDownscaleHeight(width: Int, height: Int, targetHeight: Int): Boolean {
        if (targetHeight <= 0) return false
        val shortEdge = when {
            width > 0 && height > 0 -> min(width, height)
            height > 0 -> height
            else -> 0
        }
        return shortEdge > targetHeight
    }

    fun resolveExactUriSizeBytes(context: Context, uri: Uri): Long {
        if (uri.scheme == "file" && uri.path != null) {
            val len = File(uri.path!!).length()
            if (len > 0L) return len
        }

        var size = 0L
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                val idx = c.getColumnIndex(OpenableColumns.SIZE)
                if (c.moveToFirst() && idx >= 0 && !c.isNull(idx)) {
                    size = c.getLong(idx)
                }
            }
        }
        if (size > 0L) return size

        runCatching {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                if (afd.length > 0L) size = afd.length
                else if (afd.parcelFileDescriptor.statSize > 0L) size = afd.parcelFileDescriptor.statSize
            }
        }
        if (size > 0L) return size

        runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val buf = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    total += read
                }
                if (total > 0L) size = total
            }
        }
        return size
    }

    fun probeVideoMetadata(context: Context, uri: Uri): VideoProbeInfo {
        val size = resolveExactUriSizeBytes(context, uri)
        var duration = 0L
        var width = 0
        var height = 0
        var bitrate = 0
        val retriever = MediaMetadataRetriever()
        runCatching {
            retriever.setDataSource(context, uri)
            duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            bitrate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull() ?: 0
        }
        runCatching { retriever.release() }
        return VideoProbeInfo(size, duration, width, height, bitrate)
    }

    fun extractThumbnail(context: Context, uri: Uri, maxEdgePx: Int = 200): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            val raw = retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: return null
            val longest = max(raw.width, raw.height)
            if (longest <= maxEdgePx) {
                raw
            } else {
                val scale = maxEdgePx.toFloat() / longest.toFloat()
                val scaled = Bitmap.createScaledBitmap(
                    raw,
                    max(1, (raw.width * scale).roundToInt()),
                    max(1, (raw.height * scale).roundToInt()),
                    true
                )
                if (scaled != raw) raw.recycle()
                scaled
            }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    fun extractDisplayName(context: Context, uri: Uri): String {
        var displayName = uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { null } ?: "video.mp4"
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (c.moveToFirst() && idx >= 0) {
                    val found = c.getString(idx)
                    if (!found.isNullOrBlank()) displayName = found
                }
            }
        }
        return displayName
    }

    fun resolveOutputFile(context: Context, inputName: String, suffix: String = ""): File {
        val canWritePublic = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager())
        val targetDir = if (canWritePublic) {
            File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "MasarCompressed")
        } else {
            File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES), "MasarCompressed")
        }
        targetDir.mkdirs()

        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val safeHash = (inputName.hashCode().toLong() and 0xFFFFL).toString(16)
        var candidate = File(targetDir, "masar_${stamp}_${safeHash}${suffix}.mp4")
        var counter = 1
        while (candidate.exists()) {
            candidate = File(targetDir, "masar_${stamp}_${safeHash}${suffix}_$counter.mp4")
            counter++
        }
        return candidate
    }

    private fun registerInMediaStore(context: Context, file: File) {
        runCatching {
            MediaScannerConnection.scanFile(
                context,
                arrayOf(file.absolutePath),
                arrayOf("video/mp4"),
                null
            )
        }
    }

    @OptIn(UnstableApi::class)
    fun compress(
        context: Context,
        inputUri: Uri,
        inputName: String,
        preset: VideoCompressionPreset,
        keepOriginalAudio: Boolean,
        knownOrigBytes: Long = 0L,
        onCodecSelected: (String) -> Unit = {},
        onProgress: (Int) -> Unit,
        onSuccess: (CompressionResult) -> Unit,
        onError: (String) -> Unit
    ): () -> Unit {
        val mainHandler = Handler(Looper.getMainLooper())
        val startedAt = System.currentTimeMillis()
        var cancelled = false
        var activeTransformer: Transformer? = null
        var activeOutput: File? = null

        val probe = probeVideoMetadata(context, inputUri)
        val origBytes = if (probe.sizeBytes > 0L) probe.sizeBytes else knownOrigBytes

        if (shouldPreSkipAlreadyOptimal(origBytes, probe.durationMs, probe.width, probe.height, preset)) {
            mainHandler.post {
                if (cancelled) return@post
                onProgress(100)
                onSuccess(
                    CompressionResult(
                        outputPath = "",
                        originalBytes = origBytes,
                        compressedBytes = origBytes,
                        savedPercent = 0,
                        durationMs = System.currentTimeMillis() - startedAt,
                        skippedBecauseOptimal = true,
                        codecUsed = "SKIP"
                    )
                )
            }
            return { cancelled = true }
        }

        // Fast Hardware H.264 by default (5x-15x faster than software/slow HEVC on most Android phones!)
        val hasHwH264 = hasFastHardwareEncoder(MimeTypes.VIDEO_H264)
        val startWithHevc = !hasHwH264 && hasFastHardwareEncoder(MimeTypes.VIDEO_H265)
        val downscale = shouldDownscaleHeight(probe.width, probe.height, preset.targetHeight)

        fun runAttempt(useHevc: Boolean, allowFallbackRetry: Boolean) {
            if (cancelled) return

            val videoMime = if (useHevc) MimeTypes.VIDEO_H265 else MimeTypes.VIDEO_H264
            val codecLabel = if (useHevc) "H.265" else "H.264 سريع"
            onCodecSelected(codecLabel)

            val targetVideoBps = computeSmartTargetBitrateBps(
                origBytes = origBytes,
                durationMs = probe.durationMs,
                metadataBitrateBps = probe.bitrateBps,
                preset = preset,
                useHevc = useHevc,
                keepAudio = keepOriginalAudio
            )
            val targetOut = resolveOutputFile(context, inputName, if (useHevc) "_hevc" else "_h264")
            activeOutput = targetOut

            val videoSettings = VideoEncoderSettings.Builder()
                .setBitrate(targetVideoBps)
                .setBitrateMode(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
                .build()

            val encoderFactory = DefaultEncoderFactory.Builder(context)
                .setRequestedVideoEncoderSettings(videoSettings)
                .setEnableFallback(true)
                .build()

            val transformerBuilder = Transformer.Builder(context)
                .setVideoMimeType(videoMime)
                .setEncoderFactory(encoderFactory)

            if (keepOriginalAudio) {
                transformerBuilder.setAudioMimeType(MimeTypes.AUDIO_AAC)
            }

            val transformer = transformerBuilder
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        if (cancelled) return
                        val compressedBytes = targetOut.length()

                        if (origBytes > 0L && !Formatters.isMeaningfullySmaller(origBytes, compressedBytes)) {
                            targetOut.delete()
                            onProgress(100)
                            onSuccess(
                                CompressionResult(
                                    outputPath = "",
                                    originalBytes = origBytes,
                                    compressedBytes = compressedBytes,
                                    savedPercent = 0,
                                    durationMs = System.currentTimeMillis() - startedAt,
                                    skippedBecauseOptimal = true,
                                    codecUsed = codecLabel
                                )
                            )
                            return
                        }

                        registerInMediaStore(context, targetOut)
                        val saved = Formatters.computeSavedPercent(origBytes, compressedBytes)
                        onProgress(100)
                        onSuccess(
                            CompressionResult(
                                outputPath = targetOut.absolutePath,
                                originalBytes = origBytes,
                                compressedBytes = compressedBytes,
                                savedPercent = saved,
                                durationMs = System.currentTimeMillis() - startedAt,
                                skippedBecauseOptimal = false,
                                codecUsed = codecLabel
                            )
                        )
                    }

                    override fun onError(
                        composition: Composition,
                        exportResult: ExportResult,
                        exportException: ExportException
                    ) {
                        if (cancelled) return
                        targetOut.delete()
                        if (allowFallbackRetry) {
                            mainHandler.post {
                                runAttempt(useHevc = !useHevc, allowFallbackRetry = false)
                            }
                            return
                        }
                        val detail = exportException.cause?.localizedMessage
                            ?: exportException.localizedMessage
                            ?: "خطأ في ترميز أو حفظ الفيديو"
                        onError("فشل الضغط: $detail")
                    }
                })
                .build()

            activeTransformer = transformer

            val itemBuilder = EditedMediaItem.Builder(MediaItem.fromUri(inputUri))
                .setRemoveAudio(!keepOriginalAudio)

            // Only attach Effects pipeline when actually downscaling (skips costly GPU frame copies!)
            if (downscale && preset.targetHeight > 0) {
                itemBuilder.setEffects(
                    Effects(emptyList(), listOf(Presentation.createForHeight(preset.targetHeight)))
                )
            }

            val composition = Composition.Builder(
                EditedMediaItemSequence(itemBuilder.build())
            ).build()

            transformer.start(composition, targetOut.absolutePath)

            val holder = ProgressHolder()
            val pollRunnable = object : Runnable {
                override fun run() {
                    if (cancelled || activeTransformer !== transformer) return
                    val state = transformer.getProgress(holder)
                    if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                        onProgress(holder.progress.coerceIn(0, 99))
                    }
                    if (state != Transformer.PROGRESS_STATE_NOT_STARTED) {
                        mainHandler.postDelayed(this, 500)
                    }
                }
            }
            mainHandler.postDelayed(pollRunnable, 500)
        }

        mainHandler.post {
            runAttempt(useHevc = startWithHevc, allowFallbackRetry = true)
        }

        return {
            cancelled = true
            mainHandler.post {
                runCatching { activeTransformer?.cancel() }
                activeOutput?.delete()
            }
        }
    }
}
