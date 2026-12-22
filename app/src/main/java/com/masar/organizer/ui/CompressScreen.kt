package com.masar.organizer.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.masar.organizer.core.CompressionQueueItem
import com.masar.organizer.core.Formatters
import com.masar.organizer.core.ImageCompressionPreset
import com.masar.organizer.core.MediaKind
import com.masar.organizer.core.QueueStatus
import com.masar.organizer.core.VideoCompressionPreset

@Composable
fun CompressScreen(
    queue: List<CompressionQueueItem>,
    thumbnails: Map<String, Bitmap>,
    videoPreset: VideoCompressionPreset,
    imagePreset: ImageCompressionPreset,
    keepAudio: Boolean,
    isCompressing: Boolean,
    isBatteryUnrestricted: Boolean,
    onRequestBatteryUnrestricted: () -> Unit,
    onPickVideos: () -> Unit,
    onPickImages: () -> Unit,
    onVideoPresetSelected: (VideoCompressionPreset) -> Unit,
    onImagePresetSelected: (ImageCompressionPreset) -> Unit,
    onToggleKeepAudio: (Boolean) -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRemoveItem: (String) -> Unit,
    onClearFinished: () -> Unit
) {
    val completedSavedBytes = queue
        .filter { it.status == QueueStatus.COMPLETED && it.result != null }
        .sumOf { (it.result!!.originalBytes - it.result.compressedBytes).coerceAtLeast(0L) }

    val hasQueuedOrFailed = queue.any {
        it.status == QueueStatus.QUEUED || it.status == QueueStatus.FAILED || it.status == QueueStatus.CANCELLED
    }
    val hasFinished = queue.any {
        it.status == QueueStatus.COMPLETED || it.status == QueueStatus.SKIPPED_OPTIMAL ||
            it.status == QueueStatus.FAILED || it.status == QueueStatus.CANCELLED
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item { Spacer(Modifier.height(4.dp)) }

        // Background battery exemption card (so OS never kills compression)
        if (!isBatteryUnrestricted) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.BatterySaver,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.secondary
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = "لاستمرار الضغط في الخلفية بدون إيقاف من النظام، اسمح بالتشغيل بلا قيود.",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(6.dp))
                        TextButton(onClick = onRequestBatteryUnrestricted) {
                            Text("سماح")
                        }
                    }
                }
            }
        }

        // Smart protection badge
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                shape = RoundedCornerShape(14.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.VerifiedUser,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = "حماية ذكية ضد زيادة الحجم: يتم الضغط بـ H.264 (CBR سريع) / WebP وإلغاء أي ناتج أكبر من الأصل تلقائياً.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
        }

        // Primary Pickers (2 big clear buttons)
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = onPickVideos,
                    modifier = Modifier
                        .weight(1f)
                        .height(54.dp),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(Icons.Rounded.Videocam, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("اختيار فيديو", fontWeight = FontWeight.SemiBold)
                }
                OutlinedButton(
                    onClick = onPickImages,
                    modifier = Modifier
                        .weight(1f)
                        .height(54.dp),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(Icons.Rounded.Image, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("اختيار صور", fontWeight = FontWeight.SemiBold)
                }
            }
        }

        // Video Quality Presets (clean 2-line chips, no text clipping)
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(14.dp)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "جودة ضغط الفيديو",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        VideoCompressionPreset.values().forEach { preset ->
                            val selected = preset == videoPreset
                            val title = when (preset) {
                                VideoCompressionPreset.BALANCED_720P -> "متوازن"
                                VideoCompressionPreset.COMPACT_480P -> "مضغوط"
                                VideoCompressionPreset.TINY_360P -> "أقصى توفير"
                            }
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(
                                        if (selected) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.surfaceVariant
                                    )
                                    .clickable { onVideoPresetSelected(preset) }
                                    .padding(vertical = 8.dp, horizontal = 4.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    text = title,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = if (selected) MaterialTheme.colorScheme.onPrimary
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                    maxLines = 1
                                )
                                Text(
                                    text = "${preset.targetHeight}p",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (selected) MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.85f)
                                    else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                                    textAlign = TextAlign.Center,
                                    maxLines = 1
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "الاحتفاظ بالصوت الأصلي",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Switch(checked = keepAudio, onCheckedChange = onToggleKeepAudio)
                    }

                    Text(
                        text = "جودة ضغط الصور",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ImageCompressionPreset.values().forEach { preset ->
                            val selected = preset == imagePreset
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(
                                        if (selected) MaterialTheme.colorScheme.secondary
                                        else MaterialTheme.colorScheme.surfaceVariant
                                    )
                                    .clickable { onImagePresetSelected(preset) }
                                    .padding(vertical = 10.dp, horizontal = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = preset.labelAr,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (selected) Color.White
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }

        // Savings summary & start/stop button
        if (queue.isNotEmpty()) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "قائمة الضغط (${queue.size})",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        if (completedSavedBytes > 0L) {
                            Text(
                                text = "إجمالي المساحة الموفرة: ${Formatters.formatBytes(completedSavedBytes)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                    if (hasFinished) {
                        TextButton(onClick = onClearFinished) {
                            Icon(Icons.Rounded.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("مسح المكتمل")
                        }
                    }
                }
            }

            item {
                if (isCompressing) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Button(
                            onClick = onStop,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Rounded.Stop, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("إيقاف الضغط", fontWeight = FontWeight.Bold)
                        }
                        Text(
                            text = "يعمل الآن في الخلفية — يمكنك تصغير التطبيق أو قفل الشاشة وسيستمر الضغط تلقائياً.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                } else if (hasQueuedOrFailed) {
                    Button(
                        onClick = onStart,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("بدء الضغط في الخلفية", fontWeight = FontWeight.Bold)
                    }
                }
            }

            items(queue, key = { it.id }) { item ->
                QueueItemCard(
                    item = item,
                    thumbnail = thumbnails[item.uri.toString()],
                    onRemove = { onRemoveItem(item.id) }
                )
            }
        } else {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "اختر فيديو أو صور بالأعلى لبدء الضغط",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "تُحفظ الملفات المضغوطة داخل مجلد MasarCompressed وتظهر فوراً في المعرض.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun QueueItemCard(
    item: CompressionQueueItem,
    thumbnail: Bitmap?,
    onRemove: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(14.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center
                ) {
                    if (thumbnail != null) {
                        Image(
                            bitmap = thumbnail.asImageBitmap(),
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop
                        )
                    } else {
                        Icon(
                            imageVector = if (item.kind == MediaKind.VIDEO) Icons.Rounded.Videocam else Icons.Rounded.Image,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.name,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val metaParts = buildList {
                        if (item.originalBytes > 0L) add(Formatters.formatBytes(item.originalBytes))
                        if (item.width > 0 && item.height > 0) add("${item.width}x${item.height}")
                        if (item.kind == MediaKind.VIDEO && item.durationMs > 0L) {
                            add(Formatters.formatDuration(item.durationMs))
                        }
                    }
                    Text(
                        text = metaParts.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2
                    )
                }
                if (item.status != QueueStatus.PROCESSING) {
                    IconButton(onClick = onRemove) {
                        Icon(Icons.Rounded.Close, contentDescription = "إزالة", modifier = Modifier.size(18.dp))
                    }
                }
            }

            when (item.status) {
                QueueStatus.PROCESSING -> {
                    LinearProgressIndicator(
                        progress = { (item.progressPct / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp))
                    )
                    val etaText = if (item.progressPct >= 2 && item.startedAtMs > 0L) {
                        val elapsed = (System.currentTimeMillis() - item.startedAtMs).coerceAtLeast(1000L)
                        val remainingMs = (elapsed * (100 - item.progressPct)) / item.progressPct
                        " · متبقي ~${Formatters.formatDuration(remainingMs)}"
                    } else ""
                    val codecTag = if (item.codecLabel.isNotEmpty()) " (${item.codecLabel})" else ""
                    Text(
                        text = "جارٍ الضغط... ${item.progressPct}%$codecTag$etaText",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                QueueStatus.COMPLETED -> {
                    val res = item.result
                    if (res != null) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "${Formatters.formatBytes(res.originalBytes)} ← ${Formatters.formatBytes(res.compressedBytes)} (وفّرت ${res.savedPercent}%) · ${res.codecUsed}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
                QueueStatus.SKIPPED_OPTIMAL -> {
                    val res = item.result
                    val detail = if (res != null && res.compressedBytes > res.originalBytes && res.originalBytes > 0L) {
                        "تم إلغاء الناتج لمنع التكبير (الأصل ${Formatters.formatBytes(res.originalBytes)} ← الناتج ${Formatters.formatBytes(res.compressedBytes)})"
                    } else {
                        "مضغوط بالفعل بأفضل حجم — لم يتم حفظ نسخة أكبر"
                    }
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
                QueueStatus.FAILED -> {
                    Text(
                        text = item.errorMessage ?: "فشل الضغط",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                QueueStatus.CANCELLED -> {
                    Text(
                        text = "تم الإيقاف",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                QueueStatus.QUEUED -> {
                    Text(
                        text = "في انتظار بدء الضغط",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
