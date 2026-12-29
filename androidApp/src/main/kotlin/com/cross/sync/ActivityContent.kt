package com.cross.sync

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.getValue
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.cross.sync.components.button.ButtonsDefaults
import com.cross.sync.components.button.RoundedTextButton
import com.cross.sync.theme.AppTheme

@Composable
internal fun ActivityPage(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(AppTheme.colors.background)
            .safeDrawingPadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            ActivityTitle(title)
            content()
        }
    }
}

@Composable
internal fun ActivityTitle(text: String) {
    BasicText(
        text = text,
        modifier = Modifier.semantics { heading() },
        style = AppTheme.typography.semiBold28.copy(color = AppTheme.colors.primary),
    )
}

@Composable
internal fun ActivityCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(AppTheme.colors.surface, AppTheme.shapes.round20)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}

@Composable
internal fun ActivityMessage(text: String, modifier: Modifier = Modifier) {
    BasicText(
        text = text,
        modifier = modifier,
        style = AppTheme.typography.regular16.copy(color = AppTheme.colors.onSurfaceVariant),
    )
}

@Composable
internal fun ActivityButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = true,
    enabled: Boolean = true,
) {
    val colors = AppTheme.colors
    val contentColor = if (primary) colors.onPrimary else colors.onSurfaceVariant
    RoundedTextButton(
        text = text,
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        enabled = enabled,
        colors = ButtonsDefaults.buttonPadding(
            vertical = 14.dp,
            containerColor = if (primary) colors.primary else colors.surfaceVariant,
            contentColor = contentColor,
            disabledContainerColor = colors.surfaceVariant,
        ),
        textStyle = AppTheme.typography.semiBold16Center.copy(
            color = if (enabled) contentColor else colors.onSurfaceVariant,
        ),
    )
}

@Composable
internal fun ActivityTransferProgress(progress: Float, modifier: Modifier = Modifier) {
    val fraction = progress.coerceIn(0f, 1f)
    val animated by animateFloatAsState(fraction, label = "File transfer")
    Box(
        modifier.fillMaxWidth().height(4.dp).clip(CircleShape)
            .background(AppTheme.colors.surfaceVariant)
            .semantics { progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f) },
    ) {
        Box(
            Modifier.fillMaxWidth(animated).height(4.dp)
                .background(AppTheme.colors.primary, CircleShape),
        )
    }
}
