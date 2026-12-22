package com.masar.organizer.ui

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.masar.organizer.core.CleanScanResult
import com.masar.organizer.core.CompressionBatchManager
import com.masar.organizer.core.CompressionQueueItem
import com.masar.organizer.core.Formatters
import com.masar.organizer.core.ImageCompressionPreset
import com.masar.organizer.core.MediaKind
import com.masar.organizer.core.PhoneCleaner
import com.masar.organizer.core.ScannedMediaFile
import com.masar.organizer.core.VideoCompressionPreset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val appContext = application.applicationContext

    // Shared compression state
    val queue: StateFlow<List<CompressionQueueItem>> = CompressionBatchManager.queue
    val thumbnails: StateFlow<Map<String, Bitmap>> = CompressionBatchManager.thumbnails
    val videoPreset: StateFlow<VideoCompressionPreset> = CompressionBatchManager.videoPreset
    val imagePreset: StateFlow<ImageCompressionPreset> = CompressionBatchManager.imagePreset
    val keepOriginalAudio: StateFlow<Boolean> = CompressionBatchManager.keepOriginalAudio
    val isCompressing: StateFlow<Boolean> = CompressionBatchManager.isRunning

    // Theme
    private val _darkTheme = MutableStateFlow(true)
    val darkTheme: StateFlow<Boolean> = _darkTheme.asStateFlow()

    // Cleaner state
    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _hasScanned = MutableStateFlow(false)
    val hasScanned: StateFlow<Boolean> = _hasScanned.asStateFlow()

    private val _scanResult = MutableStateFlow(CleanScanResult())
    val scanResult: StateFlow<CleanScanResult> = _scanResult.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    fun toggleTheme() {
        _darkTheme.value = !_darkTheme.value
    }

    fun clearBanner() {
        _statusBanner.value = null
    }

    // --- Compression Actions ---
    fun setVideoPreset(preset: VideoCompressionPreset) = CompressionBatchManager.setVideoPreset(preset)
    fun setImagePreset(preset: ImageCompressionPreset) = CompressionBatchManager.setImagePreset(preset)
    fun setKeepOriginalAudio(keep: Boolean) = CompressionBatchManager.setKeepOriginalAudio(keep)

    fun addVideos(uris: List<Uri>) = CompressionBatchManager.enqueueUris(appContext, uris, MediaKind.VIDEO)
    fun addImages(uris: List<Uri>) = CompressionBatchManager.enqueueUris(appContext, uris, MediaKind.IMAGE)

    fun sendFileToCompress(file: ScannedMediaFile) {
        CompressionBatchManager.enqueueFile(appContext, file)
        _statusBanner.value = "تمت إضافة «${file.name}» لقائمة الضغط"
    }

    fun removeQueueItem(id: String) = CompressionBatchManager.removeItem(id)
    fun clearFinished() = CompressionBatchManager.clearFinished()
    fun startCompression() = CompressionBatchManager.startService(appContext)
    fun stopCompression() = CompressionBatchManager.stopAllFromUi(appContext)

    // --- Cleaner Actions ---
    fun scanPhone() {
        if (_isScanning.value) return
        _isScanning.value = true
        _statusBanner.value = null
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                PhoneCleaner.scanPhone(appContext)
            }
            _scanResult.value = result
            _hasScanned.value = true
            _isScanning.value = false
        }
    }

    fun trashFiles(files: List<ScannedMediaFile>) {
        if (files.isEmpty()) return
        viewModelScope.launch {
            val moved = withContext(Dispatchers.IO) {
                PhoneCleaner.moveToTrash(files)
            }
            val updated = withContext(Dispatchers.IO) {
                PhoneCleaner.scanPhone(appContext)
            }
            _scanResult.value = updated
            _statusBanner.value = "تم نقل $moved ملف إلى سلة المهملات"
        }
    }

    fun trashAllDuplicates() {
        val allDups = _scanResult.value.duplicateGroups.flatMap { it.duplicates }
        trashFiles(allDups)
    }

    fun emptyTrash() {
        viewModelScope.launch {
            val (deleted, reclaimed) = withContext(Dispatchers.IO) {
                PhoneCleaner.emptyTrash()
            }
            val updated = withContext(Dispatchers.IO) {
                PhoneCleaner.scanPhone(appContext)
            }
            _scanResult.value = updated
            _statusBanner.value = if (deleted > 0) {
                "تم حذف $deleted ملف نهائياً وتوفير ${Formatters.formatBytes(reclaimed)}"
            } else {
                "سلة المهملات فارغة بالفعل"
            }
        }
    }
}
