package ai.alal.app.ui.theme

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.semantics.clearAndSetSemantics
import kotlin.math.PI
import kotlin.math.sin

/**
 * A faint weather picture drawn over the app, behind nothing: it takes no touches and is hidden
 * from screen readers. With [animate] off it is a still picture.
 */
@Composable
fun WeatherBackdrop(condition: WeatherCondition, tint: Color, animate: Boolean, modifier: Modifier = Modifier) {
    val phase = if (animate) {
        val t by rememberInfiniteTransition(label = "weather").animateFloat(
            initialValue = 0f, targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(durationMillis = 24_000, easing = LinearEasing), RepeatMode.Restart),
            label = "phase"
        )
        t
    } else 0.35f
    Canvas(modifier.fillMaxSize().clearAndSetSemantics { }) {
        when (condition) {
            WeatherCondition.SUNNY -> sun(tint, phase)
            WeatherCondition.CLOUDY -> clouds(tint, phase)
            WeatherCondition.RAINY -> rain(tint, phase)
            WeatherCondition.SNOWY -> snow(tint, phase)
        }
    }
}

private fun wave(phase: Float, turns: Int = 1): Float = sin(phase * 2f * PI.toFloat() * turns)

private fun DrawScope.sun(tint: Color, phase: Float) {
    val centre = Offset(size.width * 0.86f, size.height * 0.10f)
    val radius = size.width * (0.55f + 0.04f * wave(phase))
    drawCircle(Brush.radialGradient(listOf(tint.copy(alpha = 0.16f), Color.Transparent), centre, radius), radius, centre)
}

private fun DrawScope.clouds(tint: Color, phase: Float) {
    for (i in 0 until 3) {
        val w = size.width * (0.55f + 0.12f * i)
        val x = ((phase + i * 0.37f) % 1f) * (size.width + w) - w
        val y = size.height * (0.08f + 0.11f * i)
        drawOval(tint.copy(alpha = 0.05f), Offset(x, y), Size(w, w * 0.28f))
        drawOval(tint.copy(alpha = 0.04f), Offset(x + w * 0.22f, y - w * 0.07f), Size(w * 0.5f, w * 0.24f))
    }
}

private fun DrawScope.rain(tint: Color, phase: Float) {
    val drops = 36
    val length = size.height * 0.035f
    for (i in 0 until drops) {
        val seed = (i * 0.61803f) % 1f
        val x = size.width * ((i + 0.5f) / drops)
        val y = ((phase * (6 + i % 4) + seed) % 1f) * (size.height + length) - length
        drawLine(tint.copy(alpha = 0.10f), Offset(x, y), Offset(x - length * 0.18f, y + length), strokeWidth = 2f, cap = StrokeCap.Round)
    }
}

private fun DrawScope.snow(tint: Color, phase: Float) {
    val flakes = 30
    for (i in 0 until flakes) {
        val seed = (i * 0.61803f) % 1f
        val x = size.width * ((i + 0.5f) / flakes) + size.width * 0.02f * wave(phase + seed, 3)
        val y = ((phase * (2 + i % 3) + seed) % 1f) * size.height
        drawCircle(tint.copy(alpha = 0.14f), radius = 2.5f + (i % 3) * 1.5f, center = Offset(x, y))
    }
}
