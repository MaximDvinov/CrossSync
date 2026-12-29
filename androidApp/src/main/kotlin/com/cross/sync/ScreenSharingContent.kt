package com.cross.sync

import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.ui.semantics.Role
import com.cross.sync.theme.AppTheme

@Composable
internal fun ScreenSharingContent(
    macName: String?,
    onContinue: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    controlOptions: @Composable ColumnScope.() -> Unit = {},
) {
    ActivityCard(modifier) {
        ActivityTitle(if (macName == null) "Screen sharing request expired" else "Screen Sharing")
        if (macName == null) {
            ActivityMessage("Send a new screen sharing request from CrossSync on your Mac.")
            ActivityButton("Close", onClose)
        } else {
            BasicText(
                text = macName,
                style = AppTheme.typography.semiBold20.copy(color = AppTheme.colors.onSurface),
            )
            ActivityMessage("Confirm screen sharing in the Android system dialog.")
            ActivityMessage("To stop sharing, use the notification or CrossSync on your Mac.")
            controlOptions()
            ActivityButton("Continue", onContinue)
            ActivityButton("Decline", onClose, primary = false)
        }
    }
}


@Composable
internal fun ScreenControlOptions(
    available: Boolean,
    allowed: Boolean,
    enabled: Boolean,
    onAllow: (Boolean) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (available) {
        Row(
            modifier = modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
                value = allowed,
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = onAllow,
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Checkbox(
                checked = allowed,
                onCheckedChange = null,
                enabled = enabled,
                colors = CheckboxDefaults.colors(
                    checkedColor = AppTheme.colors.primary,
                    checkmarkColor = AppTheme.colors.onPrimary,
                    uncheckedColor = AppTheme.colors.outline,
                ),
            )
            ActivityMessage("Allow control for this session")
        }
        if (allowed) {
            ActivityMessage("Your Mac can tap, swipe, and use Back and Home. Control requires sharing the entire screen.")
        }
    } else {
        ActivityMessage(
            "To use remote control, enable CrossSync in Android Accessibility settings.",
            modifier = modifier,
        )
        ActivityButton("Open Accessibility Settings", onOpenSettings, primary = false)
    }
}
