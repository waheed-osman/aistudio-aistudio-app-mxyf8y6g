package com.masar.organizer.core

import java.util.Locale

object Formatters {
    fun formatBytes(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe < 1024L -> "$safe B"
            safe < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", safe / 1024.0)
            safe < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.1f MB", safe / (1024.0 * 1024.0))
            else -> String.format(Locale.US, "%.2f GB", safe / (1024.0 * 1024.0 * 1024.0))
        }
    }

    fun formatDuration(durationMs: Long): String {
        if (durationMs <= 0L) return "--:--"
        val totalSeconds = durationMs / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }
    }

    fun computeSavedPercent(originalBytes: Long, compressedBytes: Long): Int {
        if (originalBytes <= 0L || compressedBytes >= originalBytes) return 0
        return (((originalBytes - compressedBytes).toDouble() / originalBytes.toDouble()) * 100.0)
            .toInt()
            .coerceIn(0, 99)
    }

    fun isMeaningfullySmaller(originalBytes: Long, compressedBytes: Long, minSavingsFraction: Double = 0.02): Boolean {
        if (originalBytes <= 0L || compressedBytes <= 0L) return false
        val threshold = (originalBytes.toDouble() * (1.0 - minSavingsFraction)).toLong()
        return compressedBytes < threshold
    }
}
