package io.github.aiyou1124.yamabiko

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp

// The track between endpoints is continuous only when the tunnel is up.
@Composable
internal fun ConnectionTrack(phase: Phase) {
    val colors = MaterialTheme.colorScheme
    val connected = phase == Phase.CONNECTED
    val color = when (phase) {
        Phase.ERROR -> colors.error
        Phase.IDLE -> colors.onSurfaceVariant
        else -> colors.primary
    }
    Canvas(Modifier.width(228.dp).height(96.dp)) {
        val radius = minOf(size.height / 2, size.width / 5)
        val x = center.x
        val y = center.y
        val stroke = radius * .085f
        val edge = radius * .16f
        val pattern = if (connected) null else PathEffect.dashPathEffect(floatArrayOf(stroke, stroke * 2))
        drawLine(
            if (connected) color else colors.outlineVariant,
            Offset(edge, y), Offset(size.width - edge, y),
            stroke, StrokeCap.Round, pathEffect = pattern
        )
        for (end in listOf(Offset(edge, y), Offset(size.width - edge, y))) {
            drawCircle(colors.surface, edge * .75f, end)
            drawCircle(color, edge * .75f, end, style = Stroke(stroke * .8f))
        }
        drawCircle(colors.surface, radius)
        drawCircle(color.copy(alpha = .09f), radius)

        fun point(dx: Float, dy: Float) = Offset(x + dx * radius, y + dy * radius)
        val shield = Path().apply {
            moveTo(x, y - .6f * radius)
            lineTo(x + .49f * radius, y - .4f * radius)
            lineTo(x + .49f * radius, y - .02f * radius)
            quadraticTo(x + .49f * radius, y + .38f * radius, x, y + .6f * radius)
            quadraticTo(x - .49f * radius, y + .38f * radius, x - .49f * radius, y - .02f * radius)
            lineTo(x - .49f * radius, y - .4f * radius)
            close()
        }
        drawPath(shield, color, style = Stroke(stroke))
        fun line(a: Offset, b: Offset) = drawLine(color, a, b, stroke, StrokeCap.Round)
        when (phase) {
            Phase.CONNECTED -> {
                line(point(-.22f, -.04f), point(-.06f, .12f))
                line(point(-.06f, .12f), point(.24f, -.18f))
            }
            Phase.ERROR -> {
                line(point(-.15f, -.19f), point(.15f, .11f))
                line(point(.15f, -.19f), point(-.15f, .11f))
            }
            Phase.IDLE -> line(point(-.18f, -.03f), point(.18f, -.03f))
            else -> for (i in -1..1) drawCircle(color, stroke * .65f, point(i * .2f, -.03f))
        }
    }
}
