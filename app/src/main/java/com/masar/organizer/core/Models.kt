package com.masar.organizer.core

import android.net.Uri

enum class MediaKind {
    VIDEO,
    IMAGE
}

enum class VideoCompressionPreset(
    val targetHeight: Int,
    val h265MaxBitrateBps: Int,
    val h264MaxBitrateBps: Int,
    val h265Ratio: Double,
    val h264Ratio: Double,
    val audioBitrateBps: Int,
    val labelAr: String,
    val descAr: String
) {
    BALANCED_720P(
        targetHeight = 720,
        h265MaxBitrateBps = 850_000,
        h264MaxBitrateBps = 1_100_000,
        h265Ratio = 0.45,
        h264Ratio = 0.55,
        audioBitrateBps = 96_000,
        labelAr = "متوازن · 720p",
        descAr = "أفضل جودة مع توفير واضح"
    ),
    COMPACT_480P(
        targetHeight = 480,
        h265MaxBitrateBps = 480_000,
        h264MaxBitrateBps = 620_000,
        h265Ratio = 0.34,
        h264Ratio = 0.42,
        audioBitrateBps = 64_000,
        labelAr = "مضغوط · 480p",
        descAr = "حجم أصغر للمشاركة"
    ),
    TINY_360P(
        targetHeight = 360,
        h265MaxBitrateBps = 260_000,
        h264MaxBitrateBps = 340_000,
        h265Ratio = 0.25,
        h264Ratio = 0.30,
        audioBitrateBps = 64_000,
        labelAr = "أقصى توفير · 360p",
        descAr = "أصغر حجم ممكن"
    )
}

enum class ImageCompressionPreset(
    val maxEdgePx: Int,
    val quality: Int,
    val labelAr: String,
    val descAr: String
) {
    HIGH(1920, 80, "جودة عالية", "مناسب للذكريات"),
    BALANCED(1440, 70, "متوازن", "توفير ممتاز"),
    COMPACT(1080, 58, "أقصى توفير", "أصغر حجم")
}

enum class QueueStatus {
    QUEUED,
    PROCESSING,
    COMPLETED,
    SKIPPED_OPTIMAL,
    FAILED,
    CANCELLED
}

data class VideoProbeInfo(
    val sizeBytes: Long,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val bitrateBps: Int = 0
)

data class CompressionResult(
    val outputPath: String,
    val originalBytes: Long,
    val compressedBytes: Long,
    val savedPercent: Int,
    val durationMs: Long,
    val skippedBecauseOptimal: Boolean = false,
    val codecUsed: String = ""
)

data class CompressionQueueItem(
    val id: String,
    val uri: Uri,
    val name: String,
    val kind: MediaKind,
    val originalBytes: Long = 0L,
    val durationMs: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    val status: QueueStatus = QueueStatus.QUEUED,
    val progressPct: Int = 0,
    val result: CompressionResult? = null,
    val errorMessage: String? = null,
    val startedAtMs: Long = 0L,
    val codecLabel: String = ""
)

data class ScannedMediaFile(
    val id: String,
    val path: String,
    val name: String,
    val sizeBytes: Long,
    val modifiedMs: Long,
    val kind: MediaKind,
    var partialHash: String? = null,
    var sha256: String? = null
)

data class DuplicateGroup(
    val sha256: String,
    val sizeBytes: Long,
    val keptFile: ScannedMediaFile,
    val duplicates: List<ScannedMediaFile>
) {
    val reclaimableBytes: Long get() = duplicates.sumOf { it.sizeBytes }
}

data class LowQualityItem(
    val file: ScannedMediaFile,
    val width: Int,
    val height: Int,
    val sharpness: Double,
    val reasonAr: String
)

data class CleanScanResult(
    val totalScanned: Int = 0,
    val duplicateGroups: List<DuplicateGroup> = emptyList(),
    val largeFiles: List<ScannedMediaFile> = emptyList(),
    val lowQualityPhotos: List<LowQualityItem> = emptyList(),
    val trashFilesCount: Int = 0,
    val trashTotalBytes: Long = 0L
) {
    val duplicatesReclaimableBytes: Long get() = duplicateGroups.sumOf { it.reclaimableBytes }
    val largeFilesTotalBytes: Long get() = largeFiles.sumOf { it.sizeBytes }
    val lowQualityTotalBytes: Long get() = lowQualityPhotos.sumOf { it.file.sizeBytes }
}
