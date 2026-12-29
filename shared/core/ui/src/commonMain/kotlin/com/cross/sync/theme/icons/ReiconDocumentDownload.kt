package com.cross.sync.theme.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

@Suppress("UnusedReceiverParameter")
val AppIcons.ReiconDocumentDownload: ImageVector by lazy(LazyThreadSafetyMode.NONE) {
    ImageVector.Builder(
        name = "ReiconDocumentDownload",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.5f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(9f, 11f)
            verticalLineTo(17f)
            lineTo(11f, 15f)
        }
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.5f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(9f, 17f)
            lineTo(7f, 15f)
        }
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.5f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(22f, 10f)
            verticalLineTo(15f)
            curveTo(22f, 20f, 20f, 22f, 15f, 22f)
            horizontalLineTo(9f)
            curveTo(4f, 22f, 2f, 20f, 2f, 15f)
            verticalLineTo(9f)
            curveTo(2f, 4f, 4f, 2f, 9f, 2f)
            horizontalLineTo(14f)
        }
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.5f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        ) {
            moveTo(22f, 10f)
            horizontalLineTo(18f)
            curveTo(15f, 10f, 14f, 9f, 14f, 6f)
            verticalLineTo(2f)
            lineTo(22f, 10f)
            close()
        }
    }.build()
}
