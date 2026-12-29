package com.cross.sync.client

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FloatingActionButtonMenu
import androidx.compose.material3.FloatingActionButtonMenuItem
import androidx.compose.material3.FloatingActionButtonMenuScope
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleFloatingActionButton
import androidx.compose.material3.ToggleFloatingActionButtonDefaults
import androidx.compose.material3.ToggleFloatingActionButtonDefaults.animateIcon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import com.cross.sync.theme.AppTheme
import com.cross.sync.theme.icons.ReiconAdd
import com.cross.sync.theme.icons.ReiconCopy
import com.cross.sync.theme.icons.ReiconDocumentDownload
import com.cross.sync.theme.icons.ReiconDocumentUpload

@Composable
internal fun BoxScope.ClipboardActions(
    onSendClipboard: (() -> Unit)?,
    onSendFiles: (() -> Unit)?,
    onOpenReceivedFiles: (() -> Unit)?,
    isSendingClipboard: Boolean,
    modifier: Modifier = Modifier,
) {
    if (onSendClipboard == null && onSendFiles == null && onOpenReceivedFiles == null && !isSendingClipboard) return

    var expanded by remember { mutableStateOf(false) }
    val colors = AppTheme.colors
    val icons = AppTheme.icons
    NavigationBackHandler(
        state = rememberNavigationEventState(NavigationEventInfo.None),
        isBackEnabled = expanded,
        onBackCompleted = { expanded = false },
    )

    AnimatedVisibility(
        visible = expanded,
        modifier = Modifier.matchParentSize(),
        enter = fadeIn(),
        exit = fadeOut(),
    ) {
        Box(
            Modifier.fillMaxSize()
                .background(Color.Black.copy(alpha = 0.26f))
                .clickable(
                    interactionSource = null,
                    indication = null,
                    onClickLabel = "Close actions",
                    onClick = { expanded = false },
                ),
        )
    }

    FloatingActionButtonMenu(
        expanded = expanded,
        modifier = modifier,
        button = {
            ToggleFloatingActionButton(
                checked = expanded,
                onCheckedChange = { expanded = it },
                containerColor = ToggleFloatingActionButtonDefaults.containerColor(
                    initialColor = colors.primary,
                    finalColor = colors.primary,
                ),
            ) {
                if (isSendingClipboard && !expanded) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(24.dp)
                            .semantics { contentDescription = "Sending clipboard. Open actions" },
                        color = colors.onPrimary,
                        strokeWidth = 2.dp,
                    )
                } else {
                    Icon(
                        imageVector = icons.ReiconAdd,
                        contentDescription = if (expanded) "Close actions" else "Open actions",
                        modifier = Modifier
                            .animateIcon(
                                checkedProgress = { checkedProgress },
                                color = { colors.onPrimary },
                            )
                            .graphicsLayer { rotationZ = checkedProgress * 45f },
                    )
                }
            }
        },
    ) {
        onSendClipboard?.let { send ->
            ClipboardAction("Send clipboard", icons.ReiconCopy) {
                expanded = false
                send()
            }
        }
        onSendFiles?.let { send ->
            ClipboardAction("Send files", icons.ReiconDocumentUpload) {
                expanded = false
                send()
            }
        }
        onOpenReceivedFiles?.let { open ->
            ClipboardAction("Received files", icons.ReiconDocumentDownload) {
                expanded = false
                open()
            }
        }
    }
}

@Composable
private fun FloatingActionButtonMenuScope.ClipboardAction(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
) {
    FloatingActionButtonMenuItem(
        onClick = onClick,
        text = { Text(label, style = AppTheme.typography.semiBold16) },
        icon = { Icon(icon, contentDescription = null) },
        containerColor = AppTheme.colors.surface,
        contentColor = AppTheme.colors.onSurface,
    )
}
