package com.storagepulse.cleaner.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.storagepulse.cleaner.data.storage.FileClassifier
import com.storagepulse.cleaner.ui.theme.IndigoLight
import com.storagepulse.cleaner.ui.theme.SurfaceRaised
import com.storagepulse.cleaner.ui.theme.Telemetry
import com.storagepulse.cleaner.ui.theme.TextPrimary
import com.storagepulse.cleaner.ui.theme.TextSecondary
import com.storagepulse.cleaner.ui.util.formatBytes
import java.io.File

/** One file: thumbnail, name, folder and size. Tap opens it. */
@Composable
fun FileRow(
    path: String,
    sizeBytes: Long,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    leading: @Composable () -> Unit = {},
    trailing: @Composable () -> Unit = {},
) {
    val name = path.substringAfterLast('/')
    val ext = FileClassifier.extensionOf(name)
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(onClick = onOpen).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading()
        Box(
            Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)).background(SurfaceRaised),
            contentAlignment = Alignment.Center,
        ) {
            if (FileClassifier.isPhoto(ext) || FileClassifier.isVideo(ext)) {
                AsyncImage(File(path), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            } else {
                Icon(Icons.Outlined.Description, null, tint = IndigoLight)
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyMedium, color = TextPrimary, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            Text(
                path.substringBeforeLast('/').removePrefix("/storage/emulated/0").removePrefix("/storage").ifEmpty { "/" },
                style = Telemetry.sm,
                color = TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.StartEllipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(formatBytes(sizeBytes), style = Telemetry.sm, color = TextPrimary, maxLines = 1)
        trailing()
    }
}
