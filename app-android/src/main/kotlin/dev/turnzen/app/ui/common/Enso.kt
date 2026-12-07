package dev.turnzen.app.ui.common

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.unit.Dp
import dev.turnzen.app.ui.theme.colors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * An ensō: the brush circle of Zen calligraphy, drawn in one stroke and left open. It stands
 * over "No games waiting for you" — nothing to do, which is the good state.
 *
 * The stroke is a filled outline, not a [androidx.compose.ui.graphics.drawscope.Stroke], so
 * its width can change along the way: it starts pressed and round at the lower left, thins
 * over the top, swells again on the right, and runs dry at the end, where the brush splits
 * into bristles that each lift off at a slightly different point. The same shape is drawn
 * by `enso()` in `docs/mockups/generate_mockups.py`.
 */
@Composable
fun Enso(
    size: Dp,
    modifier: Modifier = Modifier,
) {
    val ink = colors.ink
    Canvas(modifier.size(size)) {
        val radius = this.size.minDimension * 0.4f
        val brush = radius * BRUSH
        val center = Offset(this.size.width / 2, this.size.height / 2)

        fun point(
            t: Float,
            offset: Float,
        ): Offset {
            val angle = START + SWEEP * t
            val r = radius * (1 + 0.03f * sin(2 * PI.toFloat() * t * 1.4f + 0.6f) - 0.02f * t) + offset
            return Offset(center.x + r * cos(angle), center.y + r * sin(angle))
        }

        fun width(t: Float): Float {
            val head = 0.75f + 0.25f * sqrt(min(1f, t / 0.06f))
            val body = 0.8f + 0.2f * cos(2 * PI.toFloat() * (t - 0.08f) * 1.2f)
            return brush * head * body
        }

        // One band of the brush, between fractions [low] and [high] of its width, coming to a
        // point at [end].
        fun strand(
            low: Float,
            high: Float,
            end: Float,
        ): Path {
            val outer = ArrayList<Offset>(STEPS + 1)
            val inner = ArrayList<Offset>(STEPS + 1)
            val middle = (low + high) / 2
            for (i in 0..STEPS) {
                val t = end * i / STEPS
                val w = width(t)
                val taper = if (t > end - TAIL) max(0f, (end - t) / TAIL).pow(0.8f) else 1f
                val half = (high - low) / 2 * taper
                outer += point(t, w * (middle + half - 0.5f))
                inner += point(t, w * (middle - half - 0.5f))
            }
            return Path().apply {
                moveTo(outer[0].x, outer[0].y)
                for (p in outer) lineTo(p.x, p.y)
                for (p in inner.asReversed()) lineTo(p.x, p.y)
                close()
            }
        }

        drawPath(strand(0f, 1f, 0.86f), ink)
        for ((low, high, end) in BRISTLES) drawPath(strand(low, high, end), ink)
        drawCircle(ink, width(0f) / 2, point(0f, 0f))
    }
}

/** Where the brush comes down (lower left, in radians, clockwise from 3 o'clock) and how far it goes. */
private val START = (115 * PI / 180).toFloat()
private val SWEEP = (325 * PI / 180).toFloat()

/** The brush's width, as a share of the circle's radius. */
private const val BRUSH = 0.26f

/** How much of the stroke each band takes to come to its point. */
private const val TAIL = 0.22f

private const val STEPS = 120

/** The dry end: bands across the brush's width, and where along the stroke each lifts off. */
private val BRISTLES =
    listOf(
        Triple(0f, 0.22f, 0.97f),
        Triple(0.28f, 0.45f, 0.93f),
        Triple(0.52f, 0.66f, 1f),
        Triple(0.72f, 0.86f, 0.95f),
        Triple(0.9f, 1f, 0.9f),
    )
