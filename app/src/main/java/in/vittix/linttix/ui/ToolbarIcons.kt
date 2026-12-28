package `in`.vittix.linttix.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/** Monoline icons from Drishti VNC (24dp viewport, 2px stroke), by the same author. */
internal object ToolbarIcons {
    private fun strokeIcon(name: String, mirrored: Boolean = false, path: PathBuilder.() -> Unit): ImageVector =
        ImageVector.Builder(
            name = name,
            // Points the other way in right-to-left layouts.
            autoMirror = mirrored,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = path,
        ).build()

    private fun filledIcon(name: String, path: PathBuilder.() -> Unit): ImageVector =
        ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).path(
            fill = SolidColor(Color.Black),
            pathBuilder = path,
        ).build()

    private fun PathBuilder.circle(cx: Float, cy: Float, r: Float) {
        moveTo(cx - r, cy)
        arcToRelative(r, r, 0f, isMoreThanHalf = true, isPositiveArc = true, dx1 = r * 2, dy1 = 0f)
        arcToRelative(r, r, 0f, isMoreThanHalf = true, isPositiveArc = true, dx1 = -r * 2, dy1 = 0f)
        close()
    }

    val More: ImageVector = filledIcon("LinttixMore") {
        circle(12f, 5f, 2f)
        circle(12f, 12f, 2f)
        circle(12f, 19f, 2f)
    }

    val Keyboard: ImageVector = strokeIcon("LinttixKeyboard") {
        moveTo(5f, 6f); lineTo(19f, 6f)
        arcToRelative(2f, 2f, 0f, isMoreThanHalf = false, isPositiveArc = true, dx1 = 2f, dy1 = 2f)
        lineTo(21f, 16f)
        arcToRelative(2f, 2f, 0f, isMoreThanHalf = false, isPositiveArc = true, dx1 = -2f, dy1 = 2f)
        lineTo(5f, 18f)
        arcToRelative(2f, 2f, 0f, isMoreThanHalf = false, isPositiveArc = true, dx1 = -2f, dy1 = -2f)
        lineTo(3f, 8f)
        arcToRelative(2f, 2f, 0f, isMoreThanHalf = false, isPositiveArc = true, dx1 = 2f, dy1 = -2f)
        close()
        moveTo(7f, 10f); lineTo(7.01f, 10f)
        moveTo(11f, 10f); lineTo(11.01f, 10f)
        moveTo(15f, 10f); lineTo(15.01f, 10f)
        moveTo(7f, 14f); lineTo(17f, 14f)
    }

    val ExtraKeys: ImageVector = strokeIcon("LinttixExtraKeys") {
        moveTo(7f, 4f); lineTo(17f, 4f)
        arcToRelative(3f, 3f, 0f, isMoreThanHalf = false, isPositiveArc = true, dx1 = 3f, dy1 = 3f)
        lineTo(20f, 17f)
        arcToRelative(3f, 3f, 0f, isMoreThanHalf = false, isPositiveArc = true, dx1 = -3f, dy1 = 3f)
        lineTo(7f, 20f)
        arcToRelative(3f, 3f, 0f, isMoreThanHalf = false, isPositiveArc = true, dx1 = -3f, dy1 = -3f)
        lineTo(4f, 7f)
        arcToRelative(3f, 3f, 0f, isMoreThanHalf = false, isPositiveArc = true, dx1 = 3f, dy1 = -3f)
        close()
        moveTo(8f, 13f); lineTo(12f, 9f); lineTo(16f, 13f)
    }

    val Mouse: ImageVector = strokeIcon("LinttixMouse") {
        moveTo(12f, 3f); lineTo(12f, 3f)
        arcToRelative(5f, 5f, 0f, isMoreThanHalf = false, isPositiveArc = true, dx1 = 5f, dy1 = 5f)
        lineTo(17f, 16f)
        arcToRelative(5f, 5f, 0f, isMoreThanHalf = false, isPositiveArc = true, dx1 = -5f, dy1 = 5f)
        lineTo(12f, 21f)
        arcToRelative(5f, 5f, 0f, isMoreThanHalf = false, isPositiveArc = true, dx1 = -5f, dy1 = -5f)
        lineTo(7f, 8f)
        arcToRelative(5f, 5f, 0f, isMoreThanHalf = false, isPositiveArc = true, dx1 = 5f, dy1 = -5f)
        close()
        moveTo(12f, 7f); lineTo(12f, 11f)
    }

    val Touch: ImageVector = strokeIcon("LinttixTouch") {
        moveTo(9f, 21f); lineTo(9f, 10f)
        arcToRelative(3f, 3f, 0f, isMoreThanHalf = false, isPositiveArc = true, dx1 = 6f, dy1 = 0f)
        lineTo(15f, 21f)
        moveTo(5f, 10f)
        arcToRelative(7f, 7f, 0f, isMoreThanHalf = false, isPositiveArc = true, dx1 = 14f, dy1 = 0f)
    }

    val ActualSize: ImageVector = strokeIcon("LinttixActualSize") {
        moveTo(4f, 9f); lineTo(6.5f, 7f); lineTo(6.5f, 17f)
        moveTo(15.5f, 9f); lineTo(18f, 7f); lineTo(18f, 17f)
        moveTo(11f, 10f); lineTo(11.01f, 10f)
        moveTo(11f, 14f); lineTo(11.01f, 14f)
    }

    val Fullscreen: ImageVector = strokeIcon("LinttixFullscreen") {
        moveTo(4f, 9f); lineTo(4f, 4f); lineTo(9f, 4f)
        moveTo(20f, 9f); lineTo(20f, 4f); lineTo(15f, 4f)
        moveTo(4f, 15f); lineTo(4f, 20f); lineTo(9f, 20f)
        moveTo(20f, 15f); lineTo(20f, 20f); lineTo(15f, 20f)
    }

    val ExitFullscreen: ImageVector = strokeIcon("LinttixExitFullscreen") {
        moveTo(9f, 4f); lineTo(9f, 9f); lineTo(4f, 9f)
        moveTo(15f, 4f); lineTo(15f, 9f); lineTo(20f, 9f)
        moveTo(9f, 20f); lineTo(9f, 15f); lineTo(4f, 15f)
        moveTo(15f, 20f); lineTo(15f, 15f); lineTo(20f, 15f)
    }

    val Disconnect: ImageVector = strokeIcon("LinttixDisconnect") {
        moveTo(12f, 3f); lineTo(12f, 11f)
        moveTo(6.3f, 7.3f)
        arcToRelative(8f, 8f, 0f, isMoreThanHalf = true, isPositiveArc = false, dx1 = 11.4f, dy1 = 0f)
    }
}
