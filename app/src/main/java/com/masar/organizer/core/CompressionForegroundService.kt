package com.masar.organizer.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.masar.organizer.R
import com.masar.organizer.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

object CompressionBatchManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val activeCancelFns = ConcurrentHashMap<String, () -> Unit>()

    private val _queue = MutableStateFlow<List<CompressionQueueItem>>(emptyList())
    val queue: StateFlow<List<CompressionQueueItem>> = _queue.asStateFlow()

    private val _thumbnails = MutableStateFlow<Map<String, Bitmap>>(emptyMap())
    val thumbnails: StateFlow<Map<String, Bitmap>> = _thumbnails.asStateFlow()

    private val _videoPreset = MutableStateFlow(VideoCompressionPreset.BALANCED_720P)
    val videoPreset: StateFlow<VideoCompressionPreset> = _videoPreset.asStateFlow()

    private val _imagePreset = MutableStateFlow(ImageCompressionPreset.BALANCED)
    val imagePreset: StateFlow<ImageCompressionPreset> = _imagePreset.asStateFlow()

    private val _keepOriginalAudio = MutableStateFlow(true)
    val keepOriginalAudio: StateFlow<Boolean> = _keepOriginalAudio.asStateFlow()

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    fun setVideoPreset(preset: VideoCompressionPreset) {
        _videoPreset.value = preset
    }

    fun setImagePreset(preset: ImageCompressionPreset) {
        _imagePreset.value = preset
    }

    fun setKeepOriginalAudio(keep: Boolean) {
        _keepOriginalAudio.value = keep
    }

    fun enqueueUris(context: Context, uris: List<Uri>, kind: MediaKind) {
        if (uris.isEmpty()) return
        val appCtx = context.applicationContext
        scope.launch {
            val existing = _queue.value.map { it.uri.toString() }.toMutableSet()
            val added = uris.mapNotNull { uri ->
                if (!existing.add(uri.toString())) return@mapNotNull null
                val name = VideoCompressor.extractDisplayName(appCtx, uri)
                if (kind == MediaKind.VIDEO) {
                    val probe = VideoCompressor.probeVideoMetadata(appCtx, uri)
                    CompressionQueueItem(
                        id = UUID.randomUUID().toString(),
                        uri = uri,
                        name = name,
                        kind = MediaKind.VIDEO,
                        originalBytes = probe.sizeBytes,
                        durationMs = probe.durationMs,
                        width = probe.width,
                        height = probe.height
                    )
                } else {
                    val size = VideoCompressor.resolveExactUriSizeBytes(appCtx, uri)
                    val (w, h) = ImageCompressor.probeImageDimensions(appCtx, uri)
                    CompressionQueueItem(
                        id = UUID.randomUUID().toString(),
                        uri = uri,
                        name = name,
                        kind = MediaKind.IMAGE,
                        originalBytes = size,
                        width = w,
                        height = h
                    )
                }
            }
            if (added.isNotEmpty()) {
                _queue.value = _queue.value + added
                for (item in added.filter { it.kind == MediaKind.VIDEO }) {
                    val key = item.uri.toString()
                    if (!_thumbnails.value.containsKey(key)) {
                        val bmp = VideoCompressor.extractThumbnail(appCtx, item.uri) ?: continue
                        _thumbnails.value = _thumbnails.value + (key to bmp)
                    }
                }
            }
        }
    }

    fun enqueueFile(context: Context, file: ScannedMediaFile) {
        val uri = Uri.fromFile(File(file.path))
        enqueueUris(context, listOf(uri), file.kind)
    }

    fun removeItem(itemId: String) {
        activeCancelFns.remove(itemId)?.invoke()
        _queue.value = _queue.value.filterNot { it.id == itemId }
        if (activeCancelFns.isEmpty() && _queue.value.none { it.status == QueueStatus.QUEUED || it.status == QueueStatus.PROCESSING }) {
            _isRunning.value = false
        }
    }

    fun clearFinished() {
        _queue.value = _queue.value.filterNot {
            it.status == QueueStatus.COMPLETED ||
                it.status == QueueStatus.SKIPPED_OPTIMAL ||
                it.status == QueueStatus.FAILED ||
                it.status == QueueStatus.CANCELLED
        }
    }

    fun prepareForStart(): Boolean {
        _queue.value = _queue.value.map { item ->
            if (item.status == QueueStatus.FAILED || item.status == QueueStatus.CANCELLED) {
                item.copy(status = QueueStatus.QUEUED, progressPct = 0, errorMessage = null)
            } else {
                item
            }
        }
        return _queue.value.any { it.status == QueueStatus.QUEUED || it.status == QueueStatus.PROCESSING }
    }

    fun startService(context: Context) {
        if (!prepareForStart()) return
        val appCtx = context.applicationContext
        val intent = Intent(appCtx, CompressionForegroundService::class.java).apply {
            action = CompressionForegroundService.ACTION_START
        }
        ContextCompat.startForegroundService(appCtx, intent)
    }

    fun stopAllFromUi(context: Context) {
        stopAllInternal()
        val appCtx = context.applicationContext
        val stopIntent = Intent(appCtx, CompressionForegroundService::class.java).apply {
            action = CompressionForegroundService.ACTION_STOP
        }
        runCatching { appCtx.startService(stopIntent) }
    }

    internal fun beginExecution(context: Context) {
        if (!prepareForStart()) {
            _isRunning.value = false
            return
        }
        _isRunning.value = true
        val appCtx = context.applicationContext
        mainHandler.post { pumpNext(appCtx) }
    }

    internal fun stopAllInternal() {
        val cancels = activeCancelFns.values.toList()
        activeCancelFns.clear()
        cancels.forEach { it.invoke() }
        _queue.value = _queue.value.map {
            if (it.status == QueueStatus.PROCESSING || it.status == QueueStatus.QUEUED) {
                it.copy(status = QueueStatus.CANCELLED)
            } else {
                it
            }
        }
        _isRunning.value = false
    }

    private fun pumpNext(appCtx: Context) {
        if (activeCancelFns.isNotEmpty()) return
        val next = _queue.value.firstOrNull { it.status == QueueStatus.QUEUED }
        if (next == null) {
            _isRunning.value = false
            return
        }

        updateItem(next.id) {
            it.copy(status = QueueStatus.PROCESSING, progressPct = 0, errorMessage = null, startedAtMs = System.currentTimeMillis())
        }

        if (next.kind == MediaKind.VIDEO) {
            val cancelFn = VideoCompressor.compress(
                context = appCtx,
                inputUri = next.uri,
                inputName = next.name,
                preset = _videoPreset.value,
                keepOriginalAudio = _keepOriginalAudio.value,
                knownOrigBytes = next.originalBytes,
                onCodecSelected = { label ->
                    updateItem(next.id) { item -> item.copy(codecLabel = label) }
                },
                onProgress = { pct ->
                    updateItem(next.id) { item ->
                        if (item.status == QueueStatus.PROCESSING) item.copy(progressPct = pct) else item
                    }
                },
                onSuccess = { res ->
                    activeCancelFns.remove(next.id)
                    updateItem(next.id) { item ->
                        item.copy(
                            status = if (res.skippedBecauseOptimal) QueueStatus.SKIPPED_OPTIMAL else QueueStatus.COMPLETED,
                            progressPct = 100,
                            originalBytes = if (res.originalBytes > 0L) res.originalBytes else item.originalBytes,
                            result = res
                        )
                    }
                    mainHandler.post { pumpNext(appCtx) }
                },
                onError = { err ->
                    activeCancelFns.remove(next.id)
                    updateItem(next.id) { item ->
                        item.copy(status = QueueStatus.FAILED, errorMessage = err)
                    }
                    mainHandler.post { pumpNext(appCtx) }
                }
            )
            activeCancelFns[next.id] = cancelFn
        } else {
            val job = scope.launch {
                runCatching {
                    ImageCompressor.compress(
                        context = appCtx,
                        inputUri = next.uri,
                        inputName = next.name,
                        preset = _imagePreset.value,
                        knownOrigBytes = next.originalBytes
                    )
                }.onSuccess { res ->
                    activeCancelFns.remove(next.id)
                    updateItem(next.id) { item ->
                        item.copy(
                            status = if (res.skippedBecauseOptimal) QueueStatus.SKIPPED_OPTIMAL else QueueStatus.COMPLETED,
                            progressPct = 100,
                            originalBytes = if (res.originalBytes > 0L) res.originalBytes else item.originalBytes,
                            result = res
                        )
                    }
                    mainHandler.post { pumpNext(appCtx) }
                }.onFailure { err ->
                    activeCancelFns.remove(next.id)
                    updateItem(next.id) { item ->
                        item.copy(status = QueueStatus.FAILED, errorMessage = err.localizedMessage ?: "فشل ضغط الصورة")
                    }
                    mainHandler.post { pumpNext(appCtx) }
                }
            }
            activeCancelFns[next.id] = { job.cancel() }
        }
    }

    private fun updateItem(id: String, transform: (CompressionQueueItem) -> CompressionQueueItem) {
        _queue.value = _queue.value.map { if (it.id == id) transform(it) else it }
    }
}

class CompressionForegroundService : Service() {

    companion object {
        const val ACTION_START = "com.masar.organizer.action.START_COMPRESSION"
        const val ACTION_STOP = "com.masar.organizer.action.STOP_COMPRESSION"

        private const val CHANNEL_PROGRESS_ID = "masar_compress_progress"
        private const val CHANNEL_DONE_ID = "masar_compress_done"
        private const val NOTIF_ID_PROGRESS = 2001
        private const val NOTIF_ID_DONE = 2002
        private const val WAKELOCK_MAX_MS = 3L * 60L * 60L * 1000L // 3 hours for long movies
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var monitorJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            monitorJob?.cancel()
            CompressionBatchManager.stopAllInternal()
            releaseWakeLock()
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        promoteToForeground(buildProgressNotification())
        acquireWakeLock()

        if (!CompressionBatchManager.isRunning.value) {
            CompressionBatchManager.beginExecution(applicationContext)
        }
        startProgressObserver()
        return START_REDELIVER_INTENT
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Keep compressing even when user swipes the app away from recents
        if (CompressionBatchManager.isRunning.value) {
            ensureWakeLockHeld()
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID_PROGRESS, buildProgressNotification())
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        monitorJob?.cancel()
        releaseWakeLock()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun promoteToForeground(notification: Notification) {
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIF_ID_PROGRESS, notification, fgsType)
    }

    private fun startProgressObserver() {
        if (monitorJob?.isActive == true) return
        monitorJob = serviceScope.launch {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            while (true) {
                delay(500)
                if (CompressionBatchManager.isRunning.value) {
                    ensureWakeLockHeld()
                    nm.notify(NOTIF_ID_PROGRESS, buildProgressNotification())
                } else {
                    postDoneNotification(nm)
                    releaseWakeLock()
                    ServiceCompat.stopForeground(
                        this@CompressionForegroundService,
                        ServiceCompat.STOP_FOREGROUND_REMOVE
                    )
                    stopSelf()
                    break
                }
            }
        }
    }

    private fun buildProgressNotification(): Notification {
        val q = CompressionBatchManager.queue.value
        val active = q.firstOrNull { it.status == QueueStatus.PROCESSING }
        val done = q.count { it.status == QueueStatus.COMPLETED || it.status == QueueStatus.SKIPPED_OPTIMAL }
        val total = q.size.coerceAtLeast(1)
        val pct = active?.progressPct ?: ((done * 100) / total).coerceIn(0, 100)

        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, CompressionForegroundService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_PROGRESS_ID)
            .setSmallIcon(R.drawable.ic_stat_compress)
            .setContentTitle("مسار · الضغط شغال في الخلفية ($done/$total)")
            .setContentText(active?.let { "${it.name} · ${it.progressPct}%" } ?: "تجهيز الملف التالي...")
            .setProgress(100, pct, active == null)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openIntent)
            .addAction(0, "إيقاف", stopIntent)
            .build()
    }

    private fun postDoneNotification(nm: NotificationManager) {
        val q = CompressionBatchManager.queue.value
        val compressed = q.filter { it.status == QueueStatus.COMPLETED && it.result != null }
        val skipped = q.count { it.status == QueueStatus.SKIPPED_OPTIMAL }
        if (compressed.isEmpty() && skipped == 0) return

        val origSum = compressed.sumOf { it.result?.originalBytes ?: 0L }
        val newSum = compressed.sumOf { it.result?.compressedBytes ?: 0L }
        val savedBytes = (origSum - newSum).coerceAtLeast(0L)

        val body = if (compressed.isNotEmpty()) {
            "تم ضغط ${compressed.size} ملف وتوفير ${Formatters.formatBytes(savedBytes)}"
        } else {
            "كل الملفات مضغوطة مسبقاً بأفضل حجم — لم يتم تكبير أي ملف"
        }

        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notif = NotificationCompat.Builder(this, CHANNEL_DONE_ID)
            .setSmallIcon(R.drawable.ic_stat_compress)
            .setContentTitle("اكتمل الضغط")
            .setContentText(body)
            .setAutoCancel(true)
            .setContentIntent(openIntent)
            .build()

        nm.notify(NOTIF_ID_DONE, notif)
    }

    private fun acquireWakeLock() {
        ensureWakeLockHeld()
    }

    private fun ensureWakeLockHeld() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "masar:CompressionWakeLock").apply {
            setReferenceCounted(false)
            acquire(WAKELOCK_MAX_MS)
        }
    }

    private fun releaseWakeLock() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
    }

    private fun ensureNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_PROGRESS_ID, "تقدم الضغط في الخلفية", NotificationManager.IMPORTANCE_LOW).apply {
                    setShowBadge(false)
                }
            )
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_DONE_ID, "اكتمال الضغط", NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
    }
}
