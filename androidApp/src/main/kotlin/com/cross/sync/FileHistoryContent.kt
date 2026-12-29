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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.cross.sync.components.TopBar
import com.cross.sync.components.button.RoundedIconButton
import com.cross.sync.client.FileTransferMode
import com.cross.sync.theme.AppTheme
import com.cross.sync.theme.icons.ArrowLeft
import com.cross.sync.theme.icons.ReiconDocumentDownload
import com.cross.sync.theme.icons.ReiconDocumentUpload

@Composable
internal fun FileHistoryContent(
    mode: FileTransferMode,
    onModeSelected: (FileTransferMode) -> Unit,
    onBack: () -> Unit,
    sent: List<TransferFileRow>,
    received: List<TransferFileRow>,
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
                text = "File history",
                modifier = Modifier.padding(top = 12.dp),
                leftAction = {
                    RoundedIconButton(
                        imageVector = AppTheme.icons.ArrowLeft,
                        onClick = onBack,
                        modifier = Modifier.size(40.dp),
                        contentDescription = "Back",
                    )
                },
            )
            FileModeSelector(mode, onModeSelected, "Sent", "Received")
            AnimatedContent(
                targetState = mode,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                transitionSpec = {
                    val direction = if (targetState == FileTransferMode.Receive) 1 else -1
                    (fadeIn(tween(190)) + slideInHorizontally(tween(240)) { direction * it / 6 }) togetherWith
                        (fadeOut(tween(130)) + slideOutHorizontally(tween(240)) { -direction * it / 6 })
                },
                label = "File history mode",
            ) { selected ->
                val isSent = selected == FileTransferMode.Send
                val rows = if (isSent) sent else received
                val icon = if (isSent) AppTheme.icons.ReiconDocumentUpload else AppTheme.icons.ReiconDocumentDownload
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (rows.isEmpty()) {
                        item {
                            ActivityMessage(
                                if (isSent) "No files sent yet." else "No files received yet.",
                                Modifier.padding(vertical = 16.dp),
                            )
                        }
                    }
                    items(rows, key = { it.id }) { row ->
                        TransferRow(row, icon, Modifier.animateItem())
                    }
                }
            }
        }
    }
}
