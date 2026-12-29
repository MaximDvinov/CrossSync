package com.cross.sync.client

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.cross.sync.clipboard.presentation.ClipboardScreen
import com.cross.sync.components.button.ButtonsDefaults
import com.cross.sync.components.button.RoundedTextButton
import com.cross.sync.theme.AppTheme

@Composable
fun ClientClipboardScreen(
    modifier: Modifier,
    onOpenFullApp: (() -> Unit)? = null,
    onSendToMac: (() -> Unit)? = null,
    isSendAvailable: Boolean,
    isSendingToMac: Boolean = false,
    sendErrorMessage: String? = null,
    isSendErrorVisible: Boolean = false,
    onDismissSendError: () -> Unit = {},
    contentPadding: PaddingValues = PaddingValues(0.dp),
    onSendFiles: (() -> Unit)? = null,
    onOpenReceivedFiles: (() -> Unit)? = null,
) {
    Box(
        modifier = modifier.fillMaxSize()
    ) {
        ClipboardScreen(
            modifier = Modifier.fillMaxSize(),
            onOpenFullApp = onOpenFullApp,
            isLargeControls = true,
            contentPadding = contentPadding,
        )

        ClipboardActions(
            onSendClipboard = onSendToMac.takeIf { isSendAvailable && !isSendingToMac },
            onSendFiles = onSendFiles,
            onOpenReceivedFiles = onOpenReceivedFiles,
            isSendingClipboard = isSendingToMac,
            modifier = Modifier.align(Alignment.BottomEnd)
                .padding(
                    end = 4.dp + contentPadding.calculateEndPadding(LocalLayoutDirection.current),
                    bottom = 24.dp + contentPadding.calculateBottomPadding(),
                ),
        )

        if (isSendErrorVisible && !sendErrorMessage.isNullOrBlank()) {
            ErrorPopupDialog(
                message = sendErrorMessage,
                onDismiss = onDismissSendError
            )
        }
    }
}

@Composable
private fun ErrorPopupDialog(
    message: String,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    color = AppTheme.colors.background,
                    shape = AppTheme.shapes.round12
                )
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            BasicText(
                text = "Error",
                style = AppTheme.typography.semiBold16.copy(color = AppTheme.colors.primary)
            )
            BasicText(
                text = message,
                style = AppTheme.typography.medium14.copy(color = AppTheme.colors.onSurface)
            )
            RoundedTextButton(
                onClick = onDismiss,
                text = "OK",
                colors = ButtonsDefaults.buttonPadding(horizontal = 16.dp, vertical = 10.dp),
                textStyle = AppTheme.typography.semiBold14.copy(color = AppTheme.colors.onSurfaceVariant),
                modifier = Modifier.align(Alignment.End)
            )
        }
    }
}
