package com.masar.organizer.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Simple, fast phone cleaner:
 * 1. Exact duplicate detection (size bucket -> partial hash -> full SHA-256).
 * 2. Large files (> 50 MB) sorted by size.
 * 3. Blurry / tiny low-quality photos (Laplacian variance).
 * 4. Safe Trash bin (.MasarTrash) + Empty Trash to actually reclaim storage.
 */
object PhoneCleaner {

    private const val PARTIAL_BYTES = 65_536
    private const val BUFFER_BYTES = 262_144
    private const val LARGE_FILE_THRESHOLD_BYTES = 50L * 1024L * 1024L // 50 MB

    private val videoExtensions = setOf(".mp4", ".mkv", ".mov", ".avi", ".webm", ".3gp", ".m4v")
    private val imageExtensions = setOf(".jpg", ".jpeg", ".png", ".webp", ".heic", ".heif")

    fun getTrashFolder(): File {
        @Suppress("DEPRECATION")
        return File(Environment.getExternalStorageDirectory(), ".MasarTrash")
    }

    fun scanPhone(context: Context): CleanScanResult {
        val allMedia = collectMediaFiles(context)
        val duplicateGroups = findExactDuplicates(allMedia)
        val largeFiles = allMedia
            .filter { it.sizeBytes >= LARGE_FILE_THRESHOLD_BYTES }
            .sortedByDescending { it.sizeBytes }
            .take(50)

        val lowQuality = allMedia
            .filter { it.kind == MediaKind.IMAGE }
            .take(150)
            .mapNotNull { inspectPhotoQuality(it) }
            .filter { it.reasonAr.isNotEmpty() }
            .sortedBy { it.sharpness }

        val trashFiles = getTrashFolder().listFiles()?.filter { it.isFile }.orEmpty()

        return CleanScanResult(
            totalScanned = allMedia.size,
            duplicateGroups = duplicateGroups,
            largeFiles = largeFiles,
            lowQualityPhotos = lowQuality,
            trashFilesCount = trashFiles.size,
            trashTotalBytes = trashFiles.sumOf { it.length() }
        )
    }

    private fun collectMediaFiles(context: Context): List<ScannedMediaFile> {
        val map = LinkedHashMap<String, ScannedMediaFile>()
        val uris = buildList {
            add(MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
            add(MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.Downloads.EXTERNAL_CONTENT_URI)
            }
        }
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.DATA,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED
        )

        for (uri in uris) {
            runCatching {
                context.contentResolver.query(
                    uri,
                    projection,
                    null,
                    null,
                    "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
                )?.use { cursor ->
                    val idCol = cursor.getColumnIndex(MediaStore.MediaColumns._ID)
                    val nameCol = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                    val dataCol = cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
                    val sizeCol = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
                    val modCol = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)

                    while (cursor.moveToNext()) {
                        val path = if (dataCol >= 0) cursor.getString(dataCol) else null
                        if (path.isNullOrBlank()) continue
                        if (path.contains("/.MasarTrash") || path.contains("/Android/data")) continue
                        if (path.contains("/MasarCompressed")) continue

                        val file = File(path)
                        if (!file.exists() || !file.isFile) continue
                        val ext = file.extension.let { if (it.isNotEmpty()) ".${it.lowercase(Locale.US)}" else "" }
                        val kind = when {
                            ext in videoExtensions -> MediaKind.VIDEO
                            ext in imageExtensions -> MediaKind.IMAGE
                            else -> continue
                        }
                        val size = if (sizeCol >= 0) cursor.getLong(sizeCol).let { if (it > 0L) it else file.length() } else file.length()
                        if (size <= 0L) continue
                        val name = if (nameCol >= 0) cursor.getString(nameCol) ?: file.name else file.name
                        val modMs = (if (modCol >= 0) cursor.getLong(modCol) else file.lastModified() / 1000L) * 1000L
                        val rowId = if (idCol >= 0) cursor.getLong(idCol).toString() else path.hashCode().toString()

                        map[path] = ScannedMediaFile(
                            id = "$rowId-${path.hashCode()}",
                            path = path,
                            name = name,
                            sizeBytes = size,
                            modifiedMs = modMs,
                            kind = kind
                        )
                    }
                }
            }
        }
        return map.values.toList()
    }

    fun findExactDuplicates(files: List<ScannedMediaFile>): List<DuplicateGroup> {
        val bySize = files.filter { it.sizeBytes > 0L }.groupBy { it.sizeBytes }
        val byPartial = mutableMapOf<Pair<Long, String>, MutableList<ScannedMediaFile>>()

        for ((size, bucket) in bySize) {
            if (bucket.size < 2) continue
            for (rec in bucket) {
                val f = File(rec.path)
                if (!f.exists()) continue
                val partial = rec.partialHash ?: runCatching { computePartialHash(f) }.getOrNull() ?: continue
                rec.partialHash = partial
                byPartial.getOrPut(size to partial) { mutableListOf() }.add(rec)
            }
        }

        val byFull = mutableMapOf<String, MutableList<ScannedMediaFile>>()
        for (bucket in byPartial.values) {
            if (bucket.size < 2) continue
            for (rec in bucket) {
                val f = File(rec.path)
                if (!f.exists()) continue
                val sha = rec.sha256 ?: runCatching { computeFullSha256(f) }.getOrNull() ?: continue
                rec.sha256 = sha
                byFull.getOrPut(sha) { mutableListOf() }.add(rec)
            }
        }

        return byFull.entries
            .filter { it.value.size >= 2 }
            .map { (sha, list) ->
                val sorted = list.sortedWith(compareBy<ScannedMediaFile> { it.modifiedMs }.thenBy { it.path.length })
                DuplicateGroup(
                    sha256 = sha,
                    sizeBytes = sorted.first().sizeBytes,
                    keptFile = sorted.first(),
                    duplicates = sorted.drop(1)
                )
            }
            .sortedByDescending { it.reclaimableBytes }
    }

    fun computePartialHash(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val length = file.length()
        RandomAccessFile(file, "r").use { raf ->
            val buf = ByteArray(PARTIAL_BYTES)
            val head = raf.read(buf)
            if (head > 0) digest.update(buf, 0, head)
            if (length > PARTIAL_BYTES * 2L) {
                raf.seek(length - PARTIAL_BYTES)
                val tail = raf.read(buf)
                if (tail > 0) digest.update(buf, 0, tail)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun computeFullSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(BUFFER_BYTES)
        file.inputStream().use { input ->
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun computeLaplacianVariance(gray: IntArray, width: Int, height: Int): Double {
        if (width < 3 || height < 3 || gray.size < width * height) return 0.0
        var sum = 0.0
        var sumSq = 0.0
        var count = 0
        for (y in 1 until height - 1) {
            val row = y * width
            for (x in 1 until width - 1) {
                val idx = row + x
                val lap = (
                    gray[idx - width] +
                        gray[idx + width] +
                        gray[idx - 1] +
                        gray[idx + 1] -
                        4 * gray[idx]
                    ).toDouble()
                sum += lap
                sumSq += lap * lap
                count++
            }
        }
        if (count == 0) return 0.0
        val mean = sum / count
        return max(0.0, sumSq / count - mean * mean)
    }

    private fun inspectPhotoQuality(file: ScannedMediaFile): LowQualityItem? {
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            var sample = 1
            while (bounds.outWidth / sample > 320 || bounds.outHeight / sample > 320) {
                sample *= 2
            }
            val bmp = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: return null
            val sharp = try {
                val w = bmp.width
                val h = bmp.height
                val pixels = IntArray(w * h)
                bmp.getPixels(pixels, 0, w, 0, 0, w, h)
                val gray = IntArray(w * h) { i ->
                    val c = pixels[i]
                    val r = (c shr 16) and 0xFF
                    val g = (c shr 8) and 0xFF
                    val b = c and 0xFF
                    (0.299 * r + 0.587 * g + 0.114 * b).toInt()
                }
                (computeLaplacianVariance(gray, w, h) * 10.0).roundToInt() / 10.0
            } finally {
                bmp.recycle()
            }

            val reasons = mutableListOf<String>()
            if (bounds.outWidth < 640 || bounds.outHeight < 480) reasons.add("دقة منخفضة")
            if (sharp < 70.0) reasons.add("صورة مهتزة / ضبابية")
            if (reasons.isEmpty()) return null

            LowQualityItem(
                file = file,
                width = bounds.outWidth,
                height = bounds.outHeight,
                sharpness = sharp,
                reasonAr = reasons.joinToString(" · ")
            )
        }.getOrNull()
    }

    fun moveToTrash(files: List<ScannedMediaFile>): Int {
        val trashDir = getTrashFolder()
        trashDir.mkdirs()
        var moved = 0
        for (item in files) {
            val src = File(item.path)
            if (!src.exists()) continue
            var dst = File(trashDir, src.name)
            var counter = 1
            while (dst.exists()) {
                val stem = src.nameWithoutExtension
                val ext = src.extension
                val newName = if (ext.isNotEmpty()) "${stem}_$counter.$ext" else "${stem}_$counter"
                dst = File(trashDir, newName)
                counter++
            }
            val ok = runCatching {
                if (src.renameTo(dst)) true
                else {
                    src.copyTo(dst, overwrite = false)
                    src.delete()
                }
            }.getOrDefault(false)
            if (ok) moved++
        }
        return moved
    }

    fun emptyTrash(): Pair<Int, Long> {
        val trashDir = getTrashFolder()
        val files = trashDir.listFiles()?.filter { it.isFile }.orEmpty()
        var deleted = 0
        var reclaimed = 0L
        for (f in files) {
            val len = f.length()
            if (f.delete()) {
                deleted++
                reclaimed += len
            }
        }
        return deleted to reclaimed
    }
}
