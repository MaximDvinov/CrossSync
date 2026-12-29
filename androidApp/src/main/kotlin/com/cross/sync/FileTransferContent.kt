package com.cross.sync

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cross.sync.components.TopBar
import com.cross.sync.components.button.ButtonsDefaults
import com.cross.sync.components.button.RoundedIconButton
import com.cross.sync.components.button.RoundedTextButton
import com.cross.sync.client.FileTransferMode
import com.cross.sync.theme.AppTheme
import com.cross.sync.theme.icons.ReiconDocumentDownload
import com.cross.sync.theme.icons.ReiconDocumentUpload
import com.cross.sync.theme.icons.ReiconXmark

internal data class TransferFileRow(
    val id: String,
    val name: String,
    val detail: String,
    val progress: Float? = null,
    val onOpen: (() -> Unit)? = null,
)

@Composable
internal fun FileTransferContent(
    mode: FileTransferMode,
    onModeSelected: (FileTransferMode) -> Unit,
    onClose: () -> Unit,
    deviceStatus: String,
    connected: Boolean,
    status: String?,
    sending: List<TransferFileRow>,
    received: List<TransferFileRow>,
    onChoose: () -> Unit,
    chooseEnabled: Boolean,
    sendLabel: String?,
    onSend: () -> Unit,
    onCancel: () -> Unit,
    canCancel: Boolean,
    onHistory: () -> Unit,
) {
    val colors = AppTheme.colors
    Box(
        Modifier.fillMaxSize().background(colors.background).safeDrawingPadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            Modifier.widthIn(max = 520.dp).fillMaxSize().padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            TopBar(
                text = "File Transfer",
                modifier = Modifier.padding(top = 12.dp),
                leftAction = {
                    RoundedIconButton(
                        imageVector = AppTheme.icons.ReiconXmark,
                        onClick = onClose,
                        modifier = Modifier.size(40.dp),
                        contentDescription = "Close file transfer",
                    )
                },
                rightAction = {
                    RoundedTextButton(onClick = onHistory, text = "History")
                },
                titleAlign = androidx.compose.ui.text.style.TextAlign.Start,
            )
            FileModeSelector(mode, onModeSelected, "Send", "Receive")
            AnimatedContent(
                targetState = mode,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                transitionSpec = {
                    val direction = if (targetState == FileTransferMode.Receive) 1 else -1
                    (fadeIn(tween(190)) + slideInHorizontally(tween(240)) { direction * it / 6 }) togetherWith
                        (fadeOut(tween(130)) + slideOutHorizontally(tween(240)) { -direction * it / 6 })
                },
                label = "File transfer mode",
            ) { selected ->
                val isSend = selected == FileTransferMode.Send
                val rows = if (isSend) sending else received
                val icon = if (isSend) AppTheme.icons.ReiconDocumentUpload else AppTheme.icons.ReiconDocumentDownload
                Column(Modifier.fillMaxSize()) {
                    LazyColumn(
                        Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        item(key = "device") {
                            ActivityCard {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    TransferGlyph(icon, prominent = connected)
                                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        Text(if (isSend) "Your Mac" else "Receive from your Mac",
                                            style = AppTheme.typography.semiBold16, color = colors.onSurface)
                                        Text(deviceStatus, style = AppTheme.typography.regular14, color = colors.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                        if (isSend && status != null) {
                            item(key = "status") { ActivityMessage(status, Modifier.padding(vertical = 6.dp)) }
                        }
                        if (rows.isEmpty() && (!isSend || status == null)) {
                            item(key = "empty") {
                                Text(
                                    if (isSend) "Choose the files you want to send."
                                    else "Files sent from your Mac will appear here.",
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
                                    style = AppTheme.typography.regular14,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                        }
                        items(rows, key = TransferFileRow::id) { file ->
                            TransferRow(file, icon, Modifier.animateItem())
                        }
                    }
                    if (isSend) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (sendLabel != null || chooseEnabled) {
                                ActivityButton(
                                    text = sendLabel ?: "Choose files",
                                    onClick = if (sendLabel == null) onChoose else onSend,
                                )
                            }
                            if (sendLabel != null || canCancel) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (sendLabel != null) {
                                        ActivityButton("Add files", onChoose, Modifier.weight(1f), primary = false, enabled = chooseEnabled)
                                    }
                                    if (canCancel) {
                                        ActivityButton("Cancel", onCancel, Modifier.weight(1f), primary = false)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun TransferRow(file: TransferFileRow, icon: ImageVector, modifier: Modifier) {
    val colors = AppTheme.colors
    ActivityCard(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TransferGlyph(icon)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(file.name, style = AppTheme.typography.semiBold16, color = colors.onSurface,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(file.detail, style = AppTheme.typography.regular14, color = colors.onSurfaceVariant)
            }
            file.progress?.let { fraction ->
                Text("${(fraction * 100).toInt()}%", color = colors.onSurfaceVariant)
            }
            file.onOpen?.let { open ->
                RoundedTextButton(onClick = open, text = "Open")
            }
        }
        file.progress?.let { ActivityTransferProgress(it) }
    }
}

@Composable
private fun TransferGlyph(icon: ImageVector, prominent: Boolean = false) {
    val colors = AppTheme.colors
    Box(
        Modifier.size(40.dp).background(if (prominent) colors.primary else colors.surfaceVariant, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp),
            tint = if (prominent) colors.onPrimary else colors.onSurfaceVariant)
    }
}

@Composable
internal fun FileModeSelector(
    mode: FileTransferMode,
    onModeSelected: (FileTransferMode) -> Unit,
    sendLabel: String,
    receiveLabel: String,
) {
    val colors = AppTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth().background(colors.surface, AppTheme.shapes.round10).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        FileTransferMode.entries.forEach { option ->
            val selected = mode == option
            RoundedTextButton(
                onClick = { onModeSelected(option) },
                text = if (option == FileTransferMode.Send) sendLabel else receiveLabel,
                modifier = Modifier.weight(1f),
                colors = ButtonsDefaults.buttonPadding(
                    vertical = 10.dp,
                    containerColor = if (selected) colors.primary else colors.surface,
                    contentColor = if (selected) colors.onPrimary else colors.onSurfaceVariant,
                ),
                textStyle = AppTheme.typography.semiBold14.copy(
                    color = if (selected) colors.onPrimary else colors.onSurfaceVariant,
                ),
            )
        }
    }
}
