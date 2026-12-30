package com.example.giftbag.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

object AppIcons {
    private val stroke = SolidColor(Color.Black)

    val Home: ImageVector by lazy {
        ImageVector.Builder("Home", 24.dp, 24.dp, 24f, 24f).apply {
            path(stroke = stroke, strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(3.5f, 10.5f)
                lineTo(12f, 3.5f)
                lineTo(20.5f, 10.5f)
                moveTo(5.5f, 9.5f)
                verticalLineTo(19.5f)
                horizontalLineTo(18.5f)
                verticalLineTo(9.5f)
            }
        }.build()
    }

    val Radar: ImageVector by lazy {
        ImageVector.Builder("Radar", 24.dp, 24.dp, 24f, 24f).apply {
            path(stroke = stroke, strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(12f, 3.5f)
                curveTo(16.69f, 3.5f, 20.5f, 7.31f, 20.5f, 12f)
                curveTo(20.5f, 16.69f, 16.69f, 20.5f, 12f, 20.5f)
                curveTo(7.31f, 20.5f, 3.5f, 16.69f, 3.5f, 12f)
                curveTo(3.5f, 7.31f, 7.31f, 3.5f, 12f, 3.5f)
                close()
            }
            path(stroke = stroke, strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round) {
                moveTo(12f, 7.5f)
                verticalLineTo(12f)
                lineTo(15.2f, 13.8f)
            }
        }.build()
    }

    val Settings: ImageVector by lazy {
        // Authentic HyperOS rounded 6-tooth gear/cog (unmistakable settings icon, not a sun)
        ImageVector.Builder("Settings", 24.dp, 24.dp, 24f, 24f).apply {
            path(stroke = stroke, strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                // Smooth 6-tooth hexagonal gear perimeter
                moveTo(10.1f, 3.6f)
                horizontalLineTo(13.9f)
                lineTo(14.5f, 5.8f)
                lineTo(16.1f, 6.7f)
                lineTo(18.3f, 6.1f)
                lineTo(20.2f, 9.4f)
                lineTo(18.6f, 11.1f)
                verticalLineTo(12.9f)
                lineTo(20.2f, 14.6f)
                lineTo(18.3f, 17.9f)
                lineTo(16.1f, 17.3f)
                lineTo(14.5f, 18.2f)
                lineTo(13.9f, 20.4f)
                horizontalLineTo(10.1f)
                lineTo(9.5f, 18.2f)
                lineTo(7.9f, 17.3f)
                lineTo(5.7f, 17.9f)
                lineTo(3.8f, 14.6f)
                lineTo(5.4f, 12.9f)
                verticalLineTo(11.1f)
                lineTo(3.8f, 9.4f)
                lineTo(5.7f, 6.1f)
                lineTo(7.9f, 6.7f)
                lineTo(9.5f, 5.8f)
                close()
            }
            path(stroke = stroke, strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(12f, 9.1f)
                curveTo(13.6f, 9.1f, 14.9f, 10.4f, 14.9f, 12f)
                curveTo(14.9f, 13.6f, 13.6f, 14.9f, 12f, 14.9f)
                curveTo(10.4f, 14.9f, 9.1f, 13.6f, 9.1f, 12f)
                curveTo(9.1f, 10.4f, 10.4f, 9.1f, 12f, 9.1f)
                close()
            }
        }.build()
    }

    val Add: ImageVector by lazy {
        ImageVector.Builder("Add", 24.dp, 24.dp, 24f, 24f).apply {
            path(stroke = stroke, strokeLineWidth = 2.1f, strokeLineCap = StrokeCap.Round) {
                moveTo(12f, 5f); verticalLineTo(19f)
                moveTo(5f, 12f); horizontalLineTo(19f)
            }
        }.build()
    }

    val Back: ImageVector by lazy {
        ImageVector.Builder("Back", 24.dp, 24.dp, 24f, 24f).apply {
            path(stroke = stroke, strokeLineWidth = 2.1f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(15f, 5f)
                lineTo(8f, 12f)
                lineTo(15f, 19f)
            }
        }.build()
    }

    val Warning: ImageVector by lazy {
        ImageVector.Builder("Warning", 24.dp, 24.dp, 24f, 24f).apply {
            path(stroke = stroke, strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(12f, 4f)
                lineTo(20.5f, 19f)
                horizontalLineTo(3.5f)
                close()
                moveTo(12f, 9.5f); verticalLineTo(14f)
                moveTo(12f, 16.6f); verticalLineTo(16.7f)
            }
        }.build()
    }

    val Check: ImageVector by lazy {
        ImageVector.Builder("Check", 24.dp, 24.dp, 24f, 24f).apply {
            path(stroke = stroke, strokeLineWidth = 2.2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(5f, 12.5f)
                lineTo(10f, 17.5f)
                lineTo(19.5f, 7f)
            }
        }.build()
    }

    val Stop: ImageVector by lazy {
        ImageVector.Builder("Stop", 24.dp, 24.dp, 24f, 24f).apply {
            path(stroke = stroke, strokeLineWidth = 2f, strokeLineJoin = StrokeJoin.Round) {
                moveTo(6.5f, 6.5f)
                horizontalLineTo(17.5f)
                verticalLineTo(17.5f)
                horizontalLineTo(6.5f)
                close()
            }
        }.build()
    }

    val ChevronRight: ImageVector by lazy {
        ImageVector.Builder("ChevronRight", 24.dp, 24.dp, 24f, 24f).apply {
            path(stroke = stroke, strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(9.5f, 6f)
                lineTo(15.5f, 12f)
                lineTo(9.5f, 18f)
            }
        }.build()
    }

    val UnfoldMore: ImageVector by lazy {
        // HyperOS inline dropdown up/down chevrons indicator
        ImageVector.Builder("UnfoldMore", 24.dp, 24.dp, 24f, 24f).apply {
            path(stroke = stroke, strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(8f, 9.5f)
                lineTo(12f, 5.5f)
                lineTo(16f, 9.5f)
                moveTo(8f, 14.5f)
                lineTo(12f, 18.5f)
                lineTo(16f, 14.5f)
            }
        }.build()
    }

    val ArrowRight: ImageVector by lazy {
        // Optically centred right arrow matching Leibox GlassActionButton droplet (M4 12h14; m11 5 7 7-7 7)
        ImageVector.Builder("ArrowRight", 24.dp, 24.dp, 24f, 24f).apply {
            path(stroke = stroke, strokeLineWidth = 2.15f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(5f, 12f)
                horizontalLineTo(18.5f)
                moveTo(12f, 5.5f)
                lineTo(18.5f, 12f)
                lineTo(12f, 18.5f)
            }
        }.build()
    }

    val Refresh: ImageVector by lazy {
        // Optically centred clockwise circular refresh icon (same visual weight as ArrowRight)
        ImageVector.Builder("Refresh", 24.dp, 24.dp, 24f, 24f).apply {
            path(stroke = stroke, strokeLineWidth = 2.15f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(18.20f, 14.26f)
                arcTo(
                    horizontalEllipseRadius = 6.6f,
                    verticalEllipseRadius = 6.6f,
                    theta = 0f,
                    isMoreThanHalf = true,
                    isPositiveArc = true,
                    x1 = 16.90f,
                    y1 = 7.58f,
                )
                lineTo(18.10f, 8.80f)
                moveTo(18.10f, 5.20f)
                verticalLineTo(8.80f)
                horizontalLineTo(14.50f)
            }
        }.build()
    }

    val Loop: ImageVector by lazy {
        // Crisp rounded two-arrow repeat/loop icon (distinct from single-arrow Refresh)
        ImageVector.Builder("Loop", 24.dp, 24.dp, 24f, 24f).apply {
            path(stroke = stroke, strokeLineWidth = 2.0f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                // Upper path -> right arrowhead
                moveTo(5.2f, 11.2f)
                verticalLineTo(9.4f)
                curveTo(5.2f, 7.6f, 6.6f, 6.2f, 8.4f, 6.2f)
                horizontalLineTo(18.4f)
                moveTo(15.6f, 3.8f)
                lineTo(18.6f, 6.2f)
                lineTo(15.6f, 8.6f)
                // Lower path -> left arrowhead
                moveTo(18.8f, 12.8f)
                verticalLineTo(14.6f)
                curveTo(18.8f, 16.4f, 17.4f, 17.8f, 15.6f, 17.8f)
                horizontalLineTo(5.6f)
                moveTo(8.4f, 15.4f)
                lineTo(5.4f, 17.8f)
                lineTo(8.4f, 20.2f)
            }
        }.build()
    }

    val Edit: ImageVector by lazy {
        ImageVector.Builder("Edit", 24.dp, 24.dp, 24f, 24f).apply {
            path(stroke = stroke, strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(4.5f, 19.5f)
                lineTo(5.6f, 15.2f)
                lineTo(16.1f, 4.7f)
                curveTo(16.9f, 3.9f, 18.1f, 3.9f, 18.9f, 4.7f)
                lineTo(19.3f, 5.1f)
                curveTo(20.1f, 5.9f, 20.1f, 7.1f, 19.3f, 7.9f)
                lineTo(8.8f, 18.4f)
                close()
            }
            path(stroke = stroke, strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round) {
                moveTo(14.5f, 6.5f)
                lineTo(17.5f, 9.5f)
            }
        }.build()
    }

    val Delete: ImageVector by lazy {
        ImageVector.Builder("Delete", 24.dp, 24.dp, 24f, 24f).apply {
            path(stroke = stroke, strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(4.5f, 7f)
                horizontalLineTo(19.5f)
                moveTo(9.5f, 4.2f)
                horizontalLineTo(14.5f)
                moveTo(6.8f, 7f)
                lineTo(7.6f, 19.2f)
                curveTo(7.65f, 19.9f, 8.2f, 20.4f, 8.9f, 20.4f)
                horizontalLineTo(15.1f)
                curveTo(15.8f, 20.4f, 16.35f, 19.9f, 16.4f, 19.2f)
                lineTo(17.2f, 7f)
            }
            path(stroke = stroke, strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round) {
                moveTo(10.5f, 11f); verticalLineTo(16.5f)
                moveTo(13.5f, 11f); verticalLineTo(16.5f)
            }
        }.build()
    }

    val Search: ImageVector by lazy {
        ImageVector.Builder("Search", 24.dp, 24.dp, 24f, 24f).apply {
            path(stroke = stroke, strokeLineWidth = 2.0f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(11f, 4.5f)
                curveTo(14.59f, 4.5f, 17.5f, 7.41f, 17.5f, 11f)
                curveTo(17.5f, 14.59f, 14.59f, 17.5f, 11f, 17.5f)
                curveTo(7.41f, 17.5f, 4.5f, 14.59f, 4.5f, 11f)
                curveTo(4.5f, 7.41f, 7.41f, 4.5f, 11f, 4.5f)
                close()
                moveTo(15.8f, 15.8f)
                lineTo(19.6f, 19.6f)
            }
        }.build()
    }

    val Close: ImageVector by lazy {
        ImageVector.Builder("Close", 24.dp, 24.dp, 24f, 24f).apply {
            path(stroke = stroke, strokeLineWidth = 2.0f, strokeLineCap = StrokeCap.Round) {
                moveTo(6.5f, 6.5f)
                lineTo(17.5f, 17.5f)
                moveTo(17.5f, 6.5f)
                lineTo(6.5f, 17.5f)
            }
        }.build()
    }

    val Help: ImageVector by lazy {
        ImageVector.Builder("Help", 24.dp, 24.dp, 24f, 24f).apply {
            path(stroke = stroke, strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(12f, 3.5f)
                curveTo(16.69f, 3.5f, 20.5f, 7.31f, 20.5f, 12f)
                curveTo(20.5f, 16.69f, 16.69f, 20.5f, 12f, 20.5f)
                curveTo(7.31f, 20.5f, 3.5f, 16.69f, 3.5f, 12f)
                curveTo(3.5f, 7.31f, 7.31f, 3.5f, 12f, 3.5f)
                close()
            }
            path(stroke = stroke, strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(9.5f, 9.6f)
                curveTo(9.5f, 8.1f, 10.6f, 7.2f, 12.1f, 7.2f)
                curveTo(13.6f, 7.2f, 14.6f, 8.1f, 14.6f, 9.4f)
                curveTo(14.6f, 10.5f, 13.9f, 11.1f, 12.9f, 11.7f)
                curveTo(12.3f, 12.1f, 12f, 12.5f, 12f, 13.2f)
                moveTo(12f, 16.3f)
                verticalLineTo(16.4f)
            }
        }.build()
    }
}
